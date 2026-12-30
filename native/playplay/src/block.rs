//! Whitebox block transform (port of SpotiRip-Lossless block.go, derived from Spotify 1.3.8.620).
#![allow(non_snake_case, unused_assignments)]

use super::tables::table;

pub fn block_transform(state: &[u8; 744], out: &mut [u8; 16]) {
    let mut uStack_38: u32 = 0; let mut uStack_40: u32 = 0; let mut uStack_48: u32 = 0; let mut uStack_50: u32 = 0; let mut uStack_58: u32 = 0; let mut uVar11: u32 = 0; let mut uVar12: u32 = 0; let mut uVar13: u32 = 0; let mut uVar15: u32 = 0; let mut uVar16: u32 = 0; let mut uVar17: u32 = 0; let mut uVar18: u32 = 0; let mut uVar19: u32 = 0; let mut uVar20: u32 = 0; let mut uVar21: u32 = 0; let mut uVar22: u32 = 0; let mut uVar23: u32 = 0; let mut uVar24: u32 = 0; let mut uVar3: u32 = 0; let mut uVar4: u32 = 0; let mut uVar5: u32 = 0;
    uVar20 = state_word(state, 2);
    uVar15 = state_word(state, 1);
    uVar16 = state_word(state, 3);
    uVar19 = state_word(state, 0);
    uVar18 = table(0x5d15a8, uVar15>>8&0xff) ^ table(0x5d11a8, uVar15&0xff) ^ table(0x5d19a8, (uVar15>>0xe&0x3fc)/4) ^ table(0x5d1da8, uVar15>>0x18) ^ state_word(state, 5);
    uVar16 = table(0x5d35a8, uVar16>>8&0xff) ^ table(0x5d31a8, uVar16&0xff) ^ table(0x5d39a8, (uVar16>>0xe&0x3fc)/4) ^ table(0x5d3da8, uVar16>>0x18) ^ state_word(state, 4);
    uVar15 = table(0x5d05a8, uVar19>>8&0xff) ^ table(0x5d01a8, uVar19&0xff) ^ table(0x5d09a8, (uVar19>>0xe&0x3fc)/4) ^ table(0x5d0da8, uVar19>>0x18) ^ state_word(state, 6);
    uVar19 = table(0x5d45a8, (uVar15>>0xe&0x3fc)/4) ^ table(0x5d41a8, uVar15>>8&0xff) ^ table(0x5d49a8, uVar15>>0x18) ^ table(0x5d4da8, uVar15&0xff) ^ state_word(state, 8);
    uVar15 = table(0x5d75a8, (uVar16>>0xe&0x3fc)/4) ^ table(0x5d71a8, uVar16>>8&0xff) ^ table(0x5d79a8, uVar16>>0x18) ^ table(0x5d7da8, uVar16&0xff) ^ state_word(state, 10);
    uVar20 = table(0x5d25a8, uVar20>>8&0xff) ^ table(0x5d21a8, uVar20&0xff) ^ table(0x5d29a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5d2da8, uVar20>>0x18) ^ state_word(state, 7);
    uVar21 = table(0x5d55a8, uVar18>>8&0xff) ^ table(0x5d51a8, uVar18&0xff) ^ table(0x5d59a8, (uVar18>>0xe&0x3fc)/4) ^ table(0x5d5da8, uVar18>>0x18) ^ state_word(state, 9);
    uVar20 = table(0x5d65a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5d61a8, uVar20>>8&0xff) ^ table(0x5d69a8, uVar20>>0x18) ^ table(0x5d6da8, uVar20&0xff) ^ state_word(state, 0xb);
    uVar16 = table(0x5d95a8, uVar20>>8&0xff) ^ table(0x5d91a8, uVar21>>0x18) ^ table(0x5d99a8, uVar15&0xff) ^ table(0x5d9da8, uVar19>>8&0xff) ^ state_word(state, 0xc);
    uVar22 = table(0x5da5a8, uVar15>>0x18) ^ table(0x5da1a8, uVar20&0xff) ^ table(0x5da9a8, uVar19&0xff) ^ table(0x5dada8, (uVar21>>0xe&0x3fc)/4) ^ state_word(state, 0xe);
    uVar18 = table(0x5db5a8, uVar19>>0x18) ^ table(0x5db1a8, (uVar15>>0xe&0x3fc)/4) ^ table(0x5db9a8, uVar21>>8&0xff) ^ table(0x5dbda8, uVar20>>0x18) ^ state_word(state, 0xf);
    uStack_48 = (uVar21 as u8) as u32;
    uVar20 = table(0x5d85a8, (uStack_48 as u8) as u32) ^ table(0x5d81a8, (uVar19>>0xe&0x3fc)/4) ^ table(0x5d89a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5d8da8, uVar15>>8&0xff) ^ state_word(state, 0xd);
    uVar15 = table(0x5df5a8, uVar20>>8&0xff) ^ table(0x5df1a8, uVar18&0xff) ^ table(0x5df9a8, uVar16>>8&0xff) ^ table(0x5dfda8, uVar22>>8&0xff) ^ state_word(state, 0x11);
    uVar21 = table(0x5de5a8, uVar18>>8&0xff) ^ table(0x5de1a8, (uVar22>>0xe&0x3fc)/4) ^ table(0x5de9a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5deda8, (uVar16>>0xe&0x3fc)/4) ^ state_word(state, 0x10);
    uVar19 = table(0x5dc5a8, uVar16&0xff) ^ table(0x5dc1a8, uVar20&0xff) ^ table(0x5dc9a8, uVar22&0xff) ^ table(0x5dcda8, uVar18>>0x18) ^ state_word(state, 0x13);
    uVar20 = table(0x5dd5a8, uVar22>>0x18) ^ table(0x5dd1a8, uVar16>>0x18) ^ table(0x5dd9a8, (uVar18>>0xe&0x3fc)/4) ^ table(0x5ddda8, uVar20>>0x18) ^ state_word(state, 0x12);
    uVar22 = table(0x5e35a8, uVar19&0xff) ^ table(0x5e31a8, uVar15>>8&0xff) ^ table(0x5e39a8, uVar20&0xff) ^ table(0x5e3da8, uVar21>>8&0xff) ^ state_word(state, 0x16);
    uVar16 = table(0x5e25a8, (uVar15>>0xe&0x3fc)/4) ^ table(0x5e21a8, (uVar21>>0xe&0x3fc)/4) ^ table(0x5e29a8, uVar19>>8&0xff) ^ table(0x5e2da8, uVar20>>8&0xff) ^ state_word(state, 0x14);
    uVar18 = table(0x5e15a8, uVar21>>0x18) ^ table(0x5e11a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5e19a8, uVar15>>0x18) ^ table(0x5e1da8, (uVar19>>0xe&0x3fc)/4) ^ state_word(state, 0x15);
    uVar20 = table(0x5e05a8, uVar20>>0x18) ^ table(0x5e01a8, uVar19>>0x18) ^ table(0x5e09a8, uVar21&0xff) ^ table(0x5e0da8, uVar15&0xff) ^ state_word(state, 0x17);
    uVar19 = table(0x5db5a8, uVar20&0xff) ^ table(0x5db1a8, uVar22>>0x18) ^ table(0x5db9a8, uVar18>>8&0xff) ^ table(0x5dbda8, (uVar16>>0xe&0x3fc)/4) ^ state_word(state, 0x1a);
    uVar21 = table(0x5d85a8, uVar18&0xff) ^ table(0x5d81a8, uVar20>>0x18) ^ table(0x5d89a8, uVar16>>8&0xff) ^ table(0x5d8da8, (uVar22>>0xe&0x3fc)/4) ^ state_word(state, 0x1b);
    uVar15 = table(0x5d95a8, uVar16&0xff) ^ table(0x5d91a8, uVar18>>0x18) ^ table(0x5d99a8, uVar22>>8&0xff) ^ table(0x5d9da8, (uVar20>>0xe&0x3fc)/4) ^ state_word(state, 0x18);
    uVar22 = table(0x5da5a8, uVar22&0xff) ^ table(0x5da1a8, uVar16>>0x18) ^ table(0x5da9a8, uVar20>>8&0xff) ^ table(0x5dada8, (uVar18>>0xe&0x3fc)/4) ^ state_word(state, 0x19);
    uVar16 = table(0x5df5a8, uVar21>>8&0xff) ^ table(0x5df1a8, uVar19&0xff) ^ table(0x5df9a8, uVar15>>8&0xff) ^ table(0x5dfda8, uVar22>>8&0xff) ^ state_word(state, 0x1c);
    uVar20 = table(0x5de5a8, uVar19>>8&0xff) ^ table(0x5de1a8, (uVar22>>0xe&0x3fc)/4) ^ table(0x5de9a8, (uVar21>>0xe&0x3fc)/4) ^ table(0x5deda8, (uVar15>>0xe&0x3fc)/4) ^ state_word(state, 0x1d);
    uVar18 = table(0x5dd5a8, uVar22>>0x18) ^ table(0x5dd1a8, uVar15>>0x18) ^ table(0x5dd9a8, (uVar19>>0xe&0x3fc)/4) ^ table(0x5ddda8, uVar21>>0x18) ^ state_word(state, 0x1e);
    uVar19 = table(0x5dc5a8, uVar15&0xff) ^ table(0x5dc1a8, uVar21&0xff) ^ table(0x5dc9a8, uVar22&0xff) ^ table(0x5dcda8, uVar19>>0x18) ^ state_word(state, 0x1f);
    uVar15 = table(0x5e25a8, (uVar16>>0xe&0x3fc)/4) ^ table(0x5e21a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5e29a8, uVar19>>8&0xff) ^ table(0x5e2da8, uVar18>>8&0xff) ^ state_word(state, 0x21);
    uVar21 = table(0x5e15a8, uVar20>>0x18) ^ table(0x5e11a8, (uVar18>>0xe&0x3fc)/4) ^ table(0x5e19a8, uVar16>>0x18) ^ table(0x5e1da8, (uVar19>>0xe&0x3fc)/4) ^ state_word(state, 0x22);
    uVar22 = table(0x5e05a8, uVar18>>0x18) ^ table(0x5e01a8, uVar19>>0x18) ^ table(0x5e09a8, uVar20&0xff) ^ table(0x5e0da8, uVar16&0xff) ^ state_word(state, 0x20);
    uVar20 = table(0x5e35a8, uVar19&0xff) ^ table(0x5e31a8, uVar16>>8&0xff) ^ table(0x5e39a8, uVar18&0xff) ^ table(0x5e3da8, uVar20>>8&0xff) ^ state_word(state, 0x23);
    uVar18 = table(0x5db5a8, uVar22&0xff) ^ table(0x5db1a8, uVar20>>0x18) ^ table(0x5db9a8, uVar21>>8&0xff) ^ table(0x5dbda8, (uVar15>>0xe&0x3fc)/4) ^ state_word(state, 0x25);
    uVar16 = table(0x5d85a8, uVar21&0xff) ^ table(0x5d81a8, uVar22>>0x18) ^ table(0x5d89a8, uVar15>>8&0xff) ^ table(0x5d8da8, (uVar20>>0xe&0x3fc)/4) ^ state_word(state, 0x27);
    uVar19 = table(0x5da5a8, uVar20&0xff) ^ table(0x5da1a8, uVar15>>0x18) ^ table(0x5da9a8, uVar22>>8&0xff) ^ table(0x5dada8, (uVar21>>0xe&0x3fc)/4) ^ state_word(state, 0x26);
    uStack_48 = (uVar19) as u32;
    uVar22 = table(0x5d95a8, uVar15&0xff) ^ table(0x5d91a8, uVar21>>0x18) ^ table(0x5d99a8, uVar20>>8&0xff) ^ table(0x5d9da8, (uVar22>>0xe&0x3fc)/4) ^ state_word(state, 0x24);
    uVar20 = table(0x5dd5a8, uVar19>>0x18) ^ table(0x5dd1a8, uVar22>>0x18) ^ table(0x5dd9a8, (uVar18>>0xe&0x3fc)/4) ^ table(0x5ddda8, uVar16>>0x18) ^ state_word(state, 0x29);
    uVar21 = table(0x5de5a8, uVar18>>8&0xff) ^ table(0x5de1a8, (uVar19>>0xe&0x3fc)/4) ^ table(0x5de9a8, (uVar16>>0xe&0x3fc)/4) ^ table(0x5deda8, (uVar22>>0xe&0x3fc)/4) ^ state_word(state, 0x2a);
    uStack_38 = (uVar20 & 0xff) as u32;
    uStack_40 = (uVar20 >> 8 & 0xff) as u32;
    uVar15 = table(0x5df5a8, uVar16>>8&0xff) ^ table(0x5df1a8, uVar18&0xff) ^ table(0x5df9a8, uVar22>>8&0xff) ^ table(0x5dfda8, uVar19>>8&0xff) ^ state_word(state, 0x28);
    uVar16 = table(0x5dc5a8, uVar22&0xff) ^ table(0x5dc1a8, uVar16&0xff) ^ table(0x5dc9a8, uVar19&0xff) ^ table(0x5dcda8, uVar18>>0x18) ^ state_word(state, 0x2b);
    uStack_50 = (uVar16 >> 8 & 0xff) as u32;
    uVar11 = table(0x5e35a8, uVar16&0xff) ^ table(0x5e31a8, uVar15>>8&0xff) ^ table(0x5e39a8, uStack_38) ^ table(0x5e3da8, uVar21>>8&0xff) ^ state_word(state, 0x2d);
    uVar23 = table(0x5e05a8, uVar20>>0x18) ^ table(0x5e01a8, uVar16>>0x18) ^ table(0x5e09a8, uVar21&0xff) ^ table(0x5e0da8, uVar15&0xff) ^ state_word(state, 0x2f);
    uStack_58 = (uVar11 & 0xff) as u32;
    uVar12 = table(0x5e25a8, (uVar15>>0xe&0x3fc)/4) ^ table(0x5e21a8, (uVar21>>0xe&0x3fc)/4) ^ table(0x5e29a8, uStack_50) ^ table(0x5e2da8, uStack_40) ^ state_word(state, 0x2c);
    uVar17 = table(0x5e15a8, uVar21>>0x18) ^ table(0x5e11a8, (uVar20>>0xe&0x3fc)/4) ^ table(0x5e19a8, uVar15>>0x18) ^ table(0x5e1da8, (uVar16>>0xe&0x3fc)/4) ^ state_word(state, 0x2e);
    uVar13 = table(0x5e45a8, uVar17&0xff) ^ table(0x5e41a8, uVar23>>0x18) ^ table(0x5e49a8, uVar12>>8&0xff) ^ table(0x5e4da8, (uVar11>>0xe&0x3fc)/4) ^ state_word(state, 0x31);
    uVar19 = table(0x5e55a8, uVar12&0xff) ^ table(0x5e51a8, uVar17>>0x18) ^ table(0x5e59a8, uVar11>>8&0xff) ^ table(0x5e5da8, (uVar23>>0xe&0x3fc)/4) ^ state_word(state, 0x32);
    uVar20 = table(0x5e95a8, uVar19>>8&0xff);
    uVar15 = table(0x5e91a8, uVar19&0xff);
    uVar16 = table(0x5e99a8, (uVar19>>0xe&0x3fc)/4);
    uVar19 = table(0x5e9da8, uVar19>>0x18);
    uVar24 = table(0x5e65a8, uStack_58) ^ table(0x5e61a8, uVar12>>0x18) ^ table(0x5e69a8, uVar23>>8&0xff) ^ table(0x5e6da8, (uVar17>>0xe&0x3fc)/4) ^ state_word(state, 0x30);
    uVar18 = table(0x5ea5a8, uVar24>>8&0xff);
    uVar21 = table(0x5ea1a8, uVar24&0xff);
    uVar22 = table(0x5ea9a8, (uVar24>>0xe&0x3fc)/4);
    uVar24 = table(0x5eada8, uVar24>>0x18);
    uVar23 = table(0x5e75a8, uVar23&0xff) ^ table(0x5e71a8, uVar11>>0x18) ^ table(0x5e79a8, uVar17>>8&0xff) ^ table(0x5e7da8, (uVar12>>0xe&0x3fc)/4) ^ state_word(state, 0x33);
    uVar11 = table(0x5eb5a8, uVar23>>0x18);
    uVar12 = table(0x5eb1a8, (uVar23>>0xe&0x3fc)/4);
    uVar17 = table(0x5eb9a8, uVar23&0xff);
    uVar23 = table(0x5ebda8, uVar23>>8&0xff);
    uVar3 = state_word(state, 0x35);
    uVar4 = state_word(state, 0x36);
    uVar5 = state_word(state, 0x37);
    set_word(out, 0, table(0x5e85a8, uVar13>>8&0xff)^ table(0x5e81a8, uVar13&0xff)^ table(0x5e89a8, (uVar13>>0xe&0x3fc)/4)^ table(0x5e8da8, uVar13>>0x18)^state_word(state, 0x34));
    set_word(out, 1, uVar20^uVar15^uVar16^uVar19^uVar3);
    set_word(out, 2, uVar18^uVar21^uVar22^uVar24^uVar4);
    set_word(out, 3, uVar11^uVar12^uVar17^uVar23^uVar5);
}

fn state_word(state: &[u8; 744], index: usize) -> u32 {
    let o = index * 4;
    u32::from_le_bytes([state[o], state[o + 1], state[o + 2], state[o + 3]])
}

fn set_word(out: &mut [u8; 16], index: usize, value: u32) {
    out[index * 4..index * 4 + 4].copy_from_slice(&value.to_le_bytes());
}

