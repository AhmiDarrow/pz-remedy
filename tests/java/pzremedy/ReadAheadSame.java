package pzremedy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * The checksum read-ahead against plain Files.readAllBytes: every .lua, .txt and .xml file under the
 * given folder, in folder order as the game's checksums go, must come back byte for byte the same.
 *   java -cp <classes> pzremedy.ReadAheadSame <game media folder>
 */
public final class ReadAheadSame {
    public static void main(String[] a) throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.walk(Path.of(a[0]))) {
            files = s.filter(Files::isRegularFile)
                .filter(p -> { String n = p.toString(); return n.endsWith(".lua") || n.endsWith(".txt") || n.endsWith(".xml"); })
                .sorted().toList();
        }
        int failures = 0;
        long t0 = System.nanoTime();
        for (Path p : files) {
            byte[] fast = ReadAhead.readAllBytes(p);
            byte[] plain = Files.readAllBytes(p);
            if (!Arrays.equals(fast, plain)) {
                if (failures++ < 5) System.out.println("DIFFERENT bytes: " + p);
            }
        }
        System.out.printf("read-ahead: %d files in %d ms, %s%n", files.size(), (System.nanoTime() - t0) / 1_000_000, ReadAhead.summary());
        if (ReadAhead.fromReadAhead.sum() == 0) {
            failures++;
            System.out.println("WRONG: nothing came from the read-ahead, so it was not tested");
        }
        System.out.println(failures == 0 ? "READ-AHEAD SAME" : failures + " READ-AHEAD DIFFERENCES");
        System.exit(failures == 0 ? 0 : 1);
    }
}
