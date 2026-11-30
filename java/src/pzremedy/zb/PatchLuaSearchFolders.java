package pzremedy.zb;

import java.io.File;
import java.net.URI;
import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** LuaManager.searchFolders: one listing and one canonical path per folder. */
@Patch(className = "zombie.Lua.LuaManager", methodName = "searchFolders", strictMatch = true)
public final class PatchLuaSearchFolders {
    private PatchLuaSearchFolders() {}

    @Patch.OnEnter(skipOn = true)
    public static boolean enter(URI base, File fo) {
        return Hooks.viaZombieBuddy() && Hooks.luaSearchFolders(base, fo);
    }
}
