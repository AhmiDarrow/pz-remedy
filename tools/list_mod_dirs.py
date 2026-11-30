"""Print the folders the game indexes for the enabled mods (common + best version folder).

  python tools/list_mod_dirs.py [default.txt] > dirs.txt

Reads the mod list (default: Zomboid/mods/default.txt), finds each mod id in the Steam
workshop folder, Zomboid/Workshop and Zomboid/mods, and picks the version folder the game
would (the highest one not newer than the game). The tests replay the game's scan on these.
"""
from __future__ import annotations

import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pzpaths  # noqa: E402

HOME = pzpaths.zomboid_dir()
WORKSHOP = pzpaths.workshop_dir()
GAME_VERSION = 42022  # 42.22


def version_int(name: str) -> int:
    parts = name.split(".")
    try:
        return int(parts[0]) * 1000 + (min(int(parts[1]), 999) if len(parts) > 1 else 0)
    except ValueError:
        return 0


def mod_roots() -> list[Path]:
    """In the game's order ("workshop,steam,mods", ZomboidFileSystem.getAllModFolders): the
    first folder that has a mod id wins."""
    roots = []
    ws = HOME / "Workshop"  # "workshop": your own staged uploads
    if ws.is_dir():
        roots += [p / "Contents" / "mods" for p in sorted(ws.iterdir()) if (p / "Contents" / "mods").is_dir()]
    if WORKSHOP.is_dir():  # "steam": subscribed items
        roots += [p / "mods" for p in sorted(WORKSHOP.iterdir()) if (p / "mods").is_dir()]
    roots.append(HOME / "mods")  # "mods"
    return roots


def main(argv: list[str]) -> int:
    mods_txt = Path(argv[0]) if argv else HOME / "mods" / "default.txt"
    enabled = [l.split("=", 1)[1].strip().rstrip(",") for l in mods_txt.read_text(encoding="utf-8").splitlines()
               if l.strip().startswith("mod =")]
    ids: dict[str, tuple[Path, str]] = {}
    for root in mod_roots():
        for mod in root.iterdir():
            if not mod.is_dir():
                continue
            best, best_v = "41", 41000
            for sub in mod.iterdir():
                v = version_int(sub.name)
                if best_v <= v <= GAME_VERSION:
                    best, best_v = sub.name, v
            for sub in ("common", best):
                info = mod / sub / "mod.info"
                if info.is_file():
                    for line in info.read_text(encoding="utf-8", errors="replace").splitlines():
                        if line.lower().startswith("id="):
                            for i in line.split("=", 1)[1].strip().split(";"):
                                ids.setdefault(i.strip().lstrip("\\"), (mod, best))
                    break
    for mod_id in enabled:
        if mod_id not in ids:
            print(f"not found: {mod_id}", file=sys.stderr)  # run_tests.py shows these
            continue
        mod, best = ids[mod_id]
        print(mod / "common")
        print(mod / best)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
