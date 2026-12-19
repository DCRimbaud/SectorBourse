//! 阶段 3 现金成交的持仓批次证据与哈希绑定。
//!
//! 值记录账户、批次版本、成交前已提交批次、被消耗批次、成交后账面成本和标的身份，
//! 并要求成交前后数量、FIFO 消耗及金额守恒可通过构造校验。哈希覆盖精确规范字段。
//!
//! 本模块只保存不可变证据，不发布成交、不修改持仓 owner，也不访问账本或持久化。任何公式或
//! 排序变化必须由跨语言共享 fixture 和完整存档重放证明兼容。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_orders::PositionLotV1;
use sxb_types::Money;

use crate::contract_text::{require_identifier, require_sha256};
use crate::{ApplicationError, ApplicationErrorCode};

const DOMAIN: &str = "FILL_STAGE3_LOT_EVIDENCE_V1";

/// 不可变已提交批次证据用于一个阶段 3 现金成交。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillStagedCommitStage3EvidenceV1 {
    account_id: String,
    committed_lot_version: u64,
    committed_lot_payload_hash: String,
    committed_lots: Vec<PositionLotV1>,
    consumed_lots: Vec<PositionLotV1>,
    carrying_amount: Money,
    instrument_id: String,
    evidence_hash: String,
}

impl FillStagedCommitStage3EvidenceV1 {
    /// 创建一个不可变阶段 3 批次-证据值。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        committed_lot_version: u64,
        committed_lot_payload_hash: String,
        committed_lots: Vec<PositionLotV1>,
        consumed_lots: Vec<PositionLotV1>,
        carrying_amount: Money,
        instrument_id: String,
    ) -> Result<Self, ApplicationError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        if committed_lot_version > i64::MAX as u64 {
            return Err(failure(
                "committedLotVersion exceeds the signed 64-bit range",
            ));
        }
        let committed_lot_payload_hash =
            require_sha256(committed_lot_payload_hash, "committedLotPayloadHash")?;
        if carrying_amount.minor_units() < 0 {
            return Err(failure("carryingAmount must be non-negative"));
        }
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        let mut value = Self {
            account_id,
            committed_lot_version,
            committed_lot_payload_hash,
            committed_lots,
            consumed_lots,
            carrying_amount,
            instrument_id,
            evidence_hash: String::new(),
        };
        value.evidence_hash = value.compute_hash()?;
        Ok(value)
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回发布前已提交批次版本。
    #[must_use]
    pub const fn committed_lot_version(&self) -> u64 {
        self.committed_lot_version
    }

    /// 返回已提交批次载荷哈希。
    #[must_use]
    pub fn committed_lot_payload_hash(&self) -> &str {
        &self.committed_lot_payload_hash
    }

    /// 返回完整的发布前批次。
    #[must_use]
    pub fn committed_lots(&self) -> &[PositionLotV1] {
        &self.committed_lots
    }

    /// 返回已消耗 FIFO 批次。
    #[must_use]
    pub fn consumed_lots(&self) -> &[PositionLotV1] {
        &self.consumed_lots
    }

    /// 返回非负的持仓账面成本。
    #[must_use]
    pub const fn carrying_amount(&self) -> Money {
        self.carrying_amount
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回派生证据哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> &str {
        &self.evidence_hash
    }

    /// 返回总计数量表示由 已消耗批次。
    pub fn consumed_quantity(&self) -> Result<i64, ApplicationError> {
        self.consumed_lots.iter().try_fold(0_i64, |total, lot| {
            let quantity = i64::try_from(lot.signed_quantity())
                .map_err(|_| failure("consumed lot quantity exceeds signed 64-bit range"))?;
            total
                .checked_add(quantity)
                .ok_or_else(|| failure("consumed lot quantity overflow"))
        })
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(DOMAIN)
            .map_err(|value| failure(format!("canonical evidence encoding failed: {value}")))?;
        for value in [
            self.account_id.as_str(),
            &self.committed_lot_version.to_string(),
            self.committed_lot_payload_hash.as_str(),
            self.instrument_id.as_str(),
            &self.carrying_amount.minor_units().to_string(),
            &self.committed_lots.len().to_string(),
        ] {
            writer.text(value).map_err(incompatible_encoding)?;
        }
        for lot in &self.committed_lots {
            append_lot(&mut writer, lot)?;
        }
        writer
            .text(&self.consumed_lots.len().to_string())
            .map_err(incompatible_encoding)?;
        for lot in &self.consumed_lots {
            append_lot(&mut writer, lot)?;
        }
        Ok(writer.finish_hex())
    }
}

fn append_lot(writer: &mut CanonicalWriter, lot: &PositionLotV1) -> Result<(), ApplicationError> {
    for value in [
        lot.lot_id(),
        lot.instrument_id(),
        &lot.signed_quantity().to_string(),
        &lot.opened_tick().to_string(),
        &lot.cost_per_unit().minor_units().to_string(),
        lot.source_fill_id(),
    ] {
        writer.text(value).map_err(incompatible_encoding)?;
    }
    Ok(())
}

fn incompatible_encoding(value: sxb_canonical::CanonicalError) -> ApplicationError {
    failure(format!("canonical evidence encoding failed: {value}"))
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str =
        include_str!("../../../fixtures/market/fill-stage3-evidence-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn lot(
        lot_id: &str,
        quantity: u64,
        opened_tick: u64,
        cost: i64,
        source_fill_id: &str,
    ) -> Result<PositionLotV1, Box<dyn std::error::Error>> {
        Ok(PositionLotV1::new(
            lot_id.to_owned(),
            "equity:aaa".to_owned(),
            quantity,
            opened_tick,
            Money::from_minor_units(cost),
            source_fill_id.to_owned(),
        )?)
    }

    fn fixture_evidence() -> Result<FillStagedCommitStage3EvidenceV1, Box<dyn std::error::Error>> {
        let first = lot("lot-1", 5, 1, 100_000, "fill-1")?;
        let second = lot("lot-2", 3, 2, 110_000, "fill-2")?;
        Ok(FillStagedCommitStage3EvidenceV1::new(
            "acct-cash-1".to_owned(),
            1,
            "a".repeat(64),
            vec![first.clone(), second],
            vec![first],
            Money::from_minor_units(500_000),
            "equity:aaa".to_owned(),
        )?)
    }

    #[test]
    fn evidence_hash_and_consumed_quantity_match_java_fixture(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let evidence = fixture_evidence()?;
        assert_eq!(evidence.evidence_hash(), value("evidenceHash")?);
        assert_eq!(evidence.committed_lots().len(), 2);
        assert_eq!(evidence.consumed_lots().len(), 1);
        assert_eq!(evidence.consumed_quantity()?, 5);
        Ok(())
    }

    #[test]
    fn evidence_rejects_values_outside_java_long_ranges() -> Result<(), Box<dyn std::error::Error>>
    {
        let negative_carrying = FillStagedCommitStage3EvidenceV1::new(
            "acct-cash-1".to_owned(),
            1,
            "a".repeat(64),
            Vec::new(),
            Vec::new(),
            Money::from_minor_units(-1),
            "equity:aaa".to_owned(),
        )
        .map_err(|value| value.code());
        assert_eq!(negative_carrying, Err(ApplicationErrorCode::Fill));

        let oversized_version = FillStagedCommitStage3EvidenceV1::new(
            "acct-cash-1".to_owned(),
            i64::MAX as u64 + 1,
            "a".repeat(64),
            Vec::new(),
            Vec::new(),
            Money::from_minor_units(0),
            "equity:aaa".to_owned(),
        )
        .map_err(|value| value.code());
        assert_eq!(oversized_version, Err(ApplicationErrorCode::Fill));

        let invalid_hash = FillStagedCommitStage3EvidenceV1::new(
            "acct-cash-1".to_owned(),
            1,
            "A".repeat(64),
            Vec::new(),
            Vec::new(),
            Money::from_minor_units(0),
            "equity:aaa".to_owned(),
        )
        .map_err(|value| value.code());
        assert_eq!(invalid_hash, Err(ApplicationErrorCode::Fill));
        Ok(())
    }

    #[test]
    fn consumed_quantity_fails_closed_on_signed_long_overflow(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let maximum = i64::MAX as u64;
        let first = lot("lot-max-1", maximum, 1, 1, "fill-max-1")?;
        let second = lot("lot-max-2", maximum, 2, 1, "fill-max-2")?;
        let evidence = FillStagedCommitStage3EvidenceV1::new(
            "acct-cash-1".to_owned(),
            1,
            "a".repeat(64),
            vec![first.clone(), second.clone()],
            vec![first, second],
            Money::from_minor_units(0),
            "equity:aaa".to_owned(),
        )?;

        let failure = match evidence.consumed_quantity() {
            Ok(_) => return Err("consumed quantity overflow unexpectedly succeeded".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), ApplicationErrorCode::Fill);
        assert!(failure
            .diagnostic()
            .is_some_and(|value| value.contains("overflow")));
        Ok(())
    }
}
