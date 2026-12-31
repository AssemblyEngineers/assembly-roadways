"""Check final road cells in the gate or a saved capture and its applied plan."""

import argparse
from collections import Counter
import json
from pathlib import Path

from ae import fingerprint, solved_payload
from gate_diff import Capture, WATER

PAVING = {"roadways:surface", "roadways:edge"}
OPEN = WATER | {"minecraft:air", "minecraft:cave_air", "minecraft:void_air"}
DIRECTIONS = ((1, 0), (-1, 0), (0, 1), (0, -1))


def checked_plan(plan):
    """Read the complete set of pages and the support registry bound to this plan."""
    manifest = json.loads((plan / "manifest.json").read_bytes())
    files = manifest["files"]
    pages = {name for name in files if name.startswith("cells/")}
    actual = {page.relative_to(plan).as_posix() for page in (plan / "cells").glob("*.json")}
    if not pages or pages != actual:
        raise ValueError(f"Incomplete cell pages for {plan.name}")

    def read(name):
        data = (plan / name).read_bytes()
        if fingerprint(data) != files[name]:
            raise ValueError(f"Changed plan file {name}")
        return json.loads(data)

    cells = [cell for name in sorted(pages) for cell in read(name)]
    return cells, read("registry.json")["blocks"]


def fittings(site, owners):
    """Junction fittings share the edge role with walks. Read their exact cells."""
    from junctions import read_junction

    result = set()
    for name in owners:
        solved = solved_payload(site, name, "solved")
        if solved.startswith(b"AERJ"):
            answer = read_junction(solved, solved_payload(site, name, "formation"))
            result.update(answer.fittings)
    return result


def paving(capture, cells, site=None):
    """Apply plans in order. Unchanged cells can be absent from a later plan."""
    latest = {tuple(cell["at"]): cell for cell in cells}
    deck = {}
    for at, cell in latest.items():
        owner = cell.get("owner") or {}
        if cell["kind"] == "clear" or owner.get("role") not in PAVING:
            continue
        expected = cell["from"] if cell["kind"] == "confirm" else cell["to"]
        actual = capture.at(at)
        if actual != expected or actual["block"] in OPEN:
            raise ValueError(f"Missing final paving at {at}")
        deck[at] = owner["element"]
    if site is not None:
        for at in fittings(site, sorted(set(deck.values()))):
            deck.pop(at, None)
    if not deck:
        raise ValueError("No road paving to check")
    return deck


def height(state, blocks):
    """Return the bearing height in half blocks, or zero for open space."""
    block = state["block"]
    if block in OPEN:
        return 0
    props = state["properties"]
    if block.endswith("_slab"):
        return 1 if props["type"] == "bottom" else 2
    if block.endswith("_wall"):
        joined = any(props.get(side, "none") != "none" for side in ("north", "south", "east", "west"))
        return 3 if props.get("up", "true") == "true" or joined else 0
    if block.endswith("_fence") or (block.endswith("_fence_gate") and props.get("open") != "true"):
        return 3
    if block == "minecraft:iron_bars":
        return 2
    # Plants and other attachments need support themselves. Only use a matching
    # sturdy top as evidence of a floor, including for unfamiliar materials.
    traits = blocks[block]["traits"]
    for rule in traits.get("sturdy", ()):
        if "up" in rule["faces"] and all(props.get(k) == v for k, v in rule["when"].items()):
            return 2
    return 0


def open_edges(capture, deck, blocks):
    """Look past up to three shoulder cells for a drop of at least three blocks."""
    def top(x, y, z):
        if (x // 16, z // 16) not in capture.chunks:
            raise ValueError(f"Uncaptured road edge at {(x, y, z)}")
        return height(capture.at((x, y, z)), blocks)

    def open_drop(x, y, z, surface):
        """Measure from the actual deck top to the first bearing surface."""
        for depth in range(1, 4):
            landing = top(x, y - depth, z)
            if landing:
                return 2 * depth + surface - landing >= 6
        return True

    for (x, y, z), road in sorted(deck.items()):
        if top(x, y + 1, z):
            continue
        surface = top(x, y, z)
        if not surface:
            raise ValueError(f"Unsupported paving at {(x, y, z)}")
        for dx, dz in DIRECTIONS:
            for distance in range(1, 4):
                u, v = x + dx * distance, z + dz * distance
                if any((u, h, v) in deck for h in (y - 1, y, y + 1)):
                    break
                if top(u, y + 1, v) or top(u, y + 2, v):
                    break
                # Only continue along a level shoulder. A lower bank can step down
                # again beyond the first column without a three-block fall at the deck.
                shoulder = top(u, y, v)
                if shoulder >= surface:
                    continue
                if not shoulder and open_drop(u, y, v, surface):
                    yield {"road": road, "at": (x, y, z), "direction": (dx, dz),
                           "drop": (u, y, v)}
                break


def check_edges(capture, cells, record, blocks, site=None):
    """Save every gap in the gate evidence before refusing the build."""
    deck = paving(capture, cells, site)
    gaps = list(open_edges(capture, deck, blocks))
    record["edges"] = {"paving": dict(Counter(deck.values())), "open": gaps}
    if gaps:
        raise ValueError(f"Open road edges: {len(gaps)}. First: {gaps[0]}")


def check_plans(capture, plans, record, site):
    cells = []
    blocks = {}
    for plan in plans:
        page_cells, blocks = checked_plan(plan)
        cells.extend(page_cells)
    check_edges(capture, cells, record, blocks, site)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path, help="Final snapshot JSON")
    parser.add_argument("plans", type=Path, nargs="+", help="Applied plan directories in order")
    parser.add_argument("--site", type=Path, help="Site containing the final solutions for copied plans")
    args = parser.parse_args()
    data = json.loads(args.snapshot.read_bytes())
    capture = Capture.read(args.snapshot.stem, data, data["box"])
    record = {}
    try:
        check_plans(capture, args.plans, record, args.site or args.plans[-1].resolve().parents[2])
    finally:
        if "edges" in record:
            print(json.dumps(record["edges"], indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError) as error:
        raise SystemExit(str(error)) from None
