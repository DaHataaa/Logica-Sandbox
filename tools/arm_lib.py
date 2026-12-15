"""dhtARM1 generator: 16-bit ARM1-inspired CPU for Logica-Sandbox.

Layer 0: register file (top-left), datapath (top-right), decoders & control (bottom).
Layer 1: 128x24 program ROM (script programmable).
Layer 2: 32x16 data RAM.
"""

import sys, time
from ca_build import Board, RouteError, DX, DY, FREE, RESERVED, OCC
from cells import Ctx, connect_many, free_sides
from rf2 import RF2, PX as RF_PX, PY as RF_PY
from rom import ROM
from ram import RAM, RB_PITCH_X

RF_X0, RF_Y0 = 46, 14
DP_L = 290          # datapath region left edge


class Lat:
    """Sequential allocator of free lattice cells inside a rectangle."""
    def __init__(self, ctx, x0, y0, x1, y1, px=5, py=5):
        self.ctx = ctx
        self.x0, self.y0, self.x1, self.y1 = x0, y0, x1, y1
        self.px, self.py = px, py
        self.i = 0

    def next(self):
        ctx = self.ctx
        L = ctx.b.layer
        while True:
            col = self.i % ((self.x1 - self.x0) // self.px + 1)
            row = self.i // ((self.x1 - self.x0) // self.px + 1)
            x = self.x0 + col * self.px
            y = self.y0 + row * self.py
            self.i += 1
            if y > self.y1:
                raise RouteError(f"lattice exhausted x{self.x0}-{self.x1} y{self.y0}-{self.y1}")
            if ctx.b.state.get((L, x, y), FREE) != FREE or ctx.unsafe(x, y):
                continue
            ok = False
            for k in range(4):
                nx, ny = x + DX[k], y + DY[k]
                if ctx.b.inb(nx, ny) and ctx.st(nx, ny) == FREE and not ctx.unsafe(nx, ny):
                    ok = True
                    break
            if ok:
                return (x, y)


_PENDING = []     # list of (src, dst_cell); routed together in flush_pending()


class ChainLat:
    """Sequence of lattice regions used one after another."""
    def __init__(self, lats):
        self.lats = list(lats)
        self.idx = 0

    def next(self):
        while True:
            if self.idx >= len(self.lats):
                raise RouteError("all lattices exhausted")
            try:
                return self.lats[self.idx].next()
            except RouteError:
                self.idx += 1


def drive(ctx, src, dsts=None):
    """Record a net connection (routed later by flush_pending)."""
    if dsts is None:
        dsts = []
    if isinstance(dsts, tuple):
        dsts = [dsts]
    layer = ctx.b.layer
    for d in dsts:
        if d is not None:
            _PENDING.append((layer, src, d))


FAILED_NETS = []


def flush_pending(ctx=None, verbose=False, strict=True):
    global _PENDING
    ctx2 = ctx
    b = ctx2.b
    pending = _PENDING
    _PENDING = []
    # group by (layer, source cell)
    groups = {}
    order = []
    for layer, src, dst in pending:
        if isinstance(src, dict):
            cell = src["cell"]
            out = src["out"]
        else:
            cell = src
            out = src
        key = (layer, cell)
        if key not in groups:
            groups[key] = [src, out, []]
            order.append(key)
        groups[key][2].append(dst)
    done = 0
    cur = b.layer
    for key in order:
        layer, cell = key
        src, out, dsts = groups[key]
        b.switch(layer)
        if len(dsts) == 1 and ctx2.st(*out) == RESERVED:
            try:
                b.connect(out, dsts[0])
                done += 1
                continue
            except RouteError:
                pass
        try:
            connect_many(ctx2, cell, dsts)
        except RouteError as e:
            if strict:
                b.switch(cur)
                raise RouteError(f"flush(L{layer}): net from {cell} to {len(dsts)} dsts e.g. {dsts[:2]}: {e}")
            FAILED_NETS.append((layer, cell, len(dsts), dsts[:3], str(e)[:80]))
            continue
        done += 1
        if verbose and done % 100 == 0:
            print(f"  flushed {done}/{len(order)} nets", flush=True)
    b.switch(cur)
    return done


_FLUSH_CTX = [None]


# ==========================================================================
#  microcode
# ==========================================================================
# fields: a_en a_sel(0=X,1=ZERO) x_pc y_rd r_en b_sel alu flag_we rf_we waddr_pc
#         mar_we mar_sel(0=R,1=Xlow) ir_en ram_we disp next
ALU_AND, ALU_EOR, ALU_OR, ALU_ADD, ALU_SUB, ALU_PASS, ALU_NOT = range(7)
B_SH, B_IMM, B_OFF, B_RAM, B_ONE, B_ZERO = range(6)

def W(a_en=0, a_sel=0, x_pc=0, y_rd=0, r_en=0, b_sel=0, alu=0, flag_we=0,
      rf_we=0, waddr_pc=0, mar_we=0, mar_sel=0, ir_en=0, ram_we=0, disp=0, next=0):
    return dict(a_en=a_en, a_sel=a_sel, x_pc=x_pc, y_rd=y_rd, r_en=r_en, b_sel=b_sel,
                alu=alu, flag_we=flag_we, rf_we=rf_we, waddr_pc=waddr_pc, mar_we=mar_we,
                mar_sel=mar_sel, ir_en=ir_en, ram_we=ram_we, disp=disp, next=next)

MICRO = [
    # 0..3 fetch
    W(x_pc=1, mar_we=1, mar_sel=1, a_en=1, a_sel=0, b_sel=B_ZERO, alu=ALU_ADD, next=1),   # F1
    W(ir_en=1, next=2),                                                                    # F2
    W(r_en=1, b_sel=B_ONE, alu=ALU_ADD, next=3),                                           # F3
    W(rf_we=1, waddr_pc=1, disp=1, next=0),                                                # F4
    # 4..6 AND
    W(a_en=1, a_sel=0, next=5),                                                            # 4
    W(r_en=1, b_sel=B_SH, alu=ALU_AND, flag_we=1, next=6),                                 # 5
    W(rf_we=1, next=0),                                                                    # 6 W_RD
    # 7..8 EOR
    W(a_en=1, a_sel=0, next=8),                                                            # 7
    W(r_en=1, b_sel=B_SH, alu=ALU_EOR, flag_we=1, next=6),                                 # 8
    # 9..10 SUB
    W(a_en=1, a_sel=0, next=10),                                                           # 9
    W(r_en=1, b_sel=B_SH, alu=ALU_SUB, flag_we=1, next=6),                                 # 10
    # 11..12 ADD
    W(a_en=1, a_sel=0, next=12),                                                           # 11
    W(r_en=1, b_sel=B_SH, alu=ALU_ADD, flag_we=1, next=6),                                 # 12
    # 13..14 CMP
    W(a_en=1, a_sel=0, next=14),                                                           # 13
    W(r_en=1, b_sel=B_SH, alu=ALU_SUB, flag_we=1, next=0),                                 # 14
    # 15..16 ORR
    W(a_en=1, a_sel=0, next=16),                                                           # 15
    W(r_en=1, b_sel=B_SH, alu=ALU_OR, flag_we=1, next=6),                                  # 16
    # 17..18 MOV
    W(a_en=1, a_sel=1, next=18),                                                           # 17
    W(r_en=1, b_sel=B_SH, alu=ALU_PASS, flag_we=1, next=6),                                # 18
    # 19..20 MVN
    W(a_en=1, a_sel=1, next=20),                                                           # 19
    W(r_en=1, b_sel=B_SH, alu=ALU_NOT, flag_we=1, next=6),                                 # 20
    # 21..22 ANDI
    W(a_en=1, a_sel=0, next=22),                                                           # 21
    W(r_en=1, b_sel=B_IMM, alu=ALU_AND, flag_we=1, next=6),                                # 22
    # 23..24 EORI
    W(a_en=1, a_sel=0, next=24),                                                           # 23
    W(r_en=1, b_sel=B_IMM, alu=ALU_EOR, flag_we=1, next=6),                                # 24
    # 25..26 SUBI
    W(a_en=1, a_sel=0, next=26),                                                           # 25
    W(r_en=1, b_sel=B_IMM, alu=ALU_SUB, flag_we=1, next=6),                                # 26
    # 27..28 ADDI
    W(a_en=1, a_sel=0, next=28),                                                           # 27
    W(r_en=1, b_sel=B_IMM, alu=ALU_ADD, flag_we=1, next=6),                                # 28
    # 29..30 MOVI
    W(a_en=1, a_sel=1, next=30),                                                           # 29
    W(r_en=1, b_sel=B_IMM, alu=ALU_PASS, flag_we=1, next=6),                               # 30
    # 31..33 B
    W(a_en=1, a_sel=0, x_pc=1, next=32),                                                   # 31
    W(r_en=1, b_sel=B_OFF, alu=ALU_ADD, next=33),                                          # 32
    W(rf_we=1, waddr_pc=1, next=0),                                                        # 33 W_PC
    # 34..37 LDR
    W(a_en=1, a_sel=0, next=35),                                                           # 34
    W(r_en=1, b_sel=B_IMM, alu=ALU_ADD, next=36),                                          # 35
    W(mar_we=1, mar_sel=0, next=37),                                                       # 36 MAR_R_LDR
    W(r_en=1, b_sel=B_RAM, alu=ALU_PASS, next=6),                                          # 37 R_LOAD
    # 38..41 STR
    W(a_en=1, a_sel=0, next=39),                                                           # 38
    W(r_en=1, b_sel=B_IMM, alu=ALU_ADD, next=40),                                          # 39
    W(mar_we=1, mar_sel=0, next=41),                                                       # 40 MAR_R_STR
    W(ram_we=1, y_rd=1, next=0),                                                           # 41 RAM_WR
]
T1 = [4, 7, 9, 11, 13, 15, 17, 19, 21, 23, 25, 27, 29, 31, 34, 38]
F1_WORD = 0
