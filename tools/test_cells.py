from ca_build import Board, RouteError
from cells import Ctx, latch_tile, connect_many

def build(d_val, en_val):
    b = Board(90, 2)
    ctx = Ctx(b)
    # const source for D: not gate (no input) = 1, or not gate fed by power = 0
    if d_val:
        d = ctx.g("not", 8, 8)
    else:
        b.put(8, 7, "power")
        d = ctx.g("not", 8, 8)      # power above it -> not outputs 0
    if en_val:
        en = ctx.g("not", 8, 30)
    else:
        b.put(8, 29, "power")
        en = ctx.g("not", 8, 30)
    lat = latch_tile(ctx, 30, 30)
    connect_many(ctx, d, [lat["a2"]["cell"]])
    connect_many(ctx, en, [lat["a2"]["cell"], lat["nen"]["cell"]])
    return b, lat

for dv in (0, 1):
    for ev in (0, 1):
        b, lat = build(dv, ev)
        sim = b.to_sim()
        sim.step(120)
        q = sim.signal(0, *lat["o"]["cell"])
        print(f"D={dv} en={ev} -> Q={q}  (expected {dv if ev else None})")
        if ev:
            assert q == bool(dv)
print("latch tests done")
