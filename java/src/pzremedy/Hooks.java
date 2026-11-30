package pzremedy;

import java.io.File;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The entry points both front ends call: the ZombieBuddy patches in pzremedy.zb and the
 * Java agent's injected calls (see AgentTransformer). Each returns "not handled" (false or
 * null) whenever it is turned off, unsure, failing, or facing code it was not checked against
 * (see {@link Fingerprint}), and the game's or mod's own code then runs. Nothing here may
 * throw into the game: every entry point catches everything.
 *
 * Switches: see {@link Settings} (PZRemedy.properties in the Zomboid folder, or JVM options).
 */
public final class Hooks {
    private Hooks() {}

    static final boolean OFF = !Settings.enabled();
    static final boolean SCAN = Settings.on("scan");
    static final boolean PACKPATH = Settings.on("packpath");

    static final String SEARCH_DESC = "(Ljava/io/File;)V";
    static final String RELATIVE_DESC = "(Ljava/net/URI;Ljava/lang/String;)Ljava/lang/String;";
    static final String REAL_DESC = "(Ljava/nio/file/Path;)Ljava/nio/file/Path;";

    /**
     * Set by the Java agent. A system property, not a field: ZombieBuddy may load its own copy
     * of these classes, and both copies must agree that the agent does the work.
     */
    static final String AGENT_PROPERTY = "pzremedy.agent";

    static boolean agent() {
        return System.getProperty(AGENT_PROPERTY) != null;
    }

    private static Field loadListField;
    private static volatile Boolean scanOk;   // null = not decided yet
    private static volatile Boolean packOk;

    public static boolean viaZombieBuddy() {
        return !agent();
    }

    private static void off(String what, Throwable t) {
        Log.info(what + " turned off after an unexpected error: " + t);
    }

    /** ZomboidFileSystem.searchFolders(File). true = done, skip the game's code. */
    @SuppressWarnings("unchecked")
    public static boolean searchFolders(Object zfs, File fo) {
        if (!SCAN || zfs == null || fo == null || scanOk == Boolean.FALSE) return false;
        try {
            if (scanOk == null) {
                Class<?> c = zfs.getClass();
                boolean ok = Fingerprint.known(c, "searchFolders", SEARCH_DESC)
                    && Fingerprint.known(c, "getRelativeFile", RELATIVE_DESC)
                    && !zombieBuddyHidesFolders();
                Field f = c.getDeclaredField("loadList");
                f.setAccessible(true);
                loadListField = f;
                scanOk = ok;
                if (!ok) return false;
            }
            List<String> loadList = (List<String>) loadListField.get(zfs);
            return FastScan.searchFolders(loadList, fo, Hooks::frameReady);
        } catch (Throwable t) {
            scanOk = false;
            off("fast folder scan", t);
            return false;
        }
    }

    /**
     * ZombieBuddy's experimental mode (its "experimental" agent argument) hides .git, tmp and
     * similar folders by skipping them in each searchFolders call. PZRemedy lists a whole tree in
     * one call, so it leaves the scan to the game then.
     */
    private static boolean zombieBuddyHidesFolders() {
        try {
            Class<?> agent = Class.forName("me.zed_0xff.zombie_buddy.Agent", false, ClassLoader.getSystemClassLoader());
            Object args = agent.getField("arguments").get(null);
            if (args instanceof Map<?, ?> m && m.containsKey("experimental")) {
                Log.info("ZombieBuddy runs its experimental folder hiding: the folder scan is left to the game");
                return true;
            }
        } catch (ClassNotFoundException e) {
            return false; // no ZombieBuddy
        } catch (Throwable t) {
            Log.info("cannot tell whether ZombieBuddy hides folders (" + t + "): the folder scan is left to the game");
            return true; // cannot tell: be careful
        }
        return false;
    }

    private static volatile boolean frameReadyBroken;

    /** What the game's scan does between files: keeps keyboard input alive during long loads. */
    private static void frameReady() {
        if (frameReadyBroken) return;
        try {
            if (!zombie.network.GameServer.server) {
                zombie.core.Core core = zombie.core.Core.getInstance();
                if (core != null) core.DoFrameReady();
            }
        } catch (Throwable t) {
            frameReadyBroken = true; // outside a running game (tests)
        }
    }

    /** ZomboidFileSystem.getRelativeFile(URI, String). null = let the game do it. */
    public static String relativeFile(URI root, String path) {
        // only files the fast scan just listed are answered, so this follows scanOk
        if (!SCAN || scanOk != Boolean.TRUE) return null;
        try {
            return FastScan.relativeFile(root, path);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** viewpoint.platform.PackPath.real(Path). null = let Viewpoint do it. */
    public static Path packReal(Path path) {
        if (!PACKPATH || packOk == Boolean.FALSE) return null;
        try {
            if (packOk == null) {
                // the caller is PackPath.real itself (our call sits at its start)
                Class<?> packPath = WALKER.walk(s -> s.map(StackWalker.StackFrame::getDeclaringClass)
                    .filter(c -> c.getName().equals("viewpoint.platform.PackPath")).findFirst().orElse(null));
                packOk = packPath != null && Fingerprint.known(packPath, "real", REAL_DESC);
                if (!packOk) return null;
            }
            return FastReal.real(path);
        } catch (Throwable t) {
            packOk = false;
            off("Viewpoint pack-path cache", t);
            return null;
        }
    }

    static final boolean SCRIPTS = Settings.on("scripts");
    static final boolean LUA = Settings.on("lua");
    static final String TOKENS_DESC = "(Ljava/lang/String;)Ljava/util/ArrayList;";
    static final String LUA_SEARCH_DESC = "(Ljava/net/URI;Ljava/io/File;)V";
    private static volatile Boolean tokensOk, luaOk;
    static final java.util.concurrent.atomic.LongAdder TOKENIZED = new java.util.concurrent.atomic.LongAdder(),
        LUA_SCANS = new java.util.concurrent.atomic.LongAdder();

    /** ScriptParser.parseTokens(String). null = let the game do it. */
    public static java.util.ArrayList<String> parseTokens(String text) {
        if (!SCRIPTS || text == null || tokensOk == Boolean.FALSE) return null;
        try {
            if (tokensOk == null) tokensOk = Fingerprint.known(zombie.scripting.ScriptParser.class, "parseTokens", TOKENS_DESC);
            if (!tokensOk) return null;
            TOKENIZED.increment();
            return ScriptText.parseTokens(text);
        } catch (Throwable t) {
            tokensOk = false;
            off("script tokenizer", t);
            return null;
        }
    }

    /** LuaManager.searchFolders(URI, File). true = done, skip the game's code. */
    public static boolean luaSearchFolders(URI base, File fo) {
        if (!LUA || base == null || fo == null || luaOk == Boolean.FALSE) return false;
        try {
            if (luaOk == null) {
                luaOk = Fingerprint.known(zombie.Lua.LuaManager.class, "searchFolders", LUA_SEARCH_DESC);
                if (agent()) Agent.catchUp("when Lua started loading");
            }
            List<String> loadList = zombie.Lua.LuaManager.loadList;
            boolean done = luaOk && loadList != null && LuaScan.searchFolders(loadList, base, fo);
            if (done) LUA_SCANS.increment();
            return done;
        } catch (Throwable t) {
            luaOk = false;
            off("Lua folder scan", t);
            return false;
        }
    }

    static final boolean VEHICLE_ZONES = Settings.on("vehiclezones");
    private static volatile Boolean vehicleOk;

    /** IsoMetaGrid.checkVehiclesZones(). true = done, skip the game's code. */
    public static boolean vehicleZones(Object grid) {
        if (!VEHICLE_ZONES || !(grid instanceof zombie.iso.IsoMetaGrid g) || vehicleOk == Boolean.FALSE) return false;
        try {
            if (vehicleOk == null) vehicleOk = Fingerprint.known(zombie.iso.IsoMetaGrid.class, "checkVehiclesZones", "()V");
            return vehicleOk && WorldLoad.checkVehiclesZones(g);
        } catch (Throwable t) {
            vehicleOk = false;
            off("one-pass vehicle zone check", t);
            return false;
        }
    }

    static final boolean COLLISION = Settings.on("collision");
    /** Test switch (-Dpzremedy.test.verify=true): compute PZRemedy's and the game's answers, count differences, use the game's. */
    static final boolean VERIFY = Boolean.getBoolean("pzremedy.test.verify");
    private static volatile boolean collisionBroken;

    /**
     * Replaces LotHeader.getZombieIntensityForChunk inside MapCollisionData.init only (the agent swaps
     * that one call; the method was fingerprint-checked first). Same answer; any error hands every
     * later call back to the game's method.
     */
    public static int zombieIntensityForChunk(zombie.iso.LotHeader h, int x, int y) {
        if (!collisionBroken) {
            try {
                if (VERIFY) {
                    int fast = WorldLoad.zombieIntensityForChunk(h, x, y);
                    int game = zombie.iso.LotHeader.getZombieIntensityForChunk(h, x, y);
                    WorldLoad.verified.increment();
                    if (fast != game && WorldLoad.mismatches.sum() < 20) {
                        Log.info("TEST: zombie intensity differs at cell " + h.cellX + "," + h.cellY + " chunk " + x + "," + y
                            + ": PZRemedy " + fast + ", game " + game);
                    }
                    if (fast != game) WorldLoad.mismatches.increment();
                    return game;
                }
                return WorldLoad.zombieIntensityForChunk(h, x, y);
            } catch (NullPointerException e) {
                throw e; // the game's own method failing the same way (see WorldLoad)
            } catch (Throwable t) {
                collisionBroken = true;
                off("collision-map setup", t);
            }
        }
        return zombie.iso.LotHeader.getZombieIntensityForChunk(h, x, y);
    }

    static final boolean LOTHEADERS = Settings.on("lotheaders");
    private static volatile boolean lotHeadersBroken;

    /** MapFiles.getLotHeader(int, int). null = let the game do it (it then returns the same). */
    public static zombie.iso.LotHeader lotHeader(Object mapFiles, int x, int y) {
        if (lotHeadersBroken || !(mapFiles instanceof zombie.iso.MapFiles mf)) return null;
        try {
            return WorldLoad.lotHeader(mf, x, y);
        } catch (Throwable t) {
            lotHeadersBroken = true;
            off("lot-header lookup", t);
            return null;
        }
    }

    static final boolean ZOMBIE_NOISE = Settings.on("zombienoise");
    private static volatile boolean closestBroken;

    /** Whether ClosestSelectionType.getClosest should be answered here (the agent checked both fingerprints). */
    public static boolean closestReady() {
        return ZOMBIE_NOISE && !closestBroken;
    }

    /** ClosestSelectionType$mode.getClosest(x, y, points). Any error goes back to the game's algorithm for good. */
    public static double closest(int mode, double x, double y, java.util.List<zombie.iso.worldgen.zombie.Coord> points) {
        if (!closestBroken) {
            try {
                return WorldLoad.closest(mode, x, y, points);
            } catch (Throwable t) {
                closestBroken = true;
                off("zombie-noise closest points", t);
            }
        }
        return WorldLoad.gameClosest(mode, x, y, points);
    }

    private static volatile boolean noiseBroken;

    public static boolean voronoiReady() {
        return ZOMBIE_NOISE && !noiseBroken;
    }

    /**
     * ZombieVoronoi.evaluateNoise, called with the instance's own fields (the agent passes them). On an
     * error this call and every later one rebuild the points the game's way, without reuse.
     */
    public static double voronoiNoise(long seed, int numberPoints, zombie.iso.worldgen.zombie.ClosestSelection closest,
                                      double x, double y, java.util.Random random,
                                      java.util.List<zombie.iso.worldgen.zombie.Coord> list) {
        try {
            if (!noiseBroken) return WorldLoad.voronoiNoise(seed, numberPoints, closest, x, y, random, list, true);
        } catch (Throwable t) {
            noiseBroken = true;
            off("zombie-noise point sets", t);
        }
        // the game's own steps, without reuse (an error here is the game's own error)
        return WorldLoad.voronoiNoise(seed, numberPoints, closest, x, y, random, list, false);
    }

    static final boolean READ_AHEAD = Settings.on("readahead");
    private static volatile boolean readAheadBroken;

    /**
     * Files.readAllBytes inside NetChecksum$Checksummer.addFile only (the agent swaps that one call in the
     * fingerprint-checked method). An I/O error is the game's own (the file is then read the normal way
     * and fails the same way); anything else turns the read-ahead off for good.
     */
    public static byte[] checksumBytes(java.nio.file.Path path) throws java.io.IOException {
        if (READ_AHEAD && !readAheadBroken) {
            try {
                return ReadAhead.readAllBytes(path);
            } catch (java.io.IOException e) {
                throw e;
            } catch (Throwable t) {
                readAheadBroken = true;
                off("checksum read-ahead", t);
            }
        }
        return java.nio.file.Files.readAllBytes(path);
    }

    static final boolean ROOM_IDS = Settings.on("roomids");
    private static volatile boolean roomIdsBroken;

    public static void roomIndexReset() {
        try {
            WorldLoad.roomIndexReset();
        } catch (Throwable t) {
            roomIdsBroken = true;
            off("room-id check", t);
        }
    }

    /** ArrayList.indexOf inside BuildingRoomsEditor.checkBuildingAndRoomIDs(cell) only. */
    public static int roomIndexOf(java.util.ArrayList<?> list, Object o) {
        if (!roomIdsBroken) {
            try {
                return WorldLoad.roomIndexOf(list, o);
            } catch (NullPointerException e) {
                throw e; // the game's own indexOf on a missing list
            } catch (Throwable t) {
                roomIdsBroken = true;
                off("room-id check", t);
            }
        }
        return list.indexOf(o);
    }

    static final boolean ANIM_CACHE = Settings.on("animcache");
    private static volatile boolean animBroken;

    /** Start of FileTask_LoadAnimation.loadX: a scene rebuilt from the animation cache, or null (the game imports). */
    public static zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene animCached(String fileName,
            zombie.core.skinnedmodel.model.AnimationAsset anim) {
        if (!ANIM_CACHE || animBroken) return null;
        try {
            return AnimCache.cached(fileName, anim);
        } catch (Throwable t) {
            animBroken = true;
            off("animation cache", t);
            return null;
        }
    }

    /** ProcessedAiScene.process inside loadX: the game's own processing, then the result is kept. */
    public static zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene animProcessed(
            zombie.core.skinnedmodel.model.jassimp.ProcessedAiSceneParams params) {
        if (!ANIM_CACHE || animBroken) return zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene.process(params);
        return AnimCache.processed(params); // runs the game's process() first; its errors are the game's own
    }

    // ---- the world-load report ---------------------------------------------------------------

    private static final java.util.concurrent.atomic.AtomicInteger WORLD_LOADS = new java.util.concurrent.atomic.AtomicInteger();

    /** The world-load counters, in a fixed order (see worldCounts and the report). */
    private static long[] worldCounts() {
        return new long[] {WorldLoad.noiseSamples.sum(), WorldLoad.headerLookups.sum(), WorldLoad.intensityCalls.sum(),
            WorldLoad.vehicleChecks.sum(), WorldLoad.roomLookups.sum(), ReadAhead.asked.sum()};
    }

    private static volatile long[] lastReport;
    private static final long START_NANOS = System.nanoTime();

    /**
     * MapCollisionData.init starts, near the end of every world load (a server start, a join, a save
     * loading): one "world load" line with what each world-load fix did since the last such line.
     */
    public static void worldLoaded() {
        try {
            int load = WORLD_LOADS.incrementAndGet();
            if (load == 1) AnimCache.loadingOver(); // a server has loaded its animations by now
            long[] now = worldCounts(), before = lastReport == null ? new long[now.length] : lastReport;
            lastReport = now;
            long[] d = new long[now.length];
            for (int i = 0; i < d.length; i++) d[i] = now[i] - before[i];
            List<String> parts = new java.util.ArrayList<>();
            parts.add(state("zombie noise", ZOMBIE_NOISE, noiseBroken || closestBroken, d[0], d[0] + " samples"));
            parts.add(state("lot headers", LOTHEADERS, lotHeadersBroken, d[1], d[1] + " lookups"));
            parts.add(state("vehicle zones", VEHICLE_ZONES, vehicleOk == Boolean.FALSE, d[3], d[3] + " checks"));
            parts.add(state("room ids", ROOM_IDS, roomIdsBroken, d[4], d[4] + " lookups"));
            parts.add(state("checksum read-ahead", READ_AHEAD, readAheadBroken, d[5], d[5] + " reads"));
            if (zombie.network.GameClient.client) {
                parts.add("collision setup: not used by multiplayer clients");
            } else {
                parts.add(COLLISION ? (collisionBroken ? "collision setup: TURNED ITSELF OFF (see the lines above)"
                    : "collision setup: runs now") : "collision setup: off in the settings");
            }
            if (AnimCache.hits.sum() + AnimCache.misses.sum() > 0) parts.add(AnimCache.summary());
            Log.info("world load " + load + " (" + (System.nanoTime() - START_NANOS) / 1_000_000_000L + " s after start-up began): "
                + String.join("; ", parts));
        } catch (Throwable t) {
            Log.info("world-load report failed: " + t);
        }
    }

    /** One fix's line in the world-load report. */
    private static String state(String name, boolean on, boolean broken, long work, String what) {
        if (!on) return name + ": off in the settings";
        if (broken) return name + ": TURNED ITSELF OFF (see the lines above)";
        if (work > 0) return name + ": " + what;
        return name + ": not used (this load never called it, or another mod's version of the method ran)";
    }

    /** ZomboidFileSystem.loadMods(String) starts: ZombieBuddy is about to load Java mods. */
    public static void modsLoading() {
        try {
            FastReal.clear();
            ZbBatch.begin();
        } catch (Throwable t) {
            off("ZombieBuddy batching", t);
        }
    }

    /** ZombieBuddy has loaded the Java mods: apply the batched patches. */
    public static void modsLoaded() {
        try {
            if (agent()) Agent.catchUp("after the mods loaded");
            ZbBatch.end();
        } catch (Throwable t) {
            off("ZombieBuddy batching", t);
        }
    }

    private static volatile boolean reported;

    static boolean mainMenuSeen() {
        return reported;
    }

    /** Called when the main menu opens: one line with what PZRemedy did during start-up. */
    public static void mainMenu() {
        try {
            ZbBatch.end(); // safety net: never leave patches waiting past the main menu
            if (agent()) Agent.catchUp("at the main menu");
            ReadAhead.clear();
            FastReal.clear();
            if (reported) return;
            reported = true;
            for (String line : Log.takeEarly()) Log.info("earlier: " + line);
            Log.info("start-up: " + summary());
            Log.info("check: " + selfCheck());
            settingsFolderCheck();
        } catch (Throwable t) {
            off("start-up summary", t);
        }
    }

    /**
     * The settings file is looked for before the game knows its Zomboid folder. If the game ended up
     * using another folder (the -cachedir= launch option), say where the settings were read from
     * and how to point PZRemedy at the right file.
     */
    private static void settingsFolderCheck() {
        try {
            if (System.getProperty("pzremedy.config") != null) return;
            Path game = Path.of(zombie.ZomboidFileSystem.instance.getCacheDir()).toAbsolutePath().normalize();
            Path ours = Settings.zomboidFolder() == null ? null : Settings.zomboidFolder().toAbsolutePath().normalize();
            if (ours != null && !game.equals(ours)) {
                Path there = game.resolve("PZRemedy.properties");
                Log.info("note: settings were looked for in " + ours + ", but the game uses " + game
                    + (java.nio.file.Files.isRegularFile(there) ? " (a PZRemedy.properties there was NOT read)" : "")
                    + "; add -Dpzremedy.config=" + there + " to the launch options to use that file");
            }
        } catch (Throwable t) {
            // only a note; never matters to the game
        }
    }

    private static boolean present(String className) {
        try {
            Class.forName(className, false, ClassLoader.getSystemClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Why a fix did nothing: switched off by an update check, an error, or never reached. */
    private static String why(Boolean decided) {
        if (decided == Boolean.FALSE) return "turned itself off (the code it targets changed, or an error; see the lines above)";
        return "never ran (the game's method was not patched)";
    }

    /**
     * Which fixes did their work by the time the main menu opened. A fix that should have run but
     * did nothing is named, so a silent failure shows up in the log instead of only as a slower start.
     */
    static String selfCheck() {
        List<String> ok = new java.util.ArrayList<>();
        List<String> missing = new java.util.ArrayList<>();
        if (SCAN) {
            if (FastScan.walks.sum() > 0) ok.add("folder scan");
            else missing.add("folder scan: " + why(scanOk));
        }
        if (LUA) {
            if (LUA_SCANS.sum() > 0) ok.add("Lua folder scan");
            else missing.add("Lua folder scan: " + why(luaOk));
        }
        if (SCRIPTS) {
            if (TOKENIZED.sum() > 0) ok.add("script tokenizer");
            else missing.add("script tokenizer: " + why(tokensOk));
        }
        if (PACKPATH && present("viewpoint.platform.PackPath")) {
            if (FastReal.hits.sum() > 0) ok.add("Viewpoint pack paths");
            else missing.add("Viewpoint pack paths: " + why(packOk));
        }
        if (ZbBatch.ON && present("me.zed_0xff.zombie_buddy.ZombieBuddy")) {
            String r = ZbBatch.lastReport;
            if (r.contains("one pass") || r.contains("nothing was held back")) ok.add("ZombieBuddy batching");
            else if (r.contains("dedicated server")) ok.add("ZombieBuddy batching (off on servers, as designed)");
            else missing.add("ZombieBuddy batching: " + r);
        }
        if (missing.isEmpty()) return "all " + ok.size() + " fixes did their work " + ok;
        return "NOT ACTIVE: " + String.join("; ", missing) + (ok.isEmpty() ? "" : " | working: " + ok);
    }

    /** The summary line, for tests and tools. */
    public static String stats() {
        return summary();
    }

    static String summary() {
        return String.format("folder scan: %d folders, %d entries in %d ms (%d paths without a disk check); "
                + "Lua folder scans: %d; script texts: %d tokenized; "
                + "Viewpoint pack paths: %d answered, %d left to Viewpoint; %s",
            FastScan.walks.sum(), FastScan.files.sum(), FastScan.nanos.sum() / 1_000_000, FastScan.relHits.sum(),
            LUA_SCANS.sum(), TOKENIZED.sum(),
            FastReal.hits.sum(), FastReal.misses.sum(), ZbBatch.lastReport)
            + (WorldLoad.vehicleChecks.sum() + WorldLoad.intensityCalls.sum() + WorldLoad.headerLookups.sum()
                + WorldLoad.closestCalls.sum() + WorldLoad.roomLookups.sum() > 0
                ? "; " + WorldLoad.summary() : "")
            + (ReadAhead.asked.sum() > 0 ? "; " + ReadAhead.summary() : "")
            + (AnimCache.hits.sum() + AnimCache.misses.sum() > 0 ? "; " + AnimCache.summary() : "");
    }

    static void announce(String how) {
        Log.info((OFF ? "loaded " : "active ") + how + (OFF ? ", but turned off: it does nothing" : ""));
        Log.info(Settings.describe());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> Log.info(summary()), "PZRemedy-summary"));
    }
}
