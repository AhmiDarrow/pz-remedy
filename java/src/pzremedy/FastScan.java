package pzremedy;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The game's ZomboidFileSystem.searchFolders asks the disk "is this a directory?" for every
 * file of every mod, and getRelativeFile asks again through File.toURI. On Windows each
 * question is a separate system call. This walks each folder once with walkFileTree, which
 * reuses the attributes the folder listing already returned, and remembers which entries of
 * the last walk are files so getRelativeFile can build the same URI without asking the disk.
 *
 * The result is the same list, in the same order, as the game's own code (tests/run_tests.py,
 * check 1). Under a link or junction to a folder it runs the game's own recursion, which
 * follows links the same way the game does. A folder that cannot be listed hands the whole
 * call back to the game.
 */
final class FastScan {
    private FastScan() {}

    static final boolean WINDOWS = File.separatorChar == '\\';

    /** Files listed by the latest walk, exactly as the game stores them in loadList. */
    private static final Set<String> FILES = ConcurrentHashMap.newKeySet();

    /**
     * The folder whose walk failed, while the game's own recursion runs through it, so its calls
     * are not walked again. It expires once no call under it came for HAND_BACK_NS (the
     * recursion is over), so a later scan of the same folder is tried again.
     */
    private record HandedBack(String path, long[] lastTouch) {}
    private static final ThreadLocal<HandedBack> HANDED_BACK = new ThreadLocal<>();
    private static final long HAND_BACK_NS = 2_000_000_000L;

    /**
     * On Linux and macOS with a non-UTF-8 file-name encoding (the C/POSIX locale), java.io and
     * java.nio decode undecodable names differently, so the game's listing and this walk could
     * disagree. The scan is left to the game there.
     */
    static final boolean NAMES_SAFE = WINDOWS || "UTF-8".equalsIgnoreCase(System.getProperty("sun.jnu.encoding", ""));
    private static volatile boolean namesToldOnce;

    /** Thread.yield and the game's input pump, at most this often during a walk (the game did both per file). */
    private static final long PUMP_NS = 8_000_000L;

    static final LongAdder files = new LongAdder(), walks = new LongAdder(), nanos = new LongAdder(), relHits = new LongAdder();

    /** Walks fo into loadList the way ZomboidFileSystem.searchFolders does. false = let the game do it. */
    static boolean searchFolders(List<String> loadList, File fo, Runnable frameReady) {
        if (!NAMES_SAFE) {
            if (!namesToldOnce) {
                namesToldOnce = true;
                Log.info("file names are not decoded as UTF-8 here (sun.jnu.encoding="
                    + System.getProperty("sun.jnu.encoding") + "): the folder scan is left to the game");
            }
            return false;
        }
        String abs = fo.getAbsolutePath();
        HandedBack hb = HANDED_BACK.get();
        if (hb != null) {
            long now = System.nanoTime();
            boolean under = abs.equals(hb.path()) || abs.startsWith(hb.path() + File.separator);
            if (under && now - hb.lastTouch()[0] < HAND_BACK_NS) {
                hb.lastTouch()[0] = now;
                return false; // inside the game's own recursion
            }
            HANDED_BACK.remove();
        }
        BasicFileAttributes a;
        try {
            a = Files.readAttributes(fo.toPath(), BasicFileAttributes.class);
        } catch (IOException | RuntimeException e) {
            return false; // missing: the game adds it as a file entry
        }
        if (!a.isDirectory()) return false;
        long t0 = System.nanoTime();
        int mark = loadList.size();
        FILES.clear(); // the game turns each walk into relative paths before the next one
        try {
            walk(loadList, abs, frameReady);
        } catch (Throwable e) { // anything, even a stack overflow under looping junctions: undo, let the game do it
            while (loadList.size() > mark) loadList.remove(loadList.size() - 1);
            FILES.clear();
            HANDED_BACK.set(new HandedBack(abs, new long[]{System.nanoTime()}));
            Log.info("folder scan of " + fo + " handed back to the game: " + e);
            return false;
        }
        walks.increment();
        files.add(loadList.size() - mark);
        nanos.add(System.nanoTime() - t0);
        return true;
    }

    private static String gamePath(String abs) {
        return abs.replace("\\", "/").replace("./", "");
    }

    private static void walk(List<String> loadList, String absDir, Runnable frameReady) throws IOException {
        long[] lastPump = {System.nanoTime()};
        Files.walkFileTree(Paths.get(absDir), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes at) {
                long now = System.nanoTime();
                if (now - lastPump[0] >= PUMP_NS) {
                    lastPump[0] = now;
                    Thread.yield();
                    if (frameReady != null) frameReady.run();
                }
                String path = gamePath(d.toString());
                if (path.contains("media/maps/")) loadList.add(path);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes at) {
                String s = f.toString();
                if ((at.isSymbolicLink() || at.isOther()) && new File(s).isDirectory()) {
                    // a link or junction to a folder: File.isDirectory follows it, so walk it like the game
                    walkFollowing(loadList, s);
                    return FileVisitResult.CONTINUE;
                }
                String path = gamePath(s);
                loadList.add(path);
                FILES.add(path);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                throw e; // let the game do the whole folder, failing the way it does
            }
        });
    }

    /** The game's own recursion, used under a linked folder. */
    private static void walkFollowing(List<String> loadList, String absDir) {
        File fo = new File(absDir);
        if (fo.isDirectory()) {
            String path = gamePath(fo.getAbsolutePath());
            if (path.contains("media/maps/")) loadList.add(path);
            String[] names = fo.list();
            if (names == null) throw new IllegalStateException("cannot list " + absDir);
            for (String n : names) walkFollowing(loadList, fo.getAbsolutePath() + File.separator + n);
        } else {
            loadList.add(gamePath(fo.getAbsolutePath()));
        }
    }

    /**
     * ZomboidFileSystem.getRelativeFile(URI, String) for a file the latest walk listed. null = let
     * the game do it. Only files: the game decides "folder or not" from the lower-cased path,
     * which names the same entry only where names are not case-sensitive (Windows) or the path
     * is lower case already, so folders and other cases are left to the game.
     */
    static String relativeFile(URI root, String string) {
        if (root == null || string == null || !FILES.contains(string)) return null;
        String absolutePath = new File(string).getAbsolutePath();
        String lower = absolutePath.toLowerCase(Locale.ENGLISH);
        if (!WINDOWS && !lower.equals(absolutePath)) return null;
        URI uri = fileUri(lower);
        if (uri == null) return null;
        URI rel = root.relativize(uri);
        relHits.increment();
        if (rel.equals(uri)) return string;
        String relPath = rel.getPath();
        if (string.endsWith("/") && !relPath.endsWith("/")) relPath = relPath + "/";
        return relPath;
    }

    /** What File.toURI() returns for a path that is not a folder (File.toURI asks the disk). */
    static URI fileUri(String absolutePath) {
        String p = absolutePath.replace(File.separatorChar, '/');
        if (!p.startsWith("/")) p = "/" + p;
        if (p.startsWith("//")) p = "//" + p;
        try {
            return new URI("file", null, p, null);
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
