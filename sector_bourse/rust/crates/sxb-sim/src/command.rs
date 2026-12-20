//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/command.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   从固定 seed 和稳定噪声按命令索引生成可重放的仿真命令序列。
//!
//! 边界与不变量：
//!   第 `index` 条命令只由 seed、配置和 index 决定，不依赖此前是否生成；生成批次只分配调用方
//!   明确请求的数量，不在生成器内部保存历史。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::SimError;
use crate::rng::{Seed, SplitMix64, StableNoise};

const COMMAND_STREAM: &str = "sxb-sim.commands.v1";
const COMMAND_KIND_COUNT: u64 = 8;
const FULL_U64_RANGE_SPAN: u128 = 1_u128 << 64;

/// 仿真命令的稳定种类集合。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Hash)]
pub enum GeneratedCommandKind {
    /// 提交仿真订单。
    SubmitOrder,
    /// 撤销仿真订单。
    CancelOrder,
    /// 向仿真账户存入资金。
    Deposit,
    /// 从仿真账户取出资金。
    Withdraw,
    /// 推进受控时钟。
    AdvanceClock,
    /// 请求保存快照。
    Save,
    /// 请求重载快照。
    Reload,
    /// 触发一次宿主回调。
    Callback,
}

impl GeneratedCommandKind {
    fn from_index(index: u64) -> Self {
        match index & (COMMAND_KIND_COUNT - 1) {
            0 => Self::SubmitOrder,
            1 => Self::CancelOrder,
            2 => Self::Deposit,
            3 => Self::Withdraw,
            4 => Self::AdvanceClock,
            5 => Self::Save,
            6 => Self::Reload,
            _ => Self::Callback,
        }
    }
}

/// 命令生成器的显式取值范围。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Hash)]
pub struct CommandGeneratorConfig {
    instrument_count: u32,
    max_quantity: i64,
    min_price: i64,
    max_price: i64,
}

impl CommandGeneratorConfig {
    /// 校验并构造命令取值范围。
    pub fn new(
        instrument_count: u32,
        max_quantity: i64,
        min_price: i64,
        max_price: i64,
    ) -> Result<Self, SimError> {
        if instrument_count == 0 {
            return Err(SimError::InvalidConfiguration(
                "command instrument count must be nonzero",
            ));
        }
        if max_quantity <= 0 {
            return Err(SimError::InvalidConfiguration(
                "command max quantity must be positive",
            ));
        }
        if min_price > max_price {
            return Err(SimError::InvalidConfiguration(
                "command min price exceeds max price",
            ));
        }
        Ok(Self {
            instrument_count,
            max_quantity,
            min_price,
            max_price,
        })
    }

    /// 返回可选择的标的总数。
    #[must_use]
    pub const fn instrument_count(&self) -> u32 {
        self.instrument_count
    }

    /// 返回最大数量。
    #[must_use]
    pub const fn max_quantity(&self) -> i64 {
        self.max_quantity
    }

    /// 返回最小价格。
    #[must_use]
    pub const fn min_price(&self) -> i64 {
        self.min_price
    }

    /// 返回最大价格。
    #[must_use]
    pub const fn max_price(&self) -> i64 {
        self.max_price
    }
}

/// 一条由固定 seed 生成的仿真命令。
#[derive(Clone, Debug, Eq, PartialEq, Hash)]
pub struct GeneratedCommand {
    /// 从零开始的命令索引。
    pub sequence: u64,
    /// 稳定命令种类。
    pub kind: GeneratedCommandKind,
    /// 标的索引，范围为 `0..instrument_count`。
    pub instrument: u32,
    /// 正整数数量，范围为 `1..=max_quantity`。
    pub quantity: i64,
    /// 价格，范围为 `min_price..=max_price`。
    pub price: i64,
    /// 稳定幂等请求标识。
    pub client_id: u64,
}

/// 无内部游标、可按索引重放的命令生成器。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommandGenerator {
    seed: Seed,
    config: CommandGeneratorConfig,
    noise: StableNoise,
}

impl CommandGenerator {
    /// 从固定 seed 和已校验配置构造命令生成器。
    #[must_use]
    pub fn new(seed: Seed, config: CommandGeneratorConfig) -> Self {
        Self {
            seed,
            config,
            noise: StableNoise::new(seed, COMMAND_STREAM),
        }
    }

    /// 返回固定种子。
    #[must_use]
    pub const fn seed(&self) -> Seed {
        self.seed
    }

    /// 返回命令取值配置。
    #[must_use]
    pub const fn config(&self) -> CommandGeneratorConfig {
        self.config
    }

    /// 生成从零开始、长度为 `count` 的确定性命令序列。
    ///
    /// 返回向量完全按调用方指定的 `count` 分配；生成器本身不保留历史。
    pub fn generate(&self, count: usize) -> Result<Vec<GeneratedCommand>, SimError> {
        let mut commands = Vec::with_capacity(count);
        for index in 0..count {
            let sequence = u64::try_from(index)
                .map_err(|_| SimError::ArithmeticOverflow("command sequence index"))?;
            commands.push(self.command_at(sequence)?);
        }
        Ok(commands)
    }

    /// 按稳定索引生成单条命令，可用于故障后的定点重放。
    pub fn command_at(&self, sequence: u64) -> Result<GeneratedCommand, SimError> {
        let state = self.noise.sample(0, sequence);
        let mut rng = SplitMix64::from_state(state);
        let kind = GeneratedCommandKind::from_index(rng.next_bounded(COMMAND_KIND_COUNT)?);
        let instrument_bound = u64::from(self.config.instrument_count);
        let instrument = u32::try_from(rng.next_bounded(instrument_bound)?)
            .map_err(|_| SimError::ArithmeticOverflow("command instrument"))?;
        let quantity = sample_i64_range(&mut rng, 1, self.config.max_quantity)?;
        let price = sample_i64_range(&mut rng, self.config.min_price, self.config.max_price)?;
        Ok(GeneratedCommand {
            sequence,
            kind,
            instrument,
            quantity,
            price,
            client_id: rng.next_u64(),
        })
    }
}

fn sample_i64_range(rng: &mut SplitMix64, min: i64, max: i64) -> Result<i64, SimError> {
    let minimum = i128::from(min);
    let maximum = i128::from(max);
    let width = maximum
        .checked_sub(minimum)
        .and_then(|value| value.checked_add(1))
        .ok_or(SimError::ArithmeticOverflow("command range width"))?;
    let span =
        u128::try_from(width).map_err(|_| SimError::ArithmeticOverflow("command range width"))?;
    let offset = if span == FULL_U64_RANGE_SPAN {
        u128::from(rng.next_u64())
    } else if span == 0 || span > FULL_U64_RANGE_SPAN {
        return Err(SimError::ArithmeticOverflow("command range span"));
    } else {
        let bound =
            u64::try_from(span).map_err(|_| SimError::ArithmeticOverflow("command range bound"))?;
        u128::from(rng.next_bounded(bound)?)
    };
    let selected = minimum
        .checked_add(
            i128::try_from(offset)
                .map_err(|_| SimError::ArithmeticOverflow("command range offset"))?,
        )
        .ok_or(SimError::ArithmeticOverflow("command range selection"))?;
    i64::try_from(selected).map_err(|_| SimError::ArithmeticOverflow("command range result"))
}

#[cfg(test)]
mod tests {
    use super::{CommandGenerator, CommandGeneratorConfig};
    use crate::rng::Seed;

    #[test]
    fn same_seed_replays_identical_commands_and_different_seed_differs(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let config = CommandGeneratorConfig::new(4, 100, 10, 500)?;
        let first = CommandGenerator::new(Seed::new(42), config).generate(64)?;
        let second = CommandGenerator::new(Seed::new(42), config).generate(64)?;
        let other = CommandGenerator::new(Seed::new(43), config).generate(64)?;
        assert_eq!(first, second);
        assert_ne!(first, other);
        assert_eq!(
            first.get(19),
            Some(&CommandGenerator::new(Seed::new(42), config).command_at(19)?)
        );
        Ok(())
    }

    #[test]
    fn generated_commands_stay_inside_declared_ranges() -> Result<(), Box<dyn std::error::Error>> {
        let config = CommandGeneratorConfig::new(3, 20, -50, 75)?;
        for command in CommandGenerator::new(Seed::new(7), config).generate(128)? {
            assert!(command.instrument < 3);
            assert!((1..=20).contains(&command.quantity));
            assert!((-50..=75).contains(&command.price));
        }
        Ok(())
    }
}
