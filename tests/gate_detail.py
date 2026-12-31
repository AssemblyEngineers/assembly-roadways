"""Read the standing road decisions and guarded cells from the current AERD wire format."""

from dataclasses import dataclass
import re
import struct
from zlib import crc32

# Do not accept a saved road from before the span solve.
REVISION = 16


@dataclass(frozen=True)
class Detail:
    columns: dict
    cells: dict
    claims: dict


class Reader:
    def __init__(self, data):
        if len(data) < 13 or crc32(data[:-4]) != int.from_bytes(data[-4:], "big"):
            raise ValueError("Invalid AERD checksum")
        self.data = data[:-4]
        self.offset = 0

    def take(self, size):
        start = self.offset
        self.offset += size
        if self.offset > len(self.data):
            raise ValueError("Truncated AERD")
        return self.data[start:self.offset]

    def word(self):
        return struct.unpack(">i", self.take(4))[0]

    def count(self, minimum):
        count = self.word()
        if not 0 <= count <= (len(self.data) - self.offset) // minimum:
            raise ValueError("Invalid AERD count")
        return range(count)

    def choice(self, maximum):
        value = self.take(1)[0]
        if value > maximum:
            raise ValueError("Invalid AERD choice")
        return value

    def token(self):
        value = self.take(self.choice(255)).decode("ascii")
        if not re.fullmatch("[a-z0-9_./:-]+", value):
            raise ValueError("Invalid AERD token")
        return value

    def position(self):
        x, z, y = struct.unpack(">iii", self.take(12))
        return x, y, z

    def state(self):
        block = self.token()
        pairs = [(self.token(), self.token()) for _ in self.count(4)]
        if len(pairs) > 64 or list(dict(pairs).items()) != sorted(pairs):
            raise ValueError("Invalid AERD properties")
        return {"block": block, "properties": dict(pairs)}

    def records(self, minimum, read):
        result = {}
        previous = None
        for _ in self.count(minimum):
            at = self.position()
            key = at[0], at[2], at[1]
            if previous is not None and key <= previous:
                raise ValueError("Unordered AERD cells")
            result[at] = read()
            previous = key
        return result

    def detail(self, name):
        if (self.take(5) != b"AERD\x03" or self.word() != REVISION
                or self.token() != "road" or self.token() != name or self.choice(1)):
            raise ValueError(f"Unexpected AERD header for {name}")
        self.take(4 * 32 + 20)
        if self.word() != 4 or self.choice(1):
            raise ValueError("Unexpected clearance or followed line")
        self.take(2 * 32)

        stations = []
        for _ in self.count(18):
            stations.append(self.position())
            self.word()
            if self.choice(3) or self.choice(1):
                raise ValueError("Expected a standing road")
        corners = [self.word() for _ in self.count(4)]
        if len(stations) < 2 or corners != [0, len(stations) - 1] or self.word() != 0:
            raise ValueError("Expected a level, two-point road")

        columns = {}
        strips = {}
        for _ in self.count(21):
            place = self.word(), self.word()
            index, height, use = self.word(), self.word(), self.choice(2)
            strips[place] = index, self.token()
            if (not 0 <= index < len(stations) or stations[index][1] != height
                    or columns and place <= next(reversed(columns))):
                raise ValueError("Invalid AERD column")
            columns[place] = height, use, self.token()
        if not columns or any((x, z) not in columns for x, _, z in stations):
            raise ValueError("Missing AERD columns")
        cells = self.records(27, lambda: (self.choice(2), self.token(), self.state(), self.state()))
        claims = self.records(19, lambda: (self.choice(3), self.state()))
        if any(holding == 2 for holding, _ in claims.values()):
            raise ValueError("Invalid AERD claim")
        has_lanes = any(use == 0 and winner == name for _, use, winner in columns.values())
        slots = []
        for _ in self.count(6):
            slots.append(self.token())
            previous = -1
            for _ in self.count(17):
                station = self.word()
                x, y, z = self.position()
                self.choice(3)
                if (not previous < station < len(stations)
                        or strips.get((x, z)) != (station, slots[-1])
                        or columns[x, z][1] == 0 or columns[x, z][2] != name
                        or cells.get((x, y - 1, z), (None,))[0] != 0
                        or columns[x, z][1] == 2 and not has_lanes
                        or (x, y, z) in cells):
                    raise ValueError("Invalid AERD slot point")
                previous = station
        if slots != sorted(set(slots)):
            raise ValueError("Invalid AERD slot order")
        previous = -1
        ordered = list(columns.values())
        has_drive = any(use == 0 for _, use, _ in ordered)
        for _ in self.count(4):
            index = self.word()
            if (not previous < index < len(ordered) or ordered[index][1:] != (2, name)
                    or not has_drive):
                raise ValueError("Invalid AERD connected walk")
            previous = index
        if self.offset != len(self.data):
            raise ValueError("Trailing AERD data")
        return Detail(columns, cells, claims)
