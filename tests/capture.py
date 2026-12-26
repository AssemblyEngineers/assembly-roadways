"""Store canonical captures and replay plan writes in a private snapshot."""

import hashlib
import json
from itertools import groupby

from ae import run


def canonical(value):
    return json.dumps(value, separators=(",", ":"), sort_keys=True, ensure_ascii=False).encode()


def save(directory, value):
    data = canonical(value)
    digest = hashlib.sha256(data).hexdigest()
    directory.mkdir(parents=True, exist_ok=True)
    (directory / (digest + ".json")).write_bytes(data)
    return digest


def save_capture(site, registry, snapshot):
    return save(site / ".ae/registry", registry), save(site / ".ae/snapshots", snapshot)


def flat_ground(site):
    def family(sturdy):
        traits = {"block_entity": False}
        if sturdy:
            traits["sturdy"] = [{"faces": ["down", "up", "north", "south", "west", "east"],
                                 "when": {}}]
        return {"mod": "minecraft", "states": {"default": {}, "properties": {}},
                "traits": traits}

    blocks = ["minecraft:stone", "minecraft:dirt", "minecraft:air"]
    registry = {"game": "1.20.1", "mods": {"minecraft": "1.20.1"},
                "blocks": {name: family(name != "minecraft:air") for name in blocks}}
    palette = [{"block": name, "properties": {}} for name in blocks]
    snapshot = {
        "dimension": "minecraft:overworld", "tick": 0, "min_y": -64, "height": 384,
        "box": {"cx": 0, "cz": 0, "count_x": 1, "count_z": 1},
        "chunks": [{"chunk": [0, 0], "status": "ok", "palette": palette,
                    "runs": [0, 256, 1, 3 * 256, 2, 380 * 256]}],
    }
    return save_capture(site, registry, snapshot)


def planned_cells(plan):
    return [cell for page in sorted((plan / "cells").glob("*.json"))
            for cell in json.loads(page.read_bytes())]


def repack(chunk, values):
    """Assign palette indices in the first-use order of the final y, z, x walk."""
    old = chunk["palette"]
    palette = []
    indices = {}
    runs = []
    for index, group in groupby(values):
        if index not in indices:
            indices[index] = len(palette)
            palette.append(old[index])
        runs.extend((indices[index], sum(1 for _ in group)))
    chunk["palette"] = palette
    chunk["runs"] = runs


def replay(site, snapshot_id, plan):
    """Replay a plan on the exact capture named by its manifest."""
    return replay_with_tick(site, snapshot_id, plan)[0]


def replay_with_tick(site, snapshot_id, plan, ae=None):
    """Return the later capture and the tick at which the simulated transaction finished."""
    directory = site / ".ae/snapshots"
    data = (directory / (snapshot_id + ".json")).read_bytes()
    if hashlib.sha256(data).hexdigest() != snapshot_id:
        raise ValueError("Snapshot digest mismatch")
    snapshot = json.loads(data)
    manifest = json.loads((plan / "manifest.json").read_bytes())
    if manifest["blocking"]:
        raise ValueError("Expected an unblocked plan of this capture")
    if manifest["info"]["snapshot"] != "sha256:" + snapshot_id:
        # The Engine can reuse a plan while retaining its first snapshot for rendering.
        # Only the CLI can establish that the newer capture still gives this plan.
        if ae is None:
            raise ValueError("Expected an unblocked plan of this capture")
        registry = manifest["files"]["registry.json"]
        inputs = ("--registry", registry, "--snapshot", snapshot_id)
        event = run(ae, site, "plan", *inputs)[-1]
        if (event["event"] != "finished" or event["plan_id"] != plan.name
                or site / event["path"] != plan):
            raise ValueError("Expected an unblocked plan of this capture")
        # A finished plan can carry warnings. Its stored blocking flag decides eligibility.
        if json.loads((plan / "manifest.json").read_bytes())["blocking"]:
            raise ValueError("Expected an unblocked plan of this capture")
    chunks = {tuple(chunk["chunk"]): chunk for chunk in snapshot["chunks"]}
    if len(chunks) != len(snapshot["chunks"]):
        raise ValueError("Repeated snapshot chunk")
    changed = {}
    for cell in planned_cells(plan):
        x, y, z = cell["at"]
        key = x // 16, z // 16
        chunk = chunks.get(key)
        layer = y - snapshot["min_y"]
        if chunk is None or chunk["status"] != "ok" or not 0 <= layer < snapshot["height"]:
            raise ValueError(f"Missing captured cell at {cell['at']}")
        if key not in changed:
            runs = chunk["runs"]
            changed[key] = [i for i, count in zip(runs[::2], runs[1::2], strict=True)
                            for _ in range(count)]
            if len(changed[key]) != 256 * snapshot["height"]:
                raise ValueError(f"Wrong snapshot size for chunk {key}")
        values = changed[key]
        offset = layer * 256 + (z % 16) * 16 + x % 16
        palette = chunk["palette"]
        if palette[values[offset]] != cell["from"]:
            raise ValueError(f"Unexpected predecessor at {cell['at']}")
        if cell["kind"] == "confirm":
            continue
        if cell["kind"] == "clear":
            state = {"block": "minecraft:air", "properties": {}}
        elif cell["kind"] == "write":
            state = cell["to"]
        else:
            raise ValueError(f"Unexpected plan cell: {cell}")
        if state not in palette:
            palette.append(state)
        values[offset] = palette.index(state)
    for key, values in changed.items():
        repack(chunks[key], values)
    tick = snapshot["tick"]
    snapshot["tick"] = tick + 1
    return save(directory, snapshot), tick
