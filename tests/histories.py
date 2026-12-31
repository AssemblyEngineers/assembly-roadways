"""Compare small built histories with a fresh build and the original ground.

Build fixtureSite with the pinned runtime, then run from the repository root.

    ROAD_JAVA_HOST=warm python3 -B tests/histories.py "$AE_RUNTIME" build/fixture --workers 4

The default range is 0 through 299. Replay one failure with --seed N --count 1.
Each seed owns two private copies of the fixture and reports its exact edits on failure.
"""

from argparse import ArgumentParser
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, replace
import json
from pathlib import Path
from random import Random
import shutil
import tempfile
from time import monotonic

from ae import run, solve_stale, solved_payload
from capture import planned_cells, save_capture
from fixture import MARKER, build_snapshot
from fixture_java import fixture_runtime
from gate_diff import Capture, expected_writes
from gate_engine import accept_review
from proof import terrain
from roads import handover
from runtime import ROOT, sha


@dataclass(frozen=True)
class Road:
    name: str
    start: tuple
    end: tuple
    width: int
    kind: str = "std_lane"
    kit: str = "plain"

    def design(self, remove=False):
        line = [] if remove else [list(self.start), list(self.end)]
        withdrawal = " remove = yes" if remove else ""
        return (f'road {self.name} {{ line = {line} width = {self.width} '
                f'type = {self.kind} kit = "kits/{self.kit}.aekit"{withdrawal} }}\n')


def history(seed):
    """Return one road per step. Each edit changes a single design file."""
    rng = Random(seed)
    if seed % 5 == 0:
        z = rng.randint(17, 20)
        x = rng.randint(9, 12)
        start, end = rng.randint(2, 5), rng.randint(26, 29)
        street = Road("west", (start, 65, z), (end, 65, z), 13, "std_street")
        approach = rng.randint(2, 5)
        lane = Road("lane", (x, 65, approach), (x, 65, z), 7)
        moved = replace(lane, start=(x + 6, 65, approach), end=(x + 6, 65, z))
        return rotate([street, lane, moved], 32, rng.randrange(4))

    start, end = rng.randint(1, 3), rng.randint(12, 14)
    z, height = rng.randint(6, 9), rng.choice((64, 65))
    width = rng.choice((5, 7, 9))
    kit = rng.choice(("plain", "brick"))
    road = Road("lane", (start, height, z), (end, height, z), width, kit=kit)
    edits = ["move", *rng.sample(("paint", "width", "height", "type"), 2)]
    rng.shuffle(edits)
    steps = [road]
    for edit in edits:
        if edit == "move":
            z = rng.choice([n for n in range(6, 10) if n != z])
        elif edit == "height":
            height = 65 if height == 64 else 64
        elif edit == "width":
            width = rng.choice([n for n in (5, 7, 9) if n != width])
        elif edit == "paint":
            kit = "plain" if kit == "brick" else "brick"
        else:
            road = replace(road, kind="std_path")
        road = replace(road, start=(start, height, z), end=(end, height, z),
                       width=width, kit=kit)
        steps.append(road)
    # Rotate the whole history, keeping each movement perpendicular to its road.
    return rotate(steps, 16, rng.randrange(4))


def rotate(steps, size, turns):
    def turn(point):
        x, y, z = point
        return size - 1 - z, y, x

    for _ in range(turns):
        steps = [replace(road, start=turn(road.start), end=turn(road.end)) for road in steps]
    return steps


def strip(road, distance, station):
    """Return the strip priority, allowed paint and whether it has a second layer."""
    # Lane drives interrupt street markings. The street keeps shared edges.
    if road.kind == "std_street":
        if distance >= 5:
            return 4, ("smooth_stone",), True
        if distance == 4:
            return 2, ("polished_andesite",), False
        paint = "white_concrete" if distance == 0 and station % 6 < 3 else "gray_concrete"
        return 1, (paint,), False
    if road.kind == "std_path":
        paint = "bricks" if road.kit == "plain" else "oak_planks"
        return 4, (paint,), False
    if road.kind != "std_lane":
        raise ValueError(f"Unexpected road type {road.kind}")
    if distance == road.width // 2:
        return 3, ("light_gray_concrete",), False
    paint = "gray_concrete" if road.kit == "plain" else "stone_bricks"
    return 0, (paint,), False


def surface(roads):
    """Rasterize the straight designs without reading solved files, plans or receipts."""
    columns = {}
    for road in roads:
        x, y, z = road.start
        end_x, end_y, end_z = road.end
        if y != end_y or (x == end_x) == (z == end_z):
            raise ValueError(f"Expected a flat, axis-aligned road {road}")
        along_x = x != end_x
        start, end = (x, end_x) if along_x else (z, end_z)
        first, last = sorted((start, end))
        half = road.width // 2
        for station in range(first, last + 1):
            for offset in range(-half, half + 1):
                place = (station, y, z + offset) if along_x else (x + offset, y, station)
                candidate = strip(road, abs(offset), abs(station - start))
                if place not in columns or candidate[0] < columns[place][0]:
                    columns[place] = candidate

    cells = {}
    for (x, y, z), (_, blocks, raised) in columns.items():
        allowed = {"minecraft:" + block for block in blocks}
        cells[x, y, z] = allowed
        if raised:
            cells[x, y + 1, z] = allowed
    return cells


def check_design(original, after, writes, prior, current, covered=()):
    """Track previously paved grass as dirt only while a deck still covers it."""
    previous = prior.keys() | set(covered)
    for at in writes:
        if at not in previous and at not in current:
            raise AssertionError(f"Write outside both footprints at {at}")
    held = set()
    for at in previous - current.keys():
        x, y, z = at
        expected = original.at(at)
        if (x, y + 1, z) in current and expected["block"] == "minecraft:grass_block":
            held.add(at)
            expected = {"block": "minecraft:dirt", "properties": {}}
        if after.at(at) != expected:
            raise AssertionError(f"Unrestored cell at {at}: expected {expected}, got {after.at(at)}")
    for at, allowed in current.items():
        state = after.at(at)
        if state["block"] not in allowed or state["properties"]:
            raise AssertionError(f"Wrong deck at {at}: expected {sorted(allowed)}, got {state}")
    return held


def compare(expected, actual):
    """Compare every decoded state, including untouched layers and margin chunks."""
    if expected.chunks.keys() != actual.chunks.keys():
        raise AssertionError("Capture extent changed")
    for (cx, cz), cells in expected.chunks.items():
        observed = actual.chunks[cx, cz]
        if cells == observed:
            continue
        for offset, (want, got) in enumerate(zip(cells, observed, strict=True)):
            if want != got:
                y, local = divmod(offset, 256)
                z, x = divmod(local, 16)
                at = (16 * cx + x, y + terrain.MIN_Y, 16 * cz + z)
                raise AssertionError(f"At {at}, expected {want}, got {got}")
        raise AssertionError(f"Different chunk lengths at {(cx, cz)}")


def compare_fresh(original, fresh, built, covered):
    """Account for each proven covered original, preserving exact equality everywhere else."""
    dirt = {"block": "minecraft:dirt", "properties": {}}
    expected = {}
    for at in sorted(covered):
        x, y, z = at
        above = x, y + 1, z
        grass = original.at(at)
        if (grass["block"] != "minecraft:grass_block" or fresh.at(at) != grass
                or built.at(at) != dirt or fresh.at(above) != built.at(above)
                or built.at(above) == original.at(above)):
            raise AssertionError(f"Invalid covered original at {at}")
        expected[at] = dirt
    check_diff(fresh, built, expected)
    if expected:
        print(f"Fresh comparison: {len(expected)} covered grass originals, "
              f"first {min(expected)}, last {max(expected)}", flush=True)


def check_diff(before, after, writes):
    """Apply the expected states to a copy, independent of the replay's palette."""
    chunks = {key: cells.copy() for key, cells in before.chunks.items()}
    for (x, y, z), state in writes.items():
        offset = (y - terrain.MIN_Y) * 256 + (z % 16) * 16 + x % 16
        chunks[x // 16, z // 16][offset] = state
    compare(Capture("expected", before.tick, chunks), after)


class Site:
    def __init__(self, runtime, fixture, site, size):
        saved = ("receipts", "index", ".ae/index", "data/solved", "data/stores")
        if (not (fixture / MARKER).is_file()
                or any(path.is_file() for name in saved for path in (fixture / name).rglob("*"))):
            raise ValueError("Expected a fresh fixtureSite")
        self.runtime = runtime
        self.ae = runtime / "ae"
        self.site = site
        self.removed = set()
        self.active = {}
        self.prior = {}
        self.covered = set()
        shutil.copytree(fixture, site)
        for name in ("first.ae", "second.ae"):
            (site / name).unlink()
        (site / "site.ae").write_text(
            'site roads { language = 1 uses = ["earthworks", "urban_infrastructure", "roadways"] '
            'dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] '
            f'max = [{size - 1}, 96, {size - 1}] }} }}\n')
        kits = site / "data/kits"
        kits.mkdir(parents=True)
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        (kits / "plain.aekit").write_text(plain)
        brick = plain.replace("kit plain", "kit brick")
        brick = brick.replace("minecraft:gray_concrete", "minecraft:stone_bricks")
        (kits / "brick.aekit").write_text(brick.replace("minecraft:bricks", "minecraft:oak_planks"))
        ground = terrain.capture("level", (size, size))
        self.box = ground["box"]
        self.registry, snapshot = save_capture(site, terrain.registry(), ground)
        self.world = self.read(snapshot)
        self.original = self.world

    def read(self, identifier):
        path = self.site / ".ae/snapshots" / (identifier + ".json")
        if sha(path) != identifier:
            raise ValueError("Changed snapshot")
        return Capture.read(identifier, json.loads(path.read_bytes()), self.box)

    @property
    def inputs(self):
        return ("--registry", self.registry, "--snapshot", self.world.id)

    def edit(self, road, remove=False):
        path = self.site / (road.name + ".ae")
        built = path.exists()
        path.write_text(road.design(remove))
        if remove:
            self.removed.add(road.name)
            del self.active[road.name]
        else:
            self.active[road.name] = road
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        cause = "stale" if built else "absent"
        if event.get("reason") != "needs_solve" or not any(
                (f["name"], f["code"], f["cause"]) == (road.name, "AE3005", cause)
                for f in event["findings"]):
            raise AssertionError(event)

    def plan(self):
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        if event["event"] != "finished":
            raise AssertionError(event)
        for finding in event["findings"]:
            # A settled withdrawal has no cells left to set.
            cause = "sets_no_cells" if finding["name"] in self.removed else "nothing_written"
            if (finding["code"], finding["cause"]) != ("AE5007", cause):
                raise AssertionError(event)
        path = self.site / event["path"]
        if json.loads((path / "manifest.json").read_bytes())["blocking"]:
            raise AssertionError(event)
        return path

    def solve(self):
        review = solve_stale(self.ae, self.site, self.inputs)
        if review:
            accept_review(self.site, review)
        return list(review)

    def build(self):
        if not self.solve():
            raise AssertionError("Changed design gave no jobs")
        plan = self.plan()
        writes = expected_writes(self.world, plan)
        snapshot, receipt = build_snapshot(self.runtime, self.site, self.world.id, plan)
        check = run(self.ae, self.site, "check", receipt, "--snapshot", snapshot)[-1]
        if check["verdict"] != "landed":
            raise AssertionError(check)
        later = self.read(snapshot)
        check_diff(self.world, later, writes)
        current = surface(self.active.values())
        self.covered = check_design(self.original, later, writes, self.prior, current, self.covered)
        if self.covered:
            claims = [handover(solved_payload(self.site, name, "detail"))[1] for name in self.active]
            for at in self.covered:
                ground = self.original.at(at)
                if [held[at] for held in claims if at in held] != [(1, (ground["block"], ground["properties"]))]:
                    raise AssertionError(f"Missing covered grass original at {at}")
        self.prior = current
        self.world = later

        # Accept any new ground records after replay, then require a clean repeat.
        self.solve()
        repeat = self.solve()
        if repeat:
            raise AssertionError(f"Still stale after settling {repeat}")
        for cell in planned_cells(self.plan()):
            if cell["kind"] != "confirm" or self.world.at(cell["at"]) != cell["from"]:
                raise AssertionError(f"Repeat would change {cell}")


def exercise(runtime, fixture, seed):
    steps = history(seed)
    designs = {road.name: road for road in steps}
    sequence = []
    try:
        with tempfile.TemporaryDirectory(prefix="roadways-history-") as folder:
            root = Path(folder).resolve()
            size = 32 if len(designs) > 1 else 16
            built = Site(runtime, fixture, root / "built", size)
            original = built.world
            for road in steps:
                sequence.append(road.design().strip())
                built.edit(road)
                built.build()

            sequence.append("Fresh build")
            fresh = Site(runtime, fixture, root / "fresh", size)
            if fresh.world.id != original.id or fresh.registry != built.registry:
                raise AssertionError("Fresh build used a different capture")
            for road in designs.values():
                fresh.edit(road)
            fresh.build()
            compare_fresh(original, fresh.world, built.world, built.covered)

            for name in reversed(designs):
                design = designs[name].design(remove=True)
                sequence.append(design.strip())
                built.edit(designs[name], remove=True)
                built.build()
            compare(original, built.world)
    except Exception as failure:
        raise AssertionError(f"Seed {seed}\n" + "\n".join(sequence)) from failure


def run_seed(runtime, fixture, seed):
    start = monotonic()
    exercise(runtime, fixture, seed)
    print(f"Seed {seed} passed in {monotonic() - start:.2f}s", flush=True)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    parser.add_argument("--seed", type=int, default=0)
    parser.add_argument("--count", type=int, default=300)
    parser.add_argument("--workers", type=int, default=1)
    args = parser.parse_args()
    if args.seed < 0 or not 1 <= args.count <= 300:
        parser.error("Use a nonnegative seed and a count from 1 to 300")
    if not 1 <= args.workers <= 4:
        parser.error("Use 1 to 4 workers")
    seeds = range(args.seed, args.seed + args.count)
    with fixture_runtime(args.runtime) as runtime, ThreadPoolExecutor(args.workers) as pool:
        jobs = [pool.submit(run_seed, runtime, args.fixture, seed) for seed in seeds]
        try:
            for job in as_completed(jobs):
                job.result()
        finally:
            for job in jobs:
                job.cancel()


if __name__ == "__main__":
    main()
