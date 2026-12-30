//! 舰载殖民地等移动经营来源的持久化平滑账本。
//!
//! 职责：把活跃移动市场的独立经营贡献做版本化加权、上限约束与逐日平滑，并在移动市场
//! 暂时离开经济系统后冻结、衰减和退役来源，避免存船/取船直接改写公司基本面。
//! 边界：只消费显式公司/市场事实；不进入固定市场覆盖、缺失市场证据、上市资格或公司代次。
//! 失败语义：非法标识、重复来源、回退日期或破坏性快照均失败关闭，不发布半更新账本。

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;

use crate::CompanyError;

/// 当前移动经营账本策略版本。
pub const MOBILE_OPERATING_POLICY_VERSION_V1: &str = "mobile-operating-v1";

// 移动经营账本 JSON 结构版本。
const LEDGER_SCHEMA_VERSION_V1: u32 = 1;
// 移动经营账本规范哈希域。
const LEDGER_STATE_HASH_DOMAIN_V1: &str = "SXB_COMPANY_MOBILE_OPERATING_LEDGER_V1";
// 活跃来源原始经营额进入目标的权重，单位为百万分率。
const MOBILE_ENTRY_WEIGHT_PPM_V1: u64 = 250_000;
// 移动经营额相对固定经营额的最大占比，单位为百万分率。
const MOBILE_MAX_RATIO_TO_FIXED_PPM_V1: u64 = 350_000;
// 每个来源逐日向目标值逼近的平滑系数，单位为百万分率。
const MOBILE_SMOOTHING_ALPHA_PPM_V1: u64 = 125_000;
// 来源暂存后保持冻结值的宽限天数。
const MOBILE_DORMANT_GRACE_DAYS_V1: u64 = 5;
// 来源失踪后把衰减目标降到零并开始退休收尾的天数。
const MOBILE_RETIREMENT_DAYS_V1: u64 = 60;
// 百万分率换算的分母。
const PPM_DENOMINATOR: i128 = 1_000_000;
// 有符号 64 位平台整数可无损承载的最大非负值。
const MAX_JAVA_LONG_U64: u64 = i64::MAX as u64;

/// 把固定经营收入按版本化上限换算为可接受的移动经营收入增量。
///
/// 该函数与移动经营平滑账本使用同一上限常量；负值或零固定收入不能承接移动增量。
#[must_use]
pub fn mobile_income_cap_for_fixed(fixed_income: i64) -> i64 {
    if fixed_income <= 0 {
        return 0;
    }
    let cap = i128::from(fixed_income).saturating_mul(i128::from(MOBILE_MAX_RATIO_TO_FIXED_PPM_V1))
        / PPM_DENOMINATOR;
    i64::try_from(cap).unwrap_or(i64::MAX)
}

/// 单个活跃移动市场对一家公司的原始经营贡献事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MobileOperatingObservationV1 {
    company_id: String,
    source_market_id: String,
    normalized_sector: String,
    source_fingerprint_hash: String,
    economic_flow_proxy: u64,
    asset_proxy: u64,
}

impl MobileOperatingObservationV1 {
    /// 创建并校验一条活跃移动经营观察。
    pub fn new(
        company_id: String,
        source_market_id: String,
        normalized_sector: String,
        source_fingerprint_hash: String,
        economic_flow_proxy: u64,
        asset_proxy: u64,
    ) -> Result<Self, CompanyError> {
        let company_id = require_identifier(company_id, "companyId", 192)?;
        let source_market_id = require_identifier(source_market_id, "sourceMarketId", 128)?;
        let normalized_sector = require_identifier(normalized_sector, "normalizedSector", 128)?;
        let source_fingerprint_hash =
            require_hash(source_fingerprint_hash, "sourceFingerprintHash")?;
        require_java_long(economic_flow_proxy, "economicFlowProxy")?;
        require_java_long(asset_proxy, "assetProxy")?;
        Ok(Self {
            company_id,
            source_market_id,
            normalized_sector,
            source_fingerprint_hash,
            economic_flow_proxy,
            asset_proxy,
        })
    }

    /// 返回目标公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回移动市场的稳定来源身份。
    #[must_use]
    pub fn source_market_id(&self) -> &str {
        &self.source_market_id
    }

    /// 返回移动经营归属的规范行业。
    #[must_use]
    pub fn normalized_sector(&self) -> &str {
        &self.normalized_sector
    }

    /// 返回移动来源当前证据指纹。
    #[must_use]
    pub fn source_fingerprint_hash(&self) -> &str {
        &self.source_fingerprint_hash
    }

    /// 返回移动来源的原始经济流量代理。
    #[must_use]
    pub const fn economic_flow_proxy(&self) -> u64 {
        self.economic_flow_proxy
    }

    /// 返回移动来源的原始资产代理。
    #[must_use]
    pub const fn asset_proxy(&self) -> u64 {
        self.asset_proxy
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct MobileOperatingSourceStateV1 {
    source_market_id: String,
    source_fingerprint_hash: String,
    last_economic_flow_proxy: u64,
    last_asset_proxy: u64,
    smoothed_economic_flow_proxy: u64,
    smoothed_asset_proxy: u64,
    suspended_economic_flow_proxy: u64,
    suspended_asset_proxy: u64,
    consecutive_dormant_days: u64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct CompanyMobileOperatingStateV1 {
    last_update_game_day: u64,
    sources: Vec<MobileOperatingSourceStateV1>,
}

impl CompanyMobileOperatingStateV1 {
    fn new(game_day: u64) -> Self {
        Self {
            last_update_game_day: game_day,
            sources: Vec::new(),
        }
    }

    fn smoothed_economic_flow_proxy(&self) -> u64 {
        self.sources.iter().fold(0_u64, |total, source| {
            total.saturating_add(source.smoothed_economic_flow_proxy)
        })
    }

    fn smoothed_asset_proxy(&self) -> u64 {
        self.sources.iter().fold(0_u64, |total, source| {
            total.saturating_add(source.smoothed_asset_proxy)
        })
    }
}

/// 公司日域持有的移动经营平滑账本。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct MobileOperatingLedgerV1 {
    companies: BTreeMap<String, CompanyMobileOperatingStateV1>,
}

impl MobileOperatingLedgerV1 {
    /// 返回空账本。
    #[must_use]
    pub fn empty() -> Self {
        Self::default()
    }

    /// 判断账本是否没有任何移动经营历史。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.companies.is_empty()
    }

    /// 返回已记录的移动经营公司数量。
    #[must_use]
    pub fn company_count(&self) -> usize {
        self.companies.len()
    }

    /// 返回当前某公司的已应用移动经营贡献；无历史时返回零。
    #[must_use]
    pub fn applied_for(
        &self,
        company_id: &str,
        fixed_economic_flow_proxy: u64,
        fixed_asset_proxy: u64,
    ) -> (u64, u64) {
        let Some(state) = self.companies.get(company_id) else {
            return (0, 0);
        };
        let capped = |fixed: u64, mobile: u64| -> u64 {
            let fixed_cap = i128::from(fixed)
                .checked_mul(i128::from(MOBILE_MAX_RATIO_TO_FIXED_PPM_V1))
                .map_or(u64::MAX, |value| (value / PPM_DENOMINATOR) as u64);
            mobile.min(fixed_cap)
        };
        (
            capped(
                fixed_economic_flow_proxy,
                state.smoothed_economic_flow_proxy(),
            ),
            capped(fixed_asset_proxy, state.smoothed_asset_proxy()),
        )
    }

    /// 生成账本规范哈希。
    pub fn state_hash(&self) -> Result<String, CompanyError> {
        let mut writer = CanonicalWriter::new(LEDGER_STATE_HASH_DOMAIN_V1)
            .map_err(|error| CompanyError::new(error.to_string()))?;
        hash_text(&mut writer, MOBILE_OPERATING_POLICY_VERSION_V1)?;
        hash_text(&mut writer, &MOBILE_ENTRY_WEIGHT_PPM_V1.to_string())?;
        hash_text(&mut writer, &MOBILE_MAX_RATIO_TO_FIXED_PPM_V1.to_string())?;
        hash_text(&mut writer, &MOBILE_SMOOTHING_ALPHA_PPM_V1.to_string())?;
        hash_text(&mut writer, &MOBILE_DORMANT_GRACE_DAYS_V1.to_string())?;
        hash_text(&mut writer, &MOBILE_RETIREMENT_DAYS_V1.to_string())?;
        hash_text(&mut writer, &self.companies.len().to_string())?;
        for (company_id, state) in &self.companies {
            hash_text(&mut writer, company_id)?;
            hash_text(&mut writer, &state.last_update_game_day.to_string())?;
            hash_text(&mut writer, &state.sources.len().to_string())?;
            for source in &state.sources {
                hash_text(&mut writer, &source.source_market_id)?;
                hash_text(&mut writer, &source.source_fingerprint_hash)?;
                hash_text(&mut writer, &source.last_economic_flow_proxy.to_string())?;
                hash_text(&mut writer, &source.last_asset_proxy.to_string())?;
                hash_text(
                    &mut writer,
                    &source.smoothed_economic_flow_proxy.to_string(),
                )?;
                hash_text(&mut writer, &source.smoothed_asset_proxy.to_string())?;
                hash_text(
                    &mut writer,
                    &source.suspended_economic_flow_proxy.to_string(),
                )?;
                hash_text(&mut writer, &source.suspended_asset_proxy.to_string())?;
                hash_text(&mut writer, &source.consecutive_dormant_days.to_string())?;
            }
        }
        Ok(writer.finish_hex())
    }

    /// 推进一个公司日观察，返回全新账本；原账本保持不变。
    ///
    /// `eligible_companies` 映射本次观察前已由固定市场证明并处于上市状态的公司到其规范行业；
    /// 新移动来源不能自行把未上市公司纳入账本，也不能跨行业挂到不匹配的公司。已有来源在
    /// 移动市场失效后进入休眠并逐步退役。每个活跃来源先按固定权重形成目标，再受总贡献
    /// 不超过固定经营额上限的约束；来源暂时缺失时冻结原值，经过宽限期后线性衰减，
    /// 重新出现则从冻结值继续平滑，禁止通过重置来源身份制造跳变。
    ///
    /// 不变量与失败语义：返回新账本而不修改 `self`；同一公司/来源组合重复、行业与固定
    /// 公司不符、游戏日倒退或任何算术失败都拒绝整批输入，不产生半更新状态。来源清单
    /// 始终按市场标识严格排序，完全退役的来源会移除，空公司状态不保留在快照中。
    pub fn advance(
        &self,
        game_day: u64,
        eligible_companies: &BTreeMap<String, String>,
        observations: &[MobileOperatingObservationV1],
    ) -> Result<Self, CompanyError> {
        let mut observations_by_company: BTreeMap<&str, Vec<&MobileOperatingObservationV1>> =
            BTreeMap::new();
        let mut seen = BTreeSet::new();
        for observation in observations {
            if !seen.insert((
                observation.company_id.as_str(),
                observation.source_market_id.as_str(),
            )) {
                return Err(CompanyError::new(
                    "mobile operating observations contain duplicate company/source pairs",
                ));
            }
            if let Some(expected_sector) = eligible_companies.get(&observation.company_id) {
                if expected_sector != &observation.normalized_sector {
                    return Err(CompanyError::new(
                        "mobile operating observation sector differs from company identity",
                    ));
                }
                observations_by_company
                    .entry(observation.company_id.as_str())
                    .or_default()
                    .push(observation);
            }
        }

        let mut company_ids: BTreeSet<String> = self.companies.keys().cloned().collect();
        company_ids.extend(
            observations_by_company
                .keys()
                .map(|company_id| (*company_id).to_owned()),
        );
        let mut next = Self::empty();
        for company_id in company_ids {
            let existing = self.companies.get(&company_id);
            let mut state = existing
                .cloned()
                .unwrap_or_else(|| CompanyMobileOperatingStateV1::new(game_day));
            if game_day < state.last_update_game_day {
                return Err(CompanyError::new(
                    "mobile operating ledger game day regressed",
                ));
            }
            let elapsed_days = game_day
                .checked_sub(state.last_update_game_day)
                .ok_or_else(|| CompanyError::new("mobile operating day subtraction failed"))?;
            let mut active: BTreeMap<&str, &MobileOperatingObservationV1> = BTreeMap::new();
            if let Some(items) = observations_by_company.get(company_id.as_str()) {
                for item in items {
                    active.insert(item.source_market_id.as_str(), *item);
                }
            }

            let smoothing_steps = if existing.is_none() {
                usize::try_from(elapsed_days.max(1)).unwrap_or(usize::MAX)
            } else {
                usize::try_from(elapsed_days).unwrap_or(usize::MAX)
            };
            let mut retained = Vec::with_capacity(state.sources.len().saturating_add(active.len()));
            for mut source in state.sources {
                if let Some(observation) = active.remove(source.source_market_id.as_str()) {
                    source.source_fingerprint_hash = observation.source_fingerprint_hash.clone();
                    source.last_economic_flow_proxy = observation.economic_flow_proxy;
                    source.last_asset_proxy = observation.asset_proxy;
                    source.consecutive_dormant_days = 0;
                    source.suspended_economic_flow_proxy = 0;
                    source.suspended_asset_proxy = 0;
                    apply_smoothing_steps(
                        &mut source.smoothed_economic_flow_proxy,
                        weighted_source_proxy(observation.economic_flow_proxy),
                        smoothing_steps.max(1),
                    );
                    apply_smoothing_steps(
                        &mut source.smoothed_asset_proxy,
                        weighted_source_proxy(observation.asset_proxy),
                        smoothing_steps.max(1),
                    );
                } else {
                    if source.consecutive_dormant_days == 0 {
                        source.suspended_economic_flow_proxy = source.smoothed_economic_flow_proxy;
                        source.suspended_asset_proxy = source.smoothed_asset_proxy;
                    }
                    source.consecutive_dormant_days = source
                        .consecutive_dormant_days
                        .saturating_add(elapsed_days.max(1))
                        .min(MOBILE_RETIREMENT_DAYS_V1);
                    let factor_ppm = source_contribution_ppm(source.consecutive_dormant_days);
                    let target_flow = scale_proxy(source.suspended_economic_flow_proxy, factor_ppm);
                    let target_asset = scale_proxy(source.suspended_asset_proxy, factor_ppm);
                    apply_smoothing_steps(
                        &mut source.smoothed_economic_flow_proxy,
                        target_flow,
                        smoothing_steps.max(1),
                    );
                    apply_smoothing_steps(
                        &mut source.smoothed_asset_proxy,
                        target_asset,
                        smoothing_steps.max(1),
                    );
                }
                if source.consecutive_dormant_days < MOBILE_RETIREMENT_DAYS_V1
                    || source.smoothed_economic_flow_proxy > 0
                    || source.smoothed_asset_proxy > 0
                {
                    retained.push(source);
                }
            }
            for (_, observation) in active {
                let mut source = MobileOperatingSourceStateV1 {
                    source_market_id: observation.source_market_id.clone(),
                    source_fingerprint_hash: observation.source_fingerprint_hash.clone(),
                    last_economic_flow_proxy: observation.economic_flow_proxy,
                    last_asset_proxy: observation.asset_proxy,
                    smoothed_economic_flow_proxy: 0,
                    smoothed_asset_proxy: 0,
                    suspended_economic_flow_proxy: 0,
                    suspended_asset_proxy: 0,
                    consecutive_dormant_days: 0,
                };
                apply_smoothing_steps(
                    &mut source.smoothed_economic_flow_proxy,
                    weighted_source_proxy(observation.economic_flow_proxy),
                    smoothing_steps.max(1),
                );
                apply_smoothing_steps(
                    &mut source.smoothed_asset_proxy,
                    weighted_source_proxy(observation.asset_proxy),
                    smoothing_steps.max(1),
                );
                retained.push(source);
            }
            retained.sort_by(|left, right| left.source_market_id.cmp(&right.source_market_id));
            state.sources = retained;
            state.last_update_game_day = game_day;
            if state.sources.is_empty() {
                continue;
            }
            next.companies.insert(company_id, state);
        }
        Ok(next)
    }

    /// 编码为严格可校验的 JSON 值；空账本返回 `None` 以保留旧快照格式。
    pub fn encode_optional_value(&self) -> Result<Option<Value>, CompanyError> {
        if self.is_empty() {
            return Ok(None);
        }
        let document = MobileOperatingLedgerJson {
            schema_version: LEDGER_SCHEMA_VERSION_V1,
            policy_version: MOBILE_OPERATING_POLICY_VERSION_V1.to_owned(),
            companies: self
                .companies
                .iter()
                .map(|(company_id, state)| MobileCompanyStateJson {
                    company_id: company_id.clone(),
                    last_update_game_day: state.last_update_game_day,
                    sources: state
                        .sources
                        .iter()
                        .map(|source| MobileSourceStateJson {
                            source_market_id: source.source_market_id.clone(),
                            source_fingerprint_hash: source.source_fingerprint_hash.clone(),
                            last_economic_flow_proxy: source.last_economic_flow_proxy,
                            last_asset_proxy: source.last_asset_proxy,
                            smoothed_economic_flow_proxy: source.smoothed_economic_flow_proxy,
                            smoothed_asset_proxy: source.smoothed_asset_proxy,
                            suspended_economic_flow_proxy: source.suspended_economic_flow_proxy,
                            suspended_asset_proxy: source.suspended_asset_proxy,
                            consecutive_dormant_days: source.consecutive_dormant_days,
                        })
                        .collect(),
                })
                .collect(),
        };
        serde_json::to_value(document)
            .map(Some)
            .map_err(|error| CompanyError::new(format!("mobile ledger encoding failed: {error}")))
    }

    /// 从快照值严格解码并重建账本。
    pub fn decode_value(value: &Value) -> Result<Self, CompanyError> {
        let document: MobileOperatingLedgerJson =
            serde_json::from_value(value.clone()).map_err(|error| {
                CompanyError::new(format!("mobile ledger decoding failed: {error}"))
            })?;
        if document.schema_version != LEDGER_SCHEMA_VERSION_V1
            || document.policy_version != MOBILE_OPERATING_POLICY_VERSION_V1
        {
            return Err(CompanyError::new(
                "mobile operating ledger schema or policy version mismatch",
            ));
        }
        let mut companies = BTreeMap::new();
        let mut previous_company_id: Option<String> = None;
        for company in document.companies {
            let company_id = require_identifier(company.company_id, "companyId", 192)?;
            if previous_company_id
                .as_deref()
                .is_some_and(|previous| previous >= company_id.as_str())
            {
                return Err(CompanyError::new(
                    "mobile operating ledger companies are not strictly sorted",
                ));
            }
            if company.sources.is_empty() {
                return Err(CompanyError::new(
                    "mobile operating ledger company has no retained sources",
                ));
            }
            let mut sources = Vec::with_capacity(company.sources.len());
            let mut source_ids = BTreeSet::new();
            for source in company.sources {
                let source_market_id =
                    require_identifier(source.source_market_id, "sourceMarketId", 128)?;
                if !source_ids.insert(source_market_id.clone()) {
                    return Err(CompanyError::new(
                        "mobile operating ledger contains duplicate sources",
                    ));
                }
                let source_fingerprint_hash =
                    require_hash(source.source_fingerprint_hash, "sourceFingerprintHash")?;
                require_java_long(source.last_economic_flow_proxy, "lastEconomicFlowProxy")?;
                require_java_long(source.last_asset_proxy, "lastAssetProxy")?;
                require_java_long(
                    source.smoothed_economic_flow_proxy,
                    "smoothedEconomicFlowProxy",
                )?;
                require_java_long(source.smoothed_asset_proxy, "smoothedAssetProxy")?;
                require_java_long(
                    source.suspended_economic_flow_proxy,
                    "suspendedEconomicFlowProxy",
                )?;
                require_java_long(source.suspended_asset_proxy, "suspendedAssetProxy")?;
                if source.consecutive_dormant_days > MOBILE_RETIREMENT_DAYS_V1 {
                    return Err(CompanyError::new(
                        "mobile operating ledger retains retired source",
                    ));
                }
                if source.consecutive_dormant_days == 0
                    && (source.suspended_economic_flow_proxy != 0
                        || source.suspended_asset_proxy != 0)
                {
                    return Err(CompanyError::new(
                        "active mobile operating source carries suspended values",
                    ));
                }
                if source.consecutive_dormant_days == MOBILE_RETIREMENT_DAYS_V1
                    && source.smoothed_economic_flow_proxy == 0
                    && source.smoothed_asset_proxy == 0
                {
                    return Err(CompanyError::new(
                        "mobile operating ledger retains fully decayed retired source",
                    ));
                }
                sources.push(MobileOperatingSourceStateV1 {
                    source_market_id,
                    source_fingerprint_hash,
                    last_economic_flow_proxy: source.last_economic_flow_proxy,
                    last_asset_proxy: source.last_asset_proxy,
                    smoothed_economic_flow_proxy: source.smoothed_economic_flow_proxy,
                    smoothed_asset_proxy: source.smoothed_asset_proxy,
                    suspended_economic_flow_proxy: source.suspended_economic_flow_proxy,
                    suspended_asset_proxy: source.suspended_asset_proxy,
                    consecutive_dormant_days: source.consecutive_dormant_days,
                });
            }
            if sources
                .windows(2)
                .any(|pair| pair[0].source_market_id >= pair[1].source_market_id)
            {
                return Err(CompanyError::new(
                    "mobile operating ledger sources are not strictly sorted",
                ));
            }
            previous_company_id = Some(company_id.clone());
            if companies
                .insert(
                    company_id,
                    CompanyMobileOperatingStateV1 {
                        last_update_game_day: company.last_update_game_day,
                        sources,
                    },
                )
                .is_some()
            {
                return Err(CompanyError::new(
                    "mobile operating ledger contains duplicate companies",
                ));
            }
        }
        Ok(Self { companies })
    }
}

fn source_contribution_ppm(dormant_days: u64) -> u64 {
    if dormant_days <= MOBILE_DORMANT_GRACE_DAYS_V1 {
        return 1_000_000;
    }
    if dormant_days >= MOBILE_RETIREMENT_DAYS_V1 {
        return 0;
    }
    let decay_window = MOBILE_RETIREMENT_DAYS_V1 - MOBILE_DORMANT_GRACE_DAYS_V1;
    let remaining = MOBILE_RETIREMENT_DAYS_V1.saturating_sub(dormant_days);
    remaining
        .checked_mul(1_000_000)
        .and_then(|value| value.checked_div(decay_window))
        .unwrap_or(0)
}

fn weighted_source_proxy(raw_proxy: u64) -> u64 {
    scale_proxy(raw_proxy, MOBILE_ENTRY_WEIGHT_PPM_V1)
}

fn scale_proxy(value: u64, factor_ppm: u64) -> u64 {
    let scaled = i128::from(value).saturating_mul(i128::from(factor_ppm)) / PPM_DENOMINATOR;
    clamp_nonnegative_u64(scaled)
}

fn apply_smoothing_steps(current: &mut u64, target: u64, steps: usize) {
    for _ in 0..steps.min(32) {
        *current = smooth_step(*current, target);
    }
    if steps > 32 {
        // 跨多日追赶时仍保持确定性平滑，但不让一次读档循环吞掉无界 CPU。
        *current = smooth_step(*current, target);
    }
}

fn smooth_step(previous: u64, target: u64) -> u64 {
    if previous == target {
        return previous;
    }
    let difference = i128::from(target).saturating_sub(i128::from(previous));
    let absolute = i128::from(previous.abs_diff(target));
    let mut step = absolute
        .checked_mul(i128::from(MOBILE_SMOOTHING_ALPHA_PPM_V1))
        .map_or(i128::MAX, |value| value / PPM_DENOMINATOR);
    if step == 0 {
        step = 1;
    }
    if difference > 0 {
        previous
            .saturating_add(u64::try_from(step).unwrap_or(u64::MAX))
            .min(target)
    } else {
        previous
            .saturating_sub(u64::try_from(step).unwrap_or(u64::MAX))
            .max(target)
    }
}

fn clamp_nonnegative_u64(value: i128) -> u64 {
    u64::try_from(value.clamp(0, i128::from(MAX_JAVA_LONG_U64))).unwrap_or(0)
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, CompanyError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"_.:-".contains(&byte))
    {
        return Err(CompanyError::new(format!(
            "{label} must be a visible stable identifier"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, CompanyError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(CompanyError::new(format!(
            "{label} must be lowercase sha256"
        )));
    }
    Ok(value)
}

fn require_java_long(value: u64, label: &str) -> Result<(), CompanyError> {
    if value > MAX_JAVA_LONG_U64 {
        return Err(CompanyError::new(format!(
            "{label} exceeds signed Java long"
        )));
    }
    Ok(())
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CompanyError> {
    writer
        .text(value)
        .map_err(|error| CompanyError::new(error.to_string()))
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct MobileOperatingLedgerJson {
    schema_version: u32,
    policy_version: String,
    companies: Vec<MobileCompanyStateJson>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct MobileCompanyStateJson {
    company_id: String,
    last_update_game_day: u64,
    sources: Vec<MobileSourceStateJson>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct MobileSourceStateJson {
    source_market_id: String,
    source_fingerprint_hash: String,
    last_economic_flow_proxy: u64,
    last_asset_proxy: u64,
    smoothed_economic_flow_proxy: u64,
    smoothed_asset_proxy: u64,
    suspended_economic_flow_proxy: u64,
    suspended_asset_proxy: u64,
    consecutive_dormant_days: u64,
}

#[cfg(test)]
mod tests {
    use super::{
        mobile_income_cap_for_fixed, MobileOperatingLedgerV1, MobileOperatingObservationV1,
    };
    use crate::CompanyError;
    use std::collections::BTreeMap;

    fn observation(
        company_id: &str,
        market_id: &str,
        sector: &str,
        flow: u64,
        asset: u64,
    ) -> Result<MobileOperatingObservationV1, CompanyError> {
        MobileOperatingObservationV1::new(
            company_id.to_owned(),
            market_id.to_owned(),
            sector.to_owned(),
            "a".repeat(64),
            flow,
            asset,
        )
    }

    fn eligible(company_id: &str, sector: &str) -> BTreeMap<String, String> {
        BTreeMap::from([(company_id.to_owned(), sector.to_owned())])
    }

    #[test]
    fn unlisted_or_mismatched_company_observations_cannot_create_contribution(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let active = observation(
            "company-a",
            "market-mobile",
            "industry",
            1_000_000,
            2_000_000,
        )?;
        let ignored = MobileOperatingLedgerV1::empty().advance(
            1,
            &BTreeMap::new(),
            std::slice::from_ref(&active),
        )?;
        assert!(ignored.is_empty());

        let failure = MobileOperatingLedgerV1::empty().advance(
            1,
            &eligible("company-a", "resources"),
            &[active],
        );
        assert!(failure
            .err()
            .is_some_and(|failure| failure.message().contains("sector differs")));
        Ok(())
    }

    #[test]
    fn active_contribution_is_smoothed_and_capped_by_fixed_business(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger = MobileOperatingLedgerV1::empty().advance(
            1,
            &eligible("company-a", "industry"),
            &[observation(
                "company-a",
                "market-mobile",
                "industry",
                1_000_000,
                2_000_000,
            )?],
        )?;
        let (flow, asset) = ledger.applied_for("company-a", 10_000, 100_000);
        assert_eq!(3_500, flow);
        assert_eq!(35_000, asset);
        let (uncapped_flow, uncapped_asset) = ledger.applied_for("company-a", 1_000_000, 2_000_000);
        assert_eq!(31_250, uncapped_flow);
        assert_eq!(62_500, uncapped_asset);
        Ok(())
    }

    #[test]
    fn dormant_source_freezes_then_decays_and_retires_without_reset(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let company = eligible("company-a", "industry");
        let first = observation(
            "company-a",
            "market-mobile",
            "industry",
            1_000_000,
            2_000_000,
        )?;
        let mut ledger =
            MobileOperatingLedgerV1::empty().advance(1, &company, std::slice::from_ref(&first))?;
        let frozen_flow = ledger.applied_for("company-a", 10_000_000, 10_000_000).0;

        for day in 2..=6 {
            ledger = ledger.advance(day, &company, &[])?;
        }
        assert_eq!(
            frozen_flow,
            ledger.applied_for("company-a", 10_000_000, 10_000_000).0
        );

        ledger = ledger.advance(7, &company, &[])?;
        assert!(ledger.applied_for("company-a", 10_000_000, 10_000_000).0 < frozen_flow);

        let resumed = ledger.advance(8, &company, &[first])?;
        assert!(resumed.applied_for("company-a", 10_000_000, 10_000_000).0 > 0);

        let mut retiring = resumed;
        for day in 9..=140 {
            retiring = retiring.advance(day, &company, &[])?;
        }
        assert!(retiring.is_empty());
        Ok(())
    }

    #[test]
    fn persisted_ledger_round_trip_preserves_hash_and_canonical_order(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger = MobileOperatingLedgerV1::empty().advance(
            3,
            &eligible("company-a", "industry"),
            &[
                observation(
                    "company-a",
                    "market-mobile-a",
                    "industry",
                    900_000,
                    1_800_000,
                )?,
                observation("company-a", "market-mobile-b", "industry", 300_000, 600_000)?,
            ],
        )?;
        let encoded = ledger
            .encode_optional_value()?
            .ok_or("non-empty ledger must be retained")?;
        let decoded = MobileOperatingLedgerV1::decode_value(&encoded)?;
        assert_eq!(ledger, decoded);
        assert_eq!(ledger.state_hash()?, decoded.state_hash()?);

        let mut unsorted = encoded.clone();
        let companies = unsorted.get_mut("companies").ok_or("companies array")?;
        let company = companies.get_mut(0).ok_or("first company")?;
        let sources = company
            .get_mut("sources")
            .ok_or("sources array")?
            .as_array_mut()
            .ok_or("sources array")?;
        sources.reverse();
        assert!(MobileOperatingLedgerV1::decode_value(&unsorted).is_err());
        Ok(())
    }

    #[test]
    fn projection_cap_uses_same_versioned_ratio_and_rejects_non_positive_fixed() {
        assert_eq!(0, mobile_income_cap_for_fixed(-1));
        assert_eq!(0, mobile_income_cap_for_fixed(0));
        assert_eq!(350_000, mobile_income_cap_for_fixed(1_000_000));
    }
}
