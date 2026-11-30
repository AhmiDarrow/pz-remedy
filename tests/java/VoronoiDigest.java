import java.security.MessageDigest;
import java.util.HexFormat;
import zombie.iso.worldgen.zombie.ClosestSelectionType;
import zombie.iso.worldgen.zombie.ZombieVoronoi;

/**
 * Runs the game's own ZombieVoronoi on many cells and prints one digest of every noise value,
 * bit for bit. tests/run_tests.py runs it with and without PZRemedy's agent: the digests must match.
 */
public final class VoronoiDigest {
    public static void main(String[] a) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long t0 = System.nanoTime();
        long values = 0;
        for (ClosestSelectionType type : ClosestSelectionType.values()) {
            for (double scale : new double[] {0.7, 1.0, 3.0, 16.0, 64.0}) {
                for (int points : new int[] {1, 2, 5}) {
                    ZombieVoronoi v = new ZombieVoronoi(12345L + points, points, type, scale, 0.5);
                    for (int cx = -3; cx < 9; cx++) {
                        for (int cy = 5; cy < 11; cy++) {
                            for (double d : v.evaluateCellNoise(cx, cy)) {
                                long bits = Double.doubleToRawLongBits(d);
                                for (int i = 0; i < 8; i++) md.update((byte) (bits >>> (8 * i)));
                                values++;
                            }
                        }
                    }
                }
            }
        }
        System.out.printf("voronoi: %d values in %d ms, digest %s%n", values, (System.nanoTime() - t0) / 1_000_000,
            HexFormat.of().formatHex(md.digest(), 0, 12));
    }
}
