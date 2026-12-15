"""Register file 16x16 with two read ports and one write port (bit-sliced layout).

Geometry (per tile tx, ty = X0+15*b, Y0+14*r):
  word lines (horizontal arrow chains laid across the whole array):
      en[r]   row ty+0
      selX[r] row ty+6
      selY[r] row ty+10
  D trunk for bit b: vertical column x=tx (bridges over the word lines)
  per-tile cells:
      (tx+1,ty+2) D getter  -> a2
      (tx+2,ty+1) en getter -> a2 ; a2 at (tx+2,ty+2)
      (tx+4,ty+1) en getter -> n  ; n  at (tx+4,ty+2) NOT -> a1 at (tx+4,ty+3)
      o at (tx+7,ty+3) dir=down (out = feedback); Q getter (tx+8,ty+3) -> qb0 at (tx+9,ty+3)
      qb0 taps: getter (tx+9,ty+2) facing up -> landing (tx+9,ty+1)
                getter (tx+9,ty+4) facing down -> landing (tx+9,ty+5)
      rx at (tx+11,ty+8)  dir=right (forward cell = X chain gate at tx+12)
      ry at (tx+13,ty+12) dir=right (forward cell = Y chain gate at tx+14)
  chains: X at column tx+12 (gates rows ty+8), Y at column tx+14 (gates rows ty+12)
"""

from ca_build import Board, DX, DY, FREE, RESERVED, OCC, RouteError
from cells import Ctx, connect_many

PX, PY = 15, 14


class RF2:
    def __init__(self, ctx, x0=6, y0=14):
        self.ctx = ctx
        self.x0, self.y0 = x0, y0
        b = ctx.b
        self.tiles = [[None] * 16 for _ in range(16)]
        for r in range(16):
            for bit in range(16):
                self.tiles[r][bit] = self._tile(x0 + PX * bit, y0 + PY * r)
        # horizontal word lines
        self.x_end = x0 + PX * 15 + 13
        self.en_start = {}
        self.selx_start = {}
        self.sely_start = {}
        for r in range(16):
            ty = y0 + PY * r
            self.en_start[r] = self._line(ty + 0)
            self.selx_start[r] = self._line(ty + 6)
            self.sely_start[r] = self._line(ty + 10)
        # vertical D trunks
        self.d_start = {}
        for bit in range(16):
            tx = x0 + PX * bit
            self.d_start[bit] = self._d_trunk(tx)
        # read chains
        self.x_chain = [None] * 16
        self.y_chain = [None] * 16
        self.x_out = [None] * 16
        self.y_out = [None] * 16
        for bit in range(16):
            tx = x0 + PX * bit
            cx = tx + 12
            cy = tx + 14
            # blocked rows = word lines of all registers
            blocked = set()
            for r in range(16):
                ty = y0 + PY * r
                blocked.update((ty, ty + 6, ty + 10))
            self.x_chain[bit] = self._chain(cx, [y0 + PY * r + 8 for r in range(16)], blocked)
            self.y_chain[bit] = self._chain(cy, [y0 + PY * r + 12 for r in range(16)], blocked)
        # chain output buffers: bridge over the last sel line row (or the free
        # cell below for the Y chain), landing in the open area below the array
        self.x_buf = [None] * 16
        self.y_buf = [None] * 16
        for bit in range(16):
            tx = x0 + PX * bit
            for chain, bufs, col in ((self.x_chain[bit], self.x_buf, tx + 12),
                                     (self.y_chain[bit], self.y_buf, tx + 14)):
                last = chain[-1]
                ox, oy = last["out"]
                b.put(ox, oy, "bridge", dir=2)       # consume out cell
                bufs[bit] = ctx.g("or", ox, oy + 2, dir=None)
        # internal tile wires
        for r in range(16):
            for bit in range(16):
                self._wire_tile(r, bit)

    # ------------------------------------------------------------------ pieces
    def _tile(self, tx, ty):
        ctx, b = self.ctx, self.ctx.b
        t = {}
        # hand-placed getters first
        b.put(tx + 1, ty + 2, "getter", dir=1)          # D -> a2
        b.put(tx + 2, ty + 1, "getter", dir=2)          # en -> a2
        b.put(tx + 4, ty + 1, "getter", dir=2)          # en -> n
        a2 = ctx.g("and", tx + 2, ty + 2, dir=2)        # out (tx+2,ty+3)
        n = ctx.g("not", tx + 4, ty + 2, dir=2)         # forward = a1 cell (direct)
        a1 = ctx.g("and", tx + 4, ty + 3, dir=1)        # out (tx+5,ty+3)
        o = ctx.g("or", tx + 7, ty + 3, dir=2)          # out (tx+7,ty+4) feedback
        b.put(tx + 8, ty + 3, "getter", dir=1)          # Q: o -> qb0
        qb0 = ctx.g("or", tx + 9, ty + 3, dir=1)        # out (tx+10,ty+3)
        b.put(tx + 9, ty + 2, "getter", dir=0)          # qb0 up tap -> (tx+9,ty+1)
        b.put(tx + 9, ty + 4, "getter", dir=2)          # qb0 down tap -> (tx+9,ty+5)
        b.put(tx + 11, ty + 7, "getter", dir=2)         # selX -> rx
        rx = ctx.g("and", tx + 11, ty + 8, dir=1)       # forward = X chain gate
        b.put(tx + 13, ty + 11, "getter", dir=2)        # selY -> ry
        ry = ctx.g("and", tx + 13, ty + 12, dir=1)      # forward = Y chain gate
        t.update(a2=a2, n=n, a1=a1, o=o, qb0=qb0, rx=rx, ry=ry)
        t["taps"] = [(tx + 9, ty + 1), (tx + 9, ty + 5)]
        return t

    def _line(self, y):
        b = self.ctx.b
        start = (self.x0, y)
        for x in range(self.x0, self.x_end + 1):
            d = 1 if x < self.x_end else 1
            b.put(x, y, "arrow", dir=1, force=True)
        return start

    def _d_trunk(self, tx):
        b = self.ctx.b
        y0 = self.y0
        # first cell: bridge at Y0-1 skipping the en line of r=0 at Y0
        b.put(tx, y0 - 1, "bridge", dir=2, force=True)
        for r in range(16):
            ty = y0 + PY * r
            for rel in (1, 2, 3, 4):
                b.put(tx, ty + rel, "arrow", dir=2, force=True)
            b.put(tx, ty + 5, "bridge", dir=2, force=True)          # skips selX line (rel 6)
            for rel in (7, 8):
                b.put(tx, ty + rel, "arrow", dir=2, force=True)
            b.put(tx, ty + 9, "bridge", dir=2, force=True)          # skips selY line (rel 10)
            for rel in (11, 12):
                b.put(tx, ty + rel, "arrow", dir=2, force=True)
            if r < 15:
                b.put(tx, ty + 13, "bridge", dir=2, force=True)     # skips next en line (rel 14)
        return (tx, y0 - 1)

    def _chain(self, x, gate_rows, blocked):
        """Place OR chain gates at gate_rows (first gate cell is already reserved
        by the rx/ry gate).  Fill the gaps with arrows/bridges skipping blocked rows."""
        ctx, b = self.ctx, self.ctx.b
        gates = []
        for i, R in enumerate(gate_rows):
            g = ctx.g("or", x, R, dir=2)
            gates.append(g)
            if i + 1 < len(gate_rows):
                R2 = gate_rows[i + 1]
                row = R + 1
                while row < R2:
                    if row + 1 == R2:
                        b.put(x, row, "arrow", dir=2)
                        row += 1
                    elif (row + 1) in blocked:
                        b.put(x, row, "bridge", dir=2)
                        row += 2
                    else:
                        b.put(x, row, "arrow", dir=2)
                        row += 1
        return gates

    def _wire_tile(self, r, bit):
        ctx, b = self.ctx, self.ctx.b
        t = self.tiles[r][bit]
        tx = self.x0 + PX * bit
        ty = self.y0 + PY * r
        ctx.w(t["a2"], t["o"]["cell"])
        ctx.w(t["a1"], t["o"]["cell"])
        ctx.w(t["o"], t["a1"]["cell"])
        ctx.w(t["taps"][0], t["rx"]["cell"])
        ctx.w(t["taps"][1], t["ry"]["cell"])

    # ------------------------------------------------------------------ ports
    def en_source(self):
        return self.en_start

    def connect_d(self, bit, src):
        ctx = self.ctx
        ctx.w(src, self.d_start[bit])

    def connect_en(self, r, src):
        ctx = self.ctx
        ctx.w(src, self.en_start[r])

    def connect_selx(self, r, src):
        ctx = self.ctx
        ctx.w(src, self.selx_start[r])

    def connect_sely(self, r, src):
        ctx = self.ctx
        ctx.w(src, self.sely_start[r])

    def x_output(self, bit):
        """Return an output cell (the reserved forward cell of the last X chain gate)."""
        return self.x_chain[bit][-1]["out"]

    def y_output(self, bit):
        return self.y_chain[bit][-1]["out"]
