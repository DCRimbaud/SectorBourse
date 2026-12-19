//! NPC 公司现金分红公告、权益登记和幂等 claim 合同。
//! 本模块只根据记录日持仓计算应收/应付金额，不读取实时市场、不生成账本分录，也不执行支付。
//! 多空方向使用不同权益类型，支付层必须通过 `DIVIDEND_RECEIVABLE`/`DIVIDEND_PAYABLE` 账户闭环。
//!
//! 最近修改：2026-12-08 14:00:00 +08:00

use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_types::{DomainError, Money};

const DIVIDEND_ACTION_DOMAIN: &str = "SXB_DIVIDEND_ACTION_V1";
const DIVIDEND_CLAIM_DOMAIN: &str = "SXB_DIVIDEND_CLAIM_V1";

/// 分红公告生命周期。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum DividendActionStatusV1 {
    /// 公告已发布，尚未到记录日。
    Announced,
    /// 记录日权益已经冻结。
    Recorded,
    /// 已到支付日并等待账本结算。
    Payable,
    /// 账本已经完成支付。
    Paid,
    /// 公告在记录日前撤销。
    Cancelled,
}

impl DividendActionStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Announced => "ANNOUNCED",
            Self::Recorded => "RECORDED",
            Self::Payable => "PAYABLE",
            Self::Paid => "PAID",
            Self::Cancelled => "CANCELLED",
        }
    }
}

/// 公司现金分红公告。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendActionV1 {
    action_id: String,
    company_id: String,
    instrument_id: String,
    announce_day: u64,
    record_day: u64,
    ex_day: u64,
    pay_day: u64,
    amount_per_share: Money,
    status: DividendActionStatusV1,
    action_hash: String,
}

impl DividendActionV1 {
    /// 创建一份已校验现金分红公告。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        action_id: String,
        company_id: String,
        instrument_id: String,
        announce_day: u64,
        record_day: u64,
        ex_day: u64,
        pay_day: u64,
        amount_per_share: Money,
    ) -> Result<Self, DividendError> {
        let action_id = require_identifier(action_id, "actionId", 128)?;
        let company_id = require_identifier(company_id, "companyId", 128)?;
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        require_java_long(announce_day, "announceDay")?;
        require_java_long(record_day, "recordDay")?;
        require_java_long(ex_day, "exDay")?;
        require_java_long(pay_day, "payDay")?;
        if announce_day > record_day || record_day >= ex_day || ex_day > pay_day {
            return Err(DividendError::new(
                "dividend action day ordering is invalid",
            ));
        }
        if amount_per_share.minor_units() <= 0 {
            return Err(DividendError::new(
                "dividend amountPerShare must be positive",
            ));
        }
        let mut action = Self {
            action_id,
            company_id,
            instrument_id,
            announce_day,
            record_day,
            ex_day,
            pay_day,
            amount_per_share,
            status: DividendActionStatusV1::Announced,
            action_hash: String::new(),
        };
        action.action_hash = action.compute_hash()?;
        Ok(action)
    }

    /// 返回公告身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回公司标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回公告日。
    #[must_use]
    pub const fn announce_day(&self) -> u64 {
        self.announce_day
    }

    /// 返回权益记录日。
    #[must_use]
    pub const fn record_day(&self) -> u64 {
        self.record_day
    }

    /// 返回除权日。
    #[must_use]
    pub const fn ex_day(&self) -> u64 {
        self.ex_day
    }

    /// 返回支付日。
    #[must_use]
    pub const fn pay_day(&self) -> u64 {
        self.pay_day
    }

    /// 返回每单位权益的现金金额。
    #[must_use]
    pub const fn amount_per_share(&self) -> Money {
        self.amount_per_share
    }

    /// 返回公告状态。
    #[must_use]
    pub const fn status(&self) -> DividendActionStatusV1 {
        self.status
    }

    /// 返回公告规范哈希。
    #[must_use]
    pub fn action_hash(&self) -> &str {
        &self.action_hash
    }

    /// 按公司目录身份映射重建公告并重新派生公告哈希。
    pub fn rekey_company_catalog(
        &self,
        company_ids: &BTreeMap<String, String>,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, DividendError> {
        let mut action = Self {
            action_id: self.action_id.clone(),
            company_id: require_company_catalog_mapping(
                company_ids,
                &self.company_id,
                "companyId",
            )?,
            instrument_id: require_company_catalog_mapping(
                instrument_ids,
                &self.instrument_id,
                "instrumentId",
            )?,
            announce_day: self.announce_day,
            record_day: self.record_day,
            ex_day: self.ex_day,
            pay_day: self.pay_day,
            amount_per_share: self.amount_per_share,
            status: self.status,
            action_hash: String::new(),
        };
        action.action_hash = action.compute_hash()?;
        Ok(action)
    }

    /// 在记录日冻结公告并返回新状态；重复调用保持幂等。
    pub fn mark_recorded(&mut self, game_day: u64) -> Result<(), DividendError> {
        if game_day != self.record_day {
            return Err(DividendError::new(
                "dividend recording requires the exact record day",
            ));
        }
        if self.status == DividendActionStatusV1::Announced {
            self.status = DividendActionStatusV1::Recorded;
        } else if self.status != DividendActionStatusV1::Recorded {
            return Err(DividendError::new(
                "dividend action is not recordable in its current state",
            ));
        }
        Ok(())
    }

    /// 在支付日把权益转为应付；重复调用保持幂等。
    pub fn mark_payable(&mut self, game_day: u64) -> Result<(), DividendError> {
        if game_day != self.pay_day {
            return Err(DividendError::new(
                "dividend payable requires the exact pay day",
            ));
        }
        if self.status == DividendActionStatusV1::Recorded {
            self.status = DividendActionStatusV1::Payable;
        } else if self.status != DividendActionStatusV1::Payable {
            return Err(DividendError::new(
                "dividend action is not payable in its current state",
            ));
        }
        Ok(())
    }

    /// 标记账本已经结算；重复调用保持幂等。
    pub fn mark_paid(&mut self) -> Result<(), DividendError> {
        if self.status == DividendActionStatusV1::Payable {
            self.status = DividendActionStatusV1::Paid;
        } else if self.status != DividendActionStatusV1::Paid {
            return Err(DividendError::new(
                "dividend action is not payable in its current state",
            ));
        }
        Ok(())
    }

    /// 在记录日之前取消公告；记录日后不能改写已冻结权益。
    pub fn cancel(&mut self, game_day: u64) -> Result<(), DividendError> {
        if self.status == DividendActionStatusV1::Cancelled {
            return Ok(());
        }
        if self.status != DividendActionStatusV1::Announced
            || game_day < self.announce_day
            || game_day >= self.record_day
        {
            return Err(DividendError::new(
                "dividend cancellation requires an announced action before record day",
            ));
        }
        self.status = DividendActionStatusV1::Cancelled;
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, DividendError> {
        let mut writer = CanonicalWriter::new(DIVIDEND_ACTION_DOMAIN).map_err(dividend_error)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_text(&mut writer, &self.company_id)?;
        hash_text(&mut writer, &self.instrument_id)?;
        hash_long(&mut writer, self.announce_day, "announceDay")?;
        hash_long(&mut writer, self.record_day, "recordDay")?;
        hash_long(&mut writer, self.ex_day, "exDay")?;
        hash_long(&mut writer, self.pay_day, "payDay")?;
        writer
            .signed_long(
                "amountPerShareMinorUnits",
                self.amount_per_share.minor_units(),
            )
            .map_err(dividend_error)?;
        Ok(writer.finish_hex())
    }
}

/// 权益方向。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum DividendEntitlementDirectionV1 {
    /// 多头应收现金。
    Receivable,
    /// 空头应付现金。
    Payable,
}

impl DividendEntitlementDirectionV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Receivable => "RECEIVABLE",
            Self::Payable => "PAYABLE",
        }
    }
}

/// 记录日冻结的账户权益 claim。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendClaimV1 {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    quantity_units: i64,
    direction: DividendEntitlementDirectionV1,
    amount: Money,
    record_day: u64,
    claim_hash: String,
}

impl DividendClaimV1 {
    /// 返回 claim 身份。
    #[must_use]
    pub fn claim_id(&self) -> &str {
        &self.claim_id
    }

    /// 返回公告身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回记录日持仓绝对值。
    #[must_use]
    pub const fn quantity_units(&self) -> i64 {
        self.quantity_units
    }

    /// 返回权益方向。
    #[must_use]
    pub const fn direction(&self) -> DividendEntitlementDirectionV1 {
        self.direction
    }

    /// 返回应收或应付金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 返回记录日。
    #[must_use]
    pub const fn record_day(&self) -> u64 {
        self.record_day
    }

    /// 返回 claim 规范哈希。
    #[must_use]
    pub fn claim_hash(&self) -> &str {
        &self.claim_hash
    }
}

/// 权益登记结果。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum DividendClaimStatusV1 {
    /// 首次登记。
    Applied,
    /// 同身份和同载荷重放。
    Replayed,
}

impl DividendClaimStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
        }
    }
}

/// 带公告和 claim 索引的离线分红注册表。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendRegistryV1 {
    actions: BTreeMap<String, DividendActionV1>,
    claims: BTreeMap<String, DividendClaimV1>,
}

impl DividendRegistryV1 {
    /// 创建空注册表。
    #[must_use]
    pub fn empty() -> Self {
        Self {
            actions: BTreeMap::new(),
            claims: BTreeMap::new(),
        }
    }

    /// 添加公告；同身份同载荷幂等，冲突拒绝。
    pub fn announce(&mut self, action: DividendActionV1) -> Result<(), DividendError> {
        let action_id = action.action_id().to_owned();
        match self.actions.get(&action_id) {
            Some(existing) if existing == &action => Ok(()),
            Some(_) => Err(DividendError::new(
                "dividend action identity conflicts with an existing action",
            )),
            None => {
                self.actions.insert(action_id, action);
                Ok(())
            }
        }
    }

    /// 返回公告。
    #[must_use]
    pub fn action(&self, action_id: &str) -> Option<&DividendActionV1> {
        self.actions.get(action_id)
    }

    /// 返回 claim。
    #[must_use]
    pub fn claim(&self, claim_id: &str) -> Option<&DividendClaimV1> {
        self.claims.get(claim_id)
    }

    /// 返回所有 claim。
    #[must_use]
    pub const fn claims(&self) -> &BTreeMap<String, DividendClaimV1> {
        &self.claims
    }

    /// 返回所有公告。
    #[must_use]
    pub const fn actions(&self) -> &BTreeMap<String, DividendActionV1> {
        &self.actions
    }

    pub(crate) fn rekey_company_catalog(
        &self,
        company_ids: &BTreeMap<String, String>,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<(Self, BTreeMap<String, String>), DividendError> {
        let mut actions = BTreeMap::new();
        for (action_id, action) in &self.actions {
            if action_id != action.action_id() {
                return Err(DividendError::new(
                    "dividend action map key differs from action identity",
                ));
            }
            actions.insert(
                action_id.clone(),
                action.rekey_company_catalog(company_ids, instrument_ids)?,
            );
        }

        let mut claims = BTreeMap::new();
        let mut claim_ids = BTreeMap::new();
        for (claim_id, claim) in &self.claims {
            let action = actions.get(claim.action_id()).ok_or_else(|| {
                DividendError::new("dividend claim references an unknown migrated action")
            })?;
            let mapped_instrument_id = require_company_catalog_mapping(
                instrument_ids,
                &claim.instrument_id,
                "instrumentId",
            )?;
            if mapped_instrument_id != action.instrument_id {
                return Err(DividendError::new(
                    "dividend claim instrument differs from its migrated action",
                ));
            }
            let new_claim_id =
                stable_claim_id(claim.action_id(), claim.account_id(), &mapped_instrument_id)?;
            let mut mapped = DividendClaimV1 {
                claim_id: new_claim_id.clone(),
                action_id: claim.action_id.clone(),
                account_id: claim.account_id.clone(),
                instrument_id: mapped_instrument_id,
                quantity_units: claim.quantity_units,
                direction: claim.direction,
                amount: claim.amount,
                record_day: claim.record_day,
                claim_hash: String::new(),
            };
            mapped.claim_hash = mapped.compute_hash()?;
            if claim_ids
                .insert(claim_id.clone(), new_claim_id.clone())
                .is_some()
            {
                return Err(DividendError::new(
                    "dividend claim identity is duplicated during company migration",
                ));
            }
            if claims.insert(new_claim_id, mapped).is_some() {
                return Err(DividendError::new(
                    "migrated dividend claims collide on claim identity",
                ));
            }
        }
        Ok((Self { actions, claims }, claim_ids))
    }

    pub(crate) fn action_mut(&mut self, action_id: &str) -> Option<&mut DividendActionV1> {
        self.actions.get_mut(action_id)
    }

    /// 在记录日按有符号持仓登记应收或应付 claim。
    ///
    /// `signed_units > 0` 为多头应收，`< 0` 为空头应付，0 不生成 claim。claim 身份由
    /// `actionId + accountId + instrumentId` 派生，重复登记必须载荷完全一致。
    pub fn record_claim(
        &mut self,
        action_id: &str,
        account_id: &str,
        instrument_id: &str,
        signed_units: i64,
        game_day: u64,
    ) -> Result<Option<(DividendClaimV1, DividendClaimStatusV1)>, DividendError> {
        let action = self
            .actions
            .get_mut(action_id)
            .ok_or_else(|| DividendError::new("dividend claim references an unknown action"))?;
        if action.instrument_id != instrument_id {
            return Err(DividendError::new(
                "dividend claim instrument differs from action",
            ));
        }
        action.mark_recorded(game_day)?;
        if signed_units == 0 {
            return Ok(None);
        }
        let quantity_units = signed_units
            .checked_abs()
            .ok_or_else(|| DividendError::new("dividend signed units overflow"))?;
        let direction = if signed_units > 0 {
            DividendEntitlementDirectionV1::Receivable
        } else {
            DividendEntitlementDirectionV1::Payable
        };
        let amount = dividend_amount(action.amount_per_share, quantity_units)?;
        let claim_id = stable_claim_id(action_id, account_id, instrument_id)?;
        let mut claim = DividendClaimV1 {
            claim_id: claim_id.clone(),
            action_id: action_id.to_owned(),
            account_id: account_id.to_owned(),
            instrument_id: instrument_id.to_owned(),
            quantity_units,
            direction,
            amount,
            record_day: game_day,
            claim_hash: String::new(),
        };
        claim.claim_hash = claim.compute_hash()?;
        match self.claims.get(&claim_id) {
            Some(existing) if existing == &claim => {
                Ok(Some((claim, DividendClaimStatusV1::Replayed)))
            }
            Some(_) => Err(DividendError::new(
                "dividend claim identity conflicts with an existing claim",
            )),
            None => {
                self.claims.insert(claim_id, claim.clone());
                Ok(Some((claim, DividendClaimStatusV1::Applied)))
            }
        }
    }
}

impl DividendClaimV1 {
    fn compute_hash(&self) -> Result<String, DividendError> {
        let mut writer = CanonicalWriter::new(DIVIDEND_CLAIM_DOMAIN).map_err(dividend_error)?;
        hash_text(&mut writer, &self.claim_id)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_text(&mut writer, &self.account_id)?;
        hash_text(&mut writer, &self.instrument_id)?;
        writer
            .signed_long("quantityUnits", self.quantity_units)
            .map_err(dividend_error)?;
        hash_text(&mut writer, self.direction.persisted_name())?;
        writer
            .signed_long("amountMinorUnits", self.amount.minor_units())
            .map_err(dividend_error)?;
        hash_long(&mut writer, self.record_day, "recordDay")?;
        Ok(writer.finish_hex())
    }
}

fn dividend_amount(amount_per_share: Money, quantity_units: i64) -> Result<Money, DividendError> {
    let amount = i128::from(amount_per_share.minor_units())
        .checked_mul(i128::from(quantity_units))
        .ok_or_else(|| DividendError::new("dividend amount overflow"))?;
    let amount = i64::try_from(amount)
        .map_err(|_| DividendError::new("dividend amount exceeds Java long"))?;
    Ok(Money::from_minor_units(amount))
}

fn stable_claim_id(
    action_id: &str,
    account_id: &str,
    instrument_id: &str,
) -> Result<String, DividendError> {
    let mut writer = CanonicalWriter::new(DIVIDEND_CLAIM_DOMAIN).map_err(dividend_error)?;
    hash_text(&mut writer, action_id)?;
    hash_text(&mut writer, account_id)?;
    hash_text(&mut writer, instrument_id)?;
    Ok(format!("dividend-claim-{}", &writer.finish_hex()[..32]))
}

fn require_identifier(
    value: String,
    label: &'static str,
    maximum: usize,
) -> Result<String, DividendError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(DividendError::new(format!(
            "{label} must be bounded visible ASCII without spaces"
        )));
    }
    Ok(value)
}

fn require_company_catalog_mapping(
    mappings: &BTreeMap<String, String>,
    legacy: &str,
    field: &str,
) -> Result<String, DividendError> {
    let target = mappings.get(legacy).cloned().ok_or_else(|| {
        DividendError::new(format!(
            "missing company catalog migration mapping for dividend {field}"
        ))
    })?;
    if let Some(next) = mappings.get(&target) {
        if next != &target {
            return Err(DividendError::new(format!(
                "company catalog migration contains a chained dividend {field} mapping"
            )));
        }
    }
    Ok(target)
}

fn require_java_long(value: u64, label: &'static str) -> Result<(), DividendError> {
    if value > 9_223_372_036_854_775_807 {
        return Err(DividendError::new(format!("{label} exceeds Java long")));
    }
    Ok(())
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), DividendError> {
    writer.text(value).map_err(dividend_error)
}

fn hash_long(
    writer: &mut CanonicalWriter,
    value: u64,
    label: &'static str,
) -> Result<(), DividendError> {
    writer
        .signed_long(
            label,
            i64::try_from(value).map_err(|_| DividendError::new("day exceeds Java long"))?,
        )
        .map_err(dividend_error)
}

fn dividend_error(error: sxb_canonical::CanonicalError) -> DividendError {
    DividendError::new(format!("dividend canonical encoding failed: {error}"))
}

/// 分红领域稳定失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendError {
    diagnostic: String,
}

impl DividendError {
    fn new(diagnostic: impl Into<String>) -> Self {
        Self {
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl std::fmt::Display for DividendError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for DividendError {}

impl From<DomainError> for DividendError {
    fn from(error: DomainError) -> Self {
        Self::new(error.to_string())
    }
}
