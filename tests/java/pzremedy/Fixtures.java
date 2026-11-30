package pzremedy;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds small folder trees with the awkward cases and checks PZRemedy against the game's and
 * Viewpoint's own code on them: junctions and links, names that differ only in case, non-ASCII
 * names, short 8.3 names, missing files, an unreadable folder.
 *
 *   java -cp <classes> pzremedy.Fixtures <empty work folder>
 */
public final class Fixtures {
    static int failures;

    // ---- the game's ZomboidFileSystem.searchFolders / getRelativeFile (CFR decompile of 42.22.2)
    static void gameSearchFolders(List<String> loadList, File fo) {
        if (fo.isDirectory()) {
            String path = fo.getAbsolutePath().replace("\\", "/").replace("./", "");
            if (path.contains("media/maps/")) loadList.add(path);
            String[] internalNames = fo.list();
            for (String n : internalNames) gameSearchFolders(loadList, new File(fo.getAbsolutePath() + File.separator + n));
        } else {
            loadList.add(fo.getAbsolutePath().replace("\\", "/").replace("./", ""));
        }
    }

    static String gameRelativeFile(URI root, String string) {
        String absolutePath = new File(string).getAbsolutePath();
        URI uri = new File(absolutePath.toLowerCase(Locale.ENGLISH)).toURI();
        URI rel = root.relativize(uri);
        if (rel.equals(uri)) return string;
        String relPath = rel.getPath();
        if (string.endsWith("/") && !relPath.endsWith("/")) relPath = relPath + "/";
        return relPath;
    }

    // ---- Viewpoint 0.1.7 PackPath.real (CFR decompile)
    static Path viewpointReal(Path path) {
        Path path2, path3;
        for (path3 = path2 = path.toAbsolutePath().normalize(); path3 != null && !Files.exists(path3, LinkOption.NOFOLLOW_LINKS); path3 = path3.getParent()) { }
        if (path3 == null) return path2;
        try {
            return path3.toRealPath().resolve(path3.relativize(path2)).normalize();
        } catch (IOException e) {
            return Path.of("refused " + e.getClass().getSimpleName());
        }
    }

    static String scanOutcome(File root, boolean fast) {
        List<String> list = new ArrayList<>();
        try {
            if (!fast || !FastScan.searchFolders(list, root, null)) gameSearchFolders(list, root);
            URI base = new File(root.getPath().toLowerCase(Locale.ENGLISH)).toURI();
            List<String> rel = new ArrayList<>();
            for (String s : list) {
                String r = fast ? FastScan.relativeFile(base, s) : null;
                rel.add(r != null ? r : gameRelativeFile(base, s));
            }
            return list + " " + rel;
        } catch (RuntimeException e) {
            return "throws " + e.getClass().getSimpleName();
        }
    }

    static void check(String what, String game, String fast) {
        if (!game.equals(fast)) {
            failures++;
            System.out.println("DIFFERENT " + what + "\n  game: " + game + "\n  fast: " + fast);
        }
    }

    static boolean cmd(String... args) {
        try {
            Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    static String shortName(Path p) {
        try {
            Process pr = new ProcessBuilder("cmd", "/c", "for %I in (\"" + p + "\") do @echo %~sI").start();
            String s = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            pr.waitFor();
            return s;
        } catch (IOException | InterruptedException e) {
            return "";
        }
    }

    public static void main(String[] a) throws Exception {
        Path root = Path.of(a[0]).toRealPath(); // long names: an 8.3 short name in the temp path would make every lookup fall back
        Path mod = root.resolve("Some Mod Folder With A Long Name");
        Files.createDirectories(mod.resolve("media/maps/Map A/sub"));
        Files.writeString(mod.resolve("media/maps/Map A/sub/x.lotheader"), "x");
        Files.createDirectories(mod.resolve("Mixed/Case"));
        Files.writeString(mod.resolve("Mixed/Case/File.TXT"), "x");
        Files.writeString(mod.resolve("Mixed/case.txt"), "x");
        Files.createDirectories(mod.resolve("Ünïcødé İstanbul"));
        Files.writeString(mod.resolve("Ünïcødé İstanbul/Ä ß.txt"), "x");
        Files.createDirectories(mod.resolve("empty"));
        Path target = root.resolve("target");
        Files.createDirectories(target.resolve("inner"));
        Files.writeString(target.resolve("inner/t.txt"), "x");
        boolean windows = File.separatorChar == '\\';
        boolean junction = windows && cmd("cmd", "/c", "mklink", "/J", mod.resolve("junction").toString(), target.toString());
        boolean dirLink = false;
        try {
            Files.createSymbolicLink(mod.resolve("dirlink"), target);
            Files.createSymbolicLink(mod.resolve("filelink.txt"), target.resolve("inner/t.txt"));
            dirLink = true;
        } catch (IOException | UnsupportedOperationException e) {
            // symbolic links need Developer Mode or admin on Windows
        }
        System.out.println("fixtures: junction " + junction + ", symbolic links " + dirLink);

        // 1. folder scan + relative paths
        check("scan of the mod folder", scanOutcome(mod.toFile(), false), scanOutcome(mod.toFile(), true));
        check("scan of a missing folder", scanOutcome(mod.resolve("nope").toFile(), false), scanOutcome(mod.resolve("nope").toFile(), true));
        check("scan of a file", scanOutcome(mod.resolve("Mixed/case.txt").toFile(), false), scanOutcome(mod.resolve("Mixed/case.txt").toFile(), true));
        Path locked = mod.resolve("locked");
        Files.createDirectories(locked);
        Files.writeString(locked.resolve("secret.txt"), "x");
        boolean deny = windows && cmd("icacls", locked.toString(), "/deny", System.getProperty("user.name") + ":(RD)");
        if (deny) {
            check("scan with an unreadable folder", scanOutcome(mod.toFile(), false), scanOutcome(mod.toFile(), true));
            cmd("icacls", locked.toString(), "/remove:d", System.getProperty("user.name"));
        }
        System.out.println("unreadable folder checked: " + deny);

        // 2. Viewpoint pack paths
        List<Path> asks = new ArrayList<>();
        try (var s = Files.walk(mod)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                asks.add(p);
                asks.add(Path.of(p.toString().toLowerCase(Locale.ROOT)));
                asks.add(Path.of(p.toString().toUpperCase(Locale.ROOT)));
                asks.add(p.resolve("missing.obj"));
                asks.add(p.resolve("..").resolve(p.getFileName()));
            }
        }
        if (junction) asks.add(mod.resolve("junction/inner/t.txt"));
        if (dirLink) { asks.add(mod.resolve("dirlink/inner/t.txt")); asks.add(mod.resolve("filelink.txt")); }
        String sn = windows ? shortName(mod) : "";
        if (!sn.isEmpty() && !sn.equals(mod.toString())) asks.add(Path.of(sn).resolve("Mixed/case.txt"));
        System.out.println("8.3 short name: " + (sn.isEmpty() || sn.equals(mod.toString()) ? "not available" : sn));
        for (Path p : asks) {
            Path fast = FastReal.real(p);
            check("real " + p, String.valueOf(viewpointReal(p)), String.valueOf(fast != null ? fast : viewpointReal(p)));
        }
        System.out.println("fixtures: " + asks.size() + " pack paths; " + FastReal.hits.sum() + " answered, "
            + FastReal.misses.sum() + " left to Viewpoint");
        if (FastReal.hits.sum() == 0) {
            failures++;
            System.out.println("WRONG: no pack path was answered, so the cache was not tested");
        }

        // a plain folder replaced by a junction while the game runs: once the cache has aged
        // (-Dpzremedy.test.cacheAgeMs, 30 s in the game), the answer must follow the junction like Viewpoint's
        if (junction) {
            Path swap = mod.resolve("swap");
            Files.createDirectories(swap);
            Files.writeString(swap.resolve("t.txt"), "x");
            Path ask = swap.resolve("t.txt");
            // the mod folder was listed before "swap" existed: let that listing age out first
            Thread.sleep(Long.getLong("pzremedy.test.cacheAgeMs", 30_000L) + 200);
            Path before = FastReal.real(ask);
            if (before == null) {
                failures++;
                System.out.println("WRONG: the plain folder before the swap was not answered from the cache");
            }
            check("real before the swap " + ask, String.valueOf(viewpointReal(ask)), String.valueOf(before != null ? before : viewpointReal(ask)));
            System.out.println("before the swap: " + (before == null ? "left to Viewpoint" : "answered from the cache"));
            Files.delete(swap.resolve("t.txt"));
            Files.delete(swap);
            cmd("cmd", "/c", "mklink", "/J", swap.toString(), target.resolve("inner").toString());
            Thread.sleep(Long.getLong("pzremedy.test.cacheAgeMs", 30_000L) + 200);
            Path after = FastReal.real(ask);
            check("real after the swap " + ask, String.valueOf(viewpointReal(ask)), String.valueOf(after != null ? after : viewpointReal(ask)));
            System.out.println("folder swapped for a junction: " + (after == null ? "left to Viewpoint" : after));
        }
        System.out.println(failures == 0 ? "FIXTURES SAME" : failures + " FIXTURE DIFFERENCES");
        System.exit(failures == 0 ? 0 : 1);
    }
}
