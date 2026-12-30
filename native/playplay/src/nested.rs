//! Nested bytecode VM used by the PlayPlay key schedule.
//!
//! Decoder and handler semantics follow the clean-room handlers from
//! SpotiRip-Lossless (`native/nested_vm.c`, `native/handlers.c`, CC BY-NC-SA
//! 4.0). Only the opcodes reached by the PlayPlay derive/init/seek/transform
//! paths are implemented.

use super::pcode::Memory;

const V310: u64 = 0x164e310;
const V400: u64 = 0x164e400;
const V720: u64 = 0x25ad720;
const V810: u64 = 0x25ad810;

#[inline]
fn rol24(v: u32) -> u32 {
    (v << 24) | (v >> 8)
}

fn decode(variant: u64, source: &[u8], key: u32) -> Vec<u8> {
    let mut output = vec![0u8; source.len()];
    let (mut first, mut second, initial, increment) = match variant {
        V310 => (0xcfa8c13d, 0x9f51827a, 0, 0),
        V400 => (0xa366bdd9, 0x46cd7bb2, 0, 0),
        V720 => (0x131f594b, 0, 0x131f594b, 0x263eb296),
        _ => (0x3051f3a1, 0, 0x3051f3a1, 0x60a3e742),
    };
    let mut key = key;
    let mut offset = 0usize;
    while offset + 1 < source.len() {
        output[offset] = source[offset] ^ key as u8;
        key = rol24(key) ^ first;
        output[offset + 1] = source[offset + 1] ^ key as u8;
        match variant {
            V310 => {
                key = rol24(key) ^ first.wrapping_sub(0x30573ec3);
                first = first.wrapping_add(second);
            }
            V400 => {
                key = rol24(key) ^ second;
                first = first.wrapping_add(0x46cd7bb2);
                second = second.wrapping_add(0x46cd7bb2);
            }
            _ => {
                key = rol24(key) ^ first.wrapping_add(initial);
                first = first.wrapping_add(increment);
            }
        }
        offset += 2;
    }
    if offset < source.len() {
        output[offset] = source[offset] ^ key as u8;
    }
    output
}

struct Ctx<'a> {
    program: Vec<u8>,
    cursor: usize,
    mem: &'a mut Memory,
    state: u64,
}

impl<'a> Ctx<'a> {
    fn regs_ptr(&self) -> Result<u64, String> {
        self.mem.read_u64(self.state)
    }

    fn mem_base(&self) -> Result<u64, String> {
        self.mem.read_u64(self.state + 8)
    }

    fn key(&self) -> Result<u32, String> {
        self.mem.read_u32(self.state + 0x10)
    }

    fn read_i16(&mut self) -> Result<i64, String> {
        if self.cursor + 2 > self.program.len() {
            return Err("nested vm truncated".into());
        }
        let v = i16::from_le_bytes(self.program[self.cursor..self.cursor + 2].try_into().unwrap());
        self.cursor += 2;
        Ok(v as i64)
    }

    fn read_u16(&mut self) -> Result<u16, String> {
        if self.cursor + 2 > self.program.len() {
            return Err("nested vm truncated".into());
        }
        let v = u16::from_le_bytes(self.program[self.cursor..self.cursor + 2].try_into().unwrap());
        self.cursor += 2;
        Ok(v)
    }

    fn read_i32(&mut self) -> Result<i32, String> {
        if self.cursor + 4 > self.program.len() {
            return Err("nested vm truncated".into());
        }
        let v = i32::from_le_bytes(self.program[self.cursor..self.cursor + 4].try_into().unwrap());
        self.cursor += 4;
        Ok(v)
    }

    fn read_u32(&mut self) -> Result<u32, String> {
        if self.cursor + 4 > self.program.len() {
            return Err("nested vm truncated".into());
        }
        let v = u32::from_le_bytes(self.program[self.cursor..self.cursor + 4].try_into().unwrap());
        self.cursor += 4;
        Ok(v)
    }

    fn read_i64(&mut self) -> Result<i64, String> {
        if self.cursor + 8 > self.program.len() {
            return Err("nested vm truncated".into());
        }
        let v = i64::from_le_bytes(self.program[self.cursor..self.cursor + 8].try_into().unwrap());
        self.cursor += 8;
        Ok(v)
    }

    fn read_u64(&mut self) -> Result<u64, String> {
        if self.cursor + 8 > self.program.len() {
            return Err("nested vm truncated".into());
        }
        let v = u64::from_le_bytes(self.program[self.cursor..self.cursor + 8].try_into().unwrap());
        self.cursor += 8;
        Ok(v)
    }

    fn reg_addr(regs: u64, idx: i64) -> u64 {
        regs.wrapping_add((idx.wrapping_mul(4)) as u64)
    }

    fn r32(&self, regs: u64, idx: i64) -> Result<u32, String> {
        self.mem.read_u32(Self::reg_addr(regs, idx))
    }

    fn w32(&mut self, regs: u64, idx: i64, value: u32) -> Result<(), String> {
        self.mem.write_u32(Self::reg_addr(regs, idx), value)
    }

    fn r64(&self, regs: u64, idx: i64) -> Result<u64, String> {
        self.mem.read_u64(Self::reg_addr(regs, idx))
    }

    fn w64(&mut self, regs: u64, idx: i64, value: u64) -> Result<(), String> {
        self.mem.write_u64(Self::reg_addr(regs, idx), value)
    }

    fn step(&mut self, variant: u64, opcode: u8) -> Result<(), String> {
        match (variant, opcode) {
            // AND32 regs[idx] &= regs[idx+1]
            (V310, 0x07) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)? & self.r32(regs, idx + 1)?;
                self.w32(regs, idx, v)?;
            }
            // ADD32 regs[idx] += regs[idx+1]
            (V310 | V400, 0x09) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)?.wrapping_add(self.r32(regs, idx + 1)?);
                self.w32(regs, idx, v)?;
            }
            // ROL32 regs[idx] by low byte of regs[idx+1]
            (V310, 0x0b) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)?;
                let n = (self.r32(regs, idx + 1)? as u8) & 0x1f;
                self.w32(regs, idx, v.rotate_left((n & 0x1f) as u32))?;
            }
            // OR64 regs[idx] |= regs[idx+2]
            (V400, 0x16) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)? | self.r64(regs, idx + 2)?;
                self.w64(regs, idx, v)?;
            }
            // MULADD64: dst s1 = imm64 * reg64(s2) + imm64
            (V310 | V400, 0x1a) => {
                let s1 = self.read_i16()?;
                let s2 = self.read_i16()?;
                let mul = self.read_i64()? as u64;
                let add = self.read_i64()? as u64;
                let regs = self.regs_ptr()?;
                let v = mul
                    .wrapping_mul(self.r64(regs, s2)?)
                    .wrapping_add(add);
                self.w64(regs, s1, v)?;
            }
            // MULADD64: dst s2 = imm64 * reg64(s1) + imm64
            (V310 | V400, 0x22) => {
                let s1 = self.read_i16()?;
                let s2 = self.read_i16()?;
                let mul = self.read_i64()? as u64;
                let add = self.read_i64()? as u64;
                let regs = self.regs_ptr()?;
                let v = mul
                    .wrapping_mul(self.r64(regs, s1)?)
                    .wrapping_add(add);
                self.w64(regs, s2, v)?;
            }
            // AND64 regs[idx] &= regs[idx+2]
            (V310 | V400, 0x34) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)? & self.r64(regs, idx + 2)?;
                self.w64(regs, idx, v)?;
            }
            // STORE8: mem8[base + reg32(s1) + imm32] = low byte of reg32(s1+1)
            (V310, 0x37) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                let base = self.mem_base()?;
                let addr = base
                    .wrapping_add(imm as u64)
                    .wrapping_add(self.r32(regs, s1)? as u64);
                let v = self.mem.read_u8(Self::reg_addr(regs, s1).wrapping_add(4))?;
                self.mem.write_u8(addr, v)?;
            }
            // MULADD32: dst s1 = imm32 * reg32(s2) + imm32
            (V310 | V400, 0x42) => {
                let s1 = self.read_i16()?;
                let s2 = self.read_i16()?;
                let mul = self.read_i32()? as u32;
                let add = self.read_i32()? as u32;
                let regs = self.regs_ptr()?;
                let v = mul.wrapping_mul(self.r32(regs, s2)?).wrapping_add(add);
                self.w32(regs, s1, v)?;
            }
            // MULADD64 with key: regs[s1] = key * imm32 + imm64
            (V310 | V400, 0x4a) => {
                let s1 = self.read_i16()?;
                let imm32 = self.read_u32()?;
                let imm64 = self.read_i64()? as u64;
                let regs = self.regs_ptr()?;
                let key = self.key()?;
                let v = (key as u64)
                    .wrapping_mul(imm32 as u64)
                    .wrapping_add(imm64);
                self.w64(regs, s1, v)?;
            }
            // STORE32 to out pointer at state+24
            (V310 | V400, 0x57) => {
                let s1 = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let out_ptr = self.mem.read_u64(self.state + 24)?;
                let v = self.r32(regs, s1)?;
                self.mem.write_u32(out_ptr, v)?;
            }
            // STORE32: mem32[base + reg32(s1) + imm32] = reg32(s1+1)
            (V310 | V400, 0x54) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                let base = self.mem_base()?;
                let addr = base
                    .wrapping_add(imm as u64)
                    .wrapping_add(self.r32(regs, s1)? as u64);
                let v = self.r32(regs, s1 + 1)?;
                self.mem.write_u32(addr, v)?;
            }
            // STORE64: mem64[base + reg32(s1) + imm32] = reg64(s1+1)
            (V310, 0x5d) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                let base = self.mem_base()?;
                let addr = base
                    .wrapping_add(imm as u64)
                    .wrapping_add(self.r32(regs, s1)? as u64);
                let v = self.r64(regs, s1 + 1)?;
                self.mem.write_u64(addr, v)?;
            }
            // ADD64 regs[idx] += regs[idx+2]
            (V310 | V400, 0x5b) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)?.wrapping_add(self.r64(regs, idx + 2)?);
                self.w64(regs, idx, v)?;
            }
            // MULADD32: dst s2 = imm32 * reg32(s1) + imm32
            (V310 | V400, 0x69 | 0x9a) => {
                let s1 = self.read_i16()?;
                let s2 = self.read_i16()?;
                let mul = self.read_i32()? as u32;
                let add = self.read_i32()? as u32;
                let regs = self.regs_ptr()?;
                let v = mul.wrapping_mul(self.r32(regs, s1)?).wrapping_add(add);
                self.w32(regs, s2, v)?;
            }
            // LOAD8: reg32(s1) = mem8[base + old reg32(s1) + imm32]
            (V310, 0x76) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                let base = self.mem_base()?;
                let old = self.r32(regs, s1)?;
                self.w32(regs, s1, 0)?;
                let addr = base.wrapping_add(imm as u64).wrapping_add(old as u64);
                let byte = self.mem.read_u8(addr)?;
                self.mem.write_u8(Self::reg_addr(regs, s1), byte)?;
            }
            // LOAD64: reg64(s1) = mem64[base + old reg32(s1) + imm32]
            (V310, 0xc5) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                let base = self.mem_base()?;
                let old = self.r32(regs, s1)?;
                let addr = base.wrapping_add(imm as u64).wrapping_add(old as u64);
                let v = self.mem.read_u64(addr)?;
                self.w64(regs, s1, v)?;
            }
            // regs[s1] = imm16 * key + imm32
            (V310 | V400, 0x82) => {
                let s1 = self.read_i16()?;
                let u16v = self.read_u16()?;
                let imm32 = self.read_i32()? as u32;
                let regs = self.regs_ptr()?;
                let key = self.key()?;
                let v = (u16v as u32).wrapping_mul(key).wrapping_add(imm32);
                self.w32(regs, s1, v)?;
            }
            // NOP +2
            (V310 | V400, 0x8c) => {
                if self.cursor + 2 > self.program.len() {
                    return Err("nested vm truncated".into());
                }
                self.cursor += 2;
            }
            // LOAD32: reg32(s1) = mem32[base + old reg32(s1) + imm32]
            (V310 | V400, 0xdd) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                let base = self.mem_base()?;
                let old = self.r32(regs, s1)?;
                self.w32(regs, s1, 0)?;
                let addr = base.wrapping_add(imm as u64).wrapping_add(old as u64);
                let v = self.mem.read_u32(addr)?;
                self.w32(regs, s1, v)?;
            }
            // SUB32 regs[idx] -= regs[idx+1]
            (V310 | V400, 0x92) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)?.wrapping_sub(self.r32(regs, idx + 1)?);
                self.w32(regs, idx, v)?;
            }
            // XOR32 regs[idx] ^= regs[idx+1]
            (V310 | V400, 0x97) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)? ^ self.r32(regs, idx + 1)?;
                self.w32(regs, idx, v)?;
            }
            // ZEXT32 -> 64: reg64(idx) = zero_extend(reg32(idx))
            (V310 | V400, 0x9c) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)? as u64;
                self.w64(regs, idx, v)?;
            }
            // SHL64 reg64(idx) by low byte of reg64(idx+2) & 0x3f
            (V310 | V400, 0xa0) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)?;
                let n = (self.r64(regs, idx + 2)? as u8) & 0x3f;
                self.w64(regs, idx, v.wrapping_shl(n as u32))?;
            }
            // SHL32 regs[idx] by low byte of regs[idx+1] & 0x1f
            (V310, 0xb8) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)?;
                let n = (self.r32(regs, idx + 1)? as u8) & 0x1f;
                self.w32(regs, idx, v.wrapping_shl(n as u32))?;
            }
            // MOV32 imm
            (V310 | V400, 0xbf | 0xff) | (V720 | V810, 0x3a | 0xc6) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u32()?;
                let regs = self.regs_ptr()?;
                self.w32(regs, s1, imm)?;
            }
            // SHR64 logical reg64(idx) by low byte of reg64(idx+2) & 0x3f
            (V310 | V400, 0xc1) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)?;
                let n = (self.r64(regs, idx + 2)? as u8) & 0x3f;
                self.w64(regs, idx, v.wrapping_shr(n as u32))?;
            }
            // MUL32 regs[idx] *= regs[idx+1]
            (V310, 0xe1) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = ((self.r32(regs, idx)? as i32).wrapping_mul(self.r32(regs, idx + 1)? as i32)) as u32;
                self.w32(regs, idx, v)?;
            }
            // MOV64 imm
            (V310 | V400, 0xf5) => {
                let s1 = self.read_i16()?;
                let imm = self.read_u64()?;
                let regs = self.regs_ptr()?;
                self.w64(regs, s1, imm)?;
            }
            // SUB64 regs[idx] -= regs[idx+2]
            (V310 | V400, 0xfa) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)?.wrapping_sub(self.r64(regs, idx + 2)?);
                self.w64(regs, idx, v)?;
            }
            // SHR32 logical: regs[idx] >>= low byte of regs[idx+1] & 0x1f
            (V720 | V810, 0x18) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)?;
                let n = (self.r32(regs, idx + 1)? as u8) & 0x1f;
                self.w32(regs, idx, v.wrapping_shr(n as u32))?;
            }
            // MULADD32: dst s1 = imm32 * reg32(s2) + imm32
            (V720 | V810, 0x48) => {
                let s1 = self.read_i16()?;
                let s2 = self.read_i16()?;
                let mul = self.read_i32()? as u32;
                let add = self.read_i32()? as u32;
                let regs = self.regs_ptr()?;
                let v = mul.wrapping_mul(self.r32(regs, s2)?).wrapping_add(add);
                self.w32(regs, s1, v)?;
            }
            // AND32 regs[idx] &= regs[idx+1]
            (V720, 0xae) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r32(regs, idx)? & self.r32(regs, idx + 1)?;
                self.w32(regs, idx, v)?;
            }
            // MULADD32: dst s2 = imm32 * reg32(s1) + imm32
            (V720 | V810, 0xeb) => {
                let s1 = self.read_i16()?;
                let s2 = self.read_i16()?;
                let mul = self.read_i32()? as u32;
                let add = self.read_i32()? as u32;
                let regs = self.regs_ptr()?;
                let v = mul.wrapping_mul(self.r32(regs, s1)?).wrapping_add(add);
                self.w32(regs, s2, v)?;
            }
            // XOR64 regs[idx] ^= regs[idx+2]
            (V400, 0xd4) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)? ^ self.r64(regs, idx + 2)?;
                self.w64(regs, idx, v)?;
            }
            // ROL64 regs[idx] by low byte of regs[idx+2] & 0x3f
            (V400, 0xd9) => {
                let idx = self.read_i16()?;
                let regs = self.regs_ptr()?;
                let v = self.r64(regs, idx)?;
                let n = (self.r64(regs, idx + 2)? as u8) & 0x3f;
                self.w64(regs, idx, v.rotate_left(n as u32))?;
            }
            _ => {
                return Err(format!(
                    "unknown nested opcode {opcode:#x} in VM {variant:#x} at cursor {}",
                    self.cursor.saturating_sub(1)
                ));
            }
        }
        Ok(())
    }
}

pub(crate) fn run(
    variant: u64,
    encoded: &[u8],
    state: u64,
    mem: &mut Memory,
) -> Result<(), String> {
    if !matches!(variant, V310 | V400 | V720 | V810) {
        return Err(format!("unknown nested VM {variant:#x}"));
    }
    let key = mem.read_u32(state + 0x10)?;
    let program = decode(variant, encoded, key);
    let len = program.len();
    let mut ctx = Ctx {
        program,
        cursor: 0,
        mem,
        state,
    };
    let trace = std::env::var_os("NESTED_LOG").is_some();
    if trace {
        eprintln!("NEST_BEGIN variant={variant:x} len={} key={key:08x}", ctx.program.len());
    }
    while ctx.cursor < len {
        let opcode = ctx.program[ctx.cursor];
        if trace {
            eprintln!("NEST {variant:x} off {} op {opcode:02x}", ctx.cursor);
        }
        ctx.cursor += 1;
        ctx.step(variant, opcode)?;
    }
    Ok(())
}
