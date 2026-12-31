"""Prepare the two checked mains for a guarded Studio comparison on a small flat site."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "tests"))

from ae import ROAD_MEMBERS, ROAD_STORE, accept, run
from capture import save
from proof import terrain


def prepare(ae, site, workflow=False):
    registry, = (site / ".ae/registry").glob("*.json")
    snapshots = site / ".ae/snapshots"
    for snapshot in snapshots.glob("*.json"):
        snapshot.unlink()
    capture = terrain.capture("freeway")
    capture["box"].update(count_x=22, count_z=22)
    capture["chunks"] = [terrain.chunk(x, z, lambda *_: (64, None))
                         for z in range(-1, 21) for x in range(-1, 21)]
    inputs = ("--registry", registry.stem, "--snapshot", save(snapshots, capture))
    (site / "site.ae").write_text(
        'site town { language = 1 uses = ["earthworks", "urban_infrastructure", "roadways"] '
        'dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [319, 120, 319] } }\n')
    west = "width = 13 type = std_freeway" if workflow else "width = 7 type = std_lane"
    north = "width = 21 type = std_avenue" if workflow else "width = 7 type = std_lane"
    (site / "roads.ae").write_text(
        f"road west {{ line = [[8, 65, 160], [311, 65, 160]] {west} }}\n"
        f"road north {{ line = [[160, 65, 8], [160, 65, 311]] {north} }}\n")
    for name in ("west", "north"):
        event = run(ae, site, "solve", name, "--component", "roadways", "--solver", "road", *inputs)[-1]
        accept(site, event["result"], name, ROAD_MEMBERS, design="roads.ae", store=ROAD_STORE, guard=(ae, inputs))
    if workflow:
        return
    (site / "valley.ae").write_text(
        "interchange valley { roads = [west, north] at = [160, 65, 160] "
        "type = std_diamond ramp = std_lane width = 3 }\n")


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3:] == ["workflow"])
