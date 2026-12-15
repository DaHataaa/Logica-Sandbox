"""Register file (16 x 16, two read ports, one write port) on the Board."""

from ca_build import Board, DX, DY, FREE, RESERVED, OCC, RouteError
from cells import Ctx, connect_many


def rf_tile(ctx, tx, ty):
    """One bit cell of the register file (two read ports).  Footprint 8x5."""
    b = ctx.b
    # hand-placed local structure
    a2 = ctx.g("and", tx + 2, ty, dir=2)             # forward = o.cell
    o = ctx.g("or", tx + 2, ty + 1, dir=2)           # Q, forward = feedback start
    a1 = ctx.g("and", tx, ty + 1, dir=1)             # forward = arrow -> o
    b.put(tx + 1, ty + 1, "arrow", dir=1)            # -> o.cell
    b.put(tx + 2, ty + 2, "arrow", dir=3)            # feedback
    b.put(tx + 1, ty + 2, "arrow", dir=3)
    b.put(tx, ty + 2, "arrow", dir=0)                # -> a1.cell
    # getter reading Q (o) -> qb buffer
    b.put(tx + 3, ty + 1, "getter", dir=1)           # reads o, forwards to tx+4
    qb = ctx.g("or", tx + 4, ty + 1, dir=2)          # buffer gate at landing cell
    # note: ctx.g() puts the gate at a free cell; (tx+4,ty+1) is free
    # getters from qb: up -> readX, right -> readY
    b.put(tx + 4, ty, "getter", dir=0)               # reads qb (below), forwards up to ty-1
    rx = ctx.g("and", tx + 4, ty - 1, dir=0)         # read AND port X (selX arrives here)
    b.put(tx + 5, ty + 1, "getter", dir=1)           # reads qb (left), forwards right
    ry = ctx.g("and", tx + 6, ty + 1, dir=2)         # read AND port Y
    return {"a1": a1, "a2": a2, "o": o, "rx": rx, "ry": ry, "qb": qb}


class RF:
    def __init__(self, ctx, x0=12, y0=14, pitchx=8, pitchy=6):
        self.ctx = ctx
        self.x0, self.y0, self.pitchx, self.pitchy = x0, y0, pitchx, pitchy
        self.tiles = [[None] * 16 for _ in range(16)]   # tiles[r][b]
        for r in range(16):
            for b in range(16):
                tx = x0 + b * pitchx
                ty = y0 + r * pitchy
                self.tiles[r][b] = rf_tile(ctx, tx, ty)

    def positions(self):
        return [[(self.x0 + b * self.pitchx, self.y0 + r * self.pitchy) for b in range(16)]
                for r in range(16)]

    # ---- wiring helpers ----
    def write_data(self, bit, dst_cells):
        """dst_cells[r] = a2 cell of register r bit 'bit'."""
        pass

    def connect_en(self, r, en_src, en_n_src):
        a2s = [self.tiles[r][b]["a2"]["cell"] for b in range(16)]
        a1s = [self.tiles[r][b]["a1"]["cell"] for b in range(16)]
        connect_many(self.ctx, en_src, a2s)
        connect_many(self.ctx, en_n_src, a1s)

    def connect_data(self, bit, src):
        a2s = [self.tiles[r][bit]["a2"]["cell"] for r in range(16)]
        connect_many(self.ctx, src, a2s)

    def connect_selX(self, r, src):
        connect_many(self.ctx, src, [self.tiles[r][b]["rx"]["cell"] for b in range(16)])

    def connect_selY(self, r, src):
        connect_many(self.ctx, src, [self.tiles[r][b]["ry"]["cell"] for b in range(16)])

    def rx_out(self, r, b):
        return self.tiles[r][b]["rx"]["out"]

    def ry_out(self, r, b):
        return self.tiles[r][b]["ry"]["out"]


def or_chain(ctx, xs, ys, inputs, x, y):
    """Place len(inputs)-1 OR gates in a vertical direct chain at (x, y+i), dir=2.
    inputs: list of source cells (the wire start = handle 'out' or cell?).
    Each input is a *cell* where the signal arrives: we connect the source's
    forward cell to the gate cell via the router.  Here inputs are cells that
    already carry the signal (gate cells), so we tap them."""
    n = len(inputs)
    assert n >= 2
    gates = []
    for i in range(n - 1):
        # place all gates first (dir=2 => forward cell is the next gate for i<n-2)
        g = ctx.g("or", x, y + i, dir=2)
        gates.append(g)
    # inputs[0], inputs[1] -> gates[0]; inputs[i+1] -> gates[i]
    for i, src in enumerate(inputs):
        gi = gates[0] if i < 2 else gates[i - 1]
        ctx.w(src, gi["cell"])
    return gates[-1]
