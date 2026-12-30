//! Static whitebox tables used by the PlayPlay Ogg block transform.

const fn load_tables() -> [u32; 29440] {
    let bytes = include_bytes!("data/tables.bin");
    let mut out = [0u32; 29440];
    let mut i = 0;
    while i < out.len() {
        out[i] = u32::from_le_bytes([
            bytes[i * 4],
            bytes[i * 4 + 1],
            bytes[i * 4 + 2],
            bytes[i * 4 + 3],
        ]);
        i += 1;
    }
    out
}

static TABLES: [u32; 29440] = load_tables();

#[inline]
pub fn table(address: u32, index: u32) -> u32 {
    TABLES[((address - 0x5d01a8) / 4 + index) as usize]
}
