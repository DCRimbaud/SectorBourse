//! 公司季度财务历史的持久化事实账。
//!
//! 职责：只在季末日记录公司经营投影的原始收入、维护及当时参考价，为只读财务投影提供
//! 不依赖当前快照反推的有界历史。
//! 边界：本模块不做市值缩放或 UI 格式化，只负责字段校验、每家公司最多八季的裁剪、
//! 规范排序、状态哈希与可版本化快照编码。
//! 失败语义：季末日不匹配、重复/倒退季度、公司身份漂移或非法计数均拒绝整批输入，
//! 不发布半更新历史。

use crate::{require_identifier, CompanyError};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;

/// 游戏历法每个财务季度的固定天数。
pub const DAYS_PER_FINANCIAL_QUARTER_V1: u64 = 90;

/// 每家公司保留的最大季度数；覆盖两年趋势并限制快照体积。
pub const MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1: usize = 8;

/// 季度财务历史策略版本。
pub const QUARTERLY_FINANCIAL_HISTORY_POLICY_VERSION_V1: &str = "quarterly-financial-v1";

const QUARTERLY_FINANCIAL_HISTORY_SCHEMA_VERSION_V1: u32 = 1;
const QUARTERLY_FINANCIAL_HISTORY_HASH_DOMAIN_V1: &str =
    "SXB_COMPANY_QUARTERLY_FINANCIAL_HISTORY_V1";

/// 判断给定游戏日是否为财务季度最后一天。
///
/// 游戏历法每月固定 30 天、每季固定 90 天，且 `game_day` 从 0 起算；因此每个可被 90 整除
/// 的下一日对应前一日（0-based）收盘。该纯函数同时服务装配和 ABI 测试，避免两处偏移一天。
#[must_use]
pub const fn is_quarter_close_game_day(game_day: u64) -> bool {
    match game_day.checked_add(1) {
        Some(next) => next % DAYS_PER_FINANCIAL_QUARTER_V1 == 0,
        None => false,
    }
}

/// 返回 `game_day` 所属的 0-based 季度序号。
#[must_use]
pub const fn quarter_index_for_game_day(game_day: u64) -> u64 {
    game_day / DAYS_PER_FINANCIAL_QUARTER_V1
}

/// 一次季末观察到的公司财务原始事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyQuarterlyFinancialObservationV1 {
    company_id: String,
    instrument_id: String,
    income_known_sum_minor_units: i64,
    income_source_count: u32,
    income_present_source_count: u32,
    upkeep_known_sum_minor_units: i64,
    upkeep_source_count: u32,
    upkeep_present_source_count: u32,
    reference_price_raw: Option<i64>,
}

impl CompanyQuarterlyFinancialObservationV1 {
    /// 创建并校验一条季末财务观察。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        company_id: String,
        instrument_id: String,
        income_known_sum_minor_units: i64,
        income_source_count: u32,
        income_present_source_count: u32,
        upkeep_known_sum_minor_units: i64,
        upkeep_source_count: u32,
        upkeep_present_source_count: u32,
        reference_price_raw: Option<i64>,
    ) -> Result<Self, CompanyError> {
        let company_id = require_identifier(company_id, "companyId", 192)?;
        let instrument_id = require_identifier(instrument_id, "instrumentId", 192)?;
        if income_present_source_count > income_source_count {
            return Err(CompanyError::new(
                "income present source count exceeds source count",
            ));
        }
        if upkeep_present_source_count > upkeep_source_count {
            return Err(CompanyError::new(
                "upkeep present source count exceeds source count",
            ));
        }
        if reference_price_raw.is_some_and(|price| price <= 0) {
            return Err(CompanyError::new(
                "quarterly financial reference price must be positive",
            ));
        }
        Ok(Self {
            company_id,
            instrument_id,
            income_known_sum_minor_units,
            income_source_count,
            income_present_source_count,
            upkeep_known_sum_minor_units,
            upkeep_source_count,
            upkeep_present_source_count,
            reference_price_raw,
        })
    }

    /// 返回公司稳定身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回公司股票工具标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回收入已知来源合计。
    #[must_use]
    pub const fn income_known_sum_minor_units(&self) -> i64 {
        self.income_known_sum_minor_units
    }

    /// 返回收入观察来源总数。
    #[must_use]
    pub const fn income_source_count(&self) -> u32 {
        self.income_source_count
    }

    /// 返回提供收入值的来源数。
    #[must_use]
    pub const fn income_present_source_count(&self) -> u32 {
        self.income_present_source_count
    }

    /// 返回维护费已知来源合计。
    #[must_use]
    pub const fn upkeep_known_sum_minor_units(&self) -> i64 {
        self.upkeep_known_sum_minor_units
    }

    /// 返回维护费观察来源总数。
    #[must_use]
    pub const fn upkeep_source_count(&self) -> u32 {
        self.upkeep_source_count
    }

    /// 返回提供维护费的来源数。
    #[must_use]
    pub const fn upkeep_present_source_count(&self) -> u32 {
        self.upkeep_present_source_count
    }

    /// 返回季末参考价；缺失时保留为空，允许下游显式降级为未缩放口径。
    #[must_use]
    pub const fn reference_price_raw(&self) -> Option<i64> {
        self.reference_price_raw
    }

    /// 返回附加了季末参考价的新观察，不修改原值。
    #[must_use]
    pub fn with_reference_price(mut self, reference_price_raw: Option<i64>) -> Self {
        self.reference_price_raw = reference_price_raw.filter(|price| *price > 0);
        self
    }
}

/// 已落盘的单个季度财务事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyFinancialQuarterFactV1 {
    quarter_index: u64,
    game_day: u64,
    income_known_sum_minor_units: i64,
    income_source_count: u32,
    income_present_source_count: u32,
    upkeep_known_sum_minor_units: i64,
    upkeep_source_count: u32,
    upkeep_present_source_count: u32,
    reference_price_raw: Option<i64>,
}

impl CompanyFinancialQuarterFactV1 {
    fn from_observation(
        quarter_index: u64,
        game_day: u64,
        observation: &CompanyQuarterlyFinancialObservationV1,
    ) -> Self {
        Self {
            quarter_index,
            game_day,
            income_known_sum_minor_units: observation.income_known_sum_minor_units,
            income_source_count: observation.income_source_count,
            income_present_source_count: observation.income_present_source_count,
            upkeep_known_sum_minor_units: observation.upkeep_known_sum_minor_units,
            upkeep_source_count: observation.upkeep_source_count,
            upkeep_present_source_count: observation.upkeep_present_source_count,
            reference_price_raw: observation.reference_price_raw,
        }
    }

    /// 返回 0-based 季度序号。
    #[must_use]
    pub const fn quarter_index(&self) -> u64 {
        self.quarter_index
    }

    /// 返回该事实的季末游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回收入已知来源合计。
    #[must_use]
    pub const fn income_known_sum_minor_units(&self) -> i64 {
        self.income_known_sum_minor_units
    }

    /// 返回收入来源总数。
    #[must_use]
    pub const fn income_source_count(&self) -> u32 {
        self.income_source_count
    }

    /// 返回提供收入值的来源数。
    #[must_use]
    pub const fn income_present_source_count(&self) -> u32 {
        self.income_present_source_count
    }

    /// 返回维护费已知来源合计。
    #[must_use]
    pub const fn upkeep_known_sum_minor_units(&self) -> i64 {
        self.upkeep_known_sum_minor_units
    }

    /// 返回维护费来源总数。
    #[must_use]
    pub const fn upkeep_source_count(&self) -> u32 {
        self.upkeep_source_count
    }

    /// 返回提供维护费的来源数。
    #[must_use]
    pub const fn upkeep_present_source_count(&self) -> u32 {
        self.upkeep_present_source_count
    }

    /// 返回季末参考价。
    #[must_use]
    pub const fn reference_price_raw(&self) -> Option<i64> {
        self.reference_price_raw
    }
}

/// 单个股票工具的季度历史。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct InstrumentQuarterlyFinancialHistoryV1 {
    company_id: String,
    quarters: Vec<CompanyFinancialQuarterFactV1>,
}

impl InstrumentQuarterlyFinancialHistoryV1 {
    /// 返回该工具绑定的公司稳定身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回按季度升序排列的事实，调用方不得修改底层顺序。
    #[must_use]
    pub fn quarters(&self) -> &[CompanyFinancialQuarterFactV1] {
        &self.quarters
    }
}

/// 有界、按股票工具索引的季度财务历史。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct QuarterlyFinancialHistoryV1 {
    instruments: BTreeMap<String, InstrumentQuarterlyFinancialHistoryV1>,
}

impl QuarterlyFinancialHistoryV1 {
    /// 创建空历史。
    #[must_use]
    pub fn empty() -> Self {
        Self::default()
    }

    /// 返回是否尚无任何历史。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.instruments.is_empty()
    }

    /// 返回包含历史的工具数量。
    #[must_use]
    pub fn instrument_count(&self) -> usize {
        self.instruments.len()
    }

    /// 按工具标识查询只读季度历史。
    #[must_use]
    pub fn for_instrument(
        &self,
        instrument_id: &str,
    ) -> Option<&InstrumentQuarterlyFinancialHistoryV1> {
        self.instruments.get(instrument_id)
    }

    /// 在季末日追加一组观察并返回新的历史对象。
    ///
    /// 该函数只在季末扫描公司投影，因此正常路径每 90 个游戏日才分配一次新映射；同一季度
    /// 同一游戏日的重放必须逐字段一致，冲突或季度倒退会整批失败，避免半更新历史。
    pub fn record_quarter_close(
        &self,
        game_day: u64,
        observations: &[CompanyQuarterlyFinancialObservationV1],
    ) -> Result<Self, CompanyError> {
        if observations.is_empty() {
            return Ok(self.clone());
        }
        if !is_quarter_close_game_day(game_day) {
            return Err(CompanyError::new(
                "quarterly financial history can only be recorded on a quarter-close day",
            ));
        }
        let quarter_index = quarter_index_for_game_day(game_day);
        let mut seen_instruments = BTreeSet::new();
        let mut next = self.clone();
        for observation in observations {
            if !seen_instruments.insert(observation.instrument_id.as_str()) {
                return Err(CompanyError::new(
                    "quarterly financial observations contain duplicate instruments",
                ));
            }
            let fact = CompanyFinancialQuarterFactV1::from_observation(
                quarter_index,
                game_day,
                observation,
            );
            let entry = next
                .instruments
                .entry(observation.instrument_id.clone())
                .or_insert_with(|| InstrumentQuarterlyFinancialHistoryV1 {
                    company_id: observation.company_id.clone(),
                    quarters: Vec::new(),
                });
            if entry.company_id != observation.company_id {
                return Err(CompanyError::new(format!(
                    "instrument {} changed company identity inside quarterly history",
                    observation.instrument_id
                )));
            }
            if let Some(last) = entry.quarters.last_mut() {
                if last.quarter_index == quarter_index {
                    if last.game_day != game_day {
                        return Err(CompanyError::new(
                            "quarterly financial fact has conflicting close game day",
                        ));
                    }
                    if last != &fact {
                        return Err(CompanyError::new(
                            "quarterly financial fact conflicts with an already recorded quarter",
                        ));
                    }
                    continue;
                }
                if last.quarter_index > quarter_index {
                    return Err(CompanyError::new(
                        "quarterly financial history cannot move backwards",
                    ));
                }
            }
            entry.quarters.push(fact);
            if entry.quarters.len() > MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1 {
                // 上一行已确认长度超过上限；饱和减法避免严格 Clippy 将已证明安全的截断减号视作潜在副作用。
                let remove = entry
                    .quarters
                    .len()
                    .saturating_sub(MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1);
                entry.quarters.drain(0..remove);
            }
        }
        Ok(next)
    }

    /// 计算确定性状态哈希；空历史不参与公司日组合哈希，以兼容旧快照。
    pub fn state_hash(&self) -> Result<String, CompanyError> {
        let mut writer = CanonicalWriter::new(QUARTERLY_FINANCIAL_HISTORY_HASH_DOMAIN_V1)
            .map_err(|error| CompanyError::new(error.to_string()))?;
        hash_text(&mut writer, QUARTERLY_FINANCIAL_HISTORY_POLICY_VERSION_V1)?;
        hash_text(&mut writer, &self.instruments.len().to_string())?;
        for (instrument_id, history) in &self.instruments {
            hash_text(&mut writer, instrument_id)?;
            hash_text(&mut writer, &history.company_id)?;
            hash_text(&mut writer, &history.quarters.len().to_string())?;
            for fact in &history.quarters {
                hash_text(&mut writer, &fact.quarter_index.to_string())?;
                hash_text(&mut writer, &fact.game_day.to_string())?;
                hash_text(&mut writer, &fact.income_known_sum_minor_units.to_string())?;
                hash_text(&mut writer, &fact.income_source_count.to_string())?;
                hash_text(&mut writer, &fact.income_present_source_count.to_string())?;
                hash_text(&mut writer, &fact.upkeep_known_sum_minor_units.to_string())?;
                hash_text(&mut writer, &fact.upkeep_source_count.to_string())?;
                hash_text(&mut writer, &fact.upkeep_present_source_count.to_string())?;
                match fact.reference_price_raw {
                    Some(price) => hash_text(&mut writer, &format!("price:{price}"))?,
                    None => hash_text(&mut writer, "price:none")?,
                }
            }
        }
        Ok(writer.finish_hex())
    }

    /// 编码为严格 JSON 值；空历史返回 `None` 以保持旧快照格式不变。
    pub fn encode_optional_value(&self) -> Result<Option<Value>, CompanyError> {
        if self.is_empty() {
            return Ok(None);
        }
        let document = QuarterlyFinancialHistoryJson {
            schema_version: QUARTERLY_FINANCIAL_HISTORY_SCHEMA_VERSION_V1,
            policy_version: QUARTERLY_FINANCIAL_HISTORY_POLICY_VERSION_V1.to_owned(),
            instruments: self
                .instruments
                .iter()
                .map(|(instrument_id, history)| InstrumentHistoryJson {
                    instrument_id: instrument_id.clone(),
                    company_id: history.company_id.clone(),
                    quarters: history
                        .quarters
                        .iter()
                        .map(|fact| QuarterFactJson {
                            quarter_index: fact.quarter_index,
                            game_day: fact.game_day,
                            income_known_sum_minor_units: fact.income_known_sum_minor_units,
                            income_source_count: fact.income_source_count,
                            income_present_source_count: fact.income_present_source_count,
                            upkeep_known_sum_minor_units: fact.upkeep_known_sum_minor_units,
                            upkeep_source_count: fact.upkeep_source_count,
                            upkeep_present_source_count: fact.upkeep_present_source_count,
                            reference_price_raw: fact.reference_price_raw,
                        })
                        .collect(),
                })
                .collect(),
        };
        serde_json::to_value(document).map(Some).map_err(|error| {
            CompanyError::new(format!(
                "quarterly financial history encoding failed: {error}"
            ))
        })
    }

    /// 从严格 JSON 值恢复历史并验证排序、季度边界和计数不变量。
    pub fn decode_value(value: &Value) -> Result<Self, CompanyError> {
        let document: QuarterlyFinancialHistoryJson = serde_json::from_value(value.clone())
            .map_err(|error| {
                CompanyError::new(format!(
                    "quarterly financial history decoding failed: {error}"
                ))
            })?;
        if document.schema_version != QUARTERLY_FINANCIAL_HISTORY_SCHEMA_VERSION_V1
            || document.policy_version != QUARTERLY_FINANCIAL_HISTORY_POLICY_VERSION_V1
        {
            return Err(CompanyError::new(
                "quarterly financial history schema or policy version mismatch",
            ));
        }
        if document.instruments.is_empty() {
            return Err(CompanyError::new(
                "quarterly financial history must not persist an empty document",
            ));
        }
        let mut instruments = BTreeMap::new();
        let mut previous_instrument: Option<String> = None;
        for item in document.instruments {
            let instrument_id = require_identifier(item.instrument_id, "instrumentId", 192)?;
            if previous_instrument
                .as_deref()
                .is_some_and(|previous| previous >= instrument_id.as_str())
            {
                return Err(CompanyError::new(
                    "quarterly financial history instruments are not strictly sorted",
                ));
            }
            let company_id = require_identifier(item.company_id, "companyId", 192)?;
            if item.quarters.is_empty()
                || item.quarters.len() > MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1
            {
                return Err(CompanyError::new(
                    "quarterly financial history instrument quarter count is invalid",
                ));
            }
            let mut quarters = Vec::with_capacity(item.quarters.len());
            let mut previous_quarter: Option<u64> = None;
            for quarter in item.quarters {
                if !is_quarter_close_game_day(quarter.game_day)
                    || quarter.quarter_index != quarter_index_for_game_day(quarter.game_day)
                    || previous_quarter.is_some_and(|previous| previous >= quarter.quarter_index)
                    || quarter.income_present_source_count > quarter.income_source_count
                    || quarter.upkeep_present_source_count > quarter.upkeep_source_count
                    || quarter.reference_price_raw.is_some_and(|price| price <= 0)
                {
                    return Err(CompanyError::new(
                        "quarterly financial history fact violates its invariants",
                    ));
                }
                previous_quarter = Some(quarter.quarter_index);
                quarters.push(CompanyFinancialQuarterFactV1 {
                    quarter_index: quarter.quarter_index,
                    game_day: quarter.game_day,
                    income_known_sum_minor_units: quarter.income_known_sum_minor_units,
                    income_source_count: quarter.income_source_count,
                    income_present_source_count: quarter.income_present_source_count,
                    upkeep_known_sum_minor_units: quarter.upkeep_known_sum_minor_units,
                    upkeep_source_count: quarter.upkeep_source_count,
                    upkeep_present_source_count: quarter.upkeep_present_source_count,
                    reference_price_raw: quarter.reference_price_raw,
                });
            }
            previous_instrument = Some(instrument_id.clone());
            instruments.insert(
                instrument_id,
                InstrumentQuarterlyFinancialHistoryV1 {
                    company_id,
                    quarters,
                },
            );
        }
        Ok(Self { instruments })
    }
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CompanyError> {
    writer
        .text(value)
        .map_err(|error| CompanyError::new(error.to_string()))
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct QuarterlyFinancialHistoryJson {
    schema_version: u32,
    policy_version: String,
    instruments: Vec<InstrumentHistoryJson>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct InstrumentHistoryJson {
    instrument_id: String,
    company_id: String,
    quarters: Vec<QuarterFactJson>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct QuarterFactJson {
    quarter_index: u64,
    game_day: u64,
    income_known_sum_minor_units: i64,
    income_source_count: u32,
    income_present_source_count: u32,
    upkeep_known_sum_minor_units: i64,
    upkeep_source_count: u32,
    upkeep_present_source_count: u32,
    reference_price_raw: Option<i64>,
}

#[cfg(test)]
mod tests {
    use super::{
        is_quarter_close_game_day, quarter_index_for_game_day,
        CompanyQuarterlyFinancialObservationV1, QuarterlyFinancialHistoryV1,
        MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1,
    };
    use crate::CompanyError;

    fn observation(
        company_id: &str,
        instrument_id: &str,
        income: i64,
        price: i64,
    ) -> Result<CompanyQuarterlyFinancialObservationV1, CompanyError> {
        CompanyQuarterlyFinancialObservationV1::new(
            company_id.to_owned(),
            instrument_id.to_owned(),
            income,
            2,
            2,
            income / 2,
            2,
            2,
            Some(price),
        )
    }

    #[test]
    fn quarter_boundary_is_exactly_every_ninety_days() {
        assert!(!is_quarter_close_game_day(0));
        assert!(is_quarter_close_game_day(89));
        assert!(!is_quarter_close_game_day(90));
        assert!(is_quarter_close_game_day(179));
        assert_eq!(quarter_index_for_game_day(89), 0);
        assert_eq!(quarter_index_for_game_day(90), 1);
        assert_eq!(quarter_index_for_game_day(359), 3);
        assert_eq!(quarter_index_for_game_day(360), 4);
    }

    #[test]
    fn history_is_bounded_sorted_and_replay_idempotent() -> Result<(), Box<dyn std::error::Error>> {
        let mut history = QuarterlyFinancialHistoryV1::empty();
        for quarter in 0..10_u64 {
            let game_day = (quarter + 1) * 90 - 1;
            history = history.record_quarter_close(
                game_day,
                &[observation(
                    "company-a",
                    "equity:a",
                    (quarter + 1) as i64,
                    100,
                )?],
            )?;
        }
        let stored = history
            .for_instrument("equity:a")
            .ok_or("history missing")?;
        assert_eq!(
            stored.quarters().len(),
            MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1
        );
        assert_eq!(stored.quarters()[0].quarter_index(), 2);
        assert_eq!(stored.quarters()[7].quarter_index(), 9);

        let replayed =
            history.record_quarter_close(899, &[observation("company-a", "equity:a", 10, 100)?])?;
        assert_eq!(replayed, history);
        let conflicting =
            history.record_quarter_close(899, &[observation("company-a", "equity:a", 11, 100)?]);
        assert!(conflicting.is_err());
        Ok(())
    }

    #[test]
    fn history_round_trips_and_detects_order_or_quarter_tamper(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let history = QuarterlyFinancialHistoryV1::empty().record_quarter_close(
            89,
            &[
                observation("company-a", "equity:a", 1_000, 10_000)?,
                observation("company-b", "equity:b", 2_000, 20_000)?,
            ],
        )?;
        let value = history.encode_optional_value()?.ok_or("value missing")?;
        let decoded = QuarterlyFinancialHistoryV1::decode_value(&value)?;
        assert_eq!(decoded, history);
        assert_eq!(decoded.state_hash()?, history.state_hash()?);

        let mut unsorted = value.clone();
        let instruments = unsorted
            .get_mut("instruments")
            .and_then(|items| items.as_array_mut())
            .ok_or("instruments missing")?;
        instruments.reverse();
        assert!(QuarterlyFinancialHistoryV1::decode_value(&unsorted).is_err());

        let mut wrong_day = value;
        wrong_day["instruments"][0]["quarters"][0]["game_day"] = serde_json::Value::from(90_u64);
        assert!(QuarterlyFinancialHistoryV1::decode_value(&wrong_day).is_err());
        Ok(())
    }
}
