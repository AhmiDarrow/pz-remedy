package pzremedy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import zombie.core.skinnedmodel.animation.AnimationClip;
import zombie.core.skinnedmodel.animation.Keyframe;
import zombie.core.skinnedmodel.model.AnimationAsset;
import zombie.core.skinnedmodel.model.SkinningData;
import zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene;
import zombie.core.skinnedmodel.model.jassimp.ProcessedAiSceneParams;

/**
 * Dedicated servers import every animation (.X) file with the native assimp library on every start
 * (FileTask_LoadAnimation.loadX), about 10 to 15 seconds. All the game keeps of an animation file is the
 * set of clips ProcessedAiScene.applyToAnimation puts on the AnimationAsset. This keeps those clips between
 * starts: a clip's name, length, flags and keyframes (bone, bone name, time, rotation, position, scale,
 * and which keyframes share a vector object), and rebuilds them with the game's own AnimationClip
 * constructor, on an empty skeleton made with the game's own constructors, so the game's applyToAnimation
 * runs as before.
 *
 * A cached copy is used only when all of these are unchanged: the animation file (path, size, time), the
 * skeleton it is fitted to (bone names and indices, hierarchy and matrices), and every game class and the
 * native library the import goes through (one hash of their bytes). Anything unusual in a file (root-motion
 * keyframes, a clip already marked active, an unknown vector type) leaves that file to the game; meshes in an
 * animation file are not part of the animation asset, so they do not matter here. Servers only:
 * clients have PZO for this, and PZRemedy does not repeat what it does. Off when PZO is present.
 */
final class AnimCache {
    private AnimCache() {}

    static final LongAdder hits = new LongAdder(), misses = new LongAdder(), stored = new LongAdder(),
        verified = new LongAdder(), mismatches = new LongAdder();

    static final int FORMAT = 1;

    private static volatile Boolean active;       // null = not decided yet
    private static volatile String envHash;
    private static volatile Path packFile;
    private static final Map<String, byte[]> LOADED = new ConcurrentHashMap<>();   // from the pack file
    private static final Map<String, byte[]> USED = new ConcurrentHashMap<>();     // what this session needs kept
    private static final ThreadLocal<String> PENDING = new ThreadLocal<>();
    private static final ThreadLocal<byte[]> PENDING_CACHED = new ThreadLocal<>();
    private static volatile long lastStore;
    private static volatile boolean saverStarted;

    private static Field sceneSkeleton, skeletonClips, clipDuration, clipKeyframes, clipRootMotion, clipSimActive;
    private static Constructor<?> newScene, newSkeleton;

    // ---- deciding --------------------------------------------------------------------------------

    private static synchronized boolean active() {
        if (active != null) return active;
        boolean ok = false;
        try {
            if (!zombie.network.GameServer.server) {
                Log.verbose("animation cache: not a dedicated server, left to the game (and to PZO on clients)");
            } else if (present("com.pzoptimizer.PZOEntrypoint")) {
                Log.info("animation cache: PZO is present and keeps imported animations itself; PZRemedy's cache stays off");
            } else {
                Class<?> s = ProcessedAiScene.class;
                Class<?> k = Class.forName("zombie.core.skinnedmodel.model.jassimp.ImportedSkeleton");
                sceneSkeleton = field(s, "skeleton");
                skeletonClips = field(k, "clips");
                clipDuration = field(AnimationClip.class, "duration");
                clipKeyframes = field(AnimationClip.class, "keyframeArray");
                clipRootMotion = field(AnimationClip.class, "rootMotionKeyframes");
                clipSimActive = field(AnimationClip.class, "isRagdollSimulationActive");
                newScene = s.getDeclaredConstructor();
                newScene.setAccessible(true);
                newSkeleton = k.getDeclaredConstructor();
                newSkeleton.setAccessible(true);
                envHash = environmentHash();
                Path dir = Path.of(zombie.ZomboidFileSystem.instance.getCacheDir(), "PZRemedy", "cache");
                packFile = dir.resolve("animations-" + envHash + ".bin");
                load();
                ok = true;
                Log.info("animation cache: " + LOADED.size() + " animation files in " + packFile
                    + (LOADED.isEmpty() ? " (first start with this game version: filled now, used from the next start)" : ""));
            }
        } catch (Throwable t) {
            Log.info("animation cache off: " + t);
        }
        active = ok;
        return ok;
    }

    private static boolean present(String name) {
        try {
            Class.forName(name, false, ClassLoader.getSystemClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /** One hash of every class the import runs through, the native library, and this cache's format. */
    private static String environmentHash() throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(("PZRemedy animation cache " + FORMAT).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String[] classes = {
            "zombie.core.skinnedmodel.model.FileTask_LoadAnimation", "zombie.core.skinnedmodel.model.FileTask_AbstractLoadModel",
            "zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene", "zombie.core.skinnedmodel.model.jassimp.ProcessedAiSceneParams",
            "zombie.core.skinnedmodel.model.jassimp.ImportedSkeleton", "zombie.core.skinnedmodel.model.jassimp.ImportedSkeletonParams",
            "zombie.core.skinnedmodel.model.jassimp.JAssImpImporter", "zombie.core.skinnedmodel.animation.AnimationClip",
            "zombie.core.skinnedmodel.animation.AnimationClip$KeyframeByBoneIndexElement", "zombie.core.skinnedmodel.animation.Keyframe",
            "zombie.core.skinnedmodel.model.AnimationAsset", "zombie.core.skinnedmodel.model.SkinningData",
            "org.lwjgl.util.vector.Vector3f", "org.lwjgl.util.vector.Quaternion"};
        for (String c : classes) digestClass(md, c);
        // every jassimp class, from the jar the importer comes from
        java.net.URL where = jassimp.Jassimp.class.getProtectionDomain().getCodeSource().getLocation();
        File jar = new File(where.toURI());
        if (jar.isFile()) {
            try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jar)) {
                List<String> names = new ArrayList<>();
                jf.stream().filter(e -> e.getName().startsWith("jassimp/")).forEach(e -> names.add(e.getName()));
                java.util.Collections.sort(names);
                for (String n : names) {
                    md.update(n.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    md.update(jf.getInputStream(jf.getJarEntry(n)).readAllBytes());
                }
            }
        } else {
            md.update(("no jar " + where).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        // the native library, by name, size and time, wherever the game loads it from
        String lib = System.mapLibraryName("jassimp64");
        for (String d : System.getProperty("java.library.path", "").split(File.pathSeparator)) {
            File f = new File(d, lib);
            if (f.isFile()) md.update((f.getCanonicalPath() + " " + f.length() + " " + f.lastModified()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(md.digest(), 0, 12);
    }

    private static void digestClass(MessageDigest md, String name) throws ClassNotFoundException {
        byte[] b = Fingerprint.classBytes(Class.forName(name, false, ClassLoader.getSystemClassLoader()));
        md.update(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        md.update(b == null ? new byte[0] : b);
    }

    // ---- the hook --------------------------------------------------------------------------------

    /**
     * Called at the start of FileTask_LoadAnimation.loadX. Returns a scene rebuilt from the cache, or null:
     * then the game imports the file, and the result is kept (see processed).
     */
    static ProcessedAiScene cached(String fileName, AnimationAsset anim) throws Exception {
        if (!active()) return null;
        PENDING.remove();
        PENDING_CACHED.remove();
        // loadX prints "Loading: %s" through DebugType.debugln, which writes only when the game runs in debug
        // mode (DebugLogStream.debuglnWithTraceOffset checks Core.debug); then the game loads the file itself so
        // its log stays exact
        if (zombie.core.Core.debug) return null;
        String key = key(fileName, anim);
        if (key == null) return null;
        byte[] data = LOADED.get(key);
        if (data != null && !Hooks.VERIFY) {
            zombie.ZomboidFileSystem.instance.validatePrefix(fileName); // what loadX checks before importing
            ProcessedAiScene scene = decode(data);
            USED.put(key, data);
            hits.increment();
            return scene;
        }
        PENDING.set(key);
        if (data != null) PENDING_CACHED.set(data); // test mode: compare with what the game makes
        misses.increment();
        return null;
    }

    /** ProcessedAiScene.process(params) inside loadX: runs it, then keeps the result for the next start. */
    static ProcessedAiScene processed(ProcessedAiSceneParams params) {
        ProcessedAiScene scene = ProcessedAiScene.process(params);
        String key = PENDING.get();
        byte[] cachedData = PENDING_CACHED.get();
        PENDING.remove();
        PENDING_CACHED.remove();
        if (key == null || scene == null) return scene;
        try {
            byte[] data = encode(scene);
            if (data == null) return scene; // something this cache does not keep: left to the game
            if (cachedData != null) {
                verified.increment();
                if (!java.util.Arrays.equals(data, cachedData)) {
                    mismatches.increment();
                    if (mismatches.sum() <= 10) Log.info("TEST: cached animation differs from the game's import: " + key);
                }
                // and the rebuilt clips must encode back to the same bytes
                if (!java.util.Arrays.equals(encode(decode(cachedData)), cachedData)) {
                    mismatches.increment();
                    if (mismatches.sum() <= 10) Log.info("TEST: rebuilt clips do not encode back the same: " + key);
                }
            }
            USED.put(key, data);
            stored.increment();
            lastStore = System.nanoTime();
            startSaver();
        } catch (Throwable t) {
            if (REJECTS.incrementAndGet() <= 5) Log.info("animation cache: " + key + " not kept: " + t);
        }
        return scene;
    }

    /** File path, size and time, plus the skeleton the clips are fitted to. null = do not cache. */
    private static String key(String fileName, AnimationAsset anim) throws Exception {
        if (fileName == null) return null;
        File f = new File(fileName).getAbsoluteFile();
        BasicFileAttributes a = Files.readAttributes(f.toPath(), BasicFileAttributes.class);
        if (!a.isRegularFile()) return null;
        SkinningData skin = anim == null || anim.assetParams == null || anim.assetParams.animationsMesh == null
            ? null : anim.assetParams.animationsMesh.skinningData;
        return f.getPath().toLowerCase(java.util.Locale.ROOT) + "|" + a.size() + "|" + a.lastModifiedTime().toMillis() + "|" + skinHash(skin);
    }

    private static String skinHash(SkinningData s) throws Exception {
        if (s == null) return "none";
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        java.util.TreeMap<String, Integer> bones = new java.util.TreeMap<>(s.boneIndices);
        out.writeInt(bones.size());
        for (Map.Entry<String, Integer> e : bones.entrySet()) {
            out.writeUTF(e.getKey());
            out.writeInt(e.getValue());
        }
        writeInts(out, s.skeletonHierarchy);
        writeMatrices(out, s.bindPose);
        writeMatrices(out, s.inverseBindPose);
        writeMatrices(out, s.boneOffset);
        md.update(bytes.toByteArray());
        return HexFormat.of().formatHex(md.digest(), 0, 12);
    }

    private static void writeInts(DataOutputStream out, List<Integer> l) throws IOException {
        if (l == null) { out.writeInt(-1); return; }
        out.writeInt(l.size());
        for (Integer i : l) out.writeInt(i == null ? Integer.MIN_VALUE : i);
    }

    private static void writeMatrices(DataOutputStream out, List<org.lwjgl.util.vector.Matrix4f> l) throws IOException {
        if (l == null) { out.writeInt(-1); return; }
        out.writeInt(l.size());
        for (org.lwjgl.util.vector.Matrix4f m : l) {
            if (m == null) { out.writeBoolean(false); continue; }
            out.writeBoolean(true);
            float[] v = {m.m00, m.m01, m.m02, m.m03, m.m10, m.m11, m.m12, m.m13, m.m20, m.m21, m.m22, m.m23, m.m30, m.m31, m.m32, m.m33};
            for (float x : v) out.writeInt(Float.floatToRawIntBits(x));
        }
    }

    // ---- the clips, to bytes and back ------------------------------------------------------------

    /** The clips of a scene, or null when the scene holds anything else (left to the game). */
    @SuppressWarnings("unchecked")
    static byte[] encode(ProcessedAiScene scene) throws Exception {
        // The game hands this scene only to AnimationAsset.onLoadedX, whose applyToAnimation uses nothing
        // but the skeleton's clips; any meshes in the file are not part of the animation asset.
        Object skeleton = sceneSkeleton.get(scene);
        if (skeleton == null) return reject("no skeleton");
        HashMap<String, AnimationClip> clips = (HashMap<String, AnimationClip>) skeletonClips.get(skeleton);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(clips.size());
        for (Map.Entry<String, AnimationClip> e : clips.entrySet()) { // HashMap order, kept on rebuild
            AnimationClip c = e.getValue();
            if (c == null) return reject("a missing clip");
            if (clipSimActive.getBoolean(c)) return reject("a clip already marked active");
            if (!((List<?>) clipRootMotion.get(c)).isEmpty()) return reject("root-motion keyframes");
            Keyframe[] kfs = (Keyframe[]) clipKeyframes.get(c);
            writeString(out, e.getKey());
            writeString(out, c.name);
            out.writeInt(Float.floatToRawIntBits(clipDuration.getFloat(c)));
            out.writeBoolean(c.keepLastFrame);
            out.writeBoolean(c.isRagdoll);
            // vectors in order of first use; keyframes refer to them by number (keeps any sharing)
            IdentityHashMap<Object, Integer> ids = new IdentityHashMap<>();
            List<Object> vectors = new ArrayList<>();
            for (Keyframe k : kfs) {
                if (k == null) return reject("a missing keyframe");
                for (Object v : new Object[] {k.rotation, k.position, k.scale}) {
                    if (v != null && !ids.containsKey(v)) { ids.put(v, vectors.size()); vectors.add(v); }
                }
            }
            out.writeInt(vectors.size());
            for (Object v : vectors) {
                if (v.getClass() == org.lwjgl.util.vector.Quaternion.class) {
                    org.lwjgl.util.vector.Quaternion q = (org.lwjgl.util.vector.Quaternion) v;
                    out.writeByte(1);
                    for (float x : new float[] {q.x, q.y, q.z, q.w}) out.writeInt(Float.floatToRawIntBits(x));
                } else if (v.getClass() == org.lwjgl.util.vector.Vector3f.class) {
                    org.lwjgl.util.vector.Vector3f p = (org.lwjgl.util.vector.Vector3f) v;
                    out.writeByte(0);
                    for (float x : new float[] {p.x, p.y, p.z}) out.writeInt(Float.floatToRawIntBits(x));
                } else {
                    return reject("a vector of type " + v.getClass().getName());
                }
            }
            out.writeInt(kfs.length);
            for (Keyframe k : kfs) {
                out.writeInt(k.bone);
                writeString(out, k.boneName);
                out.writeInt(Float.floatToRawIntBits(k.time));
                for (Object v : new Object[] {k.rotation, k.position, k.scale}) out.writeInt(v == null ? -1 : ids.get(v));
            }
        }
        return bytes.toByteArray();
    }

    private static final java.util.concurrent.atomic.AtomicInteger REJECTS = new java.util.concurrent.atomic.AtomicInteger();

    /** Why a file is left to the game (the first few reasons are logged). */
    private static byte[] reject(String why) {
        if (REJECTS.incrementAndGet() <= 5) Log.info("animation cache: a file left to the game because it holds " + why);
        return null;
    }

    /** The scene the game would have made: an empty skeleton holding the rebuilt clips. */
    @SuppressWarnings("unchecked")
    static ProcessedAiScene decode(byte[] data) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        ProcessedAiScene scene = (ProcessedAiScene) newScene.newInstance();
        Object skeleton = newSkeleton.newInstance();
        HashMap<String, AnimationClip> clips = (HashMap<String, AnimationClip>) skeletonClips.get(skeleton);
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            String key = readString(in);
            String name = readString(in);
            float duration = Float.intBitsToFloat(in.readInt());
            boolean keepLast = in.readBoolean();
            boolean ragdoll = in.readBoolean();
            Object[] vectors = new Object[in.readInt()];
            for (int v = 0; v < vectors.length; v++) {
                int type = in.readByte();
                if (type == 1) {
                    vectors[v] = new org.lwjgl.util.vector.Quaternion(Float.intBitsToFloat(in.readInt()), Float.intBitsToFloat(in.readInt()),
                        Float.intBitsToFloat(in.readInt()), Float.intBitsToFloat(in.readInt()));
                } else {
                    vectors[v] = new org.lwjgl.util.vector.Vector3f(Float.intBitsToFloat(in.readInt()), Float.intBitsToFloat(in.readInt()),
                        Float.intBitsToFloat(in.readInt()));
                }
            }
            int kn = in.readInt();
            List<Keyframe> kfs = new ArrayList<>(kn);
            for (int k = 0; k < kn; k++) {
                Keyframe f = new Keyframe();
                f.bone = in.readInt();
                f.boneName = readString(in);
                f.time = Float.intBitsToFloat(in.readInt());
                int r = in.readInt(), p = in.readInt(), s = in.readInt();
                f.rotation = r < 0 ? null : (org.lwjgl.util.vector.Quaternion) vectors[r];
                f.position = p < 0 ? null : (org.lwjgl.util.vector.Vector3f) vectors[p];
                f.scale = s < 0 ? null : (org.lwjgl.util.vector.Vector3f) vectors[s];
                kfs.add(f);
            }
            clips.put(key, new AnimationClip(duration, kfs, name, keepLast, ragdoll)); // the game's own constructor
        }
        sceneSkeleton.set(scene, skeleton);
        return scene;
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        out.writeBoolean(s != null);
        if (s != null) out.writeUTF(s);
    }

    private static String readString(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    // ---- the pack file ---------------------------------------------------------------------------

    private static void load() {
        try {
            if (!Files.isRegularFile(packFile)) return;
            try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(packFile), 1 << 20))) {
                if (in.readInt() != 0x505A5241 || in.readInt() != FORMAT) return;
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    String key = in.readUTF();
                    byte[] data = new byte[in.readInt()];
                    in.readFully(data);
                    LOADED.put(key, data);
                }
            }
        } catch (Throwable t) {
            LOADED.clear(); // a damaged file is ignored and written again
            Log.info("animation cache file unreadable, rebuilt this start: " + t);
        }
    }

    /** Writes the pack once no animation has been added for 15 seconds, and again at shutdown. */
    private static synchronized void startSaver() {
        if (saverStarted) return;
        saverStarted = true;
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Thread.sleep(5000);
                    if (System.nanoTime() - lastStore > 15_000_000_000L) {
                        save();
                        return;
                    }
                }
            } catch (InterruptedException e) {
                // the JVM is ending
            }
        }, "PZRemedy-animation-cache");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        Runtime.getRuntime().addShutdownHook(new Thread(AnimCache::save, "PZRemedy-animation-cache-save"));
    }

    private static volatile boolean saved;

    private static synchronized void save() {
        try {
            if (saved || stored.sum() == 0 || packFile == null) return; // once per start: see below
            Map<String, byte[]> keep = new java.util.TreeMap<>(USED); // only what this game version still uses
            Files.createDirectories(packFile.getParent());
            Path tmp = packFile.resolveSibling(packFile.getFileName() + ".pzremedy-tmp");
            try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(tmp), 1 << 20))) {
                out.writeInt(0x505A5241);
                out.writeInt(FORMAT);
                out.writeInt(keep.size());
                for (Map.Entry<String, byte[]> e : keep.entrySet()) {
                    out.writeUTF(e.getKey());
                    out.writeInt(e.getValue().length);
                    out.write(e.getValue());
                }
            }
            Files.move(tmp, packFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            // older packs (other game versions) are no longer read
            try (var old = Files.newDirectoryStream(packFile.getParent(), "animations-*.bin")) {
                for (Path p : old) if (!p.equals(packFile)) Files.deleteIfExists(p);
            }
            Log.info("animation cache saved: " + keep.size() + " animation files, " + Files.size(packFile) / 1024 + " KB");
            // The game holds the clips now; the bytes are not needed again this start. An animation that loads
            // later this start is imported as usual and joins the cache on the next start.
            saved = true;
            LOADED.clear();
            USED.clear();
        } catch (Throwable t) {
            Log.info("animation cache not saved: " + t);
        }
    }

    /**
     * World loading starts (a server loads its animations before that): keep what was added, or, when
     * everything came from the cache, just drop the bytes.
     */
    static synchronized void loadingOver() {
        if (saved || active == null || !active) return;
        if (stored.sum() > 0) {
            save();
        } else {
            saved = true;
            LOADED.clear();
            USED.clear();
        }
    }

    static String summary() {
        return String.format("animation cache: %d from the cache, %d imported%s", hits.sum(), misses.sum(),
            verified.sum() > 0 ? String.format(" (TEST: %d compared with the game's import, %d different)", verified.sum(), mismatches.sum()) : "");
    }
}
