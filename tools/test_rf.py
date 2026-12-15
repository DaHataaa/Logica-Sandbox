import time
from ca_build import Board, RouteError
from cells import Ctx, connect_many
from rf import RF, or_chain

def const_bit(ctx, x, y, v):
    """A gate whose state is the constant v (dir=2). v=1: bare not; v=0: power above not."""
    if v:
        return ctx.g("not", x, y, dir=2)
    ctx.b.put(x, y - 1, "power")
    return ctx.g("not", x, y, dir=2)

t0 = time.time()
b = Board(400, 2)
ctx = Ctx(b)
rf = RF(ctx, x0=14, y0=16)
print("tiles placed", round(time.time() - t0, 2), "blocks", len(b.tok))

pattern = [(i * 7 + 3) & 1 for i in range(16)]
D = [const_bit(ctx, 14 + 8 * i, 4, pattern[i]) for i in range(16)]
print("D placed", round(time.time() - t0, 2))

# enable and selects: register 5 is enabled/selected
en_src = {}
en_n_src = {}
selX = {}
selY = {}
for r in range(16):
    # place sources on the right side
    en_r = const_bit(ctx, 150, 4 + 3 * r, 1 if r == 5 else 0)
    # inverter of en_r placed below source? build NOT gate reading en_r
    nen_r = ctx.g("not", 154, 4 + 3 * r, dir=2)
    ctx.w(en_r, nen_r["cell"])
    en_src[r], en_n_src[r] = en_r, nen_r
    sx = const_bit(ctx, 160, 4 + 3 * r, 1 if r == 5 else 0)
    sy = const_bit(ctx, 166, 4 + 3 * r, 1 if r == 5 else 0)
    selX[r], selY[r] = sx, sy
print("sources placed", round(time.time() - t0, 2))

for bit in range(16):
    rf.connect_data(bit, D[bit])
print("data wired", round(time.time() - t0, 2))
for r in range(16):
    rf.connect_en(r, en_src[r], en_n_src[r])
print("en wired", round(time.time() - t0, 2))
for r in range(16):
    rf.connect_selX(r, selX[r])
    rf.connect_selY(r, selY[r])
print("sel wired", round(time.time() - t0, 2), "blocks", len(b.tok))

# read chains: for each bit, chain of rx outputs (X port) placed to the right
outX = []
outY = []
for bit in range(16):
    ins = [rf.tiles[r][bit]["rx"] for r in range(16)]
    ch = or_chain(ctx, None, None, ins, 220 + 2 * bit, 20)
    outX.append(ch)
    ins = [rf.tiles[r][bit]["ry"] for r in range(16)]
    ch = or_chain(ctx, None, None, ins, 260 + 2 * bit, 20)
    outY.append(ch)
print("chains built", round(time.time() - t0, 2), "blocks", len(b.tok))

sim = b.to_sim()
sim.step(600)
gx = [sim.signal(0, *outX[i]["cell"]) for i in range(16)]
gy = [sim.signal(0, *outY[i]["cell"]) for i in range(16)]
print("pattern", pattern)
print("read X ", [int(v) for v in gx])
print("read Y ", [int(v) for v in gy])
assert gx == [bool(v) for v in pattern], "X read mismatch"
assert gy == [bool(v) for v in pattern], "Y read mismatch"
print("RF test OK, blocks:", len(b.tok))
