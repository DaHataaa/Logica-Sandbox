import time
from ca_build import Board
from cells import Ctx
from ram import RAM, RB_PITCH_X
from rom import const_gate

t0 = time.time()
b = Board(512, 3); ctx = Ctx(b)
ram = RAM(ctx)
# reserve layer-0 cells for the RAM output vias
for bit in range(16):
    px, py = ram.combine_peg[bit]
    b.reserve0(px, py); b.reserve0(px, py + 1); b.reserve0(px, py + 2)
print("RAM placed", round(time.time() - t0, 2), "s blocks", len(b.tok))
pattern = [(i * 3 + 1) & 1 for i in range(16)]
for bit in range(16):
    for bank in (0, 1):
        px, py = ram.data_peg(bit, bank)
        g = const_gate(ctx, px, py - 18, pattern[bit])
        b.peg(px, py)
        b.connect(g["out"], (px, py))
print("data wired", round(time.time() - t0, 2), "s blocks", len(b.tok))
for w in range(32):
    on = 1 if w == 3 else 0
    peg_s = ram.sel_peg[w]
    sg = const_gate(ctx, peg_s[0] + 6, peg_s[1] - 1, on)
    ram.connect_sel(w, sg)
print("sel wired", round(time.time() - t0, 2), "s blocks", len(b.tok), "routes", len(b.routes))
for w in range(32):
    on = 1 if w == 3 else 0
    peg_e = ram.en_peg[w]
    g = const_gate(ctx, peg_e[0] + 10, peg_e[1] - 1, on)
    ram.connect_en(w, g)
print("en wired", round(time.time() - t0, 2), "s blocks", len(b.tok), "routes", len(b.routes))
outs = []
for bit in range(16):
    land = ram.via_out(bit, k=2)
    # route the landing to a peg placed 6 cells below
    dst = (land[0], land[1] + 6)
    b.put(dst[0], dst[1], "peg", dir=0)
    ctx.b.connect(land, dst)
    outs.append(dst)
print("outputs wired", round(time.time() - t0, 2), "s blocks", len(b.tok), "routes", len(b.routes))
sim = b.to_sim()
print("edges", len(sim.e_src))
sim.step(1500)
got = [int(sim.signal(0, *o)) for o in outs]
print("pat", pattern); print("got", got)
assert got == pattern, "RAM mismatch"
print("RAM test OK")
