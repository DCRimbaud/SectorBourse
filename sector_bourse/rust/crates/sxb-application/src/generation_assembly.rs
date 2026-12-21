//! 六域 owner 载荷到不可变 generation、清单、根和根最后写入计划的装配服务。
//!
//! MARKET、ACCOUNTS、COMPANIES、CORPORATE、HISTORY 和 JOURNAL 均由各自既有解码器验证；
//! 本模块保留精确规范载荷文本，要求六个物理 part 同属一个 generation，并委托调用方提供根
//! 技术字段。失败时不发布、不回读、不冻结任何新 generation。
//!
//! 本模块不访问文件、游戏、JNI 或持久化映射。根构建器和物理发布器仍由调用方负责；HISTORY
//! 当前作为 live 运行时的过渡权威载荷。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use crate::{
    decode_sector_bourse_journal, encode_sector_bourse_journal, ApplicationError,
    ApplicationErrorCode, RuntimeMarketPartV1, SagaState, SectorBourseJournalSnapshotV1,
    WalletSagaMode,
};
use crate::{
    rust_authority_history_owner::RustAuthorityHistoryOwnerV1,
    rust_authority_journal_owner::RustAuthorityJournalOwnerV1,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_corporate::{
    CompaniesStatePartV1, CompanyLifecycleSnapshotV1, CorporateStateDomainV1, CorporateStatePartV1,
};
use sxb_statestore::{
    decode_accounts_part, decode_domain_placeholder, encode_accounts_part,
    encode_domain_placeholder, AccountsPartV1, DomainPlaceholderV1, GenerationDomain,
    GenerationManifest, GenerationPartSetV1, GenerationRootPublicationPlanV1, RootEnvelope,
    StateStoreError,
};
use sxb_types::GenerationId;

const LEGACY_HISTORY_SCHEMA: &str = "stage1.history.v1";

/// 精确六域物理载荷输入用于一个代。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationOwnerPayloadsV1 {
    parts: BTreeMap<String, String>,
}

impl GenerationOwnerPayloadsV1 {
    /// 创建一个物理载荷映射，不解释任何 owner schema。
    #[must_use]
    pub fn new(parts: BTreeMap<String, String>) -> Self {
        Self { parts }
    }

    /// 返回精确物理键到规范载荷的映射。
    #[must_use]
    pub const fn parts(&self) -> &BTreeMap<String, String> {
        &self.parts
    }
}

/// 一个完整 owner-到-物理组装请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationAssemblyRequestV1 {
    generation_id: GenerationId,
    save_attempt_id: String,
    owner_payloads: GenerationOwnerPayloadsV1,
}

impl GenerationAssemblyRequestV1 {
    /// 创建一个组装请求。
    #[must_use]
    pub fn new(
        generation_id: GenerationId,
        save_attempt_id: String,
        owner_payloads: GenerationOwnerPayloadsV1,
    ) -> Self {
        Self {
            generation_id,
            save_attempt_id,
            owner_payloads,
        }
    }

    /// 返回预期保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回保存尝试身份内嵌由 清单且 根。
    #[must_use]
    pub fn save_attempt_id(&self) -> &str {
        &self.save_attempt_id
    }

    /// 返回精确 owner 载荷 map。
    #[must_use]
    pub const fn owner_payloads(&self) -> &GenerationOwnerPayloadsV1 {
        &self.owner_payloads
    }
}

/// 当前运行时组装边界支持的 HISTORY 载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum HistoryPartV1 {
    /// 当前规范占位符使用当无 HISTORY owner 存在。
    Placeholder {
        /// 强类型占位符持有由 StateStore 契约。
        value: DomainPlaceholderV1,
        /// 精确规范占位符 JSON。
        source: String,
    },
    /// 旧版 flat 阶段 1 历史证据 preserved 不包含 reinterpretation。
    Legacy(LegacyHistoryPartV1),
    /// 携带完整 live 运行时快照的 Rust 权威 HISTORY owner。
    RustAuthorityLive {
        /// 强类型绑定到代 HISTORY owner。
        value: Box<RustAuthorityHistoryOwnerV1>,
        /// 精确规范 HISTORY owner JSON。
        source: String,
    },
}

impl HistoryPartV1 {
    /// 返回精确规范物理载荷。
    #[must_use]
    pub fn canonical_payload(&self) -> &str {
        match self {
            Self::Placeholder { source, .. } => source,
            Self::Legacy(value) => value.source(),
            Self::RustAuthorityLive { source, .. } => source,
        }
    }

    /// 当 schema 为 Rust 权威 HISTORY 时，返回 live-history owner。
    #[must_use]
    pub fn rust_authority_live(&self) -> Option<&RustAuthorityHistoryOwnerV1> {
        match self {
            Self::RustAuthorityLive { value, .. } => Some(value.as_ref()),
            Self::Placeholder { .. } | Self::Legacy(_) => None,
        }
    }
}

/// 已校验旧版阶段 1 HISTORY 证据 preserved 为精确规范文本。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacyHistoryPartV1 {
    source: String,
}

impl LegacyHistoryPartV1 {
    /// 返回精确旧版规范 JSON。
    #[must_use]
    pub fn source(&self) -> &str {
        &self.source
    }
}

/// 完整地已解码 owner 值保留由组装服务。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DecodedGenerationOwnersV1 {
    market: RuntimeMarketPartV1,
    accounts: AccountsPartV1,
    companies: CompaniesStatePartV1,
    corporate: CorporateStatePartV1,
    history: HistoryPartV1,
    journal: SectorBourseJournalSnapshotV1,
    journal_authority: Option<RustAuthorityJournalOwnerV1>,
    live_runtime: Option<crate::LiveCashStockSnapshotV1>,
}

impl DecodedGenerationOwnersV1 {
    /// 返回已解码 MARKET owner。
    #[must_use]
    pub const fn market(&self) -> &RuntimeMarketPartV1 {
        &self.market
    }

    /// 返回已解码 ACCOUNTS owner。
    #[must_use]
    pub const fn accounts(&self) -> &AccountsPartV1 {
        &self.accounts
    }

    /// 返回已解码 COMPANIES owner。
    #[must_use]
    pub const fn companies(&self) -> &CompaniesStatePartV1 {
        &self.companies
    }

    /// 返回已解码 CORPORATE owner。
    #[must_use]
    pub const fn corporate(&self) -> &CorporateStatePartV1 {
        &self.corporate
    }

    /// 返回已解码 HISTORY 值。
    #[must_use]
    pub const fn history(&self) -> &HistoryPartV1 {
        &self.history
    }

    /// 返回已解码 JOURNAL 值。
    #[must_use]
    pub const fn journal(&self) -> &SectorBourseJournalSnapshotV1 {
        &self.journal
    }

    /// 返回绑定到代 JOURNAL owner 当权威 schema 是使用。
    #[must_use]
    pub const fn journal_authority(&self) -> Option<&RustAuthorityJournalOwnerV1> {
        self.journal_authority.as_ref()
    }

    /// 返回完整 live 运行时已解码从 Rust 权威 HISTORY owner。
    #[must_use]
    pub const fn live_runtime(&self) -> Option<&crate::LiveCashStockSnapshotV1> {
        self.live_runtime.as_ref()
    }
}

/// 一个已校验 owner set 加其规范六域 part set 且清单。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationAssemblyV1 {
    owners: DecodedGenerationOwnersV1,
    part_set: GenerationPartSetV1,
    manifest: GenerationManifest,
}

impl GenerationAssemblyV1 {
    /// 返回强类型 owner 值。
    #[must_use]
    pub const fn owners(&self) -> &DecodedGenerationOwnersV1 {
        &self.owners
    }

    /// 返回精确六域规范 part set。
    #[must_use]
    pub const fn part_set(&self) -> &GenerationPartSetV1 {
        &self.part_set
    }

    /// 返回清单派生从 part set。
    #[must_use]
    pub const fn manifest(&self) -> &GenerationManifest {
        &self.manifest
    }
}

/// 完整纯组装包括 matched 根且根最后写入发布计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationPublicationAssemblyV1 {
    assembly: GenerationAssemblyV1,
    root: RootEnvelope,
    publication_plan: GenerationRootPublicationPlanV1,
}

impl GenerationPublicationAssemblyV1 {
    /// 返回已校验 owner 且清单组装。
    #[must_use]
    pub const fn assembly(&self) -> &GenerationAssemblyV1 {
        &self.assembly
    }

    /// 返回精确根 envelope 绑定由计划。
    #[must_use]
    pub const fn root(&self) -> &RootEnvelope {
        &self.root
    }

    /// 返回根最后写入物理发布计划。
    #[must_use]
    pub const fn publication_plan(&self) -> &GenerationRootPublicationPlanV1 {
        &self.publication_plan
    }
}

/// Stateless 纯应用服务用于六域 owner-到-物理组装。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct GenerationAssemblyServiceV1;

impl GenerationAssemblyServiceV1 {
    /// 创建 stateless 服务。
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// 解码全部六个 owner，并构造精确 part 集合与清单。
    pub fn assemble(
        &self,
        request: GenerationAssemblyRequestV1,
    ) -> Result<GenerationAssemblyV1, ApplicationError> {
        let generation = request.generation_id;
        let structural = GenerationPartSetV1::from_physical_parts(
            generation,
            request.owner_payloads.parts.clone(),
        )
        .map_err(|failure| state_store_error("physical six-domain preflight", failure))?;
        let market_source = required_part(&structural, GenerationDomain::Market)?;
        let accounts_source = required_part(&structural, GenerationDomain::Accounts)?;
        let companies_source = required_part(&structural, GenerationDomain::Companies)?;
        let corporate_source = required_part(&structural, GenerationDomain::Corporate)?;
        let history_source = required_part(&structural, GenerationDomain::History)?;
        let journal_source = required_part(&structural, GenerationDomain::Journal)?;

        let market = RuntimeMarketPartV1::decode(generation, market_source)
            .map_err(|failure| owner_error("MARKET", failure))?;
        if market
            .encode()
            .map_err(|failure| owner_error("MARKET", failure))?
            != market_source
        {
            return Err(owner_message(
                "MARKET",
                "canonical re-encoding differs from input payload",
            ));
        }

        let accounts = decode_accounts_part(accounts_source)
            .map_err(|failure| state_store_error("ACCOUNTS owner decode", failure))?;
        if accounts.generation_id() != generation {
            return Err(owner_message(
                "ACCOUNTS",
                "payload generation differs from requested generation",
            ));
        }
        if encode_accounts_part(&accounts)
            .map_err(|failure| state_store_error("ACCOUNTS re-encoding", failure))?
            != accounts_source
        {
            return Err(owner_message(
                "ACCOUNTS",
                "canonical re-encoding differs from input payload",
            ));
        }

        let companies_key = CorporateStateDomainV1::Companies.part_key(generation);
        let companies = CompaniesStatePartV1::from_state_store(&companies_key, companies_source)
            .map_err(|failure| corporate_error("COMPANIES", failure))?;
        if companies.payload() != companies_source {
            return Err(owner_message(
                "COMPANIES",
                "canonical re-encoding differs from input payload",
            ));
        }
        let companies_snapshot: CompanyLifecycleSnapshotV1 = companies
            .decoded_snapshot()
            .map_err(|failure| corporate_error("COMPANIES typed owner", failure))?;

        let corporate_key = CorporateStateDomainV1::Corporate.part_key(generation);
        let corporate = CorporateStatePartV1::from_state_store(
            &corporate_key,
            corporate_source,
            &companies_snapshot,
        )
        .map_err(|failure| corporate_error("CORPORATE", failure))?;
        if corporate.payload() != corporate_source {
            return Err(owner_message(
                "CORPORATE",
                "canonical re-encoding differs from input payload",
            ));
        }

        let history = decode_history_part(history_source)?;
        if history.canonical_payload() != history_source {
            return Err(owner_message(
                "HISTORY",
                "canonical re-encoding differs from input payload",
            ));
        }
        let live_runtime = match history.rust_authority_live() {
            Some(value) => {
                if value.generation_id() != generation
                    || value.live_runtime().generation_id() != generation
                {
                    return Err(owner_message(
                        "HISTORY",
                        "Rust authority live owner generation differs from the part set",
                    ));
                }
                Some(value.live_runtime().clone())
            }
            None => None,
        };

        let (journal, journal_authority) = match decode_sector_bourse_journal(journal_source) {
            Ok(journal) => {
                if !journal.has_empty_legacy_wallet_journal() {
                    return Err(owner_message(
                        "JOURNAL",
                        "legacy wallet journal is not accepted by current generation assembly",
                    ));
                }
                if encode_sector_bourse_journal(&journal)
                    .map_err(|failure| owner_error("JOURNAL", failure))?
                    != journal_source
                {
                    return Err(owner_message(
                        "JOURNAL",
                        "canonical re-encoding differs from input payload",
                    ));
                }
                (journal, None)
            }
            Err(normal_failure) => {
                let authority =
                    RustAuthorityJournalOwnerV1::decode(journal_source, generation).map_err(
                        |authority_failure| {
                            owner_message(
                                "JOURNAL",
                                format!(
                                    "neither persisted nor Rust authority schema decoded: {normal_failure}; {authority_failure}"
                                ),
                            )
                        },
                    )?;
                if authority
                    .encode()
                    .map_err(|failure| owner_error("JOURNAL", failure))?
                    != journal_source
                {
                    return Err(owner_message(
                        "JOURNAL",
                        "canonical re-encoding differs from input payload",
                    ));
                }
                (authority.journal().clone(), Some(authority))
            }
        };
        if live_runtime.is_some() != journal_authority.is_some() {
            return Err(owner_message(
                "HISTORY/JOURNAL",
                "Rust authority live HISTORY and generation-bound JOURNAL must appear together",
            ));
        }

        let parts = BTreeMap::from([
            (GenerationDomain::Market, market_source.to_owned()),
            (GenerationDomain::Accounts, accounts_source.to_owned()),
            (GenerationDomain::Companies, companies_source.to_owned()),
            (GenerationDomain::Corporate, corporate_source.to_owned()),
            (GenerationDomain::History, history_source.to_owned()),
            (GenerationDomain::Journal, journal_source.to_owned()),
        ]);
        let part_set = GenerationPartSetV1::new(generation, parts)
            .map_err(|failure| state_store_error("six-domain part set", failure))?;
        let manifest = part_set
            .build_manifest(request.save_attempt_id)
            .map_err(|failure| state_store_error("generation manifest", failure))?;
        Ok(GenerationAssemblyV1 {
            owners: DecodedGenerationOwnersV1 {
                market,
                accounts,
                companies,
                corporate,
                history,
                journal,
                journal_authority,
                live_runtime,
            },
            part_set,
            manifest,
        })
    }

    /// 通过调用方构建匹配根，并构造根最后写入计划。
    pub fn assemble_and_plan<F>(
        &self,
        request: GenerationAssemblyRequestV1,
        root_builder: F,
    ) -> Result<GenerationPublicationAssemblyV1, ApplicationError>
    where
        F: FnOnce(&GenerationManifest) -> Result<RootEnvelope, StateStoreError>,
    {
        let assembly = self.assemble(request)?;
        let root = root_builder(&assembly.manifest)
            .map_err(|failure| state_store_error("root construction", failure))?;
        if root.active_generation() != Some(&assembly.manifest) {
            return Err(owner_message(
                "ROOT",
                "active manifest differs from the assembled generation manifest",
            ));
        }
        let publication_plan = GenerationRootPublicationPlanV1::new(&assembly.part_set, &root)
            .map_err(|failure| state_store_error("root publication plan", failure))?;
        Ok(GenerationPublicationAssemblyV1 {
            assembly,
            root,
            publication_plan,
        })
    }
}

/// 解码 HISTORY 为 Rust 权威 live owner, 占位符, 或阶段 1 旧版证据。
pub fn decode_history_part(source: &str) -> Result<HistoryPartV1, ApplicationError> {
    if let Ok(value) = RustAuthorityHistoryOwnerV1::decode_standalone(source) {
        return Ok(HistoryPartV1::RustAuthorityLive {
            value: Box::new(value),
            source: source.to_owned(),
        });
    }
    if let Ok(value) = decode_domain_placeholder(source, GenerationDomain::History) {
        let canonical = encode_domain_placeholder(GenerationDomain::History)
            .map_err(|failure| state_store_error("HISTORY placeholder encoding", failure))?;
        return Ok(HistoryPartV1::Placeholder {
            value,
            source: canonical,
        });
    }
    decode_legacy_history_part_only(source).map(HistoryPartV1::Legacy)
}

pub(crate) fn decode_legacy_history_part_only(
    source: &str,
) -> Result<LegacyHistoryPartV1, ApplicationError> {
    let document: LegacyHistoryDto = serde_json::from_str(source).map_err(|_| {
        owner_message(
            "HISTORY",
            "payload is neither Rust authority, placeholder, nor legacy schema",
        )
    })?;
    validate_legacy_history(&document)?;
    let canonical = serde_json::to_string(&document).map_err(|failure| {
        owner_message("HISTORY", format!("legacy encoding failed: {failure}"))
    })?;
    if canonical != source {
        return Err(owner_message(
            "HISTORY",
            "legacy payload is not exact canonical JSON",
        ));
    }
    Ok(LegacyHistoryPartV1 { source: canonical })
}

fn required_part(
    part_set: &GenerationPartSetV1,
    domain: GenerationDomain,
) -> Result<&str, ApplicationError> {
    part_set.part(domain).ok_or_else(|| {
        owner_message(
            domain.key_suffix(),
            "owner payload is missing after six-domain preflight",
        )
    })
}

fn state_store_error(label: &str, failure: StateStoreError) -> ApplicationError {
    ApplicationError::new(
        ApplicationErrorCode::StateStore,
        format!("{label} failed: {failure}"),
    )
}

fn corporate_error(label: &str, failure: sxb_corporate::CompanyError) -> ApplicationError {
    owner_message(label, failure.to_string())
}

fn owner_error(label: &str, failure: ApplicationError) -> ApplicationError {
    owner_message(label, failure.to_string())
}

fn owner_message(label: &str, diagnostic: impl Into<String>) -> ApplicationError {
    ApplicationError::new(
        ApplicationErrorCode::StateStore,
        format!("{label} owner validation failed: {}", diagnostic.into()),
    )
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyHistoryDto {
    schema: String,
    committed_wallet_transactions: String,
    latest_tick: String,
    wallet_intent_id: String,
    intent_account_id: String,
    wallet_state: String,
    requested_wallet_debit_minor_units: String,
    expected_wallet_delta_minor_units: String,
    expected_deposit_minor_units: String,
    pre_wallet_balance_minor_units: String,
    post_wallet_balance_minor_units: String,
    ledger_tick: String,
    mode: String,
    repayment_intent_id: String,
    unfunded_mandatory_obligation_minor_units: String,
    action_id: String,
    deposit_transaction_id: String,
    debt_transaction_id: String,
    loan_transaction_id: String,
    compensation_id: String,
    observed_deposit_minor_units: String,
}

fn validate_legacy_history(value: &LegacyHistoryDto) -> Result<(), ApplicationError> {
    if value.schema != LEGACY_HISTORY_SCHEMA {
        return Err(owner_message("HISTORY", "legacy schema mismatch"));
    }
    parse_nonnegative_java_int(
        &value.committed_wallet_transactions,
        "committedWalletTransactions",
    )?;
    parse_optional_nonnegative_java_long(&value.latest_tick, "latestTick")?;
    require_identifier(&value.wallet_intent_id, "walletIntentId")?;
    require_identifier(&value.intent_account_id, "intentAccountId")?;
    if !valid_saga_state(&value.wallet_state) {
        return Err(owner_message("HISTORY", "legacy walletState is unknown"));
    }
    for (label, text) in [
        (
            "requestedWalletDebitMinorUnits",
            value.requested_wallet_debit_minor_units.as_str(),
        ),
        (
            "expectedWalletDeltaMinorUnits",
            value.expected_wallet_delta_minor_units.as_str(),
        ),
        (
            "expectedDepositMinorUnits",
            value.expected_deposit_minor_units.as_str(),
        ),
        (
            "preWalletBalanceMinorUnits",
            value.pre_wallet_balance_minor_units.as_str(),
        ),
        (
            "postWalletBalanceMinorUnits",
            value.post_wallet_balance_minor_units.as_str(),
        ),
        ("ledgerTick", value.ledger_tick.as_str()),
        (
            "unfundedMandatoryObligationMinorUnits",
            value.unfunded_mandatory_obligation_minor_units.as_str(),
        ),
    ] {
        parse_i64(text, label)?;
    }
    if !valid_wallet_mode(&value.mode) {
        return Err(owner_message("HISTORY", "legacy wallet mode is unknown"));
    }
    for (label, text) in [
        ("repaymentIntentId", value.repayment_intent_id.as_str()),
        ("actionId", value.action_id.as_str()),
        (
            "depositTransactionId",
            value.deposit_transaction_id.as_str(),
        ),
        ("debtTransactionId", value.debt_transaction_id.as_str()),
        ("loanTransactionId", value.loan_transaction_id.as_str()),
        ("compensationId", value.compensation_id.as_str()),
    ] {
        require_optional_identifier(text, label)?;
    }
    parse_optional_i64(
        &value.observed_deposit_minor_units,
        "observedDepositMinorUnits",
    )?;
    Ok(())
}

fn parse_nonnegative_java_int(value: &str, label: &str) -> Result<i32, ApplicationError> {
    let parsed = value.parse::<i32>().map_err(|_| {
        owner_message(
            "HISTORY",
            format!("{label} is not a Java signed 32-bit integer"),
        )
    })?;
    if parsed < 0 {
        return Err(owner_message(
            "HISTORY",
            format!("{label} must be non-negative"),
        ));
    }
    Ok(parsed)
}

fn parse_optional_nonnegative_java_long(
    value: &str,
    label: &str,
) -> Result<Option<i64>, ApplicationError> {
    if value == "none" {
        Ok(None)
    } else {
        parse_nonnegative_java_long(value, label).map(Some)
    }
}

fn parse_nonnegative_java_long(value: &str, label: &str) -> Result<i64, ApplicationError> {
    let parsed = value.parse::<i64>().map_err(|_| {
        owner_message(
            "HISTORY",
            format!("{label} is not a Java signed 64-bit integer"),
        )
    })?;
    if parsed < 0 {
        return Err(owner_message(
            "HISTORY",
            format!("{label} must be non-negative"),
        ));
    }
    Ok(parsed)
}

fn parse_i64(value: &str, label: &str) -> Result<i64, ApplicationError> {
    value
        .parse()
        .map_err(|_| owner_message("HISTORY", format!("{label} is not an integer")))
}

fn parse_optional_i64(value: &str, label: &str) -> Result<Option<i64>, ApplicationError> {
    if value == "none" {
        Ok(None)
    } else {
        parse_i64(value, label).map(Some)
    }
}

fn require_optional_identifier(value: &str, label: &str) -> Result<(), ApplicationError> {
    if value == "none" {
        Ok(())
    } else {
        require_identifier(value, label)
    }
}

fn require_identifier(value: &str, label: &str) -> Result<(), ApplicationError> {
    if value.is_empty()
        || value.len() > 192
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(owner_message(
            "HISTORY",
            format!("{label} must be visible ASCII without spaces"),
        ));
    }
    Ok(())
}

fn valid_saga_state(value: &str) -> bool {
    [
        SagaState::Prepared,
        SagaState::WithdrawalDebited,
        SagaState::WalletApplied,
        SagaState::DepositCommitted,
        SagaState::WithdrawalCommitted,
        SagaState::RepaymentCommitted,
        SagaState::Completed,
        SagaState::PartiallyApplied,
        SagaState::FailedNoSideEffect,
        SagaState::RecoveryRequired,
    ]
    .iter()
    .any(|state| state.persisted_name() == value)
}

fn valid_wallet_mode(value: &str) -> bool {
    [
        WalletSagaMode::Deposit,
        WalletSagaMode::Withdraw,
        WalletSagaMode::RepayLiabilities,
    ]
    .iter()
    .any(|mode| mode.persisted_name() == value)
}
