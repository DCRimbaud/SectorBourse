//! 新战役钱包观测到期初余额 runtime 证据的确定性装配。
//!
//! 职责：冻结 opening claim，生成已应用意图、期初分录投影和组合 journal 规范文本。
//! 边界：只处理显式钱包事实，不读取游戏、StateStore、账户或持久化状态。

use crate::{
    encode_sector_bourse_journal, ApplicationError, OpeningBalanceClaimRequestV1,
    OpeningBalanceClaimStatusV1, OpeningBalanceClaimV1, OpeningBalanceIntentJournalSnapshotV1,
    OpeningBalanceIntentV1, SectorBourseJournalSnapshotV1, WalletSagaJournalSnapshotV1,
};
use sxb_types::Money;

const SOURCE_KIND: &str = "starsector-player-wallet";
const SOURCE_VERSION: &str = "starsector-wallet-v1";
const POLICY_VERSION: &str = "opening-balance-v1";

/// 期初 bootstrap 输入或装配结果不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum OpeningBalanceBootstrapErrorV1 {
    /// 输入金额、日期、标识、哈希或内部 journal 契约不合法。
    InvalidInput,
}

impl OpeningBalanceBootstrapErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        "SXB-OPENING-BALANCE-INPUT"
    }
}

/// 一次已观测游戏钱包的期初 bootstrap 原始事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceBootstrapFactV1 {
    /// 稳定战役 lineage。
    pub lineage_id: String,
    /// 稳定 opening basis。
    pub opening_basis_id: String,
    /// 交易账户身份。
    pub account_id: String,
    /// 钱包转换后的非负金额，单位 minor units。
    pub wallet_minor_units: i64,
    /// 钱包规范来源证据哈希。
    pub source_evidence_hash: String,
    /// 非负观测游戏日。
    pub game_day: i64,
}

/// 正金额期初 bootstrap 产生的账本交易摘要字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceBootstrapTransactionV1 {
    /// 稳定账本交易 ID。
    pub transaction_id: String,
    /// 所属交易账户。
    pub account_id: String,
    /// 幂等键。
    pub idempotency_key: String,
    /// 非负期初金额。
    pub amount_minor_units: i64,
    /// 稳定来源业务键。
    pub source_business_key: String,
}

/// 可供全新 runtime 装配的期初证据投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceBootstrapProjectionV1 {
    /// `POSTED` 或 `POSTED_ZERO`。
    pub status: OpeningBalanceClaimStatusV1,
    /// 正金额时的一条期初交易；零金额为空。
    pub transaction: Option<OpeningBalanceBootstrapTransactionV1>,
    /// 组合 journal 规范文本。
    pub journal_text: String,
}

/// 将观测钱包冻结为已接受的期初 claim、交易投影和组合 journal。
pub fn prepare_opening_balance_bootstrap(
    fact: &OpeningBalanceBootstrapFactV1,
) -> Result<OpeningBalanceBootstrapProjectionV1, OpeningBalanceBootstrapErrorV1> {
    if fact.wallet_minor_units < 0 || fact.game_day < 0 {
        return Err(OpeningBalanceBootstrapErrorV1::InvalidInput);
    }
    let game_day =
        u64::try_from(fact.game_day).map_err(|_| OpeningBalanceBootstrapErrorV1::InvalidInput)?;
    let request = OpeningBalanceClaimRequestV1::new(
        fact.lineage_id.clone(),
        fact.opening_basis_id.clone(),
        fact.account_id.clone(),
        Money::from_minor_units(fact.wallet_minor_units),
        SOURCE_KIND.to_owned(),
        SOURCE_VERSION.to_owned(),
        fact.source_evidence_hash.clone(),
        POLICY_VERSION.to_owned(),
        game_day,
    )
    .map_err(|_| OpeningBalanceBootstrapErrorV1::InvalidInput)?;
    let (claim, transaction) = if fact.wallet_minor_units == 0 {
        (
            OpeningBalanceClaimV1::posted_zero(request.clone())
                .map_err(|_| OpeningBalanceBootstrapErrorV1::InvalidInput)?,
            None,
        )
    } else {
        (
            OpeningBalanceClaimV1::posted(request.clone())
                .map_err(|_| OpeningBalanceBootstrapErrorV1::InvalidInput)?,
            Some(OpeningBalanceBootstrapTransactionV1 {
                transaction_id: request.transaction_id().to_owned(),
                account_id: request.account_id().to_owned(),
                idempotency_key: request.idempotency_key().to_owned(),
                amount_minor_units: fact.wallet_minor_units,
                source_business_key: request.source_business_key().to_owned(),
            }),
        )
    };
    let status = claim.status();
    let intent = OpeningBalanceIntentV1::prepared(request)
        .and_then(|prepared| prepared.applied(claim))
        .map_err(|_| OpeningBalanceBootstrapErrorV1::InvalidInput)?;
    let opening =
        OpeningBalanceIntentJournalSnapshotV1::new(fact.opening_basis_id.clone(), vec![intent])
            .map_err(map_application_error)?;
    let wallet = WalletSagaJournalSnapshotV1::new(Vec::new()).map_err(map_application_error)?;
    let journal =
        SectorBourseJournalSnapshotV1::new(opening, wallet).map_err(map_application_error)?;
    let journal_text = encode_sector_bourse_journal(&journal).map_err(map_application_error)?;
    Ok(OpeningBalanceBootstrapProjectionV1 {
        status,
        transaction,
        journal_text,
    })
}

fn map_application_error(_: ApplicationError) -> OpeningBalanceBootstrapErrorV1 {
    OpeningBalanceBootstrapErrorV1::InvalidInput
}

#[cfg(test)]
mod tests {
    use super::{
        prepare_opening_balance_bootstrap, OpeningBalanceBootstrapErrorV1,
        OpeningBalanceBootstrapFactV1,
    };
    use crate::OpeningBalanceClaimStatusV1;

    const JOURNAL_100: &str = "{\"schema\":\"sector_bourse.journal.v1\",\"opening_balance\":{\"schema\":\"sector_bourse.opening_intent_journal.v1\",\"opening_basis_id\":\"opening-basis-stage1b\",\"snapshot_hash\":\"1df6a6103ebdc6b323aea275cbd6b992051a564121e96454d0484cb51fa0934d\",\"intents\":[{\"intent_id\":\"opening-intent-fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65\",\"frozen_evidence_hash\":\"5b34732459e8e8fbaff7bd5110e536f88ce4fe3e3e0fd561a76620e4ea31cc9e\",\"intent_hash\":\"e51be5cc0afff8cc84fd3ed4eb17ab0b3499b35fbb62b28bf53bcc01f6a8f85e\",\"status\":\"APPLIED\",\"request\":{\"lineage_id\":\"campaign-lineage\",\"opening_basis_id\":\"opening-basis-stage1b\",\"account_id\":\"player\",\"amount_minor_units\":100000000,\"source_kind\":\"starsector-player-wallet\",\"source_version\":\"starsector-wallet-v1\",\"source_evidence_hash\":\"98493dde7551be2db2be579077b01236ba428d492c3171e6d28e5fdb41f954a0\",\"policy_version\":\"opening-balance-v1\",\"game_day\":100},\"claim\":{\"status\":\"POSTED\",\"ledger_transaction_id\":\"opening-fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65\"}}]},\"snapshot_hash\":\"12d4088b41171cef734983df54fb6648034ed53d74fe34f16dc7648febd3afaf\"}";
    const JOURNAL_ZERO: &str = "{\"schema\":\"sector_bourse.journal.v1\",\"opening_balance\":{\"schema\":\"sector_bourse.opening_intent_journal.v1\",\"opening_basis_id\":\"opening-basis-zero\",\"snapshot_hash\":\"562f08437f64b5abb8ff7013e1374d8d370e8a76c18d770349178bb731b5328f\",\"intents\":[{\"intent_id\":\"opening-intent-872c06872848146b94b4904db41f88a70dd728de19b0739db6ebabdf0f694eb9\",\"frozen_evidence_hash\":\"08d55a828d3416d0dabe0ada2ca0d34b5ec5563278fe33de03d9ebcd4ccc515c\",\"intent_hash\":\"1d2a72b5b300384b3c29662ddffa4056d39c8a8408c435e45ec0b706cb93fda2\",\"status\":\"APPLIED\",\"request\":{\"lineage_id\":\"campaign-lineage\",\"opening_basis_id\":\"opening-basis-zero\",\"account_id\":\"player\",\"amount_minor_units\":0,\"source_kind\":\"starsector-player-wallet\",\"source_version\":\"starsector-wallet-v1\",\"source_evidence_hash\":\"ea069a68d31f0eeec1b5b427fa98bb0c8f1593b71f70adb34f5b9a089aaa4608\",\"policy_version\":\"opening-balance-v1\",\"game_day\":100},\"claim\":{\"status\":\"POSTED_ZERO\",\"ledger_transaction_id\":null}}]},\"snapshot_hash\":\"8bd2a5bc6ead1d06773a1aaded48ef50e8ab1474d19bd67fba586efa5c02e0ea\"}";

    #[test]
    fn matches_java_positive_wallet_output() {
        let result = prepare_opening_balance_bootstrap(&fact(
            "opening-basis-stage1b",
            100_000_000,
            "98493dde7551be2db2be579077b01236ba428d492c3171e6d28e5fdb41f954a0",
        ))
        .expect("opening bootstrap");
        assert_eq!(OpeningBalanceClaimStatusV1::Posted, result.status);
        assert_eq!(JOURNAL_100, result.journal_text);
        let transaction = result.transaction.expect("transaction");
        assert_eq!(
            "opening-fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65",
            transaction.transaction_id
        );
        assert_eq!("player", transaction.account_id);
        assert_eq!(
            "opening-balance:fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65",
            transaction.idempotency_key
        );
        assert_eq!(100_000_000, transaction.amount_minor_units);
        assert_eq!(
            "sector_bourse.opening-balance/fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65",
            transaction.source_business_key
        );
    }

    #[test]
    fn zero_wallet_matches_java_zero_output_without_transaction() {
        let result = prepare_opening_balance_bootstrap(&fact(
            "opening-basis-zero",
            0,
            "ea069a68d31f0eeec1b5b427fa98bb0c8f1593b71f70adb34f5b9a089aaa4608",
        ))
        .expect("opening bootstrap");
        assert_eq!(OpeningBalanceClaimStatusV1::PostedZero, result.status);
        assert!(result.transaction.is_none());
        assert_eq!(JOURNAL_ZERO, result.journal_text);
    }

    #[test]
    fn negative_amount_or_day_fails_closed() {
        assert_eq!(
            Err(OpeningBalanceBootstrapErrorV1::InvalidInput),
            prepare_opening_balance_bootstrap(&fact("opening", -1, &"a".repeat(64)))
        );
        let mut fact = fact("opening", 1, &"a".repeat(64));
        fact.game_day = -1;
        assert_eq!(
            Err(OpeningBalanceBootstrapErrorV1::InvalidInput),
            prepare_opening_balance_bootstrap(&fact)
        );
    }

    fn fact(
        opening_basis_id: &str,
        wallet_minor_units: i64,
        source_evidence_hash: &str,
    ) -> OpeningBalanceBootstrapFactV1 {
        OpeningBalanceBootstrapFactV1 {
            lineage_id: "campaign-lineage".to_owned(),
            opening_basis_id: opening_basis_id.to_owned(),
            account_id: "player".to_owned(),
            wallet_minor_units,
            source_evidence_hash: source_evidence_hash.to_owned(),
            game_day: 100,
        }
    }
}
