package pzremedy;

import java.io.FileOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.CodeBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

/**
 * Pretends the game was updated: writes a projectzomboid.jar whose ZomboidFileSystem.searchFolders
 * has one extra instruction (the other target classes unchanged), then checks that PZRemedy
 * notices. Fingerprint.known must say no for that method and yes for the untouched one, and the
 * Doctor run by tests/run_tests.py on this folder must report it CHANGED.
 *
 *   java -cp <classes> pzremedy.ChangedGame <real game folder> <empty folder>
 */
public final class ChangedGame {
    public static void main(String[] a) throws Exception {
        Path real = Path.of(a[0], "projectzomboid.jar");
        Path out = Path.of(a[1]);
        Files.createDirectories(out);
        int failures = 0;
        try (JarFile in = new JarFile(real.toFile());
             JarOutputStream jar = new JarOutputStream(new FileOutputStream(out.resolve("projectzomboid.jar").toFile()))) {
            for (String name : new String[]{"zombie/ZomboidFileSystem.class", "zombie/Lua/LuaManager.class",
                                            "zombie/scripting/ScriptParser.class"}) {
                byte[] bytes = in.getInputStream(in.getJarEntry(name)).readAllBytes();
                if (name.equals("zombie/ZomboidFileSystem.class")) {
                    ClassFile cf = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS);
                    bytes = cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethodBodies(
                        m -> m.methodName().equalsString("searchFolders"),
                        new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder b) {
                                b.nop();
                            }

                            @Override
                            public void accept(CodeBuilder b, CodeElement e) {
                                b.with(e);
                            }
                        }));
                    if (Fingerprint.known(bytes, "zombie.ZomboidFileSystem", "searchFolders", Hooks.SEARCH_DESC)) {
                        System.out.println("WRONG: a changed searchFolders still counts as known");
                        failures++;
                    }
                    if (!Fingerprint.known(bytes, "zombie.ZomboidFileSystem", "getRelativeFile", Hooks.RELATIVE_DESC)) {
                        System.out.println("WRONG: the untouched getRelativeFile no longer counts as known");
                        failures++;
                    }
                }
                jar.putNextEntry(new JarEntry(name));
                jar.write(bytes);
                jar.closeEntry();
            }
        }
        System.out.println(failures == 0 ? "CHANGED GAME NOTICED" : "CHANGED GAME NOT NOTICED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
