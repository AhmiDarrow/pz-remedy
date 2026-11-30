package pzremedy;

import java.io.File;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs ZombieBuddy's real PatchEngine on real game classes with three test "mods"
 * (tests/patches/t1..t3), once as ZombieBuddy does it and once with PZRemedy's batching,
 * then prints a digest of each class's final bytes and how many retransformations ran.
 * Same digests = batching changes how often classes are rebuilt, not what they end up as.
 *
 *   java -javaagent:testagent.jar -cp <tests>;PZRemedy classes;ZombieBuddy.jar;projectzomboid.jar
 *        pzremedy.BatchEquivalence none|plain|batch|zbmode <patch classes dir> [PZRemedy classes dir]
 */
public final class BatchEquivalence {
    static final String[] TARGETS = {
        "zombie.characters.IsoGameCharacter", "zombie.characters.IsoPlayer", "zombie.core.Core"};

    public static void main(String[] a) throws Exception {
        boolean batch = a[0].equals("batch");
        boolean none = a[0].equals("none"); // control: no patches at all
        boolean zbMode = a[0].equals("zbmode"); // PZRemedy loaded by ZombieBuddy instead of as an agent
        Instrumentation inst = (Instrumentation) Class.forName("batchagent.TestAgent").getField("inst").get(null);
        Class<?> loader = Class.forName("me.zed_0xff.zombie_buddy.Loader");
        Field f = loader.getDeclaredField("g_instrumentation");
        f.setAccessible(true);
        f.set(null, inst);

        ClassLoader sys = ClassLoader.getSystemClassLoader();
        Class<?>[] targets = new Class<?>[TARGETS.length];
        for (int i = 0; i < TARGETS.length; i++) targets[i] = Class.forName(TARGETS[i], false, sys);

        AtomicInteger retransforms = new AtomicInteger();
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(Module m, ClassLoader l, String n, Class<?> redefined, ProtectionDomain pd, byte[] b) {
                if (redefined != null) retransforms.incrementAndGet();
                return null;
            }
        }, true);

        URLClassLoader mods = new URLClassLoader(new URL[]{new File(a[1]).toURI().toURL()}, sys);
        Class<?> engine = Class.forName("me.zed_0xff.zombie_buddy.PatchEngine");
        var apply = engine.getMethod("applyPatches", String.class, ClassLoader.class);

        if (batch) ZbBatch.begin();
        Object zfs = null;
        if (zbMode) {
            // as ZombieBuddy does it: PZRemedy's Main (starts batching), then PZRemedy's own patches
            // (ZomboidFileSystem passes through), then the other mods, then the game's
            // loadModPackFiles, whose PZRemedy patch applies the batch
            zfs = Class.forName("zombie.ZomboidFileSystem").getField("instance").get(null);
            Main.main(new String[0]);
            URLClassLoader own = new URLClassLoader(new URL[]{new File(a[2]).toURI().toURL()}, sys);
            apply.invoke(null, "pzremedy.zb", own);
        }
        if (!none) for (String pkg : new String[]{"t1", "t2", "t3"}) apply.invoke(null, pkg, mods);
        if (batch) {
            ZbBatch.end();
            System.out.println("batch: " + ZbBatch.lastReport);
        }
        if (zbMode) {
            try {
                zfs.getClass().getMethod("loadModPackFiles").invoke(zfs);
            } catch (java.lang.reflect.InvocationTargetException e) {
                // the game's own body needs a running game; PZRemedy's part runs first
            }
            System.out.println("batch: " + ZbBatch.lastReport);
        }
        int count = retransforms.get();

        // read back the final bytes: a last transformer sees what all earlier ones produced
        Map<String, String> digests = new LinkedHashMap<>();
        ClassFileTransformer capture = new ClassFileTransformer() {
            @Override
            public byte[] transform(Module m, ClassLoader l, String n, Class<?> redefined, ProtectionDomain pd, byte[] b) {
                if (redefined != null) {
                    try {
                        String dump = System.getProperty("dump");
                        if (dump != null) java.nio.file.Files.write(java.nio.file.Path.of(dump, redefined.getName() + ".class"), b);
                        // compare what each method does, not where the JVM put it in the class file
                        java.util.TreeMap<String, String> methods = new java.util.TreeMap<>();
                        for (var mm : java.lang.classfile.ClassFile.of().parse(b).methods()) {
                            String name = mm.methodName().stringValue(), desc = mm.methodType().stringValue();
                            methods.put(name + desc, String.valueOf(Fingerprint.of(b, name, desc)));
                        }
                        byte[] h = MessageDigest.getInstance("SHA-256").digest(methods.toString().getBytes());
                        digests.put(redefined.getName(), HexFormat.of().formatHex(h, 0, 8));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                return null;
            }
        };
        inst.addTransformer(capture, true);
        inst.retransformClasses(targets);
        inst.removeTransformer(capture);

        System.out.println("retransformations: " + count);
        digests.forEach((k, v) -> System.out.println("final " + k + " " + v));
    }
}
