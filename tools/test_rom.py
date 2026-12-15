import time
from ca_build import Board
from cells import Ctx
from rom import ROM, const_gate

t0 = time.time()
b = Board(512, 3); ctx = Ctx(b)
rom = ROM(ctx)
pat = [(i * 5 + 1) & 1 for i in range(24)]
for bit in range(24):
    rom.set_bit(5, bit, pat[bit])
    rom.set_bit(6, bit, 1 - pat[bit])
for w in range(128):
    bi = w // 64; local = w % 64
    bx = rom.bank_x[bi]; ry = rom.y0 + 4 * local
    px, py = bx - 3, ry
    g = const_gate(ctx, px - 7, py - 1, 1 if w == 5 else 0)
    rom.connect_sel(w, g)
outs = []
for bit in range(24):
    px = rom.bank_x[0] + 3 * bit + 3
    for yy in (503, 504, 505):
        b.reserve0(px, yy)
for bit in range(24):
    px = rom.bank_x[0] + 3 * bit + 3
    dst_peg = (px, 506)
    b.put(dst_peg[0], dst_peg[1], "peg", dir=0)
    rom.via_out(bit, 0, dst_peg, px, 503, k=2)
    outs.append(dst_peg)
sim = b.to_sim(); sim.step(800)
got = [int(sim.signal(0, *o)) for o in outs]
print("pat", pat)
print("got", got)
assert got == pat, "ROM mismatch"
print("ROM test OK", round(time.time() - t0, 2), "s blocks", len(b.tok))
