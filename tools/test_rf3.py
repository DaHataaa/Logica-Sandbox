import time
from ca_build import Board, RouteError
from cells import Ctx
from rf2 import RF2, PX, PY

def const_bit(ctx, x, y, v):
    if v:
        return ctx.g("not", x, y, dir=2)
    ctx.b.put(x, y - 1, "power")
    return ctx.g("not", x, y, dir=2)

t0 = time.time()
b = Board(512, 3)
ctx = Ctx(b)
X0, Y0 = 30, 16
rf = RF2(ctx, x0=X0, y0=Y0)
print("RF placed", round(time.time() - t0, 2), "s blocks", len(b.tok))

pattern = [(i * 7 + 3) & 1 for i in range(16)]
# D sources on top
for bit in range(16):
    d = const_bit(ctx, X0 + PX * bit, 4, pattern[bit])
    rf.connect_d(bit, d)
print("D wired", round(time.time() - t0, 2), "s blocks", len(b.tok))

# en / sel sources: 3 decoders simulated by constants; register 5 selected
for r in range(16):
    ty = Y0 + PY * r
    en = const_bit(ctx, 6, ty + 0, 1 if r == 5 else 0)
    sx = const_bit(ctx, 10, ty + 6, 1 if r == 5 else 0)
    sy = const_bit(ctx, 14, ty + 10, 1 if r == 5 else 0)
    rf.connect_en(r, en)
    rf.connect_selx(r, sx)
    rf.connect_sely(r, sy)
print("word lines wired", round(time.time() - t0, 2), "s blocks", len(b.tok))

# outputs: state of the chain output buffer gates
outsx = [rf.x_buf[bit]["cell"] for bit in range(16)]
outsy = [rf.y_buf[bit]["cell"] for bit in range(16)]
print("outputs pegged", round(time.time() - t0, 2), "s blocks", len(b.tok))

sim = b.to_sim()
print("sim built, edges", len(sim.e_src))
sim.step(3000)
gx = [sim.signal(0, *outsx[i]) for i in range(16)]
gy = [sim.signal(0, *outsy[i]) for i in range(16)]
print("pattern", pattern)
print("read X ", [int(v) for v in gx])
print("read Y ", [int(v) for v in gy])
assert gx == [bool(v) for v in pattern], "X mismatch"
assert gy == [bool(v) for v in pattern], "Y mismatch"
print("RF2 test OK, blocks:", len(b.tok))
