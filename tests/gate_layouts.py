"""Independent strip maps for the level meeting designs in gate_cases."""

# Each street row gives its radius, the last left walk, the first right walk,
# and the inclusive drive limits. Offsets are measured from z=40.
TAPER = (
    (3, -4, 4, -2, 2),
    (3, -4, 4, -2, 2),
    (4, -4, 4, -2, 2),
    (4, -4, 4, -2, 2),
    (5, -4, 5, -2, 3),
    (5, -5, 5, -3, 3),
    (5, -5, 5, -3, 3),
    (6, -5, 5, -3, 3),
)


def taper():
    west = {}
    for x in range(16, 41):
        radius, left, right, low, high = TAPER[40 - x] if x > 32 else (6, -5, 5, -3, 3)
        for offset in range(-radius, radius + 1):
            use = 2 if offset <= left or offset >= right else int(not low <= offset <= high)
            west[x, 40 + offset] = use
    lane = {(x, z): int(abs(z - 40) == 3) for x in range(40, 65) for z in range(37, 44)}
    return {"west": west, "lane": lane}


def slant():
    """The two diagonals occupy alternating rows of nine and ten, and five and six cells."""
    west, lane = {}, {}
    for x in range(12, 69):
        for z in range(12, 71):
            distance = abs(z - x - 2)
            if 34 <= x + z <= 130 and distance <= 9:
                west[x, z] = int(distance > 5) + int(distance > 6)
            distance = abs(x + z - 78)
            if -42 <= x - z <= 42 and distance <= 5:
                lane[x, z] = int(distance > 3)
    return {"west": west, "lane": lane}


def ramp():
    """The 3:2 branch has two end cells beyond its first and last full diagonal rows."""
    west = {(x, z): int(abs(z - 40) == 6) for x in range(16, 65) for z in range(34, 47)}
    # Offsets -2 and +2 round to (1, -2) and (-1, 2) from the endpoints.
    lane = {(25, 38): 0, (71, 74): 0}
    for x in range(22, 75):
        for z in range(38, 75):
            row = x - 24 + z - 40
            distance = abs(3 * (z - 40) - 2 * (x - 24))
            if 0 <= row <= 80 and distance <= 13:
                lane[x, z] = int(distance >= 10)
    return {"west": west, "lane": lane}


def strips(kind, center, end):
    if kind == "taper":
        return taper()
    if kind == "slant":
        return slant()
    if kind == "ramp":
        return ramp()
    west = {(x, z): int(abs(z - 40) > 3) + int(abs(z - 40) > 4)
            for x in range(16, 65) for z in range(34, 47)}
    lane = {(x, z): int(abs(x - center) == 3)
            for x in range(center - 3, center + 4) for z in range(12, end + 1)}
    return {"west": west, "lane": lane}
