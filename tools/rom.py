"""Program ROM (layer 1) and data RAM (layer 2) layouts + layer transfer helpers."""

from ca_build import Board, DX, DY, FREE, RESERVED, OCC, RouteError
from cells import Ctx, connect_many


def const_gate(ctx, x, y, v):
    """A gate whose state is constant v (dir=down).  Uses not (v=1) or a not
    gate fed by a power cell above (v=0)."""
    if v:
        return ctx.g("not", x, y, dir=2)
    ctx.b.put(x, y - 1, "power")
    return ctx.g("not", x, y, dir=2)


# ==========================================================================
#  ROM: 128 x 24 on layer 1
# ==========================================================================
class ROM:
    def __init__(self, ctx, bits=24, y0=244, bank_x=(16, 96)):
        self.ctx = ctx
        self.bits = bits
        self.y0 = y0
        self.bank_x = bank_x
        self.words = 128
        self.cells = {}      # (w, bit) -> (x, y) of the 'not' cell
        self.sel_peg = {}    # w -> (layer1 peg x, y)
        self.chain_last = {}
        ctx.switch(1)
        self._place()
        ctx.switch(0)
        for w in range(128):
            ctx.b.reserve0(*self.sel_peg[w])

    def _place(self):
        ctx, b = self.ctx, self.ctx.b
        for bi in (0, 1):
            bx = self.bank_x[bi]
            for bit in range(self.bits):
                xb = bx + 3 * bit + 2
                for local in range(64):
                    w = bi * 64 + local
                    ry = self.y0 + 4 * local
                    # sel tap getter (placed before the AND gate cell)
                    b.put(xb, ry + 1, "getter", dir=2)          # reads ry+0, writes ry+2
                    andg = ctx.g("and", xb, ry + 2, dir=1)      # forward = chain gate cell
                    # chain gate at (xb+1, ry+2)
                    cg = ctx.g("or", xb + 1, ry + 2, dir=2)
                    if local < 63:
                        b.put(xb + 1, ry + 3, "bridge", dir=2)  # skips next sel line (ry+4)
                        b.put(xb + 1, ry + 5, "arrow", dir=2)   # -> next gate at ry+6
                    self.chain_last[(w, bit)] = cg
                    self.cells[(w, bit)] = (xb - 1, ry + 2)
            # sel lines
            for local in range(64):
                w = bi * 64 + local
                ry = self.y0 + 4 * local
                peg = (bx - 3, ry)
                b.peg(peg[0], peg[1])
                b.put(bx - 2, ry, "getter", dir=1)          # reads peg, -> bx-1
                for x in range(bx - 1, bx + 3 * self.bits + 1):
                    b.put(x, ry, "arrow", dir=1, force=True)
                self.sel_peg[w] = peg
        # outputs are brought to layer 0 separately for both banks (ORed there)
        self.combine = {}

    def program_cell(self, w, bit):
        return self.cells[(w, bit)]

    def set_bit(self, w, bit, value):
        """Place or remove the programmable `not` block (layer 1)."""
        ctx, b = self.ctx, self.ctx.b
        x, y = self.cells[(w, bit)]
        cur = 1  # on layer 1
        ctx.switch(cur)
        try:
            if value:
                if (cur, x, y) not in b.tok:
                    b.put(x, y, "not", dir=1)
            else:
                b.tok.pop((cur, x, y), None)
                b.state.pop((cur, x, y), None)
        finally:
            ctx.switch(0)

    # -------------------------------------------------------------- transfer
    def connect_sel(self, w, src_layer0):
        """src_layer0: layer-0 gate handle driving sel[w]."""
        ctx, b = self.ctx, self.ctx.b
        px, py = self.sel_peg[w]
        ctx.switch(0)
        b.peg(px, py)                       # layer-0 peg at same coords
        ctx.w(src_layer0, (px, py))
        ctx.switch(0)

    def via_out(self, bit, bank, dst_layer0, px, py, k=2):
        """Transfer the bit output of `bank` from layer 1 to layer 0 and route to
        dst_layer0 (a gate cell).  Peg placed at (px, py) on layer 1."""
        ctx, b = self.ctx, self.ctx.b
        # layer 1: peg at (px,py); route the chain's last gate into the peg cell
        ctx.switch(1)
        b.peg(px, py)
        ctx.w(self.chain_last[(bank * 64 + 63, bit)], (px, py))
        # layer 0: peg + getter facing k -> landing -> dst
        ctx.switch(0)
        b.peg(px, py)
        gx, gy = px + DX[k], py + DY[k]
        lx, ly = px + 2 * DX[k], py + 2 * DY[k]
        if ctx.st(gx, gy) == OCC or ctx.unsafe(gx, gy):
            raise RouteError(f"rom via getter {(gx,gy)} busy on layer 0")
        if dst_layer0 is None:
            if ctx.st(lx, ly) == OCC or ctx.unsafe(lx, ly):
                raise RouteError(f"rom via landing {(lx,ly)} busy on layer 0")
            b.put(gx, gy, "getter", dir=k)
            return (lx, ly)
        if ctx.st(lx, ly) == OCC and (lx, ly) != dst_layer0:
            raise RouteError(f"rom via landing {(lx,ly)} busy on layer 0")
        b.put(gx, gy, "getter", dir=k)
        if (lx, ly) != dst_layer0:
            b.connect((lx, ly), dst_layer0)
        return (lx, ly)
