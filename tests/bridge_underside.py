"""Inspect finished bridge cells without using the solver's support or ownership records."""


def check_underside(snapshot, deck, *, cover, surface):
    """Check the first block below each paved column, including edges and support tops."""
    if not cover or not surface or cover & surface:
        raise AssertionError("Expected distinct covering and road materials")
    checked = set()
    for x, y, z in deck:
        at = (x, y, z)
        if (x, z) in checked:
            raise AssertionError(f"Repeated deck column at {at}")
        paving = snapshot.at(at)
        if paving["block"] not in surface:
            raise AssertionError(f"Missing road surface at {at}: {paving}")
        below = (x, y - 1, z)
        state = snapshot.at(below)
        if state["block"] not in cover:
            raise AssertionError(f"Exposed road at {at}: found {state} below at {below}")
        checked.add((x, z))
    if not checked:
        raise AssertionError("No bridge columns to check")
    return len(checked)
