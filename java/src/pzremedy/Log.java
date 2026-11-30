package pzremedy;

import java.util.List;

/** One prefix for every PZRemedy line, so the console shows where it acted. */
final class Log {
    private Log() {}

    /** Lines printed before the game's log is set up do not reach console.txt; keep them for the summary. */
    private static final java.util.List<String> EARLY = new java.util.ArrayList<>();
    private static boolean early = true;

    static synchronized void info(String msg) {
        System.out.println("[PZRemedy] " + msg);
        System.out.flush(); // a server's output may sit in a buffer while it is idle
        if (early && EARLY.size() < 40) EARLY.add(msg);
    }

    private static int verboseLines;

    /** Detail for verbose=true: every decision and hand-back (at most 400 lines a session). */
    static void verbose(String msg) {
        if (!Settings.verbose()) return;
        synchronized (Log.class) {
            if (verboseLines++ == 400) {
                info("verbose: 400 lines reached, the rest of this session's detail is left out");
                return;
            }
            if (verboseLines > 400) return;
        }
        info("verbose: " + msg);
    }

    /** The lines printed so far, once (for the main-menu summary). */
    static synchronized List<String> takeEarly() {
        early = false;
        List<String> out = new java.util.ArrayList<>(EARLY);
        EARLY.clear();
        return out;
    }
}
