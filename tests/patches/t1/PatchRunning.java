package t1;

import me.zed_0xff.zombie_buddy.Patch;

@Patch(className = "zombie.characters.IsoGameCharacter", methodName = "isRunning")
public class PatchRunning {
    public static int calls;

    @Patch.OnEnter
    public static void enter() { calls++; }
}
