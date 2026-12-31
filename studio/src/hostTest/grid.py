"""Use the offline proof ground for the Studio survey without changing fixtureSite."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "tests"))
from capture import flat_snapshot, save
from proof import terrain
from ae import solved_payload
from roads import columns


def grid(folder):
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "site.ae").write_text(
        'site town { language = 1 uses = ["earthworks", "urban_infrastructure", "roadways"] '
        'dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [127, 120, 127] } }\n')
    save(folder / ".ae/snapshots", terrain.capture("grid"))


def drawing(folder):
    """Keep the installed registry and extend the flat fixture to four chunks per side."""
    folder.mkdir(parents=True, exist_ok=True)
    site = Path("fixture/site.ae").read_text()
    assert "[15, 8, 15]" in site
    (folder / "site.ae").write_text(site.replace("[15, 8, 15]", "[63, 8, 63]"))
    save(folder / ".ae/snapshots", flat_snapshot(4))


def verify(site):
    """Independently read each solved road's votes at the 36 shared centers."""
    lanes = {}
    for axis in "xz":
        for number in range(1, 7):
            name = f"township_{axis}_{number}"
            votes = columns(solved_payload(site, name, "detail"))
            lanes[axis, number] = {place for place, (_, y, use, _) in votes if y == 65 and use == 0}
    for i, x in enumerate(range(14, 115, 20), 1):
        for j, z in enumerate(range(14, 115, 20), 1):
            if (x, z) not in lanes["x", j] & lanes["z", i]:
                raise AssertionError(f"Missing joined road votes at {x}, 65, {z}")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "verify":
        verify(Path(sys.argv[2]))
    elif len(sys.argv) == 3 and sys.argv[1] == "drawing":
        drawing(Path(sys.argv[2]))
    else:
        grid(Path(sys.argv[1]))
