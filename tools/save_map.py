"""Build dhtARM1 (tolerant of unrouted nets), program a demo program into the
ROM bits and save data/maps/dhtARM1.logicmap."""

import sys, time, glob, os

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from arm_cpu import ARM1

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(REPO, "data", "maps", "dhtARM1.logicmap")

# ---------------- demo program (24-bit instructions) ----------------
COND_AL, COND_EQ = 0xE, 0x0
AND, EOR, SUB, ADD, CMP, ORR, MOV, MVN, ANDI, EORI, SUBI, ADDI, MOVI, B, LDR, STR = range(16)

def insn(cond, op, rd=0, rn=0, op2=0):
    return ((cond & 0xF) << 20) | ((op & 0xF) << 16) | ((rd & 0xF) << 12) | \
           ((rn & 0xF) << 8) | (op2 & 0xFF)

def rr(rm, st=0, amt=0):
    return ((rm & 0xF) << 4) | ((st & 3) << 2) | (amt & 3)

PROGRAM = [
    insn(COND_AL, MOVI, rd=0, op2=3),          # 0: R0 = 3
    insn(COND_AL, MOVI, rd=1, op2=4),          # 1: R1 = 4
    insn(COND_AL, ADD,  rd=2, rn=0, op2=rr(1)),# 2: R2 = R0 + R1 = 7
    insn(COND_AL, SUBI, rd=3, rn=2, op2=2),    # 3: R3 = R2 - 2 = 5
    insn(COND_AL, STR,  rd=3, rn=4, op2=0),    # 4: RAM[R4] = R3
    insn(COND_AL, LDR,  rd=5, rn=4, op2=0),    # 5: R5 = RAM[R4]
    insn(COND_AL, CMP,  rn=5, op2=rr(3)),      # 6: flags from R5 - R3
    insn(COND_EQ, B,    op2=2),                # 7: if EQ goto 10
    insn(COND_AL, MOVI, rd=6, op2=0),          # 8: R6 = 0
    insn(COND_AL, B,    op2=0xFE),             # 9: loop (offset -2)
    insn(COND_AL, ADDI, rd=6, rn=6, op2=1),    # 10: R6 = R6 + 1
    insn(COND_AL, B,    op2=0xFD),             # 11: loop back to 9
]

t0 = time.time()
import cells, arm_lib, ca_build
cells.FAST = True
_orig_init = ca_build.Board.__init__
def _init(self, *a, **k):
    _orig_init(self, *a, **k)
    self.fast_fail = True
ca_build.Board.__init__ = _init
cpu = ARM1(verbose=True)
print("FAILED NETS:", len(cpu.failed_nets))
for f in cpu.failed_nets[:20]:
    print("   ", f[0], f[1], "dsts", f[2], f[3], f[4][:50])
b = cpu.b

# program the ROM (not blocks on layer 1)
for w, word in enumerate(PROGRAM):
    for bit in range(24):
        cpu.rom.set_bit(w, bit, (word >> bit) & 1)

# save the map directly from the Board
size, layers = b.size, b.layers
with open(OUT, "w", encoding="utf-8", newline="\n") as f:
    f.write("#LOGICMAP v1.0\n")
    f.write(f"size={size}\nlayers={layers}\n---\n")
    for L in range(layers):
        f.write(f"#layer {L}\n")
        for y in range(size):
            row = [b.tok.get((L, x, y), "0") for x in range(size)]
            f.write(" ".join(row) + "\n")
        f.write("---\n")
print("saved", OUT, os.path.getsize(OUT), "bytes in", round(time.time() - t0, 1), "s")

# ROM bit coordinates for a programmer script
with open(os.path.join(os.path.dirname(OUT), "..", "scripts", "ARM1_ROM_cells.txt"), "w", encoding="utf-8") as f:
    for w in range(128):
        for bit in range(24):
            x, y = cpu.rom.program_cell(w, bit)
            f.write(f"{w} {bit} {x} {y}\n")
