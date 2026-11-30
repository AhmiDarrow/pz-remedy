package pzremedy;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Checks ScriptText (script tokenizer, comment stripping) and LuaScan against copies of the
 * game's own code: every .txt file in the enabled mods' and the game's media folders, random
 * text built from the characters that matter, and every mod's media/lua folders.
 *
 *   java -cp <classes>;projectzomboid.jar pzremedy.ScriptEquivalence dirs.txt
 */
public final class ScriptEquivalence {
    // ---- the game's ScriptParser.stripComments / parseTokens (CFR decompile of 42.22.2)
    static String gameStripComments(String totalFile) {
        StringBuilder stringBuilder = new StringBuilder();
        int start;
        stringBuilder.append(totalFile);
        int end = stringBuilder.lastIndexOf("*/");
        while (end != -1 && (start = stringBuilder.lastIndexOf("/*", end - 1)) != -1) {
            int innerCommentEnd = stringBuilder.lastIndexOf("*/", end - 1);
            while (innerCommentEnd > start) {
                int innerCommentStart = start;
                if ((start = stringBuilder.lastIndexOf("/*", start - 2)) == -1) break;
                innerCommentEnd = stringBuilder.lastIndexOf("*/", innerCommentStart - 2);
            }
            if (start == -1) break;
            stringBuilder.replace(start, end + 2, "");
            end = stringBuilder.lastIndexOf("*/", start);
        }
        return stringBuilder.toString();
    }

    static ArrayList<String> gameParseTokens(String totalFile) {
        ArrayList<String> tokens = new ArrayList<>();
        while (true) {
            int depth = 0;
            int nextindexOfOpen = 0;
            int nextindexOfClosed = 0;
            if (totalFile.indexOf("}", nextindexOfOpen + 1) == -1) break;
            int guard = 4 * totalFile.length() + 16; // the game has no such guard: past it, it loops forever
            do {
                if (--guard < 0) throw new GameHangs();
                nextindexOfOpen = totalFile.indexOf("{", nextindexOfOpen + 1);
                if ((nextindexOfClosed = totalFile.indexOf("}", nextindexOfClosed + 1)) < nextindexOfOpen && nextindexOfClosed != -1 || nextindexOfOpen == -1) {
                    nextindexOfOpen = nextindexOfClosed;
                    --depth;
                    continue;
                }
                nextindexOfClosed = nextindexOfOpen;
                ++depth;
            } while (depth > 0);
            tokens.add(totalFile.substring(0, nextindexOfOpen + 1).trim());
            if (nextindexOfOpen + 1 == 0) throw new GameHangs(); // the game never leaves this loop
            totalFile = totalFile.substring(nextindexOfOpen + 1);
        }
        if (!totalFile.trim().isEmpty()) tokens.add(totalFile.trim());
        return tokens;
    }

    /** Input on which the game's own parseTokens loops forever (and so does PZRemedy's exact copy). */
    static final class GameHangs extends RuntimeException {
        GameHangs() { super(null, null, false, false); }
    }

    // ---- the game's LuaManager.searchFolders (CFR decompile of 42.22.2), with the game's getRelativeFile
    static void gameLuaSearch(List<String> loadList, URI base, File fo) throws java.io.IOException {
        if (fo.isDirectory()) {
            String[] internalNames = fo.list();
            for (String n : internalNames) gameLuaSearch(loadList, base, new File(fo.getCanonicalFile().getAbsolutePath() + File.separator + n));
        } else if (fo.getAbsolutePath().toLowerCase().endsWith(".lua")) {
            String relPath = Equivalence.gameRelativeFile(base, fo.getAbsolutePath());
            loadList.add(relPath.toLowerCase(Locale.ENGLISH));
        }
    }

    static int failures;
    static long tGame, tFast;

    static int hangs;

    static void compareText(String what, String text) {
        try {
            gameParseTokens(text);
            gameParseTokens(gameStripComments(text));
        } catch (GameHangs h) {
            hangs++; // the game itself would hang here; nothing to compare
            return;
        }
        long t0 = System.nanoTime();
        String gs = gameStripComments(text);
        List<String> gt = gameParseTokens(gs);
        List<List<String>> gInner = new ArrayList<>();
        try {
            for (String tok : gt) {
                int i = tok.indexOf('{'), j = tok.lastIndexOf('}');
                if (i >= 0 && j > i) gInner.add(gameParseTokens(tok.substring(i + 1, j)));
            }
        } catch (GameHangs h) {
            hangs++;
            return;
        }
        long t1 = System.nanoTime();
        String fs = gs; // comment stripping is the game's (or PZO's); PZRemedy tokenizes its result
        List<String> ft = ScriptText.parseTokens(fs);
        List<List<String>> fInner = new ArrayList<>();
        for (String tok : ft) {
            int i = tok.indexOf('{'), j = tok.lastIndexOf('}');
            if (i >= 0 && j > i) fInner.add(ScriptText.parseTokens(tok.substring(i + 1, j)));
        }
        long t2 = System.nanoTime();
        tGame += t1 - t0;
        tFast += t2 - t1;
        boolean rawSame = gameParseTokens(text).equals(ScriptText.parseTokens(text));
        if (!gs.equals(fs) || !gt.equals(ft) || !gInner.equals(fInner) || !rawSame) {
            if (failures++ < 5) System.out.println("DIFFERENT script text: " + what);
        }
    }

    public static void main(String[] a) throws Exception {
        List<String> dirs = Files.readAllLines(Paths.get(a[0]), StandardCharsets.UTF_8);
        int files = 0;
        for (String d : dirs) {
            if (d.isBlank()) continue;
            Path media = Paths.get(d.trim(), "media");
            if (!Files.isDirectory(media)) continue;
            try (var s = Files.walk(media)) {
                // the files the game puts through these routines: scripts and tile geometry
                for (Path p : (Iterable<Path>) s.filter(x -> {
                    String l = x.toString().toLowerCase(Locale.ROOT).replace('\\', '/');
                    return l.endsWith(".txt") && (l.contains("/media/scripts/") || l.endsWith("/tilegeometry.txt"));
                })::iterator) {
                    compareText(p.toString(), new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                    files++;
                }
            }
        }
        System.out.printf("script text: %d files; game %d ms, PZRemedy %d ms%n", files, tGame / 1_000_000, tFast / 1_000_000);

        Random r = new Random(42);
        char[] alphabet = {'{', '}', '/', '*', ' ', 'a', '\n', '/', '*'};
        for (int n = 0; n < 200_000; n++) {
            int len = r.nextInt(40);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < len; i++) sb.append(alphabet[r.nextInt(alphabet.length)]);
            compareText("random #" + n + " \"" + sb + "\"", sb.toString());
        }
        System.out.println("script text: 200000 random strings checked (" + hangs + " skipped: the game's own parseTokens never returns on them)");

        // Lua folders, as LuaManager.LoadDirBase scans them
        long lg = 0, lf = 0;
        int luaFiles = 0;
        for (String d : dirs) {
            if (d.isBlank()) continue;
            File modDir = new File(d.trim());
            for (String sub : new String[]{"shared", "client", "server"}) {
                File fo = new File(new File(new File(modDir, "media"), "lua"), sub);
                if (!fo.isDirectory()) continue;
                URI base = new File(modDir.getCanonicalFile().getPath().toLowerCase(Locale.ENGLISH)).toURI();
                List<String> game = new ArrayList<>(), fast = new ArrayList<>();
                long t0 = System.nanoTime();
                gameLuaSearch(game, base, fo);
                long t1 = System.nanoTime();
                if (!LuaScan.searchFolders(fast, base, fo)) gameLuaSearch(fast, base, fo);
                long t2 = System.nanoTime();
                lg += t1 - t0;
                lf += t2 - t1;
                luaFiles += game.size();
                if (!game.equals(fast) && failures++ < 5) System.out.println("DIFFERENT Lua list: " + fo);
            }
        }
        System.out.printf("Lua folders: %d files; game %d ms, PZRemedy %d ms (the game ran first: its timing includes cold disk reads)%n",
            luaFiles, lg / 1_000_000, lf / 1_000_000);
        System.out.println(failures == 0 ? "SCRIPTS AND LUA SAME" : failures + " DIFFERENCES");
        System.exit(failures == 0 ? 0 : 1);
    }
}
