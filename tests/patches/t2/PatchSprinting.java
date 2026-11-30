package t2;

import me.zed_0xff.zombie_buddy.Patch;

@Patch(className = "zombie.characters.IsoGameCharacter", methodName = "isSprinting")
public class PatchSprinting {
    public static int calls;

    @Patch.OnEnter
    public static void enter() { calls++; }
}
