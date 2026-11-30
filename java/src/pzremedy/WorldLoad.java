package pzremedy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * World-load work that the game does in quadratic time, done in linear time with the same result.
 * Used on servers, on clients joining a server, and in single player.
 */
final class WorldLoad {
    private WorldLoad() {}

    static final LongAdder vehicleChecks = new LongAdder(), vehicleZonesSeen = new LongAdder(),
        vehicleDuplicates = new LongAdder(), vehicleNanos = new LongAdder();

    /** The four values IsoMetaGrid.checkVehiclesZones compares: getX(), getY(), h, w. */
    record Key(int x, int y, int h, int w) {}

    /**
     * IsoMetaGrid.checkVehiclesZones: drops each vehicle zone whose (getX, getY, h, w) repeats a zone
     * before it, keeping the first, in list order. The game compares every zone with every zone before
     * it and the map-zone Lua runs it once per map folder; this keeps a set of the kept zones' keys.
     *
     * The game logs one line per dropped zone when it runs in debug mode. Then the game's own
     * method runs (false), so that log stays exactly the game's.
     *
     * @return the zones to keep, or null when the game's method must run instead
     */
    static <Z> List<Z> dedupeVehicleZones(List<Z> zones, java.util.function.Function<Z, Key> key, boolean debugLogOn) {
        int n = zones.size();
        HashMap<Key, Z> first = new HashMap<>(Math.max(16, n * 2));
        ArrayList<Z> kept = new ArrayList<>(n);
        for (Z z : zones) {
            if (first.putIfAbsent(key.apply(z), z) == null) kept.add(z);
            else if (debugLogOn) return null;
        }
        return kept;
    }

    /** The hook body: true = done, skip the game's method. */
    static boolean checkVehiclesZones(zombie.iso.IsoMetaGrid grid) {
        long t0 = System.nanoTime();
        ArrayList<zombie.iso.zones.VehicleZone> zones = grid.vehiclesZones;
        int before = zones.size();
        // the game's duplicate line goes through DebugLogStream.debuglnWithTraceOffset, which writes
        // only when the game runs in debug mode (Core.debug)
        boolean debug = zombie.core.Core.debug;
        List<zombie.iso.zones.VehicleZone> kept = dedupeVehicleZones(zones,
            z -> new Key(z.getX(), z.getY(), z.h, z.w), debug);
        if (kept == null) return false;
        if (kept.size() != before) {
            zones.clear();
            zones.addAll(kept);
        }
        vehicleChecks.increment();
        vehicleZonesSeen.add(before);
        vehicleDuplicates.add(before - kept.size());
        vehicleNanos.add(System.nanoTime() - t0);
        return true;
    }

    // ---- MapCollisionData.init: zombie intensity per chunk -----------------------------------

    static final LongAdder intensityCalls = new LongAdder(), intensityCells = new LongAdder(),
        verified = new LongAdder(), mismatches = new LongAdder();

    /** The cell whose lot headers were last looked up, per thread (init runs on one thread). */
    private static final class CellHeaders {
        zombie.iso.LotHeader cell;
        java.util.ArrayList<zombie.iso.MapFiles> list;
        zombie.iso.LotHeader[] headers = new zombie.iso.LotHeader[0];
        boolean[] looked = new boolean[0];
    }

    private static final ThreadLocal<CellHeaders> CELL = ThreadLocal.withInitial(CellHeaders::new);

    /**
     * LotHeader.getZombieIntensityForChunk(header, x, y), as MapCollisionData.init calls it: 1,024 times
     * per cell with the same header. The game finds the deciding map folder's lot header for the cell
     * again on every call (a thread-local name map and a file-name map); this finds it once per cell
     * and map folder. The 300x300-cell check and the intensity read are the game's own, per chunk.
     * The header lookup (MapFiles.getLotHeader) only reads, so asking once gives the same answer.
     * Anything unusual goes to the game's own method, which then behaves (and fails) exactly as before.
     */
    static int zombieIntensityForChunk(zombie.iso.LotHeader h, int x, int y) {
        if (h == null || x < 0 || y < 0 || x >= 32 || y >= 32 || h.mapFiles == null) {
            return zombie.iso.LotHeader.getZombieIntensityForChunk(h, x, y);
        }
        java.util.ArrayList<zombie.iso.MapFiles> list = zombie.iso.IsoLot.MapFiles;
        CellHeaders c = CELL.get();
        int n = list.size();
        if (c.cell != h || c.list != list || c.headers.length != n) {
            c.cell = h;
            c.list = list;
            if (c.headers.length != n) {
                c.headers = new zombie.iso.LotHeader[n];
                c.looked = new boolean[n];
            } else {
                java.util.Arrays.fill(c.headers, null);
                java.util.Arrays.fill(c.looked, false);
            }
            intensityCells.increment();
        }
        intensityCalls.increment();
        int cx300 = zombie.core.math.PZMath.fastfloor((float) (h.cellX * 256 + x * 8) / 300.0f);
        int cy300 = zombie.core.math.PZMath.fastfloor((float) (h.cellY * 256 + y * 8) / 300.0f);
        for (int i = h.mapFiles.priority; i < n; i++) {
            zombie.iso.MapFiles mf = list.get(i);
            if (!mf.bgHasCell300.getValue(cx300 - mf.minCell300X, cy300 - mf.minCell300Y)) continue;
            if (!c.looked[i]) {
                c.headers[i] = mf.getLotHeader(h.cellX, h.cellY);
                c.looked[i] = true;
            }
            zombie.iso.LotHeader lh = c.headers[i];
            if (lh == null) return zombie.iso.LotHeader.getZombieIntensityForChunk(h, x, y); // the game's NPE, as before
            return lh.getZombieIntensity(x + y * 32) & 255;
        }
        return -1;
    }

    // ---- MapFiles.getLotHeader: the lot-header file name per cell ---------------------------

    static final LongAdder headerLookups = new LongAdder();

    /** A cell position with a well-spread hash (31 * x + y). */
    private record Cell(int x, int y) {}

    /** "x_y.lotheader" per cell, exactly as the game formats it. Shared by all threads. */
    private static final java.util.concurrent.ConcurrentHashMap<Cell, String> NAMES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * MapFiles.getLotHeader(x, y), which the game calls for every chunk of every cell (collision setup,
     * zone indexing, the save file, lot loading). The game keeps each cell's file name in a
     * thread-local trove map keyed by (y << 32 | x); trove hashes a long as (int) (key ^ key >>> 32),
     * which is x ^ y, so a map's cells pile onto a few slots and every lookup probes long chains.
     * This keeps the same names in a map with a well-spread key, then reads the same header map.
     *
     * @return the header, or null to let the game's own method answer (a cell this map folder does
     *         not have, or a header not loaded: the game then returns the same null)
     */
    static zombie.iso.LotHeader lotHeader(zombie.iso.MapFiles mf, int x, int y) {
        if (!mf.hasCell(x, y)) return null;
        Cell key = new Cell(x, y);
        String name = NAMES.get(key);
        if (name == null) {
            name = String.format("%d_%d.lotheader", x, y); // the game's own formatting, default locale
            String had = NAMES.putIfAbsent(key, name);
            if (had != null) name = had;
        }
        headerLookups.increment();
        return mf.infoHeaders.get(name);
    }

    // ---- ZombieVoronoi: the closest points ----------------------------------------------------

    static final LongAdder closestCalls = new LongAdder();

    /**
     * ClosestSelectionType$1/$2/$3.getClosest(x, y, points), which the zombie-population noise calls
     * for every sample of every cell while the map loads (over half of the 8 loader threads' time on a
     * Real USA server). The game maps every point to its squared distance, sorts them all and takes
     * the smallest ($1), the second smallest ($2) or their difference ($3). This finds the two
     * smallest in one pass, ordered exactly as Double.compareTo orders them, with the same distance
     * arithmetic in the same order.
     */
    static double closest(int mode, double x, double y, java.util.List<zombie.iso.worldgen.zombie.Coord> points) {
        int n = points.size();
        if (n < (mode == 1 ? 1 : 2)) return gameClosest(mode, x, y, points); // the game's own failure
        double v0 = 0, v1 = 0;
        int seen = 0;
        for (zombie.iso.worldgen.zombie.Coord c : points) {
            double d = (x - c.x()) * (x - c.x()) + (y - c.y()) * (y - c.y());
            if (seen == 0) {
                v0 = d;
            } else if (seen == 1) {
                if (Double.compare(d, v0) < 0) { v1 = v0; v0 = d; } else v1 = d;
            } else if (Double.compare(d, v0) < 0) {
                v1 = v0;
                v0 = d;
            } else if (Double.compare(d, v1) < 0) {
                v1 = d;
            }
            seen++;
        }
        closestCalls.increment();
        return mode == 1 ? v0 : mode == 2 ? v1 : v1 - v0;
    }

    /** The game's getClosest, as it is in 42.22.2 (used for the cases PZRemedy leaves to it, and in tests). */
    static double gameClosest(int mode, double x, double y, java.util.List<zombie.iso.worldgen.zombie.Coord> points) {
        java.util.List<Double> d = points.stream()
            .map(c -> (x - c.x()) * (x - c.x()) + (y - c.y()) * (y - c.y())).sorted().toList();
        return mode == 1 ? d.get(0) : mode == 2 ? d.get(1) : d.get(1) - d.get(0);
    }

    // ---- ZombieVoronoi.evaluateNoise: the 3x3 point sets ---------------------------------------

    static final LongAdder noiseSamples = new LongAdder(), noiseReused = new LongAdder();

    /** The point set a thread built last: for which seed, point count and noise square. */
    private static final class LastPoints {
        boolean valid;
        long seed;
        int numberPoints, fx, fy;
        zombie.iso.worldgen.zombie.Coord[] points = new zombie.iso.worldgen.zombie.Coord[0];
    }

    private static final ThreadLocal<LastPoints> LAST_POINTS = ThreadLocal.withInitial(LastPoints::new);

    /**
     * ZombieVoronoi.evaluateNoise(x, y, random, list), 1,024 times per cell while the map loads. The game
     * clears the list and fills it with the random points of the 3x3 noise squares around (x, y): for each
     * square it seeds the Random from HashUtil.hash2D(seed, sx, sy) and draws numberPoints points. That set
     * depends only on (seed, numberPoints, floor(x), floor(y)), and neighbouring samples share it, so it is
     * kept from the last call on this thread and copied in, the same points in the same order. The Random
     * and the list are the caller's scratch objects for this one cell (ZombieVoronoi.evaluateCellNoise makes
     * them per cell and reads neither), so leaving the Random unseeded on a reuse changes nothing.
     */
    static double voronoiNoise(long seed, int numberPoints, zombie.iso.worldgen.zombie.ClosestSelection closest,
                               double x, double y, java.util.Random random,
                               java.util.List<zombie.iso.worldgen.zombie.Coord> list, boolean reuse) {
        list.clear();
        int fx = (int) Math.floor(x);
        int fy = (int) Math.floor(y);
        LastPoints last = LAST_POINTS.get();
        noiseSamples.increment();
        if (reuse && last.valid && last.seed == seed && last.numberPoints == numberPoints && last.fx == fx && last.fy == fy) {
            noiseReused.increment();
            java.util.Collections.addAll(list, last.points);
        } else {
            for (int dx = -1; dx <= 1; dx++) {
                int sx = fx + dx;
                for (int dy = -1; dy <= 1; dy++) {
                    int sy = fy + dy;
                    int hash = zombie.iso.worldgen.zombie.HashUtil.hash2D(seed, sx, sy);
                    random.setSeed(hash);
                    for (int k = 0; k < numberPoints; k++) {
                        list.add(new zombie.iso.worldgen.zombie.Coord(random.nextDouble() + sx, random.nextDouble() + sy));
                    }
                }
            }
            last.valid = false; // until the copy below is complete
            last.points = list.toArray(new zombie.iso.worldgen.zombie.Coord[0]);
            last.seed = seed;
            last.numberPoints = numberPoints;
            last.fx = fx;
            last.fy = fy;
            last.valid = true;
        }
        return closest.getClosest(x, y, list);
    }

    // ---- BuildingRoomsEditor.checkBuildingAndRoomIDs(cell): room positions ---------------------

    static final LongAdder roomLookups = new LongAdder();

    private static final class RoomIndex {
        java.util.ArrayList<?> list;
        java.util.IdentityHashMap<Object, Integer> first;
    }

    private static final ThreadLocal<RoomIndex> ROOM_INDEX = ThreadLocal.withInitial(RoomIndex::new);

    /** Called at the start of each checkBuildingAndRoomIDs(cell): forget the last cell's positions. */
    static void roomIndexReset() {
        RoomIndex r = ROOM_INDEX.get();
        r.list = null;
        r.first = null;
    }

    /**
     * list.indexOf(o) inside BuildingRoomsEditor.checkBuildingAndRoomIDs(cell), which asks it for every
     * room of every building of the cell (quadratic; about 12 s at a Real USA server start). The method
     * only reads the cell's room list, and RoomDef keeps Object's equals, so the first position of each
     * object is found once per cell, the same answer indexOf gives.
     */
    static int roomIndexOf(java.util.ArrayList<?> list, Object o) {
        if (o == null || list == null) return list == null ? ((java.util.ArrayList<?>) null).indexOf(o) : list.indexOf(o);
        RoomIndex r = ROOM_INDEX.get();
        if (r.list != list) {
            java.util.IdentityHashMap<Object, Integer> first = new java.util.IdentityHashMap<>(list.size() * 2);
            for (int i = 0; i < list.size(); i++) first.putIfAbsent(list.get(i), i);
            r.list = list;
            r.first = first;
        }
        roomLookups.increment();
        Integer i = r.first.get(o);
        return i == null ? -1 : i;
    }

    static String summary() {
        return String.format("vehicle zone checks: %d, %d zones looked at, %d duplicates dropped, %d ms; "
                + "zombie intensity at collision setup: %d chunks in %d cells",
            vehicleChecks.sum(), vehicleZonesSeen.sum(), vehicleDuplicates.sum(), vehicleNanos.sum() / 1_000_000,
            intensityCalls.sum(), intensityCells.sum())
            + String.format("; lot-header lookups: %d; zombie-noise closest-point searches: %d; zombie-noise samples: %d (point sets reused: %d); room-id check lookups: %d",
                headerLookups.sum(), closestCalls.sum(), noiseSamples.sum(), noiseReused.sum(), roomLookups.sum())
            + (verified.sum() > 0 ? String.format(" (TEST: %d compared with the game, %d different)", verified.sum(), mismatches.sum()) : "");
    }
}
