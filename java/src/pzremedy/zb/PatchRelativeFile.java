package pzremedy.zb;

import java.net.URI;
import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** ZomboidFileSystem.getRelativeFile(URI, String): no disk check for paths the scan just listed. */
@Patch(className = "zombie.ZomboidFileSystem", methodName = "getRelativeFile", strictMatch = true)
public final class PatchRelativeFile {
    private PatchRelativeFile() {}

    // Plain (unannotated) leading parameters on both advice methods, and strictMatch: ZombieBuddy
    // then patches only getRelativeFile(URI, String). An advice method without them (or with
    // @Argument) makes it patch every getRelativeFile overload, and the class fails to transform.
    @Patch.OnEnter(skipOn = true)
    public static boolean enter(URI root, String path, @Patch.Local("pzrRel") String rel) {
        if (!Hooks.viaZombieBuddy()) return false;
        rel = Hooks.relativeFile(root, path);
        return rel != null;
    }

    @Patch.OnExit
    public static void exit(URI root, String path, @Patch.Return(readOnly = false) String result,
                            @Patch.Local("pzrRel") String rel) {
        if (rel != null) result = rel;
    }
}
