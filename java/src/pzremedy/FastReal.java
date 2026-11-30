package pzremedy;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Project Viewpoint's PackPath.real(Path) calls toRealPath, which on Windows looks up every
 * folder of the path one by one (about 16 lookups for a model under the Steam workshop
 * folder), several times for each model of each model pack. This gives the same answer by
 * listing each folder once and remembering the result.
 *
 * Only the plain case is answered here: an existing file or folder reached through ordinary
 * folders, each named exactly as it is on disk. Anything else returns null and Viewpoint's own
 * code runs: a link or junction, a name in a different case (on Windows toRealPath would
 * correct it, on a case-sensitive disk it is a different or missing file), a short 8.3 name,
 * a path that does not exist, a folder that cannot be listed. Exact names make the answer the
 * same on every operating system. A folder listed before a file was added just misses that
 * file, which also falls back; the caches are emptied when mod loading starts and when the
 * main menu opens.
 */
final class FastReal {
    private FastReal() {}

    /** Real paths of plain folders only (files are answered from their folder's listing). */
    private static final Map<String, Path> REAL = new ConcurrentHashMap<>();
    /** name as listed -> PLAIN_FILE, PLAIN_DIR, or ODD (a link, junction or anything unusual). */
    private static final Map<String, Map<String, Byte>> LISTING = new ConcurrentHashMap<>();
    private static final Byte ODD = 0, PLAIN_FILE = 1, PLAIN_DIR = 2;
    private static final int LIMIT = 200_000;
    /**
     * Everything remembered is dropped after this long. Model packs are read in short bursts, so
     * this costs little, and a folder replaced by a link later in the session (which toRealPath
     * would follow) is seen again within this time.
     */
    private static final long MAX_AGE_NS = Long.getLong("pzremedy.test.cacheAgeMs", 30_000L) * 1_000_000L;
    private static volatile long born = System.nanoTime();

    static final LongAdder hits = new LongAdder(), misses = new LongAdder();

    static void clear() {
        REAL.clear();
        LISTING.clear();
        born = System.nanoTime();
    }

    static Path real(Path path) {
        if (path == null) return null;
        // zip and other file systems: Viewpoint's own code (their paths could collide by name)
        if (path.getFileSystem() != java.nio.file.FileSystems.getDefault()) return null;
        if (REAL.size() > LIMIT || LISTING.size() > LIMIT || System.nanoTime() - born > MAX_AGE_NS) clear();
        Path r;
        try {
            r = realExisting(path.toAbsolutePath().normalize());
        } catch (RuntimeException e) {
            r = null;
        }
        (r == null ? misses : hits).increment();
        if (r == null) Log.verbose("Viewpoint pack path left to Viewpoint (link, other letter case, short name or missing): " + path);
        return r;
    }

    private static Path realExisting(Path abs) {
        String key = abs.toString();
        Path hit = REAL.get(key);
        if (hit != null) return hit;
        Path parent = abs.getParent();
        if (parent == null) {
            Path real;
            try {
                real = abs.toRealPath(); // the drive itself, once
            } catch (IOException e) {
                return null;
            }
            REAL.put(key, real);
            return real;
        }
        Path realParent = realExisting(parent);
        if (realParent == null) return null;
        Map<String, Byte> entries = listing(realParent);
        if (entries == null) return null;
        Path name = abs.getFileName();
        if (name == null) return null;
        Byte kind = entries.get(name.toString());
        if (kind == null || kind == ODD) return null;
        Path real = realParent.resolve(name.toString());
        if (kind == PLAIN_DIR) REAL.put(key, real);
        return real;
    }

    private static Map<String, Byte> listing(Path realDir) {
        String key = realDir.toString();
        Map<String, Byte> m = LISTING.get(key);
        if (m != null) return m;
        Map<String, Byte> out = new HashMap<>();
        try {
            Files.walkFileTree(realDir, EnumSet.noneOf(FileVisitOption.class), 1, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                    Path fn = f.getFileName();
                    if (fn != null) {
                        out.put(fn.toString(), a.isSymbolicLink() || a.isOther() ? ODD : a.isDirectory() ? PLAIN_DIR : PLAIN_FILE);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path f, IOException e) {
                    Path fn = f.getFileName();
                    if (fn != null) out.put(fn.toString(), ODD);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException e) {
            return null;
        }
        LISTING.put(key, out);
        return out;
    }
}
