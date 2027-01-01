"""Plan every distinct ground with the pinned components and no design elements."""

from pathlib import Path
import shutil
import sys
import tempfile

from ae import plan
from capture import planned_cells, save_capture
from fixture import copy_headers, reset_uses
from fixture_java import fixture_runtime
from proof import terrain, real


def empty_plan(ae, fixture, name, snapshot):
    with tempfile.TemporaryDirectory(prefix="roadways-proof-") as directory:
        site = Path(directory)
        copy_headers(fixture, site)
        reset_uses(site)
        shutil.copyfile(fixture / "world.lock", site / "world.lock")
        for subdir in ("components", "libraries"):
            shutil.copytree(fixture / ".ae-world" / subdir, site / ".ae-world" / subdir)
        low, high = terrain.bounds(snapshot)
        (site / "roads/assembly.ae").write_text(
            'assembly roads {\n'
            '  dimension = "minecraft:overworld"\n'
            f'  bounds = {{ min = {list(low)} max = {list(high)} }}\n'
            '}\n', encoding="utf-8")
        registry_id, snapshot_id = save_capture(site, terrain.registry(), snapshot)
        result = plan(ae, site, ["--registry", registry_id, "--snapshot", snapshot_id])
        if planned_cells(result):
            raise AssertionError(f"{name} planned cells on empty ground")
        print(f"{name} {snapshot_id} passed with no findings or cells", flush=True)


def main(runtime, fixture):
    for name in sorted({case.ground for case in terrain.CASES.values()}):
        snapshot = terrain.capture(name) if name in terrain.SIZES else real.capture(name)
        if snapshot is not None:
            empty_plan(runtime / "ae", fixture, name, snapshot)


if __name__ == "__main__":
    runtime, fixture = (Path(arg).resolve() for arg in sys.argv[1:])
    with fixture_runtime(runtime) as private:
        main(private, fixture)
