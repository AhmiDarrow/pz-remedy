"""Where Project Zomboid, its Workshop folder and the Zomboid user folder are.

Used by the other tools. Order: the PZ_DIR / PZ_WORKSHOP / PZ_USER environment variables, then
every Steam library listed in Steam's libraryfolders.vdf, then the default Steam folder.
"""
from __future__ import annotations

import os
import re
from pathlib import Path

APP_WORKSHOP = "108600"
DEFAULT_STEAM = Path(r"C:\Program Files (x86)\Steam")


def steam_libraries() -> list[Path]:
    libs: list[Path] = []
    roots = [DEFAULT_STEAM, Path(os.path.expanduser("~/.steam/steam")), Path(os.path.expanduser("~/.local/share/Steam"))]
    for root in roots:
        vdf = root / "steamapps" / "libraryfolders.vdf"
        if vdf.is_file():
            for m in re.finditer(r'"path"\s+"([^"]+)"', vdf.read_text(encoding="utf-8", errors="replace")):
                p = Path(m.group(1).replace("\\\\", "\\"))
                if p not in libs:
                    libs.append(p)
        if root.is_dir() and root not in libs:
            libs.append(root)
    return libs


def game_dir() -> Path:
    env = os.environ.get("PZ_DIR")
    if env:
        return Path(env)
    for lib in steam_libraries():
        p = lib / "steamapps" / "common" / "ProjectZomboid"
        if (p / "projectzomboid.jar").is_file():
            return p
    return DEFAULT_STEAM / "steamapps" / "common" / "ProjectZomboid"


def workshop_dir() -> Path:
    env = os.environ.get("PZ_WORKSHOP")
    if env:
        return Path(env)
    for lib in steam_libraries():
        p = lib / "steamapps" / "workshop" / "content" / APP_WORKSHOP
        if p.is_dir():
            return p
    return DEFAULT_STEAM / "steamapps" / "workshop" / "content" / APP_WORKSHOP


def zomboid_dir() -> Path:
    env = os.environ.get("PZ_USER")
    return Path(env) if env else Path(os.path.expanduser("~")) / "Zomboid"


def agent_dir() -> Path:
    """Where the agent jar the game runs is installed: Zomboid/PZRemedy.

    Not under AppData: programs installed as packaged apps (the Claude desktop app, for one) get
    their writes under AppData redirected into a private copy that Steam and the game never see,
    so a jar put there from such a program is missing for the game, which then will not start.
    """
    return zomboid_dir() / "PZRemedy"


def appdata_roots() -> list[Path]:
    roots = []
    for var in ("LOCALAPPDATA", "APPDATA"):
        v = os.environ.get(var)
        if v:
            roots.append(Path(v))
    home = Path(os.path.expanduser("~"))
    roots.append(home / "AppData")
    return roots


def under_appdata(p: Path) -> bool:
    try:
        rp = p.resolve()
    except OSError:
        rp = p
    for root in appdata_roots():
        try:
            rp.relative_to(root.resolve())
            return True
        except (ValueError, OSError):
            continue
    return False


def packaged_copies(p: Path) -> list[Path]:
    """Private copies of an AppData path kept by packaged apps (AppData/Local/Packages/*/LocalCache).

    Inside such an app, resolving the path already leads into its private copy; outside, the
    copies are found by name. Either way the game, started by Steam, cannot see them.
    """
    home = Path(os.path.expanduser("~"))
    local = home / "AppData" / "Local"
    out = []
    try:
        real = p.resolve()
        if "Packages" in real.parts and "LocalCache" in real.parts and real.exists():
            out.append(real)
    except OSError:
        pass
    for kind, base in (("Local", local), ("Roaming", home / "AppData" / "Roaming")):
        try:
            rel = Path(os.path.abspath(p)).relative_to(base)
        except ValueError:
            continue
        pkgs = local / "Packages"
        if pkgs.is_dir():
            for pkg in pkgs.iterdir():
                c = pkg / "LocalCache" / kind / rel
                if c.exists():
                    out.append(c)
    return out


def launch_config() -> Path:
    """The launcher's JVM settings: ProjectZomboid64.json on Windows, ProjectZomboid64.json/.sh elsewhere."""
    return game_dir() / "ProjectZomboid64.json"


if __name__ == "__main__":
    print("game:     ", game_dir())
    print("workshop: ", workshop_dir())
    print("Zomboid:  ", zomboid_dir())
