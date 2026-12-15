"""Compact SANDBOX-style 8-bit ripple-carry adder with flags C,Z,S,V.

Dense repeating bit tiles (pitch 18, height 15) using bridges/getters,
one shared carry bus, running-OR zero detector and compact text readouts.

Layout (bit 0 on the left ... bit 7 on the right):
  - each tile: A/B label + empty power pad, XOR/AND half/full adder
  - result bit: text readout under each tile
  - flags on the right: C, Z, S, V
"""

from __future__ import annotations

import sys
import time
from pathlib import Path

from casim import Sim

ROOT = Path(__file__).resolve().parent.parent
MAP_PATH = ROOT / "data" / "maps" / "8-bit_adder.logicmap"

SIZE = 512
LAYERS = 5
W = 18
TOP = 3

# direction char helper
DIR_CH = "urdl"


def tok(name, d=None, state=False):
    s = "t" if state else "f"
    if d is None:
        return f"{name}_{s}{'u' if False else ''}" if False else name
    return f"{name}_{s}{DIR_CH[d]}"


def build():
    tokens = {}  # (layer, x, y) -> token
    texts = []   # (x, y, true, false)

    def put(x, y, t):
        key = (0, x, y)
        if key in tokens:
            raise RuntimeError(f"collision at {(x, y)}: {tokens[key]} vs {t}")
        tokens[key] = t

    def arrow(x, y, d):  # d: 0u 1r 2d 3l
        put(x, y, tok("arrow", d))

    def bridge(x, y, d):
        put(x, y, tok("bridge", d))

    def getter(x, y, d):
        put(x, y, tok("getter", d))

    def gate(name, x, y, d=1):
        put(x, y, tok(name, d))

    # ---------------------------------------------------------------- tile paths
    def add_common_left(tx, ty, tile_idx):
        """Common input branches, P/G placement for a tile (half or full).
        Local coords; ty = TOP offset already."""
        gx = tx
        gy = ty
        # A right branch -> P left neighbor (6,3)
        for lx, ly, d in [(4, 0, 2), (4, 1, 1), (5, 1, 2), (5, 2, 1), (6, 2, 2), (6, 3, 1)]:
            arrow(gx + lx, gy + ly, d)
        # A down branch -> G left neighbor (10,5)
        for lx, ly, kind, d in [
            (3, 1, "a", 2), (3, 2, "a", 2), (3, 3, "a", 2), (3, 4, "a", 2),
            (3, 5, "b", 2), (3, 7, "a", 2), (3, 8, "a", 1), (4, 8, "a", 1),
            (5, 8, "a", 1), (6, 8, "b", 1), (8, 8, "a", 1), (9, 8, "a", 1),
            (10, 8, "a", 0), (10, 7, "a", 0), (10, 6, "a", 0), (10, 5, "a", 1),
        ]:
            (arrow if kind == "a" else bridge)(gx + lx, gy + ly, d)
        # B left branch -> P right neighbor (8,3)
        for lx, ly, d in [(11, 0, 2), (11, 1, 3), (10, 1, 2), (10, 2, 3),
                          (9, 2, 2), (9, 3, 3), (8, 3, 3)]:
            arrow(gx + lx, gy + ly, d)
        # B down branch -> G right neighbor (12,5)
        for lx, ly, d in [(12, 1, 2), (12, 2, 2), (12, 3, 2), (12, 4, 2), (12, 5, 3)]:
            arrow(gx + lx, gy + ly, d)
        # P and G
        gate("xor", gx + 7, gy + 3, 2)   # P
        gate("and", gx + 11, gy + 5, 2)  # G
        # pads are empty at local (3,0) and (12,0)
        # labels / readout text
        texts.append((gx + 0, gy + 0, f"A{tile_idx}", f"A{tile_idx}"))
        texts.append((gx + 14, gy + 0, f"B{tile_idx}", f"B{tile_idx}"))

    def add_full_tile(ti):
        tx = ti * W
        ty = TOP
        add_common_left(tx, ty, ti)
        # P -> S p wire
        arrow(tx + 7, ty + 4, 2)
        arrow(tx + 7, ty + 5, 2)
        # S gate + sum column
        gate("xor", tx + 7, ty + 6, 2)
        for ly in range(7, 12):
            arrow(tx + 7, ty + ly, 2)
        # p tap to T
        getter(tx + 6, ty + 4, 3)              # reads (7,4), lands (5,4)
        gate("and", tx + 5, ty + 4, 2)         # T
        # T output -> bridge over carry bus -> route to C
        bridge(tx + 5, ty + 5, 2)              # skips (5,6)
        arrow(tx + 5, ty + 7, 1)
        bridge(tx + 6, ty + 7, 2)              # skips (6,8) A-path
        bridge(tx + 6, ty + 9, 1)              # skips (7,9) sum column
        arrow(tx + 8, ty + 9, 1)
        arrow(tx + 9, ty + 9, 2)
        arrow(tx + 9, ty + 10, 1)
        # carry bus row 6 local x0..6
        for lx in range(0, 7):
            arrow(tx + lx, ty + 6, 1)
        # cin tap to T: getter at (4,5) up reads (4,6), lands (4,4)
        getter(tx + 4, ty + 5, 0)
        arrow(tx + 4, ty + 4, 1)
        # G -> C
        arrow(tx + 11, ty + 6, 2)
        arrow(tx + 11, ty + 7, 2)
        arrow(tx + 11, ty + 8, 2)
        arrow(tx + 11, ty + 9, 3)
        arrow(tx + 10, ty + 9, 2)
        # C gate
        gate("or", tx + 10, ty + 10, 1)
        # carry out path -> next tile (0,6) / flags for ti=7
        for lx in range(11, 16):
            arrow(tx + lx, ty + 10, 1)
        arrow(tx + 16, ty + 10, 0)
        for ly in (9, 8, 7):
            arrow(tx + 16, ty + ly, 0)
        arrow(tx + 16, ty + 6, 1)
        arrow(tx + 17, ty + 6, 1)  # target next tile (0,6) or C flag text
        # sum tap for Z chain
        getter(tx + 8, ty + 11, 1)  # reads (7,11), lands (9,11)
        arrow(tx + 9, ty + 11, 2)
        arrow(tx + 9, ty + 12, 2)
        arrow(tx + 9, ty + 13, 1)
        arrow(tx + 10, ty + 13, 1)
        arrow(tx + 11, ty + 13, 1)
        arrow(tx + 12, ty + 13, 2)  # into OR_i from above
        # running OR gate and row-14 chain
        for lx in range(0, 12):
            arrow(tx + lx, ty + 14, 1)
        gate("or", tx + 12, ty + 14, 1)
        for lx in range(13, 18):
            arrow(tx + lx, ty + 14, 1)
        # readout
        texts.append((tx + 7, ty + 12, "1", "0"))

    def add_half_tile(ti=0):
        tx = 0
        ty = TOP
        add_common_left(tx, ty, ti)
        # P output straight down to readout (sum = P)
        for ly in range(4, 12):
            arrow(tx + 7, ty + ly, 2)
        # G output carry c1 along row6 to next tile (0,6)
        for lx in range(11, 18):
            arrow(tx + lx, ty + 6, 1)
        # sum tap for Z chain -> row14 and into tile1 OR_1
        getter(tx + 8, ty + 11, 1)
        arrow(tx + 9, ty + 11, 2)
        arrow(tx + 9, ty + 12, 2)
        arrow(tx + 9, ty + 13, 2)
        for lx in range(9, 18):
            arrow(tx + lx, ty + 14, 1)
        texts.append((tx + 7, ty + 12, "1", "0"))

    # ---------------------------------------------------------------- tiles
    add_half_tile(0)
    for ti in range(1, 8):
        add_full_tile(ti)

    # ---------------------------------------------------------------- flags area (right of tile 7)
    # tile7 x = 7*18 = 126; local x17 = 143; flags start x=144
    # C flag text is target of tile7 carry wire (143, TOP+6)
    texts.append((144, TOP + 6, "C=1", "C=0"))
    # S flag text is target of tile7 row11 wire (add wire in tile7 local x11..17, y11)
    tx7 = 7 * W
    for lx in range(11, 18):
        arrow(tx7 + lx, TOP + 11, 1)
    # add second getter in tile7 to transfer s7 from local (9,11) to (11,11)
    getter(tx7 + 10, TOP + 11, 1)  # reads (9,11) lands (11,11)
    texts.append((144, TOP + 11, "S=1", "S=0"))

    # V = c7 XOR c8
    gate("xor", 150, TOP + 10, 1)
    texts.append((151, TOP + 10, "V=1", "V=0"))
    # c8 tap from tile7 carry cell global (143, TOP+6)
    getter(143, TOP + 7, 2)  # reads (143, TOP+6), lands (143, TOP+8)
    for x, y, d in [(143, TOP + 8, 2), (143, TOP + 9, 1)]:
        arrow(x, y, d)
    for x in range(144, 149):
        arrow(x, TOP + 9, 1)
    arrow(149, TOP + 9, 2)
    arrow(149, TOP + 10, 1)  # into V_GATE from left

    # c7 tap from tile6 carry wire cell global (125, TOP+6)
    getter(125, TOP + 7, 2)  # reads (125, TOP+6), lands (125, TOP+8)
    for y in range(TOP + 8, TOP + 12):
        arrow(125, y, 2)  # down to row TOP+12 (cell 125,TOP+12 is row wire start)
    # row TOP+12 right: tile7 has readout text at x=133 and s-tap arrow at x=135
    for x in range(125, 132):
        arrow(x, TOP + 12, 1)  # 125..131 right
    # 131 arrow above targets 132 (bridge)
    bridge(132, TOP + 12, 1)  # skips 133 text
    bridge(134, TOP + 12, 1)  # skips 135 s-tap
    for x in range(136, 150):
        arrow(x, TOP + 12, 1)
    arrow(150, TOP + 12, 0)
    arrow(150, TOP + 11, 0)  # into V_GATE from below

    # Z = NOT(acc7)
    gate("not", 150, TOP + 14, 1)
    for x in range(144, 150):
        arrow(x, TOP + 14, 1)  # continue tile7 row14 chain into Z_NOT
    texts.append((151, TOP + 14, "Z=1", "Z=0"))

    # flags header
    texts.append((144, TOP + 2, "FLAGS:", "FLAGS:"))
    # title / help
    texts.append((0, 0,
                  "8-BIT ADDER (compact, bit0=left ... bit7=right): place POWER on the empty pad right of an A/B label to set bit=1.",
                  "8-BIT ADDER (compact, bit0=left ... bit7=right): place POWER on the empty pad right of an A/B label to set bit=1."))
    texts.append((0, 1,
                  "Result bits 1/0 are below each tile. Flags: C=carry, Z=zero, S=sign(bit7), V=signed overflow.",
                  "Result bits 1/0 are below each tile. Flags: C=carry, Z=zero, S=sign(bit7), V=signed overflow."))

    # build sim
    sim = Sim(SIZE, LAYERS)
    for (l, x, y), t in tokens.items():
        sim.set(l, x, y, t)
    for (x, y, tr, fa) in texts:
        # verify no token collision at text cell
        if (0, x, y) in tokens:
            raise RuntimeError(f"text collides with block at {(x, y)}: {tokens[(0, x, y)]}")
        t = f"text_ff|{tr.replace(' ', '_')}|{fa.replace(' ', '_')}"
        sim.set(0, x, y, t)
    sim.build()
    return sim, tokens, texts


# ---------------------------------------------------------------- test helpers
ROW_Y = {i: 0 for i in range(8)}


def pad_cell(bit, which):
    X = bit * W
    return (0, X + (3 if which == "A" else 12), TOP + 0)


def read(sim):
    res = 0
    for i in range(8):
        x = i * W + 7
        y = TOP + 12
        bit = int(sim.signal(0, x, y))
        res |= bit << i
    fc = int(sim.signal(0, 144, TOP + 6))
    fz = int(sim.signal(0, 151, TOP + 14))
    fs = int(sim.signal(0, 144, TOP + 11))
    fv = int(sim.signal(0, 151, TOP + 10))
    return res, fc, fz, fs, fv


def expected(a, b):
    s = a + b
    r = s & 0xFF
    return r, 1 if s > 255 else 0, 1 if r == 0 else 0, (r >> 7) & 1, 1 if ((~(a ^ b) & (a ^ r) & 0x80) != 0) else 0


def set_inputs(sim, a, b):
    for i in range(8):
        for which, val in (("A", (a >> i) & 1), ("B", (b >> i) & 1)):
            l, x, y = pad_cell(i, which)
            sim.set(l, x, y, "power" if val else "0")
    sim.build()


def settle(sim, max_ticks=1500):
    import numpy as np
    stable = 0
    for t in range(1, max_ticks + 1):
        prev = sim.state.copy()
        sim.step(1)
        if np.array_equal(prev, sim.state):
            stable += 1
            if stable >= 2:
                return t
        else:
            stable = 0
    return max_ticks


def run_tests(sim):
    ticks = settle(sim)
    got = read(sim)
    print("init 0+0:", got, "expected", expected(0, 0), "settle", ticks)
    assert got == expected(0, 0)
    tests = [(0, 0), (1, 1), (0xFF, 0), (0, 0xFF), (0xFF, 1), (0x80, 0x80),
             (0x7F, 1), (0x7F, 0x7F), (0x80, 0xFF), (0xA5, 0x5A),
             (0x55, 0xAA), (0x12, 0x34), (0xFE, 0x02), (0x81, 0x81),
             (0xFF, 0xFF), (0x01, 0x80), (0x7F, 0x80), (0x00, 0x80),
             (0x80, 0x00), (0x0F, 0x01), (0xF0, 0x10)]
    maxset = 0
    for k, (a, b) in enumerate(tests):
        set_inputs(sim, a, b)
        t = settle(sim)
        maxset = max(maxset, t)
        got = read(sim)
        exp = expected(a, b)
        print(f"test {k:2d}: {a:02X}+{b:02X} -> {got[0]:02X} C={got[1]} Z={got[2]} S={got[3]} V={got[4]} "
              f"(exp {exp[0]:02X} {exp[1]}{exp[2]}{exp[3]}{exp[4]}) settle={t} {'OK' if got == exp else 'FAIL'}")
        if got != exp:
            raise AssertionError((a, b, got, exp))
    print("max settle ticks:", maxset)


def main():
    t0 = time.time()
    sim, tokens, texts = build()
    print(f"built in {time.time()-t0:.2f}s, blocks={len(tokens)}, texts={len(texts)}")
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else MAP_PATH
    sim.save(str(out))
    print("saved", out, "bytes", out.stat().st_size)
    run_tests(sim)
    print("ALL OK")


if __name__ == "__main__":
    main()
