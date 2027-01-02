"""Ground for the Roadways proof cases, in design x, y, z order."""

from dataclasses import dataclass
from functools import cache
import re

RUN = re.compile(rb"(.)\1*", re.DOTALL)
MIN_Y = -64
HEIGHT = 384
DIMENSION = "minecraft:overworld"
STATES = {
    "grass_block": {"snowy": ["false", "true"]},
    "water": {"level": [str(n) for n in range(16)]},
    "oak_log": {"axis": ["y", "x", "z"]},
    "oak_leaves": {
        "distance": [str(n) for n in range(1, 8)],
        "persistent": ["false", "true"],
        "waterlogged": ["false", "true"],
    },
    "tall_grass": {"half": ["lower", "upper"]},
    "observer": {
        "facing": ["south", "north", "east", "west", "up", "down"],
        "powered": ["false", "true"],
    },
    "polished_andesite_slab": {
        "type": ["bottom", "top", "double"],
        "waterlogged": ["false", "true"],
    },
    "smooth_stone_slab": {
        "type": ["bottom", "top", "double"],
        "waterlogged": ["false", "true"],
    },
    "stone_brick_wall": {
        "east": ["none", "low", "tall"],
        "north": ["none", "low", "tall"],
        "south": ["none", "low", "tall"],
        "west": ["none", "low", "tall"],
        "up": ["true", "false"],
        "waterlogged": ["false", "true"],
    },
}
SOLID = {"bedrock", "stone", "dirt", "grass_block", "oak_log", "bricks", "stone_bricks",
         "smooth_stone", "gray_concrete", "oak_planks", "polished_andesite",
         "light_gray_concrete", "green_concrete", "white_concrete", "red_concrete", "yellow_concrete"}
PALETTE = [
    ("air", {}), ("bedrock", {}), ("stone", {}), ("dirt", {}),
    ("grass_block", {"snowy": "false"}), ("water", {"level": "0"}),
    ("oak_log", {"axis": "y"}),
    ("oak_leaves", {"distance": "1", "persistent": "true", "waterlogged": "false"}),
    ("tall_grass", {"half": "lower"}), ("tall_grass", {"half": "upper"}),
]
AIR, BEDROCK, STONE, DIRT, GRASS, WATER, LOG, LEAVES, LOWER, UPPER = range(len(PALETTE))


def registry():
    blocks = {}
    for name in sorted(SOLID | set(STATES) | {"air"}):
        properties = STATES.get(name, {})
        traits = {"block_entity": False}
        if name in SOLID:
            traits["sturdy"] = [{"when": {}, "faces": ["down", "up", "north", "south", "west", "east"]}]
        blocks["minecraft:" + name] = {
            "mod": "minecraft", "traits": traits,
            "states": {"default": {k: v[0] for k, v in properties.items()}, "properties": properties},
        }
    # The Engine validates the default bridge kit on every road, including its fixture parts.
    blocks = {"game": "1.20.1", "mods": {"minecraft": "1.20.1"}, "blocks": blocks}
    connected = {key: ["false", "true"] for key in ("north", "east", "south", "west", "waterlogged")}
    water = {"waterlogged": ["false", "true"]}
    stairs = {"facing": ["north", "east", "south", "west"], "half": ["bottom", "top"],
              "shape": ["straight", "inner_left", "inner_right", "outer_left", "outer_right"], **water}
    slab = {"type": ["bottom", "top", "double"], **water}
    for block, properties in {
            "dark_oak_planks": {}, "cobblestone": {}, "glowstone": {}, "spruce_planks": {},
            "stripped_spruce_log": {"axis": ["y", "x", "z"]},
            "stone_brick_slab": slab, "spruce_slab": slab, "stone_brick_stairs": stairs,
            "spruce_stairs": stairs, "polished_andesite_stairs": stairs,
            "spruce_trapdoor": {"facing": stairs["facing"], "half": stairs["half"],
                                "open": water["waterlogged"], "powered": water["waterlogged"], **water},
            "ladder": {"facing": stairs["facing"], **water},
            "iron_bars": connected, "dark_oak_fence": connected,
            "lantern": {"hanging": ["false", "true"], **water}}.items():
        blocks["blocks"]["minecraft:" + block] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {key: values[0] for key, values in properties.items()},
                       "properties": properties},
        }
    return blocks


@dataclass(frozen=True)
class Case:
    """A ground and the road case it is meant for. The proof plans an empty design on it."""

    ground: str
    meant_for: str


CASES = {
    "crossing": Case("level", "A crossing in two files has one owner per column and connected lanes."),
    "tee": Case("level", "A lane opens the raised curb at a T."),
    "slant": Case("level", "A slanted crossing and a slanted T connect in either solve order."),
    "wrong-height": Case("level", "A three-block difference stops the solve and names the change needed."),
    "three-roads": Case("level", "Three roads settle one meeting in every order."),
    "ramp": Case("level", "A ramp matches its parent road until their decks part."),
    "taper": Case("level", "The wider road tapers into the narrower one."),
    "signals": Case("level", "Taking signals out restores the meeting before and after building."),
    "roundabout": Case("level", "The ring and island fit the four approaches."),
    "crosswalk": Case("level", "A crossing fits in the middle of a block."),
    "lamps": Case("level", "Lamps stand by sidewalk slot clear of lanes."),
    "moved-lane": Case("slope", "A lane on fill moves six blocks, then leaves, restoring the ground."),
    "climbing-bend": Case("hill", "Slab steps around a bend leave no gaps or double steps."),
    "river-ridge": Case("river", "A bridge and a tunnel carry one road, with railings on the bridge."),
    "viaduct": Case("valley", "A merging ramp shares its deck edge and both bridges solve again."),
    "diamond": Case("freeway", "Moving a freeway twenty blocks moves followers and leaves a detached ramp."),
    "grid": Case("grid", "Six streets each way make 36 crossings without junctions."),
    "rolling-grid": Case("rolling", "The same grid settles on rolling ground."),
    "route-valley": Case("valley", "A found line keeps its limits and costs less than a straight line."),
    "towpath": Case("canal", "A towpath meets a street beside water."),
    "parade": Case("level", "A planted middle strip works as type data."),
    "walkway": Case("valley", "A carried walkway has railings and no lanes."),
    "city": Case("city", "The shared site solves twice with the same bytes."),
    "route-3": Case("route-3", "Ground for Route 3 and its interchange. No test builds them on it."),
    "ridge": Case("ridge", "Ground for a route over a real ridge. No test builds one on it."),
    "water-ridge": Case("water-ridge", "Ground for a route over a ridge and water. No test builds one on it."),
}

# Sizes in blocks inside the margin. A shared terrain has one snapshot and one empty plan.
SIZES = {
    "level": (160, 160), "slope": (128, 96), "hill": (144, 128),
    "river": (224, 96), "valley": (256, 192), "freeway": (320, 320),
    "grid": (224, 224), "rolling": (224, 224), "canal": (128, 96),
    "city": (480, 384),
}


def profile(name, x, z):
    """Return the surface height and the top of any water above it."""
    if name == "slope":
        return 59 + x // 12, None
    if name == "hill":
        return 60 + min(10, max(0, (x + z - 48) // 12)), None
    if name == "rolling":
        return 60 + abs(x % 96 - 48) // 12 + abs(z % 112 - 56) // 14, None
    if name == "valley":
        return 64 - max(0, 16 - abs(x - 128) // 4), None
    if name == "canal" and 12 <= x < 116 and 20 <= z < 40:
        return 58, 63
    if name in ("river", "city"):
        if 36 <= x < 68 and 8 <= z < 88:
            return 54, 62
        if 112 <= x < 176 and 12 <= z < 84:
            return 64 + min(24, x - 111, 176 - x, z - 11, 84 - z), None
    return 64, None


@cache
def column(top, water):
    """One unbroken column with bedrock under stone and a three-block soil layer."""
    cells = bytearray(HEIGHT)
    cells[0] = BEDROCK
    end = top - MIN_Y
    cells[1:end - 2] = bytes([STONE]) * (end - 3)
    cells[end - 2:end] = bytes([DIRT]) * 2
    cells[end] = GRASS
    if water is not None:
        cells[end + 1:water - MIN_Y + 1] = bytes([WATER]) * (water - top)
    return bytes(cells)


def plants(x, z, cells):
    """Two oaks and two tall plants on the lane's initial and shifted lines."""
    y = 60 + x // 12 - MIN_Y
    if (x, z) in ((36, 32), (42, 48)):
        cells[y:y + 4] = bytes([LOG]) * 4
    if (x, z) in ((36, 40), (42, 56)):
        cells[y:y + 2] = bytes([LOWER, UPPER])
    for trunk_x, trunk_z in ((36, 32), (42, 48)):
        if abs(x - trunk_x) <= 1 and abs(z - trunk_z) <= 1:
            leaf = 64 + trunk_x // 12 - MIN_Y
            cells[leaf:leaf + 2] = bytes([LEAVES]) * 2


def chunk(cx, cz, surface, trees=False):
    columns = []
    for z in range(cz * 16, cz * 16 + 16):
        for x in range(cx * 16, cx * 16 + 16):
            cells = column(*surface(x, z))
            if trees:
                cells = bytearray(cells)
                plants(x, z, cells)
            columns.append(cells)
    data = bytearray(HEIGHT * 256)
    for index, cells in enumerate(columns):
        data[index::256] = cells
    runs = []
    indices = {}
    for run in RUN.finditer(data):
        index = indices.setdefault(data[run.start()], len(indices))
        runs.extend((index, run.end() - run.start()))
    return {"chunk": [cx, cz], "status": "ok", "runs": runs,
            "palette": [{"block": "minecraft:" + name, "properties": props} for name, props in (PALETTE[n] for n in indices)]}


def capture(name, size=None):
    """Generate a full-height capture with a one-chunk margin, optionally from the origin."""
    width, depth = SIZES[name]
    if size is not None:
        if any(n <= 0 or n % 16 or n > limit for n, limit in zip(size, (width, depth), strict=True)):
            raise ValueError(f"Invalid capture size for {name}: {size}")
        width, depth = size
    box = {"cx": -1, "cz": -1, "count_x": width // 16 + 2, "count_z": depth // 16 + 2}
    chunks = [chunk(cx, cz, lambda x, z: profile(name, x, z), name == "slope")
              for cz in range(-1, depth // 16 + 1) for cx in range(-1, width // 16 + 1)]
    return {"dimension": DIMENSION, "tick": 0, "min_y": MIN_Y, "height": HEIGHT,
            "box": box, "chunks": chunks}


def bounds(snapshot):
    box = snapshot["box"]
    x, z = 16 * (box["cx"] + 1), 16 * (box["cz"] + 1)
    return (x, MIN_Y, z), (x + 16 * (box["count_x"] - 2) - 1, MIN_Y + HEIGHT - 1,
                             z + 16 * (box["count_z"] - 2) - 1)
