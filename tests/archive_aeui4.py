"""Reproduce the small built AEUI 4 fixture using a separately installed old worker."""

import json
from pathlib import Path
import subprocess
import sys

REVISION = "4a1b594c50ad20bc9c273be2881e6cf8166a50cd"
LEGACY_ENGINE = "f8a2aaee2e65e1613f35838e6cf8bea31e39b045"
LEGACY_PACK = "6e8ff446edd5e4865a86b431d252c118888e618480ece42beeefbd1a28fc579d"
LEGACY_FILES = (
    "data/solved/lake_walk.detail", "data/solved/lake_walk.formation", "data/solved/lake_walk.solved",
    "data/stores/roadways/ground.aer", "data/stores/roadways/ground.aeground",
    "index/manifest.json", "index/minecraft/overworld/r.0.0/c.0.0.own",
    "receipts/r-000000000001/request.json", "receipts/r-000000000001/receipt.json",
)


def archive(runtime, fixture, output):
    # Run the archived worker through its own checkout's 0.5 harness.
    source = fixture.parents[1]
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=source, text=True).strip()
    if revision != REVISION:
        raise ValueError(f"Expected the original Roadways checkout at {REVISION}")
    sys.path.insert(0, str(source / "tests"))
    from capture import planned_cells
    from fixture_java import fixture_runtime
    from roads import Roads, put
    from runtime import sha, validate_runtime

    pack = validate_runtime(runtime, {"revision": LEGACY_ENGINE, "vanillaSha256": LEGACY_PACK})
    lock = json.loads((fixture / "ae.lock").read_bytes())
    for name, digest in lock["components"].items():
        jar = fixture / ".ae/components" / (digest[7:] + ".jar")
        if digest != "sha256:" + sha(jar):
            raise ValueError(f"Changed component {name}")
    if lock["components"]["vanilla_1_20_1"] != "sha256:" + sha(pack):
        raise ValueError("Different vanilla pack")
    library = fixture / ".ae/libraries" / lock["libraries"]["roadways"][7:]
    kit = sha(library / "data/kits/plain.aekit")

    Roads.fixture = fixture
    with fixture_runtime(runtime) as Roads.runtime:
        case = Roads()
        case.setUp()
        try:
            original = case.capture()
            for y, half in ((65, "lower"), (66, "upper")):
                put(original, (14, y, 12), "tall_grass", half=half)
            case.save(original)
            case.road([[12, 64, 12], [15, 64, 12]], 1, "std_path", name="lake_walk")
            case.solve("lake_walk")
            plan = case.plan()
            writes = [cell for cell in planned_cells(plan) if cell["kind"] != "confirm"]
            if len(writes) != 6:
                raise ValueError("Expected four path blocks and two plant clears")
            case.build(plan)
            case.solve("lake_walk")
            case.settled(["lake_walk"])
            detail, _, host, _, _ = case.payloads("lake_walk")
            if not detail.startswith(b"AERD\x02\0\0\0\x06") or not host.startswith(b"AEUI\x04"):
                raise ValueError("Expected the old road detail and host")
            proof = {"revision": REVISION, "engine": LEGACY_ENGINE, "lock": lock, "kit": kit,
                     "built": case.snapshot}
            output.mkdir(parents=True)
            for relative in LEGACY_FILES:
                data = (case.site / relative).read_bytes()
                if b"/Users/" in data or b"/tmp/" in data or b"file://" in data:
                    raise ValueError(f"Unexpected local path in {relative}")
                text = data.hex()
                lines = [text[i:i + 64] for i in range(0, len(text), 64)]
                (output / (Path(relative).name + ".hex")).write_text("\n".join(lines) + "\n")
            (output / "provenance.json").write_text(json.dumps(proof, indent=2) + "\n")
        finally:
            case.doCleanups()


if __name__ == "__main__":
    archive(*(Path(arg).resolve() for arg in sys.argv[1:]))
