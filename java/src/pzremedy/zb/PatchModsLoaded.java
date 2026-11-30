package pzremedy.zb;

import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** ZomboidFileSystem.loadModPackFiles runs right after mod loading: apply the batched ZombieBuddy patches. */
@Patch(className = "zombie.ZomboidFileSystem", methodName = "loadModPackFiles")
public final class PatchModsLoaded {
    private PatchModsLoaded() {}

    @Patch.OnEnter
    public static void enter() {
        if (Hooks.viaZombieBuddy()) Hooks.modsLoaded();
    }
}
