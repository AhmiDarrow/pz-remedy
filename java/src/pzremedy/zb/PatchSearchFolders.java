package pzremedy.zb;

import java.io.File;
import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** ZomboidFileSystem.searchFolders: one walk per mod folder instead of a disk check per file. */
@Patch(className = "zombie.ZomboidFileSystem", methodName = "searchFolders", strictMatch = true)
public final class PatchSearchFolders {
    private PatchSearchFolders() {}

    @Patch.OnEnter(skipOn = true)
    // plain leading parameter: ZombieBuddy matches the exact signature searchFolders(File)
    public static boolean enter(File fo, @Patch.This Object self) {
        return Hooks.viaZombieBuddy() && Hooks.searchFolders(self, fo);
    }
}
