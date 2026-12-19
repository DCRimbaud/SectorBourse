//! 期初余额意向账本的值模型、生命周期和严格规范 JSON 编解码器。
//!
//! 每个请求先形成确定性的 PREPARED 意图，只有匹配的领取结果才能推进为 APPLIED，显式放弃进入
//! ABANDONED。快照按稳定身份排序并绑定冻结规范哈希，解码拒绝未知、缺失、重复、非规范或
//! 生命周期不一致的数据。
//!
//! 本模块不读取游戏钱包、不提交账本分录、不写 StateStore，也不执行自动恢复。持久化必须先把
//! 意图落稳，之后才允许授权账本变更。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use crate::{ApplicationError, ApplicationErrorCode};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use sxb_canonical::CanonicalWriter;
use sxb_types::Money;

/// Persistent 结果的显式 opening-balance 声明。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OpeningBalanceClaimStatusV1 {
    /// 正期初余额已经提交。
    Posted,
    /// 零期初金额必需无 账本分录。
    PostedZero,
}

impl OpeningBalanceClaimStatusV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Posted => "POSTED",
            Self::PostedZero => "POSTED_ZERO",
        }
    }
}

/// 持久生命周期状态的一个 opening-balance 意图。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OpeningBalanceIntentStatusV1 {
    /// 精确请求是持久且无账本 work 曾 authorized。
    Prepared,
    /// matching 声明曾 posted。
    Applied,
    /// 请求曾 explicitly abandoned。
    Abandoned,
}

impl OpeningBalanceIntentStatusV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Prepared => "PREPARED",
            Self::Applied => "APPLIED",
            Self::Abandoned => "ABANDONED",
        }
    }
}

/// 不可变请求用于一个显式 opening-balance 声明。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceClaimRequestV1 {
    lineage_id: String,
    opening_basis_id: String,
    account_id: String,
    amount: Money,
    source_kind: String,
    source_version: String,
    source_evidence_hash: String,
    policy_version: String,
    game_day: u64,
    claim_key: String,
    payload_hash: String,
    transaction_id: String,
    idempotency_key: String,
    source_business_key: String,
}

impl OpeningBalanceClaimRequestV1 {
    /// 创建一个已校验期初请求且 全部确定性身份。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        lineage_id: String,
        opening_basis_id: String,
        account_id: String,
        amount: Money,
        source_kind: String,
        source_version: String,
        source_evidence_hash: String,
        policy_version: String,
        game_day: u64,
    ) -> Result<Self, ApplicationError> {
        let lineage_id = require_identifier(lineage_id, "lineageId", 128)?;
        let opening_basis_id = require_identifier(opening_basis_id, "openingBasisId", 128)?;
        let account_id = require_identifier(account_id, "accountId", 64)?;
        if amount.is_negative() {
            return Err(failure("amount must be non-negative"));
        }
        let source_kind = require_identifier(source_kind, "sourceKind", 128)?;
        let source_version = require_identifier(source_version, "sourceVersion", 64)?;
        let source_evidence_hash = require_sha256(source_evidence_hash, "sourceEvidenceHash")?;
        let policy_version = require_identifier(policy_version, "policyVersion", 64)?;
        if game_day > i64::MAX as u64 {
            return Err(failure("gameDay exceeds signed 64-bit range"));
        }
        let claim_key = claim_key(&lineage_id, &opening_basis_id, &account_id)?;
        let mut request = Self {
            lineage_id,
            opening_basis_id,
            account_id,
            amount,
            source_kind,
            source_version,
            source_evidence_hash,
            policy_version,
            game_day,
            claim_key: claim_key.clone(),
            payload_hash: String::new(),
            transaction_id: format!("opening-{claim_key}"),
            idempotency_key: format!("opening-balance:{claim_key}"),
            source_business_key: format!("sector_bourse.opening-balance/{claim_key}"),
        };
        request.payload_hash = request.compute_payload_hash()?;
        Ok(request)
    }

    /// 返回稳定 lineage 身份。
    #[must_use]
    pub fn lineage_id(&self) -> &str {
        &self.lineage_id
    }
    /// 返回期初基准身份。
    #[must_use]
    pub fn opening_basis_id(&self) -> &str {
        &self.opening_basis_id
    }
    /// 返回交易账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }
    /// 返回非负金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }
    /// 返回来源种类。
    #[must_use]
    pub fn source_kind(&self) -> &str {
        &self.source_kind
    }
    /// 返回来源版本。
    #[must_use]
    pub fn source_version(&self) -> &str {
        &self.source_version
    }
    /// 返回来源证据哈希。
    #[must_use]
    pub fn source_evidence_hash(&self) -> &str {
        &self.source_evidence_hash
    }
    /// 返回期初策略版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }
    /// 返回证据游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }
    /// 返回确定性声明键。
    #[must_use]
    pub fn claim_key(&self) -> &str {
        &self.claim_key
    }
    /// 返回规范载荷哈希。
    #[must_use]
    pub fn payload_hash(&self) -> &str {
        &self.payload_hash
    }
    /// 返回确定性账本交易 id。
    #[must_use]
    pub fn transaction_id(&self) -> &str {
        &self.transaction_id
    }
    /// 返回确定性账本幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }
    /// 返回确定性账本来源业务键。
    #[must_use]
    pub fn source_business_key(&self) -> &str {
        &self.source_business_key
    }

    fn compute_payload_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = writer("SXB_OPENING_BALANCE_PAYLOAD_V1")?;
        for value in [
            self.lineage_id.as_str(),
            self.opening_basis_id.as_str(),
            self.account_id.as_str(),
            &self.amount.minor_units().to_string(),
            self.source_kind.as_str(),
            self.source_version.as_str(),
            self.source_evidence_hash.as_str(),
            self.policy_version.as_str(),
            &self.game_day.to_string(),
        ] {
            text(&mut writer, value)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 不可变 posted 投影的一个 opening-balance 请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceClaimV1 {
    request: OpeningBalanceClaimRequestV1,
    status: OpeningBalanceClaimStatusV1,
    ledger_transaction_id: Option<String>,
    claim_hash: String,
}

impl OpeningBalanceClaimV1 {
    /// 创建正 POSTED 声明。
    pub fn posted(request: OpeningBalanceClaimRequestV1) -> Result<Self, ApplicationError> {
        if request.amount.minor_units() <= 0 {
            return Err(failure("POSTED requires a positive opening amount"));
        }
        let transaction_id = Some(request.transaction_id.clone());
        Self::new(request, OpeningBalanceClaimStatusV1::Posted, transaction_id)
    }

    /// 创建零 POSTED_ZERO 声明不包含账本 id。
    pub fn posted_zero(request: OpeningBalanceClaimRequestV1) -> Result<Self, ApplicationError> {
        if request.amount.minor_units() != 0 {
            return Err(failure("POSTED_ZERO requires a zero opening amount"));
        }
        Self::new(request, OpeningBalanceClaimStatusV1::PostedZero, None)
    }

    fn new(
        request: OpeningBalanceClaimRequestV1,
        status: OpeningBalanceClaimStatusV1,
        ledger_transaction_id: Option<String>,
    ) -> Result<Self, ApplicationError> {
        if status == OpeningBalanceClaimStatusV1::Posted && ledger_transaction_id.is_none() {
            return Err(failure("POSTED claim requires a ledger transaction id"));
        }
        if status == OpeningBalanceClaimStatusV1::PostedZero && ledger_transaction_id.is_some() {
            return Err(failure(
                "POSTED_ZERO claim must not carry a ledger transaction id",
            ));
        }
        let mut claim = Self {
            request,
            status,
            ledger_transaction_id,
            claim_hash: String::new(),
        };
        claim.claim_hash = claim.compute_hash()?;
        Ok(claim)
    }

    /// 返回保留请求。
    #[must_use]
    pub const fn request(&self) -> &OpeningBalanceClaimRequestV1 {
        &self.request
    }
    /// 返回声明状态。
    #[must_use]
    pub const fn status(&self) -> OpeningBalanceClaimStatusV1 {
        self.status
    }
    /// 返回可选账本交易 id。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> Option<&str> {
        self.ledger_transaction_id.as_deref()
    }
    /// 返回规范声明哈希。
    #[must_use]
    pub fn claim_hash(&self) -> &str {
        &self.claim_hash
    }
    /// 判断声明是否属于同一请求。
    #[must_use]
    pub fn matches(&self, request: &OpeningBalanceClaimRequestV1) -> bool {
        self.request == *request
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = writer("SXB_OPENING_BALANCE_CLAIM_V1")?;
        text(&mut writer, &self.request.claim_key)?;
        text(&mut writer, &self.request.payload_hash)?;
        text(&mut writer, self.status.persisted_name())?;
        match &self.ledger_transaction_id {
            Some(value) => {
                text(&mut writer, "ledger")?;
                text(&mut writer, value)?;
            }
            None => text(&mut writer, "no-ledger")?,
        }
        Ok(writer.finish_hex())
    }
}

/// 不可变持久 opening-balance 意图。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceIntentV1 {
    request: OpeningBalanceClaimRequestV1,
    status: OpeningBalanceIntentStatusV1,
    claim: Option<OpeningBalanceClaimV1>,
    intent_id: String,
    frozen_evidence_hash: String,
    intent_hash: String,
}

impl OpeningBalanceIntentV1 {
    /// 创建 PREPARED 意图。
    pub fn prepared(request: OpeningBalanceClaimRequestV1) -> Result<Self, ApplicationError> {
        Self::new(request, OpeningBalanceIntentStatusV1::Prepared, None)
    }

    /// Reconstructs 且校验一个意图从持久字段。
    fn new(
        request: OpeningBalanceClaimRequestV1,
        status: OpeningBalanceIntentStatusV1,
        claim: Option<OpeningBalanceClaimV1>,
    ) -> Result<Self, ApplicationError> {
        if status == OpeningBalanceIntentStatusV1::Applied && claim.is_none() {
            return Err(failure("APPLIED intent requires a posted claim"));
        }
        if status != OpeningBalanceIntentStatusV1::Applied && claim.is_some() {
            return Err(failure("Only APPLIED intent may carry a posted claim"));
        }
        if claim.as_ref().is_some_and(|value| !value.matches(&request)) {
            return Err(failure("Applied claim must match the frozen request"));
        }
        let intent_id = format!("opening-intent-{}", request.claim_key);
        let mut intent = Self {
            request,
            status,
            claim,
            intent_id,
            frozen_evidence_hash: String::new(),
            intent_hash: String::new(),
        };
        intent.frozen_evidence_hash = intent.compute_frozen_hash()?;
        intent.intent_hash = intent.compute_intent_hash()?;
        Ok(intent)
    }

    /// 返回冻结请求。
    #[must_use]
    pub const fn request(&self) -> &OpeningBalanceClaimRequestV1 {
        &self.request
    }
    /// 返回生命周期状态。
    #[must_use]
    pub const fn status(&self) -> OpeningBalanceIntentStatusV1 {
        self.status
    }
    /// 返回可选 posted 声明。
    #[must_use]
    pub const fn claim(&self) -> Option<&OpeningBalanceClaimV1> {
        self.claim.as_ref()
    }
    /// 返回确定性意图 id。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }
    /// 返回冻结证据哈希。
    #[must_use]
    pub fn frozen_evidence_hash(&self) -> &str {
        &self.frozen_evidence_hash
    }
    /// 返回生命周期意图哈希。
    #[must_use]
    pub fn intent_hash(&self) -> &str {
        &self.intent_hash
    }
    /// 推进 PREPARED 到 APPLIED。
    pub fn applied(self, claim: OpeningBalanceClaimV1) -> Result<Self, ApplicationError> {
        if self.status != OpeningBalanceIntentStatusV1::Prepared {
            return Err(failure("Only PREPARED intents may transition to APPLIED"));
        }
        Self::new(
            self.request,
            OpeningBalanceIntentStatusV1::Applied,
            Some(claim),
        )
    }
    /// 推进 PREPARED 到 ABANDONED。
    pub fn abandoned(self) -> Result<Self, ApplicationError> {
        if self.status != OpeningBalanceIntentStatusV1::Prepared {
            return Err(failure("Only PREPARED intents may transition to ABANDONED"));
        }
        Self::new(self.request, OpeningBalanceIntentStatusV1::Abandoned, None)
    }

    fn compute_frozen_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = writer("SXB_OPENING_BALANCE_FROZEN_EVIDENCE_V1")?;
        for value in [
            self.request.claim_key.as_str(),
            self.request.payload_hash.as_str(),
            self.request.transaction_id.as_str(),
            self.request.idempotency_key.as_str(),
            self.request.source_business_key.as_str(),
        ] {
            text(&mut writer, value)?;
        }
        Ok(writer.finish_hex())
    }

    fn compute_intent_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = writer("SXB_OPENING_BALANCE_INTENT_V1")?;
        text(&mut writer, &self.intent_id)?;
        text(&mut writer, &self.frozen_evidence_hash)?;
        text(&mut writer, self.status.persisted_name())?;
        match &self.claim {
            Some(claim) => text(&mut writer, &claim.claim_hash)?,
            None => text(&mut writer, "no-claim")?,
        }
        Ok(writer.finish_hex())
    }
}

/// 不可变且确定排序的期初余额账本快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpeningBalanceIntentJournalSnapshotV1 {
    opening_basis_id: String,
    intents: Vec<OpeningBalanceIntentV1>,
    snapshot_hash: String,
}

impl OpeningBalanceIntentJournalSnapshotV1 {
    /// 创建一个已校验 journal 快照且排序 intents 由意图 id。
    pub fn new(
        opening_basis_id: String,
        mut intents: Vec<OpeningBalanceIntentV1>,
    ) -> Result<Self, ApplicationError> {
        let opening_basis_id = require_identifier(opening_basis_id, "openingBasisId", 128)?;
        let mut ids = BTreeSet::new();
        for intent in &intents {
            if intent.request.opening_basis_id != opening_basis_id {
                return Err(failure("intent uses another opening basis"));
            }
            if !ids.insert(intent.intent_id.clone()) {
                return Err(failure("duplicate opening intent identity"));
            }
        }
        intents.sort_by(|left, right| left.intent_id.cmp(&right.intent_id));
        let mut snapshot = Self {
            opening_basis_id,
            intents,
            snapshot_hash: String::new(),
        };
        snapshot.snapshot_hash = snapshot.compute_hash()?;
        Ok(snapshot)
    }

    /// 返回期初基准身份。
    #[must_use]
    pub fn opening_basis_id(&self) -> &str {
        &self.opening_basis_id
    }
    /// 按规范顺序返回意向。
    #[must_use]
    pub fn intents(&self) -> &[OpeningBalanceIntentV1] {
        &self.intents
    }
    /// 返回快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = writer("SXB_OPENING_BALANCE_INTENT_JOURNAL_V1")?;
        text(&mut writer, &self.opening_basis_id)?;
        text(&mut writer, &self.intents.len().to_string())?;
        for intent in &self.intents {
            text(&mut writer, &intent.intent_hash)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 编码一个精确规范期初 journal。
pub fn encode_opening_journal(
    snapshot: &OpeningBalanceIntentJournalSnapshotV1,
) -> Result<String, ApplicationError> {
    serde_json::to_string(&OpeningJournalDto::from(snapshot))
        .map_err(|error| failure(format!("opening journal JSON encoding failed: {error}")))
}

/// 解码且验证一个精确规范期初 journal。
pub fn decode_opening_journal(
    source: &str,
) -> Result<OpeningBalanceIntentJournalSnapshotV1, ApplicationError> {
    let document: OpeningJournalDto = serde_json::from_str(source)
        .map_err(|error| failure(format!("opening journal JSON decoding failed: {error}")))?;
    if document.schema != "sector_bourse.opening_intent_journal.v1" {
        return Err(failure("opening journal schema mismatch"));
    }
    let intents = document
        .intents
        .iter()
        .map(intent_from_dto)
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = OpeningBalanceIntentJournalSnapshotV1::new(document.opening_basis_id, intents)?;
    if snapshot.snapshot_hash != document.snapshot_hash
        || encode_opening_journal(&snapshot)? != source
    {
        return Err(failure(
            "opening journal snapshot hash or canonical JSON mismatch",
        ));
    }
    Ok(snapshot)
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct OpeningJournalDto {
    schema: String,
    opening_basis_id: String,
    snapshot_hash: String,
    intents: Vec<OpeningIntentDto>,
}

impl From<&OpeningBalanceIntentJournalSnapshotV1> for OpeningJournalDto {
    fn from(value: &OpeningBalanceIntentJournalSnapshotV1) -> Self {
        Self {
            schema: "sector_bourse.opening_intent_journal.v1".to_owned(),
            opening_basis_id: value.opening_basis_id.clone(),
            snapshot_hash: value.snapshot_hash.clone(),
            intents: value.intents.iter().map(OpeningIntentDto::from).collect(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct OpeningIntentDto {
    intent_id: String,
    frozen_evidence_hash: String,
    intent_hash: String,
    status: String,
    request: OpeningRequestDto,
    claim: Option<OpeningClaimDto>,
}

impl From<&OpeningBalanceIntentV1> for OpeningIntentDto {
    fn from(value: &OpeningBalanceIntentV1) -> Self {
        Self {
            intent_id: value.intent_id.clone(),
            frozen_evidence_hash: value.frozen_evidence_hash.clone(),
            intent_hash: value.intent_hash.clone(),
            status: value.status.persisted_name().to_owned(),
            request: OpeningRequestDto::from(&value.request),
            claim: value.claim.as_ref().map(OpeningClaimDto::from),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct OpeningRequestDto {
    lineage_id: String,
    opening_basis_id: String,
    account_id: String,
    amount_minor_units: i64,
    source_kind: String,
    source_version: String,
    source_evidence_hash: String,
    policy_version: String,
    game_day: u64,
}

impl From<&OpeningBalanceClaimRequestV1> for OpeningRequestDto {
    fn from(value: &OpeningBalanceClaimRequestV1) -> Self {
        Self {
            lineage_id: value.lineage_id.clone(),
            opening_basis_id: value.opening_basis_id.clone(),
            account_id: value.account_id.clone(),
            amount_minor_units: value.amount.minor_units(),
            source_kind: value.source_kind.clone(),
            source_version: value.source_version.clone(),
            source_evidence_hash: value.source_evidence_hash.clone(),
            policy_version: value.policy_version.clone(),
            game_day: value.game_day,
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct OpeningClaimDto {
    status: String,
    ledger_transaction_id: Option<String>,
}

impl From<&OpeningBalanceClaimV1> for OpeningClaimDto {
    fn from(value: &OpeningBalanceClaimV1) -> Self {
        Self {
            status: value.status.persisted_name().to_owned(),
            ledger_transaction_id: value.ledger_transaction_id.clone(),
        }
    }
}

fn intent_from_dto(value: &OpeningIntentDto) -> Result<OpeningBalanceIntentV1, ApplicationError> {
    let request = request_from_dto(&value.request)?;
    let status = match value.status.as_str() {
        "PREPARED" => OpeningBalanceIntentStatusV1::Prepared,
        "APPLIED" => OpeningBalanceIntentStatusV1::Applied,
        "ABANDONED" => OpeningBalanceIntentStatusV1::Abandoned,
        _ => return Err(failure("opening intent status is invalid")),
    };
    let claim = value
        .claim
        .as_ref()
        .map(|claim| claim_from_dto(claim, request.clone()))
        .transpose()?;
    let intent = OpeningBalanceIntentV1::new(request, status, claim)?;
    if value.intent_id != intent.intent_id
        || value.frozen_evidence_hash != intent.frozen_evidence_hash
        || value.intent_hash != intent.intent_hash
    {
        return Err(failure("opening intent evidence mismatch"));
    }
    Ok(intent)
}

fn request_from_dto(
    value: &OpeningRequestDto,
) -> Result<OpeningBalanceClaimRequestV1, ApplicationError> {
    OpeningBalanceClaimRequestV1::new(
        value.lineage_id.clone(),
        value.opening_basis_id.clone(),
        value.account_id.clone(),
        Money::from_minor_units(value.amount_minor_units),
        value.source_kind.clone(),
        value.source_version.clone(),
        value.source_evidence_hash.clone(),
        value.policy_version.clone(),
        value.game_day,
    )
}

fn claim_from_dto(
    value: &OpeningClaimDto,
    request: OpeningBalanceClaimRequestV1,
) -> Result<OpeningBalanceClaimV1, ApplicationError> {
    match value.status.as_str() {
        "POSTED" => {
            let claim = OpeningBalanceClaimV1::posted(request)?;
            if value.ledger_transaction_id.as_deref() != claim.ledger_transaction_id() {
                return Err(failure("opening claim ledger identity mismatch"));
            }
            Ok(claim)
        }
        "POSTED_ZERO" => {
            let claim = OpeningBalanceClaimV1::posted_zero(request)?;
            if value.ledger_transaction_id.is_some() {
                return Err(failure("opening claim ledger identity mismatch"));
            }
            Ok(claim)
        }
        _ => Err(failure("opening claim status is invalid")),
    }
}

fn claim_key(
    lineage_id: &str,
    opening_basis_id: &str,
    account_id: &str,
) -> Result<String, ApplicationError> {
    let mut writer = writer("SXB_OPENING_BALANCE_CLAIM_KEY_V1")?;
    text(&mut writer, lineage_id)?;
    text(&mut writer, opening_basis_id)?;
    text(&mut writer, account_id)?;
    Ok(writer.finish_hex())
}

fn writer(domain: &str) -> Result<CanonicalWriter, ApplicationError> {
    CanonicalWriter::new(domain).map_err(|error| {
        failure(format!(
            "opening journal canonical encoding failed: {error}"
        ))
    })
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer.text(value).map_err(|error| {
        failure(format!(
            "opening journal canonical encoding failed: {error}"
        ))
    })
}

fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, ApplicationError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be visible ASCII without spaces"
        )));
    }
    Ok(value)
}

fn require_sha256(value: String, label: &str) -> Result<String, ApplicationError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be a lower-case SHA-256 value"
        )));
    }
    Ok(value)
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}
