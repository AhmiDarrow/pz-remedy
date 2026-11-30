package pzremedy;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * PZRemedy's settings, from (highest first):
 *   1. JVM options: -Dpzremedy.<key>=true|false (also the old -Dpzremedy.off=true)
 *   2. the file PZRemedy.properties in the Zomboid folder (or the path in -Dpzremedy.config)
 *   3. the defaults below (every fix on, verbose off)
 *
 * The Zomboid folder is the one the game uses: the -cachedir= launch option if given, else
 * Zomboid in the user's home folder. PZRemedy only reads this file; tools/install_agent.py
 * writes a commented template when there is none (PZRemedy.properties.example in the mod
 * folder is the same template).
 */
final class Settings {
    private Settings() {}

    /** key -> description, in the order they are shown. Every key is a true/false switch. */
    static final Map<String, String> KEYS = new LinkedHashMap<>();
    static {
        KEYS.put("enabled", "all of PZRemedy (false = it does nothing at all)");
        KEYS.put("scan", "folder scan: one walk per mod folder instead of disk checks per file");
        KEYS.put("lua", "Lua folder scan: one listing and one canonical path per Lua folder");
        KEYS.put("scripts", "script tokenizer: linear time instead of copying the rest of the text after each block");
        KEYS.put("packpath", "Project Viewpoint pack paths: remembered folder listings (only acts when Viewpoint is loaded)");
        KEYS.put("vehiclezones", "vehicle zone check at world load: one pass instead of comparing every zone with every other, per map folder");
        KEYS.put("collision", "collision-map setup at world load (servers, single player): each cell's lot headers found once, not once per chunk");
        KEYS.put("lotheaders", "lot-header lookups (every chunk at world load): the game's file-name cache hashes cells badly; same names, well-spread map");
        KEYS.put("zombienoise", "zombie-population noise at map load: the closest points found in one pass instead of sorting them all for every sample");
        KEYS.put("readahead", "multiplayer checksum: the next files of a folder read ahead on a few threads (same bytes, same order)");
        KEYS.put("roomids", "room-id check at world load: each room's position in its cell found once per cell, not by a list search per room");
        KEYS.put("animcache", "dedicated servers: imported animations kept between starts (rebuilt with the game's own code; off when PZO is present)");
        KEYS.put("zbbatch", "ZombieBuddy batching: each patched class rebuilt once at start-up (only acts when ZombieBuddy is loaded)");
        KEYS.put("verbose", "log every decision and every hand-back to the game's own code (default off)");
    }

    private static final Map<String, Boolean> VALUE = new LinkedHashMap<>();
    private static final Map<String, String> SOURCE = new LinkedHashMap<>();
    static final Path FILE;
    static final String FILE_STATE;

    static {
        // nothing here may fail: a bad path or value only means the defaults are used
        Path file = null;
        String bad = null;
        try {
            file = configFile();
        } catch (Throwable t) {
            bad = "settings file path not usable (" + t + "), defaults used";
        }
        Properties p = new Properties();
        String state;
        if (bad != null) {
            state = bad;
        } else if (file == null) {
            state = "no Zomboid folder found";
        } else {
            String s;
            try {
                if (!Files.isRegularFile(file)) {
                    s = "not found (defaults)";
                } else {
                    try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                        p.load(r);
                        s = "read";
                    }
                }
            } catch (Throwable e) {
                s = "unreadable (" + e + "), defaults used";
                p.clear();
            }
            state = s;
        }
        FILE = file;
        FILE_STATE = state;
        for (String key : KEYS.keySet()) {
            boolean def = !key.equals("verbose");
            boolean v = def;
            String src = "default";
            String fromFile = p.getProperty(key);
            if (fromFile != null && isBool(fromFile)) {
                v = Boolean.parseBoolean(fromFile.trim());
                src = "file";
            } else if (fromFile != null) {
                src = "default (file value \"" + fromFile.trim() + "\" is not true/false)";
            }
            String fromJvm = System.getProperty("pzremedy." + key);
            if (fromJvm != null && isBool(fromJvm)) {
                v = Boolean.parseBoolean(fromJvm.trim());
                src = "JVM option";
            }
            VALUE.put(key, v);
            SOURCE.put(key, src);
        }
        if (Boolean.getBoolean("pzremedy.off")) {
            VALUE.put("enabled", false);
            SOURCE.put("enabled", "JVM option -Dpzremedy.off");
        }
    }

    private static boolean isBool(String s) {
        String t = s.trim();
        return t.equalsIgnoreCase("true") || t.equalsIgnoreCase("false");
    }

    /** The game's Zomboid folder, as the game itself picks it. */
    static Path zomboidFolder() {
        try {
            String cmd = System.getProperty("sun.java.command", "");
            int i = cmd.indexOf("-cachedir=");
            if (i >= 0 && (i == 0 || cmd.charAt(i - 1) == ' ')) {
                // the value runs to the next " -" option (the command line lost any quotes)
                String rest = cmd.substring(i + "-cachedir=".length());
                int next = rest.indexOf(" -");
                return Path.of(stripQuotes(next >= 0 ? rest.substring(0, next) : rest));
            }
            String home = System.getProperty("user.home");
            return home == null ? null : Path.of(home, "Zomboid");
        } catch (Throwable t) {
            return null; // an odd command line: no settings file, defaults
        }
    }

    private static String stripQuotes(String s) {
        String t = s.trim();
        while (t.length() >= 2 && (t.startsWith("\"") || t.startsWith("'"))) t = t.substring(1);
        while (!t.isEmpty() && (t.endsWith("\"") || t.endsWith("'"))) t = t.substring(0, t.length() - 1);
        return t.trim();
    }

    static Path configFile() {
        String explicit = System.getProperty("pzremedy.config");
        // quotes around the path are a common slip in launch options; they are not part of it
        if (explicit != null && !explicit.isBlank()) return Path.of(stripQuotes(explicit));
        Path z = zomboidFolder();
        return z == null ? null : z.resolve("PZRemedy.properties");
    }

    /** A fix is on when PZRemedy is enabled and its own switch is on. */
    static boolean on(String key) {
        return VALUE.getOrDefault("enabled", true) && VALUE.getOrDefault(key, true);
    }

    static boolean enabled() {
        return VALUE.getOrDefault("enabled", true);
    }

    static boolean verbose() {
        return enabled() && VALUE.getOrDefault("verbose", false);
    }

    /** One line: every setting, its value and where it came from. */
    static String describe() {
        List<String> parts = new ArrayList<>();
        for (String key : KEYS.keySet()) {
            parts.add(key + "=" + VALUE.get(key) + (SOURCE.get(key).equals("default") ? "" : " (" + SOURCE.get(key) + ")"));
        }
        return "settings: " + String.join(", ", parts) + "; settings file " + FILE + ": " + FILE_STATE;
    }

    /** The commented template tools/install_agent.py writes and the mod folder ships. */
    static String template() {
        StringBuilder sb = new StringBuilder();
        sb.append("# PZRemedy settings. Every line is optional; a missing line means the default.\n");
        sb.append("# true = on, false = off. A JVM option -Dpzremedy.<name>=false overrides this file.\n");
        sb.append("# Changes apply the next time the game starts.\n\n");
        for (Map.Entry<String, String> e : KEYS.entrySet()) {
            sb.append("# ").append(e.getValue()).append('\n');
            sb.append(e.getKey()).append('=').append(!e.getKey().equals("verbose")).append("\n\n");
        }
        return sb.toString();
    }

    /**
     * java -cp PZRemedy.jar pzremedy.Settings            prints the template
     * java -cp PZRemedy.jar pzremedy.Settings --describe prints the effective settings and their sources
     */
    public static void main(String[] a) {
        if (a.length > 0 && a[0].equals("--describe")) System.out.println(describe());
        else System.out.print(template());
    }
}
