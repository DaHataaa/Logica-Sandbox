"""dhtARM1 builder: layer 0 = RF + registers + clock, layer 1 = ROM,
layer 2 = RAM, layer 3 = ALL combinational logic (datapath + control + decoders).

Every layer-0 <-> layer-3 signal goes through a peg/getter "via" pad.
"""

import time
import arm_lib
from ca_build import Board, RouteError, DX, DY, FREE, RESERVED, OCC
from cells import Ctx, connect_many, free_sides
from rf2 import RF2, PX as RF_PX, PY as RF_PY
from rom import ROM
from ram import RAM, RB_PITCH_X
from arm_lib import (Lat, ChainLat, drive, MICRO, T1, F1_WORD, ALU_AND, ALU_EOR, ALU_OR,
                     ALU_ADD, ALU_SUB, ALU_PASS, ALU_NOT, B_SH, B_IMM, B_OFF,
                     B_RAM, B_ONE, B_ZERO, RF_X0, RF_Y0, DP_L)


class ARM1:
    def __init__(self, verbose=True, build=True):
        self.t0 = time.time()
        self.b = Board(512, 5)
        self.ctx = Ctx(self.b)
        self.verbose = verbose
        self.log = []
        if build:
            self.build()

    def say(self, msg):
        if self.verbose:
            print(f"[{time.time() - self.t0:6.1f}s] {msg}", flush=True)
        self.log.append(msg)

    # ------------------------------------------------------------------ helpers
    def g(self, name, lat, dir=None):
        x, y = lat.next()
        return self.ctx.g(name, x, y, dir=dir)

    def g1(self, name, a, lat):
        h = self.g(name, lat)
        drive(self.ctx, a, [h["cell"]])
        return h

    def g2(self, name, a, b, lat):
        h = self.g(name, lat)
        drive(self.ctx, a, [h["cell"]])
        drive(self.ctx, b, [h["cell"]])
        return h

    def inv(self, a, lat):
        return self.g1("not", a, lat)

    def c0(self, lat):
        return self.g("or", lat)

    def c1(self, lat):
        return self.g("not", lat)

    def or_tree(self, terms, lat):
        terms = [t for t in terms if t is not None]
        if not terms:
            return None
        while len(terms) > 1:
            nxt = []
            for i in range(0, len(terms), 2):
                if i + 1 < len(terms):
                    nxt.append(self.g2("or", terms[i], terms[i + 1], lat))
                else:
                    nxt.append(terms[i])
            terms = nxt
        return terms[0]

    def mux2(self, a, b, s, ns, lat):
        if a is None and b is None:
            return None
        if a is None:
            return self.g2("and", b, s, lat)
        if b is None:
            return self.g2("and", a, ns, lat)
        t1 = self.g2("and", a, ns, lat)
        t2 = self.g2("and", b, s, lat)
        return self.g2("or", t1, t2, lat)

    def and2chain(self, lits, lat):
        if len(lits) == 0:
            return None
        if len(lits) == 1:
            return lits[0]
        if len(lits) == 2:
            return self.g2("and", lits[0], lits[1], lat)
        mid = len(lits) // 2
        return self.g2("and", self.and2chain(lits[:mid], lat), self.and2chain(lits[mid:], lat), lat)

    def decode_lines(self, bits, lat):
        n = len(bits)
        nb = [self.inv(b, lat) for b in bits]
        return [self.and2chain([bits[i] if (v >> i) & 1 else nb[i] for i in range(n)], lat)
                for v in range(1 << n)]

    def make_register(self, x0, y0, nbits, pitchx=7):
        ctx = self.ctx
        tiles = []
        for i in range(nbits):
            x = x0 + pitchx * i
            y = y0
            a1 = ctx.g("and", x, y + 1, dir=1)
            o = ctx.g("or", x + 2, y + 1, dir=2)
            a2 = ctx.g("and", x + 2, y, dir=2)
            ctx.w(a1, o["cell"])
            ctx.w(o, a1["cell"])
            tiles.append({"a1": a1, "a2": a2, "o": o})
        return tiles

    def peg0(self, x, y):
        b = self.b
        b.switch(0)
        b.reserve_peg(0, x, y)
        b.peg(x, y)

    def peg3(self, x, y):
        b = self.b
        b.switch(3)
        b.reserve_peg(3, x, y)
        b.peg(x, y)

    # -------------------------------------------------------------------- vias
    def make_via_tables(self):
        # 0 -> 3 : only PULSE uses a routed via (all register/RF outputs have
        #          dedicated pegs directly at their gate outputs)
        self.v03 = [(280, 470)]
        # 3 -> 0 : indices
        #   0..15 alu_out, 16..31 a_d, 32..39 mar_d, 40..43 flags,
        #   44..48 en_A/R/IR/MAR/F, 49..54 mpc_next,
        #   55..102 rf lines (selX 16, selY 16, en_rf 16),
        #   103..126 rom data, 127..142 ram data
        self.v30 = [(200 + 6 * (i % 48), 300 + 6 * (i // 48)) for i in range(143)]

    def via0to3(self, src0, idx, k=2):
        ctx, b = self.ctx, self.b
        px, py = self.v03[idx]
        cur = b.layer
        b.switch(0)
        b.reserve_peg(0, px, py)
        b.peg(px, py)
        drive(ctx, src0, (px, py))
        b.switch(3)
        b.reserve_peg(3, px, py)
        b.peg(px, py)
        gx, gy = px + DX[k], py + DY[k]
        lx, ly = px + 2 * DX[k], py + 2 * DY[k]
        if ctx.st(gx, gy) == OCC or ctx.unsafe(gx, gy):
            raise RouteError(f"via0to3 getter {(gx,gy)} busy on layer 3")
        if ctx.st(lx, ly) == OCC or ctx.unsafe(lx, ly):
            raise RouteError(f"via0to3 landing {(lx,ly)} busy on layer 3")
        b.put(gx, gy, "getter", dir=k)
        g3 = ctx.g("or", lx, ly, dir=None)
        b.switch(cur)
        return g3

    def via3to0(self, src3, idx, k=2):
        """Place pegs/getters for a 3->0 via and record the layer-3 wire."""
        ctx, b = self.ctx, self.b
        px, py = self.v30[idx]
        cur = b.layer
        b.switch(0)
        if b.state.get((0, px, py), FREE) != OCC:
            b.peg(px, py)
        gx, gy = px + DX[k], py + DY[k]
        if b.state.get((0, gx, gy), FREE) != OCC:
            b.put(gx, gy, "getter", dir=k)
        b.switch(3)
        b.reserve_peg(3, px, py)
        b.peg(px, py)
        drive(ctx, src3, (px, py))
        b.switch(cur)

    def rom_to_pegs(self):
        ctx, b = self.ctx, self.b
        cur = b.layer
        b.switch(1)
        for bit in range(24):
            for bank in (0, 1):
                px, py = self.rom_via[(bit, bank)]
                b.peg(px, py)
                ctx.w(self.rom.chain_last[(bank * 64 + 63, bit)], (px, py))
        b.switch(cur)

    def direct_via(self, o_cell, side=1):
        """0->3 transfer directly at a register gate output: place a getter on
        the pad beside `o_cell`, a peg two cells away, and on layer 3 a peg,
        getter and buffer gate; return (buffer gate, layer-0 peg cell)."""
        ctx, b = self.ctx, self.b
        cur = b.layer
        ox, oy = o_cell
        gx, gy = ox + side, oy
        px, py = ox + 2 * side, oy
        b.switch(0)
        if b.state.get((0, gx, gy), FREE) != OCC:
            b.put(gx, gy, "getter", dir=(1 if side > 0 else 3))
        b.reserve_peg(0, px, py)
        b.peg(px, py)
        b.switch(3)
        b.reserve_peg(3, px, py)
        b.reserve3(px, py + 1)
        b.reserve3(px, py + 2)
        b.peg(px, py)
        b.put(px, py + 1, "getter", dir=2)
        g3 = ctx.g("or", px, py + 2, dir=None)
        b.switch(cur)
        return g3, (px, py)

    # ------------------------------------------------------------------- build
    def build(self):
        ctx, b = self.ctx, self.b
        arm_lib._PENDING.clear()
        self.say("RF")
        self.rf = RF2(ctx, x0=RF_X0, y0=RF_Y0)
        self.say("ROM")
        self.rom = ROM(ctx)
        self.say("RAM")
        self.ram = RAM(ctx)
        self.make_via_tables()
        for (px, py) in self.v03:
            b.reserve_peg(0, px, py)
            b.reserve_peg(3, px, py)
            b.reserve3(px, py + 1)
            b.reserve3(px, py + 2)
        for (px, py) in self.v30:
            for d in (0, 1, 2):
                b.reserve0(px, py + d)
            b.reserve_peg(3, px, py)
        self.rom_via = {}
        for bit in range(24):
            for bank in (0, 1):
                px = self.rom.bank_x[bank] + 3 * bit + 3
                py = 500
                self.rom_via[(bit, bank)] = (px, py)
                b.reserve_peg(3, px, py)
                b.reserve3(px, py + 1)
                b.reserve3(px, py + 2)
        for bit in range(16):
            px, py = self.ram.combine_peg[bit]
            b.reserve_peg(3, px, py)
            for d in (1, 2, 3):
                b.reserve3(px, py + d)
        self.rom_to_pegs()
        self.say("registers (layer 0)")
        self.ir_t = self.make_register(296, 6, 24)
        self.mar_t = self.make_register(296, 20, 8)
        self.a_t = self.make_register(296, 34, 16)
        self.r_t = self.make_register(296, 48, 16)
        self.fl_t = self.make_register(296, 62, 4)
        self.mpc_t = self.make_register(296, 76, 6, pitchx=8)
        self.IR = [self.ir_t[i]["o"] for i in range(24)]
        self.MAR = [self.mar_t[i]["o"] for i in range(8)]
        self.A = [self.a_t[i]["o"] for i in range(16)]
        self.R = [self.r_t[i]["o"] for i in range(16)]
        self.FL = [self.fl_t[i]["o"] for i in range(4)]
        self.MPC = [self.mpc_t[i]["o"] for i in range(6)]
        b.switch(0)
        # ---- direct 0->3 pegs at every register / RF output ----------------
        self.IR3 = [self.direct_via(t["o"]["cell"])[0] for t in self.ir_t]
        self.MAR3 = [self.direct_via(t["o"]["cell"])[0] for t in self.mar_t]
        self.A3 = [self.direct_via(t["o"]["cell"])[0] for t in self.a_t]
        self.R_VIA = [self.direct_via(t["o"]["cell"]) for t in self.r_t]
        self.R_PEG = [pv[1] for pv in self.R_VIA]
        self.R3 = [pv[0] for pv in self.R_VIA[:8]]
        self.FL3 = [self.direct_via(t["o"]["cell"])[0] for t in self.fl_t]
        self.MPC3 = [self.direct_via(t["o"]["cell"])[0] for t in self.mpc_t]
        self.X3 = []
        for bit in range(16):
            g3, _ = self.direct_via(self.rf.x_buf[bit]["cell"], side=-1)
            self.X3.append(g3)
        self.Y3 = []
        for bit in range(16):
            g3, _ = self.direct_via(self.rf.y_buf[bit]["cell"])
            self.Y3.append(g3)
        b.switch(0)
        self.build_clock()
        self.say("clock")
        # layer-0 landing buffers for all 3->0 vias (pegs/getters added later)
        self.buf30 = {}
        for i in range(143):
            px, py = self.v30[i]
            self.buf30[i] = ctx.g("or", px, py + 2, dir=None)
        self.lat_misc0 = Lat(ctx, 296, 244, 400, 262, px=6, py=6)
        self.say("layer 3")
        b.switch(3)
        self.lat_all3 = ChainLat([
            Lat(ctx, 20, 6, 288, 84, px=6, py=12),       # left of the register vias
            Lat(ctx, 20, 92, 500, 236, px=6, py=12),     # below the registers
            Lat(ctx, 20, 248, 186, 298, px=6, py=12),
            Lat(ctx, 376, 248, 504, 298, px=6, py=12),
            Lat(ctx, 20, 322, 176, 440, px=6, py=12),
            Lat(ctx, 262, 322, 504, 494, px=6, py=12),
            Lat(ctx, 20, 450, 250, 494, px=6, py=12),
        ])
        self.build_layer3()
        self.say("layer 3 logic built")
        b.switch(0)
        self.collect_nets0()
        self.say(f"nets collected ({len(arm_lib._PENDING)})")
        arm_lib.FAILED_NETS.clear()
        arm_lib.flush_pending(ctx, verbose=False, strict=False)
        self.failed_nets = list(arm_lib.FAILED_NETS)
        self.say(f"nets flushed, failed: {len(self.failed_nets)}")

    # ------------------------------------------------------------ clock (L0)
    def build_clock(self):
        ctx, b = self.ctx, self.b
        b.switch(0)
        dd = {(0, 1): 2, (1, 0): 1, (0, -1): 0, (-1, 0): 3}
        cells = [(x, 496) for x in range(196, 508)] + [(x, 497) for x in range(507, 195, -1)]
        skip = 300
        ring_cells = [c for i, c in enumerate(cells) if i != skip]
        n = len(ring_cells)
        gates = []
        for i, (x, y) in enumerate(ring_cells):
            nx, ny = ring_cells[(i + 1) % n]
            dxy = (nx - x, ny - y)
            if dxy in dd:
                gates.append(ctx.g("not", x, y, dir=dd[dxy]))
            else:
                gates.append(ctx.g("bridge", x, y, dir=dd[(dxy[0] // 2, dxy[1] // 2)]))
        self.ring_first = gates[0]
        self.ring_cells = ring_cells
        b.put(196, 495, "getter", dir=0)
        P = ctx.g("and", 196, 494, dir=0)
        b.put(195, 496, "getter", dir=3)
        b.put(194, 496, "arrow", dir=2)
        b.put(194, 497, "arrow", dir=2)
        N = ctx.g("not", 194, 498, dir=3)
        ctx.w(N, P["cell"])
        self.PULSE = P
        # clock delay snake for the micro-PC (rows 501..503)
        S = 700
        rows = [501, 502, 503]
        sn = []
        for ri, row in enumerate(rows):
            xs2 = list(range(200, 508)) if ri % 2 == 0 else list(range(507, 199, -1))
            for x in xs2:
                sn.append((x, row))
                if len(sn) >= S:
                    break
            if len(sn) >= S:
                break
        for i, c in enumerate(sn):
            if i + 1 < len(sn):
                d = dd[(sn[i + 1][0] - c[0], sn[i + 1][1] - c[1])]
            else:
                d = 2
            b.put(c[0], c[1], "arrow", dir=d)
        b.connect(P["out"], sn[0])
        self.snake_end = sn[-1]

    # ---------------------------------------------------------------- layer 3
    def build_layer3(self):
        ctx, b = self.ctx, self.b
        lat_c = self.lat_all3
        lat_d = self.lat_all3
        lat_l = self.lat_all3
        # ---- inputs from layer 0: direct pegs + one routed via for PULSE ----
        IR3, MAR3, MPC3, FL3, A3 = self.IR3, self.MAR3, self.MPC3, self.FL3, self.A3
        X3, Y3 = self.X3, self.Y3
        R3 = self.R3
        PULSE3 = self.via0to3(self.PULSE, 0)
        self.say("layer-3 input vias placed")
        # ---- PLA ----
        lo = self.decode_lines(MPC3[0:3], lat_c)
        hi = self.decode_lines(MPC3[3:6], lat_c)
        ws = [self.g2("and", lo[w & 7], hi[w >> 3], lat_c) for w in range(len(MICRO))]
        op_line = self.decode_lines(IR3[16:20], lat_c)
        N, Z, C, V = FL3
        nZ = self.inv(Z, lat_c); nN = self.inv(N, lat_c); nC = self.inv(C, lat_c); nV = self.inv(V, lat_c)
        nv_xor = self.g2("xor", N, V, lat_c)
        nv_eq = self.inv(nv_xor, lat_c)
        exprs = [Z, nZ, C, nC, N, nN, V, nV,
                 self.g2("and", C, nZ, lat_c), self.g2("or", nC, Z, lat_c), nv_eq, nv_xor,
                 self.g2("and", nZ, nv_eq, lat_c), self.g2("or", Z, nv_xor, lat_c),
                 self.c1(lat_c), self.c1(lat_c)]
        cond_line = self.decode_lines(IR3[20:24], lat_c)
        cond_pass = self.or_tree([self.g2("and", cond_line[k], exprs[k], lat_c) for k in range(16)], lat_c)
        def field(fn):
            return self.or_tree([ws[w] for w, m in enumerate(MICRO) if fn(m)], lat_c)
        cs = {}
        cs["a_en"] = field(lambda m: m["a_en"])
        cs["a_sel"] = field(lambda m: m["a_sel"])
        cs["x_pc"] = field(lambda m: m["x_pc"])
        cs["y_rd"] = field(lambda m: m["y_rd"])
        cs["r_en"] = field(lambda m: m["r_en"])
        cs["b_sel"] = [field(lambda m, i=i: (m["b_sel"] >> i) & 1) for i in range(3)]
        cs["alu"] = [field(lambda m, i=i: (m["alu"] >> i) & 1) for i in range(3)]
        cs["flag_we"] = field(lambda m: m["flag_we"])
        cs["rf_we"] = field(lambda m: m["rf_we"])
        cs["waddr_pc"] = field(lambda m: m["waddr_pc"])
        cs["mar_we"] = field(lambda m: m["mar_we"])
        cs["mar_sel"] = field(lambda m: m["mar_sel"])
        cs["ir_en"] = field(lambda m: m["ir_en"])
        cs["ram_we"] = field(lambda m: m["ram_we"])
        cs["disp"] = field(lambda m: m["disp"])
        self.cs3 = cs
        nxt = [self.or_tree([ws[w] for w, m in enumerate(MICRO) if (m["next"] >> k) & 1], lat_c) for k in range(6)]
        t1 = [self.or_tree([op_line[op] for op in range(16) if (T1[op] >> k) & 1], lat_c) for k in range(6)]
        ndisp = self.inv(cs["disp"], lat_c)
        disp_next = [None if t1[k] is None else self.g2("and", t1[k], cond_pass, lat_c) for k in range(6)]
        mpc_next = [self.mux2(nxt[k], disp_next[k], cs["disp"], ndisp, lat_c) for k in range(6)]
        for k in range(6):
            self.via3to0(mpc_next[k], 49 + k)
        # enable signals (pulse & select) computed here
        enA = self.g2("and", cs["a_en"], PULSE3, lat_d)
        enR = self.g2("and", cs["r_en"], PULSE3, lat_d)
        enIR = self.g2("and", cs["ir_en"], PULSE3, lat_d)
        enMAR = self.g2("and", cs["mar_we"], PULSE3, lat_d)
        enF = self.g2("and", cs["flag_we"], PULSE3, lat_d)
        for i, sig in enumerate((enA, enR, enIR, enMAR, enF)):
            self.via3to0(sig, 44 + i)
        self.say("PLA + enables (layer 3)")
        # ---- decoders ----
        addrX = [self.g2("or", IR3[8 + i], cs["x_pc"], lat_d) for i in range(4)]
        decX = self.decode_lines(addrX, lat_d)
        ny_rd = self.inv(cs["y_rd"], lat_d)
        addrY = [self.mux2(IR3[4 + i], IR3[12 + i], cs["y_rd"], ny_rd, lat_d) for i in range(4)]
        decY = self.decode_lines(addrY, lat_d)
        addrW = [self.g2("or", IR3[12 + i], cs["waddr_pc"], lat_d) for i in range(4)]
        wdec = self.decode_lines(addrW, lat_d)
        for r in range(16):
            self.via3to0(decX[r], 55 + r)
            self.via3to0(decY[r], 71 + r)
        we_rf = self.g2("and", cs["rf_we"], PULSE3, lat_d)
        for r in range(16):
            self.via3to0(self.g2("and", we_rf, wdec[r], lat_d), 87 + r)
        lo3 = self.decode_lines(MAR3[0:3], lat_d)
        hi4 = self.decode_lines(MAR3[3:7], lat_d)
        for w in range(128):
            sel = self.g2("and", lo3[w & 7], hi4[w >> 3], lat_d)
            px, py = self.rom.sel_peg[w]
            self.peg3(px, py)
            drive(ctx, sel, (px, py))
        sel_ram = [self.g2("and", lo3[w & 7], hi4[w >> 3], lat_d) for w in range(32)]
        we_ram = self.g2("and", cs["ram_we"], PULSE3, lat_d)
        for w in range(32):
            ps = self.ram.sel_peg[w]
            self.peg3(*ps)
            drive(ctx, sel_ram[w], ps)
            en = self.g2("and", we_ram, sel_ram[w], lat_d)
            pe = self.ram.en_peg[w]
            self.peg3(*pe)
            drive(ctx, en, pe)
        for bit in range(16):
            for bank in (0, 1):
                peg = self.ram.data_peg(bit, bank)
                self.peg3(*peg)
                drive(ctx, Y3[bit], peg)
        self.say("decoders + memory selects (layer 3)")
        # ---- RAM outputs -> layer 3 buffers -> layer 0 ----
        RAMOUT3 = []
        for bit in range(16):
            px, py = self.ram.combine_peg[bit]
            self.peg3(px, py)
            b.put(px, py + 1, "getter", dir=2)
            g3 = ctx.g("or", px, py + 2, dir=None)
            RAMOUT3.append(g3)
            self.via3to0(g3, 127 + bit)
        # ---- ROM outputs -> layer 3 combine -> layer 0 ----
        for bit in range(24):
            px0, py = self.rom_via[(bit, 0)]
            px1, py = self.rom_via[(bit, 1)]
            self.peg3(px0, py)
            b.put(px0, py + 1, "getter", dir=2)
            g0 = ctx.g("or", px0, py + 2, dir=1)
            self.peg3(px1, py)
            b.put(px1, py + 1, "getter", dir=2)
            g1 = ctx.g("or", px1, py + 2, dir=1)
            cg = self.g("or", lat_l)
            drive(ctx, g0, [cg["cell"]])
            drive(ctx, g1, [cg["cell"]])
            self.via3to0(cg, 103 + bit)
        self.say("memory outputs (layer 3)")
        # ---- datapath logic on layer 3 ----
        # a_mux data: a_d[i] = X[i] & ~a_sel
        na_sel = self.inv(cs["a_sel"], lat_l)
        a_d = [self.g2("and", X3[i], na_sel, lat_l) for i in range(16)]
        for i in range(16):
            self.via3to0(a_d[i], 16 + i)
        # mar_d mux: mar_sel ? X[i] : R[i]
        nmar = self.inv(cs["mar_sel"], lat_l)
        mar_d = [self.mux2(R3[i], X3[i], cs["mar_sel"], nmar, lat_l) for i in range(8)]
        for i in range(8):
            self.via3to0(mar_d[i], 32 + i)
        self.say("a_mux/mar_mux (layer 3)")
        # ---- shifter ----
        t1s = IR3[3]
        nt1 = self.inv(t1s, lat_l)
        nt0 = self.inv(IR3[2], lat_l)
        is_asr = self.g2("and", t1s, nt0, lat_l)
        amt0, amt1 = IR3[0], IR3[1]
        namt0 = self.inv(amt0, lat_l)
        namt1 = self.inv(amt1, lat_l)
        fill1 = self.g2("and", Y3[15], is_asr, lat_l)
        inner = []
        for i in range(16):
            left = None if i == 0 else Y3[i - 1]
            right = fill1 if i == 15 else Y3[i + 1]
            inner.append(self.mux2(left, right, t1s, nt1, lat_l))
        s1 = [self.mux2(Y3[i], inner[i], amt0, namt0, lat_l) for i in range(16)]
        fill2 = self.g2("and", s1[15], is_asr, lat_l)
        inner2 = []
        for i in range(16):
            left = None if i < 2 else s1[i - 2]
            right = fill2 if i >= 14 else s1[i + 2]
            inner2.append(self.mux2(left, right, t1s, nt1, lat_l))
        SH = [self.mux2(s1[i], inner2[i], amt1, namt1, lat_l) for i in range(16)]
        self.say("shifter (layer 3)")
        # ---- b_mux (OP2) ----
        bs = cs["b_sel"]
        nbs = [self.inv(x, lat_l) for x in bs]
        L = [self.and2chain([bs[i] if (v >> i) & 1 else nbs[i] for i in range(3)], lat_l) for v in range(6)]
        imm = [IR3[i] if i < 8 else None for i in range(16)]
        off = [IR3[i] if i < 7 else IR3[7] for i in range(16)]
        OP2 = []
        for i in range(16):
            terms = [self.g2("and", SH[i], L[0], lat_l)]
            if imm[i] is not None:
                terms.append(self.g2("and", imm[i], L[1], lat_l))
            terms.append(self.g2("and", off[i], L[2], lat_l))
            terms.append(self.g2("and", RAMOUT3[i], L[3], lat_l))
            if i == 0:
                terms.append(L[4])
            OP2.append(self.or_tree(terms, lat_l))
        self.say("b_mux (layer 3)")
        # ---- ALU ----
        al = cs["alu"]
        nal = [self.inv(x, lat_l) for x in al]
        aline = [self.and2chain([al[i] if (v >> i) & 1 else nal[i] for i in range(3)], lat_l) for v in range(7)]
        l_and, l_eor, l_or, l_add, l_sub, l_pass, l_not = aline
        l_as = self.g2("or", l_add, l_sub, lat_l)
        beff = [self.g2("xor", OP2[i], l_sub, lat_l) for i in range(16)]
        p = [self.g2("xor", A3[i], beff[i], lat_l) for i in range(16)]
        c = [l_sub]
        s = []
        for i in range(16):
            s.append(self.g2("xor", p[i], c[i], lat_l))
            ab = self.g2("and", A3[i], beff[i], lat_l)
            pc = self.g2("and", p[i], c[i], lat_l)
            c.append(self.g2("or", ab, pc, lat_l))
        c15, c16 = c[15], c[16]
        vbit = self.g2("xor", c15, c16, lat_l)
        r_and = [self.g2("and", A3[i], OP2[i], lat_l) for i in range(16)]
        r_eor = [self.g2("xor", A3[i], OP2[i], lat_l) for i in range(16)]
        r_or = [self.g2("or", A3[i], OP2[i], lat_l) for i in range(16)]
        r_not = [self.inv(OP2[i], lat_l) for i in range(16)]
        ALU = []
        for i in range(16):
            terms = [self.g2("and", r_and[i], l_and, lat_l),
                     self.g2("and", r_eor[i], l_eor, lat_l),
                     self.g2("and", r_or[i], l_or, lat_l),
                     self.g2("and", s[i], l_as, lat_l),
                     self.g2("and", OP2[i], l_pass, lat_l),
                     self.g2("and", r_not[i], l_not, lat_l)]
            ALU.append(self.or_tree(terms, lat_l))
        aluN = ALU[15]
        aluZ = self.inv(self.or_tree(ALU, lat_l), lat_l)
        aluC = self.g2("and", c16, l_as, lat_l)
        aluV = self.g2("and", vbit, l_as, lat_l)
        for i in range(16):
            self.via3to0(ALU[i], i)
        for i, fl in enumerate((aluN, aluZ, aluC, aluV)):
            self.via3to0(fl, 40 + i)
        self.say("ALU (layer 3)")

    # ----------------------------------------------------------- layer-0 nets
    def collect_nets0(self):
        ctx, b = self.ctx, self.b
        b.switch(0)
        buf = self.buf30
        misc = self.lat_misc0
        # register D inputs
        for bit in range(24):
            drive(ctx, buf[103 + bit], [self.ir_t[bit]["a2"]["cell"]])
        for i in range(8):
            drive(ctx, buf[32 + i], [self.mar_t[i]["a2"]["cell"]])
        for i in range(16):
            drive(ctx, buf[16 + i], [self.a_t[i]["a2"]["cell"]])
        for i in range(16):
            drive(ctx, buf[i], [self.r_t[i]["a2"]["cell"]])
        for i in range(4):
            drive(ctx, buf[40 + i], [self.fl_t[i]["a2"]["cell"]])
        for i in range(6):
            drive(ctx, buf[49 + i], [self.mpc_t[i]["a2"]["cell"]])
        # register enables (en and ~en)
        for sig_idx, tiles in ((44, self.a_t), (45, self.r_t), (46, self.ir_t),
                               (47, self.mar_t), (48, self.fl_t)):
            sig = buf[sig_idx]
            hn = self.inv(sig, misc)
            drive(ctx, sig, [t["a2"]["cell"] for t in tiles])
            drive(ctx, hn, [t["a1"]["cell"] for t in tiles])
        # micro-PC clock from the delay snake
        drive(ctx, self.snake_end, [t["a2"]["cell"] for t in self.mpc_t])
        # RF write data: from the layer-0 R pegs (state mirrors R[bit])
        for bit in range(16):
            drive(ctx, self.R_PEG[bit], [self.rf.tiles[r][bit]["a2"]["cell"] for r in range(16)])
        # RF word lines: selX (55..70), selY (71..86), en (87..102)
        for r in range(16):
            ty = RF_Y0 + RF_PY * r
            drive(ctx, buf[55 + r], [(RF_X0, ty + 6)])
            drive(ctx, buf[71 + r], [(RF_X0, ty + 10)])
            drive(ctx, buf[87 + r], [(RF_X0, ty + 0)])
