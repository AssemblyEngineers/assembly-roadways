"""Load only the recorded terrain cuts from a private local directory."""

import hashlib
import json
import os
from pathlib import Path

from proof import terrain

CUTS = {
    "route-3": (969272, "635b0dfda590dc148e23759ad37642797098383957ae522da2e0febf7d466e89"),
    "ridge": (496037, "0a67d002e4817bae535f408ce4eb2c16a8f4024ab862d577c8b4b6525f2d7ea1"),
    "water-ridge": (595470, "0b401adc1b9e0ba04f416831b4e4d17c4f4028c2817d8b4c778b50a5b34d3dad"),
}


def capture(name):
    directory = os.environ.get("AE_ROADWAYS_TERRAIN")
    if not directory:
        print(f"Skipped {name} because AE_ROADWAYS_TERRAIN is unset", flush=True)
        return None
    folder = Path(directory)
    if not folder.is_dir():
        raise ValueError("AE_ROADWAYS_TERRAIN must name an existing directory")
    path = folder / (name + ".json")
    if not path.is_file():
        print(f"Skipped {name} because its private cut is missing", flush=True)
        return None
    data = path.read_bytes()
    if (len(data), hashlib.sha256(data).hexdigest()) != CUTS[name]:
        raise ValueError(f"{name} differs from the recorded cut")
    cut = json.loads(data)
    width, depth = cut["width"], cut["depth"]
    if width % 16 or depth % 16 or min(width, depth) < 48:
        raise ValueError(f"{name} needs whole chunks with a margin")
    if any(len(cut[k]) != width * depth for k in ("surface", "water")):
        raise ValueError(f"{name} has missing columns")

    def profile(x, z):
        index = z * width + x
        water = cut["water"][index]
        return cut["surface"][index], water if water != terrain.MIN_Y else None

    chunks = [terrain.chunk(cx, cz, profile)
              for cz in range(depth // 16) for cx in range(width // 16)]
    return {"dimension": terrain.DIMENSION, "tick": 0, "min_y": terrain.MIN_Y,
            "height": terrain.HEIGHT, "chunks": chunks,
            "box": {"cx": 0, "cz": 0, "count_x": width // 16, "count_z": depth // 16}}
