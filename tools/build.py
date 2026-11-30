"""Build PZRemedy/42/media/java/PZRemedy.jar from java/src.

One jar, two ways in:
  * ZombieBuddy loads it as a Java mod (mod.info javaJarFile / javaPkgName=pzremedy),
    applies the @Patch classes in pzremedy.zb and runs pzremedy.Main.
  * Without ZombieBuddy, the JVM option -javaagent:<jar> runs pzremedy.Agent
    (manifest Premain-Class), which rewrites the same methods with the JDK class-file API.

  python tools/build.py [out.jar]

Refuses to overwrite a jar the running game was started with.

Needs a JDK 25 javac (the game runs Java 25; the class-file API is Java 24+). Looks in
JAVA_HOME, then PATH. Compiles against ZombieBuddy.jar and projectzomboid.jar from the
game folder (set PZ_DIR to override); neither is bundled.
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pzpaths  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "java" / "src"
OUT = ROOT / "PZRemedy" / "42" / "media" / "java" / "PZRemedy.jar"
PZ_DIR = pzpaths.game_dir()
MANIFEST = (
    "Manifest-Version: 1.0\r\n"
    "Created-By: pz-remedy tools/build.py\r\n"
    "Premain-Class: pzremedy.Agent\r\n"
    "Can-Retransform-Classes: true\r\n"
    "Implementation-Title: PZRemedy\r\n"
    "\r\n"
)


def find_javac() -> str | None:
    home = os.environ.get("JAVA_HOME")
    if home:
        for name in ("javac.exe", "javac"):
            p = Path(home) / "bin" / name
            if p.is_file():
                return str(p)
    return shutil.which("javac")


def game_uses(jar: Path) -> bool:
    """True when the game is running and was set up with -javaagent pointing at this jar."""
    if os.name != "nt":
        return False
    tasks = subprocess.run(["tasklist", "/FI", "IMAGENAME eq ProjectZomboid64.exe"], capture_output=True, text=True).stdout
    if "ProjectZomboid64.exe" not in tasks:
        return False
    try:
        cfg = json.loads((PZ_DIR / "ProjectZomboid64.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return True  # cannot tell: be careful
    for arg in cfg.get("vmArgs", []):
        if arg.startswith("-javaagent:") and Path(arg[len("-javaagent:"):]).resolve() == jar.resolve():
            return True
    return False


def main() -> int:
    out_jar = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else OUT
    if game_uses(out_jar):
        print(f"the running game uses {out_jar}; close it first, or build elsewhere: python tools/build.py <other.jar>")
        return 3
    javac = find_javac()
    if not javac:
        print("javac not found (set JAVA_HOME to a JDK 25 or newer)")
        return 2
    ver = subprocess.run([javac, "-version"], capture_output=True, text=True)
    words = (ver.stdout + ver.stderr).split()
    major = int(words[1].split(".")[0]) if len(words) > 1 and words[1].split(".")[0].isdigit() else 0
    if major < 25:
        print(f"{javac} is Java {major or '?'}; PZRemedy needs a JDK 25 or newer (set JAVA_HOME)")
        return 2
    game_jar = PZ_DIR / "projectzomboid.jar"
    if not game_jar.is_file():
        print(f"missing {game_jar} (set PZ_DIR to the game folder)")
        return 2
    cp = [game_jar]
    sources = sorted(SRC.rglob("*.java"))
    zb_jar = PZ_DIR / "ZombieBuddy.jar"
    if zb_jar.is_file():
        cp.insert(0, zb_jar)
    else:
        # the ZombieBuddy patches need ZombieBuddy to compile; the agent does not
        sources = [p for p in sources if "zb" not in p.relative_to(SRC).parts]
        print(f"no {zb_jar}: building the Java-agent part only (no ZombieBuddy mode)")
    sources = [str(p) for p in sources]
    with tempfile.TemporaryDirectory() as tmp:
        r = subprocess.run([javac, "--release", "25", "-encoding", "UTF-8", "-Xlint:all,-options,-serial",
                            "-cp", os.pathsep.join(map(str, cp)), "-d", tmp, *sources])
        if r.returncode:
            return r.returncode
        out_jar.parent.mkdir(parents=True, exist_ok=True)
        classes = sorted(Path(tmp).rglob("*.class"))
        # Fixed timestamps: the same sources give the same jar (and the same ZombieBuddy approval hash).
        with zipfile.ZipFile(out_jar, "w", zipfile.ZIP_DEFLATED) as jar:
            jar.writestr(zipfile.ZipInfo("META-INF/MANIFEST.MF", date_time=(1980, 1, 1, 0, 0, 0)), MANIFEST)
            for c in classes:
                info = zipfile.ZipInfo(c.relative_to(tmp).as_posix(), date_time=(1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                jar.writestr(info, c.read_bytes())
    print(f"built {out_jar} ({len(classes)} classes)")
    if out_jar == OUT:
        # the settings template that ships next to the jar, generated from the code so they never disagree
        java = str(Path(javac).with_name(Path(javac).name.replace("javac", "java")))
        t = subprocess.run([java, "-cp", str(out_jar), "pzremedy.Settings"], capture_output=True, text=True)
        if t.returncode == 0 and t.stdout.strip():
            example = OUT.parents[2] / "PZRemedy.properties.example"
            example.write_text(t.stdout, encoding="utf-8", newline="\n")
            print(f"wrote {example.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
