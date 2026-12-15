"""Board + maze router for building Logica-Sandbox circuits programmatically.

Multi-layer: every layer has its own occupancy/routing state.  Logic is built
on layer 0 by default; `ctx.switch(layer)` selects the active layer.
A wire is a path of arrow cells (or bridge cells that jump over one cell).
Every gate placed gets its forward cell reserved so that no other net can use it.
"""

from __future__ import annotations

import heapq

DX = (0, 1, 0, -1)
DY = (-1, 0, 1, 0)
DCH = "urdl"
FREE, RESERVED, OCC = 0, 1, 2


class RouteError(RuntimeError):
    pass


class Board:
    def __init__(self, size=512, layers=5):
        self.size = size
        self.layers = layers
        self.tok = {}        # (layer, x, y) -> token string
        self.state = {}      # (layer, x, y) -> FREE / RESERVED / OCC
        self.owner = {}      # (layer, x, y) -> net id
        self.unsafe = set()  # (layer, x, y) cells behind getters
        self.net_id = 0
        self.cur_net = 0
        self.layer = 0
        self.routes = []

    def switch(self, layer):
        self.layer = layer

    def inb(self, x, y):
        return 0 <= x < self.size and 0 <= y < self.size

    # ------------------------------------------------------------------ basic
    def _k(self, x, y, layer=None):
        return (self.layer if layer is None else layer, x, y)

    def get(self, x, y, layer=None):
        return self.tok.get(self._k(x, y, layer))

    def _raw_put(self, x, y, token, layer):
        self.tok[(layer, x, y)] = token

    def put(self, x, y, name, dir=0, state=False, layer=None, force=False):
        L = self.layer if layer is None else layer
        k = (L, x, y)
        if not self.inb(x, y):
            raise RouteError(f"out of bounds {(x, y)}")
        if self.state.get(k, FREE) == OCC:
            raise RouteError(f"cell {(L,x,y)} busy: {self.tok.get(k)}")
        if not force and self._behind_getter(x, y, L):
            raise RouteError(f"cell {(L,x,y)} is behind a getter")
        self.state[k] = OCC
        self.owner[k] = self.cur_net
        if name == "power":
            tok = "power"
        elif name == "text":
            tok = "text"
        else:
            tok = f"{name}_{'t' if state else 'f'}{DCH[dir]}"
        self.tok[k] = tok
        if name == "getter":
            self.unsafe.add((L, x - DX[dir], y - DY[dir]))
        return (x, y)

    def _behind_getter(self, x, y, L=None):
        return (self.layer if L is None else L, x, y) in self.unsafe

    def reserve0(self, x, y):
        """Mark a layer-0 cell as reserved for a future via peg."""
        k = (0, x, y)
        if self.state.get(k, FREE) == FREE:
            self.state[k] = RESERVED
            self.owner[k] = -1

    def reserve0(self, x, y):
        self.reserve_on(0, x, y)

    def reserve3(self, x, y):
        self.reserve_on(3, x, y)

    def reserve_on(self, layer, x, y):
        k = (layer, x, y)
        if self.state.get(k, FREE) == FREE:
            self.state[k] = RESERVED
            self.owner[k] = -1

    def reserve_peg(self, layer, x, y):
        """Reserve a via-peg cell and protect its 4 neighbours as pads of the
        peg (other nets may not use them, wires ending at the peg may)."""
        k = (layer, x, y)
        if self.state.get(k, FREE) == FREE:
            self.state[k] = RESERVED
            self.owner[k] = -1
        for kk in range(4):
            nx, ny = x + DX[kk], y + DY[kk]
            k2 = (layer, nx, ny)
            if self.inb(nx, ny) and self.state.get(k2, FREE) == FREE:
                self.state[k2] = RESERVED
                self.owner[k2] = ("pad", (x, y))

    def reserve(self, x, y, layer=None):
        L = self.layer if layer is None else layer
        k = (L, x, y)
        if self.state.get(k, FREE) != FREE:
            raise RouteError(f"cannot reserve {(L,x,y)} (busy)")
        self.state[k] = RESERVED
        self.owner[k] = self.cur_net

    def new_net(self, label=""):
        self.net_id += 1
        self.cur_net = self.net_id
        return self.net_id

    # ------------------------------------------------------------------ router
    def _free_for_path(self, x, y, dst, L):
        if (x, y) == dst:
            return True
        if not self.inb(x, y):
            return False
        if self.state.get((L, x, y), FREE) != FREE:
            return False
        if (L, x, y) in self.unsafe:
            return False
        return True

    def route_path(self, start, dst, max_nodes=80000, hw=1.25, turn_cost=2.0,
                   bridge_cost=1.5, layer=None):
        L = self.layer if layer is None else layer
        if start == dst:
            return []
        sx, sy = start
        tx, ty = dst
        st0 = self.state.get((L, sx, sy), FREE)
        if st0 != RESERVED and not self._free_for_path(sx, sy, dst, L):
            raise RouteError(f"route start {start} blocked on layer {L}")
        size = self.size
        state = self.state
        unsafe = self.unsafe
        owner = self.owner
        dx, dy = DX, DY
        heappush, heappop = heapq.heappush, heapq.heappop
        best = {(sx, sy, -1): 0.0}
        parent = {}
        pq = [((abs(sx - tx) + abs(sy - ty)) * hw, 0.0, 0, sx, sy, -1)]
        seq = 1
        goal = None
        expanded = 0
        pad_key = ("pad", dst)
        def pad_near(cx, cy):
            # extra cost for cells touching another gate's pad: keeps routes in
            # the middle of corridors instead of walling gates off
            for kk in range(4):
                ox, oy = cx + dx[kk], cy + dy[kk]
                own = owner.get((L, ox, oy))
                if type(own) is tuple and own[0] == "pad":
                    return 2.5
            return 0.0
        def usable(cx, cy):
            kk = (L, cx, cy)
            st = state.get(kk, FREE)
            if st == FREE:
                return kk not in unsafe
            if st == RESERVED and owner.get(kk) == pad_key:
                return kk not in unsafe
            return False
        while pq:
            f, ng_, _, x, y, inc = heappop(pq)
            g = -ng_
            if g > best.get((x, y, inc), 1e18) + 1e-9:
                continue
            expanded += 1
            if expanded > max_nodes:
                break
            if goal is not None and f >= goal[0]:
                break
            for d in (3, 1, 0, 2):
                tc = 0.0 if inc in (-1, d) else turn_cost
                nx = x + dx[d]; ny = y + dy[d]
                if nx == tx and ny == ty:
                    ng = g + tc
                    if goal is None or ng < goal[0]:
                        goal = (ng, (x, y, inc), d, "arrow")
                    continue
                if 0 <= nx < size and 0 <= ny < size:
                    nst = state.get((L, nx, ny), FREE)
                    if (nst == FREE and (L, nx, ny) not in unsafe) or \
                       (nst == RESERVED and owner.get((L, nx, ny)) == pad_key and (L, nx, ny) not in unsafe):
                        ng = g + tc + 1.0 + pad_near(nx, ny)
                        key = (nx, ny, d)
                        if ng < best.get(key, 1e18) - 1e-9:
                            best[key] = ng
                            parent[key] = ((x, y, inc), d, "arrow")
                            seq += 1
                            heappush(pq, (ng + (abs(nx - tx) + abs(ny - ty)) * hw, -ng, seq, nx, ny, d))
                if state.get((L, nx, ny), FREE) != OCC:
                    continue          # bridge only over occupied cells (never reserved)
                bx = x + 2 * dx[d]; by = y + 2 * dy[d]
                if 0 <= bx < size and 0 <= by < size:
                    if bx == tx and by == ty:
                        ng = g + tc + bridge_cost
                        if goal is None or ng < goal[0]:
                            goal = (ng, (x, y, inc), d, "bridge")
                        continue
                    bst = state.get((L, bx, by), FREE)
                    if (bst == FREE or (bst == RESERVED and owner.get((L, bx, by)) == pad_key)) and (L, bx, by) not in unsafe and (bx, by) != dst:
                        ng = g + tc + bridge_cost + pad_near(bx, by)
                        key = (bx, by, d)
                        if ng < best.get(key, 1e18) - 1e-9:
                            best[key] = ng
                            parent[key] = ((x, y, inc), d, "bridge")
                            seq += 1
                            heappush(pq, (ng + (abs(bx - tx) + abs(by - ty)) * hw, -ng, seq, bx, by, d))
        if goal is None:
            raise RouteError(f"route {start} -> {dst} failed on layer {L} ({expanded} nodes)")
        _, gstate, gd, gkind = goal
        cells = [(gstate[0], gstate[1], gd, gkind)]
        st = gstate
        while st in parent:
            pst, pd, kind = parent[st]
            cells.append((pst[0], pst[1], pd, kind))
            st = pst
        cells.reverse()
        if not cells or cells[0][0] != sx or cells[0][1] != sy:
            raise RouteError(f"route reconstruction failed {start}->{dst}")
        return cells

    def connect(self, src, dst, max_nodes=30000):
        """Route from src (reserved output cell or free cell) to dst cell."""
        if src == dst:
            return []
        L = self.layer
        if self.state.get((L, src[0], src[1]), FREE) == RESERVED:
            self.cur_net = self.owner.get((L, src[0], src[1]), self.cur_net)
        cells = None
        last_err = None
        wlist = (1.5,) if getattr(self, "fast_fail", False) else (2.4, 1.8, 1.4, 1.15, 1.0, 0.9, 0.8)
        for hw in wlist:
            try:
                cells = self.route_path(src, dst, max_nodes=(3000 if getattr(self, "fast_fail", False) else max_nodes), hw=hw)
                break
            except RouteError as e:
                last_err = e
        if cells is None:
            raise last_err
        for (x, y, d, kind) in cells:
            k = (L, x, y)
            st = self.state.get(k, FREE)
            if st == OCC:
                raise RouteError(f"path cell {(L,x,y)} already occupied")
            self.put(x, y, "bridge" if kind == "bridge" else "arrow", dir=d)
        self.routes.append((src, dst, len(cells)))
        return cells

    def tap(self, cell, k, dst, max_nodes=30000):
        """Fan-out: place a getter on side k of `cell` (reads its state) and
        route from the getter's forward cell to dst.  Atomic on failure."""
        L = self.layer
        gx, gy = cell[0] + DX[k], cell[1] + DY[k]
        fx, fy = cell[0] + 2 * DX[k], cell[1] + 2 * DY[k]
        if not self.inb(fx, fy) or not self.inb(gx, gy):
            raise RouteError(f"tap out of bounds {cell} side {k}")
        if self.state.get((L, gx, gy), FREE) != FREE:
            raise RouteError(f"tap getter cell {(gx, gy)} busy")
        if (L, gx, gy) in self.unsafe:
            raise RouteError(f"tap getter cell {(gx, gy)} behind getter")
        lf = self.state.get((L, fx, fy), FREE)
        if lf != FREE and (fx, fy) != dst:
            raise RouteError(f"tap landing {(fx, fy)} busy")
        cells = []
        self.state[(L, gx, gy)] = RESERVED
        try:
            if (fx, fy) != dst:
                cells = self.route_path((fx, fy), dst, max_nodes=max_nodes)
                for (x, y, d, kind) in cells:
                    if self.state.get((L, x, y), FREE) != FREE:
                        raise RouteError(f"tap path cell {(x, y)} busy")
        finally:
            if self.state.get((L, gx, gy)) == RESERVED:
                self.state.pop((L, gx, gy), None)
        self.put(gx, gy, "getter", dir=k)
        for (x, y, d, kind) in cells:
            self.put(x, y, "bridge" if kind == "bridge" else "arrow", dir=d)
        self.routes.append(((gx, gy), dst, len(cells) + 1))
        return cells

    # ------------------------------------------------------------------ helpers
    def gate(self, name, x, y, dir=None, state=False):
        L = self.layer
        for d in ([dir] if dir is not None else [2, 1, 0, 3]):
            nx, ny = x + DX[d], y + DY[d]
            if not self.inb(nx, ny):
                continue
            fst = self.state.get((L, nx, ny), FREE)
            if fst == RESERVED:
                own = self.owner.get((L, nx, ny))
                if not (isinstance(own, tuple) and own and own[0] == "pad"):
                    continue
            if fst == OCC:
                t = self.tok.get((L, nx, ny), "")
                if t.startswith(("arrow_", "bridge_", "getter_")):
                    continue
            if self.state.get((L, x, y), FREE) not in (FREE, RESERVED):
                break
            if self._behind_getter(x, y, L):
                break
            self.put(x, y, name, dir=d, state=state)
            if fst == FREE:
                self.reserve(nx, ny)
            elif fst == RESERVED:
                # forward cell was a protection pad: claim it as this gate's output
                kk = (L, nx, ny)
                self.state[kk] = RESERVED
                self.owner[kk] = self.cur_net
            # protect the access cells of this gate from being used as wire
            # corridors by unrelated nets (they stay usable as fan-out taps
            # and as the final entry cell of a wire that ends at this gate)
            for k in range(4):
                px2, py2 = x + DX[k], y + DY[k]
                if (px2, py2) == (nx, ny):
                    continue
                kk = (L, px2, py2)
                if self.inb(px2, py2) and self.state.get(kk, FREE) == FREE:
                    self.state[kk] = RESERVED
                    self.owner[kk] = ("pad", (x, y))
            return {"cell": (x, y), "out": (nx, ny), "dir": d, "name": name}
        raise RouteError(f"cannot place gate {name} at {(x, y)} layer {L}")

    def peg(self, x, y, layer=None):
        """Place a peg (can sit on an empty cell)."""
        L = self.layer if layer is None else layer
        k = (L, x, y)
        if self.state.get(k, FREE) not in (FREE, RESERVED):
            raise RouteError(f"peg cell {(L,x,y)} busy")
        self.state[k] = OCC
        self.owner[k] = self.cur_net
        self.tok[k] = "peg_fu"

    def text(self, layer, x, y, t_true, t_false, state=False):
        s = "t" if state else "f"
        tok = f"text_{s}f|{t_true.replace(' ', '_')}|{t_false.replace(' ', '_')}"
        self._raw_put(x, y, tok, layer)

    def text_raw(self, layer, x, y, token, state=False):
        s = "t" if state else "f"
        self._raw_put(x, y, f"text_{s}f|{token}", layer)

    def to_sim(self):
        from casim import Sim
        sim = Sim(self.size, self.layers)
        for (layer, x, y), tok in self.tok.items():
            sim.set(layer, x, y, tok)
        sim.build()
        return sim
