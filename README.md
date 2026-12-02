# PZRemedy

Faster Project Zomboid start-up with large mod lists.

We recommend pairing PZRemedy with PZOptimiser (PZO, Project Zomboid Optimiser) for the best results. They cover different parts of the game and run together; see "Left to other mods".

On Build 42.22.2 it also shortens dedicated-server start, and joining a server or loading a save. It is a stand-alone mod, and other mods need no changes or compatibility patches. Every fix is on by default, and every fix gives the game's own results: the tests compare each one with the game's code (or Viewpoint's), entry for entry and bit for bit. The one exception is when ZombieBuddy patches take effect during start-up (ZombieBuddy batching, below). Each fix turns itself off when its own checks fail (see "Safe across updates") or when you switch it off.

Current version: 0.5.1. The built mod is `PZRemedy/42/` in this repository (`mod.info` and `media/java/PZRemedy.jar`).

Steam Workshop: https://steamcommunity.com/sharedfiles/filedetails/?id=3848342610

## Results

Measured on an i9-10900K with an NVMe SSD and 64 GB of RAM. The client start-up comparison is one launch per configuration on 2026-12-01, using the same 192-mod list and PZRemedy 0.5.1 as a Java agent. The folder scan, ZombieBuddy, and server join results below are from November 16–19.

| Client start-up (without PZOptimiser) | Before | With PZRemedy |
|---|---|---|
| First log line to the end of the logo screen | 151.6 s | 68.7 s |

| What | Before | With PZRemedy |
|---|---|---|
| Indexing 148,960 mod and game files (folder scan) | 24.6 s | 2.1–4.4 s in game |
| ZombieBuddy patches at start-up, 192-mod list | 205–213 class rebuilds, one per mod per class | one rebuild of each of 123–128 classes |
| Joining a Springfield + Kentucky server | | 44 s from "connect" to in game |

The dedicated-server comparison uses Springfield, Kentucky, and Real USA together (83,490 map cells). On 2026-12-01, each configuration started a fresh world with the same seed and mod list. PZRemedy 0.5.1 ran as a Java agent with an empty animation cache. Both runs used the same script and Lua checksums and ran without PZOptimiser.

| Dedicated-server start-up | Before | With PZRemedy |
|---|---|---|
| Process launch to `SERVER STARTED` | 218.0 s | 75.8 s |
| Mod files (`ZomboidFileSystem.loadMods`) | 31.5 s | 1.3 s |
| Lua, from the script checksum to the Lua checksum | 15.2 s | 13.6 s |
| Map scan and cell loading | 69.6 s | 15.6 s |
| Map zones, from cell load completion to item preprocessing | 27.6 s | 22.8 s |
| Collision setup (`MapCollisionData.init`) | 53.7 s | 3.6 s |

## Install

It runs either way:
- **With ZombieBuddy**, as a ZombieBuddy Java mod. Enable PZRemedy in the mod list, as early as possible, and approve its jar when ZombieBuddy asks.
- **Without ZombieBuddy** (or alongside it), as a Java agent. Run `python tools/install_agent.py` once, with the game closed. It copies the jar to `Zomboid/PZRemedy/PZRemedy.jar`, next to your saves, and adds `-javaagent:` for that copy to `ProjectZomboid64.json`, and backs up the file first (the newest 5 backups are kept). `--remove` takes it out again and deletes the copy. Because the game runs the copy, rebuilding PZRemedy never touches a running game; run the installer again to update the copy. If the copy goes missing, the game does not start until you run the installer or `--remove`. Only the client is set up; a dedicated server needs `-javaagent:<path to>/PZRemedy.jar` added to its own Java command line by hand, next to the other options.

The agent covers more of start-up, because it is active before the game first lists mod folders; ZombieBuddy only loads Java mods partway through "Loading Mods". The world-load fixes (servers, joins, saves) run only through the agent.

Fixes aimed at another mod (Project Viewpoint, ZombieBuddy) only act when that mod is loaded. PZRemedy requires neither.

## What it speeds up

Measured on a 192-mod list (148,187 files to index, 20,487 Viewpoint models), with an i9-10900K and an NVMe SSD:

| Where | The game / mod does | PZRemedy does | Before → after (warm disk cache) |
|---|---|---|---|
| `ZomboidFileSystem.searchFolders` + `getRelativeFile`: indexes every file of the game's media and of every enabled mod | two "is this a folder?" disk calls per file (`File.isDirectory`, then again in `File.toURI`) | one directory walk per folder that reuses the attributes the listing already returned, and builds the same URI for files without asking the disk | 24.6 s → 3.5 s |
| Project Viewpoint `PackPath.real`: resolves each model-pack path | `toRealPath`, which looks up each of the ~16 folders of the path on its own, 4 times per model | lists each folder once, remembers it, and builds the real path from those lists | 62 s → 2.4 s |
| ZombieBuddy 2.3.4 loading Java mods: each mod's patches retransform their target classes right away, and every earlier mod's transformer runs again each time (IsoGameCharacter is rebuilt 44 times) | a retransformation per mod per class | collects the retransform requests while ZombieBuddy loads Java mods at start-up, then retransforms each class once when mod loading ends | in game: 205–213 requests done as one pass over 123–128 classes, 17–23 s for the whole pass |

| `ScriptParser.parseTokens`: every script and tile-geometry file | copies the rest of the text after each `{…}` block (quadratic) | the same searches from an offset (linear) | about 1 s → under 0.1 s on 2,884 files |
| `LuaManager.searchFolders`: every Lua folder, at start-up and each Lua reload | asks for the folder's canonical path once per file in it, plus two "is this a folder?" calls per file | one listing and one canonical path per folder | 5.6 s → 1.7 s per pass |

### World load: dedicated-server start, joining a server, loading a save

These earlier measurements used a dedicated server with Springfield, Kentucky and Real USA (89,107 map cells, 495k zones) unless the row says otherwise. These fixes act through the Java agent only:

| Where | The game does | PZRemedy does | Measured |
|---|---|---|---|
| `ClosestSelectionType.getClosest` ($1, $2, $3): zombie-population noise, 1,024 samples per map cell | maps every nearby point to its distance, sorts them all, takes the closest one or two | finds the closest two in one pass, same arithmetic, same ordering as the sort | together with the next row: 8.8 s → 3.0 s on 3.3 M samples, every value bit-identical; this noise was over half of map loading |
| `ZombieVoronoi.evaluateNoise` | rebuilds the 3×3 squares' random points for every sample | keeps the last point set per thread, because neighbouring samples share it | see above |
| `MapFiles.getLotHeader`: every chunk at collision setup, zone indexing, saves | keeps cell file names in a map whose key hashes x and y to almost the same slots, so each lookup probes a long chain | the same names in a map with a well-spread key | most of `MapCollisionData.init` (108 s on the server) and a quarter of zone loading |
| `MapCollisionData.init` (servers, single player) | finds the cell's lot headers again for each of its 1,024 chunks | finds them once per cell; the native calls and their order are unchanged | checked against the game for every chunk of a real server start |
| `NetChecksum$Checksummer.addFile`: the multiplayer checksum reads every Lua, script and animation file again, one at a time | one slow open per file (antivirus scanning on Windows) | reads the next files of the same folder ahead on a few low-priority threads; a copy is used only if the file's size and time are unchanged, once, else the file is read as before | same bytes, same order, same checksum (checked on all 11,027 files of the game) |
| `BuildingRoomsEditor.checkBuildingAndRoomIDs(cell)`: checks every room id at world load (basements) | a list search for every room of every building (quadratic per cell) | each room's position found once per cell; the same checks and log lines | about 12 s on the Real USA server |
| `FileTask_LoadAnimation.loadX` (dedicated servers only): imports every animation `.X` file with the native assimp library on every start | the full import each start | keeps the resulting clips between starts and rebuilds them with the game's own `AnimationClip` constructor; used only while the file, the skeleton it is fitted to, and every game class and native library involved are unchanged | Springfield + Kentucky server: assets 33.8 s → 21.2 s, server start 51.9 s → 40.6 s; all 2,205 animations compared with the game's own import, 0 different; the cache file is about 220 MB; off when PZO is present (PZO does this on clients) |
| `IsoMetaGrid.checkVehiclesZones` | compares every vehicle zone with every one before it, once per map folder | one pass with a set of the zones kept so far; the same zones survive, in the same order | Springfield ships the same fix for itself; both give the same result. Was 10.7 billion comparisons with Springfield's 146,571 parking stalls |

In a real launch the first two phases took longer (about 40–60 s and 35–75 s) because the disk cache was cold and the CPU was busy.

Where results could differ, PZRemedy leaves the work to the original code:
- **Folder scan:** an unreadable folder hands the whole scan back to the game. Under a link or junction to a folder, PZRemedy runs the game's own recursion. Relative paths are answered only for files, and folders are left to the game. On case-sensitive systems, only paths already in lower case are answered.
- **Viewpoint paths:** only names spelled exactly as on disk are answered. Links, junctions, short 8.3 names, other letter cases and missing files go to Viewpoint's own code.
- **ZombieBuddy's experimental folder hiding:** when that mode is on, the folder scan is left to the game.

## Left to other mods
PZRemedy does not repeat what other working mods already do. PZO (Project Zomboid Optimiser), PZ_Optimization, PzPerformanceFixes and Lugli - Fast Loading cover rendering, chunk streaming, textures, shaders, animation caching and comment stripping, so PZRemedy leaves those alone, and focuses on what they do not cover: mod and file indexing, ZombieBuddy start-up, and world load on dedicated servers and joins. PZRemedy checks each method's fingerprint against the game's original class file before it changes it. When ZombieBuddy or another agent rebuilds a class later (to add its own patch), PZRemedy's change is made again in the rebuilt class. If another mod patches the same method, both patches stay in it and whichever runs first answers; since PZRemedy's answers are the game's own, the result is the same either way.

## The one behaviour change: ZombieBuddy batching
During start-up, from when ZombieBuddy starts loading Java mods until mod loading ends, game and mod classes that were already loaded run without the patches added in that window. At the end, each patched class is rebuilt once with every patch, and ends up with the same code it would have had. Java mods' `Main` methods run in that window. ZombieBuddy already runs each mod's `Main` before that mod's own patches, so only a mod whose `Main` relies on another mod's patch to an already-loaded class could notice. Classes that first load in the window get all patches registered so far, as before.

Batching only happens once per session, at start-up, never on a dedicated server, and only with ZombieBuddy 2.3.4. Patches still waiting are applied at the latest when the main menu opens, or 5 minutes after the first one was held back. `zbbatch=false` in the settings turns it off.

## Safe across updates
PZRemedy never assumes that the game, ZombieBuddy or Viewpoint stays as it is:
- **Fingerprints.** Each method it speeds up is checked against a fingerprint of the exact code PZRemedy was tested with (`Fingerprint.KNOWN`). A fingerprint covers the method's instructions, the names they use and its try/catch ranges, so it survives a rebuild of the game but not a change to that method. If an update changes the method, PZRemedy leaves that method alone, says so in the console, and everything else keeps working.
- **ZombieBuddy batching** only runs on ZombieBuddy versions it was checked against (`ZbBatch.KNOWN_ZB`).
- **Missing pieces or errors.** A class, method or field that is gone, or any unexpected error, turns the matching remedy off and the game runs as if PZRemedy were not there. No PZRemedy code lets an error reach the game.
- **Other mods' patches.** Fingerprints are read from the original class files, so they cannot see another mod's patch on the same method. ZombieBuddy's own experimental folder hiding is detected (see above).
- **After an update, run `python tools/doctor.py`.** It changes nothing. It checks every target method against the installed game, ZombieBuddy and Viewpoint jars, using the game's own Java, so no JDK is needed. It also checks the agent install and shows what the last session's log said. Each fix gets one of four answers: "ok" (applies), "CHANGED" (switches itself off), "MISSING", or "skipped" (the mod isn't installed).
- **Self-check at the main menu.** The `[PZRemedy] check:` line names every start-up fix that should have done work by then but did nothing, and why. For example: "never ran (the game's method was not patched)" or "turned itself off". The `world load` line does the same for the world-load fixes after each world load. A silent failure therefore shows up in the log, not only as a slower start.
- **Classes rebuilt later.** When ZombieBuddy or a mod rebuilds a class after PZRemedy changed it (to add its own patch), PZRemedy's change is made again. A target class that loaded without PZRemedy seeing it (for example while it was busy with another class) is found and changed on the next pass: when Lua starts loading, after the mods load, at the main menu, and every 3 seconds during the first 15 minutes.
- **To support a new version:** run `python tests/run_tests.py`, check the results, and add the new fingerprint printed by `java -cp PZRemedy.jar pzremedy.Fingerprint <jar> <class> <method> <descriptor>`.

## Settings
Every fix can be switched off on its own. Settings live in `PZRemedy.properties` in your Zomboid folder: the `-cachedir=` folder if you use that launch option, otherwise `Zomboid` in your user folder. `tools/install_agent.py` writes this file with every setting at its default if there is none. `PZRemedy/42/PZRemedy.properties.example` is the same template, for ZombieBuddy-mode users to copy. Changes apply the next time the game starts.

| Setting | Default | What it switches |
|---|---|---|
| `enabled` | true | All of PZRemedy. `false`: the agent changes nothing at all; in ZombieBuddy mode its patches stay in place but do nothing (remove PZRemedy from the mod list to remove them too). |
| `scan` | true | Folder scan (game and mod folders). |
| `lua` | true | Lua folder scan. |
| `scripts` | true | Script tokenizer. |
| `packpath` | true | Project Viewpoint pack paths. Acts only when Viewpoint is loaded. |
| `vehiclezones` | true | One-pass vehicle zone check at world load. |
| `collision` | true | Collision-map setup: lot headers once per cell. |
| `lotheaders` | true | Lot-header lookups with a well-spread map. |
| `zombienoise` | true | Zombie-population noise: closest points in one pass, point sets reused. |
| `roomids` | true | Room-id check at world load. |
| `animcache` | true | Animation cache on dedicated servers (off when PZO is present). |
| `readahead` | true | Checksum read-ahead (servers, and clients' checksums). |
| `zbbatch` | true | ZombieBuddy batching. Acts only when ZombieBuddy is loaded. |
| `verbose` | false | Logs every decision and every hand-back to the game's own code, up to 400 lines a session. |

The same names work as JVM options and override the file, for example `-Dpzremedy.scan=false`. `-Dpzremedy.config=<path>` reads the settings from another file, and the older `-Dpzremedy.off=true` still turns everything off.

## What PZRemedy tells you
- **At start-up:** a `settings:` line with every setting, its value, and where the value came from (default, file or JVM option), and whether the settings file was found.
- **For each class it speeds up:** a `sped up <class> [methods]` line. Lines printed before the game's log exists are repeated at the main menu, marked `earlier:`.
- **At the main menu:**
  - a `start-up:` line with what each fix did (folders scanned, Lua scans, script files, pack paths, ZombieBuddy batching);
  - a `check:` line naming any fix that should have worked but did nothing, and why.
- **After each world load** (a server start, a join, a save loading; printed when the collision setup starts, near the end of the load): a `world load` line with what each world-load fix did since the last such line, or why it did nothing ("off in the settings", "TURNED ITSELF OFF", or "not used", when the game never called it or another mod's version ran). On a server it also says how many animations came from the cache.
- **Whenever it steps aside:** a line every time a fix hands work back to the game or turns itself off (a changed method, an unreadable folder, an unexpected error). `verbose=true` adds every individual decision.
- **Any time:** `python tools/doctor.py` shows the settings, checks each fix against the installed game and mods, and shows the last session's PZRemedy lines.

## What PZRemedy touches
- **The game's own code:** the agent changes, in memory only, the start of the methods listed in "What it speeds up" (and of `MapCollisionData.init`, for the `world load` line), one call inside `MapCollisionData.init`, one inside `NetChecksum$Checksummer.addFile`, one inside `FileTask_LoadAnimation.loadX`, and the list searches inside `BuildingRoomsEditor.checkBuildingAndRoomIDs`, and nothing else. The game's files on disk are never changed.
- **Disk:** it reads `PZRemedy.properties`, and the checksum read-ahead reads files the game is about to read anyway. The only thing it writes while the game runs is the animation cache on dedicated servers: one file, `PZRemedy/cache/animations-<hash>.bin` in the server's Zomboid folder, replaced in one step; files for older game versions are deleted when a new one is written. Delete the folder at any time; it is rebuilt on the next start. `tools/install_agent.py` writes, on your command, the agent line in `ProjectZomboid64.json` (keeping the file as PZRemedy first found it in `.pzremedy-original`, plus the newest 5 dated backups, and replacing it in one step so it is never half-written), the jar copy in `Zomboid/PZRemedy`, and the settings template if there is none.
- **Network:** none.
- **Other mods:** nothing in any mod's files. The Viewpoint and ZombieBuddy fixes act only when those mods are loaded, and PZRemedy needs neither.

## Who needs which fix
Each fix only speeds up work the game was going to do anyway. With few mods, there is little to speed up and nothing to lose:
- **Few or no mods:** the scan, Lua and script fixes still run, but only on the game's own files. Gains are small; results are the same.
- **No Project Viewpoint:** the pack-path fix never runs, because the class it targets never loads.
- **No ZombieBuddy:** no batching. PZRemedy works as a Java agent alone.
- **ZombieBuddy without other Java mods:** batching has almost nothing to collect, so start-up is the same.
- **Dedicated servers:** the scan, Lua, script and world-load fixes and the animation cache apply if you add the agent to the server's launch file (`-javaagent:` next to the other options). PZRemedy is not a `Mods=` entry there and leaves the script and Lua checksums unchanged, so clients join with or without it. Batching never runs on a server. A server has no main menu: the `world load` line shows what the fixes did, and the full summary line appears when it shuts down.
- **Big maps:** the world-load fixes save the most on large maps (many cells and zones). On a vanilla map they save seconds, not minutes.
- **Linux, macOS, or case-sensitive folders:** results stay the same as the game's; some shortcuts are left to the game there (see "What it speeds up").

## Build and test
Needs a JDK 25 or newer (`JAVA_HOME`) and the game installed. Neither ZombieBuddy nor the game is bundled; the build only compiles against them. Without `ZombieBuddy.jar` in the game folder, the build leaves out ZombieBuddy mode and builds the agent alone.

```bash
python tools/build.py
```

```bash
python tests/run_tests.py
```

`run_tests.py` builds its own jar in a temporary folder, then checks:
1. PZRemedy against copies of the game's and Viewpoint's code, for every enabled mod's folders and every model in every pack manifest. Which side runs first alternates, so the timings are fair. The script tokenizer is checked on every script and tile-geometry file, plus 200,000 random strings. The Lua scan is checked on every mod's Lua folders. The random strings show that the game's own `parseTokens` never returns on some malformed text; PZRemedy's copy behaves the same, by design.
2. The world-load fixes against the game's algorithms: the vehicle zone check (405 random lists), the closest-point search (60,000 searches with NaN, infinities, ties and short lists), the room positions (60,000 lookups); the game's own `ZombieVoronoi` run with and without the agent (3.3 M noise values, bit for bit); and the checksum read-ahead on all 11,027 Lua, script and XML files of the game, byte for byte.
3. Awkward folder trees (`Fixtures`): junctions, symbolic links (when Windows allows them), names that differ only in case, non-ASCII names, short 8.3 names, missing files and an unreadable folder.
4. The real `zombie.ZomboidFileSystem` and `viewpoint.platform.PackPath` classes, run with the agent, without it, with the classes loaded before the agent, and with PZRemedy's ZombieBuddy patches applied by ZombieBuddy's own patch engine. All must give the same output.
5. ZombieBuddy's real patch engine applying three test mods (`tests/patches`) to real game classes: as ZombieBuddy does it, batched, and batched the way it happens in ZombieBuddy mode. Every method must end up the same, and different from the unpatched class.
6. The doctor on the installed game and on a pretend-updated one; settings precedence; a broken settings path; the installer on a pretend game folder.

Some checks need a running game or server and are done there with `-Dpzremedy.test.verify=true`: PZRemedy then computes its answer and the game's, keeps the game's, and counts differences. On the Real USA and Springfield servers: collision setup, 13.4 M chunks, 0 different; animation cache, 2,205 animations, 0 different.

`tools/build.py` refuses to overwrite a jar the running game was started with.

## Layout
- `PZRemedy/42/`: the mod (`mod.info`, `media/java/PZRemedy.jar`).
- `java/src/pzremedy/`:
  - `FastScan`, `FastReal`, `ScriptText`, `LuaScan`, `ZbBatch`: the start-up work.
  - `WorldLoad`, `ReadAhead`, `AnimCache`: the world-load work.
  - `Fingerprint`: update safety.
  - `Hooks`: the entry points.
  - `Agent`, `AgentTransformer`: stand-alone mode, using the JDK class-file API.
  - `Main`, `zb/`: ZombieBuddy mode.
- `tools/`: `build.py`, `install_agent.py`, `doctor.py`, `list_mod_dirs.py`.
- `tests/`:
  - `run_tests.py`: the test runner.
  - `java/pzremedy/`: `Equivalence`, `ScriptEquivalence`, `WorldEquivalence`, `ReadAheadSame`, `Fixtures`, `BatchEquivalence`, `ChangedGame`.
  - `java/AgentSmoke.java`, `java/VoronoiDigest.java`.
  - `java/batchagent/`: a tiny agent that hands the tests an Instrumentation.
  - `patches/`: the three test mods.
- `docs/startup-profile.md`: where start-up time goes.
