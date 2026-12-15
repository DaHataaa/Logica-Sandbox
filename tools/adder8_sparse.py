"""Build an 8-bit ripple-carry adder with flags C,Z,S,V for Logica-Sandbox.

Inputs A7..A0 / B7..B0 are empty "power pads": place a POWER block on a pad
cell to set that input bit to 1; remove it to set the bit back to 0.

Outputs: sum bits S7..S0 (text readouts) and flags C,Z,S,V.
"""

from __future__ import annotations

import sys
import time
from pathlib import Path

from ca_build import Board, DX, DY, FREE, RESERVED, OCC, RouteError
from casim import Sim

ROOT = Path(__file__).resolve().parent.parent
MAP_PATH = ROOT / "data" / "maps" / "8-bit_adder_sparse.logicmap"

SIZE = 512
LAYERS = 5


class Builder:
    def __init__(self):
        self.b = Board(SIZE, LAYERS)
        self.b.switch(0)

    # ---------------- low level ----------------
    def place_text(self, x, y, true_s, false_s):
        tok = "text_ff|" + true_s.replace(" ", "_") + "|" + false_s.replace(" ", "_")
        k = (0, x, y)
        if self.b.state.get(k, FREE) == OCC:
            raise RouteError(f"text cell {(x, y)} busy")
        self.b.state[k] = OCC
        self.b.owner[k] = self.b.cur_net
        self.b.tok[k] = tok
        return (x, y)

    def gate(self, name, x, y, dir=1):
        self.b.new_net()
        return self.b.gate(name, x, y, dir=dir)

    def connect(self, src, dst, max_nodes=120000):
        if isinstance(src, dict):
            src = src["out"]
        return self.b.connect(src, dst, max_nodes=max_nodes)

    def reserve_input_pad(self, px, py, branch_dirs):
        """Reserve pad cell + unused orthogonal neighbours; return branch starts."""
        b = self.b
        k = (0, px, py)
        if b.state.get(k, FREE) == OCC:
            raise RouteError(f"pad cell {(px, py)} busy")
        b.state[k] = RESERVED
        b.owner[k] = ("input_pad", (px, py))
        starts = {}
        for d in range(4):
            nx, ny = px + DX[d], py + DY[d]
            kk = (0, nx, ny)
            if not b.inb(nx, ny):
                raise RouteError("pad out of bounds")
            if d in branch_dirs:
                if b.state.get(kk, FREE) == OCC:
                    raise RouteError(f"pad branch cell {(nx, ny)} busy")
                starts[d] = (nx, ny)
            else:
                if b.state.get(kk, FREE) == FREE:
                    b.state[kk] = RESERVED
                    b.owner[kk] = ("pad_block", (px, py))
        return starts

    def tap_cell(self, src, k, dst):
        """Place a getter on side k of occupied source cell `src` and route
        its landing cell (src + 2*dir(k)) to `dst`."""
        b = self.b
        sx, sy = src
        gx, gy = sx + DX[k], sy + DY[k]
        lx, ly = sx + 2 * DX[k], sy + 2 * DY[k]
        if not (b.inb(gx, gy) and b.inb(lx, ly)):
            return None
        kk = (0, gx, gy)
        st = b.state.get(kk, FREE)
        own = b.owner.get(kk)
        if st == OCC:
            return None
        if st == RESERVED and own != ("pad", src):
            return None
        if kk in b.unsafe:
            return None
        if (lx, ly) != dst:
            lk = (0, lx, ly)
            if b.state.get(lk, FREE) != FREE or lk in b.unsafe:
                return None
        old_state = b.state.get(kk, FREE)
        old_owner = b.owner.get(kk)
        b.state[kk] = RESERVED
        b.owner[kk] = ("tmp_tap", src)
        try:
            cells = [] if (lx, ly) == dst else b.route_path((lx, ly), dst, max_nodes=80000)
        except RouteError:
            if old_state == FREE:
                b.state.pop(kk, None)
            else:
                b.state[kk] = old_state
            if old_owner is None:
                b.owner.pop(kk, None)
            else:
                b.owner[kk] = old_owner
            return None
        # commit
        b.put(gx, gy, "getter", dir=k)
        for (x, y, d, kind) in cells:
            if b.state.get((0, x, y), FREE) == OCC:
                raise RouteError(f"tap commit collision {(x, y)}")
            b.put(x, y, "bridge" if kind == "bridge" else "arrow", dir=d)
        return cells

    def tap_path(self, path, dst, src_cell=None, include_src=False):
        """Try to tap one of the wire cells in `path` (or source cell) to dst."""
        candidates = []
        if include_src and src_cell is not None:
            candidates.append(((src_cell[0], src_cell[1]), [0, 1, 2, 3]))
        for cell in path:
            x, y, d, kind = cell
            ks = [k for k in (2, 1, 0, 3) if k not in (d, (d + 2) % 4)]
            candidates.append(((x, y), ks))
        for cell in path:
            x, y, d, kind = cell
            candidates.append(((x, y), [0, 1, 2, 3]))
        for (x, y), ks in candidates:
            for k in ks:
                res = self.tap_cell((x, y), k, dst)
                if res is not None:
                    return res
        raise RouteError(f"cannot tap path to {dst}")


def build():
    B = Builder()
    b = B.b

    # ------------------------------------------------------------ texts / header
    B.place_text(4, 2,
                 "8-BIT ADDER: place POWER on the empty pad cell right after an A/B label to set bit=1; remove it to set 0.",
                 "8-BIT ADDER: place POWER on the empty pad cell right after an A/B label to set bit=1; remove it to set 0.")
    B.place_text(4, 8,
                 "Flags: C=carry out, Z=result is 0, S=sign (bit 7), V=signed overflow. Wait for signals to settle after changing inputs.",
                 "Flags: C=carry out, Z=result is 0, S=sign (bit 7), V=signed overflow. Wait for signals to settle after changing inputs.")
    B.place_text(98, 20, "RESULT:", "RESULT:")
    B.place_text(185, 52, "FLAGS:", "FLAGS:")

    # bit 7 top ... bit 0 bottom
    row_y = {i: 40 + (7 - i) * 26 for i in range(8)}
    X_PAD = 12
    X_P = 30
    X_G = 30
    X_T = 52
    X_S = 68
    X_C = 86
    X_READ = 104
    X_FLAG = 185
    Y_C_FLAG = 70
    Y_Z_FLAG = 92
    Y_S_FLAG = 114
    Y_V_FLAG = 136

    # Z flag OR groups (bits 0-2, 3-5, 6-7)
    OR_A = B.gate("or", 112, 196, dir=1)
    OR_B = B.gate("or", 112, 118, dir=1)
    OR_C = B.gate("or", 112, 66, dir=1)
    Z_NOT = B.gate("not", 138, 118, dir=1)

    # gates
    row = {}
    for i in range(8):
        y = row_y[i]
        yu, yl = y - 6, y + 6
        r = {"yu": yu, "yl": yl}
        r["read"] = B.place_text(X_READ, yu, "1", "0")
        B.place_text(10, yu, f"A{i}", f"A{i}")
        B.place_text(10, yl, f"B{i}", f"B{i}")
        r["P"] = B.gate("xor", X_P, yu, dir=1)
        r["G"] = B.gate("and", X_G, yl, dir=1)
        if i >= 1:
            r["S"] = B.gate("xor", X_S, yu, dir=1)
            r["T"] = B.gate("and", X_T, yl, dir=1)
            r["C"] = B.gate("or", X_C, yl, dir=1)
        pa = B.reserve_input_pad(X_PAD, yu, branch_dirs=[1, 2])  # right + down
        pb = B.reserve_input_pad(X_PAD, yl, branch_dirs=[1, 0])  # right + up
        r["pa"], r["pb"] = pa, pb
        row[i] = r

    # flag display texts
    c_flag = B.place_text(X_FLAG, Y_C_FLAG, "C=1", "C=0")
    z_flag = B.place_text(X_FLAG, Y_Z_FLAG, "Z=1", "Z=0")
    s_flag = B.place_text(X_FLAG, Y_S_FLAG, "S=1", "S=0")
    v_flag = B.place_text(X_FLAG, Y_V_FLAG, "V=1", "V=0")

    V_GATE = B.gate("xor", 160, Y_V_FLAG, dir=1)

    # ------------------------------------------------------------ inputs
    for i in range(8):
        r = row[i]
        pa, pb = r["pa"], r["pb"]
        B.connect(pa[1], r["P"]["cell"])   # A -> P
        B.connect(pa[2], r["G"]["cell"])   # A -> G
        B.connect(pb[1], r["G"]["cell"])   # B -> G
        B.connect(pb[0], r["P"]["cell"])   # B -> P

    # ------------------------------------------------------------ sum outputs -> readouts and Z groups
    # bit 0: s0 = P0 output
    r0 = row[0]
    path_s0 = B.connect(r0["P"]["out"], r0["read"])
    B.tap_path(path_s0, OR_A["cell"])

    z_dst = {0: OR_A["cell"], 1: OR_A["cell"], 2: OR_A["cell"],
             3: OR_B["cell"], 4: OR_B["cell"], 5: OR_B["cell"],
             6: OR_C["cell"], 7: OR_C["cell"]}

    # bits 1..7: p -> S, tap T
    for i in range(1, 8):
        r = row[i]
        path_p = B.connect(r["P"]["out"], r["S"]["cell"])
        B.tap_path(path_p, r["T"]["cell"])
        B.connect(r["T"]["out"], r["C"]["cell"])
        B.connect(r["G"]["out"], r["C"]["cell"])

    # route S outputs to readouts and group OR inputs
    for i in range(1, 8):
        r = row[i]
        path_s = B.connect(r["S"]["out"], r["read"])
        B.tap_path(path_s, z_dst[i])
        if i == 7:
            B.tap_path(path_s, s_flag)

    # ------------------------------------------------------------ Z tree
    B.connect(OR_A["out"], Z_NOT["cell"])
    B.connect(OR_B["out"], Z_NOT["cell"])
    B.connect(OR_C["out"], Z_NOT["cell"])
    B.connect(Z_NOT["out"], z_flag)

    # ------------------------------------------------------------ carry chain
    # c1 = G0 output -> T1 and S1
    path_c1 = B.connect(row[0]["G"]["out"], row[1]["T"]["cell"])
    B.tap_path(path_c1, row[1]["S"]["cell"])

    # C_i -> carry into bit i+1 : route to T_{i+1}, tap to S_{i+1}
    for i in range(1, 6):
        r = row[i]
        rn = row[i + 1]
        path_c = B.connect(r["C"]["out"], rn["T"]["cell"])
        B.tap_path(path_c, rn["S"]["cell"])

    # C_6 output = c7 -> V_GATE, T7, S7
    r6, r7 = row[6], row[7]
    path_c7 = B.connect(r6["C"]["out"], V_GATE["cell"])
    B.tap_path(path_c7, r7["T"]["cell"])
    B.tap_path(path_c7, r7["S"]["cell"])

    # C_7 output = c8 -> C flag, tap V_GATE
    path_c8 = B.connect(r7["C"]["out"], c_flag)
    B.tap_path(path_c8, V_GATE["cell"])
    B.connect(V_GATE["out"], v_flag)

    return B, dict(row=row, c_flag=c_flag, z_flag=z_flag, s_flag=s_flag,
                   v_flag=v_flag, V_GATE=V_GATE, Z_NOT=Z_NOT)


def pad_cell(row, bit, which):
    return (0, 12, row[bit]["yu"] if which == "A" else row[bit]["yl"])


def expected(a, bv):
    s = a + bv
    res = s & 0xFF
    c = 1 if s > 0xFF else 0
    z = 1 if res == 0 else 0
    sg = (res >> 7) & 1
    v = 1 if ((~(a ^ bv) & (a ^ res) & 0x80) != 0) else 0
    return res, c, z, sg, v


def read(sim, info):
    row = info["row"]
    res = 0
    for i in range(8):
        bit = int(sim.signal(0, *row[i]["read"]))
        res |= bit << i
    Fc = int(sim.signal(0, *info["c_flag"]))
    Fz = int(sim.signal(0, *info["z_flag"]))
    Fs = int(sim.signal(0, *info["s_flag"]))
    Fv = int(sim.signal(0, *info["v_flag"]))
    return res, Fc, Fz, Fs, Fv


def set_inputs(sim, row, a, bv):
    changed = False
    for i in range(8):
        for which, val in (("A", (a >> i) & 1), ("B", (bv >> i) & 1)):
            l, x, y = pad_cell(row, i, which)
            want = "power" if val else "0"
            # compare current token isn't stored in sim; set directly
            sim.set(l, x, y, want)
            changed = True
    sim.build()


def settle(sim, info, max_ticks=3000):
    """Step until the whole simulated state stops changing (exact settle)."""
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


def run_tests(B, info):
    row = info["row"]
    sim = B.b.to_sim()
    # initial all-zero: let network settle
    t_init = settle(sim, info)
    got = read(sim, info)
    print("initial 0+0:", got, "expected", expected(0, 0), "settle", t_init)
    assert got == expected(0, 0)

    tests = [(0, 0), (1, 1), (0xFF, 0), (0, 0xFF), (0xFF, 1), (0x80, 0x80),
             (0x7F, 1), (0x7F, 0x7F), (0x80, 0xFF), (0xA5, 0x5A),
             (0x55, 0xAA), (0x12, 0x34), (0xFE, 0x02), (0x81, 0x81),
             (0xFF, 0xFF), (0x01, 0x80), (0x80, 0x80), (0x7F, 0x80),
             (0x00, 0x80), (0x80, 0x00), (0x0F, 0x01), (0xF0, 0x10)]
    max_lat = 0
    for k, (a, bv) in enumerate(tests):
        set_inputs(sim, row, a, bv)
        ticks = settle(sim, info)
        max_lat = max(max_lat, ticks)
        got = read(sim, info)
        exp = expected(a, bv)
        ok = got == exp
        print(f"test {k:2d}: {a:02X} + {bv:02X} -> res={got[0]:02X} C={got[1]} Z={got[2]} S={got[3]} V={got[4]} "
              f"(exp {exp[0]:02X} {exp[1]}{exp[2]}{exp[3]}{exp[4]}) settle={ticks} {'OK' if ok else 'FAIL'}")
        if not ok:
            raise AssertionError(f"failed {a:02X}+{bv:02X}: {got} != {exp}")
    print("max settle ticks observed:", max_lat)
    return sim


def main():
    t0 = time.time()
    B, info = build()
    print(f"built in {time.time()-t0:.2f}s, tokens={len(B.b.tok)}")
    sim = B.b.to_sim()
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else MAP_PATH
    sim.save(str(out))
    print("saved", out, "bytes=", out.stat().st_size)
    run_tests(B, info)
    print("ALL OK")


if __name__ == "__main__":
    main()
