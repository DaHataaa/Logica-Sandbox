import random
from ca_build import Board, DX, DY

b = Board(64, 2)

# const1: not gate with no inputs, output down -> AND input
n1 = b.gate("not", 10, 10, dir=2)      # out (10,11) reserved -> becomes AND gate cell
a = b.gate("and", 10, 11, dir=2)       # direct connection n1 -> a
# second input of AND: power? no. Use getter tap from a second const
n2 = b.gate("not", 12, 10, dir=2)
b.connect(n2["out"], a["cell"])         # route n2 out -> AND input cell
# route AND output to a peg far away
peg = (10, 40)
b.put(peg[0], peg[1], "peg", dir=0)
b.connect(a["out"], peg)
# check the routed cells
sim = b.to_sim()
ok = False
for t in range(40):
    sim.step()
    if sim.signal(0, *peg):
        ok = True
        print("peg reached at tick", t + 1)
        break
assert ok

# crossing test: two independent wires routed across each other
b = Board(64, 2)
b.put(30, 30, "peg", dir=0); t1 = (30, 30)
b.put(5, 30, "peg", dir=0); t2 = (5, 30)
b.new_net(); s1 = b.gate("not", 5, 5, dir=2); b.connect(s1["out"], t1)
b.new_net(); s2 = b.gate("not", 30, 5, dir=3); b.connect(s2["out"], t2)
sim = b.to_sim(); sim.step(80)
assert sim.signal(0, *t1) and sim.signal(0, *t2), (sim.signal(0, *t1), sim.signal(0, *t2))
print("crossing ok, blocks:", len(b.tok))
print("all builder tests passed")
