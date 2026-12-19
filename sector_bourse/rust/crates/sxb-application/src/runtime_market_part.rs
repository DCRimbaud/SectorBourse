//! generation 绑定的 StateStore MARKET part 窄值。
//!
//! 构造要求外层 generation 与组合成交快照内全部 lane 的 generation 一致，载荷和状态哈希直接
//! 复用 MARKET owner 的规范编码；物理键固定为 `sector_bourse.gen.<generation>.market`。
//!
//! 本模块只提供 part 值和键，不执行六域集合装配、不写映射、不选择根，也不访问游戏或 JNI。
//! 失败时不得返回带有不一致 generation 或 lane 身份的 part。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use crate::{
    decode_runtime_fill_market_part, encode_runtime_fill_market_part, ApplicationError,
    ApplicationErrorCode, RuntimeFillPortfolioSnapshotV1,
};
use sxb_statestore::GenerationDomain;
use sxb_types::GenerationId;

/// 一个受 generation 栅栏约束的 StateStore MARKET part。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeMarketPartV1 {
    generation_id: GenerationId,
    portfolio: RuntimeFillPortfolioSnapshotV1,
}

impl RuntimeMarketPartV1 {
    /// 校验 generation 和 lane 身份后创建一个 MARKET part。
    pub fn new(
        generation_id: GenerationId,
        portfolio: RuntimeFillPortfolioSnapshotV1,
    ) -> Result<Self, ApplicationError> {
        if generation_id.to_string() != portfolio.generation_id() {
            return Err(failure(
                "MARKET part generation differs from nested fill lanes",
            ));
        }
        Ok(Self {
            generation_id,
            portfolio,
        })
    }

    /// 解码一个当前或旧版 MARKET 载荷用于预期代。
    pub fn decode(generation_id: GenerationId, source: &str) -> Result<Self, ApplicationError> {
        Self::new(generation_id, decode_runtime_fill_market_part(source)?)
    }

    /// 编码规范 MARKET 载荷。
    pub fn encode(&self) -> Result<String, ApplicationError> {
        encode_runtime_fill_market_part(&self.portfolio)
    }

    /// 返回代 栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回组合载荷。
    #[must_use]
    pub const fn portfolio(&self) -> &RuntimeFillPortfolioSnapshotV1 {
        &self.portfolio
    }

    /// 返回规范组合状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        self.portfolio.state_hash()
    }

    /// 返回规范 StateStore MARKET 键。
    #[must_use]
    pub fn part_key(&self) -> String {
        GenerationDomain::Market.key(self.generation_id)
    }
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}
