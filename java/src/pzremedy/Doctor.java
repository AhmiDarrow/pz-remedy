package pzremedy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Checks, without starting the game, which PZRemedy fixes will apply to what is installed now:
 * every target method's fingerprint against the game's, Viewpoint's and ZombieBuddy's jars.
 * Run it after a game or mod update (tools/doctor.py does, with the game's own Java).
 *
 *   java -cp PZRemedy.jar pzremedy.Doctor <game folder> [<workshop folder>]
 *
 * Exit code 0 when every fix whose target is installed will apply, 1 otherwise.
 */
public final class Doctor {
    private Doctor() {}

    public static void main(String[] a) throws IOException {
        Path game = Path.of(a[0]);
        Path workshop = a.length > 1 ? Path.of(a[1]) : null;
        Map<String, Path> jarFor = new TreeMap<>();
        jarFor.put("zombie.", game.resolve("projectzomboid.jar"));
        Path viewpoint = workshop == null ? null : findJar(workshop, "Viewpoint.jar", "viewpoint/platform/PackPath.class");
        if (viewpoint != null) jarFor.put("viewpoint.", viewpoint);

        int problems = 0;
        System.out.println(Settings.describe());
        System.out.println("game:      " + game.resolve("projectzomboid.jar"));
        System.out.println("Viewpoint: " + (viewpoint == null ? "not installed (its fix stays inactive, as designed)" : viewpoint));
        for (Map.Entry<String, java.util.Set<String>> e : new TreeMap<>(Fingerprint.KNOWN).entrySet()) {
            String key = e.getKey();                 // "class.method desc"
            String member = key.substring(0, key.indexOf(' '));
            String desc = key.substring(key.indexOf(' ') + 1);
            String cls = member.substring(0, member.lastIndexOf('.'));
            String method = member.substring(member.lastIndexOf('.') + 1);
            Path jar = jarFor.entrySet().stream().filter(j -> cls.startsWith(j.getKey())).map(Map.Entry::getValue).findFirst().orElse(null);
            String status;
            if (jar == null) {
                status = "skipped (mod not installed)";
            } else {
                byte[] bytes = read(jar, cls.replace('.', '/') + ".class");
                String fp = bytes == null ? null : Fingerprint.of(bytes, method, desc);
                if (bytes == null) {
                    status = "MISSING class: fix inactive";
                    problems++;
                } else if (fp == null) {
                    status = "MISSING method: fix inactive";
                    problems++;
                } else if (e.getValue().contains(fp)) {
                    status = "ok";
                } else {
                    status = "CHANGED (" + fp + "): fix switches itself off until PZRemedy is updated";
                    problems++;
                }
            }
            System.out.printf("  %-60s %s%n", member, status);
        }

        Path zb = game.resolve("ZombieBuddy.jar");
        if (Files.isRegularFile(zb)) {
            String v;
            try (JarFile j = new JarFile(zb.toFile())) {
                v = j.getManifest() == null ? null : j.getManifest().getMainAttributes().getValue("Implementation-Version");
            }
            boolean known = v != null && ZbBatch.KNOWN_ZB.contains(v);
            System.out.printf("  %-60s %s%n", "ZombieBuddy " + v + " (patch batching)",
                known ? "ok" : "NOT CHECKED: batching stays off until PZRemedy is updated");
            if (!known) problems++;
        } else {
            System.out.printf("  %-60s %s%n", "ZombieBuddy", "not installed (batching not needed)");
        }
        System.out.println(problems == 0 ? "DOCTOR: every installed target matches; all fixes will apply"
            : "DOCTOR: " + problems + " fix(es) will stay off; the game still runs normally");
        System.exit(problems == 0 ? 0 : 1);
    }

    private static byte[] read(Path jar, String entry) throws IOException {
        try (JarFile j = new JarFile(jar.toFile())) {
            var e = j.getJarEntry(entry);
            return e == null ? null : j.getInputStream(e).readAllBytes();
        }
    }

    /** The newest jar with this name under the workshop folder that holds the given class. */
    private static Path findJar(Path root, String name, String mustHold) throws IOException {
        if (!Files.isDirectory(root)) return null;
        List<Path> found = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root, 9)) {
            s.filter(p -> p.getFileName().toString().equals(name)).forEach(found::add);
        } catch (java.io.UncheckedIOException e) {
            // a folder that cannot be read: use what was found before it
            System.out.println("note: part of " + root + " could not be read (" + e.getCause() + ")");
        }
        Path best = null;
        long bestTime = Long.MIN_VALUE;
        for (Path p : found) {
            if (read(p, mustHold) == null) continue;
            long t = Files.getLastModifiedTime(p).toMillis();
            if (t > bestTime) {
                best = p;
                bestTime = t;
            }
        }
        return best;
    }
}
