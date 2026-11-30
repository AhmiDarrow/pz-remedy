package t3;

import me.zed_0xff.zombie_buddy.Patch;

/** A second mod patching the same method as t1, as Viewpoint add-ons do. */
@Patch(className = "zombie.characters.IsoGameCharacter", methodName = "isRunning")
public class PatchRunningAgain {
    public static int calls;

    @Patch.OnExit
    public static void exit() { calls++; }
}
