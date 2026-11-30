package pzremedy;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Adds a call to {@link Hooks} at the start of a few methods, using the JDK's own class-file
 * API (no ByteBuddy). In Java terms:
 *
 * <pre>
 * ZomboidFileSystem.searchFolders(File fo):       if (Hooks.searchFolders(this, fo)) return;
 * ZomboidFileSystem.getRelativeFile(URI, String): String r = Hooks.relativeFile(root, s); if (r != null) return r;
 * ZomboidFileSystem.loadMods(String):             Hooks.modsLoading();
 * ZomboidFileSystem.loadModPackFiles():           Hooks.modsLoaded();
 * viewpoint.platform.PackPath.real(Path):         Path r = Hooks.packReal(p); if (r != null) return r;
 * MainScreenState.enter():                        Hooks.mainMenu();
 * IsoMetaGrid.checkVehiclesZones():               if (Hooks.vehicleZones(this)) return;
 * </pre>
 *
 * Each method is handled on its own: a method that is missing, or whose code differs from the
 * version PZRemedy was checked against (see {@link Fingerprint}), is left as it is and the rest
 * still apply. A class that cannot be rewritten at all is left unchanged.
 */
final class AgentTransformer implements ClassFileTransformer {
    /** Classes this transformer rewrites (internal names). */
    static final java.util.Set<String> TARGETS = java.util.Set.of(
        "zombie/ZomboidFileSystem", "viewpoint/platform/PackPath", "zombie/scripting/ScriptParser",
        "zombie/Lua/LuaManager", "zombie/gameStates/MainScreenState",
        "zombie/iso/IsoMetaGrid", "zombie/MapCollisionData", "zombie/iso/MapFiles",
        "zombie/iso/worldgen/zombie/ClosestSelectionType$1", "zombie/iso/worldgen/zombie/ClosestSelectionType$2",
        "zombie/iso/worldgen/zombie/ClosestSelectionType$3", "zombie/iso/worldgen/zombie/ZombieVoronoi",
        "zombie/network/NetChecksum$Checksummer", "zombie/buildingRooms/BuildingRoomsEditor",
        "zombie/core/skinnedmodel/model/FileTask_LoadAnimation");

    private static final ClassDesc HOOKS = ClassDesc.of("pzremedy.Hooks");
    /** Target classes this transformer was shown when they first loaded (see Agent.catchUp). */
    static final java.util.Set<String> SEEN = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final ClassDesc FILE = ClassDesc.of("java.io.File");
    private static final ClassDesc URI_ = ClassDesc.of("java.net.URI");
    private static final ClassDesc STRING = ConstantDescs.CD_String;
    private static final ClassDesc PATH = ClassDesc.of("java.nio.file.Path");
    private static final MethodTypeDesc VOID = MethodTypeDesc.of(ConstantDescs.CD_void);

    /** One method to add a call to. checked = only when its fingerprint is known. */
    private record Target(String method, String desc, boolean checked, Consumer<CodeBuilder> code) {}

    private static Target call(String method, String desc, String hook) {
        return new Target(method, desc, false, b -> b.invokestatic(HOOKS, hook, VOID));
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> redefined,
                            ProtectionDomain pd, byte[] bytes) {
        if (name == null) return null;
        // one transformer for first loads and every later retransformation (see Agent.start)
        if (!TARGETS.contains(name)) return null;
        SEEN.add(name);
        Log.verbose("transform pass for " + name + (redefined == null ? " (first load)" : " (retransform/redefine)")
            + " on thread " + Thread.currentThread().getName());
        // the injected call must reach this very Hooks class (the one premain set up), not
        // another copy or none: a class loader that cannot see it gets no rewrite
        if (loader != null && !seesOurHooks(loader)) {
            Log.info("left " + name.replace('/', '.') + " unchanged: its class loader does not see PZRemedy's agent");
            return null;
        }
        try {
            return switch (name) {
                case "zombie/ZomboidFileSystem" -> zomboidFileSystem(bytes, loader);
                case "viewpoint/platform/PackPath" -> rewrite(bytes, loader, name, List.of(
                    new Target("real", Hooks.REAL_DESC, true, b -> {
                        b.aload(0).invokestatic(HOOKS, "packReal", MethodTypeDesc.of(PATH, PATH)).dup();
                        b.ifThen(Opcode.IFNONNULL, t -> t.areturn());
                        b.pop();
                    })));
                case "zombie/scripting/ScriptParser" -> !Hooks.SCRIPTS ? null : rewrite(bytes, loader, name, List.of(
                    new Target("parseTokens", Hooks.TOKENS_DESC, true, b -> {
                        b.aload(0).invokestatic(HOOKS, "parseTokens",
                            MethodTypeDesc.of(ClassDesc.of("java.util.ArrayList"), STRING)).dup();
                        b.ifThen(Opcode.IFNONNULL, t -> t.areturn());
                        b.pop();
                    })));
                case "zombie/Lua/LuaManager" -> !Hooks.LUA ? null : rewrite(bytes, loader, name, List.of(
                    new Target("searchFolders", Hooks.LUA_SEARCH_DESC, true, b -> {
                        b.aload(0).aload(1)
                         .invokestatic(HOOKS, "luaSearchFolders", MethodTypeDesc.of(ConstantDescs.CD_boolean, URI_, FILE));
                        b.ifThen(Opcode.IFNE, t -> t.return_());
                    })));
                case "zombie/iso/IsoMetaGrid" -> !Hooks.VEHICLE_ZONES ? null : rewrite(bytes, loader, name, List.of(
                    new Target("checkVehiclesZones", "()V", true, b -> {
                        b.aload(0).invokestatic(HOOKS, "vehicleZones", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object));
                        b.ifThen(Opcode.IFNE, t -> t.return_());
                    })));
                case "zombie/MapCollisionData" -> collisionInit(bytes, loader, name);
                case "zombie/iso/MapFiles" -> !Hooks.LOTHEADERS ? null : rewrite(bytes, loader, name, List.of(
                    new Target("getLotHeader", "(II)Lzombie/iso/LotHeader;", true, b -> {
                        ClassDesc lh = ClassDesc.of("zombie.iso.LotHeader");
                        b.aload(0).iload(1).iload(2)
                         .invokestatic(HOOKS, "lotHeader", MethodTypeDesc.of(lh, ConstantDescs.CD_Object, ConstantDescs.CD_int, ConstantDescs.CD_int)).dup();
                        b.ifThen(Opcode.IFNONNULL, t -> t.areturn());
                        b.pop();
                    })));
                case "zombie/iso/worldgen/zombie/ClosestSelectionType$1" -> closest(bytes, loader, name, 1);
                case "zombie/iso/worldgen/zombie/ClosestSelectionType$2" -> closest(bytes, loader, name, 2);
                case "zombie/iso/worldgen/zombie/ClosestSelectionType$3" -> closest(bytes, loader, name, 3);
                case "zombie/iso/worldgen/zombie/ZombieVoronoi" -> !Hooks.ZOMBIE_NOISE ? null : rewrite(bytes, loader, name, List.of(
                    new Target("evaluateNoise", "(DDLjava/util/Random;Ljava/util/List;)D", true, b -> {
                        ClassDesc zv = ClassDesc.of("zombie.iso.worldgen.zombie.ZombieVoronoi");
                        ClassDesc sel = ClassDesc.of("zombie.iso.worldgen.zombie.ClosestSelection");
                        b.invokestatic(HOOKS, "voronoiReady", MethodTypeDesc.of(ConstantDescs.CD_boolean));
                        b.ifThen(Opcode.IFNE, t -> t
                            .aload(0).getfield(zv, "seed", ConstantDescs.CD_long)
                            .aload(0).getfield(zv, "numberPoints", ConstantDescs.CD_int)
                            .aload(0).getfield(zv, "closestPoint", sel)
                            .dload(1).dload(3).aload(5).aload(6)
                            .invokestatic(HOOKS, "voronoiNoise", MethodTypeDesc.of(ConstantDescs.CD_double,
                                ConstantDescs.CD_long, ConstantDescs.CD_int, sel, ConstantDescs.CD_double, ConstantDescs.CD_double,
                                ClassDesc.of("java.util.Random"), ClassDesc.of("java.util.List")))
                            .dreturn());
                    })));
                case "zombie/network/NetChecksum$Checksummer" -> !Hooks.READ_AHEAD ? null : swapCall(bytes, loader, name,
                    "addFile", "(Ljava/lang/String;Ljava/lang/String;)V",
                    "java/nio/file/Files", "readAllBytes", "(Ljava/nio/file/Path;)[B", "checksumBytes");
                case "zombie/buildingRooms/BuildingRoomsEditor" -> !Hooks.ROOM_IDS ? null : roomIds(bytes, loader, name);
                case "zombie/core/skinnedmodel/model/FileTask_LoadAnimation" -> !Hooks.ANIM_CACHE ? null : animCache(bytes, loader, name);
                case "zombie/gameStates/MainScreenState" ->
                    rewrite(bytes, loader, name, List.of(call("enter", "()V", "mainMenu")));
                default -> null;
            };
        } catch (Throwable t) {
            Log.info("left " + name.replace('/', '.') + " unchanged: " + t);
            return null;
        }
    }

    private static byte[] zomboidFileSystem(byte[] bytes, ClassLoader loader) {
        List<Target> targets = new ArrayList<>();
        boolean scan = Hooks.SCAN
            && Fingerprint.known(bytes, "zombie.ZomboidFileSystem", "searchFolders", Hooks.SEARCH_DESC)
            && Fingerprint.known(bytes, "zombie.ZomboidFileSystem", "getRelativeFile", Hooks.RELATIVE_DESC);
        if (scan) {
            targets.add(new Target("searchFolders", Hooks.SEARCH_DESC, false, b -> {
                b.aload(0).aload(1)
                 .invokestatic(HOOKS, "searchFolders", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object, FILE));
                b.ifThen(Opcode.IFNE, t -> t.return_());
            }));
            targets.add(new Target("getRelativeFile", Hooks.RELATIVE_DESC, false, b -> {
                b.aload(1).aload(2).invokestatic(HOOKS, "relativeFile", MethodTypeDesc.of(STRING, URI_, STRING)).dup();
                b.ifThen(Opcode.IFNONNULL, t -> t.areturn());
                b.pop();
            }));
        }
        if (ZbBatch.ON) {
            ClassModel cm = ClassFile.of().parse(bytes);
            // Batching ends at loadModPackFiles, which GameWindow.init calls right after
            // loadMods("default") has returned, so ZombieBuddy has certainly loaded every Java mod
            // by then whatever order the patches on loadMods run in. Only start where that end exists.
            if (has(cm, "loadMods", "(Ljava/lang/String;)V") && has(cm, "loadModPackFiles", "()V")) {
                targets.add(call("loadMods", "(Ljava/lang/String;)V", "modsLoading"));
                targets.add(call("loadModPackFiles", "()V", "modsLoaded"));
            } else {
                Log.info("ZomboidFileSystem.loadMods or loadModPackFiles has changed: ZombieBuddy patching left as it is");
            }
        }
        return targets.isEmpty() ? null : rewrite(bytes, loader, "zombie/ZomboidFileSystem", targets);
    }

    private static boolean seesOurHooks(ClassLoader loader) {
        try {
            return Class.forName("pzremedy.Hooks", false, loader) == Hooks.class;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean has(ClassModel cm, String method, String desc) {
        for (MethodModel m : cm.methods()) if (is(m, method, desc)) return true;
        return false;
    }

    private static boolean is(MethodModel m, String name, String desc) {
        return m.methodName().equalsString(name) && m.methodType().equalsString(desc);
    }

    private static byte[] rewrite(byte[] bytes, ClassLoader loader, String name, List<Target> targets) {
        ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.defaultResolver().orElse(ClassHierarchyResolver.ofResourceParsing(cl))));
        String dotted = name.replace('/', '.');
        byte[] out = bytes;
        List<String> done = new ArrayList<>();
        for (Target t : targets) {
            ClassModel model = cf.parse(out);
            if (!has(model, t.method(), t.desc())) {
                Log.info(dotted + "." + t.method() + " not found: left as it is");
                continue;
            }
            if (t.checked() && !Fingerprint.known(out, dotted, t.method(), t.desc())) continue;
            out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
                m -> is(m, t.method(), t.desc()), atStart(t.code())));
            done.add(t.method());
        }
        if (done.isEmpty()) return null;
        if (LOGGED.add(dotted)) Log.info("sped up " + dotted + " " + done);
        else Log.verbose("sped up " + dotted + " " + done + " again (it was retransformed)");
        return out;
    }

    /** ClosestSelectionType$mode.getClosest: if (Hooks.closestReady()) return Hooks.closest(mode, x, y, points); */
    private static byte[] closest(byte[] bytes, ClassLoader loader, String name, int mode) {
        if (!Hooks.ZOMBIE_NOISE) return null;
        // the distance formula is in the lambda: it must match too
        if (!Fingerprint.known(bytes, name.replace('/', '.'), "lambda$getClosest$0",
                "(DDLzombie/iso/worldgen/zombie/Coord;)Ljava/lang/Double;")) return null;
        return rewrite(bytes, loader, name, List.of(new Target("getClosest", "(DDLjava/util/List;)D", true, b -> {
            b.invokestatic(HOOKS, "closestReady", MethodTypeDesc.of(ConstantDescs.CD_boolean));
            b.ifThen(Opcode.IFNE, t -> t.loadConstant(mode).dload(1).dload(3).aload(5)
                .invokestatic(HOOKS, "closest", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_int,
                    ConstantDescs.CD_double, ConstantDescs.CD_double, ClassDesc.of("java.util.List")))
                .dreturn());
        })));
    }

    /**
     * MapCollisionData.init(IsoMetaGrid), near the end of every world load on clients, servers and single
     * player: Hooks.worldLoaded() at the start (the world-load report), and, with the collision fix on and the
     * method fingerprint-checked, its LotHeader.getZombieIntensityForChunk calls go to the cached version.
     */
    private static byte[] collisionInit(byte[] bytes, ClassLoader loader, String name) {
        String method = "init", desc = "(Lzombie/iso/IsoMetaGrid;)V", dotted = name.replace('/', '.');
        ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.defaultResolver().orElse(ClassHierarchyResolver.ofResourceParsing(cl))));
        ClassModel model = cf.parse(bytes);
        if (!has(model, method, desc)) return null;
        boolean swap = Hooks.COLLISION && Fingerprint.known(bytes, dotted, method, desc);
        CodeTransform report = atStart(b -> b.invokestatic(HOOKS, "worldLoaded", VOID));
        CodeTransform swapIntensity = (b, e) -> {
            if (swap && e instanceof java.lang.classfile.instruction.InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals("zombie/iso/LotHeader") && i.name().equalsString("getZombieIntensityForChunk")
                && i.type().equalsString("(Lzombie/iso/LotHeader;II)I")) {
                b.invokestatic(HOOKS, "zombieIntensityForChunk", MethodTypeDesc.ofDescriptor("(Lzombie/iso/LotHeader;II)I"));
            } else {
                b.with(e);
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> is(m, method, desc), report.andThen(swapIntensity)));
        if (LOGGED.add(dotted)) Log.info("sped up " + dotted + " [init" + (swap ? "" : ": world-load report only") + "]");
        return out;
    }

    /**
     * FileTask_LoadAnimation.loadX(): at the start, a scene from the animation cache is returned when there
     * is one; and its ProcessedAiScene.process(params) call goes through Hooks.animProcessed, which runs it
     * and keeps the result. Nothing else changes.
     */
    private static byte[] animCache(byte[] bytes, ClassLoader loader, String name) {
        String method = "loadX", desc = "()Lzombie/core/skinnedmodel/model/jassimp/ProcessedAiScene;";
        String dotted = name.replace('/', '.');
        if (!Fingerprint.known(bytes, dotted, method, desc)) return null;
        ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.defaultResolver().orElse(ClassHierarchyResolver.ofResourceParsing(cl))));
        ClassModel model = cf.parse(bytes);
        ClassDesc self = ClassDesc.ofInternalName(name);
        ClassDesc scene = ClassDesc.of("zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene");
        ClassDesc params = ClassDesc.of("zombie.core.skinnedmodel.model.jassimp.ProcessedAiSceneParams");
        ClassDesc asset = ClassDesc.of("zombie.core.skinnedmodel.model.AnimationAsset");
        int[] swapped = {0};
        CodeTransform start = atStart(b -> {
            b.aload(0).getfield(self, "fileName", STRING).aload(0).getfield(self, "anim", asset)
             .invokestatic(HOOKS, "animCached", MethodTypeDesc.of(scene, STRING, asset)).dup();
            b.ifThen(Opcode.IFNONNULL, t -> t.areturn());
            b.pop();
        });
        CodeTransform swap = (b, e) -> {
            if (e instanceof java.lang.classfile.instruction.InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals("zombie/core/skinnedmodel/model/jassimp/ProcessedAiScene")
                && i.name().equalsString("process")) {
                b.invokestatic(HOOKS, "animProcessed", MethodTypeDesc.of(scene, params));
                swapped[0]++;
            } else {
                b.with(e);
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> is(m, method, desc), start.andThen(swap)));
        if (swapped[0] != 1) return null;
        if (LOGGED.add(dotted)) Log.info("sped up " + dotted + " [" + method + "]");
        return out;
    }

    /**
     * BuildingRoomsEditor.checkBuildingAndRoomIDs(IsoMetaCell): Hooks.roomIndexReset() at the start, and
     * each roomList.indexOf(o) becomes Hooks.roomIndexOf(roomList, o). Nothing else changes.
     */
    private static byte[] roomIds(byte[] bytes, ClassLoader loader, String name) {
        String method = "checkBuildingAndRoomIDs", desc = "(Lzombie/iso/IsoMetaCell;)V";
        String dotted = name.replace('/', '.');
        if (!Fingerprint.known(bytes, dotted, method, desc)) return null;
        ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.defaultResolver().orElse(ClassHierarchyResolver.ofResourceParsing(cl))));
        ClassModel model = cf.parse(bytes);
        int[] swapped = {0};
        ClassDesc arrayList = ClassDesc.of("java.util.ArrayList");
        CodeTransform swap = (b, e) -> {
            if (e instanceof java.lang.classfile.instruction.InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
                && i.owner().asInternalName().equals("java/util/ArrayList") && i.name().equalsString("indexOf")
                && i.type().equalsString("(Ljava/lang/Object;)I")) {
                b.invokestatic(HOOKS, "roomIndexOf", MethodTypeDesc.of(ConstantDescs.CD_int, arrayList, ConstantDescs.CD_Object));
                swapped[0]++;
            } else {
                b.with(e);
            }
        };
        CodeTransform reset = atStart(b -> b.invokestatic(HOOKS, "roomIndexReset", VOID));
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> is(m, method, desc), reset.andThen(swap)));
        if (swapped[0] == 0) return null;
        if (LOGGED.add(dotted)) Log.info("sped up " + dotted + " [" + method + "]");
        return out;
    }

    /**
     * Inside one fingerprint-checked method, sends every call to owner.callName(callDesc) to
     * Hooks.hook(callDesc) instead (same arguments, same result type). Nothing else changes.
     */
    private static byte[] swapCall(byte[] bytes, ClassLoader loader, String name, String method, String desc,
                                   String owner, String callName, String callDesc, String hook) {
        String dotted = name.replace('/', '.');
        if (!Fingerprint.known(bytes, dotted, method, desc)) return null;
        ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.defaultResolver().orElse(ClassHierarchyResolver.ofResourceParsing(cl))));
        ClassModel model = cf.parse(bytes);
        int[] swapped = {0};
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> is(m, method, desc), (b, e) -> {
            if (e instanceof java.lang.classfile.instruction.InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals(owner) && i.name().equalsString(callName)
                && i.type().equalsString(callDesc)) {
                b.invokestatic(HOOKS, hook, MethodTypeDesc.ofDescriptor(callDesc));
                swapped[0]++;
            } else {
                b.with(e);
            }
        }));
        if (swapped[0] == 0) return null;
        if (LOGGED.add(dotted)) Log.info("sped up " + dotted + " [" + method + "]");
        return out;
    }

    private static CodeTransform atStart(Consumer<CodeBuilder> code) {
        return new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
                code.accept(b);
            }

            @Override
            public void accept(CodeBuilder b, CodeElement e) {
                b.with(e);
            }
        };
    }
}
