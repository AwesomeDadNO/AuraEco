#!/usr/bin/env python3
"""Converts the 32-bit BMP that macOS `sips` writes into the plain 24-bit BMP NSIS wizard pages need.
usage: bmp24.py IN.bmp OUT.bmp [background hex, default 0B1418]"""
import struct, sys

src, dst = sys.argv[1], sys.argv[2]
bg = bytes.fromhex(sys.argv[3] if len(sys.argv) > 3 else "0B1418")
d = open(src, "rb").read()
offset = struct.unpack_from("<I", d, 10)[0]
w, h = struct.unpack_from("<ii", d, 18)
bpp = struct.unpack_from("<H", d, 28)[0]
assert bpp in (24, 32), bpp
step = bpp // 8
srow = (w * step + 3) & ~3
rows = []
for y in range(abs(h)):
    line = d[offset + y * srow: offset + y * srow + w * step]
    out = bytearray()
    for x in range(w):
        b, g, r = line[x * step: x * step + 3]
        a = line[x * step + 3] if step == 4 else 255
        out += bytes(round((c * a + k * (255 - a)) / 255) for c, k in ((b, bg[2]), (g, bg[1]), (r, bg[0])))
    out += b"\0" * ((-len(out)) % 4)
    rows.append(bytes(out))
if h < 0:
    rows.reverse()  # top-down source: write bottom-up
pixels = b"".join(rows)
header = struct.pack("<2sIHHI", b"BM", 54 + len(pixels), 0, 0, 54)
info = struct.pack("<IiiHHIIiiII", 40, w, abs(h), 1, 24, 0, len(pixels), 2835, 2835, 0, 0)
open(dst, "wb").write(header + info + pixels)
