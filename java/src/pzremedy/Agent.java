package pzremedy;

import java.lang.instrument.Instrumentation;

/**
 * Stand-alone mode, for games without ZombieBuddy (it also works alongside it). Started by
 * the JVM option -javaagent:path/to/PZRemedy.jar, which tools/install_agent.py adds to
 * ProjectZomboid64.json. It adds one call at the start of each method PZRemedy speeds up
 * (see AgentTransformer). Most game classes are not loaded yet; the few that already are
 * (ZombieBuddy's start-up can load some before this agent runs) are retransformed once.
 *
 * An exception thrown out of premain stops the JVM, so nothing here may throw: whatever goes
 * wrong, the game starts without PZRemedy.
 */
public final class Agent {
    private Agent() {}

    public static void premain(String args, Instrumentation inst) {
        try {
            start(inst);
        } catch (Throwable t) {
            try {
                System.out.println("[PZRemedy] Java agent not started (" + t + "); the game runs without it");
            } catch (Throwable ignored) {
                // nothing left to do
            }
        }
    }

    private static volatile Instrumentation INST;
    private static final java.util.Set<String> CAUGHT_UP = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * A target class can load without this agent seeing it: the JVM does not hand a class to an
     * agent's transformer while that transformer is busy with another class on the same thread.
     * This finds target classes that are loaded but were never seen, and rewrites them now through
     * the retransform path (the same as for classes loaded before the agent). Cheap; safe to call
     * more than once.
     */
    static void catchUp(String when) {
        Instrumentation inst = INST;
        if (inst == null) return;
        try {
            java.util.List<Class<?>> missed = new java.util.ArrayList<>();
            java.util.Set<String> names = new java.util.HashSet<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                String n = c.getName().replace('.', '/');
                if (AgentTransformer.TARGETS.contains(n) && !AgentTransformer.SEEN.contains(n)
                    && CAUGHT_UP.add(n) && inst.isModifiableClass(c)) {
                    missed.add(c);
                    names.add(n);
                }
            }
            if (missed.isEmpty()) return;
            Log.info("loaded without passing through PZRemedy (" + when + "), rewriting now: " + names);
            inst.retransformClasses(missed.toArray(new Class<?>[0])); // the transformer is retransform-capable
        } catch (Throwable t) {
            Log.info("could not rewrite classes that loaded unseen: " + t);
        }
    }

    /**
     * Servers have no main menu and may never call loadModPackFiles, so the catch-up also runs on a
     * timer: every 3 seconds for the first 15 minutes, then the thread ends. Each run is one look at
     * the loaded classes (milliseconds).
     */
    private static void startCatchUpWatch() {
        Thread t = new Thread(() -> {
            long end = System.nanoTime() + 15L * 60 * 1_000_000_000L;
            try {
                while (System.nanoTime() < end) {
                    Thread.sleep(3000);
                    if (CAUGHT_UP.size() + AgentTransformer.SEEN.size() >= AgentTransformer.TARGETS.size()
                        && AgentTransformer.TARGETS.stream().allMatch(n -> CAUGHT_UP.contains(n) || AgentTransformer.SEEN.contains(n))) {
                        return; // every target has been handled
                    }
                    catchUp("found by the start-up watch");
                }
                ReadAhead.clear(); // start-up is over: drop any read-ahead nobody asked for
            } catch (InterruptedException e) {
                // the JVM is ending
            }
        }, "PZRemedy-catch-up");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void start(Instrumentation inst) {
        if (Hooks.OFF) {
            Log.info("Java agent loaded but turned off; it changes nothing. " + Settings.describe());
            return;
        }
        System.setProperty(Hooks.AGENT_PROPERTY, "1");
        INST = inst;
        // Retransform-capable: when ZombieBuddy or another agent retransforms a class later (to add its own
        // patch), the JVM starts again from the original class file and runs only retransform-capable
        // transformers. Registered this way, PZRemedy's change is made again each time instead of being lost.
        // Fingerprints are per method, so a method another mod changed is still left alone.
        inst.addTransformer(new AgentTransformer(), true);
        startCatchUpWatch();
        Hooks.announce("as a Java agent (folder scan from game start, Viewpoint pack paths)");
        try {
            java.util.List<Class<?>> loaded = new java.util.ArrayList<>();
            java.util.Set<String> names = new java.util.HashSet<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                String n = c.getName().replace('.', '/');
                if (AgentTransformer.TARGETS.contains(n) && inst.isModifiableClass(c)) {
                    loaded.add(c);
                    names.add(n);
                    CAUGHT_UP.add(n);
                }
            }
            if (!loaded.isEmpty()) {
                Log.info("already loaded before the agent started, rewriting now: " + names);
                inst.retransformClasses(loaded.toArray(new Class<?>[0]));
            }
        } catch (Throwable t) {
            Log.info("could not rewrite classes loaded before the agent: " + t);
        }
    }
}
