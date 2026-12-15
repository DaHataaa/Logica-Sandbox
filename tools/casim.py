"""Exact Python replica of Logica-Sandbox SimulationEngine (cellular automaton).

Semantics copied from src/main/java/com/app/core/SimulationEngine.java:

  * every non-empty cell has a boolean signal (state)
  * ns[i] = number of currently active contributions arriving at cell i
      - arrow/and/or/xor/not : one cell forward
      - bridge               : two cells forward (cell between is skipped)
      - power                : +1 to every orthogonal non-empty neighbour
      - getter (g, dir d)    : any block at g-d contributes to g AND to g+d
  * new state is computed for every cell from the *previous* tick ns:
      and -> ns>1, or -> ns>=1, xor -> ns odd, not -> ns==0,
      peg -> ns>=1 or a peg on another layer at the same (x,y) has ns>=1,
      text/getter/arrow/bridge -> ns>0, power -> true
  * all cells update simultaneously

The engine is vectorised with numpy: an explicit edge list (src -> dst) is built
once, then each tick is a bincount over the active sources.
"""

from __future__ import annotations

import numpy as np

EMPTY, ARROW, AND, OR, XOR, NOT, BRIDGE, POWER, GETTER, PEG, TEXT = range(11)

TYPE_ID = {
    "0": EMPTY, "arrow": ARROW, "and": AND, "or": OR, "xor": XOR,
    "not": NOT, "bridge": BRIDGE, "power": POWER, "getter": GETTER,
    "peg": PEG, "text": TEXT,
}
TYPE_NAME = ["0", "arrow", "and", "or", "xor", "not", "bridge", "power",
             "getter", "peg", "text"]
DIR_ID = {"u": 0, "r": 1, "d": 2, "l": 3}
DX = (0, 1, 0, -1)
DY = (-1, 0, 1, 0)


def parse_token(tok: str):
    """Return (type_id, dir_id, state, text). Mirrors World.setBlock."""
    if tok == "0":
        return EMPTY, 0, False, None
    body, _, texts = tok.partition("|")
    if body == "power":
        return POWER, 0, True, None
    if body == "peg":
        return PEG, 0, False, None
    if body == "text":
        return TEXT, 0, False, (texts or "TRUE|FALSE").replace("_", " ")
    if "_" not in body:
        return EMPTY, 0, False, None
    name, rest = body.split("_", 1)
    if len(rest) < 2:
        return EMPTY, 0, False, None
    t = TYPE_ID.get(name, EMPTY)
    d = DIR_ID.get(rest[1], 0)
    st = (t == POWER) or (rest[0] == "t")
    return t, d, st, ((texts or "TRUE|FALSE").replace("_", " ") if t == TEXT else None)


class Sim:
    def __init__(self, size=512, layers=5):
        self.size, self.layers = size, layers
        self.n = size * size * layers
        self.type = np.zeros(self.n, np.int8)
        self.dir = np.zeros(self.n, np.int8)
        self.state = np.zeros(self.n, bool)
        self.text = {}
        self._edges_dirty = True

    # ---------------- construction ----------------
    def idx(self, layer, x, y):
        return (layer * self.size + y) * self.size + x

    def xyz(self, i):
        x = i % self.size
        y = (i // self.size) % self.size
        return i // (self.size * self.size), x, y

    def set(self, layer, x, y, tok):
        if not (0 <= x < self.size and 0 <= y < self.size and 0 <= layer < self.layers):
            return
        t, d, st, tx = parse_token(tok)
        i = self.idx(layer, x, y)
        self.type[i], self.dir[i], self.state[i] = t, d, st
        if t == TEXT:
            self.text[i] = tx
        else:
            self.text.pop(i, None)
        self._edges_dirty = True

    def get(self, layer, x, y):
        i = self.idx(layer, x, y)
        t = int(self.type[i])
        if t == EMPTY:
            return "0"
        if t == POWER:
            return "power"
        s = "t" if self.state[i] else "f"
        if t == TEXT:
            return f"text_{s}f|{self.text.get(i, 'TRUE|FALSE').replace(' ', '_')}"
        return f"{TYPE_NAME[t]}_{s}{'urdl'[int(self.dir[i])]}"

    # ---------------- file io ----------------
    @classmethod
    def load(cls, path):
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
        size = layers = None
        for ln in lines:
            if ln.startswith("size="):
                size = int(ln[5:])
            elif ln.startswith("layers="):
                layers = int(ln[7:])
            elif ln.startswith("#layer"):
                break
        sim = cls(size, layers)
        layer, y, data = -1, 0, False
        for ln in lines:
            s = ln.strip()
            if s.startswith("#layer"):
                layer = int(s.split()[1]); y = 0; data = True
                continue
            if s == "---":
                data = False
                continue
            if not data or layer < 0:
                continue
            toks = s.split()
            for x, tok in enumerate(toks):
                if tok != "0":
                    sim.set(layer, x, y, tok)
            y += 1
        sim.build()
        return sim

    def save(self, path):
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write("#LOGICMAP v1.0\n")
            f.write(f"size={self.size}\nlayers={self.layers}\n---\n")
            for L in range(self.layers):
                f.write(f"#layer {L}\n")
                for y in range(self.size):
                    row = []
                    for x in range(self.size):
                        row.append(self.get(L, x, y))
                    f.write(" ".join(row) + "\n")
                f.write("---\n")

    # ---------------- netlist ----------------
    def build(self):
        """Precompute the edge list src -> dst (all block types)."""
        size, layers = self.size, self.layers
        typ = self.type
        src, dst = [], []

        # forward edges
        for t, step in ((ARROW, 1), (AND, 1), (OR, 1), (XOR, 1), (NOT, 1), (BRIDGE, 2)):
            ids = np.nonzero(typ == t)[0]
            if ids.size == 0:
                continue
            L = ids // (size * size)
            rem = ids % (size * size)
            y, x = rem // size, rem % size
            d = self.dir[ids]
            nx = x + np.array([DX[k] for k in d]) * step
            ny = y + np.array([DY[k] for k in d]) * step
            ok = (nx >= 0) & (nx < size) & (ny >= 0) & (ny < size)
            src.append(ids[ok])
            dst.append((L[ok] * size + ny[ok]) * size + nx[ok])

        # power -> orthogonal non-empty neighbours (always active)
        ids = np.nonzero(typ == POWER)[0]
        if ids.size:
            L = ids // (size * size)
            rem = ids % (size * size)
            y, x = rem // size, rem % size
            for k in range(4):
                nx, ny = x + DX[k], y + DY[k]
                ok = (nx >= 0) & (nx < size) & (ny >= 0) & (ny < size)
                nid = (L * size + ny) * size + nx
                ok &= typ[nid] != EMPTY
                src.append(ids[ok])
                dst.append(nid[ok])

        # getter edges: block i feeds getter g at i+step[k] (dir k) and cell g+step[k]
        ids = np.nonzero(typ != EMPTY)[0]
        L = ids // (size * size)
        rem = ids % (size * size)
        y, x = rem // size, rem % size
        got = {}  # source idx -> list of targets (accumulated)
        for k in range(4):
            nx, ny = x + DX[k], y + DY[k]
            ok = (nx >= 0) & (nx < size) & (ny >= 0) & (ny < size)
            gid = (L * size + ny) * size + nx
            ok &= (typ[gid] == GETTER) & (self.dir[gid] == k)
            gx, gy = nx + DX[k], ny + DY[k]
            ok &= (gx >= 0) & (gx < size) & (gy >= 0) & (gy < size)
            s_ok = ids[ok]
            g_ok = gid[ok]
            t_ok = (L[ok] * size + gy[ok]) * size + gx[ok]
            src.append(s_ok); dst.append(g_ok)
            src.append(s_ok); dst.append(t_ok)

        edges = list(zip(np.concatenate(src).tolist(), np.concatenate(dst).tolist()))
        # merge duplicate edges into weights
        acc = {}
        for s, d in edges:
            acc[(s, d)] = acc.get((s, d), 0) + 1
        self.e_src = np.fromiter((k[0] for k in acc), np.int64, len(acc))
        self.e_dst = np.fromiter((k[1] for k in acc), np.int64, len(acc))
        self.e_w = np.fromiter((v for v in acc.values()), np.int32, len(acc))
        self._edges_dirty = False
        self.tick_no = 0

    # ---------------- simulation ----------------
    def step(self, ticks=1):
        size = self.size
        typ = self.type
        for _ in range(ticks):
            self.state[typ == POWER] = True
            active = self.state[self.e_src]
            ns = np.bincount(self.e_dst[active], weights=self.e_w[active],
                             minlength=self.n).astype(np.int32)

            new = np.zeros(self.n, bool)
            new[typ == POWER] = True
            new[typ == AND] = ns[typ == AND] > 1
            new[typ == OR] = ns[typ == OR] >= 1
            new[typ == XOR] = (ns[typ == XOR] & 1) == 1
            new[typ == NOT] = ns[typ == NOT] == 0
            for t in (ARROW, BRIDGE, GETTER, TEXT):
                m = typ == t
                new[m] = ns[m] > 0
            # pegs (cross-layer coupling uses ns, like the Java engine)
            if np.any(typ == PEG):
                n3 = ns.reshape(self.layers, size, size)
                p3 = (typ == PEG).reshape(self.layers, size, size)
                any_other = (p3 & (n3 >= 1)).any(axis=0)
                pm = typ == PEG
                new[pm] = (ns[pm] >= 1) | np.tile(any_other, (self.layers, 1, 1)).ravel()[pm]
            self.state = new
            self.tick_no += 1
        return self.state

    # ---------------- inspection ----------------
    def signal(self, layer, x, y):
        return bool(self.state[self.idx(layer, x, y)])


def demo():
    """Tiny self-check of every propagation rule."""
    s = Sim(32, 3)
    # power drives an arrow chain of length 3
    s.set(0, 1, 1, "power")
    for x in (2, 3, 4):
        s.set(0, x, 1, "arrow_fr")
    s.build()
    seen = []
    for t in range(6):
        seen.append(s.signal(0, 4, 1))
        s.step()
    assert seen == [False, False, False, True, True, True], seen

    # not gate with no inputs is TRUE, one input -> FALSE
    s = Sim(32, 3)
    s.set(0, 5, 5, "not_ff")
    s.build(); s.step(3)
    assert s.signal(0, 5, 5) is True
    s.set(0, 4, 5, "power")
    s.build(); s.step(3)
    assert s.signal(0, 5, 5) is False

    # getter reads the cell behind it and pushes two cells ahead
    s = Sim(32, 3)
    s.set(0, 1, 1, "power")
    s.set(0, 2, 1, "getter_fr")
    s.set(0, 3, 1, "peg_fr")
    s.build(); s.step(3)
    assert s.signal(0, 3, 1) is True

    # bridge skips the middle cell
    s = Sim(32, 3)
    s.set(0, 1, 1, "power")
    s.set(0, 2, 1, "bridge_fr")
    s.set(0, 3, 1, "peg_fr")   # skipped middle cell must not be affected
    s.set(0, 4, 1, "peg_fr")
    s.build(); s.step(3)
    assert s.signal(0, 4, 1) is True
    assert s.signal(0, 3, 1) is False

    # peg mirrors across layers
    s = Sim(32, 3)
    s.set(0, 1, 1, "power")
    s.set(0, 2, 1, "peg_fr")
    s.set(1, 2, 1, "peg_fr")
    s.set(1, 2, 2, "getter_fd")
    s.build(); s.step(4)
    assert s.signal(1, 2, 2) is True
    print("casim self-check OK")


if __name__ == "__main__":
    demo()
