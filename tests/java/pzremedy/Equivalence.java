package pzremedy;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Checks, on real mod folders, that PZRemedy gives exactly what the game and Viewpoint give.
 *
 *   java -cp <build>;Viewpoint.jar pzremedy.Equivalence dirs.txt
 *
 * dirs.txt: one folder per line (tools/list_mod_dirs.py). Exit code 1 on any difference.
 */
public final class Equivalence {
    // ---- the game's ZomboidFileSystem code (CFR decompile of 42.22), for comparison ----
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

    // ---- Viewpoint's PackPath.resolve/inside around a swappable real() ----
    static Method viewpointReal;

    static Path vpReal(Path p) {
        try {
            return (Path) viewpointReal.invoke(null, p);
        } catch (InvocationTargetException e) {
            throw (RuntimeException) e.getCause();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static Path real(Path p, boolean fast) {
        if (fast) {
            Path r = FastReal.real(p);
            if (r != null) return r;
        }
        return vpReal(p);
    }

    static Path inside(Path root, Path p, boolean fast) {
        Path r = real(p, fast);
        if (!r.startsWith(real(root, fast))) throw new IllegalStateException(p + ": leaves " + root);
        return r;
    }

    static String resolve(Path root, Path from, String rel, boolean fast) {
        try {
            Path p = inside(root, from, fast);
            for (String n : rel.split("/")) if (!n.isEmpty() && !n.equals(".")) p = p.resolve(n);
            return inside(root, p, fast).toString();
        } catch (RuntimeException e) {
            return "refused: " + e.getMessage();
        }
    }

    public static void main(String[] args) throws Exception {
        List<String> dirs = new ArrayList<>();
        for (String l : Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8)) if (!l.isBlank()) dirs.add(l.trim());
        int failures = 0;

        // 1. folder scan + relative paths. Which side runs first alternates per folder, so neither
        //    always gets the disk cache the other just filled.
        long tGame = 0, tFast = 0, entries = 0;
        for (int k = 0; k < dirs.size(); k++) {
            String d = dirs.get(k);
            URI base = new File(d.toLowerCase(Locale.ENGLISH)).toURI();
            List<String> game = new ArrayList<>(), gameRel = new ArrayList<>(), fast = new ArrayList<>(), fastRel = new ArrayList<>();
            Runnable gameSide = () -> {
                gameSearchFolders(game, new File(d));
                for (String s2 : game) gameRel.add(gameRelativeFile(base, s2));
            };
            Runnable fastSide = () -> {
                if (!FastScan.searchFolders(fast, new File(d), null)) gameSearchFolders(fast, new File(d));
                for (String s2 : fast) {
                    String r = FastScan.relativeFile(base, s2);
                    fastRel.add(r != null ? r : gameRelativeFile(base, s2));
                }
            };
            Runnable[] order = k % 2 == 0 ? new Runnable[]{gameSide, fastSide} : new Runnable[]{fastSide, gameSide};
            for (Runnable r : order) {
                long t0 = System.nanoTime();
                r.run();
                if (r == gameSide) tGame += System.nanoTime() - t0; else tFast += System.nanoTime() - t0;
            }
            entries += game.size();
            if (!game.equals(fast) || !gameRel.equals(fastRel)) {
                failures++;
                System.out.println("DIFFERENT scan: " + d);
            }
        }
        System.out.printf("folder scan: %d folders, %d entries; game %d ms, PZRemedy %d ms (%d without a disk check)%n",
            dirs.size(), entries, tGame / 1_000_000, tFast / 1_000_000, FastScan.relHits.sum());

        // 2. Viewpoint pack paths (skipped when Viewpoint.jar is not on the class path)
        try {
            viewpointReal = Class.forName("viewpoint.platform.PackPath").getMethod("real", Path.class);
        } catch (ClassNotFoundException e) {
            System.out.println("Viewpoint.jar not on the class path: pack paths not checked");
        }
        if (viewpointReal != null) {
            List<String[]> jobs = new ArrayList<>();
            for (String d : dirs) {
                Path media = Paths.get(d, "media");
                if (!Files.isDirectory(media)) continue;
                try (var s = Files.walk(media, 4)) {
                    for (Path m : (Iterable<Path>) s.filter(x -> x.toString().endsWith(".properties"))::iterator) {
                        for (String line : Files.readAllLines(m, StandardCharsets.ISO_8859_1)) {
                            int eq = line.indexOf('=');
                            if (line.startsWith("model.") && eq > 0) jobs.add(new String[]{d, m.getParent().toString(), line.substring(eq + 1).trim()});
                        }
                    }
                }
            }
            // first half: Viewpoint first; second half: PZRemedy first
            List<String> game = new ArrayList<>(), fast = new ArrayList<>();
            long tv = 0, tp = 0;
            int half = jobs.size() / 2;
            for (int part = 0; part < 2; part++) {
                List<String[]> slice = part == 0 ? jobs.subList(0, half) : jobs.subList(half, jobs.size());
                for (int side = 0; side < 2; side++) {
                    boolean useFast = (side == 1) == (part == 0);
                    long t0 = System.nanoTime();
                    for (String[] j : slice) (useFast ? fast : game).add(resolve(Paths.get(j[0]), Paths.get(j[1]), j[2], useFast));
                    if (useFast) tp += System.nanoTime() - t0; else tv += System.nanoTime() - t0;
                }
            }
            int diff = 0;
            for (int i = 0; i < game.size(); i++) {
                if (!game.get(i).equals(fast.get(i))) {
                    if (diff++ < 5) System.out.println("DIFFERENT pack path: " + game.get(i) + " vs " + fast.get(i));
                }
            }
            failures += diff;
            System.out.printf("pack paths: %d models; Viewpoint %d ms, PZRemedy %d ms (%d answered, %d left to Viewpoint)%n",
                jobs.size(), tv / 1_000_000, tp / 1_000_000, FastReal.hits.sum(), FastReal.misses.sum());
        }
        System.out.println(failures == 0 ? "SAME RESULTS" : failures + " DIFFERENCES");
        System.exit(failures == 0 ? 0 : 1);
    }
}
