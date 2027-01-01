"""Check ownership during a lost apply answer in a private offline road history.

Run from the repository root with an installed pinned runtime and a fresh fixtureSite.

    python3 -B tests/interrupted_apply.py "$AE_RUNTIME" build/fixture
"""

import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile

from ae import run, validate_offer
from capture import planned_cells, replay_with_tick
from fixture_java import fixture_runtime, java_environment
from gate_diff import expected_writes
from histories import Road, Site, check_diff, compare, surface
from runtime import ROOT, validate_runtime


def receipt(site, plan, tick, *resume):
    """Prepare a real transaction or finish the previously prepared one."""
    command = [site.runtime / "jdk/bin/java", "--class-path", str(site.runtime / "lib/*"),
               ROOT / "tests/InterruptedApply.java", site.site, plan.name, str(tick), *resume]
    result = subprocess.run(command, env=java_environment(), capture_output=True, text=True, timeout=120)
    if result.returncode:
        raise AssertionError(result.stderr)
    return result.stdout.strip()


def survey(site, road, answer):
    """Inspect a staged marker solve without adding a marker to the road plan."""
    position = list(road.start)
    probe = site.site / "roads" / "probe.ae"
    probe.write_text(f"fixture_marker probe {{ points = [[2, 65, 2], {position}] }}\n")
    try:
        result = run(site.ae, site.site, "solve", "probe", "--component", "roadways_fixture",
                     "--solver", "survey", *site.inputs)[-1]["result"]
        (staged, _), = validate_offer(site.site, result, "probe", "survey", guard=(site.ae, site.inputs))
        data = staged.read_bytes()
    finally:
        probe.unlink()

    if not data.startswith(b"AEJOBDAT\1"):
        raise AssertionError("Invalid survey header")
    end = 13 + struct.unpack_from(">I", data, 9)[0]
    context = json.loads(data[13:end])
    expected = b"\x01\x00" + (road.name.encode("ascii") if answer else b"")
    if context["builders"] != [[position, answer]] or data[end:] != expected:
        raise AssertionError((context["builders"], data[end:]))
    if answer is False and context["builders"][0][1] is not False:
        raise AssertionError("Expected explicit unjudged evidence")
    print(f"Survey at {position} returned {answer}", flush=True)


def deck(road):
    """The two straight, one-wide paths each replace four grass blocks with bricks."""
    x, y, z = road.start
    return {(step, y, z): {"block": "minecraft:bricks", "properties": {}}
            for step in range(x, road.end[0] + 1)}


def exercise(runtime, fixture, folder):
    site = Site(runtime, fixture, folder / "site", 32)
    design = site.site / "world.ae"
    design.write_text(design.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
    west = Road("west", (12, 64, 12), (15, 64, 12), 1, "std_path")
    east = Road("east", (20, 64, 12), (23, 64, 12), 1, "std_path")
    site.edit(west)
    site.build()
    check_diff(site.original, site.world, deck(west))
    survey(site, west, ["west", False])

    site.edit(east)
    if not site.solve():
        raise AssertionError("The new path gave no solve")
    plan = site.plan()
    before = site.world
    if expected_writes(before, plan) != deck(east):
        raise AssertionError("Unexpected writes in the interrupted plan")
    index = site.site / ".ae-world/ownership/manifest.json"
    previous = index.read_bytes()
    pending = receipt(site, plan, before.tick)
    snapshot, tick = replay_with_tick(site.site, before.id, plan, site.ae)
    site.world = site.read(snapshot)
    check_diff(before, site.world, deck(east))
    survey(site, west, False)
    survey(site, east, False)
    if index.read_bytes() != previous:
        raise AssertionError("The index changed before settlement")

    if receipt(site, plan, tick, pending) != pending or index.read_bytes() == previous:
        raise AssertionError("The interrupted apply did not settle")
    for args, expected in ((("check", pending), "landed"), (("index", "diff"), "agrees")):
        event = run(site.ae, site.site, *args, "--snapshot", snapshot)[-1]
        if event["verdict"] != expected:
            raise AssertionError(event)
    survey(site, west, ["west", False])
    survey(site, east, ["east", False])
    # The interrupted path bypassed Site.build, so advance its independent withdrawal oracle.
    site.prior = surface(site.active.values())
    site.solve()
    if site.solve():
        raise AssertionError("The settled repeat still has work")
    for cell in planned_cells(site.plan()):
        if cell["kind"] != "confirm" or site.world.at(cell["at"]) != cell["from"]:
            raise AssertionError(f"Unexpected repeat cell {cell}")

    for road in (east, west):
        before = site.world
        site.edit(road, remove=True)
        site.build()
        check_diff(before, site.world, {at: site.original.at(at) for at in deck(road)})
    compare(site.original, site.world)
    print("Settled the interrupted apply and restored the original capture", flush=True)


if __name__ == "__main__":
    runtime, fixture = map(Path, sys.argv[1:])
    validate_runtime(runtime)
    with fixture_runtime(runtime) as private, tempfile.TemporaryDirectory() as folder:
        exercise(private, fixture, Path(folder).resolve())
