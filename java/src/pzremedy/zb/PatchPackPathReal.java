package pzremedy.zb;

import java.nio.file.Path;
import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** Project Viewpoint's PackPath.real: remembered folder listings instead of toRealPath per model. */
@Patch(className = "viewpoint.platform.PackPath", methodName = "real", strictMatch = true)
public final class PatchPackPathReal {
    private PatchPackPathReal() {}

    @Patch.OnEnter(skipOn = true)
    // plain leading parameter: ZombieBuddy matches the exact signature real(Path)
    public static boolean enter(Path path, @Patch.Local("pzrReal") Path real) {
        if (!Hooks.viaZombieBuddy()) return false;
        real = Hooks.packReal(path);
        return real != null;
    }

    @Patch.OnExit
    public static void exit(Path path, @Patch.Return(readOnly = false) Path result, @Patch.Local("pzrReal") Path real) {
        if (real != null) result = real;
    }
}
