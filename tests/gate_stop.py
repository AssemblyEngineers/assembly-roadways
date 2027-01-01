"""Prove both roads refuse the three-block conflict before any offer or apply."""

import re
import shutil

from ae import local, fingerprint, run
from gate_diff import compare


def outputs(site):
    """Include both the published artifacts and the Engine's private transaction files."""
    return {path.relative_to(site): fingerprint(path.read_bytes())
            for directory in ("roads/data/solved", "roads/data/stores", ".ae-world/bindings",
                              ".ae-world/plans", ".ae-world/history/entries", ".ae-world/ownership")
            for path in (site / directory).rglob("*") if path.is_file()}


def height_stop(event, name):
    expected = [(name, "AE8026", "stopped")]
    findings = [(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]]
    answer = event["result"]
    if (event["event"] != "refused" or findings != expected or answer["outcome"] != "stopped"
            or answer["refused"] is not None or answer["edit"] is not None or answer["files"] != []
            or not re.fullmatch("[0-9a-f]{64}", answer["job"])):
        raise ValueError(f"Expected a stopped solve with no offer for {name}")
    report = answer["report"]
    if len(report["stops"]) != 1:
        raise ValueError(f"Expected one height stop for {name}")
    stop = report["stops"][0]
    x, y, z = stop["box"]["min"]
    if (stop["subject"] != {"element": "roads." + name, "member": "line"}
            or stop["box"]["max"] != [x, y, z] or not (37 <= x <= 43 and 37 <= z <= 43)
            or y != (65 if name == "west" else 68)):
        raise ValueError(f"Wrong height stop location for {name}")
    expected = (f"Roads west and east are 3 blocks apart at ({x}, {y}, {z}). "
                "Raise west or lower east by 2 blocks to join. "
                "To pass over, raise east or lower west by 2 blocks.")
    if report["summary"] != expected or stop["reason"] != expected:
        raise ValueError(f"Wrong height advice for {name}")
    return {"job": answer["job"], "finding": findings[0], "stop": stop}


def verify_height_stop(session, before):
    for name, source in session.case.stop_designs.items():
        shutil.copyfile(source, session.site / "roads" / name)
    original = outputs(session.site)
    answers = {}
    for name in ("west", "east"):
        event = run(session.ae, session.site, "solve", name, "--component", "roadways",
                    "--solver", "road", *session.inputs(before), expect=1)[-1]
        answers[name] = height_stop(event, name)
        if outputs(session.site) != original:
            raise ValueError(f"Changed output after stopped solve for {name}")
    after = session.capture()
    comparison = compare(before, after, {})
    if comparison["differences"]:
        raise ValueError("The stopped solve changed the world")
    return {"solves": answers, "before": before.id, "after": after.id,
            "unchanged_outputs": True, "comparison": comparison}
