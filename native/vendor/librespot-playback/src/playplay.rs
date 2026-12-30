//! LOCAL PATCH: PlayPlay v5 stream decryption.
//!
//! PlayPlay replaces the per-file AES key with a 24-byte license asked of
//! `/playplay/v1/key/<file id>` (see `SpClient::playplay_license` in
//! librespot-core). The license derives a 28-byte key record that seeds a
//! custom cipher; decryption is random-access by absolute file offset, which
//! is what `Subfile` and symphonia's seeks need.
//!
//! The engine itself lives in the `square-playplay` crate, ported from
//! Mystify under the terms of Angelydapeely56/Mystify#137. `TrackDecryptor`
//! is the seam the loader uses so the AES path stays untouched for the
//! formats PlayPlay does not cover.

use std::io::{self, Read, Seek, SeekFrom};

use librespot_audio::AudioDecrypt;
use librespot_core::audio_key::AudioKey;
use librespot_metadata::audio::{AudioFileFormat, AudioFiles};
use square_playplay::{PlayPlayEngine, PlayPlayError};

/// The length of the license response the PlayPlay endpoint answers with.
pub const PLAYPLAY_LICENSE_LEN: usize = 24;

/// The formats PlayPlay licenses: Ogg Vorbis and both FLAC rungs — the same
/// set Mystify's quality picker ranks.
pub(crate) fn playplay_eligible(format: AudioFileFormat) -> bool {
    AudioFiles::is_ogg_vorbis(format)
        || matches!(format, AudioFileFormat::FLAC_FLAC | AudioFileFormat::FLAC_FLAC_24BIT)
}

/// Decrypts a reader with the PlayPlay cipher, tracking the absolute position
/// in the encrypted file so seeks land on the right keystream offset.
pub struct PlayPlayDecrypt<T: Read> {
    engine: PlayPlayEngine,
    reader: T,
    position: u64,
}

impl<T: Read> PlayPlayDecrypt<T> {
    pub fn new(license: &[u8], reader: T) -> Result<Self, PlayPlayError> {
        if license.len() != PLAYPLAY_LICENSE_LEN {
            return Err(PlayPlayError(format!(
                "PlayPlay license is {} bytes, expected {PLAYPLAY_LICENSE_LEN}",
                license.len()
            )));
        }
        let mut engine = PlayPlayEngine::new()?;
        let key = engine.derive(license)?;
        engine.init_cipher(&key)?;
        Ok(Self {
            engine,
            reader,
            position: 0,
        })
    }
}

impl<T: Read> Read for PlayPlayDecrypt<T> {
    fn read(&mut self, output: &mut [u8]) -> io::Result<usize> {
        let len = self.reader.read(output)?;
        if len > 0 {
            self.engine
                .decrypt(self.position, &mut output[..len])
                .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
            self.position += len as u64;
        }
        Ok(len)
    }
}

impl<T: Read + Seek> Seek for PlayPlayDecrypt<T> {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        let newpos = self.reader.seek(pos)?;
        self.position = newpos;
        Ok(newpos)
    }
}

/// The decryptor a loaded file is wrapped in: PlayPlay when a license was
/// had for it, the classic AES key path otherwise.
pub enum TrackDecryptor<T: Read> {
    Aes(AudioDecrypt<T>),
    PlayPlay(PlayPlayDecrypt<T>),
}

impl<T: Read> TrackDecryptor<T> {
    pub fn aes(key: Option<AudioKey>, reader: T) -> Self {
        Self::Aes(AudioDecrypt::new(key, reader))
    }

    pub fn playplay(license: &[u8], reader: T) -> Result<Self, PlayPlayError> {
        Ok(Self::PlayPlay(PlayPlayDecrypt::new(license, reader)?))
    }
}

impl<T: Read> Read for TrackDecryptor<T> {
    fn read(&mut self, output: &mut [u8]) -> io::Result<usize> {
        match self {
            Self::Aes(inner) => inner.read(output),
            Self::PlayPlay(inner) => inner.read(output),
        }
    }
}

impl<T: Read + Seek> Seek for TrackDecryptor<T> {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        match self {
            Self::Aes(inner) => inner.seek(pos),
            Self::PlayPlay(inner) => inner.seek(pos),
        }
    }
}
