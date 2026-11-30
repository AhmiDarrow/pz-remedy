package pzremedy;

import java.util.ArrayList;

/**
 * A linear-time version of zombie.scripting.ScriptParser.parseTokens, which every script,
 * tile-geometry and attachment file goes through. It returns exactly what the game's own code
 * returns for every input (tests/run_tests.py checks it on every script file of the enabled mods
 * plus random input); only the work changes.
 *
 * parseTokens: the game cuts each top-level {...} block off the front of the text with
 * substring, copying the whole rest of the text each time; a module body with thousands of
 * items is copied thousands of times. Here the same search runs from an offset.
 *
 * ScriptParser.stripComments is left to the game and to PZO, whose one-pass version already
 * covers it: PZRemedy does not duplicate what other working mods do.
 */
final class ScriptText {
    private ScriptText() {}

    /** Same as ScriptParser.parseTokens(String). */
    static ArrayList<String> parseTokens(String s) {
        ArrayList<String> tokens = new ArrayList<>();
        int base = 0;
        while (true) {
            int depth = 0;
            int open = 0;
            int closed = 0;
            if (indexOf(s, '}', base, open + 1) == -1) break;
            do {
                open = indexOf(s, '{', base, open + 1);
                closed = indexOf(s, '}', base, closed + 1);
                if (closed < open && closed != -1 || open == -1) {
                    open = closed;
                    --depth;
                    continue;
                }
                closed = open;
                ++depth;
            } while (depth > 0);
            tokens.add(s.substring(base, base + open + 1).trim());
            base = base + open + 1;
        }
        String rest = s.substring(base).trim();
        if (!rest.isEmpty()) tokens.add(rest);
        return tokens;
    }

    /** s.substring(base).indexOf(c, from), without making the substring. */
    private static int indexOf(String s, char c, int base, int from) {
        int r = s.indexOf(c, base + Math.max(from, 0));
        return r < 0 ? -1 : r - base;
    }
}
