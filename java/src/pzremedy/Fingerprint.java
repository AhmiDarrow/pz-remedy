package pzremedy;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/**
 * PZRemedy only replaces code it was checked against. Each target method is reduced to its
 * instructions (opcodes, the fields, methods, classes and constants they name, local slots,
 * jumps as positions, and its try/catch ranges), which stays the same when the game is rebuilt without changing
 * that method, and changes when the method's code changes. If a game, ZombieBuddy or
 * Viewpoint update changes a target method, its fingerprint no longer matches, PZRemedy
 * leaves that method alone, and the console says so.
 *
 * To support a new version: check that PZRemedy's code still matches what the method does
 * (tests/run_tests.py), then add the new fingerprint below.
 *   java -cp PZRemedy.jar pzremedy.Fingerprint <jar> <class> <method> <descriptor>
 */
public final class Fingerprint {
    private Fingerprint() {}

    /** "class.method descriptor" -> fingerprints of the versions PZRemedy was checked against. */
    static final Map<String, Set<String>> KNOWN = Map.ofEntries(
        Map.entry("zombie.ZomboidFileSystem.searchFolders (Ljava/io/File;)V", Set.of(
            "b8764130b9202c6f")), // 42.22.2
        Map.entry("zombie.ZomboidFileSystem.getRelativeFile (Ljava/net/URI;Ljava/lang/String;)Ljava/lang/String;", Set.of(
            "4068224c72a91555")), // 42.22.2
        Map.entry("zombie.scripting.ScriptParser.parseTokens (Ljava/lang/String;)Ljava/util/ArrayList;", Set.of(
            "bc2b311938d2d9bd")), // 42.22.2
        Map.entry("zombie.Lua.LuaManager.searchFolders (Ljava/net/URI;Ljava/io/File;)V", Set.of(
            "46c7d06cf7d2b326")), // 42.22.2
        Map.entry("zombie.iso.IsoMetaGrid.checkVehiclesZones ()V", Set.of(
            "3fffbcb46b8c6ebc")), // 42.22.2
        Map.entry("zombie.MapCollisionData.init (Lzombie/iso/IsoMetaGrid;)V", Set.of(
            "6bc6c2582278450a")), // 42.22.2
        Map.entry("zombie.iso.MapFiles.getLotHeader (II)Lzombie/iso/LotHeader;", Set.of(
            "5867d2f49e151304")), // 42.22.2
        Map.entry("zombie.iso.worldgen.zombie.ClosestSelectionType$1.getClosest (DDLjava/util/List;)D", Set.of(
            "78c058e52a55ebe3")), // 42.22.2
        Map.entry("zombie.iso.worldgen.zombie.ClosestSelectionType$2.getClosest (DDLjava/util/List;)D", Set.of(
            "cdc308cb0e4a258c")), // 42.22.2
        Map.entry("zombie.iso.worldgen.zombie.ClosestSelectionType$3.getClosest (DDLjava/util/List;)D", Set.of(
            "9f46796703c4fe06")), // 42.22.2
        // the distance formula lives in each class's lambda; it must be the checked one too
        Map.entry("zombie.iso.worldgen.zombie.ClosestSelectionType$1.lambda$getClosest$0 (DDLzombie/iso/worldgen/zombie/Coord;)Ljava/lang/Double;", Set.of(
            "30d5cf0ac01a962f")), // 42.22.2
        Map.entry("zombie.iso.worldgen.zombie.ClosestSelectionType$2.lambda$getClosest$0 (DDLzombie/iso/worldgen/zombie/Coord;)Ljava/lang/Double;", Set.of(
            "30d5cf0ac01a962f")), // 42.22.2
        Map.entry("zombie.iso.worldgen.zombie.ClosestSelectionType$3.lambda$getClosest$0 (DDLzombie/iso/worldgen/zombie/Coord;)Ljava/lang/Double;", Set.of(
            "30d5cf0ac01a962f")), // 42.22.2
        Map.entry("zombie.iso.worldgen.zombie.ZombieVoronoi.evaluateNoise (DDLjava/util/Random;Ljava/util/List;)D", Set.of(
            "03b20d7ac10709e2")), // 42.22.2
        Map.entry("zombie.network.NetChecksum$Checksummer.addFile (Ljava/lang/String;Ljava/lang/String;)V", Set.of(
            "1c66173e6026febe")), // 42.22.2
        Map.entry("zombie.buildingRooms.BuildingRoomsEditor.checkBuildingAndRoomIDs (Lzombie/iso/IsoMetaCell;)V", Set.of(
            "9133c1ba8202929b")), // 42.22.2
        Map.entry("zombie.core.skinnedmodel.model.FileTask_LoadAnimation.loadX ()Lzombie/core/skinnedmodel/model/jassimp/ProcessedAiScene;", Set.of(
            "0b81568b1b78f945")), // 42.22.2
        Map.entry("viewpoint.platform.PackPath.real (Ljava/nio/file/Path;)Ljava/nio/file/Path;", Set.of(
            "7114c585bb6c4324"))  // Viewpoint 0.1.7
    );

    private static final Map<String, Boolean> DECIDED = new HashMap<>();

    /** True when the method in these class bytes is one PZRemedy was checked against. Logs when not. */
    static synchronized boolean known(byte[] classBytes, String className, String method, String desc) {
        String key = className + "." + method + " " + desc;
        Boolean d = DECIDED.get(key);
        if (d != null) return d;
        String fp;
        try {
            fp = classBytes == null ? null : of(classBytes, method, desc);
        } catch (Throwable t) {
            fp = null; // unreadable: treat as changed
        }
        boolean ok = fp != null && KNOWN.getOrDefault(key, Set.of()).contains(fp);
        if (!ok) {
            Log.info(className + "." + method + (fp == null ? " not found" : " differs from the code PZRemedy was checked against (fingerprint " + fp + ")")
                + ": left as it is. Either a game update changed it (a PZRemedy update brings the speed-up back) or another mod"
                + " already changed it (that mod's version runs). Everything else works as normal.");
        }
        if (ok) Log.verbose(className + "." + method + ": checked, matches the code PZRemedy was tested with (" + fp + ")");
        DECIDED.put(key, ok);
        return ok;
    }

    /** Same check for a class already loaded: reads its class file from where it was loaded. */
    static boolean known(Class<?> cls, String method, String desc) {
        return known(classBytes(cls), cls.getName(), method, desc);
    }

    static byte[] classBytes(Class<?> cls) {
        String res = cls.getName().replace('.', '/') + ".class";
        ClassLoader cl = cls.getClassLoader() != null ? cls.getClassLoader() : ClassLoader.getSystemClassLoader();
        try (InputStream in = cl.getResourceAsStream(res)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    /** null when the method is not in the class. */
    static String of(byte[] classBytes, String method, String desc) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (MethodModel mm : cm.methods()) {
            if (!mm.methodName().equalsString(method) || !mm.methodType().equalsString(desc)) continue;
            StringBuilder sb = new StringBuilder();
            CodeModel code = mm.code().orElse(null);
            if (code == null) return null;
            Map<Label, Integer> labels = new HashMap<>();
            int n = 0;
            for (CodeElement e : code) if (e instanceof LabelTarget lt) labels.put(lt.label(), n++);
            for (CodeElement e : code) {
                if (!(e instanceof Instruction i)) {
                    if (e instanceof LabelTarget lt) sb.append('L').append(labels.get(lt.label())).append(';');
                    if (e instanceof ExceptionCatch ec) {
                        sb.append("catch L").append(labels.get(ec.tryStart())).append("-L").append(labels.get(ec.tryEnd()))
                          .append(" L").append(labels.get(ec.handler())).append(' ')
                          .append(ec.catchType().map(c -> c.asInternalName()).orElse("any")).append(';');
                    }
                    continue;
                }
                sb.append(i.opcode().name());
                switch (i) {
                    case InvokeInstruction x -> sb.append(' ').append(x.owner().asInternalName()).append('.')
                        .append(x.name().stringValue()).append(x.type().stringValue());
                    case FieldInstruction x -> sb.append(' ').append(x.owner().asInternalName()).append('.')
                        .append(x.name().stringValue()).append(':').append(x.type().stringValue());
                    case InvokeDynamicInstruction x -> sb.append(' ').append(x.name().stringValue()).append(x.type().stringValue());
                    case ConstantInstruction x -> sb.append(' ').append(x.constantValue());
                    case LoadInstruction x -> sb.append(' ').append(x.slot());
                    case StoreInstruction x -> sb.append(' ').append(x.slot());
                    case IncrementInstruction x -> sb.append(' ').append(x.slot()).append(',').append(x.constant());
                    case BranchInstruction x -> sb.append(" L").append(labels.get(x.target()));
                    case TypeCheckInstruction x -> sb.append(' ').append(x.type().asInternalName());
                    case NewObjectInstruction x -> sb.append(' ').append(x.className().asInternalName());
                    case NewReferenceArrayInstruction x -> sb.append(' ').append(x.componentType().asInternalName());
                    case TableSwitchInstruction x -> sb.append(' ').append(x.lowValue()).append('-').append(x.highValue());
                    case LookupSwitchInstruction x -> sb.append(' ').append(x.cases().size());
                    default -> { }
                }
                sb.append(';');
            }
            try {
                byte[] h = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(h, 0, 8);
            } catch (java.security.NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return null;
    }

    /** Prints a method's fingerprint: java -cp PZRemedy.jar pzremedy.Fingerprint jar class method desc */
    public static void main(String[] a) throws IOException {
        try (var jar = new java.util.jar.JarFile(a[0])) {
            var entry = jar.getJarEntry(a[1].replace('.', '/') + ".class");
            if (entry == null) {
                System.out.println("no class " + a[1] + " in " + a[0]);
                return;
            }
            byte[] bytes = jar.getInputStream(entry).readAllBytes();
            System.out.println(a[1] + "." + a[2] + " " + a[3] + " = " + of(bytes, a[2], a[3]));
        }
    }
}
