import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Runs the real game class zombie.ZomboidFileSystem (and Viewpoint's PackPath) with and
 * without the agent and prints a digest of everything they returned. Same digest = same
 * behaviour; the agent's rewritten bytecode also has to pass the JVM's verifier to get here.
 *
 *   java -javaagent:PZRemedy.jar -cp tests;projectzomboid.jar;Viewpoint.jar AgentSmoke dirs.txt
 *   java -Dpzremedy.off=true -javaagent:...                                 AgentSmoke dirs.txt
 */
public class AgentSmoke {
    public static void main(String[] args) throws Exception {
        List<String> dirs = Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8);
        Class<?> zfsClass = Class.forName("zombie.ZomboidFileSystem");
        Object zfs = zfsClass.getField("instance").get(null);
        if (args.length > 2 && args[1].equals("--zb")) {
            // ZombieBuddy mode: ZombieBuddy's real PatchEngine applies PZRemedy's pzremedy.zb patches
            // (needs -javaagent:testagent.jar for an Instrumentation)
            Object inst = Class.forName("batchagent.TestAgent").getField("inst").get(null);
            Field gi = Class.forName("me.zed_0xff.zombie_buddy.Loader").getDeclaredField("g_instrumentation");
            gi.setAccessible(true);
            gi.set(null, inst);
            try {
                Class.forName("viewpoint.platform.PackPath"); // loaded, as Viewpoint would have it by then
            } catch (ClassNotFoundException e) {
                // no Viewpoint: its patch just waits
            }
            ClassLoader mods = new java.net.URLClassLoader(new java.net.URL[]{new File(args[2]).toURI().toURL()},
                ClassLoader.getSystemClassLoader());
            Class.forName("me.zed_0xff.zombie_buddy.PatchEngine").getMethod("applyPatches", String.class, ClassLoader.class)
                .invoke(null, "pzremedy.zb", mods);
            System.out.println("ZombieBuddy applied PZRemedy's patches");
        }
        Method search = zfsClass.getMethod("searchFolders", File.class);
        Method rel = zfsClass.getMethod("getRelativeFile", URI.class, String.class);
        Field f = zfsClass.getDeclaredField("loadList");
        f.setAccessible(true);
        @SuppressWarnings("unchecked") List<String> loadList = (List<String>) f.get(zfs);

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        // Lua folders, as LuaManager.LoadDirBase scans them
        Class<?> lua = Class.forName("zombie.Lua.LuaManager");
        Method luaSearch = lua.getMethod("searchFolders", URI.class, File.class);
        Field luaList = lua.getField("loadList");
        for (String d : dirs) {
            if (d.isBlank()) continue;
            for (String sub : new String[]{"shared", "client", "server"}) {
                File fo = new File(new File(new File(d.trim(), "media"), "lua"), sub);
                if (!fo.isDirectory()) continue;
                List<String> list = new java.util.ArrayList<>();
                luaList.set(null, list);
                luaSearch.invoke(null, new File(new File(d.trim()).getCanonicalFile().getPath().toLowerCase(Locale.ENGLISH)).toURI(), fo);
                for (String s : list) {
                    md.update(s.getBytes(StandardCharsets.UTF_8));
                    md.update((byte) 0);
                }
            }
        }
        System.out.printf("lua: digest %s%n", HexFormat.of().formatHex(md.digest()));
        md.reset();
        long t0 = System.nanoTime();
        long n = 0;
        for (String d : dirs) {
            if (d.isBlank()) continue;
            loadList.clear();
            search.invoke(zfs, new File(d));
            URI base = new File(d.toLowerCase(Locale.ENGLISH)).toURI();
            for (String s : loadList) {
                md.update(s.getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(((String) rel.invoke(zfs, base, s)).getBytes(StandardCharsets.UTF_8));
                md.update((byte) 1);
                n++;
            }
        }
        long t1 = System.nanoTime();
        System.out.printf("scan: %d entries in %d ms, digest %s%n", n, (t1 - t0) / 1_000_000, HexFormat.of().formatHex(md.digest()));

        Method real;
        try {
            real = Class.forName("viewpoint.platform.PackPath").getMethod("real", Path.class);
        } catch (ClassNotFoundException e) {
            System.out.println("no Viewpoint.jar: pack paths skipped");
            System.out.println("stats: " + pzremedy.Hooks.stats());
            return;
        }
        md.reset();
        n = 0;
        t0 = System.nanoTime();
        for (String d : dirs) {
            Path media = Paths.get(d.trim(), "media");
            if (d.isBlank() || !Files.isDirectory(media)) continue;
            try (var s = Files.walk(media, 6)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    if (n >= 30_000) break; // enough to exercise every case; the full set is in Equivalence
                    // ask in lower case too, as pack manifests often do
                    for (Path q : new Path[]{p, Paths.get(p.toString().toLowerCase(Locale.ROOT)), p.resolve("missing.obj")}) {
                        String r;
                        try { r = String.valueOf(real.invoke(null, q)); } catch (Exception e) { r = "error " + e.getCause(); }
                        md.update(r.getBytes(StandardCharsets.UTF_8));
                        md.update((byte) 0);
                        n++;
                    }
                }
            }
        }
        t1 = System.nanoTime();
        System.out.printf("pack paths: %d paths in %d ms, digest %s%n", n, (t1 - t0) / 1_000_000, HexFormat.of().formatHex(md.digest()));
        System.out.println("stats: " + pzremedy.Hooks.stats());
    }
}
