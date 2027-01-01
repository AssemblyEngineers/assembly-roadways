"""Count the live owners of the verified, unscoped sandbox index independently of the CLI."""

from collections import Counter
import json
import re
from struct import Struct

from ae import local, fingerprint

# Engine ChunkFile, AEO1. An until receipt of zero means the record is still live.
RECORD = Struct(">qqqiiqqi")


def live_index(site, verified, names, *, max_chunk_x=5):
    """The verify count includes old records. Diff reads only the current owners."""
    root = site / ".ae-world/ownership"
    if root != root.resolve():
        raise ValueError("Unexpected index path")
    manifest = json.loads((root / "manifest.json").read_bytes())
    files = manifest["files"]
    elements = {value: local(name) for name, value in manifest["elements"].items()}
    roles = {role["id"] for role in manifest["roles"].values()}
    if (manifest["receipt"] != verified["receipt"] or len(files) != verified["files"]
            or set(elements.values()) != set(names) or any(r["scoped"] for r in manifest["roles"].values())):
        raise ValueError("Unexpected ownership index manifest")
    total = 0
    owners = {}
    for path, digest in files.items():
        match = re.fullmatch(r"minecraft/overworld/r\.0\.0/c\.([0-9])\.([0-5])\.own", path)
        if not match or int(match[1]) > max_chunk_x or (root / path).resolve() != root / path:
            raise ValueError("Unexpected ownership chunk path")
        data = (root / path).read_bytes()
        count = int.from_bytes(data[4:8], "big")
        if (fingerprint(data) != digest or data[:4] != b"AEO1" or len(data) != 8 + count * RECORD.size):
            raise ValueError(f"Invalid ownership chunk {path}")
        total += count
        chunk = tuple(map(int, match.groups()))
        for x, y, z, role, element, since, until, others in RECORD.iter_unpack(data[8:]):
            at = x, y, z
            if (others or role not in roles or element not in elements or not since
                    or (x // 16, z // 16) != chunk or not -64 <= y <= 84):
                raise ValueError(f"Unexpected ownership record at {at}")
            if not until:
                if at in owners:
                    raise ValueError(f"Multiple live owners at {at}")
                owners[at] = elements[element]
    if total != verified["records"] or not owners:
        raise ValueError("Wrong ownership record total")
    return owners


def check_index(site, record, names):
    """Require complete drift coverage and the actual index writer of each shared deck write."""
    index, drift = record["index"], record["drift"]
    owners = live_index(site, index, names)
    record["live_index"] = {"records": len(owners), "owners": dict(Counter(owners.values())),
                            "retired": index["records"] - len(owners)}
    if (index["receipt"] != record["receipt"] or drift["verdict"] != "agrees"
            or drift["read"] != len(owners)):
        raise ValueError(f"Missing or drifted ownership index for {record['receipt']}: "
                         f"verify={index}, live={len(owners)}, diff={drift}")
    for vote in record["decisions"]["shared"]:
        x, z = vote["at"]
        at = x, record["decisions"]["height"], z
        vote["indexed_owner"] = owners.get(at)
        if not vote["indexed_owner"] or vote["plan_writer"] and vote["indexed_owner"] != vote["plan_writer"]:
            raise ValueError(f"Wrong indexed owner at {at}")
