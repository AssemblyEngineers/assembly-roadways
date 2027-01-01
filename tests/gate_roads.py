"""Check the road gate against its staged answers and measured block states."""

from ae import fingerprint, solved_payload
from capture import planned_cells
from gate_diff import AIR, HEIGHT, MIN_Y

# The straight examples run east at y=65. Each row lists its center and full width.
EXAMPLES = {"path": (5, 3), "lane": (12, 7), "freeway": (24, 13),
            "ramp": (36, 7), "avenue": (52, 21)}
ASPHALT = "minecraft:gray_concrete"
LINE = "minecraft:white_concrete"
WALK = "minecraft:smooth_stone"
WALK_TOP = {"block": "minecraft:smooth_stone_slab", "properties": {"type": "bottom", "waterlogged": "false"}}
CURB = "minecraft:polished_andesite"
SLAB = "minecraft:polished_andesite_slab"
LANES = {ASPHALT, LINE}
PAINT = LANES | {WALK, CURB}
GROUND = {"minecraft:stone", "minecraft:dirt", "minecraft:grass_block"}


def check_support(capture, x, base, z):
    """Follow the filled or cut column all the way to this fixture's bedrock."""
    if capture.at((x, MIN_Y, z))["block"] != "minecraft:bedrock":
        raise ValueError(f"Missing bedrock at {(x, MIN_Y, z)}")
    for y in range(MIN_Y + 1, base):
        if capture.at((x, y, z))["block"] not in GROUND:
            raise ValueError(f"Missing street ground at {(x, y, z)}")


def check_clearance(capture, x, top, z):
    """The fixture uses the default four clear blocks above the highest occupied cell."""
    for y in range(top + 1, top + 5):
        if capture.at((x, y, z)) != AIR:
            raise ValueError(f"Blocked lane clearance at {(x, y, z)}")


def solve_once(session, capture, name):
    """Validate the whole offer while the accepted files and store are still untouched."""
    from ae import ROAD_MEMBERS, ROAD_STORE, validate_offer

    if name == "grade":
        component, solver = "earthworks", "earthwork"
        design, members = "grade.ae", ("solved",)
        store = ("earthworks", ("grade/ground.aeground",))
    else:
        component, solver = "roadways", "road"
        design = "street.ae" if name == "hill" else "examples.ae"
        members, store = ROAD_MEMBERS, ROAD_STORE
    answer = session.finished("solve", name, "--component", component, "--solver", solver,
                              *session.inputs(capture))["result"]
    if answer["report"]["stops"] != []:
        raise ValueError(f"Solver check stopped {name}")
    moves = validate_offer(session.site, answer, name, members, design, store, guard=(session.ae, session.inputs(capture)))
    contents = {target.relative_to(session.site).as_posix(): stage.read_bytes()
                for stage, target in moves}
    evidence = {"job": answer["job"], "check": "passed",
                "design": answer["edit"]["documentChanges"][0]["designFingerprint"],
                "files": {path: fingerprint(data) for path, data in contents.items()}}
    return evidence, contents, moves, answer


def solve_roads(session, capture, names):
    """Compare staged files directly before publishing the second offer for each element."""
    from ae import publish

    results = {}
    for name in names:
        first, original, _, _ = solve_once(session, capture, name)
        second, repeated, moves, answer = solve_once(session, capture, name)
        if first["job"] == second["job"] or first["design"] != second["design"]:
            raise ValueError(f"Expected two fresh jobs on the same design for {name}")
        if not original or original != repeated:
            raise ValueError(f"Changed staged bytes for {name}")
        publish(session.site, moves, [answer])
        if name != "grade":
            payloads = {member: fingerprint(solved_payload(session.site, name, member))
                        for member in ("detail", "formation", "solved")}
            first["payloads"] = second["payloads"] = payloads
        results[name] = [first, second]
    return results


def verify_examples(capture):
    """Check all columns of the five level roads, including the raised median and walks."""
    counts = {}
    edge = "minecraft:light_gray_concrete"
    for name, (center, width) in EXAMPLES.items():
        marks = 0
        for x in range(105, 132):
            for offset in range(-(width // 2), width // 2 + 1):
                at = (x, 65, center + offset)
                block = capture.at(at)["block"]
                if name == "path":
                    expected = {"minecraft:bricks"}
                elif name == "avenue":
                    expected = {ASPHALT}
                    if abs(offset) >= 9:
                        expected = {WALK}
                    elif abs(offset) <= 1:
                        expected = {"minecraft:green_concrete"}
                    upper = capture.at((x, 66, center + offset))
                    if block == WALK and upper != WALK_TOP:
                        raise ValueError(f"Wrong sidewalk height at {at}")
                    if block not in (ASPHALT, WALK) and upper["block"] != block:
                        raise ValueError(f"Missing raised avenue layer at {at}")
                elif abs(offset) == width // 2:
                    expected = {edge}
                elif name == "freeway" and offset == 0:
                    expected = LANES
                    marks += block == LINE
                else:
                    expected = {ASPHALT}
                if block not in expected:
                    raise ValueError(f"Unexpected {name} surface at {at}")
                check_support(capture, *at)
                raised = name == "avenue" and block != ASPHALT
                check_clearance(capture, x, 65 + raised, center + offset)
        if name == "freeway" and not 0 < marks < 27:
            raise ValueError("The freeway needs a dashed center line")
        counts["std_" + name] = 27 * width
    return counts


def street_columns(capture):
    """Find the street from the live kit blocks. Only the street occupies this part of the box."""
    columns = {}
    for x in range(97):
        for z in range(55):
            layers = [(y, capture.at((x, y, z))) for y in range(61, 70)
                      if capture.at((x, y, z))["block"] in PAINT | {SLAB, WALK_TOP["block"]}]
            if not layers:
                continue
            y, base = layers[0]
            paint = base["block"]
            if paint not in PAINT:
                raise ValueError(f"Missing street base at {(x, y, z)}")
            check_support(capture, x, y, z)
            top = y + int(paint == WALK)
            if paint == WALK and capture.at((x, top, z)) != WALK_TOP:
                raise ValueError(f"Missing sidewalk layer at {(x, top, z)}")
            step = layers[-1][1]["block"] == SLAB
            if step and layers[-1][1]["properties"] != {"type": "bottom", "waterlogged": "false"}:
                raise ValueError(f"Unexpected slab at {(x, top + 1, z)}")
            if [height for height, _ in layers] != list(range(y, top + 1 + step)):
                raise ValueError(f"Broken street column at {(x, y, z)}")
            if paint in LANES:
                check_clearance(capture, x, top + step, z)
            columns[x, z] = (y, paint, step)
    return columns


def check_lanes(columns, start):
    """Walk every side-connected lane and measure the actual tops in half blocks."""
    lanes = {p: (y, slab) for p, (y, paint, slab) in columns.items() if paint in LANES}
    finish = start + 30, 43
    if lanes.get((start, 13), (None,))[0] != 62 or lanes.get(finish, (None,))[0] != 67:
        raise ValueError("Missing or misplaced street endpoint")
    for d in range(-3, 4):
        if (start, 13 + d) not in lanes or (finish[0] + d, 43) not in lanes:
            raise ValueError("Missing lane at the end of the street")
    pending = [(start, 13)]
    reached = set(pending)
    largest = 0
    while pending:
        x, z = pending.pop()
        y, slab = lanes[x, z]
        for neighbor in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
            if neighbor not in lanes:
                continue
            other, other_slab = lanes[neighbor]
            largest = max(largest, abs(2 * (y - other) + slab - other_slab))
            if abs(y - other) > 1 or largest > 2:
                raise ValueError(f"Street step exceeds one block at {(x, z)}")
            if other > y and not slab:
                raise ValueError(f"Missing slab on the low side at {(x, z)}")
            if neighbor not in reached:
                pending.append(neighbor)
                reached.add(neighbor)
    if reached != lanes.keys() or not largest:
        raise ValueError("The lanes do not climb as a single connected surface")
    # A missing interior cell can leave a connected surface. Each row of this bend is solid.
    for z in range(10, 44):
        row = [x for x, depth in lanes if depth == z]
        if len(row) < 7 or max(row) - min(row) + 1 != len(row):
            raise ValueError(f"Gap in the lanes at z={z}")
    return {"lane_columns": len(lanes), "max_step_half_blocks": largest,
            "lane_slabs": sum(slab for _, slab in lanes.values())}


def check_restoration(session, after, columns):
    """Check every height of the old street and its earthwork, including unpainted slopes."""
    initial = session.snapshot(session.result["start"])
    built = session.snapshot(session.result["steps"][0]["after"])
    old = street_columns(built)
    if {(x + 46, z): data for (x, z), data in old.items()} != columns:
        raise ValueError("The moved street differs from the original shape")
    # The two grades are disjoint. The old street ends at x=42 and the new cut
    # starts at x=52. The deepest cut is three blocks below the original ground.
    # The samples start at x=105. Measure the changed columns from the captures.
    vacated = 0
    restored = 0
    for x in range(47):
        for z in range(64):
            changed = 0
            for y in range(MIN_Y, MIN_Y + HEIGHT):
                at = (x, y, z)
                original = initial.at(at)
                if after.at(at) != original:
                    raise ValueError(f"Old ground differs at {at}")
                changed += built.at(at) != original
            vacated += bool(changed)
            restored += changed
    if not restored:
        raise ValueError("No old ground was restored")
    return {"columns": vacated, "cells_checked": 47 * 64 * HEIGHT, "changed_back": restored}


def verify_roads(session, capture):
    """Check the built street and then solve again with the real ownership index."""
    record = session.result["steps"][-1]
    moved = record["step"] == "move"
    columns = street_columns(capture)
    street = check_lanes(columns, 52 if moved else 6)
    street["columns"] = len(columns)
    street["slabs"] = sum(slab for _, _, slab in columns.values())
    street["cut"] = sum(y <= 64 for y, _, _ in columns.values())
    street["fill"] = sum(y > 65 for y, _, _ in columns.values())
    if not street["cut"] or not street["fill"]:
        raise ValueError("The street must have both cut and fill")
    result = {"std_street": street, "examples": verify_examples(capture)}
    if moved:
        result["restored_ground"] = check_restoration(session, capture, columns)

    solves = solve_roads(session, capture, record["solved"])
    # The moved road's formation releases its giving-back claims when the old ground returns.
    # Its host binds that formation, so both payloads can change across the second apply.
    stable = tuple(EXAMPLES) if moved else ("hill", *EXAMPLES)
    for name in stable:
        before = record["solves"][name][1]["payloads"]
        after = solves[name][1]["payloads"]
        for member in ("formation", "solved"):
            if before[member] != after[member]:
                raise ValueError(f"{name} changed its {member} after building")
    plan, directory = session.plan(capture, record["solved"])
    cells = planned_cells(directory)
    if any(c["kind"] != "confirm" or capture.at(c["at"]) != c["from"] for c in cells):
        raise ValueError("The built roads would write again")
    result["settled"] = {"solves": solves, "plan": plan["plan_id"], "writes": 0,
                         "confirms": len(cells), "unchanged": record["solved"]}
    return result
