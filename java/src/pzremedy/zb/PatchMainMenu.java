package pzremedy.zb;

import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** Logs what PZRemedy did once the main menu opens. */
@Patch(className = "zombie.gameStates.MainScreenState", methodName = "enter")
public final class PatchMainMenu {
    private PatchMainMenu() {}

    @Patch.OnEnter
    public static void enter() {
        if (Hooks.viaZombieBuddy()) Hooks.mainMenu();
    }
}
