package pzremedy;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * NetChecksum$Checksummer.addFile reads every Lua, script and animation file once more to build the
 * multiplayer checksum, one file at a time. On Windows each open is slow (antivirus scanning), so a
 * server spends seconds opening files in a row. The agent sends that one Files.readAllBytes call here.
 *
 * When a file is asked for, the other files of its folder with the same extension are read in the
 * background on a few low-priority threads. A later request takes the bytes from there only when the
 * file's size and modification time are still the ones seen when it was read; otherwise, or when the
 * read is not done yet, the file is read here as before. Every copy is handed out once and then
 * dropped (addFile edits the array in place). The checksum therefore covers the same bytes in the same
 * order as before.
 */
final class ReadAhead {
    private ReadAhead() {}

    static final LongAdder asked = new LongAdder(), fromReadAhead = new LongAdder(), readHere = new LongAdder();

    /** Bytes read ahead with the size and time they had then. */
    private record Read(byte[] bytes, long size, long modified) {}

    private static final ConcurrentHashMap<Path, java.util.concurrent.Future<Read>> AHEAD = new ConcurrentHashMap<>();
    private static final java.util.Set<Path> FOLDERS_DONE = ConcurrentHashMap.newKeySet();
    private static final AtomicLong HELD = new AtomicLong();
    private static final long MAX_HELD = 64L << 20; // at most 64 MB waiting

    private static final ExecutorService POOL = Executors.newFixedThreadPool(
        Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)), r -> {
            Thread t = new Thread(r, "PZRemedy-read-ahead");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });

    static byte[] readAllBytes(Path path) throws IOException {
        asked.increment();
        Path key = path.toAbsolutePath().normalize();
        java.util.concurrent.Future<Read> f = AHEAD.remove(key);
        if (f != null) {
            try {
                if (f.isDone()) {
                    Read r = f.get();
                    HELD.addAndGet(-r.bytes().length);
                    BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
                    if (a.size() == r.size() && a.lastModifiedTime().toMillis() == r.modified() && r.bytes().length == r.size()) {
                        fromReadAhead.increment();
                        startFolder(key);
                        return r.bytes();
                    }
                } else {
                    f.cancel(false);
                }
            } catch (Exception e) {
                // fall through to the normal read
            }
        }
        startFolder(key);
        readHere.increment();
        return Files.readAllBytes(path);
    }

    /** Reads the folder's other files with the same extension in the background, once per folder. */
    private static void startFolder(Path file) {
        Path dir = file.getParent();
        if (dir == null || !FOLDERS_DONE.add(dir)) return;
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot);
        POOL.execute(() -> {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path p : ds) {
                    Path k = p.toAbsolutePath().normalize();
                    if (k.equals(file) || !k.getFileName().toString().endsWith(ext)) continue;
                    if (HELD.get() > MAX_HELD) return;
                    AHEAD.computeIfAbsent(k, kk -> POOL.submit(() -> read(kk)));
                }
            } catch (Exception e) {
                // read-ahead is only a head start; the normal read covers everything
            }
        });
    }

    private static Read read(Path p) throws IOException {
        BasicFileAttributes before = Files.readAttributes(p, BasicFileAttributes.class);
        if (!before.isRegularFile() || before.size() > (16L << 20)) throw new IOException("not read ahead");
        byte[] b = Files.readAllBytes(p);
        BasicFileAttributes after = Files.readAttributes(p, BasicFileAttributes.class);
        if (after.size() != before.size() || !after.lastModifiedTime().equals(before.lastModifiedTime())) {
            throw new IOException("changed while read");
        }
        HELD.addAndGet(b.length);
        return new Read(b, after.size(), after.lastModifiedTime().toMillis());
    }

    /** Drops what is still waiting (end of start-up), so nothing is held for long. */
    static void clear() {
        AHEAD.values().forEach(f -> f.cancel(false));
        AHEAD.clear();
        HELD.set(0);
        FOLDERS_DONE.clear();
    }

    static String summary() {
        return String.format("checksum reads: %d, %d from read-ahead", asked.sum(), fromReadAhead.sum());
    }
}
