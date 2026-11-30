package pzremedy.zb;

import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** IsoMetaGrid.checkVehiclesZones: one pass instead of comparing every zone with every zone before it. */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "checkVehiclesZones")
public final class PatchVehicleZones {
    private PatchVehicleZones() {}

    @Patch.OnEnter(skipOn = true)
    public static boolean enter(@Patch.This Object grid) {
        return Hooks.viaZombieBuddy() && Hooks.vehicleZones(grid);
    }
}
