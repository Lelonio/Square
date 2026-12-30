//! Stateful PlayPlay stream cipher context.

use super::block::block_transform;
use super::pcode::PcodeRuntime;

#[derive(Clone)]
pub(crate) struct Cipher {
    pub(crate) header: [u8; 12],
    pub(crate) state: [u8; 744],
    pub(crate) counter: [u8; 16],
    pub(crate) current_block: u64,
}

impl Cipher {
    pub(crate) fn new(context: &[u8; 784]) -> Self {
        let mut header = [0u8; 12];
        let mut state = [0u8; 744];
        let mut counter = [0u8; 16];
        header.copy_from_slice(&context[0..12]);
        state.copy_from_slice(&context[12..12 + 744]);
        counter.copy_from_slice(&context[0x2f4..0x304]);
        let current_block = u64::from_le_bytes(context[0x308..0x310].try_into().unwrap());
        Self {
            header,
            state,
            counter,
            current_block,
        }
    }

    pub(crate) fn context(&self) -> [u8; 784] {
        let mut context = [0u8; 784];
        context[0..12].copy_from_slice(&self.header);
        context[12..12 + 744].copy_from_slice(&self.state);
        context[0x2f4..0x304].copy_from_slice(&self.counter);
        context[0x308..0x310].copy_from_slice(&self.current_block.to_le_bytes());
        context
    }

    fn apply_transform_context(&mut self, runtime: &mut PcodeRuntime) -> Result<(), String> {
        let current = self.context();
        runtime.set_cipher_state(&current)?;
        runtime.transform_cipher()?;
        let context = runtime.cipher_state()?;
        *self = Cipher::new(&context);
        Ok(())
    }

    fn advance(&mut self, runtime: &mut PcodeRuntime) -> Result<(), String> {
        let old = i16::from_le_bytes(self.state[736..738].try_into().unwrap());
        if old == 0 {
            return self.apply_transform_context(runtime);
        }
        self.state[736..738].copy_from_slice(&(old.wrapping_sub(1) as u16).to_le_bytes());
        self.state[15] = self.state[0xe0 + self.state[15] as usize];
        if (old as i8) == 0 {
            self.state[14] = self.state[0x1e0 + self.state[14] as usize];
        }
        Ok(())
    }

    pub(crate) fn decrypt(
        &mut self,
        runtime: &mut PcodeRuntime,
        offset: u64,
        data: &mut [u8],
    ) -> Result<(), String> {
        if data.is_empty() {
            return Ok(());
        }
        let block = offset >> 4;
        if block != self.current_block {
            let context = self.context();
            runtime.set_cipher_state(&context)?;
            runtime.seek_cipher(block)?;
            let updated = runtime.cipher_state()?;
            *self = Cipher::new(&updated);
            self.current_block = block;
        }
        let mut position = (offset & 15) as usize;
        let mut pos = 0usize;
        while pos < data.len() {
            let available = 16 - position;
            let count = available.min(data.len() - pos);
            for i in 0..count {
                data[pos + i] ^= self.counter[position + i];
            }
            pos += count;
            position = 0;
            if count == available && pos < data.len() {
                block_transform(&self.state, &mut self.counter);
                self.advance(runtime)?;
                self.current_block = self.current_block.wrapping_add(1);
            }
        }
        Ok(())
    }
}
