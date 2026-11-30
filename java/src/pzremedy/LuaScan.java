package pzremedy;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

/**
 * zombie.Lua.LuaManager.searchFolders lists each Lua folder of the game and every mod, three
 * times per start-up (shared, client, server) and again on every Lua reload. For every entry
 * it asks the disk for the folder's canonical path again (the same answer each time), asks
 * whether the entry is a folder, and for every .lua file asks once more through File.toURI.
 *
 * This lists each folder once with its attributes, asks for the folder's canonical path once,
 * and builds the same relative path for files without asking the disk. Output order and text
 * are the game's (tests/run_tests.py). Links, junctions and anything odd get the game's own
 * recursion; an error hands the whole call back to the game.
 */
final class LuaScan {
    private LuaScan() {}

    /** Adds what LuaManager.searchFolders(base, fo) would add to loadList. false = let the game do it. */
    static boolean searchFolders(List<String> loadList, URI base, File fo) {
        BasicFileAttributes a;
        try {
            a = Files.readAttributes(fo.toPath(), BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        // a single file, nothing, or a linked folder: the game's own code
        if (!a.isDirectory() || a.isSymbolicLink() || a.isOther()) return false;
        int mark = loadList.size();
        try {
            walk(loadList, base, fo);
            return true;
        } catch (Throwable e) { // anything, even a stack overflow under looping junctions: undo, let the game do it
            while (loadList.size() > mark) loadList.remove(loadList.size() - 1);
            Log.info("Lua folder scan of " + fo + " handed back to the game: " + e);
            return false;
        }
    }

    private record Entry(String name, boolean dir, boolean odd) {}

    private static void walk(List<String> loadList, URI base, File dir) throws IOException {
        List<Entry> entries = new ArrayList<>();
        Files.walkFileTree(dir.toPath(), EnumSet.noneOf(FileVisitOption.class), 1, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes at) {
                entries.add(new Entry(f.getFileName().toString(), at.isDirectory(), at.isSymbolicLink() || at.isOther()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                throw e;
            }
        });
        if (entries.isEmpty()) return;
        // the game asks for this once per entry; it is the same every time
        String canon = dir.getCanonicalFile().getAbsolutePath();
        for (Entry e : entries) {
            File child = new File(canon + File.separator + e.name());
            if (e.odd()) {
                Log.verbose("Lua folder scan: " + child + " is a link or junction; the game's own way is used under it");
                gameSearch(loadList, base, child);
            } else if (e.dir()) {
                walk(loadList, base, child);
            } else if (child.getAbsolutePath().toLowerCase().endsWith(".lua")) {
                String rel = relative(base, child.getAbsolutePath());
                loadList.add(rel.toLowerCase(Locale.ENGLISH));
            }
        }
    }

    /** ZomboidFileSystem.getRelativeFile(base, path) for a path known to be a file. */
    private static String relative(URI root, String string) {
        if (FastScan.WINDOWS) {
            String absolutePath = new File(string).getAbsolutePath();
            URI uri = FastScan.fileUri(absolutePath.toLowerCase(Locale.ENGLISH));
            if (uri != null) {
                URI rel = root.relativize(uri);
                if (rel.equals(uri)) return string;
                String relPath = rel.getPath();
                if (string.endsWith("/") && !relPath.endsWith("/")) relPath = relPath + "/";
                return relPath;
            }
        }
        return zombie.ZomboidFileSystem.instance.getRelativeFile(root, string);
    }

    /** The game's own LuaManager.searchFolders, used under links and junctions. */
    private static void gameSearch(List<String> loadList, URI base, File fo) throws IOException {
        if (fo.isDirectory()) {
            String[] names = fo.list();
            if (names == null) throw new IOException("cannot list " + fo);
            for (String n : names) gameSearch(loadList, base, new File(fo.getCanonicalFile().getAbsolutePath() + File.separator + n));
        } else if (fo.getAbsolutePath().toLowerCase().endsWith(".lua")) {
            String rel = zombie.ZomboidFileSystem.instance.getRelativeFile(base, fo.getAbsolutePath());
            loadList.add(rel.toLowerCase(Locale.ENGLISH));
        }
    }
}
