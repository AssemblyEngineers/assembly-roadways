"""Check the public 6 by 5 grid on a fresh copy of the installed offline fixture.

Run after fixtureSite with python3 -E -B tests/end_comparison.py RUNTIME FIXTURE.
"""
from hashlib import sha256
import json
from pathlib import Path
import shutil
import sys
import tempfile
from time import monotonic
from zlib import crc32

from ae import local, run, solve_stale, solved_payload
from capture import canonical, planned_cells, save_capture
from fixture import reset_uses
from fixture_java import fixture_runtime
from gate_detail import REVISION
from gate_engine import accept_review
from gate_meetings import connected
from gate_roads import LANES, WALK_TOP
from proof import terrain
from runtime import validate_runtime


MOVED = "east_0_0"
WIDTH, DEPTH = 336, 288
DIRECT = {MOVED, "east_0_1", "south_0_0", "meeting_0_0"}
# Each pair hashes the current 240 payloads by name and the complete ordered plan.
# Since 3002bae3, half-height walks changed all road details and solved payloads.
# Replacing only the bottom slabs with smooth stone recovers the earlier plans.
EXPECTED = {
    "first": ("8d851e6edb3be42427bfb564d5c1768cb779288ff955514dd3f00dd5275d921f",
              "42594cb985982285f08b87e0338fc0e1d2fca9ab0dd9303e8364e32f34cd837c"),
    "move": ("c26e7ebad67a6c0ea3e3e14748665414fb526b9194f2a596aecab47795caaa99",
             "972f75702375edae188f605de08e01d8e6d04bd9c2c0054ef8de6a6fc26e8541"),
}


def road(site, name, points):
    (site / "roads" / (name + ".ae")).write_text(
        f"road {name} {{ line = {points} width = 13 type = std_street }}\n")


def grid(site):
    for row in range(5):
        for col in range(6):
            x, z = 48 + col * 48, 48 + row * 48
            east, south = f"east_{row}_{col}", f"south_{row}_{col}"
            road(site, east, [[x - 28, 65, z], [x + 28, 65, z]])
            road(site, south, [[x, 65, z - 28], [x, 65, z + 28]])
            meeting = f"meeting_{row}_{col}"
            (site / "roads" / (meeting + ".ae")).write_text(
                f"junction {meeting} {{ roads = [{east},{south}] "
                f"at = [{x},65,{z}] type = std_crossing }}\n")


def positions(site, names):
    """Read the accepted question and the actual answer, before the design edit."""
    headers = {}
    for name in names:
        suffix = "solved" if name.startswith("meeting_") else "detail"
        raw = (site / "roads" / "data/solved" / f"{name}.{suffix}").read_bytes()
        assert raw.startswith(b"AEJOBDAT\x01")
        size = int.from_bytes(raw[9:13], "big")
        headers[name] = json.loads(raw[13:13 + size])
    return headers


def causes(headers, changed):
    """Attribute starts once, in order of the subject, raw boxes, named design and extra reads."""
    direct = {MOVED}
    named = set()
    extra = set()
    for name, header in headers.items():
        for kind, boxes, answer in header["peersNear"][1]:
            if kind != "road" or not any(peer[0] == MOVED for peer in answer):
                continue
            # A subject asks with a full leg or a single junction center. The later
            # contact questions cover many individual points on this unbuilt grid.
            if len(boxes) == 1:
                direct.add(name)
            else:
                extra.add(name)
        if any(kind == "road" and peer == MOVED for kind, peer, _ in header.get("peerByName", [None, []])[1]):
            named.add(name)
        for subject, kind, member, _, answer in header.get("peerEnds", [None, []])[1]:
            assert kind == "road" and member == "line"
            assert not answer, (name, subject, answer)
            if subject == MOVED:
                extra.add(name)
    named -= direct
    extra -= direct | named
    for reason, names in (("direct", direct), ("named", named), ("extra", extra)):
        print(reason, len(names), *sorted(names), flush=True)
    # A junction also records the fingerprints of its two named arms. A changed
    # arm can start its own junction even when that junction never read MOVED.
    arms = {
        "meeting_0_2": "east_0_2",
        "meeting_1_2": "east_1_2",
        "meeting_2_0": "south_2_0",
        "meeting_2_1": "south_2_1",
    }
    assert set(arms.values()) <= changed
    assert changed - direct - named - extra == arms.keys()
    assert (len(direct), len(named), len(extra)) == (8, 7, 1)
    print("named arms", len(arms), *sorted(arms), flush=True)


def solve(launcher, site, inputs, phase):
    start = monotonic()
    offers = solve_stale(launcher, site, inputs, timeout=2400)
    print(phase, "starts", len(offers), "seconds", round(monotonic() - start, 3), flush=True)
    for name, offer in offers.items():
        assert not offer["report"]["stops"], (name, offer["report"])
    accept_review(site, offers)

    start = monotonic()
    event = run(launcher, site, "plan", *inputs, timeout=2400)[-1]
    plan = site / event["path"]
    assert not event["findings"], event["findings"]
    assert not json.loads((plan / "manifest.json").read_bytes())["blocking"]
    cells = planned_cells(plan)
    points = {tuple(c["at"]) for c in cells}
    assert len(points) == len(cells)
    lanes = {(c["at"][0], c["at"][2]) for c in cells if c["to"]["block"] in LANES}
    connected(lanes, 1)
    payloads = {}
    for path in (site / "roads" / "data/solved").glob("*.*"):
        name, member = path.name.split(".")
        payload = solved_payload(site, name, member)
        header = None
        if member == "detail":
            assert REVISION == 16
            header = b"AERD\x03\x00\x00\x00\x10"
        elif name.startswith("meeting_") and member == "solved":
            header = b"AERJ\x03\x00\x00\x00\x04"
        if header is not None:
            assert payload[:9] == header
            assert crc32(payload[:-4]) == int.from_bytes(payload[-4:], "big")
        payloads[path.name] = sha256(payload).hexdigest()
    assert len(payloads) == 240
    # Compare plans using the local owner names from the archived grid.
    for cell in cells:
        if cell["owner"]:
            cell["owner"]["element"] = local(cell["owner"]["element"])
        for owner in cell.get("co_owners", ()):
            owner["element"] = local(owner["element"])
    walks = [cell for cell in cells if cell["to"] == WALK_TOP]
    assert len(walks) == {"first": 7596, "move": 7612}[phase]
    assert all(cell["at"][1] == 66 and cell["owner"]["role"] == "roadways:edge" for cell in walks)
    assert {cell["owner"]["element"] for cell in walks} == {name.split(".")[0] for name in payloads}
    digests = sha256(canonical(payloads)).hexdigest(), sha256(canonical(cells)).hexdigest()
    print(phase, "plan", round(monotonic() - start, 3), "cells", len(cells),
          "members", len(payloads), "payloads and plan", *digests, flush=True)
    assert digests == EXPECTED[phase], digests
    return set(offers), {tuple(cell["at"]): cell for cell in cells}, payloads


def measure(launcher, fixture, site):
    shutil.copytree(fixture, site)
    reset_uses(site)
    for name in ("first.ae", "second.ae"):
        (site / "roads" / name).unlink()
    (site / "roads/assembly.ae").write_text(
        'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] '
        f"max = [{WIDTH - 1}, 96, {DEPTH - 1}] }} }}\n")
    terrain.SIZES["junction_grid"] = WIDTH, DEPTH
    reg, snap = save_capture(site, terrain.registry(), terrain.capture("junction_grid"))
    inputs = ["--registry", reg, "--snapshot", snap]
    grid(site)
    initial, before, first = solve(launcher, site, inputs, "first")
    assert len(initial) == 90
    headers = positions(site, initial)
    road(site, MOVED, [[16, 65, 48], [76, 65, 48]])
    changed, after, second = solve(launcher, site, inputs, "move")
    assert DIRECT <= changed and len(changed) == 20, changed
    causes(headers, changed)
    assert first.keys() == second.keys()
    for name, payload in first.items():
        if name.split(".")[0] not in changed:
            assert second[name] == payload, name

    delta = {p for p in before.keys() | after.keys() if before.get(p) != after.get(p)}
    print("delta", len(delta), flush=True)
    assert len(delta) == 82
    settled = solve_stale(launcher, site, inputs, timeout=2400)
    print("repeat starts", len(settled), flush=True)
    assert not settled


if __name__ == "__main__":
    assert __debug__
    runtime, fixture = map(Path, sys.argv[1:])
    validate_runtime(runtime)
    assert (fixture / ".roadways-fixture").is_file()
    with fixture_runtime(runtime) as installed, tempfile.TemporaryDirectory(prefix="roadways-grid-") as tmp:
        measure(installed / "ae", fixture, Path(tmp) / "grid")
