package t3;

import me.zed_0xff.zombie_buddy.Patch;

@Patch(className = "zombie.core.Core", methodName = "EndFrameUI")
public class PatchCore {
    public static int calls;

    @Patch.OnEnter
    public static void enter() { calls++; }
}
