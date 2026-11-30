"""Check PZRemedy against the game's, Viewpoint's and ZombieBuddy's own code on this PC.

  python tests/run_tests.py [default.txt]

1. Equivalence: FastScan/FastReal vs copies of the game's and Viewpoint's code, entry by entry,
   on the enabled mods' folders and every model in their pack manifests.
   ScriptEquivalence: ScriptText and LuaScan vs the game's code on every script file, random
   text and every mod's Lua folders.
2. AgentSmoke: the real game class ZomboidFileSystem and Viewpoint's PackPath, run once with
   the agent and once with -Dpzremedy.off=true; the digests must match.
3. BatchEquivalence: ZombieBuddy's real PatchEngine applies three test mods (tests/patches)
   to real game classes, as ZombieBuddy does it and batched; every method must end up the same,
   and different from the unpatched classes.
4. Update safety: the Doctor must pass on what is installed, and must report a pretend game
   update (ChangedGame: one extra instruction in searchFolders) as CHANGED for that method only.
5. Settings: a settings file and JVM options switch fixes off in the documented order;
   enabled=false makes the agent change nothing at all.
6. Red-team cases: a broken settings path falls back to defaults instead of stopping the game;
   the installer installs, reinstalls and removes cleanly on a pretend game folder, keeps the
   original launch file, and uses the game folder when the user folder is not ASCII.

Needs a JDK 25 (JAVA_HOME) and the game (PZ_DIR). Builds its own jar in a temporary folder,
so it never touches the jar a running game uses.
"""
from __future__ import annotations

import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import pzpaths  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
PZ_DIR = pzpaths.game_dir()
WORKSHOP = pzpaths.workshop_dir()
VIEWPOINT = WORKSHOP / "3809306528" / "mods" / "Viewpoint" / "42" / "media" / "java" / "client" / "Viewpoint.jar"
CRLF = "\r\n"


def jdk(tool: str) -> str:
    home = os.environ.get("JAVA_HOME")
    if not home:
        sys.exit("set JAVA_HOME to a JDK 25")
    return str(Path(home) / "bin" / tool)


def did_work(stdout: str, need_packs: bool) -> bool:
    """The stats line shows the fast scan walked folders and, with Viewpoint, answered pack paths."""
    import re
    m = re.search(r"folder scan: (\d+) folders.*Viewpoint pack paths: (\d+) answered", stdout)
    return bool(m) and int(m.group(1)) > 0 and (not need_packs or int(m.group(2)) > 0)


def installer_round_trip(tmp: Path, jar: Path) -> bool:
    """install_agent.py on a pretend game and user folder: install, reinstall, remove; plus a
    non-ASCII user folder, which must fall back to the game folder."""
    import json
    import shutil
    ok = True
    # inside the repo, not the temp folder: the temp folder is under AppData, which the installer refuses
    base = ROOT / "tests" / "_install_test"
    shutil.rmtree(base, ignore_errors=True)
    tmp = base
    for label, user_name in (("ASCII user folder", "user"), ("non-ASCII user folder", "us\u00e9r")):
        game = tmp / f"fake-game-{'ascii' if user_name.isascii() else 'nonascii'}"
        user = tmp / user_name / "Zomboid"
        game.mkdir(parents=True)
        user.mkdir(parents=True)
        (game / "jre64" / "bin").mkdir(parents=True)
        original = {"mainClass": "zombie/gameStates/MainScreenState", "vmArgs": ["-Xmx1g", "-agentlib:zbNative"]}
        (game / "ProjectZomboid64.json").write_text(json.dumps(original), encoding="utf-8")
        env = dict(os.environ, PZ_DIR=str(game), PZ_USER=str(user), PZREMEDY_TEST_IGNORE_RUNNING_GAME="1")
        run = lambda *a: subprocess.run([sys.executable, str(ROOT / "tools" / "install_agent.py"), "--jar", str(jar), *a],
                                        capture_output=True, text=True, env=env)
        r1, r2 = run(), run()
        cfg = json.loads((game / "ProjectZomboid64.json").read_text(encoding="utf-8"))
        agents = [a for a in cfg["vmArgs"] if a.startswith("-javaagent:")]
        expect_dir = user / "PZRemedy" if user_name == "user" else game / "PZRemedy"
        installed_ok = (r1.returncode == 0 and r2.returncode == 0 and len(agents) == 1
                        and Path(agents[0][len("-javaagent:"):]) == expect_dir / "PZRemedy.jar"
                        and (expect_dir / "PZRemedy.jar").is_file()
                        and (game / "ProjectZomboid64.json.pzremedy-original").is_file()
                        and not list(game.glob("*.pzremedy-tmp")) and not list(expect_dir.glob("*.pzremedy-tmp")))
        r3 = run("--remove")
        cfg = json.loads((game / "ProjectZomboid64.json").read_text(encoding="utf-8"))
        removed_ok = (r3.returncode == 0 and cfg["vmArgs"] == original["vmArgs"]
                      and not (expect_dir / "PZRemedy.jar").exists()
                      and json.loads((game / "ProjectZomboid64.json.pzremedy-original").read_text(encoding="utf-8")) == original)
        good = installed_ok and removed_ok
        print(f"installer, {label}: " + ("install, reinstall and remove all clean" if good else
              "PROBLEM" + "\n" + r1.stdout + r1.stderr + r2.stdout + r3.stdout + r3.stderr))
        ok &= good
    shutil.rmtree(base, ignore_errors=True)
    return ok


def main(argv: list[str]) -> int:
    sep = os.pathsep
    java = str(PZ_DIR / "jre64" / "bin" / "java.exe")
    zb_cp = [str(PZ_DIR / "ZombieBuddy.jar"), str(PZ_DIR / "projectzomboid.jar")]
    vp = [str(VIEWPOINT)] if VIEWPOINT.is_file() else []
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmpdir:
        tmp = Path(tmpdir)
        jar = tmp / "PZRemedy.jar"
        subprocess.run([sys.executable, str(ROOT / "tools" / "build.py"), str(jar)], check=True)

        dirs = tmp / "dirs.txt"
        found = subprocess.run([sys.executable, str(ROOT / "tools" / "list_mod_dirs.py"), *argv],
                               capture_output=True, text=True, check=True)
        listing = found.stdout
        if found.stderr.strip():
            print(found.stderr.strip())
        dirs.write_text(listing + str(PZ_DIR / "media") + "\n", encoding="utf-8")
        print(f"{len(listing.splitlines())} mod folders + the game's media folder")

        javac = [jdk("javac"), "--release", "25", "-encoding", "UTF-8", "-nowarn"]
        classes = tmp / "classes"
        src = [str(p) for p in (ROOT / "java" / "src").rglob("*.java")]
        src += [str(p) for p in (ROOT / "tests" / "java").rglob("*.java") if "batchagent" not in p.parts]
        subprocess.run([*javac, "-cp", sep.join(zb_cp), "-d", str(classes), *src], check=True)
        patches = tmp / "patches"
        subprocess.run([*javac, "-cp", sep.join(zb_cp), "-d", str(patches),
                        *[str(p) for p in (ROOT / "tests" / "patches").rglob("*.java")]], check=True)
        agent_cls = tmp / "agent"
        subprocess.run([*javac, "-d", str(agent_cls), str(ROOT / "tests" / "java" / "batchagent" / "TestAgent.java")], check=True)
        test_agent = tmp / "testagent.jar"
        with zipfile.ZipFile(test_agent, "w") as z:
            z.writestr("META-INF/MANIFEST.MF", CRLF.join(["Manifest-Version: 1.0", "Premain-Class: batchagent.TestAgent",
                                                          "Can-Retransform-Classes: true", "Can-Redefine-Classes: true", "", ""]))
            for c in agent_cls.rglob("*.class"):
                z.write(c, c.relative_to(agent_cls).as_posix())
        ok = True

        print("== 1. folder scan and pack paths against the game's and Viewpoint's code")
        ok &= subprocess.run([java, "-cp", sep.join([str(classes), *vp]), "pzremedy.Equivalence", str(dirs)]).returncode == 0

        print("== 1a. script tokenizer and Lua folder scan against the game's code")
        ok &= subprocess.run([java, "-cp", sep.join([str(classes), *zb_cp]), "pzremedy.ScriptEquivalence", str(dirs)]).returncode == 0

        print("== 1c. world-load fixes against the game's algorithms (vehicle zone check)")
        ok &= subprocess.run([java, "-cp", sep.join([str(classes), *zb_cp]), "pzremedy.WorldEquivalence"]).returncode == 0

        print("== 1e. checksum read-ahead: every Lua, script and XML file of the game, byte for byte")
        ok &= subprocess.run([java, "-cp", sep.join([str(classes), *zb_cp]), "pzremedy.ReadAheadSame",
                              str(PZ_DIR / "media")]).returncode == 0

        print("== 1d. zombie-population noise: the game's own ZombieVoronoi with and without the agent, bit for bit")
        vd = subprocess.run([java, "-Djava.awt.headless=true", "-cp", sep.join([str(classes), *zb_cp]), "VoronoiDigest"],
                            capture_output=True, text=True)
        va = subprocess.run([java, f"-javaagent:{jar}", "-Djava.awt.headless=true", "-cp", sep.join([str(classes), *zb_cp]),
                             "VoronoiDigest"], capture_output=True, text=True)
        dig = lambda out: next((l.split("digest ")[1] for l in out.splitlines() if "digest " in l), None)
        same = dig(vd.stdout) is not None and dig(vd.stdout) == dig(va.stdout) and "ZombieVoronoi [evaluateNoise]" in va.stdout
        print("game:  " + next((l for l in vd.stdout.splitlines() if "digest" in l), vd.stdout[-300:] + vd.stderr[-300:]))
        print("agent: " + next((l for l in va.stdout.splitlines() if "digest" in l), va.stdout[-300:] + va.stderr[-300:]))
        print("zombie noise: " + ("SAME VALUES" if same else "DIFFERENT (or the agent did not patch it)"))
        ok &= same

        print("== 1b. awkward folders: junctions, links, case, non-ASCII, 8.3 names, unreadable folder")
        # inside the repo: the temp folder is under AppData, which some apps redirect, so lookups there fall back
        import shutil
        fixtures = ROOT / "tests" / "_fixtures"
        subprocess.run(["cmd", "/c", "rmdir", "/s", "/q", str(fixtures)], capture_output=True) if os.name == "nt" else None
        shutil.rmtree(fixtures, ignore_errors=True)
        fixtures.mkdir(parents=True)
        ok &= subprocess.run([java, "-Dpzremedy.test.cacheAgeMs=1000", "-cp", str(classes), "pzremedy.Fixtures",
                              str(fixtures)]).returncode == 0
        if os.name == "nt":  # rmdir removes junctions without following them
            subprocess.run(["cmd", "/c", "rmdir", "/s", "/q", str(fixtures)], capture_output=True)
        shutil.rmtree(fixtures, ignore_errors=True)

        print("== 2. agent on the real game classes")
        smoke_cp = sep.join([str(classes), str(PZ_DIR / "projectzomboid.jar"), *vp])
        digests = []
        for extra in ([], ["-Dpzremedy.off=true"]):
            out = subprocess.run([java, *extra, f"-javaagent:{jar}", "-Djava.awt.headless=true", "-cp", smoke_cp,
                                  "AgentSmoke", str(dirs)], capture_output=True, text=True, cwd=str(PZ_DIR))
            print(("off: " if extra else "on:  ") + out.stdout.strip().replace("\n", "\n     "))
            if out.returncode:
                print(out.stderr[-3000:])
                return 1
            digests.append([l.rsplit("digest ", 1)[-1] for l in out.stdout.splitlines() if "digest" in l])
            if not extra and not did_work(out.stdout, bool(vp)):
                print("agent: PZRemedy did not do its work")
                ok = False
        same = bool(digests[0]) and digests[0] == digests[1]
        print("agent: SAME RESULTS" if same else "agent: DIFFERENT RESULTS")
        ok &= same

        print("== 2a. agent when the game classes were loaded before it (as ZombieBuddy's start-up does)")
        preload = "zombie.Lua.LuaManager,zombie.scripting.ScriptParser,zombie.ZomboidFileSystem"
        out = subprocess.run([java, f"-Dpzremedy.test.preload={preload}", f"-javaagent:{test_agent}", f"-javaagent:{jar}",
                              "-Djava.awt.headless=true", "-cp", smoke_cp, "AgentSmoke", str(dirs)],
                             capture_output=True, text=True, cwd=str(PZ_DIR))
        for l in out.stdout.splitlines():
            if l.startswith(("[PZRemedy] already", "[PZRemedy] sped up", "stats:")) or "digest" in l:
                print("late: " + l)
        late_digests = [l.rsplit("digest ", 1)[-1] for l in out.stdout.splitlines() if "digest" in l]
        late_ok = (out.returncode == 0 and late_digests == digests[1] and "already loaded" in out.stdout
                   and "Lua folder scans: 0" not in out.stdout and did_work(out.stdout, bool(vp)))
        if out.returncode:
            print(out.stderr[-3000:])
        print("early-loaded classes: SAME RESULTS" if late_ok else "early-loaded classes: NOT HANDLED")
        ok &= late_ok

        print("== 2b. ZombieBuddy mode: ZombieBuddy's PatchEngine applies PZRemedy's patches")
        zb_smoke_cp = sep.join([str(classes), *zb_cp, *vp, str(agent_cls)])
        out = subprocess.run([java, f"-javaagent:{test_agent}", "-Djava.awt.headless=true", "-cp", zb_smoke_cp,
                              "AgentSmoke", str(dirs), "--zb", str(classes)], capture_output=True, text=True, cwd=str(PZ_DIR))
        for l in out.stdout.splitlines():
            if "digest" in l or l.startswith(("ZombieBuddy applied", "[PZRemedy]", "stats:", "[Byte Buddy] ERROR")):
                print("zb:  " + l)
        zb_digests = [l.rsplit("digest ", 1)[-1] for l in out.stdout.splitlines() if "digest" in l]
        zb_same = out.returncode == 0 and zb_digests == digests[1] and "[Byte Buddy] ERROR" not in out.stdout
        if not did_work(out.stdout, bool(vp)):
            print("ZombieBuddy mode: PZRemedy's patches did not do their work")
            zb_same = False
        if out.returncode:
            print(out.stderr[-3000:])
        print("ZombieBuddy mode: SAME RESULTS" if zb_same else "ZombieBuddy mode: DIFFERENT RESULTS")
        ok &= zb_same

        print("== 3. ZombieBuddy patching, batched vs as ZombieBuddy does it (real PatchEngine, real game classes)")
        results = {}
        for mode in ("none", "plain", "batch", "zbmode"):
            out = subprocess.run([java, f"-javaagent:{test_agent}", "-Djava.awt.headless=true",
                                  "-cp", sep.join([str(classes), *zb_cp]), "pzremedy.BatchEquivalence", mode, str(patches),
                                  str(classes)], capture_output=True, text=True, cwd=str(PZ_DIR))
            lines = [l for l in out.stdout.splitlines() if l.startswith(("final ", "retransformations", "batch: "))]
            if out.returncode or not lines:
                print(out.stdout[-2000:], out.stderr[-2000:])
                return 1
            results[mode] = lines
            print(f"{mode:5}: " + "; ".join(lines))
        final = {m: [l for l in r if l.startswith("final")] for m, r in results.items()}
        batch_ok = final["plain"] == final["batch"] == final["zbmode"] and final["plain"] != final["none"]
        for mode in ("batch", "zbmode"):
            if not any("one pass" in l for l in results[mode]):
                print(f"{mode}: the held-back patches were never applied")
                batch_ok = False
        print("batching: SAME CLASSES" if batch_ok else "batching: DIFFERENT CLASSES")
        ok &= batch_ok

        print("== 4. update safety: the doctor on what is installed, and on a pretend-updated game")
        doc = subprocess.run([java, "-cp", str(jar), "pzremedy.Doctor", str(PZ_DIR), str(WORKSHOP)], capture_output=True, text=True)
        print(doc.stdout.strip())
        ok &= doc.returncode == 0
        changed = tmp / "changed-game"
        ch = subprocess.run([java, "-cp", sep.join([str(classes), *zb_cp]), "pzremedy.ChangedGame", str(PZ_DIR), str(changed)],
                            capture_output=True, text=True)
        print(ch.stdout.strip())
        doc2 = subprocess.run([java, "-cp", str(jar), "pzremedy.Doctor", str(changed)], capture_output=True, text=True)
        noticed = ch.returncode == 0 and doc2.returncode == 1 and any(
            "ZomboidFileSystem.searchFolders" in l and "CHANGED" in l for l in doc2.stdout.splitlines()) and any(
            "ZomboidFileSystem.getRelativeFile" in l and l.rstrip().endswith("ok") for l in doc2.stdout.splitlines())
        print("doctor on a changed game: " + ("NOTICED THE CHANGE" if noticed else "MISSED THE CHANGE\n" + doc2.stdout))
        ok &= noticed

        print("== 5. settings: file and JVM options turn fixes off, in the documented order")
        cfg = tmp / "PZRemedy.properties"
        cfg.write_text("scan=false\nlua=nope\nverbose=true\n", encoding="utf-8")
        d = subprocess.run([java, f"-Dpzremedy.config={cfg}", "-Dpzremedy.scripts=false", "-Dpzremedy.packpath=true",
                            "-cp", str(jar), "pzremedy.Settings", "--describe"], capture_output=True, text=True).stdout.strip()
        print(d)
        want = ["scan=false (file)", "scripts=false (JVM option)", 'lua=true (default (file value "nope" is not true/false))',
                "verbose=true (file)", "enabled=true,", "settings file " + str(cfg) + ": read"]
        settings_ok = all(w in d for w in want)
        if not settings_ok:
            print("missing from the settings line: " + str([w for w in want if w not in d]))
        off = subprocess.run([java, f"-Dpzremedy.config={cfg}", f"-javaagent:{jar}", "-Djava.awt.headless=true", "-cp", smoke_cp,
                              "AgentSmoke", str(dirs)], capture_output=True, text=True, cwd=str(PZ_DIR))
        scan_off = "folder scan: 0 folders" in off.stdout and "Lua folder scans: 0" not in off.stdout and off.returncode == 0
        print("scan=false in the file: " + ("folder scan stayed off, Lua scan still on" if scan_off else "NOT RESPECTED"))
        allx = tmp / "all-off.properties"
        allx.write_text("enabled=false\n", encoding="utf-8")
        none = subprocess.run([java, f"-Dpzremedy.config={allx}", f"-javaagent:{jar}", "-Djava.awt.headless=true", "-cp", smoke_cp,
                               "AgentSmoke", str(dirs)], capture_output=True, text=True, cwd=str(PZ_DIR))
        ref = subprocess.run([java, "-Dpzremedy.off=true", f"-javaagent:{jar}", "-Djava.awt.headless=true", "-cp", smoke_cp,
                              "AgentSmoke", str(dirs)], capture_output=True, text=True, cwd=str(PZ_DIR))
        got = [l.rsplit("digest ", 1)[-1] for l in none.stdout.splitlines() if "digest" in l]
        expected = [l.rsplit("digest ", 1)[-1] for l in ref.stdout.splitlines() if "digest" in l]
        nothing = ("changes nothing" in none.stdout and "sped up" not in none.stdout and none.returncode == 0
                   and bool(got) and got == expected)
        print("enabled=false: " + ("PZRemedy changed nothing, same results as the game" if nothing else "NOT RESPECTED"))
        if not nothing:
            print("  returncode", none.returncode, "| changes nothing:", "changes nothing" in none.stdout,
                  "| sped up:", "sped up" in none.stdout, "| digests", got, "vs", expected)
            print(none.stdout[-1500:], none.stderr[-1500:])
        ok &= settings_ok and scan_off and nothing

        print("== 6. red-team cases: a broken settings path, and the installer on a pretend game folder")
        bad = subprocess.run([java, '-Dpzremedy.config="C:/no<such>|path/PZRemedy.properties"', f"-javaagent:{jar}",
                              "-Djava.awt.headless=true", "-cp", smoke_cp, "AgentSmoke", str(dirs)],
                             capture_output=True, text=True, cwd=str(PZ_DIR))
        bad_ok = bad.returncode == 0 and "defaults used" in bad.stdout and "sped up" in bad.stdout
        print("broken settings path: " + ("defaults used, the game started" if bad_ok else "NOT HANDLED" + NL + bad.stdout[-800:] + bad.stderr[-800:]))
        ok &= bad_ok
        ok &= installer_round_trip(tmp, jar)

        print("ALL CHECKS PASSED" if ok else "SOME CHECKS FAILED")
        return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
