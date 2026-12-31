"""Read the AERP 1 examples and compare every field to the published values."""

from hashlib import sha256
from io import BytesIO
from struct import unpack
from zlib import crc32


def check_plan(directory, kind, owner, digest, pattern, road_type, inputs, lines, history, revision=1):
    fixture = "route-editable" if revision == 2 else kind
    payload = bytes.fromhex((directory / f"{fixture}.plan.hex").read_text(encoding="ascii"))
    if len(payload) < 4 or crc32(payload[:-4]) != unpack(">I", payload[-4:])[0]:
        raise AssertionError(f"Bad CRC in {kind} plan")
    data = BytesIO(payload[:-4])

    def expect(value):
        actual = data.read(len(value))
        if actual != value:
            raise AssertionError(f"{kind} at byte {data.tell() - len(actual)}: {actual} != {value}")

    def integer(value):
        actual, = unpack(">i", data.read(4))
        if actual != value:
            raise AssertionError(f"{kind} at byte {data.tell() - 4}: {actual} != {value}")

    def name(value):
        expect(bytes([len(value)]))
        expect(value.encode("ascii"))

    def reference(value, byte):
        name(value)
        expect(bytes([byte]) * 32)

    expect(b"AERP\x01")
    integer(revision)
    name(kind)
    reference(owner, digest)
    settings = bytes.fromhex("00000000 0000000000000006 0000000000000008 00000004")
    expect(sha256(settings).digest())
    expect(settings)
    expect(b"\x01" if pattern else b"\x00")
    if pattern:
        reference(*pattern)
    reference(*road_type)
    integer(len(inputs))
    for entry in inputs:
        reference(*entry)

    integer(len(lines))
    for key, corners, radii in lines:
        name(key)
        integer(7)
        name(road_type[0])
        integer(len(corners))
        for x, y, z in corners:
            integer(x)
            integer(z)
            integer(y)
        integer(len(radii))
        for radius in radii:
            integer(radius)

    integer(len(history))
    for key, road in history:
        name(key)
        name(road)
    if data.read(1):
        raise AssertionError(f"Trailing bytes in {kind} plan")


def check_plans(directory):
    check_plan(
        directory, "interchange", "valley", 1, ("std_half_diamond", 2), ("std_ramp", 3),
        [("route_3", 4), ("mill_road", 5)],
        [
            ("first_left", [
                (0, 74, 240), (0, 74, 168), (16, 74, 152),
                (152, 64, 16), (168, 64, 0), (240, 64, 0),
            ], [24, 0, 0, 24]),
            ("first_right", [
                (-240, 64, 0), (-168, 64, 0), (-152, 64, 16),
                (-16, 74, 152), (0, 74, 168), (0, 74, 240),
            ], [24, 0, 0, 24]),
        ],
        [
            ("first_left", "valley_first_left"), ("first_right", "valley_1_right"),
            ("second_right", "valley_second_right"), ("first_right", "orchard_exit"),
        ],
    )
    for revision in (1, 2):
        check_plan(
            directory, "route", "ridge", 6, None, ("std_lane", 7), [],
            [("main", [(-64, 64, -80), (0, 64, -80), (0, 70, 0), (72, 70, 0)], [16, 16])],
            [("main", "ridge_road")], revision,
        )
    print("All AERP 1 plan fixtures match their published fields and checksums.")
