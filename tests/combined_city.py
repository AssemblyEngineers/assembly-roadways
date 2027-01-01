"""Run the complete synthetic city proof alongside the smaller city checks."""

import argparse
from pathlib import Path
import shutil

from ae import solved_payload
from capture import repack
import city_check as city
from fixture_java import fixture_runtime
from gate_meetings import connected
from proof import terrain
from roads import columns


EXAMPLES = Path(__file__).resolve().parents[1] / "docs/examples"
WALK_TYPES = {"towpath", "parade", "skywalk"}
WALK_ROADS = {"canal_walk", "garden_walk", "hall_walk"}
STREETS = {name + "_street" for name in WALK_TYPES}
GRID_ORIGIN = (469, 245)
WIDTH = 608


def prepare(site):
    """Install the published type and kit bytes beside their translated approaches."""
    roads = site / "roads"
    for name in sorted(WALK_TYPES):
        example = EXAMPLES / name
        shutil.copyfile(example / "type.ae", roads / (name + "_type.ae"))
        kit = Path("data/kits") / (name + ".aekit")
        shutil.copyfile(example / kit, roads / kit)
    (roads / "walks.ae").write_text("""road towpath_street { line = [[144, 65, 242], [144, 65, 306]] width = 13 type = std_street }
road canal_walk {
  line = [[151, 65, 272], [192, 65, 272]]
  width = 5
  type = towpath
  kit = "kits/towpath.aekit"
}

road parade_street { line = [[216, 65, 310], [216, 65, 374]] width = 13 type = std_street }
road garden_walk {
  line = [[223, 65, 340], [264, 65, 340]]
  width = 15
  type = parade
  kit = "kits/parade.aekit"
}

road skywalk_street { line = [[144, 65, 310], [144, 65, 374]] width = 13 type = std_street }
road hall_walk {
  line = [[151, 66, 340], [200, 66, 340]]
  width = 5
  type = skywalk
  kit = "kits/skywalk.aekit"
}
bridge skywalk_span {
  carries = hall_walk
  type = std_bents
  from = 8
  kit = "kits/bents.aekit"
}
""")


def registry():
    blocks = terrain.registry()
    for name in ("glass", "light_blue_stained_glass"):
        blocks["blocks"]["minecraft:" + name] = {
            "mod": "minecraft",
            "traits": {"block_entity": False,
                       "sturdy": [{"when": {}, "faces": ["down", "up", "north", "south", "west", "east"]}]},
            "states": {"default": {}, "properties": {}},
        }
    return blocks


def profile(x, z):
    # Keep both terrain changes southwest of the diamond's rising turn.
    if 152 <= x <= 235 and 250 <= z <= 269:
        return 58, 63
    if 159 <= x <= 200 and 330 <= z <= 350:
        return 54, None
    if 151 <= x <= 158 and 338 <= z <= 342:
        return 65, None
    return terrain.profile("city", x, z)


def add_halls(snapshot):
    """Give both halls a floor, roof and a clear five-block opening at each end."""
    chunks = {tuple(chunk["chunk"]): chunk for chunk in snapshot["chunks"]}
    edits = {}
    for start in (151, 201):
        for x in range(start, start + 8):
            for z in range(334, 347):
                for y in range(65, 77):
                    if y == 65 and start == 151 and 338 <= z <= 342:
                        continue
                    if 65 < y < 76 and 334 < z < 346:
                        if x not in (start, start + 7) or (338 <= z <= 342 and y <= 71):
                            continue
                    edits.setdefault((x // 16, z // 16), []).append((x, y, z))
    for key, cells in edits.items():
        chunk = chunks[key]
        runs = chunk["runs"]
        values = [index for index, count in zip(runs[::2], runs[1::2], strict=True)
                  for _ in range(count)]
        brick = len(chunk["palette"])
        chunk["palette"].append({"block": "minecraft:stone_bricks", "properties": {}})
        for x, y, z in cells:
            values[(y - terrain.MIN_Y) * 256 + (z % 16) * 16 + x % 16] = brick
        repack(chunk, values)


def capture():
    snapshot = terrain.capture("city")
    # Extend only the combined city. The full diamond reaches the old township.
    box = snapshot["box"]
    extra = (WIDTH - 480) // 16
    chunks = []
    for index in range(0, len(snapshot["chunks"]), box["count_x"]):
        row = snapshot["chunks"][index:index + box["count_x"]]
        cx, cz = row[-1]["chunk"]
        chunks.extend(row)
        chunks.extend(terrain.chunk(x, cz, profile) for x in range(cx + 1, cx + extra + 1))
    snapshot["chunks"] = chunks
    box["count_x"] += extra
    for index, chunk in enumerate(snapshot["chunks"]):
        cx, cz = chunk["chunk"]
        if 9 <= cx <= 14 and (15 <= cz <= 16 or 20 <= cz <= 21):
            snapshot["chunks"][index] = terrain.chunk(cx, cz, profile)
    add_halls(snapshot)
    return snapshot


def verify_owners(cells):
    """Pin the installed lamps to the market slot and the two legs of each skywalk bent to its span."""
    lamps = {(x, 71, 100) for x in (76, 84, 92, 116, 124, 132)}
    actual = {at for at, cell in cells.items() if cell.get("to", {}).get("block") == "minecraft:lantern"}
    if actual != lamps or any(cells[at]["owner"]["element"] != "roads.streetlights" for at in lamps):
        raise AssertionError(f"Wrong market lamps: {actual}")
    legs = {at for at, cell in cells.items()
            if cell["kind"] == "write" and cell["owner"]["element"] == "roads.skywalk_span"
            and cell["to"]["block"] == "minecraft:stone_bricks" and at[1] == 60}
    # The five-wide end walls enclose two bents. Each bent has a two-by-two
    # leg at each edge, with the interior at z=340 open below the deck.
    expected = {(x, 60, z) for x in (159, 200) for z in range(338, 343)}
    expected.update((x, 60, z) for x in (172, 173, 186, 187) for z in (338, 339, 341, 342))
    if legs != expected:
        raise AssertionError(f"Wrong skywalk supports: expected {expected}, found {legs}")
    print("Verified market fixtures and skywalk support owners", flush=True)


def verify_walks(snapshot):
    """Read the full walk surfaces and their surroundings from the replay."""
    def expect(x, y, z, block):
        at = (x, y, z)
        if snapshot.at(at)["block"] != "minecraft:" + block:
            raise AssertionError(f"Expected {block} at {at}, found {snapshot.at(at)}")

    for x in range(151, 193):
        expect(x, 65, 270, "stone_bricks")
        if x >= 152:
            expect(x, 63, 269, "water")
        for z in range(271, 275):
            expect(x, 66, z, "oak_planks")
            expect(x, 67, z, "air")
    for x in range(223, 265):
        for z in range(333, 348):
            if 339 <= z <= 341:
                for y in (65, 66):
                    expect(x, y, z, "oak_leaves")
                    if snapshot.at((x, y, z))["properties"]["persistent"] != "true":
                        raise AssertionError(f"Unstable hedge at {x, y, z}")
            else:
                expect(x, 66, z, "bricks")
                expect(x, 67, z, "air")
    for x in range(151, 201):
        for z in range(339, 342):
            expect(x, 66, z, "glass")
            for y in range(67, 71):
                expect(x, y, z, "air")
        if x >= 159:
            for z in (338, 342):
                expect(x, 67, z, "light_blue_stained_glass")
    for x in (150, 201):
        for z in range(339, 342):
            if x == 201:
                expect(x, 65, z, "stone_bricks")
            else:
                expect(x, 66, z, "smooth_stone_slab")
            expect(x, 67, z, "air")
    print("Verified the canal bank, planted parade and glass skywalk", flush=True)


def verify_ramps(site):
    """Require a continuous drive for each turn and contact with both mains."""
    def deck(name):
        return dict(columns(solved_payload(site, name, "detail")))

    def drive(deck):
        return {at for at, (_, _, use, _) in deck.items() if use == 0}

    mains = {name: drive(deck(name)) for name in city.MAINS}
    for name in sorted(city.RAMPS):
        ramp = deck(name)
        if any(x >= GRID_ORIGIN[0] + 11 and z >= GRID_ORIGIN[1] + 11 for x, z in ramp):
            raise AssertionError(f"{name} intrudes into the township")
        lane = drive(ramp)
        connected(lane, 1)
        if any(not lane & main for main in mains.values()):
            raise AssertionError(f"{name} does not meet both mains")
    print("Verified four continuous turns between the freeway and avenue", flush=True)


def check(site, snapshot):
    verify_walks(snapshot)
    verify_ramps(site)


# The second solve rechecks the guarded ramp proposals against the entire city.
LAYOUT = city.Layout(grid_origin=GRID_ORIGIN, roads=frozenset(WALK_ROADS | STREETS),
                     solve_timeout=3600, width=WIDTH,
                     carriers=(("skywalk_span", "hall_walk"),), prepare=prepare, registry=registry,
                     check_plan=verify_owners, check=check)


def main(runtime, fixture):
    city.main(runtime, fixture, route=True, grid=True, layout=LAYOUT, capture=capture(), withdraw=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    with fixture_runtime(args.runtime.resolve()) as private:
        main(private, args.fixture.resolve())
