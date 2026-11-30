"""Turn PZRemedy's Java agent on or off (the way to use PZRemedy without ZombieBuddy).

  python tools/install_agent.py            copy the jar and add -javaagent:<copy> to ProjectZomboid64.json
  python tools/install_agent.py --remove   take it out again
  python tools/install_agent.py --jar PATH install this jar (default: the one PZRemedy's mod folder holds)

The game runs a copy in Zomboid/PZRemedy (next to your saves), so rebuilding PZRemedy never
touches the jar a running game uses. Never under AppData: programs installed as packaged apps
(the Claude desktop app, for one) have their AppData writes redirected into a private copy the
game cannot see. Refuses to change anything while the game is running.

Backs up ProjectZomboid64.json next to itself (ProjectZomboid64.json.pzremedy-<time>, the newest
5 are kept) before any change. If the copy in Zomboid/PZRemedy goes missing, the game will
not start until you run this again or run --remove.

Only the client is set up (ProjectZomboid64.json). A dedicated server uses its own launch files;
add the same -javaagent option there by hand if you want it.

Steam's "verify integrity of game files" restores the original ProjectZomboid64.json, which also
removes the agent. With ZombieBuddy installed the agent is optional: PZRemedy then also works
as a ZombieBuddy Java mod, but the agent covers more of start-up (the game's own media
folder and the first mod-folder listing, which happen before ZombieBuddy loads Java mods).
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pzpaths  # noqa: E402

PZ_DIR = pzpaths.game_dir()
CONFIG = PZ_DIR / "ProjectZomboid64.json"
ROOT = Path(__file__).resolve().parents[1]
DEFAULT_JAR = ROOT / "PZRemedy" / "42" / "media" / "java" / "PZRemedy.jar"
INSTALL_DIR = pzpaths.agent_dir()
# before 0.4.1 the jar went to %LOCALAPPDATA%/PZRemedy (Windows only)
OLD_INSTALL_DIR = Path(os.environ["LOCALAPPDATA"]) / "PZRemedy" if os.name == "nt" and os.environ.get("LOCALAPPDATA") else None
ORIGINAL_BACKUP = CONFIG.with_name(CONFIG.name + ".pzremedy-original")


def game_running() -> bool:
    if os.environ.get("PZREMEDY_TEST_IGNORE_RUNNING_GAME") == "1":
        return False  # tests/run_tests.py, on a pretend game folder only
    try:
        if os.name == "nt":
            out = subprocess.run(["tasklist", "/FI", "IMAGENAME eq ProjectZomboid64.exe"], capture_output=True, text=True).stdout
            return "ProjectZomboid64.exe" in out
        out = subprocess.run(["pgrep", "-f", "zombie.gameStates.MainScreenState|ProjectZomboid64"], capture_output=True, text=True)
        return out.returncode == 0 and bool(out.stdout.strip())
    except OSError:
        return False


def install_dir() -> Path:
    """Zomboid/PZRemedy, unless that path has non-ASCII letters: the launcher passes JVM options
    in the system code page, which may not hold them, so then the game folder is used."""
    d = INSTALL_DIR
    if str(d).isascii():
        return d
    alt = PZ_DIR / "PZRemedy"
    if str(alt).isascii():
        print(f"note: {d} has non-ASCII letters, which the game launcher may not pass on; installing to {alt}")
        return alt
    return d


def write_atomic(target: Path, data: bytes) -> None:
    """Write next to the target, then swap it in, so a crash or a full disk never leaves half a file."""
    tmp = target.with_name(target.name + ".pzremedy-tmp")
    with open(tmp, "wb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, target)


def valid_agent_jar(jar: Path) -> bool:
    """A readable jar whose manifest names PZRemedy's agent."""
    try:
        with zipfile.ZipFile(jar) as z:
            if z.testzip() is not None:
                return False
            return "Premain-Class: pzremedy.Agent" in z.read("META-INF/MANIFEST.MF").decode("utf-8", "replace")
    except (OSError, zipfile.BadZipFile, KeyError):
        return False


def prune_backups(keep: int = 5) -> None:
    """Keeps the newest few dated backups; the .pzremedy-original one is never removed."""
    backups = sorted(b for b in CONFIG.parent.glob(CONFIG.name + ".pzremedy-2*"))
    for old in backups[:-keep]:
        old.unlink(missing_ok=True)


def write_settings_template(jar: Path) -> None:
    """Create Zomboid/PZRemedy.properties with every setting at its default, if there is none.
    An existing file is never touched (it holds the user's choices; --remove leaves it too)."""
    target = pzpaths.zomboid_dir() / "PZRemedy.properties"
    if target.exists():
        print(f"settings: keeping your {target}")
        return
    java = PZ_DIR / "jre64" / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not java.is_file() or not target.parent.is_dir():
        return
    t = subprocess.run([str(java), "-cp", str(jar), "pzremedy.Settings"], capture_output=True, text=True)
    if t.returncode == 0 and t.stdout.strip():
        write_atomic(target, t.stdout.encode("utf-8"))
        print(f"settings: wrote {target} (every fix on; edit it to turn any off)")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--remove", action="store_true")
    ap.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    args = ap.parse_args(argv)
    if game_running():
        print("Project Zomboid is running: close it first")
        return 3

    cfg = json.loads(CONFIG.read_text(encoding="utf-8"))
    vm = cfg.setdefault("vmArgs", [])
    kept = [a for a in vm if not (a.startswith("-javaagent:") and a.lower().endswith("pzremedy.jar"))]
    current = [Path(a[len("-javaagent:"):]) for a in vm if a.startswith("-javaagent:") and a.lower().endswith("pzremedy.jar")]
    if args.remove:
        if kept == vm:
            print("PZRemedy's agent was not installed")
            return 0
        new = kept
    else:
        jar = args.jar.resolve()
        if not jar.is_file() or not valid_agent_jar(jar):
            print(f"{jar} is missing or not a PZRemedy agent jar (build it: python tools/build.py)")
            return 2
        target_dir = install_dir()
        if pzpaths.under_appdata(target_dir):
            print(f"refusing to install under AppData ({target_dir}): the game may not see it. Set PZ_USER to your Zomboid folder")
            return 2
        target_dir.mkdir(parents=True, exist_ok=True)
        installed = target_dir / "PZRemedy.jar"
        # checked before it replaces anything: a bad copy never takes the place of a working jar
        tmp = installed.with_name("PZRemedy.jar.pzremedy-tmp")
        shutil.copyfile(jar, tmp)
        if not valid_agent_jar(tmp):
            tmp.unlink(missing_ok=True)
            print(f"the copy at {tmp} is damaged; nothing changed")
            return 2
        os.replace(tmp, installed)
        hidden = pzpaths.packaged_copies(installed)
        if hidden:
            print(f"the copy landed in a packaged app's private storage ({hidden[0]}), which the game cannot see;"
                  f" nothing changed in {CONFIG.name}. Run this installer from a normal command prompt")
            return 2
        print(f"copied {jar} to {installed}")
        write_settings_template(installed)
        new = kept + [f"-javaagent:{installed}"]
        if new == vm:
            print("already installed (jar updated)")
            return 0
    if not ORIGINAL_BACKUP.exists():
        shutil.copy2(CONFIG, ORIGINAL_BACKUP)  # the launch file as PZRemedy first found it, kept for good
    backup = CONFIG.with_name(f"{CONFIG.name}.pzremedy-{time.strftime('%Y%m%d-%H%M%S')}-{time.time_ns() % 1_000_000_000:09d}")
    shutil.copy2(CONFIG, backup)
    cfg["vmArgs"] = new
    write_atomic(CONFIG, (json.dumps(cfg, indent=1) + "\n").encode("utf-8"))
    if args.remove:
        for jar_path in current:
            if jar_path.name.lower() == "pzremedy.jar":
                jar_path.unlink(missing_ok=True)
    # the pre-0.4.1 copy under AppData is no longer used
    if OLD_INSTALL_DIR is not None:
        (OLD_INSTALL_DIR / "PZRemedy.jar").unlink(missing_ok=True)
    prune_backups()
    print(("removed" if args.remove else "installed") + f"; backup at {backup}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
