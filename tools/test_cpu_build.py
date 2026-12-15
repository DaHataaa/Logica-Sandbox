import time, sys
from arm_cpu import ARM1

t0 = time.time()
try:
    cpu = ARM1(verbose=True)
except Exception as e:
    import traceback; traceback.print_exc()
    print("BUILD FAILED:", e)
    sys.exit(1)
b = cpu.b
from collections import Counter
cnt = Counter()
for (L, x, y), t in b.tok.items():
    cnt[(L, t.split("_")[0].split("|")[0])] += 1
print("built in", round(time.time() - t0, 1), "s")
for L in range(5):
    c = {k[1]: v for k, v in cnt.items() if k[0] == L}
    if c:
        print("layer", L, sum(c.values()), c)
print("routes", len(b.routes))
