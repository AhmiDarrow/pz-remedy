package pzremedy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * World-load fixes against the game's own algorithms.
 *
 * 1. IsoMetaGrid.checkVehiclesZones (42.22.2, from its bytecode): the same zones survive, the same
 *    objects, in the same order, on random lists with many duplicates, and on edge cases.
 */
public final class WorldEquivalence {
    static int failures;

    /** A stand-in for zombie.iso.zones.VehicleZone: what the check reads, plus an identity. */
    static final class Z {
        final int x, y, w, h, id;
        Z(int x, int y, int w, int h, int id) { this.x = x; this.y = y; this.w = w; this.h = h; this.id = id; }
        int getX() { return x; }
        int getY() { return y; }
        @Override public String toString() { return "#" + id; }
    }

    /** IsoMetaGrid.checkVehiclesZones, line for line (debug line left out: it only prints). */
    static void game(ArrayList<Z> vehiclesZones) {
        int i = 0;
        while (i < vehiclesZones.size()) {
            boolean keep = true;
            for (int j = 0; j < i; j++) {
                Z a = vehiclesZones.get(i), b = vehiclesZones.get(j);
                if (a.getX() == b.getX() && a.getY() == b.getY() && a.h == b.h && a.w == b.w) {
                    keep = false;
                    break;
                }
            }
            if (keep) i++;
            else vehiclesZones.remove(i);
        }
    }

    static void check(String what, List<Z> zones) {
        ArrayList<Z> expected = new ArrayList<>(zones);
        game(expected);
        List<Z> got = WorldLoad.dedupeVehicleZones(zones, z -> new WorldLoad.Key(z.getX(), z.getY(), z.h, z.w), false);
        boolean same = got != null && got.size() == expected.size();
        for (int k = 0; same && k < got.size(); k++) same = got.get(k) == expected.get(k);
        if (!same) {
            failures++;
            System.out.println("DIFFERENT vehicle zones, " + what + "\n  game: " + expected + "\n  fast: " + got);
        }
        // with the game's debug log on, a list with duplicates must go back to the game
        boolean hasDuplicates = expected.size() != zones.size();
        List<Z> debug = WorldLoad.dedupeVehicleZones(zones, z -> new WorldLoad.Key(z.getX(), z.getY(), z.h, z.w), true);
        if (hasDuplicates != (debug == null)) {
            failures++;
            System.out.println("WRONG debug hand-back, " + what + ": duplicates " + hasDuplicates + ", handed back " + (debug == null));
        }
    }

    public static void main(String[] a) {
        check("empty", List.of());
        check("one", List.of(new Z(1, 2, 3, 4, 0)));
        check("same x,y,w,h twice", List.of(new Z(1, 2, 3, 4, 0), new Z(1, 2, 3, 4, 1)));
        check("w and h swapped are different", List.of(new Z(1, 2, 3, 4, 0), new Z(1, 2, 4, 3, 1)));
        check("three copies apart", List.of(new Z(5, 5, 1, 1, 0), new Z(6, 5, 1, 1, 1), new Z(5, 5, 1, 1, 2),
            new Z(7, 7, 2, 2, 3), new Z(5, 5, 1, 1, 4)));
        Random r = new Random(42);
        int lists = 0;
        for (int round = 0; round < 400; round++) {
            int n = r.nextInt(round < 300 ? 60 : 3000);
            int range = 1 + r.nextInt(round % 4 == 0 ? 3 : 20); // small ranges: many duplicates
            List<Z> zones = new ArrayList<>(n);
            for (int k = 0; k < n; k++) {
                zones.add(new Z(r.nextInt(range) - range / 2, r.nextInt(range), r.nextInt(3), r.nextInt(3), k));
            }
            check("random list " + round, zones);
            lists++;
        }
        System.out.println("vehicle zones: " + (lists + 5) + " lists compared");

        // 2. ClosestSelectionType getClosest: one pass vs the game's sort, all three modes
        int compared = 0;
        double[] odd = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0, 0.0, 1e308, -1e308, 1e-300};
        for (int round = 0; round < 20000; round++) {
            int n = 1 + r.nextInt(round % 10 == 0 ? 3 : 40);
            List<zombie.iso.worldgen.zombie.Coord> pts = new ArrayList<>(n);
            for (int k = 0; k < n; k++) {
                double px = round % 7 == 0 && r.nextInt(5) == 0 ? odd[r.nextInt(odd.length)] : r.nextInt(round % 3 == 0 ? 4 : 1000) / 2.0;
                double py = round % 11 == 0 && r.nextInt(5) == 0 ? odd[r.nextInt(odd.length)] : r.nextDouble() * 500;
                pts.add(new zombie.iso.worldgen.zombie.Coord(px, py));
            }
            double qx = r.nextDouble() * 1000, qy = r.nextDouble() * 500;
            for (int mode = 1; mode <= 3; mode++) {
                String g, f;
                try { g = Double.toString(WorldLoad.gameClosest(mode, qx, qy, pts)); } catch (RuntimeException e) { g = "throws " + e.getClass().getSimpleName(); }
                try { f = Double.toString(WorldLoad.closest(mode, qx, qy, pts)); } catch (RuntimeException e) { f = "throws " + e.getClass().getSimpleName(); }
                if (!g.equals(f)) {
                    if (failures++ < 10) System.out.println("DIFFERENT closest, mode " + mode + " points " + pts + ": game " + g + ", fast " + f);
                }
                compared++;
            }
        }
        System.out.println("zombie-noise closest points: " + compared + " searches compared (NaN, infinities, ties, short lists)");

        // 3. room positions: roomIndexOf vs ArrayList.indexOf (Object's equals, as RoomDef has)
        int asks = 0;
        for (int round = 0; round < 2000; round++) {
            WorldLoad.roomIndexReset();
            int n = r.nextInt(60);
            Object[] pool = new Object[1 + r.nextInt(40)];
            for (int k = 0; k < pool.length; k++) pool[k] = new Object();
            ArrayList<Object> list = new ArrayList<>();
            for (int k = 0; k < n; k++) list.add(r.nextInt(20) == 0 ? null : pool[r.nextInt(pool.length)]);
            for (int k = 0; k < 30; k++) {
                Object o = r.nextInt(10) == 0 ? null : r.nextInt(8) == 0 ? new Object() : pool[r.nextInt(pool.length)];
                if (WorldLoad.roomIndexOf(list, o) != list.indexOf(o)) {
                    if (failures++ < 10) System.out.println("DIFFERENT room index in round " + round);
                }
                asks++;
            }
        }
        System.out.println("room-id check: " + asks + " positions compared with ArrayList.indexOf");
        System.out.println(failures == 0 ? "WORLD LOAD SAME" : failures + " WORLD LOAD DIFFERENCES");
        System.exit(failures == 0 ? 0 : 1);
    }
}
