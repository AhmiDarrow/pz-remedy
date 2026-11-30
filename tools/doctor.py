"""Check PZRemedy's install and whether its fixes apply to what is installed now.

  python tools/doctor.py

Run it after a game, ZombieBuddy or Viewpoint update, or when start-up feels slow again. It:
1. checks every target method against the installed jars (pzremedy.Doctor, run on the game's own
   Java, so no JDK is needed) and says which fixes will apply and which switch themselves off;
2. checks the Java-agent install (ProjectZomboid64.json, the jar copy, whether it is the latest build);
3. shows what the last session's log said ("check:" and anything that switched itself off).
Nothing is changed.
"""
from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pzpaths  # noqa: E402

PZ_DIR = pzpaths.game_dir()
WORKSHOP = pzpaths.workshop_dir()
ZOMBOID = pzpaths.zomboid_dir()
ROOT = Path(__file__).resolve().parents[1]
REPO_JAR = ROOT / "PZRemedy" / "42" / "media" / "java" / "PZRemedy.jar"
INSTALLED_JAR = pzpaths.agent_dir() / "PZRemedy.jar"


def md5(p: Path) -> str:
    return hashlib.md5(p.read_bytes()).hexdigest()


def main() -> int:
    sys.stdout.reconfigure(line_buffering=True)  # keep our lines in order with the Java part's
    bad = 0
    java = PZ_DIR / "jre64" / "bin" / ("java.exe" if os.name == "nt" else "java")
    # the newest jar that has the doctor in it (an older installed copy may not)
    import zipfile

    def has_doctor(j: Path) -> bool:
        try:
            with zipfile.ZipFile(j) as z:
                return "pzremedy/Doctor.class" in z.namelist()
        except (OSError, zipfile.BadZipFile):
            print(f"note: {j} is not a readable jar")
            return False

    jar = next((j for j in (REPO_JAR, INSTALLED_JAR) if j.is_file() and has_doctor(j)), REPO_JAR)

    print("== 1. fixes against the installed game and mods")
    if not java.is_file() or not jar.is_file():
        print(f"cannot run: need {java} and {jar}")
        return 2
    r = subprocess.run([str(java), "-cp", str(jar), "pzremedy.Doctor", str(PZ_DIR), str(WORKSHOP)])
    bad += r.returncode != 0

    print("\n== 2. Java-agent install")
    cfg_path = PZ_DIR / "ProjectZomboid64.json"
    try:
        cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
        agents = [a for a in cfg.get("vmArgs", []) if a.startswith("-javaagent:") and a.lower().endswith("pzremedy.jar")]
    except (OSError, ValueError) as e:
        print(f"cannot read {cfg_path}: {e}")
        agents = []
        bad += 1
    if not agents:
        print("agent: not installed (fine if you use PZRemedy through ZombieBuddy; run tools/install_agent.py for the agent)")
    else:
        for a in agents:
            p = Path(a[len("-javaagent:"):])
            hidden = pzpaths.packaged_copies(p)
            if pzpaths.under_appdata(p):
                print(f"agent: PROBLEM: {p} is under AppData. If it was written from a packaged app (such as the Claude"
                      " desktop app), only that app sees it and the game will not start. Run tools/install_agent.py to move it")
                if hidden:
                    print("agent:   private copies found (invisible to Steam): " + ", ".join(sorted(set(map(str, hidden)))))
                bad += 1
            elif not p.is_file():
                print(f"agent: PROBLEM: {p} is missing; the game will not start. Run tools/install_agent.py or --remove")
                bad += 1
            else:
                print(f"agent: installed ({p})")
                if REPO_JAR.is_file() and md5(p) != md5(REPO_JAR):
                    print("agent: the installed copy differs from the repo build; run tools/install_agent.py to update it")
    mods = ZOMBOID / "mods" / "default.txt"
    if mods.is_file():
        enabled = [l.split("=", 1)[1].strip().rstrip(",") for l in mods.read_text(encoding="utf-8").splitlines()
                   if l.strip().startswith("mod =")]
        if "PZRemedy" in enabled:
            print(f"mod list: PZRemedy enabled at position {enabled.index('PZRemedy') + 1} of {len(enabled)}"
                  + (" (put it near the top so more Java mods are batched)" if enabled.index("PZRemedy") > 3 else ""))
        else:
            print("mod list: PZRemedy not enabled (fine when the agent is installed)")

    print("\n== 3. last session")
    console = ZOMBOID / "console.txt"
    if console.is_file():
        lines = [l.strip() for l in console.read_text(encoding="utf-8", errors="replace").splitlines() if "[PZRemedy]" in l]
        keep = [l for l in lines if any(k in l for k in ("check:", "has changed", "differs from the code", "turned off", "not found", "handed back",
                                                         "left ", "start-up:", "already loaded"))]
        for l in keep[-12:]:
            print("  " + l[l.index("[PZRemedy]"):][:300])
        if not lines:
            print("  no PZRemedy lines in the last console.txt (was PZRemedy active?)")
        elif any("NOT ACTIVE" in l for l in keep):
            bad += 1
    print("\nDOCTOR: " + ("all good" if bad == 0 else f"{bad} thing(s) to look at above"))
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
