//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/hash.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   计算领域分离的状态/命令 SHA-256，并用固定大小的链式摘要累积每一步仿真轨迹。
//!
//! 边界与不变量：
//!   所有字段使用固定顺序和大端整数编码；轨迹只保存最新 32 字节摘要，不保留无界历史列表。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::rng::Seed;
use sha2::{Digest, Sha256};
use std::fmt::{Display, Formatter};

const STATE_HASH_DOMAIN: &[u8] = b"SXB_SIM_STATE_V1";
const COMMAND_HASH_DOMAIN: &[u8] = b"SXB_SIM_COMMAND_V1";
const TRAJECTORY_GENESIS_DOMAIN: &[u8] = b"SXB_SIM_TRAJECTORY_GENESIS_V1";
const TRAJECTORY_STEP_DOMAIN: &[u8] = b"SXB_SIM_TRAJECTORY_STEP_V1";

/// 32 字节 SHA-256 摘要值。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct HashDigest([u8; 32]);

impl HashDigest {
    /// 全零摘要，用作空链头。
    pub const ZERO: Self = Self([0_u8; 32]);

    /// 从原始字节构造摘要。
    #[must_use]
    pub const fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    /// 返回底层 32 字节。
    #[must_use]
    pub const fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    /// 返回 64 位小写十六进制文本。
    #[must_use]
    pub fn to_hex(self) -> String {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let mut output = String::with_capacity(64);
        for byte in self.0 {
            output.push(char::from(HEX[usize::from(byte >> 4)]));
            output.push(char::from(HEX[usize::from(byte & 0x0f)]));
        }
        output
    }
}

impl Display for HashDigest {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.to_hex())
    }
}

/// 对状态规范字节计算领域分离摘要。
#[must_use]
pub fn hash_state(state_bytes: &[u8]) -> HashDigest {
    digest_parts(STATE_HASH_DOMAIN, &[state_bytes])
}

/// 对命令规范字节计算领域分离摘要。
#[must_use]
pub fn hash_command(command_bytes: &[u8]) -> HashDigest {
    digest_parts(COMMAND_HASH_DOMAIN, &[command_bytes])
}

/// 每一步累积的固定大小轨迹 hash。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct TrajectoryHash(HashDigest);

impl TrajectoryHash {
    pub(crate) const fn from_digest(digest: HashDigest) -> Self {
        Self(digest)
    }

    /// 从 seed 和初始状态摘要生成轨迹起点。
    #[must_use]
    pub fn genesis(seed: Seed, state_hash: HashDigest) -> Self {
        let seed_bytes = seed.get().to_be_bytes();
        Self(digest_parts(
            TRAJECTORY_GENESIS_DOMAIN,
            &[&seed_bytes, state_hash.as_bytes()],
        ))
    }

    /// 推进一个仿真步并返回新的累积轨迹 hash。
    #[must_use]
    pub fn advance(
        self,
        step: u64,
        clock_now: u64,
        command_hash: HashDigest,
        state_hash: HashDigest,
    ) -> Self {
        let step_bytes = step.to_be_bytes();
        let clock_bytes = clock_now.to_be_bytes();
        Self(digest_parts(
            TRAJECTORY_STEP_DOMAIN,
            &[
                self.0.as_bytes(),
                &step_bytes,
                &clock_bytes,
                command_hash.as_bytes(),
                state_hash.as_bytes(),
            ],
        ))
    }

    /// 返回轨迹摘要。
    #[must_use]
    pub const fn digest(self) -> HashDigest {
        self.0
    }

    /// 返回 64 位小写十六进制轨迹摘要。
    #[must_use]
    pub fn to_hex(self) -> String {
        self.0.to_hex()
    }
}

impl Display for TrajectoryHash {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        self.0.fmt(formatter)
    }
}

pub(crate) fn digest_parts(domain: &[u8], parts: &[&[u8]]) -> HashDigest {
    let mut hasher = Sha256::new();
    hasher.update(domain);
    for part in parts {
        // Rust 的 usize 最大为 128 位，扩宽转换不会截断输入长度。
        let length = part.len() as u128;
        hasher.update(length.to_be_bytes());
        hasher.update(part);
    }
    let digest = hasher.finalize();
    let mut bytes = [0_u8; 32];
    for (slot, byte) in bytes.iter_mut().zip(digest.iter()) {
        *slot = *byte;
    }
    HashDigest::from_bytes(bytes)
}

#[cfg(test)]
mod tests {
    use super::{hash_state, HashDigest, TrajectoryHash};
    use crate::rng::Seed;

    #[test]
    fn state_and_trajectory_hashes_are_stable_and_order_sensitive() {
        let state_a = hash_state(b"state-a");
        let state_b = hash_state(b"state-b");
        assert_eq!(state_a, hash_state(b"state-a"));
        assert_ne!(state_a, state_b);

        let genesis = TrajectoryHash::genesis(Seed::new(5), state_a);
        let first = genesis.advance(1, 10, HashDigest::ZERO, state_b);
        let second = genesis.advance(1, 10, HashDigest::ZERO, state_b);
        assert_eq!(first, second);
        assert_ne!(first, genesis);
        assert_ne!(first, genesis.advance(2, 10, HashDigest::ZERO, state_b));
    }
}
