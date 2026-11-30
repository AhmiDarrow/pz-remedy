package pzremedy;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * ZombieBuddy 2.3.4 applies each Java mod's patches as soon as that mod loads: a new
 * ByteBuddy transformer, then a retransformation of every already-loaded class it targets.
 * Every transformer stays registered, so each retransformation re-runs all earlier mods'
 * transformers too. With 27 Java mods, IsoGameCharacter is rebuilt 44 times, IsoPlayer 21,
 * Viewpoint's Shaders 41.
 *
 * While ZombieBuddy loads Java mods at start-up, this puts a stand-in for its Instrumentation
 * in Loader.g_instrumentation that only remembers which classes to retransform. Everything
 * else goes straight through, so transformers are registered at the same moment as before.
 * When mod loading ends (ZomboidFileSystem.loadModPackFiles, which the game calls right after
 * loading mods), each remembered class is retransformed once. All transformers are registered
 * by then, and retransformation always starts from a class's original bytes and runs every
 * transformer in registration order, so each class ends up with the same code as after
 * ZombieBuddy's own last retransformation of it (tests/run_tests.py, check 3).
 *
 * What does change: from the moment batching starts until mod loading ends, classes that were
 * already loaded run without the patches added in that window. Java mods' Main methods run in
 * that window, and so does the game's own per-mod file indexing. ZombieBuddy already runs each
 * mod's Main before that mod's own patches, so a mod only notices if its Main relies on an
 * earlier mod's patch to an already-loaded class. Classes that load in the window get every
 * registered patch as they load, as before.
 *
 * Limits, so nothing can stay waiting: only the first mod loading of a session (start-up), not
 * on a dedicated server, only ZombieBuddy versions in KNOWN_ZB. Waiting patches are applied at
 * the latest when the main menu opens, or 5 minutes after the first one was held back.
 * zbbatch=false in PZRemedy.properties (or -Dpzremedy.zbbatch=false) turns this off.
 */
final class ZbBatch {
    private ZbBatch() {}

    static final boolean ON = Settings.on("zbbatch");

    /** ZombieBuddy versions whose patch loading was checked to work this way. */
    static final Set<String> KNOWN_ZB = Set.of("2.3.4");

    /**
     * Classes whose retransformation is never held back: the ones holding PZRemedy's own
     * "mod loading ended" and "main menu" hooks, which must work before the batch is applied.
     */
    private static final Set<String> PASS_THROUGH = Set.of(
        "zombie.ZomboidFileSystem", "zombie.gameStates.MainScreenState");

    private static final long WATCHDOG_MS = 300_000;

    private static boolean started;          // batching is tried once per session
    private static Field field;
    private static Instrumentation original; // non-null while batching
    private static final Set<Class<?>> PENDING = new LinkedHashSet<>();
    private static int requests;
    private static Thread watchdog;
    static volatile String lastReport = "ZombieBuddy patching: not batched";

    /** Before ZombieBuddy loads Java mods at start-up. */
    static synchronized void begin() {
        if (!ON || started) return;
        started = true;
        try {
            if (dedicatedServer()) {
                lastReport = "ZombieBuddy patching: not batched on a dedicated server";
                return;
            }
            Class<?> zb = Class.forName("me.zed_0xff.zombie_buddy.ZombieBuddy", false, ClassLoader.getSystemClassLoader());
            String version = String.valueOf(zb.getMethod("getVersion").invoke(null));
            if (!KNOWN_ZB.contains(version)) {
                lastReport = "ZombieBuddy patching: not batched (ZombieBuddy " + version + " was not checked)";
                Log.info("ZombieBuddy " + version + " is not a version PZRemedy was checked against: its patching is left as it is");
                return;
            }
            Class<?> loader = Class.forName("me.zed_0xff.zombie_buddy.Loader", false, ClassLoader.getSystemClassLoader());
            Field f = loader.getDeclaredField("g_instrumentation");
            f.setAccessible(true);
            Object current = f.get(null);
            if (!(current instanceof Instrumentation inst) || Proxy.isProxyClass(current.getClass())) return;
            field = f;
            original = inst;
            requests = 0;
            PENDING.clear();
            f.set(null, Proxy.newProxyInstance(ZbBatch.class.getClassLoader(),
                new Class<?>[]{Instrumentation.class}, new Deferring(inst)));
        } catch (ClassNotFoundException e) {
            // no ZombieBuddy: nothing to batch
        } catch (Throwable t) {
            original = null;
            Log.info("ZombieBuddy patching left as it is (ZombieBuddy changed?): " + t);
        }
    }

    private static boolean dedicatedServer() {
        try {
            Class<?> gs = Class.forName("zombie.network.GameServer", false, ClassLoader.getSystemClassLoader());
            if (gs.getField("server").getBoolean(null)) return true;
        } catch (Throwable ignored) {
            // not loaded yet or changed: look at the command line instead
        }
        String cmd = System.getProperty("sun.java.command", "");
        return cmd.contains("zombie.network.GameServer") || "true".equals(System.getProperty("server"));
    }

    private static synchronized boolean isDeferring() {
        return original != null;
    }

    /** ZombieBuddy has loaded the Java mods: one retransformation per class. */
    static void end() {
        Instrumentation inst;
        Class<?>[] classes;
        int asked;
        synchronized (ZbBatch.class) {
            if (original == null) return;
            inst = original;
            try {
                field.set(null, inst);
            } catch (Throwable t) {
                Log.info("could not give ZombieBuddy its Instrumentation back: " + t);
            }
            original = null;
            if (watchdog != null) {
                watchdog.interrupt();
                watchdog = null;
            }
            classes = PENDING.toArray(new Class<?>[0]);
            asked = requests;
            PENDING.clear();
        }
        if (classes.length == 0) {
            lastReport = "ZombieBuddy patching: nothing was held back";
            return;
        }
        long t0 = System.nanoTime();
        List<String> failed = new ArrayList<>();
        try {
            inst.retransformClasses(classes);
        } catch (Throwable all) {
            // one bad class fails the whole call: do them one by one so the rest still apply
            for (Class<?> c : classes) {
                try {
                    inst.retransformClasses(c);
                } catch (Throwable t) {
                    failed.add(c.getName() + " (" + t + ")");
                }
            }
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        lastReport = "ZombieBuddy patching: " + asked + " class retransformations asked for, done as one pass over "
            + classes.length + " classes in " + ms + " ms" + (failed.isEmpty() ? "" : "; failed: " + failed);
        Log.info(lastReport);
        if (Settings.verbose()) {
            List<String> names = new ArrayList<>();
            for (Class<?> c : classes) names.add(c.getName());
            Log.verbose("ZombieBuddy patching: classes rebuilt once: " + names);
        }
    }

    /** Holds classes back, unless batching ended meanwhile: then false, and the caller retransforms them now. */
    private static synchronized boolean remember(Class<?>[] classes) {
        if (original == null) return false;
        if (classes.length == 0) return true;
        requests += classes.length;
        Collections.addAll(PENDING, classes);
        if (watchdog == null) {
            // counted from the first held-back patch, so time in ZombieBuddy's approval dialog does not count
            Thread w = new Thread(() -> {
                try {
                    Thread.sleep(WATCHDOG_MS);
                } catch (InterruptedException e) {
                    return;
                }
                Log.info("ZombieBuddy patching: mod loading did not end within 5 minutes; applying the patches now");
                end();
            }, "PZRemedy-batch-watchdog");
            w.setDaemon(true);
            watchdog = w;
            w.start();
        }
        return true;
    }

    private record Deferring(Instrumentation inst) implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] args) throws Throwable {
            if (m.getName().equals("retransformClasses") && args != null && args.length == 1
                    && args[0] instanceof Class<?>[] classes && isDeferring()) {
                List<Class<?>> now = new ArrayList<>();
                List<Class<?>> later = new ArrayList<>();
                for (Class<?> c : classes) {
                    if (c == null) throw new NullPointerException();
                    if (!inst.isModifiableClass(c)) throw new java.lang.instrument.UnmodifiableClassException(c.getName());
                    (PASS_THROUGH.contains(c.getName()) ? now : later).add(c);
                }
                // checked and recorded under one lock: if end() ran in between, nothing is held back
                if (!remember(later.toArray(new Class<?>[0]))) now.addAll(later);
                if (!now.isEmpty()) inst.retransformClasses(now.toArray(new Class<?>[0]));
                return null;
            }
            switch (m.getName()) {
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return "PZRemedy batching " + inst;
                default:
                    try {
                        return m.invoke(inst, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
            }
        }
    }
}
