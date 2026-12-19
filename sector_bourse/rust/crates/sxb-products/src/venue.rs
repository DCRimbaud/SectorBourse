//! 交易所法域和商品本地合法性投影。
//! 本模块不读取 FactionAPI；调用方把已认证的违禁商品和当地合法性传入，模块只做稳定分类。
//!
//! 最近修改：2026-12-08 13:37:25 +08:00

use crate::commodity::CommodityKeyV1;
use crate::{map_canonical, require_lower_identifier, tagged_text, ProductResult};
use std::collections::BTreeSet;
use sxb_canonical::CanonicalWriter;

const VENUE_POLICY_DOMAIN: &str = "SXB_EXCHANGE_VENUE_POLICY_V1";

/// 单个商品在交易所和当前当地市场的可访问性。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityAccessV1 {
    /// 交易所法域和当地市场都允许。
    Allowed,
    /// 交易所允许，但当前当地市场禁止新开仓。
    LocalRestricted,
    /// 交易所法域禁止，不能挂牌。
    Suspended,
}

impl CommodityAccessV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Allowed => "ALLOWED",
            Self::LocalRestricted => "LOCAL_RESTRICTED",
            Self::Suspended => "SUSPENDED",
        }
    }
}

/// 交易所唯一法域及其全局违禁商品集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ExchangeVenuePolicyV1 {
    venue_id: String,
    jurisdiction_id: String,
    prohibited_commodities: BTreeSet<CommodityKeyV1>,
    policy_hash: String,
}

impl ExchangeVenuePolicyV1 {
    /// 创建一个交易所法域策略。
    pub fn new(
        venue_id: String,
        jurisdiction_id: String,
        prohibited_commodities: Vec<CommodityKeyV1>,
    ) -> ProductResult<Self> {
        let venue_id = require_lower_identifier(venue_id, "venueId", 96)?;
        let jurisdiction_id = require_lower_identifier(jurisdiction_id, "jurisdictionId", 96)?;
        let prohibited_commodities = prohibited_commodities.into_iter().collect();
        let mut policy = Self {
            venue_id,
            jurisdiction_id,
            prohibited_commodities,
            policy_hash: String::new(),
        };
        policy.policy_hash = policy.compute_hash()?;
        Ok(policy)
    }

    /// 返回交易所身份。
    #[must_use]
    pub fn venue_id(&self) -> &str {
        &self.venue_id
    }

    /// 返回唯一章程法域身份。
    #[must_use]
    pub fn jurisdiction_id(&self) -> &str {
        &self.jurisdiction_id
    }

    /// 返回法域禁止的商品集合。
    #[must_use]
    pub const fn prohibited_commodities(&self) -> &BTreeSet<CommodityKeyV1> {
        &self.prohibited_commodities
    }

    /// 返回策略规范哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 判断交易所法域是否允许商品挂牌。
    #[must_use]
    pub fn allows_global_listing(&self, key: &CommodityKeyV1) -> bool {
        !self.prohibited_commodities.contains(key)
    }

    /// 结合当前当地市场合法性返回交易票可显示的状态。
    #[must_use]
    pub fn access_for(
        &self,
        key: &CommodityKeyV1,
        local_market_allowed: bool,
    ) -> CommodityAccessV1 {
        if !self.allows_global_listing(key) {
            CommodityAccessV1::Suspended
        } else if !local_market_allowed {
            CommodityAccessV1::LocalRestricted
        } else {
            CommodityAccessV1::Allowed
        }
    }

    fn compute_hash(&self) -> ProductResult<String> {
        let mut writer = CanonicalWriter::new(VENUE_POLICY_DOMAIN).map_err(map_canonical)?;
        tagged_text(&mut writer, "venueId", &self.venue_id)?;
        tagged_text(&mut writer, "jurisdictionId", &self.jurisdiction_id)?;
        let prohibited = self
            .prohibited_commodities
            .iter()
            .map(CommodityKeyV1::canonical_key)
            .collect::<Vec<_>>();
        let prohibited_refs = prohibited.iter().map(String::as_str).collect::<Vec<_>>();
        writer
            .text_list("prohibitedCommodities", &prohibited_refs)
            .map_err(map_canonical)?;
        Ok(writer.finish_hex())
    }
}
