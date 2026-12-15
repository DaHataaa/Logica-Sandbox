"""Data RAM 32 x 16 on layer 2 (two banks of 16 words), latch based, fully hand-wired.

Geometry per bank: 16 bit columns, pitch 11 (xb = bx + 11*bit); 16 words, pitch 11
(tw = y0 + 11*lw):
  en[w]  horizontal line row tw+0
  sel[w] horizontal line row tw+7   (bridged over chain columns at xb+8)
  trunk column xb: rel -1 bridge, 1..5 arrows, 6 bridge, 8,9 arrows, 10 bridge
  tile:
    (xb+1,tw+2) D getter -> a2
    (xb+2,tw+1) en getter -> a2 at (xb+2,tw+2) dir=down ; hand chain below to o
    (xb+3,tw+1) en getter -> (xb+3,tw+2) arrow -> n at (xb+4,tw+2) dir=down
    a1 at (xb+4,tw+3) dir=down -> arrow (xb+4,tw+4) -> (xb+5,tw+4) -> o at (xb+6,tw+4)
    o dir=up (out (xb+6,tw+3) = feedback start) -> arrows (xb+6,tw+3) left, (xb+5,tw+3) left -> a1
    Q getter (xb+7,tw+4) facing right -> qb at (xb+8,tw+4) dir=down
    qb chain: arrow (xb+8,tw+5) down, bridge (xb+8,tw+6) over sel line, arrow (xb+8,tw+8) down
    sel tap getter (xb+7,tw+8) facing down -> arrow (xb+7,tw+9) -> r at (xb+8,tw+9) dir=right
    r -> chain gate (xb+9,tw+9)
"""

from ca_build import Board, DX, DY, FREE, RESERVED, OCC, RouteError
from cells import Ctx, connect_many

RB_PITCH_X = 11
RB_PITCH_Y = 11
RB_WORDS = 16
RB_BITS = 16


class RAM:
    def __init__(self, ctx, x0=8, y0=262, bank_x=None, bits=16):
        self.ctx = ctx
        self.bits = bits
        self.y0 = y0
        self.x0 = x0
        self.bank_x = bank_x or (x0, x0 + 182)
        self.tiles = {}
        self.en_peg = {}
        self.sel_peg = {}
        self.chain_last = {}
        ctx.switch(2)
        try:
            self._place()
            self._combine()
        finally:
            ctx.switch(0)
        for w in range(2 * RB_WORDS):
            for peg in (self.en_peg[w], self.sel_peg[w]):
                self.ctx.b.reserve0(*peg)
        for bit in range(self.bits):
            for bank in (0, 1):
                self.ctx.b.reserve0(*self.data_peg(bit, bank))

    @staticmethod
    def wof(bi, lw):
        return bi * RB_WORDS + lw

    def _place(self):
        ctx, b = self.ctx, self.ctx.b
        y0 = self.y0
        blocked = set()
        for lw in range(RB_WORDS):
            tw = y0 + RB_PITCH_Y * lw
            blocked.update((tw, tw + 7))
        for bi, bx in enumerate(self.bank_x):
            le = bx + RB_PITCH_X * (self.bits - 1) + 8
            for bit in range(self.bits):
                xb = bx + RB_PITCH_X * bit
                for lw in range(RB_WORDS):
                    w = self.wof(bi, lw)
                    tw = y0 + RB_PITCH_Y * lw
                    t = {"xb": xb, "tw": tw}
                    b.put(xb + 1, tw + 2, "getter", dir=1)       # D -> a2
                    b.put(xb + 2, tw + 1, "getter", dir=2)       # en -> a2
                    a2 = ctx.g("and", xb + 2, tw + 2, dir=2)     # out (xb+2,tw+3)
                    b.put(xb + 3, tw + 1, "getter", dir=2)       # en -> arrow -> n
                    b.put(xb + 3, tw + 2, "arrow", dir=1)
                    n = ctx.g("not", xb + 4, tw + 2, dir=2)      # forward = a1 cell
                    a1 = ctx.g("and", xb + 4, tw + 3, dir=2)     # out (xb+4,tw+4)
                    o = ctx.g("or", xb + 6, tw + 4, dir=0)       # out (xb+6,tw+3) feedback
                    # hand wires a2 -> o (below)
                    b.put(xb + 2, tw + 3, "arrow", dir=2)
                    b.put(xb + 2, tw + 4, "arrow", dir=2)
                    b.put(xb + 2, tw + 5, "arrow", dir=1)
                    b.put(xb + 3, tw + 5, "arrow", dir=1)
                    b.put(xb + 4, tw + 5, "arrow", dir=1)
                    b.put(xb + 5, tw + 5, "arrow", dir=1)
                    b.put(xb + 6, tw + 5, "arrow", dir=0)
                    # a1 -> o
                    b.put(xb + 4, tw + 4, "arrow", dir=1)
                    b.put(xb + 5, tw + 4, "arrow", dir=1)
                    # feedback o -> a1
                    b.put(xb + 6, tw + 3, "arrow", dir=3)
                    b.put(xb + 5, tw + 3, "arrow", dir=3)
                    # Q -> qb -> r
                    b.put(xb + 7, tw + 4, "getter", dir=1)       # reads o, writes qb
                    qb = ctx.g("or", xb + 8, tw + 4, dir=2)      # out (xb+8,tw+5)
                    b.put(xb + 8, tw + 5, "arrow", dir=2)
                    b.put(xb + 8, tw + 6, "bridge", dir=2)       # skips sel line (tw+7)
                    b.put(xb + 8, tw + 8, "arrow", dir=2)        # -> r cell (xb+8,tw+9)
                    # sel tap -> r
                    b.put(xb + 7, tw + 8, "getter", dir=2)       # reads sel line (tw+7)
                    b.put(xb + 7, tw + 9, "arrow", dir=1)
                    r = ctx.g("and", xb + 8, tw + 9, dir=1)      # forward = chain gate
                    cg = ctx.g("or", xb + 9, tw + 9, dir=2)
                    if lw < RB_WORDS - 1:
                        row = tw + 10
                        R2 = tw + RB_PITCH_Y + 9
                        while row < R2:
                            if row + 1 == R2:
                                b.put(xb + 9, row, "arrow", dir=2)
                                row += 1
                            elif (row + 1) in blocked:
                                b.put(xb + 9, row, "bridge", dir=2)
                                row += 2
                            else:
                                b.put(xb + 9, row, "arrow", dir=2)
                                row += 1
                    t.update(a2=a2, n=n, a1=a1, o=o, qb=qb, r=r, cg=cg)
                    self.tiles[(w, bit)] = t
                    self.chain_last[(w, bit)] = cg
                # trunk at column xb
                b.put(xb, y0 - 1, "bridge", dir=2, force=True)
                for lw in range(RB_WORDS):
                    tw = y0 + RB_PITCH_Y * lw
                    for rel in (1, 2, 3, 4, 5):
                        b.put(xb, tw + rel, "arrow", dir=2, force=True)
                    b.put(xb, tw + 6, "bridge", dir=2, force=True)   # skips sel line tw+7
                    b.put(xb, tw + 8, "arrow", dir=2, force=True)
                    b.put(xb, tw + 9, "arrow", dir=2, force=True)
                    b.put(xb, tw + 10, "bridge", dir=2, force=True)  # skips next en line
            # write-data entry: peg + getter on layer 2 feeding the trunk top
            for bit in range(self.bits):
                xb = bx + RB_PITCH_X * bit
                b.peg(xb - 2, y0 - 1)
                b.put(xb - 1, y0 - 1, "getter", dir=1)
            bridge_x = {bx + RB_PITCH_X * bb + 8 for bb in range(self.bits)}
            # horizontal lines with bridges over the chain columns
            for lw in range(RB_WORDS):
                tw = y0 + RB_PITCH_Y * lw
                for row, kind in ((tw, "en"), (tw + 7, "sel")):
                    peg = (bx - 4, row)
                    b.peg(peg[0], peg[1])
                    b.put(bx - 3, row, "getter", dir=1)
                    x = bx - 2
                    while x <= le:
                        if x in bridge_x and x + 2 < 512 and ctx.st(x + 2, row) == FREE:
                            b.put(x, row, "bridge", dir=1, force=True)
                            x += 2
                        else:
                            b.put(x, row, "arrow", dir=1, force=True)
                            x += 1
                    w = self.wof(bi, lw)
                    if kind == "en":
                        self.en_peg[w] = peg
                    else:
                        self.sel_peg[w] = peg

    def _combine(self):
        """OR the two banks' outputs per bit on layer 2."""
        ctx, b = self.ctx, self.ctx.b
        self.combine = {}
        self.combine_peg = {}
        y_c = self.y0 + RB_PITCH_Y * (RB_WORDS - 1) + 10
        for bit in range(self.bits):
            xc = self.x0 + RB_PITCH_X * bit + 9
            g = ctx.g("or", xc, y_c + 3 * bit, dir=2)
            self.combine[bit] = g
            self.combine_peg[bit] = (xc, y_c + 3 * bit + 8)
        for bit in range(self.bits):
            w = self.wof(0, RB_WORDS - 1)
            if bit > 0:
                ctx.w(self.chain_last[(w, bit)], self.combine[bit]["cell"])
            w = self.wof(1, RB_WORDS - 1)
            ctx.w(self.chain_last[(w, bit)], self.combine[bit]["cell"])
            b.peg(*self.combine_peg[bit])
            ctx.w(self.combine[bit], self.combine_peg[bit])

    # ------------------------------------------------------------ transfers
    def _feed(self, peg, src_layer0):
        ctx, b = self.ctx, self.ctx.b
        ctx.switch(0)
        b.peg(peg[0], peg[1])
        if src_layer0 is not None:
            ctx.w(src_layer0, peg)
        ctx.switch(0)

    def connect_sel(self, w, src_layer0):
        self._feed(self.sel_peg[w], src_layer0)

    def connect_en(self, w, src_layer0):
        self._feed(self.en_peg[w], src_layer0)

    def data_peg(self, bit, bank):
        xb = self.bank_x[bank] + RB_PITCH_X * bit
        return (xb - 2, self.y0 - 1)

    def via_out(self, bit, k=2):
        """Mirror the layer-2 combined output to layer 0 and return the landing
        cell (free) after placing a getter on layer 0."""
        ctx, b = self.ctx, self.ctx.b
        px, py = self.combine_peg[bit]
        ctx.switch(0)
        b.peg(px, py)
        gx, gy = px + DX[k], py + DY[k]
        lx, ly = px + 2 * DX[k], py + 2 * DY[k]
        if ctx.st(gx, gy) == OCC or ctx.unsafe(gx, gy):
            raise RouteError(f"ram via getter {(gx,gy)} busy on layer 0")
        if ctx.st(lx, ly) == OCC or ctx.unsafe(lx, ly):
            raise RouteError(f"ram via landing {(lx,ly)} busy on layer 0")
        b.put(gx, gy, "getter", dir=k)
        ctx.switch(0)
        return (lx, ly)
