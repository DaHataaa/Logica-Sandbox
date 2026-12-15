"""Cell library on top of Board: latches, fan-out distribution, helpers."""

from ca_build import Board, DX, DY, DCH, FREE, RESERVED, OCC, RouteError

DEBUG_FAN = False
FAST = False


class Ctx:
    def __init__(self, board: Board):
        self.b = board

    def switch(self, layer):
        self.b.switch(layer)

    def g(self, name, x, y, dir=None):
        return self.b.gate(name, x, y, dir=dir)

    def w(self, src, dst):
        s = src["out"] if isinstance(src, dict) else src
        return self.b.connect(s, dst)

    def tap(self, cell, k, dst):
        return self.b.tap(cell, k, dst)

    def put(self, x, y, name, dir=0, state=False):
        return self.b.put(x, y, name, dir=dir, state=state)

    def st(self, x, y):
        return self.b.state.get((self.b.layer, x, y), FREE)

    def unsafe(self, x, y):
        return (self.b.layer, x, y) in self.b.unsafe


def free_sides(ctx, cell):
    """Usable tap sides of a signal cell: list of (k, landing_cell)."""
    cx, cy = cell
    out = []
    for k in (2, 1, 0, 3):
        gx, gy = cx + DX[k], cy + DY[k]
        lx, ly = cx + 2 * DX[k], cy + 2 * DY[k]
        if not ctx.b.inb(lx, ly):
            continue
        if ctx.st(gx, gy) != FREE or ctx.unsafe(gx, gy):
            continue
        if ctx.st(lx, ly) == FREE and not ctx.unsafe(lx, ly):
            out.append((k, (lx, ly)))
    return out


def open_score(ctx, x, y):
    n = 0
    for dx in range(-2, 3):
        for dy in range(-2, 3):
            xx, yy = x + dx, y + dy
            if ctx.b.inb(xx, yy) and ctx.st(xx, yy) == FREE and not ctx.unsafe(xx, yy):
                n += 1
    return n


def find_open_hub(ctx, cx, cy, maxr=90):
    for min_score in (23, 20, 15, 11):
        for r in range(0, maxr):
            for dx in range(-r, r + 1):
                for dy in ((-r, r) if abs(dx) != r else range(-r, r + 1)):
                    x, y = cx + dx, cy + dy
                    if not ctx.b.inb(x, y) or ctx.st(x, y) != FREE or ctx.unsafe(x, y):
                        continue
                    if open_score(ctx, x, y) < min_score:
                        continue
                    ok = True
                    sides = 0
                    for k in range(4):
                        nx, ny = x + DX[k], y + DY[k]
                        if not ctx.b.inb(nx, ny) or ctx.st(nx, ny) != FREE or ctx.unsafe(nx, ny):
                            ok = False
                            break
                        lx, ly = x + 2 * DX[k], y + 2 * DY[k]
                        if ctx.b.inb(lx, ly) and ctx.st(lx, ly) == FREE and not ctx.unsafe(lx, ly):
                            sides += 1
                    if ok and sides >= (3 if min_score >= 20 else 2):
                        return (x, y)
    return None


def expand(ctx, cell):
    """Place getters on all usable sides of `cell` and reserve their landing
    cells as fan-out ports.  Returns list of reserved landing cells."""
    b = ctx.b
    L = b.layer
    ports = []
    cx, cy = cell
    for k in (2, 1, 0, 3):
        gx, gy = cx + DX[k], cy + DY[k]
        lx, ly = cx + 2 * DX[k], cy + 2 * DY[k]
        if not b.inb(lx, ly):
            continue
        gst = ctx.st(gx, gy)
        if gst == RESERVED:
            if b.owner.get((L, gx, gy)) != ("pad", cell):
                continue
        elif gst != FREE:
            continue
        if ctx.unsafe(gx, gy):
            continue
        if ctx.st(lx, ly) != FREE or ctx.unsafe(lx, ly):
            continue
        # landing must have at least two usable exits besides the getter
        exits = 0
        for kk in range(4):
            ex, ey = lx + DX[kk], ly + DY[kk]
            if (ex, ey) == (gx, gy):
                continue
            if b.inb(ex, ey) and ctx.st(ex, ey) == FREE and not ctx.unsafe(ex, ey):
                exits += 1
        if exits < 2:
            continue
        b.put(gx, gy, "getter", dir=k)
        b.state[(L, lx, ly)] = RESERVED
        b.owner[(L, lx, ly)] = b.cur_net
        ports.append((lx, ly))
    return ports


def connect_many(ctx, src, dsts):
    """Connect one source (handle or cell) to several destination gate cells
    using a tree of getter taps and OR buffers."""
    cell = src["cell"] if isinstance(src, dict) else src
    pending = list(dsts)
    if not pending:
        return
    ports = expand(ctx, cell)
    _dist_ports(ctx, ports, pending)


def _dist_ports(ctx, ports, pending, depth=0):
    if not pending:
        return
    if not ports:
        raise RouteError(f"fan-out: no ports for {len(pending)} dsts (near {pending[0]})")
    progress = True
    while pending and ports and progress:
        progress = False
        if len(ports) == 1 and len(pending) > 1:
            break
        dst = pending[0]
        best_i, best_len = -1, 10 ** 9
        errs = []
        for pi, p in enumerate(ports):
            cells = None
            e_last = None
            wlist = (1.5,) if FAST else (2.4, 1.8, 1.4, 1.15, 1.0, 0.9, 0.8)
            budget = 2500 if FAST else 25000
            for hw in wlist:
                try:
                    cells = ctx.b.route_path(p, dst, max_nodes=budget, hw=hw)
                    break
                except RouteError as e:
                    e_last = e
            if cells is None:
                errs.append(str(e_last)[:50]); continue
            if len(cells) < best_len:
                best_i, best_len = pi, len(cells)
        if DEBUG_FAN:
            print("  "*depth, f"direct ports {ports} -> {dst}: best {best_i} {best_len} errs {errs[:2]}")
        if best_i >= 0:
            ctx.b.connect(ports[best_i], dst)
            ports.pop(best_i)
            pending.pop(0)
            progress = True
    if not pending:
        return
    if depth > (4 if FAST else 14):
        raise RouteError(f"fan-out too deep, {len(pending)} left near {pending[0]}")
    while pending and ports:
        if len(ports) == 1:
            take = len(pending)
        else:
            take = max(2, (len(pending) + len(ports) - 1) // len(ports))
        group, pending = pending[:take], pending[take:]
        gx = int(sum(d[0] for d in group) / len(group))
        gy = int(sum(d[1] for d in group) / len(group))
        done = False
        last_err = None
        first_err = None
        bx, by = gx, gy
        for attempt in range(1 if FAST else 12):
            port = min(ports, key=lambda p: abs(p[0] - bx) + abs(p[1] - by))
            # place the hub next to the PORT (open area near the source), never
            # next to the far-away destinations (that would seal them off)
            hub = find_open_hub(ctx, port[0], port[1])
            if hub is None:
                last_err = RouteError("no hub candidate")
                continue
            try:
                buf = ctx.g("or", hub[0], hub[1], dir=None)
            except RouteError as e:
                last_err = e
                if first_err is None: first_err = ("gate", hub, str(e))
                ports.remove(port); ports.append((port[0], port[1] - 9))
                continue
            try:
                ctx.b.connect(port, buf["cell"])
            except RouteError as e:
                last_err = e
                if first_err is None: first_err = ("connect", port, hub, str(e))
                continue
            ports.remove(port)
            new_ports = expand(ctx, buf["cell"])
            if DEBUG_FAN:
                print("  "*depth, f"hub {buf['cell']} port {port} group {len(group)} new_ports {new_ports}")
            _dist_ports(ctx, new_ports, group, depth + 1)
            done = True
            break
        if not done:
            raise RouteError(f"fan-out: hub failed near ({gx},{gy}): {last_err} / first: {first_err}")
    if pending:
        raise RouteError(f"fan-out: {len(pending)} dsts left")


def via(ctx, src, dst_layer, px, py, k, dst, src_layer=None):
    """Cross layers: route src (handle/cell on current layer) into a peg at
    (px, py), mirror it on dst_layer and place a getter facing k reading the
    peg; the getter forwards to (px+2dx, py+2dy) which becomes a wire start
    routed to dst (a gate cell) or left for the caller if dst is None.
    Returns the landing cell."""
    b = ctx.b
    L0 = b.layer
    # peg on source layer
    b.peg(px, py)
    # route src -> peg cell
    if src is not None:
        ctx.w(src, (px, py))
    dx, dy = DX[k], DY[k]
    gx, gy = px + dx, py + dy
    lx, ly = px + 2 * dx, py + 2 * dy
    b.switch(dst_layer)
    b.peg(px, py)
    if ctx.st(gx, gy) != FREE or ctx.unsafe(gx, gy):
        b.switch(L0)
        raise RouteError(f"via getter cell {(gx,gy)} busy on layer {dst_layer}")
    if dst is not None:
        if ctx.st(lx, ly) != FREE and (lx, ly) != dst:
            b.switch(L0)
            raise RouteError(f"via landing {(lx,ly)} busy on layer {dst_layer}")
        b.put(gx, gy, "getter", dir=k)
        cells = [] if (lx, ly) == dst else b.connect((lx, ly), dst)
        b.switch(L0)
        return cells
    else:
        if ctx.st(lx, ly) != FREE or ctx.unsafe(lx, ly):
            b.switch(L0)
            raise RouteError(f"via landing {(lx,ly)} busy on layer {dst_layer}")
        b.put(gx, gy, "getter", dir=k)
        b.switch(L0)
        return (lx, ly)
