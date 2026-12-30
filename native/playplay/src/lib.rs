//! PlayPlay audio decryption engine (license response -> key -> stream cipher).
//!
//! Ported from Mystify's `mystify-core` PlayPlay v5 implementation for Square,
//! as permitted in <https://github.com/Angelydapeely56/Mystify/issues/137>.
//! The key schedule and cipher context routines use the clean-room P-code
//! runtime and semantic resources from SpotiRip-Lossless (CC BY-NC-SA 4.0),
//! targeting Spotify's 1.3.8.620 Linux client protocol (PlayPlay v5, token
//! `029e6d79cfb7820ca6c35972d33c442a`), which the live backend still serves.
//! Fast block transform tables and nested VM handler semantics were ported to
//! Rust; see `src/data/NOTICE.md`.

mod block;
mod cipher;
mod nested;
mod pcode;
mod tables;

use cipher::Cipher;
use std::fmt;

/// PlayPlay protocol constants accepted by the live backend.
pub const PLAYPLAY_VERSION: i32 = 5;
pub const PLAYPLAY_TOKEN: [u8; 16] = [
    0x02, 0x9e, 0x6d, 0x79, 0xcf, 0xb7, 0x82, 0x0c,
    0xa6, 0xc3, 0x59, 0x72, 0xd3, 0x3c, 0x44, 0x2a,
];

#[derive(Debug, Clone)]
pub struct PlayPlayError(pub String);

impl fmt::Display for PlayPlayError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for PlayPlayError {}

impl From<String> for PlayPlayError {
    fn from(s: String) -> Self {
        Self(s)
    }
}

pub struct PlayPlayEngine {
    runtime: pcode::PcodeRuntime,
    cipher: Option<Cipher>,
}

/// Parse the operation tables in the background before a fetch needs them.
pub fn preload() {
    pcode::preload();
}

impl PlayPlayEngine {
    pub fn new() -> Result<Self, PlayPlayError> {
        let runtime = pcode::PcodeRuntime::new().map_err(PlayPlayError)?;
        Ok(Self {
            runtime,
            cipher: None,
        })
    }

    /// Derive the 28-byte PlayPlay key record from the 24-byte license response.
    pub fn derive(&mut self, response: &[u8]) -> Result<[u8; 28], PlayPlayError> {
        self.runtime.derive(response).map_err(PlayPlayError)
    }

    pub fn init_cipher(&mut self, key: &[u8; 28]) -> Result<(), PlayPlayError> {
        self.runtime.init_cipher(key).map_err(PlayPlayError)?;
        let context = self.runtime.cipher_state().map_err(PlayPlayError)?;
        self.cipher = Some(Cipher::new(&context));
        Ok(())
    }

    pub fn decrypt(&mut self, offset: u64, data: &mut [u8]) -> Result<(), PlayPlayError> {
        let Self { runtime, cipher } = self;
        let cipher = cipher
            .as_mut()
            .ok_or_else(|| PlayPlayError("cipher is not initialized".into()))?;
        cipher.decrypt(runtime, offset, data).map_err(PlayPlayError)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cipher_hex(s: &str) -> Vec<u8> {
        let b = s.as_bytes();
        (0..b.len() / 2)
            .map(|i| u8::from_str_radix(std::str::from_utf8(&b[i * 2..i * 2 + 2]).unwrap(), 16).unwrap())
            .collect()
    }

    #[test]
    fn engine_reference_vector() {
        let response = cipher_hex("0a10000102030405060708090a0b0c0d0e0f120401000000");
        let mut engine = PlayPlayEngine::new().unwrap();
        let key = engine.derive(&response).unwrap();
        assert_eq!(
            key.to_vec(),
            cipher_hex("b3aca47599dbcc946744cf2d4814f66665b88e63035f09f401000000")
        );
        engine.init_cipher(&key).unwrap();
        let mut data: Vec<u8> = (0..64).map(|i| (i * 3) as u8).collect();
        engine.decrypt(0, &mut data).unwrap();
        assert_eq!(
            data,
            cipher_hex("3bd34baac741ef271af190dd480e4a2463c9ebbd1c641c0df536e78130f4ab5d9a536252a40c7bb4e18bdc605752e613402d3244d96af6f13d896b1b87cb2556")
        );
    }

    #[test]
    fn seek_and_piecewise_match_sequential() {
        let response = cipher_hex("0a10000102030405060708090a0b0c0d0e0f120401000000");
        let total = 1_100_000usize;
        let original: Vec<u8> = (0..total).map(|i| ((i * 31 + 7) & 0xff) as u8).collect();

        let mut e1 = PlayPlayEngine::new().unwrap();
        let key1 = e1.derive(&response).unwrap();
        e1.init_cipher(&key1).unwrap();
        let mut whole = original.clone();
        e1.decrypt(0, &mut whole).unwrap();

        let mut e2 = PlayPlayEngine::new().unwrap();
        let key2 = e2.derive(&response).unwrap();
        assert_eq!(key1, key2);
        e2.init_cipher(&key2).unwrap();

        let plan: Vec<(usize, usize)> = vec![
            (900_000, 13_337),
            (17, 500),
            (1_099_000, 999),
            (1_000, 500_000),
            (0, 16),
            (1_002, 700_000),
            (500_000, 400_000),
        ];
        for (pos, len) in plan {
            if pos >= total {
                continue;
            }
            let end = (pos + len).min(total);
            let mut buf = original[pos..end].to_vec();
            e2.decrypt(pos as u64, &mut buf).unwrap();
            assert_eq!(buf, whole[pos..end], "mismatch at offset {pos} len {}", end - pos);
        }
    }

    #[test]
    fn block_reference_vector() {
        let initial = cipher_hex("54ea71b30100000001000000f167b72f54f06a89e57213d97f979767a0bb11ecf48055ad58a747fb4f3f9f2cb231a9069853b6ff62a64c79dc054365c5226ab085271bbb372ff18f3a56535a88b2d5c4b623119c8fe38b2b870d7ed49d3cf9dc6ab08f74e9bd50ff558e92f9b096e89aec59da25589bf25ccf50dbd0499b73751219683e427fc48ca5913361f32ae10b94d92408b019513cdfd0bbf2dd501d99495fe1f4e5eb4d526c460f4e8db96c3049e521925f8ba72b8570e20d0b814671a7ffe805f4935a4391eecb37564a99c6ce48a4c66c6c343ffb87d75bd082beb08b26e0e30f45deb9537ea9aed93482e8a72088396f8161ec316b417fdd96283c4f2d90b3a1d187f1d8f3e94ae7fa1ee4f5a49f71b17beddb66844b5d8005018c0ea8acaa5fef627e6a3ee25aa908cf2a24298afd0b5713b9e1eb4776856daf3ddf15c9c0d0025e1d220018369d7042d79a480907262b928f6455beabc212dcbc27b5bb78bffb73e02e7ac6915bcd540ff7ff981f38cb9511c5ee9c97d3214e77cc8e5033d6f6d4792ca3537537063056a2e56772a68b6823e604106e17598dad861ae33acec3f0bab7fea54c60c83b990d2f89de7dd546c1f4b4ca58166c32937cb6c4daa044b06349031b1c0ceaaef8655c254d43b240d251fc943f0a9b45c783f29ef95274bdb835141969bff295d6faa5c8c131febc7741dae1627fa460294d565ac661263c6fff1cdb59d5ed71ee1e0d5c684846f32a9c21ca8d8319cec3fdd1204ef880e9642d0b18233e81cf733b99116727ccc99150efd8a00a8684c00f3adc5b725130f6096e55de88be15cb22e063df3807a14796161ab7a9908fd3ad8712828e149f7c8b453df59a2ee62ce8e33678a303a279d0c4ddabba256d35eaaaa8d201cd756532d46c8c697ab197e45f6b9d7e52acbbeb5e4f00c5f106f485133992492f4c342854c2571bb6afe5ae10f7248a045db040d9333f93b84b4a7bf9989bd7b9531f0cbda6fb029eb2942be2b51de737057d70ec5874b46a08fc44f0a78942b317c766760e436bf2cd275bf6cf503bd04da3cb4efd3202ea8efc6c296009000000000000000000000000");
        let mut ctx = [0u8; 784];
        ctx.copy_from_slice(&initial);
        let mut c = Cipher::new(&ctx);
        let mut data: Vec<u8> = (0..64).map(|i| (i * 3) as u8).collect();
        let mut rt = pcode::PcodeRuntime::new().unwrap();
        c.decrypt(&mut rt, 0, &mut data).unwrap();
        assert_eq!(
            data,
            cipher_hex("3bd34baac741ef271af190dd480e4a2463c9ebbd1c641c0df536e78130f4ab5d9a536252a40c7bb4e18bdc605752e613402d3244d96af6f13d896b1b87cb2556")
        );
    }
}
