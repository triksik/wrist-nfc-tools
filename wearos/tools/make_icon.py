#!/usr/bin/env python3
"""Generate launcher icons (stdlib only, no PIL needed).

Draws the NFC arcs motif — a dot with radiating arcs, teal on near-black —
at 512x512 with a tiny software rasterizer and downsamples to each mipmap
density. Run by build.sh when icons are missing, so the repo needs no
binary files. Same approach as Pocket Arcade's make_icon.py.
"""
import math
import os
import struct
import zlib

S = 512


def write_png(path, size, pixels):
    raw = b""
    for y in range(size):
        raw += b"\x00" + pixels[y * size * 4:(y + 1) * size * 4]

    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(png)


def render():
    bg = (10, 14, 18, 255)        # near-black, slightly blue
    teal = (45, 212, 191, 255)    # NFC arcs
    white = (240, 248, 250, 255)  # centre dot
    cx, cy = 170, 256             # arcs radiate right from here
    arcs = [(95, 34), (165, 34), (235, 34)]  # (radius, stroke width)

    px = bytearray(S * S * 4)
    for y in range(S):
        for x in range(S):
            # rounded-square background
            r = 110
            dx = max(8 + r - x, x - (S - 8 - r), 0)
            dy = max(8 + r - y, y - (S - 8 - r), 0)
            color = bg if dx * dx + dy * dy <= r * r else (0, 0, 0, 0)

            dist = math.hypot(x - cx, y - cy)
            if dist <= 34:
                color = white
            elif x > cx - 10:
                # arcs only on the right side, like the NFC symbol
                angle = abs(math.degrees(math.atan2(y - cy, x - cx)))
                if angle <= 55:
                    for radius, width in arcs:
                        if abs(dist - radius) <= width / 2:
                            color = teal
                            break
            i = (y * S + x) * 4
            px[i:i + 4] = bytes(color)
    return px


def downsample(px, size):
    out = bytearray(size * size * 4)
    step = S / size
    for y in range(size):
        for x in range(size):
            sx0, sy0 = int(x * step), int(y * step)
            sx1, sy1 = max(sx0 + 1, int((x + 1) * step)), max(sy0 + 1, int((y + 1) * step))
            acc = [0, 0, 0, 0]
            n = 0
            for sy in range(sy0, min(sy1, S)):
                for sx in range(sx0, min(sx1, S)):
                    i = (sy * S + sx) * 4
                    for ch in range(4):
                        acc[ch] += px[i + ch]
                    n += 1
            o = (y * size + x) * 4
            for ch in range(4):
                out[o + ch] = acc[ch] // n
    return bytes(out)


def main():
    base = os.path.join(os.path.dirname(__file__), "..",
                        "app", "src", "main", "res")
    sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    px = render()
    for name, size in sizes.items():
        folder = os.path.join(base, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        write_png(os.path.join(folder, "ic_launcher.png"), size,
                  downsample(px, size))
        print("icon", name, size)


if __name__ == "__main__":
    main()
