//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/rng.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   提供固定 seed 的 SplitMix64 流和无内部游标的稳定噪声，支持从状态快照继续或按坐标重放。
//!
//! 边界与不变量：
//!   只使用显式 seed 和确定性整数/哈希运算，不读取系统时间或操作系统随机源；稳定噪声只依赖
//!   seed、流名称、通道和索引，不依赖调用顺序。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::SimError;
use crate::hash::digest_parts;

const SPLITMIX_INCREMENT: u64 = 0x9e37_79b9_7f4a_7c15;
const SPLITMIX_MULTIPLIER_ONE: u64 = 0xbf58_476d_1ce4_e5b9;
const SPLITMIX_MULTIPLIER_TWO: u64 = 0x94d0_49bb_1331_11eb;
const NOISE_KEY_DOMAIN: &[u8] = b"SXB_SIM_STABLE_NOISE_KEY_V1";
const NOISE_SAMPLE_DOMAIN: &[u8] = b"SXB_SIM_STABLE_NOISE_SAMPLE_V1";
const PPM_RANGE: u64 = 2_000_001;
const PPM_BIAS: i64 = 1_000_000;

/// 显式固定的 64 位仿真种子。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct Seed(u64);

impl Seed {
    /// 从原始 64 位值构造固定种子。
    #[must_use]
    pub const fn new(value: u64) -> Self {
        Self(value)
    }

    /// 返回原始种子值。
    #[must_use]
    pub const fn get(self) -> u64 {
        self.0
    }
}

/// 可快照恢复的 SplitMix64 确定性随机流。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    /// 从固定 seed 建立随机流。
    #[must_use]
    pub const fn from_seed(seed: Seed) -> Self {
        Self { state: seed.get() }
    }

    /// 从已保存的内部状态恢复随机流，用于确定性重放。
    #[must_use]
    pub const fn from_state(state: u64) -> Self {
        Self { state }
    }

    /// 返回当前内部状态，可写入仿真快照。
    #[must_use]
    pub const fn state(&self) -> u64 {
        self.state
    }

    /// 生成下一个 64 位确定性值。
    pub fn next_u64(&mut self) -> u64 {
        // SplitMix64 以 64 位回绕作为算法定义的一部分。
        self.state = self.state.wrapping_add(SPLITMIX_INCREMENT);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(SPLITMIX_MULTIPLIER_ONE);
        value = (value ^ (value >> 27)).wrapping_mul(SPLITMIX_MULTIPLIER_TWO);
        value ^ (value >> 31)
    }

    /// 生成下一个 32 位确定性值。
    pub fn next_u32(&mut self) -> u32 {
        let [_, _, _, _, high, mid_high, mid_low, low] = (self.next_u64() >> 32).to_be_bytes();
        u32::from_be_bytes([high, mid_high, mid_low, low])
    }

    /// 生成无模偏置的 `[0, bound)` 值；`bound` 为零时 fail closed。
    pub fn next_bounded(&mut self, bound: u64) -> Result<u64, SimError> {
        if bound == 0 {
            return Err(SimError::InvalidBound(bound));
        }
        let remainder = u64::MAX
            .checked_rem(bound)
            .ok_or(SimError::InvalidBound(bound))?;
        let acceptance_limit = u64::MAX
            .checked_sub(remainder)
            .ok_or(SimError::InvalidBound(bound))?;
        loop {
            let value = self.next_u64();
            if value < acceptance_limit {
                return value
                    .checked_rem(bound)
                    .ok_or(SimError::InvalidBound(bound));
            }
        }
    }
}

/// 只由种子、流名和坐标决定的稳定噪声源。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StableNoise {
    key: [u8; 32],
}

impl StableNoise {
    /// 为指定 seed 和命名流建立稳定噪声源。
    #[must_use]
    pub fn new(seed: Seed, stream: &str) -> Self {
        let seed_bytes = seed.get().to_be_bytes();
        let digest = digest_parts(NOISE_KEY_DOMAIN, &[&seed_bytes, stream.as_bytes()]);
        Self {
            key: *digest.as_bytes(),
        }
    }

    /// 按通道和索引采样一个 64 位稳定值，结果不依赖调用顺序。
    #[must_use]
    pub fn sample(&self, channel: u64, index: u64) -> u64 {
        let channel_bytes = channel.to_be_bytes();
        let index_bytes = index.to_be_bytes();
        let digest = digest_parts(
            NOISE_SAMPLE_DOMAIN,
            &[self.key.as_slice(), &channel_bytes, &index_bytes],
        );
        let mut value = [0_u8; 8];
        for (slot, byte) in value.iter_mut().zip(digest.as_bytes().iter().take(8)) {
            *slot = *byte;
        }
        u64::from_be_bytes(value)
    }

    /// 按通道和索引采样 `[0, bound)` 稳定值。
    pub fn bounded(&self, channel: u64, index: u64, bound: u64) -> Result<u64, SimError> {
        let mut replay = SplitMix64::from_state(self.sample(channel, index));
        replay.next_bounded(bound)
    }

    /// 按通道和索引采样 `[-1_000_000, 1_000_000]` 的 ppm 稳定噪声。
    pub fn signed_ppm(&self, channel: u64, index: u64) -> Result<i64, SimError> {
        let value = self.bounded(channel, index, PPM_RANGE)?;
        let signed =
            i64::try_from(value).map_err(|_| SimError::ArithmeticOverflow("stable noise ppm"))?;
        signed
            .checked_sub(PPM_BIAS)
            .ok_or(SimError::ArithmeticOverflow("stable noise ppm"))
    }
}

#[cfg(test)]
mod tests {
    use super::{Seed, SplitMix64, StableNoise};

    #[test]
    fn splitmix64_matches_frozen_vector_and_restores_from_state() {
        let mut first = SplitMix64::from_seed(Seed::new(0));
        let mut second = SplitMix64::from_seed(Seed::new(0));
        assert_eq!(first.next_u64(), 0xe220_a839_7b1d_cdaf);
        assert_eq!(first.next_u64(), 0x6e78_9e6a_a1b9_65f4);
        assert_eq!(first.next_u64(), 0x06c4_5d18_8009_454f);

        assert_eq!(second.next_u64(), 0xe220_a839_7b1d_cdaf);
        assert_eq!(second.next_u64(), 0x6e78_9e6a_a1b9_65f4);
        assert_eq!(second.next_u64(), 0x06c4_5d18_8009_454f);

        let saved = first.state();
        let mut restored = SplitMix64::from_state(saved);
        assert_eq!(restored.next_u64(), first.next_u64());
        assert_eq!(restored.next_u64(), first.next_u64());
    }

    #[test]
    fn stable_noise_is_order_independent_and_seed_separated(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let alpha = StableNoise::new(Seed::new(17), "orders");
        let beta = StableNoise::new(Seed::new(18), "orders");
        let a_first = alpha.sample(2, 41);
        let a_second = alpha.sample(2, 41);
        let b_first = beta.sample(2, 41);
        assert_eq!(a_first, a_second);
        assert_ne!(a_first, b_first);
        assert_eq!(alpha.signed_ppm(3, 9)?, alpha.signed_ppm(3, 9)?);
        Ok(())
    }
}
