"""Compare all block states in a live capture, including cells beyond the plan."""

from dataclasses import dataclass

from capture import planned_cells

DIMENSION = "minecraft:overworld"
MIN_Y, HEIGHT = -64, 384
AIR = {"block": "minecraft:air", "properties": {}}
WATER = {"minecraft:water", "minecraft:bubble_column", "minecraft:kelp",
         "minecraft:kelp_plant", "minecraft:seagrass", "minecraft:tall_seagrass"}


@dataclass(frozen=True)
class Capture:
    id: str
    tick: int
    chunks: dict

    @classmethod
    def read(cls, identifier, data, box):
        """Reject missing or partial chunks before any plan can use the capture."""
        if (data["box"] != box or data["dimension"] != DIMENSION
                or (data["min_y"], data["height"]) != (MIN_Y, HEIGHT)):
            raise ValueError("Unexpected capture extent")
        wanted = {(x, z) for x in range(box["cx"], box["cx"] + box["count_x"])
                  for z in range(box["cz"], box["cz"] + box["count_z"])}
        chunks = {}
        for chunk in data["chunks"]:
            key = tuple(chunk["chunk"])
            if chunk["status"] != "ok" or key not in wanted or key in chunks:
                raise ValueError(f"Invalid capture chunk {key}")
            palette = chunk["palette"]
            runs = chunk["runs"]
            cells = []
            for index, count in zip(runs[::2], runs[1::2], strict=True):
                if not (0 <= index < len(palette) and 0 < count <= 256 * HEIGHT - len(cells)):
                    raise ValueError(f"Invalid capture run in {key}")
                cells.extend([palette[index]] * count)
            if len(cells) != 256 * HEIGHT:
                raise ValueError(f"Incomplete capture chunk {key}")
            chunks[key] = cells
        if chunks.keys() != wanted or not chunks:
            raise ValueError("Missing capture chunks")
        return cls(identifier, data["tick"], chunks)

    def at(self, position):
        x, y, z = position
        if not MIN_Y <= y < MIN_Y + HEIGHT:
            raise ValueError(f"Outside capture at {position}")
        return self.chunks[x // 16, z // 16][(y - MIN_Y) * 256 + z % 16 * 16 + x % 16]


def source_capture(world, box):
    """Expand the case's declared layers and the air above them across the capture."""
    cells = []
    for layer in world["layers"]:
        height = layer["height"]
        if type(height) is not int or not 0 < height <= HEIGHT - len(cells) // 256:
            raise ValueError("Invalid terrain layer height")
        state = {"block": layer["block"], "properties": layer["properties"]}
        cells.extend([state] * (256 * height))
    if not cells:
        raise ValueError("The case has no terrain")
    cells.extend([AIR] * (256 * HEIGHT - len(cells)))
    chunks = {(x, z): cells for x in range(box["cx"], box["cx"] + box["count_x"])
              for z in range(box["cz"], box["cz"] + box["count_z"])}
    return Capture("source", 0, chunks)


def expected_writes(before, plan):
    """Read the plan without saving a simulated snapshot or receipt into the live site."""
    writes = {}
    seen = set()
    for cell in planned_cells(plan):
        at = tuple(cell["at"])
        if at in seen or before.at(at) != cell["from"]:
            raise ValueError(f"Repeated cell or unexpected predecessor at {at}")
        seen.add(at)
        if cell["kind"] == "confirm":
            continue
        if cell["kind"] not in ("write", "clear"):
            raise ValueError(f"Unknown plan operation at {at}")
        writes[at] = AIR if cell["kind"] == "clear" else cell["to"]
    if not writes or all(before.at(at) == state for at, state in writes.items()):
        raise ValueError("The plan makes no change")
    return writes


def wet(state):
    return state["block"] in WATER or state["properties"].get("waterlogged") == "true"


def compare(before, after, writes, target=None):
    """Report all discrepancies and every changed water state, even outside the writes."""
    if (before.chunks.keys() != after.chunks.keys()
            or target is not None and target.chunks.keys() != before.chunks.keys()):
        raise ValueError("Capture chunks changed")
    # A prediction outside the comparison area must never disappear from the diff.
    for at in writes:
        before.at(at)
    result = {"cells": 0, "differences": [], "water": {"before": 0, "after": 0, "changes": []}}
    water = result["water"]
    for (cx, cz), old in sorted(before.chunks.items()):
        new = after.chunks[cx, cz]
        for index, (prior, actual) in enumerate(zip(old, new, strict=True)):
            layer, offset = divmod(index, 256)
            z, x = divmod(offset, 16)
            at = (cx * 16 + x, layer + MIN_Y, cz * 16 + z)
            baseline = prior if target is None else target.chunks[cx, cz][index]
            expected = writes.get(at, baseline)
            result["cells"] += 1
            water["before"] += wet(prior)
            water["after"] += wet(actual)
            if prior == actual == expected:
                continue
            change = {"at": at, "before": prior, "expected": expected, "after": actual}
            if actual != expected:
                result["differences"].append(change)
            if wet(prior) or wet(expected) or wet(actual):
                water["changes"].append(change)
    return result
