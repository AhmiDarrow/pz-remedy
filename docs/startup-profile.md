# Where Project Zomboid 42.22 start-up time goes (192 mods)

Measured on 2026-11-16: 30 launches from `Zomboid/Logs/*DebugLog.txt`, plus one profiled launch (JFR and a thread dump every 3 s). The PC is an i9-10900K with 64 GB of RAM, an RTX 3080 and an NVMe SSD. Other work kept the CPU busy, which makes runs vary by 2 to 3 times.

## Profiled launch (19:43), on the main thread
| Seconds | What | Fixed by PZRemedy? |
|---|---|---|
| ~9 | JVM and ZombieBuddy agent start, before the first log line | no |
| 35–75 | Viewpoint `PackPath.real` (`toRealPath` per path component) while loading model packs; 15 `pz-voxel-studio` packs plus Visible Loot, Shelves, … | **yes** |
| 40–60 | `ZomboidFileSystem.searchFolders` / `getRelativeFile`: game media at start-up (~20 s) and each mod's folders while loading mods (~35 s) | **yes** (agent: all; ZombieBuddy mode: the mod part) |
| 18–31 | ZombieBuddy `Loader.loadMods`: 10 s retransforming classes, 3.5 s of ByteBuddy type matching on every class load, plus approval, ban and signature checks | no (see below) |
| ~13 | ScriptManager (item/recipe scripts) | no |
| ~17 | Lua: finding files 4 s, compiling 3 s, running 10 s | no |
| ~3 | `DebugFileWatcher` registering about 26,000 folders of every subscribed mod, enabled or not | no |

## ZombieBuddy 2.3.4: repeated retransformation (an upstream fix)
`PatchEngine.applyPatches` runs once for each Java mod (27 on this list). Each run builds a new `AgentBuilder` and calls `installOn` with `RETRANSFORMATION`, and every one of those transformers stays registered. Each later retransform of a class therefore re-runs every earlier mod's transformer:
- `IsoGameCharacter` is transformed 44 times (3 to 7 s), `IsoPlayer` 21 times and `Core` 13 times.
- 23 mods also call `retransformClasses` again right after `installOn` ("Explicitly retransforming").
- Every new class load passes through all 27 transformers' type matchers.

Fix: collect every mod's patches first, install one transformer, and retransform each target class once. Estimated saving: 10 to 15 s on a quiet PC, 25 to 30 s under load. This has to change in ZombieBuddy itself, which refuses patches on `me.zed_0xff.*`, so it is a candidate upstream PR to zed-0xff/ZombieBuddy.

## Not start-up
- Save load ("game loading took") fell from 120–260 s to 31–60 s with the Springfield change f29a107. About 12 s of what is left is Viewpoint's "far world terrain relief".

## First launch with PZRemedy (agent mode, 2026-11-16 21:08)
Seconds after the first log line, compared with the 19:43 launch without PZRemedy:

| Point in start-up | Before | With PZRemedy |
|---|---|---|
| Mod folders listed (first "refusing to list examplemod") | 27 | 8 |
| ZombieBuddy starts loading Java mods | 37 | 17 |
| All 190 mods indexed (ZomboidFileSystem.loadMods done) | 115 | 62 |
| Logo screen ends (main menu next) | 234 | 133 |

PZRemedy's own line: 148,174 entries scanned in 2.1 s, with 151,545 relative paths built without a disk call. It answered 76,617 Viewpoint pack paths and left 42 to Viewpoint.

The 19:43 run had a profiler attached (a thread dump every 3 s). Earlier launches without a profiler took 153 to 205 s to the logo, so the honest saving is 20 to 100 s per launch, depending on load.

Now the largest remaining items: ZombieBuddy loading Java mods (42 s, of which 19 s are ProjectViewpointShelves' own start-up) and Viewpoint's addon discovery ("discovery of 190 mods in 22888 ms").

## Viewpoint addon discovery: not slow by itself (checked, nothing changed)
Viewpoint runs its addon discovery (`viewpoint.addons.Discovery.survey`) on a low-priority background thread as soon as mod loading ends. The main thread then waits for it for at most 5 s (the "boot wait").

Replayed outside the game on the same 190 mods, it takes 1.2 s, or 0.7 s with PZRemedy's pack-path cache. In earlier launches it took 1.3 to 4.4 s, and the boot wait took 16 to 24 ms. The 22.9 s in the 21:08 launch was a one-off: ProjectViewpointShelves took 19 s in the same launch instead of its usual ~1.3 s, which points to the PC being busy at that moment, not to Viewpoint.

The most this can cost is the 5 s boot wait. Avoiding even that would mean changing Viewpoint's behaviour, so PZRemedy leaves it alone.

## Second and third launches with PZRemedy (21:19, 21:46)
Both launches sat at ZombieBuddy's Java-mod approval dialog (11 min and 3 min 48 s); those waits are subtracted below.

| Launch | First log line → logo ends | Viewpoint discovery | Boot wait | Save load ("game loading took") |
|---|---|---|---|---|
| 21:19 | ~92 s | 1.5 s | 25 ms | 182 s (145 s waiting for assets) |
| 21:46 | ~115 s | 9.4 s | 4.1 s | 39 s (21 s waiting for assets) |

Both save loads used a 4-mod save (ZombieBuddy, SpringfieldMO, MapToMapBus and one other), so loading it unloads the other 186 mods. The 1,257 "Failed to load asset" animation warnings in both are animations of those unloaded mods; none of them is a vanilla animation. The game queues animations at "Loading models and animations", which ends only seconds before the main menu, and keeps loading them in the background, so loading a save straight from the menu waits for them.

## Launch with PZRemedy 0.2.1 (23:13, agent mode, ZombieBuddy batching on)
Times are measured from the end of the ZombieBuddy approval dialog, against the 21:46 launch (0.1.0, no batching):

| Phase | 21:46 | 23:13 |
|---|---|---|
| ZombieBuddy loads Java mods (+ PZRemedy's single re-patch pass) | 46.8 s | 25.4 + 11.7 = 37.1 s |
| Loading Scripts → Loading Lua | 17.7 s | 32.2 s |
| Dialog end → logo screen ends | 99.8 s | 112.2 s |

PZRemedy's line: "203 class retransformations asked for, done as one pass over 122 classes in 11676 ms". The ZombieBuddy phase got about 10 s shorter, as expected.

The launch as a whole was slower because the scripts phase (untouched by PZRemedy) took 14 s longer. Viewpoint's discovery also took 26 s instead of 9 s in the same window, which points to a busy PC rather than to PZRemedy. More launches are needed to put a number on the total.

New in this launch: ProjectViewpointQOL's patch on `viewpoint.interact.LootTargets.aimed` fails with a type error ("Cannot assign class java.lang.Object to class viewpoint.interact.LootTargets$Target"). In the 21:46 launch that patch left no trace at all (no "patching" line), so it was not applied there either.

## Launch with PZRemedy 0.2.1 (2026-11-17 00:01, no approval dialog)
**77 s** from the first log line to the end of the logo screen, the fastest launch so far. Launches before PZRemedy took 153 to 205 s, and earlier PZRemedy launches 92 to 131 s, with dialog time subtracted.

| Phase | Seconds |
|---|---|
| JVM start → "Loading Mods" | 8.0 |
| ZombieBuddy loads Java mods (no dialog) | 14.4 |
| Game indexes 190 mods (PZRemedy's folder scan) | 2.7 |
| PZRemedy's single re-patch pass (203 requests, 122 classes) | 11.9 |
| Translations | 4.2 |
| Scripts | 9.8 |
| Lua | 15.1 |
| Models and animations → logo ends | 10.7 |

Viewpoint's discovery took 1.2 s here, and its boot wait 49 ms. The 26 s in the 23:13 launch was the busy PC.

## Launch with PZRemedy 0.2.1 (2026-11-17 00:05, no approval dialog)
**70 s** to the end of the logo screen. The phases match the 00:01 launch to within a second or two: ZombieBuddy 14.3 s, folder scan 2.7 s, re-patch pass 11.5 s, translations 3.9 s, scripts 8.9 s, Lua 15.5 s, models to logo 6.1 s. Discovery took 1.0 s and the boot wait 15 ms.

On a quiet PC, start-up now settles at **70–77 s**, down from 153–205 s before PZRemedy.
