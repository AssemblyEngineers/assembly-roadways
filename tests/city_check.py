"""Build the shared city on two fresh offline sites and check that it settles."""

import argparse
from collections import Counter
from dataclasses import dataclass
import json
from pathlib import Path
import shutil
import tempfile
from time import monotonic
from typing import Callable

from ae import local, run, solve_stale, solved_payload
from bridge_underside import check_underside
from capture import planned_cells, save_capture
from fixture import write_format, build_snapshot
from fixture_java import fixture_runtime
from gate_diff import AIR, Capture
from gate_engine import accept_offer, accept_review
from gate_junctions import check_arms, check_crosswalk, state
from gate_meetings import check_owner, connected
from gate_roads import ASPHALT, LANES
from junctions import read_junction
from proof import terrain
from roads import columns, handover


DESIGN = Path(__file__).with_name("city")
ROADS = {"market", "cross", "orchard", "artery", "bank_street"}
CARRIERS = {"span", "ridge_bore", "streetlights", "street_span"}
PHASES = (ROADS, CARRIERS, {"works"})
RIVER_CROSSINGS = {"artery", "span", "ridge_bore", "bank_street", "street_span"}


CENTERS = range(14, 115, 20)
GRID = {f"township_{axis}_{number}" for axis in ("x", "z") for number in range(1, 7)}
ROUTE = "east"
FOLLOWER = "east_road"
DIAMOND = "interchange_1"
MAINS = {"west", "north"}
RAMPS = {f"{DIAMOND}_{leg}_{side}" for leg in ("first", "second") for side in ("left", "right")}
JUNCTIONS = {"signals": ("plaza_east", "plaza_north"), "circle": ("circle_east", "circle_north"),
             "crossing": ("school",)}
STREETS = set().union(*JUNCTIONS.values())


@dataclass(frozen=True)
class Layout:
    """Site additions, with the standard township position and no extra roads by default."""
    grid_origin: tuple[int, int] = (0, 128)
    roads: frozenset[str] = frozenset()
    carriers: tuple[tuple[str, str], ...] = ()
    prepare: Callable | None = None
    registry: Callable = terrain.registry
    check_plan: Callable | None = None
    check: Callable | None = None
    solve_timeout: int = 600
    width: int = 480

    @property
    def additions(self):
        return self.roads | {carrier for carrier, _ in self.carriers}


STANDARD = Layout()


def add_grid(site, origin=STANDARD.grid_origin):
    """Translate the level survey without changing its intersections or road widths."""
    dx, dz = origin
    roads = []
    for axis in ("x", "z"):
        for number, center in enumerate(CENTERS, 1):
            kind, width = ("std_lane", 7) if number % 3 else ("std_street", 13)
            ends = [[p + dx, 65, center + dz] if axis == "x" else [center + dx, 65, p + dz]
                    for p in (11, 123)]
            roads.append(f"road township_{axis}_{number} {{\n  line = {ends}\n"
                         f"  type = {kind}\n  width = {width}\n}}\n")
    (site / "roads" / "grid.ae").write_text("\n".join(roads))


def add_mains(site, width=STANDARD.width):
    """Reserve the flat ground east of the township for the standard diamond."""
    bounds = site / "roads/assembly.ae"
    bounds.write_text(bounds.read_text().replace("[191, 95, 127]", f"[{width - 1}, 95, 383]"))
    (site / "roads" / "diamond.ae").write_text(
        "road west { line = [[168, 65, 160], [471, 65, 160]] width = 13 type = std_freeway }\n"
        "road north { line = [[320, 65, 8], [320, 65, 367]] width = 21 type = std_avenue }\n")


def add_diamond(ae, site, inputs, junctions=False, *, layout=STANDARD):
    """The interchange needs current mains before it can offer the four turns."""
    design = site / "roads" / "diamond.ae"
    with design.open("a") as stream:
        stream.write("interchange interchange_1 { roads = [west, north] at = [320, 65, 160] "
                     "type = std_diamond ramp = std_lane width = 7 }\n")
    offer = run(ae, site, "solve", DIAMOND, "--component", "roadways", "--solver",
                "interchange", *inputs)[-1]["result"]
    if [c["kind"] for c in offer["edit"]["documentChanges"]][-1] != "solveGuard":
        raise AssertionError("Missing guarded interchange proposal")
    accept_offer(site, DIAMOND, offer, guard=(ae, inputs))
    verify_diamond(site)
    solve(ae, site, inputs, fresh=False, diamond=True, adding=True, junctions=junctions, layout=layout)


def verify_diamond(site):
    design = (site / "roads" / "diamond.ae").read_text()
    for ramp in sorted(RAMPS):
        head = f"road {ramp} {{"
        if design.count(head) != 1:
            raise AssertionError(f"Expected one ramp {ramp}")
        body = design.split(head)[1].split("}")[0]
        if "follows = interchange_1" not in body or f"move = {ramp.removeprefix(DIAMOND + '_')}" not in body:
            raise AssertionError(f"Wrong turn for {ramp}: {body}")


def check_route_offer(offer, first):
    operations = [change["kind"] for change in offer["edit"]["documentChanges"]]
    expected = ["solvedFile", "solverStore"]
    if first:
        expected.append("designFile")
    expected.extend(["solutionBindings", "solveGuard"])
    if operations != expected:
        raise AssertionError(f"Wrong route proposal: {operations}")
    print("Route", offer["report"]["summary"], flush=True)


def propose_route(ae, site, inputs):
    """Install the new follower before taking the shared solve's dependency snapshot."""
    event = run(ae, site, "solve", ROUTE, "--component", "roadways", "--solver", "route", *inputs)[-1]
    offer = event["result"]
    check_route_offer(offer, first=True)
    accept_offer(site, ROUTE, offer, guard=(ae, inputs))
    verify_route(site)


def verify_route(site):
    design = (site / "roads" / "east.ae").read_text()
    head = "road east_road {"
    if design.count(head) != 1 or design.count("follows = east") != 1:
        raise AssertionError(f"Expected one follower in east.ae: {design}")
    body = design.split(head)[1].split("}")[0]
    if "follows = east" not in map(str.strip, body.splitlines()):
        raise AssertionError(f"Expected one follower in east.ae: {design}")
    payload = solved_payload(site, ROUTE, "solved")
    if not payload.startswith(b"AERP\x02") or payload.count(b"\x04main\x09east_road") != 1:
        raise AssertionError("Expected one saved main proposal for east_road")


def solve(ae, site, inputs, fresh, diamond=False, adding=False, junctions=False, replaying=False,
          *, layout=STANDARD):
    route = diamond and (Path(site) / "roads" / "east.ae").is_file()
    if route and fresh:
        propose_route(ae, site, inputs)
    offers = solve_stale(ae, site, inputs, timeout=layout.solve_timeout)
    order = list(offers)
    print("Solved", order, flush=True)
    # Independent additions can interleave with the standard city's phases.
    extra = set(layout.additions)
    initial = set().union(*PHASES, extra)
    if diamond:
        extra.update(MAINS, RAMPS, {DIAMOND})
    for carrier, road in layout.carriers:
        if carrier in offers and road in offers and order.index(carrier) < order.index(road):
            raise AssertionError(f"Carrier before its road: {order}")
    if (Path(site) / "roads" / "grid.ae").is_file():
        extra.update(GRID)
        initial.update(GRID)
    if route:
        extra.update((ROUTE, FOLLOWER))
        initial.add(FOLLOWER)
        if replaying and [name for name in order if name in (ROUTE, FOLLOWER)] != [ROUTE, FOLLOWER]:
            raise AssertionError(f"Expected route then follower after building: {order}")
        if ROUTE in offers:
            check_route_offer(offers[ROUTE], first=False)
    if junctions:
        extra.update(STREETS, JUNCTIONS)
        initial.update(STREETS, JUNCTIONS)
        for name, streets in JUNCTIONS.items():
            if name in offers and any(road in offers and order.index(road) > order.index(name)
                                      for road in streets):
                raise AssertionError(f"Junction before its streets: {order}")
    city = [name for name in order if name not in extra]
    expected = [name for phase in PHASES for name in city if name in phase]
    if diamond:
        initial.update(MAINS)
        if adding and not RAMPS <= set(order):
            raise AssertionError(f"Missing ramp solves: {order}")
    if city != expected or (fresh and set(order) != initial):
        raise AssertionError(f"Wrong solve order: {order}")
    if offers:
        accept_review(site, offers)
    if route:
        verify_route(site)
        remaining = solve_stale(ae, site, inputs, timeout=layout.solve_timeout)
        if remaining:
            raise AssertionError(f"Still stale: {list(remaining)}")


def plan(ae, site, inputs, removed=()):
    event = run(ae, site, "plan", *inputs)[-1]
    path = site / event["path"]
    if event["event"] != "finished" or json.loads((path / "manifest.json").read_bytes())["blocking"]:
        raise AssertionError(event)
    findings = [(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]]
    print("Findings", findings, flush=True)
    if any(code != "AE5007" or cause != ("sets_no_cells" if name in removed else "nothing_written")
           for name, code, cause in findings):
        raise AssertionError(event)
    return path


def junction(site, name):
    return read_junction(solved_payload(site, name, "solved"), solved_payload(site, name, "formation"))


def verify_junctions(site, cells):
    """Compare the saved decks, paint and fittings with their full plan states."""
    for name, streets in JUNCTIONS.items():
        answer = junction(site, name)
        if name == "crossing":
            check_crosswalk(site, answer, (88, 65, 144), streets[0])
        else:
            center = (88, 65, 216 if name == "signals" else 312)
            check_arms(site, answer, name, center, streets)
        for at, (action, before, target) in answer.cells.items():
            cell = cells[at]
            if action != 0 or answer.claims.get(at) != (0, before) or cell["from"] != state(before):
                raise AssertionError(f"Wrong {name} ground at {at}")
            check_owner(at, cell, name, state(target))
        for road in streets:
            for (x, z), (_, y, _, winner) in columns(solved_payload(site, road, "detail")):
                if (winner == name) != ((x, y, z) in answer.columns):
                    raise AssertionError(f"Wrong {road} handover to {name} at {x, y, z}")


def verify_cells(site, path, diamond=False, junctions=False, *, layout=STANDARD):
    """Check each road's held originals and match its placements to the plan."""
    cells = {}
    counts = Counter()
    for cell in planned_cells(path):
        at = tuple(cell["at"])
        if at in cells:
            raise AssertionError(f"Duplicate plan cell at {at}")
        cells[at] = cell
        if cell["kind"] == "write":
            counts[local(cell["owner"]["element"])] += 1
    print("Writes", counts, flush=True)
    extra = MAINS | RAMPS if diamond else set()
    if (site / "roads" / "grid.ae").is_file():
        extra.update(GRID)
        verify_grid_owners(site, cells)
    if diamond and (site / "roads" / "east.ae").is_file():
        extra.add(FOLLOWER)
    if junctions:
        extra.update(STREETS)
        verify_junctions(site, cells)
    if set(counts) != set().union(*PHASES, layout.additions, extra, JUNCTIONS if junctions else ()):
        raise AssertionError(counts)

    for x in range(36, 68):
        for z in range(57, 72):
            for y, owner in ((64, "street_span"), (65, "bank_street")):
                if local(cells[x, y, z]["owner"]["element"]) != owner:
                    raise AssertionError(f"Wrong owner at {x, y, z}")

    if layout.check_plan:
        layout.check_plan(cells)
    names = ROADS | layout.roads | extra
    history = {name: handover(solved_payload(site, name, "detail")) for name in sorted(names)}
    for name, (placements, claims) in history.items():
        for at, (action, before, after) in placements.items():
            if action != 0:
                continue
            cell = cells[at]
            # The Engine resolves wall connections after the road saves its detail.
            claim = claims.get(at)
            if claim is None and name in extra:
                keepers = [saved[at] for road, (_, saved) in history.items()
                           if road in extra and at in saved]
                if len(keepers) == 1:
                    claim = keepers[0]
            if (claim != (0, before) or cell["kind"] != "write"
                    or local(cell["owner"]["element"]) != name or cell.get("co_owners")
                    or cell["from"] != {"block": before[0], "properties": before[1]}
                    or cell["to"]["block"] != after[0]):
                raise AssertionError(f"Wrong placement or claim for {name} at {at}: "
                                     f"saved {before} -> {after}, claim {claims.get(at)}, plan {cell}")


def verify_grid_owners(site, cells):
    """Check the winning road for every saved deck column, including shared strips."""
    for name in sorted(GRID):
        for (x, z), (_, y, _, writer) in columns(solved_payload(site, name, "detail")):
            cell = cells[x, y, z]
            if (y != 65 or writer not in GRID or cell["kind"] != "write"
                    or local(cell["owner"]["element"]) != writer or cell.get("co_owners")):
                raise AssertionError(f"Wrong deck at {x, y, z} for {name}: {writer}, {cell}")


def verify_crossing(snapshot):
    """Check every lane through the crossing and one row beyond each mouth."""
    # Both streets are 13 blocks wide, with seven drive columns down the middle.
    # The two uninterrupted bands share their center, so every approach connects.
    for x in range(97, 112):
        for z in range(89, 104):
            dx, dz = abs(x - 104), abs(z - 96)
            lane = dx <= 3 or dz <= 3
            if lane:
                surface = snapshot.at((x, 65, z))
                # Center lines pause only where the two drive strips overlap.
                allowed = {ASPHALT} if dx <= 3 and dz <= 3 else LANES
                if surface["block"] not in allowed or surface["properties"]:
                    raise AssertionError(f"Broken crossing lane at {x, 65, z}: {surface}")
            for y in range(66, 96):
                state = snapshot.at((x, y, z))
                if state["block"] in ("minecraft:lantern", "minecraft:dark_oak_fence"):
                    raise AssertionError(f"Extra lamp or post at {x, y, z}")
                if lane and y <= 69 and state != AIR:
                    raise AssertionError(f"Blocked crossing at {x, y, z}: {state}")


def verify_lanes(site, built, names):
    """Read each road's drive columns and check the built surface and headroom."""
    lanes = {}
    for name in sorted(names):
        detail = solved_payload(site, name, "detail")
        drive = {(x, y, z) for (x, z), (_, y, use, _) in columns(detail) if use == 0}
        if not drive:
            raise AssertionError(f"Missing lane for {name}")
        for x, height, z in sorted(drive):
            if height != 65:
                raise AssertionError(f"Wrong {name} lane height at {x, height, z}, expected 65")
            if built.at((x, 65, z))["block"] not in LANES:
                raise AssertionError(f"Broken {name} lane at {x, 65, z}")
            for y in range(66, 70):
                if built.at((x, y, z)) != AIR:
                    raise AssertionError(f"Blocked {name} lane at {x, y, z}")
        lanes[name] = {(x, z) for x, _, z in drive}
    return lanes


def verify_diamond_lanes(site, built):
    verify_lanes(site, built, MAINS | RAMPS)
    print("Verified all four diamond ramps and both mains", flush=True)


def verify_grid(site, built, origin=STANDARD.grid_origin):
    """Require both roads at every crossing and a continuous center line on each road."""
    dx, dz = origin
    lanes = verify_lanes(site, built, GRID)
    crossings = set()
    for i, x in enumerate(CENTERS, 1):
        for j, z in enumerate(CENTERS, 1):
            east = lanes[f"township_x_{j}"]
            south = lanes[f"township_z_{i}"]
            if (x + dx, z + dz) not in east & south:
                raise AssertionError(f"Missing crossing at {x + dx, 65, z + dz}")
            crossings.add((x + dx, z + dz))
    if len(crossings) != 36:
        raise AssertionError(f"Expected 36 crossings, found {len(crossings)}")
    for number, center in enumerate(CENTERS, 1):
        for p in range(11, 124):
            if ((p + dx, center + dz) not in lanes[f"township_x_{number}"]
                    or (center + dx, p + dz) not in lanes[f"township_z_{number}"]):
                raise AssertionError(f"Broken grid center line at station {p} on street {number}")
    print(f"Verified {len(crossings)} crossings", connected(set().union(*lanes.values()), 1), flush=True)


def verify_route_lane(snapshot):
    for z in range(150, 231):
        if snapshot.at((158, 65, z))["block"] not in LANES:
            raise AssertionError(f"Broken eastern lane at {158, 65, z}")
        for y in range(66, 70):
            if snapshot.at((158, y, z)) != AIR:
                raise AssertionError(f"Blocked eastern lane at {158, y, z}")


def verify_built(site, built, diamond=False, junctions=False, *, layout=STANDARD):
    """Inspect the actual replay at the meeting, the river, the bore and the raised lane."""
    data = json.loads((site / ".ae-world/snapshots" / (built + ".json")).read_bytes())
    snapshot = Capture.read(built, data, data["box"])
    verify_crossing(snapshot)
    if (Path(site) / "roads" / "grid.ae").is_file():
        verify_grid(site, snapshot, layout.grid_origin)
    if diamond:
        verify_diamond_lanes(site, snapshot)
        if (site / "roads" / "east.ae").is_file():
            verify_route_lane(snapshot)
    if junctions:
        for name in JUNCTIONS:
            answer = junction(site, name)
            for at, (_, _, target) in answer.cells.items():
                if snapshot.at(at) != state(target):
                    raise AssertionError(f"Wrong built {name} at {at}")
            for (x, y, z), column in answer.columns.items():
                if column.use == 0:
                    for height in range(y + 1, y + 5):
                        if snapshot.at((x, height, z)) != AIR:
                            raise AssertionError(f"Blocked {name} lane at {x, height, z}")
        print("Verified signals, trimmed roundabout and three-bar crossing", flush=True)
    deck = ((x, 65, z) for x in range(36, 68) for z in range(37, 44))
    count = check_underside(snapshot, deck, cover={"minecraft:smooth_stone"},
                            surface=LANES | {"minecraft:light_gray_concrete"})
    print(f"Checked {count} covered deck columns", flush=True)
    for x in range(36, 68):
        for z in (37, 43):
            rail = snapshot.at((x, 66, z))
            if (rail["block"] != "minecraft:stone_brick_wall"
                    or rail["properties"]["east"] != ("low" if x < 67 else "none")
                    or rail["properties"]["west"] != ("low" if x > 36 else "none")):
                raise AssertionError(f"Broken rail at {x, 66, z}: {rail}")
    verify_bridge_street(snapshot)
    for x in range(123, 165):
        for z in range(38, 43):
            for y in range(66, 73):
                if snapshot.at((x, y, z))["block"] != "minecraft:air":
                    raise AssertionError(f"Blocked bore at {x, y, z}")
    for x in (76, 84, 92, 116, 124, 132):
        if snapshot.at((x, 71, 100))["block"] != "minecraft:lantern":
            raise AssertionError(f"Missing lamp at {x, 71, 100}")
    for z in range(96, 115):
        if snapshot.at((158, 66, z))["block"] == "minecraft:air":
            raise AssertionError(f"Missing fill at {158, 66, z}")
    if layout.check:
        layout.check(site, snapshot)


def verify_bridge_street(snapshot):
    """Read the full street, both walks and the rail ends on the built capture."""
    # The street's curb and the bridge lining both use polished andesite.
    for x in range(36, 68):
        for z in range(57, 72):
            if snapshot.at((x, 64, z))["block"] != "minecraft:polished_andesite":
                raise AssertionError(f"Missing underside at {x, 64, z}")
            if snapshot.at((x, 65, z))["block"] not in (
                    LANES | {"minecraft:light_gray_concrete", "minecraft:polished_andesite", "minecraft:smooth_stone"}):
                raise AssertionError(f"Missing deck at {x, 65, z}")
    for x in range(35, 69):
        for z in range(61, 68):
            if snapshot.at((x, 65, z))["block"] not in LANES or snapshot.at((x, 66, z)) != AIR:
                raise AssertionError(f"Blocked drive at {x, 65, z}")
        for z in (60, 68):
            if snapshot.at((x, 65, z))["block"] != "minecraft:polished_andesite":
                raise AssertionError(f"Missing curb at {x, 65, z}")
        for z in (58, 59, 69, 70):
            if snapshot.at((x, 66, z))["block"] != "minecraft:smooth_stone" or snapshot.at((x, 67, z)) != AIR:
                raise AssertionError(f"Blocked sidewalk at {x, 66, z}")
        for z in (57, 71):
            rail = snapshot.at((x, 67, z))
            if x in (35, 68):
                if rail != AIR:
                    raise AssertionError(f"Railing on standing ground at {x, 67, z}")
                continue
            if (rail["block"] != "minecraft:stone_brick_wall"
                    or rail["properties"]["east"] != ("low" if x < 67 else "none")
                    or rail["properties"]["west"] != ("low" if x > 36 else "none")):
                raise AssertionError(f"Broken rail at {x, 67, z}: {rail}")


def start(runtime, fixture, site, capture, diamond=False, junctions=False, route=False, grid=False,
          *, layout=STANDARD):
    shutil.copytree(fixture, site)
    for name in ("first.ae", "second.ae"):
        (site / "roads" / name).unlink()
    optional = shutil.ignore_patterns("*.md", "junctions.ae", "east.ae")
    shutil.copytree(DESIGN, site, dirs_exist_ok=True, ignore=optional)
    write_format(site)
    if grid:
        add_grid(site, layout.grid_origin)
        if not diamond:
            bounds = site / "roads/assembly.ae"
            bounds.write_text(bounds.read_text().replace("[191, 95, 127]", "[191, 95, 255]"))
    if layout.prepare:
        layout.prepare(site)
    registry_id, snapshot = save_capture(site, layout.registry(), capture)
    inputs = ("--registry", registry_id, "--snapshot", snapshot)
    if diamond:
        add_mains(site, layout.width)
        if route:
            shutil.copyfile(DESIGN / "roads" / "east.ae", site / "roads" / "east.ae")
        if junctions:
            shutil.copyfile(DESIGN / "roads" / "junctions.ae", site / "roads" / "junctions.ae")
        solve(runtime / "ae", site, inputs, fresh=True, diamond=True, junctions=junctions, layout=layout)
        add_diamond(runtime / "ae", site, inputs, junctions, layout=layout)
    else:
        solve(runtime / "ae", site, inputs, fresh=True, layout=layout)
    path = plan(runtime / "ae", site, inputs)
    verify_cells(site, path, diamond, junctions, layout=layout)
    return inputs, path


def files(directory):
    return {file.relative_to(directory): file.read_bytes() for file in sorted(directory.rglob("*"))
            if file.is_file()}


def compare_solutions(first, second):
    """Compare the complete solved files and their world binding table across fresh builds."""
    a, b = files(first / "roads/data/solved"), files(second / "roads/data/solved")
    changed = sorted(name for name in a.keys() | b.keys() if a.get(name) != b.get(name))
    if changed:
        raise AssertionError(f"Different solved files: {changed}")
    bindings = ".ae-world/bindings/roads.json"
    if (first / bindings).read_bytes() != (second / bindings).read_bytes():
        raise AssertionError("Different solution bindings")
    print(f"Matched {len(a)} solved files and their bindings", flush=True)


def settle(ae, site, inputs, removed=(), diamond=False, junctions=False, *, layout=STANDARD):
    if diamond:
        solve(ae, site, inputs, fresh=False, diamond=True, junctions=junctions, replaying=not removed,
              layout=layout)
        verify_diamond(site)
    else:
        solve(ae, site, inputs, fresh=False)
    settled = plan(ae, site, inputs, removed)
    writes = [cell for cell in planned_cells(settled) if cell["kind"] != "confirm"]
    if writes:
        raise AssertionError(f"{len(writes)} remaining writes, first {writes[0]}")


def replay(runtime, site, inputs, path, diamond=False, junctions=False, *, layout=STANDARD):
    ae = runtime / "ae"
    built, receipt = build_snapshot(runtime, site, inputs[-1], path)
    verify_built(site, built, diamond, junctions, layout=layout)
    check = run(ae, site, "check", receipt, "--snapshot", built)[-1]
    if check["verdict"] != "landed":
        raise AssertionError(check)
    drift = run(ae, site, "index", "diff", "--snapshot", built)[-1]
    if drift["verdict"] != "agrees":
        raise AssertionError(drift)
    print("Receipt landed and ownership agrees", flush=True)
    route = diamond and (site / "roads" / "east.ae").is_file()
    prior = solved_payload(site, ROUTE, "solved") if route else None
    settle(ae, site, (*inputs[:-1], built), diamond=diamond, junctions=junctions, layout=layout)
    if route and solved_payload(site, ROUTE, "solved") != prior:
        raise AssertionError("The route changed after replay")
    return built


def take_out(runtime, site, inputs, built, diamond=False, junctions=False):
    """Remove both river crossings, keeping the earthwork's fit through removal."""
    design = site / "roads" / "river.ae"
    design.write_text(design.read_text().replace("{\n  carries", "{\n  remove = yes\n  carries")
                      .replace("road artery {", "road artery {\n  remove = yes")
                      .replace("road bank_street {", "road bank_street {\n  remove = yes"))
    ae = runtime / "ae"
    current = (*inputs[:-1], built)
    solve(ae, site, current, fresh=False, diamond=diamond, junctions=junctions)
    removed, receipt = build_snapshot(runtime, site, built, plan(ae, site, current))
    check = run(ae, site, "check", receipt, "--snapshot", removed)[-1]
    if check["verdict"] != "landed":
        raise AssertionError(check)
    settle(ae, site, (*inputs[:-1], removed), RIVER_CROSSINGS, diamond, junctions)

    before, after = [json.loads((site / ".ae-world/snapshots" / (name + ".json")).read_bytes())
                     for name in (inputs[-1], removed)]
    original = Capture.read(inputs[-1], before, before["box"])
    restored = Capture.read(removed, after, before["box"])
    # Include the approaches and the footings below the bed and outside the deck.
    for x in range(12, 90):
        for z in (*range(36, 45), *range(56, 73)):
            for y in range(50, 68):
                at = (x, y, z)
                if restored.at(at) != original.at(at):
                    raise AssertionError(f"River crossing changed at {at}: {restored.at(at)}")
    print("Restored the river crossing", flush=True)
    return removed


def withdraw_junctions(runtime, site, inputs, built):
    """Return the three junction footprints to the streets and the original ground."""
    footprints = {name: set(junction(site, name).cells) for name in JUNCTIONS}
    design = site / "roads" / "junctions.ae"
    design.write_text(design.read_text().replace("{ roads =", "{ remove = yes roads ="))
    ae = runtime / "ae"
    current = (*inputs[:-1], built)
    solve(ae, site, current, fresh=False, diamond=True, junctions=True)
    empty = RIVER_CROSSINGS | JUNCTIONS.keys()
    removed, receipt = build_snapshot(runtime, site, built, plan(ae, site, current, empty))
    check = run(ae, site, "check", receipt, "--snapshot", removed)[-1]
    if check["verdict"] != "landed":
        raise AssertionError(check)
    settle(ae, site, (*inputs[:-1], removed), empty, diamond=True, junctions=True)

    before, after = [json.loads((site / ".ae-world/snapshots" / (name + ".json")).read_bytes())
                     for name in (inputs[-1], removed)]
    original = Capture.read(inputs[-1], before, before["box"])
    restored = Capture.read(removed, after, before["box"])
    for name, streets in JUNCTIONS.items():
        answer = junction(site, name)
        if answer.center or answer.columns or answer.fittings:
            raise AssertionError(f"Still standing: {name}")
        street_cells = {}
        for road in streets:
            placements, _ = handover(solved_payload(site, road, "detail"))
            street_cells.update({at: state(target) for at, (action, _, target) in placements.items()
                                 if action == 0})
        for at in footprints[name] | street_cells.keys():
            if restored.at(at) != street_cells.get(at, original.at(at)):
                raise AssertionError(f"Changed {name} footprint at {at}: {restored.at(at)}")
    print("Restored the plain streets and junction ground", flush=True)


def main(runtime, fixture, diamond=False, junctions=False, route=False, grid=False, *,
         layout=STANDARD, capture=None, withdraw=True):
    begin = monotonic()
    junctions = junctions or route
    diamond = diamond or junctions
    if grid and junctions and layout.grid_origin == STANDARD.grid_origin:
        raise ValueError("The township overlaps the school crossing and plaza. Run --grid separately.")
    if capture is None:
        capture = terrain.capture("city", None if diamond else (192, 256 if grid else 128))
    with tempfile.TemporaryDirectory(prefix="roadways-city-") as folder:
        root = Path(folder).resolve()
        first, second = root / "first", root / "second"
        inputs, path = start(runtime, fixture, first, capture, diamond, junctions, route, grid, layout=layout)
        _, other = start(runtime, fixture, second, capture, diamond, junctions, route, grid, layout=layout)
        if diamond or grid:
            if path.name != other.name or files(path) != files(other):
                raise AssertionError("Different fresh plans")
            print(f"Matched plan {path.name}", flush=True)
        compare_solutions(first, second)
        built = replay(runtime, first, inputs, path, diamond, junctions, layout=layout)
        if withdraw:
            removed = take_out(runtime, first, inputs, built, diamond, junctions)
            if junctions:
                withdraw_junctions(runtime, first, inputs, removed)
    print(f"City settled with no writes in {monotonic() - begin:.1f}s", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    parser.add_argument("--diamond", action="store_true", help="include the four-turn interchange")
    parser.add_argument("--grid", action="store_true", help="include the 36 township crossings")
    parser.add_argument("--junctions", action="store_true", help="include the diamond and three junctions")
    parser.add_argument("--route", action="store_true", help="include the diamond, junctions and eastern route")
    args = parser.parse_args()
    if args.grid and (args.route or args.junctions):
        parser.error("Run --grid separately from --junctions and --route because their streets overlap.")
    with fixture_runtime(args.runtime.resolve()) as private:
        main(private, args.fixture.resolve(), args.diamond, args.junctions, args.route, args.grid)
