import time
from ca_build import Board
from cells import Ctx, connect_many
from rf import RF, or_chain

def const_bit(ctx, x, y, v):
    if v:
        return ctx.g("not", x, y, dir=2)
    ctx.b.put(x, y - 1, "power")
    return ctx.g("not", x, y, dir=2)

t0 = time.time()
b = Board(512, 2)
ctx = Ctx(b)
rf = RF(ctx, x0=24, y0=30, pitchx=9, pitchy=12)
print("tiles placed", round(time.time() - t0, 2), "blocks", len(b.tok))

pattern = [(i * 7 + 3) & 1 for i in range(16)]
D = [const_bit(ctx, 24 + 5 * i, 4, pattern[i]) for i in range(16)]
en_src, en_n_src, selX, selY = {}, {}, {}, {}
for r in range(16):
    en_r = const_bit(ctx, 185, 6 + 4 * r, 1 if r == 5 else 0)
    nen_r = ctx.g("not", 189, 6 + 4 * r, dir=2)
    ctx.w(en_r, nen_r["cell"])
    en_src[r], en_n_src[r] = en_r, nen_r
    selX[r] = const_bit(ctx, 195, 6 + 4 * r, 1 if r == 5 else 0)
    selY[r] = const_bit(ctx, 201, 6 + 4 * r, 1 if r == 5 else 0)

for bit in range(16):
    rf.connect_data(bit, D[bit])
print("data wired", round(time.time() - t0, 2), "blocks", len(b.tok))
for r in range(16):
    rf.connect_en(r, en_src[r], en_n_src[r])
print("en wired", round(time.time() - t0, 2), "blocks", len(b.tok))
for r in range(16):
    rf.connect_selX(r, selX[r])
    rf.connect_selY(r, selY[r])
print("sel wired", round(time.time() - t0, 2), "blocks", len(b.tok))

outX, outY = [], []
for bit in range(16):
    ins = [rf.tiles[r][bit]["rx"] for r in range(16)]
    outX.append(or_chain(ctx, None, None, ins, 420 + 2 * bit, 20))
    ins = [rf.tiles[r][bit]["ry"] for r in range(16)]
    outY.append(or_chain(ctx, None, None, ins, 470 + 2 * bit, 20))
print("chains built", round(time.time() - t0, 2), "blocks", len(b.tok))

sim = b.to_sim()
sim.step(2500)
gx = [sim.signal(0, *outX[i]["cell"]) for i in range(16)]
gy = [sim.signal(0, *outY[i]["cell"]) for i in range(16)]
print("pattern", pattern)
print("read X ", [int(v) for v in gx])
print("read Y ", [int(v) for v in gy])
assert gx == [bool(v) for v in pattern], "X read mismatch"
assert gy == [bool(v) for v in pattern], "Y read mismatch"
print("RF test OK, blocks:", len(b.tok))
