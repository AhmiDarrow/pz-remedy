package t2;

import me.zed_0xff.zombie_buddy.Patch;

@Patch(className = "zombie.characters.IsoPlayer", methodName = "isLocalPlayer")
public class PatchPlayer {
    public static int calls;

    @Patch.OnExit
    public static void exit() { calls++; }
}
