//! Rust 权威存档的六域物理 owner 组合。
//!
//! HISTORY 承载完整 live 运行时和可选旧版历史，JOURNAL 承载 generation 绑定的期初余额与钱包
//! 账本，其余域复用 ACCOUNTS、COMPANIES、CORPORATE 和 MARKET owner。组合前必须校验所有
//! generation 栅栏、live 与 ACCOUNTS 投影一致，以及六域规范载荷的复合状态哈希。
//!
//! 本模块只做应用层组合，不写物理 StateStore、不调用 JNI，也不释放进程级写入屏障。HISTORY
//! 暂作 live 运行时的过渡物理域，后续专用 RUNTIME 域需要显式 schema 迁移。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use crate::{
    encode_runtime_fill_portfolio_snapshot, GenerationAssemblyRequestV1,
    GenerationAssemblyServiceV1, GenerationAssemblyV1, GenerationOwnerPayloadsV1,
    OpeningBalanceIntentJournalSnapshotV1, RuntimeFillPortfolioSnapshotV1, RuntimeMarketPartV1,
    SectorBourseJournalSnapshotV1, WalletSagaJournalSnapshotV1,
};
use crate::{
    LiveCashStockRuntimeV1, LiveCashStockSnapshotV1, RustAuthorityHistoryOwnerV1,
    RustAuthorityJournalOwnerV1,
};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    encode_company_lifecycle_snapshot, CompaniesStatePartV1, CompanyLifecycleSnapshotV1,
    CorporateStatePartV1,
};
use sxb_settlement::{
    encode_termination_event_snapshot, encode_termination_store_snapshot,
    TerminationEventSnapshotV1, TerminationStoreSnapshotV1,
};
use sxb_statestore::{
    encode_accounts_part, AccountsPartV1, GenerationDomain, GenerationManifest,
    GenerationRootPublicationPlanV1, RootEnvelope, StateStoreError,
};
use sxb_types::GenerationId;

pub(crate) const SAVE_SNAPSHOT_SCHEMA_VERSION_V1: u32 = 2;
pub(crate) const SAVE_SNAPSHOT_CANONICAL_ENCODING_VERSION_V1: u32 = 2;
pub(crate) const HISTORY_BLOCKED_REASON_V1: &str = "RUST_AUTHORITATIVE_HISTORY_OWNER_UNAVAILABLE";

const SNAPSHOT_HASH_DOMAIN: &str = "SXB_RUST_AUTHORITY_SAVE_SNAPSHOT_V2";
const SNAPSHOT_HASH_INPUT_VERSION: &str = "rust-authority-save-snapshot-v2";
const DOMAIN_HASH_ORDER: [GenerationDomain; 6] = [
    GenerationDomain::Market,
    GenerationDomain::Accounts,
    GenerationDomain::Companies,
    GenerationDomain::Corporate,
    GenerationDomain::History,
    GenerationDomain::Journal,
];

/// 一个 owner route 在冻结 business-owner 到 physical-domain mapping。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RustAuthorityDomainRouteV1 {
    owner: RustAuthorityOwnerV1,
    domain: GenerationDomain,
}

impl RustAuthorityDomainRouteV1 {
    const fn new(owner: RustAuthorityOwnerV1, domain: GenerationDomain) -> Self {
        Self { owner, domain }
    }

    /// 返回业务 owner 表示由此 route。
    #[must_use]
    pub const fn owner(self) -> RustAuthorityOwnerV1 {
        self.owner
    }

    /// 返回物理代域该 owns 投影。
    #[must_use]
    pub const fn domain(self) -> GenerationDomain {
        self.domain
    }
}

/// Business-owner 身份表示由冻结保存 mapping。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum RustAuthorityOwnerV1 {
    /// 保存在 HISTORY 中的完整 live 现金、持仓、订单、报价、回执和时钟状态。
    LiveCashStockSnapshot,
    /// 规范 ACCOUNTS envelope，携带运行时身份和组件哈希。
    AccountsEnvelope,
    /// Opening-balance 证据绑定内部绑定到代 JOURNAL owner。
    OpeningBalanceJournal,
    /// Wallet-saga 证据绑定内部绑定到代 JOURNAL owner。
    WalletJournal,
    /// 公司生命周期状态, 事件, 且观察批次。
    CompanyLifecycle,
    /// 已提交公司终止事件。
    TerminationEvents,
    /// 完整 NPC 终止执行存储。
    TerminationStore,
    /// 运行时成交冲击和市场历史证据。
    RuntimeMarketEvidence,
    /// 可选旧版 HISTORY 证据结转内部 Rust 权威 HISTORY owner。
    LegacyHistoryEvidence,
}

/// 冻结 owner-到-域 map 用于此保存契约。
pub const RUST_AUTHORITY_DOMAIN_ROUTES_V1: [RustAuthorityDomainRouteV1; 9] = [
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::LiveCashStockSnapshot,
        GenerationDomain::History,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::AccountsEnvelope,
        GenerationDomain::Accounts,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::OpeningBalanceJournal,
        GenerationDomain::Journal,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::WalletJournal,
        GenerationDomain::Journal,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::CompanyLifecycle,
        GenerationDomain::Companies,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::TerminationEvents,
        GenerationDomain::Corporate,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::TerminationStore,
        GenerationDomain::Corporate,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::RuntimeMarketEvidence,
        GenerationDomain::Market,
    ),
    RustAuthorityDomainRouteV1::new(
        RustAuthorityOwnerV1::LegacyHistoryEvidence,
        GenerationDomain::History,
    ),
];

/// 显式原因一个物理域不可为 produced 从此快照。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum RustAuthoritySaveBlockerV1 {
    /// 旧版 generation-agnostic HISTORY 或 journal 载荷会 need 到为 relabeled。
    HistoryOwnerUnavailable,
}

impl RustAuthoritySaveBlockerV1 {
    /// 返回稳定持久化诊断名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::HistoryOwnerUnavailable => HISTORY_BLOCKED_REASON_V1,
        }
    }
}

/// Readiness 的一个物理域在当前复合值。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RustAuthorityDomainReadinessV1 {
    /// 域可以为 produced 通过现有 Rust owner 编解码器。
    Ready,
    /// 域不可为 produced 不包含 additional 外部证据。
    Blocked(RustAuthoritySaveBlockerV1),
}

/// 一个 physical-domain readiness 条目。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RustAuthorityDomainStatusV1 {
    domain: GenerationDomain,
    readiness: RustAuthorityDomainReadinessV1,
}

impl RustAuthorityDomainStatusV1 {
    const fn new(domain: GenerationDomain, readiness: RustAuthorityDomainReadinessV1) -> Self {
        Self { domain, readiness }
    }

    /// 返回物理域。
    #[must_use]
    pub const fn domain(self) -> GenerationDomain {
        self.domain
    }

    /// 判断该域当前是否就绪，或仍被阻塞。
    #[must_use]
    pub const fn readiness(self) -> RustAuthorityDomainReadinessV1 {
        self.readiness
    }
}

/// 稳定 Rust-权威保存校验类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum RustAuthoritySaveErrorCodeV1 {
    /// 规范 owner 或复合载荷是格式错误。
    InvalidCanonicalJson,
    /// 复合载荷 exceeds 其聚合字节上限。
    CanonicalLimit,
    /// 一个 owner carries 另一代栅栏。
    GenerationMismatch,
    /// 同一 owner 的两份投影不一致，或非 Corporate owner 不一致。
    OwnerMismatch,
    /// 公司, termination-event, 或 termination-store 闭包是无效。
    DanglingReference,
    /// 旧版载荷 attempted 到 masquerade 为权威 owner。
    HistoryBlocked,
    /// 现有六域 owner 组装已拒绝 mapped 载荷。
    Assembly,
    /// 根或清单未不 bind 精确复合/part 身份。
    RootBinding,
}

/// 一个关闭校验失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthoritySaveErrorV1 {
    code: RustAuthoritySaveErrorCodeV1,
    diagnostic: String,
}

impl RustAuthoritySaveErrorV1 {
    pub(crate) fn new(code: RustAuthoritySaveErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> RustAuthoritySaveErrorCodeV1 {
        self.code
    }

    /// 返回有界 implementation 诊断。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for RustAuthoritySaveErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?}: {}", self.code, self.diagnostic.as_str())
    }
}

impl Error for RustAuthoritySaveErrorV1 {}

/// 精确复合哈希且清单身份提供到根 builder。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthorityRootBindingV1 {
    generation_id: GenerationId,
    composite_state_hash: String,
    manifest_sha256: String,
    part_payload_sha256: BTreeMap<GenerationDomain, String>,
}

impl RustAuthorityRootBindingV1 {
    /// 创建一个绑定已装配清单并重新计算复合哈希的值。
    pub fn new(
        manifest: &GenerationManifest,
        composite_state_hash: String,
    ) -> Result<Self, RustAuthoritySaveErrorV1> {
        require_sha256(&composite_state_hash, "compositeStateHash")?;
        let mut part_payload_sha256 = BTreeMap::new();
        for domain in DOMAIN_HASH_ORDER {
            let descriptor = manifest.part(domain).ok_or_else(|| {
                RustAuthoritySaveErrorV1::new(
                    RustAuthoritySaveErrorCodeV1::RootBinding,
                    format!("manifest is missing part: {}", domain.key_suffix()),
                )
            })?;
            part_payload_sha256.insert(domain, descriptor.sha256_utf8().to_owned());
        }
        Ok(Self {
            generation_id: manifest.generation_id(),
            composite_state_hash,
            manifest_sha256: manifest.manifest_sha256().to_owned(),
            part_payload_sha256,
        })
    }

    /// 返回代 绑定由 根。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回复合哈希已计算从 全部六个规范部分。
    #[must_use]
    pub fn composite_state_hash(&self) -> &str {
        &self.composite_state_hash
    }

    /// 返回精确清单哈希该根必须 bind。
    #[must_use]
    pub fn manifest_sha256(&self) -> &str {
        &self.manifest_sha256
    }

    /// 返回六个精确 part 载荷哈希。
    #[must_use]
    pub const fn part_payload_sha256(&self) -> &BTreeMap<GenerationDomain, String> {
        &self.part_payload_sha256
    }

    /// 验证该 提供清单是 精确一个表示由 此绑定。
    pub fn validate_manifest(
        &self,
        manifest: &GenerationManifest,
    ) -> Result<(), RustAuthoritySaveErrorV1> {
        if manifest.generation_id() != self.generation_id
            || manifest.manifest_sha256() != self.manifest_sha256
            || manifest.recompute_manifest_sha256().map_err(|failure| {
                RustAuthoritySaveErrorV1::new(
                    RustAuthoritySaveErrorCodeV1::RootBinding,
                    format!("manifest hash recomputation failed: {failure}"),
                )
            })? != self.manifest_sha256
        {
            return Err(RustAuthoritySaveErrorV1::new(
                RustAuthoritySaveErrorCodeV1::RootBinding,
                "root manifest identity differs from the composite binding",
            ));
        }
        for domain in DOMAIN_HASH_ORDER {
            let expected = self.part_payload_sha256.get(&domain).ok_or_else(|| {
                RustAuthoritySaveErrorV1::new(
                    RustAuthoritySaveErrorCodeV1::RootBinding,
                    format!("root binding is missing part: {}", domain.key_suffix()),
                )
            })?;
            let actual = manifest.part(domain).ok_or_else(|| {
                RustAuthoritySaveErrorV1::new(
                    RustAuthoritySaveErrorCodeV1::RootBinding,
                    format!("manifest is missing part: {}", domain.key_suffix()),
                )
            })?;
            if actual.sha256_utf8() != expected {
                return Err(RustAuthoritySaveErrorV1::new(
                    RustAuthoritySaveErrorCodeV1::RootBinding,
                    format!("manifest part hash differs: {}", domain.key_suffix()),
                ));
            }
        }
        Ok(())
    }
}

/// 六域组装加 显式复合/根绑定。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthorityGenerationAssemblyV1 {
    assembly: GenerationAssemblyV1,
    binding: RustAuthorityRootBindingV1,
}

impl RustAuthorityGenerationAssemblyV1 {
    /// 返回已解码六域 owner 组装。
    #[must_use]
    pub const fn assembly(&self) -> &GenerationAssemblyV1 {
        &self.assembly
    }

    /// 返回显式复合/根绑定。
    #[must_use]
    pub const fn binding(&self) -> &RustAuthorityRootBindingV1 {
        &self.binding
    }
}

/// 根最后写入发布值用于一个 Rust 权威代。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthorityPublicationAssemblyV1 {
    assembly: RustAuthorityGenerationAssemblyV1,
    root: RootEnvelope,
    publication_plan: GenerationRootPublicationPlanV1,
}

impl RustAuthorityPublicationAssemblyV1 {
    /// 返回六域组装且 复合绑定。
    #[must_use]
    pub const fn assembly(&self) -> &RustAuthorityGenerationAssemblyV1 {
        &self.assembly
    }

    /// 返回精确根 envelope。
    #[must_use]
    pub const fn root(&self) -> &RootEnvelope {
        &self.root
    }

    /// 返回根最后写入计划。
    #[must_use]
    pub const fn publication_plan(&self) -> &GenerationRootPublicationPlanV1 {
        &self.publication_plan
    }
}

/// 完整可用 Rust 权威状态用于一个不可变保存代。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthoritySaveSnapshotV1 {
    generation_id: GenerationId,
    history: RustAuthorityHistoryOwnerV1,
    journal_owner: RustAuthorityJournalOwnerV1,
    accounts: AccountsPartV1,
    company_lifecycle: CompanyLifecycleSnapshotV1,
    termination_events: TerminationEventSnapshotV1,
    termination_store: TerminationStoreSnapshotV1,
    market: RuntimeFillPortfolioSnapshotV1,
    state_hash: String,
}

impl RustAuthoritySaveSnapshotV1 {
    /// 组合一个完整的六域 Rust 权威快照。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        generation_id: GenerationId,
        history: RustAuthorityHistoryOwnerV1,
        journal_owner: RustAuthorityJournalOwnerV1,
        accounts: AccountsPartV1,
        company_lifecycle: CompanyLifecycleSnapshotV1,
        termination_events: TerminationEventSnapshotV1,
        termination_store: TerminationStoreSnapshotV1,
        market: RuntimeFillPortfolioSnapshotV1,
    ) -> Result<Self, RustAuthoritySaveErrorV1> {
        validate_generation_fences(generation_id, &history, &journal_owner, &accounts, &market)?;
        validate_accounts_projection(history.live_runtime(), &accounts)?;
        LiveCashStockRuntimeV1::restore(history.live_runtime().clone()).map_err(|failure| {
            owner_error(
                RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                "live runtime",
                failure,
            )
        })?;
        CorporateStatePartV1::new(
            generation_id,
            &termination_events,
            &termination_store,
            &company_lifecycle,
        )
        .map_err(|failure| {
            owner_error(
                RustAuthoritySaveErrorCodeV1::DanglingReference,
                "corporate owner closure",
                failure,
            )
        })?;
        let mut snapshot = Self {
            generation_id,
            history,
            journal_owner,
            accounts,
            company_lifecycle,
            termination_events,
            termination_store,
            market,
            state_hash: String::new(),
        };
        let parts = snapshot.to_generation_parts()?;
        snapshot.state_hash = compute_parts_hash(generation_id, &parts)?;
        Ok(snapshot)
    }

    /// 返回固定复合 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        SAVE_SNAPSHOT_SCHEMA_VERSION_V1
    }

    /// 返回固定复合规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        SAVE_SNAPSHOT_CANONICAL_ENCODING_VERSION_V1
    }

    /// 返回共享保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回完整 live 运行时快照结转由 HISTORY。
    #[must_use]
    pub const fn live_runtime(&self) -> &LiveCashStockSnapshotV1 {
        self.history.live_runtime()
    }

    /// 返回绑定到代 HISTORY owner。
    #[must_use]
    pub const fn history(&self) -> &RustAuthorityHistoryOwnerV1 {
        &self.history
    }

    /// 返回绑定到代 JOURNAL owner。
    #[must_use]
    pub const fn journal_owner(&self) -> &RustAuthorityJournalOwnerV1 {
        &self.journal_owner
    }

    /// 返回 opening-balance journal 证据。
    #[must_use]
    pub const fn opening_balance(&self) -> &OpeningBalanceIntentJournalSnapshotV1 {
        self.journal_owner.opening_balance()
    }

    /// 返回 wallet-saga journal 证据。
    #[must_use]
    pub const fn wallet_journal(&self) -> &WalletSagaJournalSnapshotV1 {
        self.journal_owner.wallet_journal()
    }

    /// 返回 combined JOURNAL-域值。
    #[must_use]
    pub const fn journal(&self) -> &SectorBourseJournalSnapshotV1 {
        self.journal_owner.journal()
    }

    /// 返回 ACCOUNTS owner envelope。
    #[must_use]
    pub const fn accounts(&self) -> &AccountsPartV1 {
        &self.accounts
    }

    /// 返回公司生命周期 owner。
    #[must_use]
    pub const fn company_lifecycle(&self) -> &CompanyLifecycleSnapshotV1 {
        &self.company_lifecycle
    }

    /// 返回已提交终止事件。
    #[must_use]
    pub const fn termination_events(&self) -> &TerminationEventSnapshotV1 {
        &self.termination_events
    }

    /// 返回完整终止执行存储。
    #[must_use]
    pub const fn termination_store(&self) -> &TerminationStoreSnapshotV1 {
        &self.termination_store
    }

    /// 返回运行时成交且 市场证据。
    #[must_use]
    pub const fn market(&self) -> &RuntimeFillPortfolioSnapshotV1 {
        &self.market
    }

    /// 返回聚合哈希超过精确六个规范 part 载荷。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回全部六个域为就绪在下固定 Rust 权威 mapping。
    #[must_use]
    pub fn domain_statuses(&self) -> [RustAuthorityDomainStatusV1; 6] {
        [
            RustAuthorityDomainStatusV1::new(
                GenerationDomain::Market,
                RustAuthorityDomainReadinessV1::Ready,
            ),
            RustAuthorityDomainStatusV1::new(
                GenerationDomain::Accounts,
                RustAuthorityDomainReadinessV1::Ready,
            ),
            RustAuthorityDomainStatusV1::new(
                GenerationDomain::Companies,
                RustAuthorityDomainReadinessV1::Ready,
            ),
            RustAuthorityDomainStatusV1::new(
                GenerationDomain::Corporate,
                RustAuthorityDomainReadinessV1::Ready,
            ),
            RustAuthorityDomainStatusV1::new(
                GenerationDomain::History,
                RustAuthorityDomainReadinessV1::Ready,
            ),
            RustAuthorityDomainStatusV1::new(
                GenerationDomain::Journal,
                RustAuthorityDomainReadinessV1::Ready,
            ),
        ]
    }

    /// Produces 全部六个规范 physical-domain 载荷, 包括 live HISTORY owner。
    pub fn to_generation_parts(
        &self,
    ) -> Result<BTreeMap<GenerationDomain, String>, RustAuthoritySaveErrorV1> {
        let market = RuntimeMarketPartV1::new(self.generation_id, self.market.clone()).map_err(
            |failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                    "MARKET part",
                    failure,
                )
            },
        )?;
        let accounts = encode_accounts_part(&self.accounts).map_err(|failure| {
            owner_error(
                RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                "ACCOUNTS payload",
                failure,
            )
        })?;
        let companies = CompaniesStatePartV1::new(self.generation_id, &self.company_lifecycle)
            .map_err(|failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                    "COMPANIES payload",
                    failure,
                )
            })?;
        let corporate = CorporateStatePartV1::new(
            self.generation_id,
            &self.termination_events,
            &self.termination_store,
            &self.company_lifecycle,
        )
        .map_err(|failure| {
            owner_error(
                RustAuthoritySaveErrorCodeV1::DanglingReference,
                "CORPORATE payload",
                failure,
            )
        })?;
        let history = self.history.encode().map_err(|failure| {
            owner_error(
                RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                "HISTORY payload",
                failure,
            )
        })?;
        let journal = self.journal_owner.encode().map_err(|failure| {
            owner_error(
                RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                "JOURNAL payload",
                failure,
            )
        })?;
        Ok(BTreeMap::from([
            (
                GenerationDomain::Market,
                market.encode().map_err(|failure| {
                    owner_error(
                        RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                        "MARKET encoding",
                        failure,
                    )
                })?,
            ),
            (GenerationDomain::Accounts, accounts),
            (GenerationDomain::Companies, companies.payload().to_owned()),
            (GenerationDomain::Corporate, corporate.payload().to_owned()),
            (GenerationDomain::History, history),
            (GenerationDomain::Journal, journal),
        ]))
    }

    /// 构建由 `GenerationAssemblyServiceV1` 已接受的精确物理键请求。
    pub fn to_generation_request(
        &self,
        save_attempt_id: String,
    ) -> Result<GenerationAssemblyRequestV1, RustAuthoritySaveErrorV1> {
        let physical_parts = self
            .to_generation_parts()?
            .into_iter()
            .map(|(domain, payload)| (domain.key(self.generation_id), payload))
            .collect();
        Ok(GenerationAssemblyRequestV1::new(
            self.generation_id,
            save_attempt_id,
            GenerationOwnerPayloadsV1::new(physical_parts),
        ))
    }

    /// Assembles 全部六个域且证明已解码 owner set 有相同复合哈希。
    pub fn assemble_generation(
        &self,
        save_attempt_id: String,
    ) -> Result<RustAuthorityGenerationAssemblyV1, RustAuthoritySaveErrorV1> {
        let request = self.to_generation_request(save_attempt_id)?;
        let assembly = GenerationAssemblyServiceV1::new()
            .assemble(request)
            .map_err(|failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::Assembly,
                    "six-domain assembly",
                    failure,
                )
            })?;
        let recomputed = compute_parts_hash(self.generation_id, assembly.part_set().parts())?;
        if recomputed != self.state_hash {
            return Err(RustAuthoritySaveErrorV1::new(
                RustAuthoritySaveErrorCodeV1::RootBinding,
                "assembled six-domain payloads do not reproduce the composite state hash",
            ));
        }
        if assembly.owners().live_runtime() != Some(self.live_runtime()) {
            return Err(RustAuthoritySaveErrorV1::new(
                RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                "assembly did not reconstruct an equivalent live runtime",
            ));
        }
        let binding =
            RustAuthorityRootBindingV1::new(assembly.manifest(), self.state_hash.clone())?;
        binding.validate_manifest(assembly.manifest())?;
        Ok(RustAuthorityGenerationAssemblyV1 { assembly, binding })
    }

    /// 构建根通过 builder 该 receives 两者清单且复合绑定。
    pub fn assemble_and_plan<F>(
        &self,
        save_attempt_id: String,
        root_builder: F,
    ) -> Result<RustAuthorityPublicationAssemblyV1, RustAuthoritySaveErrorV1>
    where
        F: FnOnce(
            &GenerationManifest,
            &RustAuthorityRootBindingV1,
        ) -> Result<RootEnvelope, StateStoreError>,
    {
        let assembly = self.assemble_generation(save_attempt_id)?;
        let root = root_builder(assembly.assembly().manifest(), assembly.binding()).map_err(
            |failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::RootBinding,
                    "root construction",
                    failure,
                )
            },
        )?;
        if root.active_generation() != Some(assembly.assembly().manifest()) {
            return Err(RustAuthoritySaveErrorV1::new(
                RustAuthoritySaveErrorCodeV1::RootBinding,
                "root active manifest differs from the composite-bound manifest",
            ));
        }
        assembly
            .binding()
            .validate_manifest(assembly.assembly().manifest())?;
        let publication_plan =
            GenerationRootPublicationPlanV1::new(assembly.assembly().part_set(), &root).map_err(
                |failure| {
                    owner_error(
                        RustAuthoritySaveErrorCodeV1::RootBinding,
                        "root publication plan",
                        failure,
                    )
                },
            )?;
        Ok(RustAuthorityPublicationAssemblyV1 {
            assembly,
            root,
            publication_plan,
        })
    }

    pub(crate) fn encoded_owners(
        &self,
    ) -> Result<RustAuthorityEncodedOwnersV1, RustAuthoritySaveErrorV1> {
        Ok(RustAuthorityEncodedOwnersV1 {
            history: self.history.encode().map_err(|failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                    "HISTORY encoding",
                    failure,
                )
            })?,
            journal: self.journal_owner.encode().map_err(|failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                    "JOURNAL encoding",
                    failure,
                )
            })?,
            accounts: encode_accounts_part(&self.accounts).map_err(|failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                    "ACCOUNTS encoding",
                    failure,
                )
            })?,
            company_lifecycle: encode_company_lifecycle_snapshot(&self.company_lifecycle).map_err(
                |failure| {
                    owner_error(
                        RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                        "company lifecycle encoding",
                        failure,
                    )
                },
            )?,
            termination_events: encode_termination_event_snapshot(&self.termination_events)
                .map_err(|failure| {
                    owner_error(
                        RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                        "termination-event encoding",
                        failure,
                    )
                })?,
            termination_store: encode_termination_store_snapshot(&self.termination_store).map_err(
                |failure| {
                    owner_error(
                        RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                        "termination-store encoding",
                        failure,
                    )
                },
            )?,
            market: encode_runtime_fill_portfolio_snapshot(&self.market).map_err(|failure| {
                owner_error(
                    RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                    "MARKET encoding",
                    failure,
                )
            })?,
        })
    }
}

/// 规范 owner 文本使用由严格编解码器且聚合哈希。
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct RustAuthorityEncodedOwnersV1 {
    pub(crate) history: String,
    pub(crate) journal: String,
    pub(crate) accounts: String,
    pub(crate) company_lifecycle: String,
    pub(crate) termination_events: String,
    pub(crate) termination_store: String,
    pub(crate) market: String,
}

pub(crate) fn compute_parts_hash(
    generation_id: GenerationId,
    parts: &BTreeMap<GenerationDomain, String>,
) -> Result<String, RustAuthoritySaveErrorV1> {
    let mut writer = CanonicalWriter::new(SNAPSHOT_HASH_DOMAIN).map_err(canonical_error)?;
    canonical(&mut writer, SNAPSHOT_HASH_INPUT_VERSION)?;
    writer
        .unsigned_int("schemaVersion", SAVE_SNAPSHOT_SCHEMA_VERSION_V1)
        .and_then(|()| {
            writer.unsigned_int(
                "canonicalEncodingVersion",
                SAVE_SNAPSHOT_CANONICAL_ENCODING_VERSION_V1,
            )
        })
        .map_err(canonical_error)?;
    canonical(&mut writer, "generationId")?;
    canonical(&mut writer, &generation_id.to_string())?;
    writer
        .unsigned_int(
            "partCount",
            u32::try_from(DOMAIN_HASH_ORDER.len()).map_err(|failure| {
                RustAuthoritySaveErrorV1::new(
                    RustAuthoritySaveErrorCodeV1::CanonicalLimit,
                    format!("domain count conversion failed: {failure}"),
                )
            })?,
        )
        .map_err(canonical_error)?;
    for domain in DOMAIN_HASH_ORDER {
        let payload = parts.get(&domain).ok_or_else(|| {
            RustAuthoritySaveErrorV1::new(
                RustAuthoritySaveErrorCodeV1::OwnerMismatch,
                format!("composite is missing domain: {}", domain.key_suffix()),
            )
        })?;
        canonical(&mut writer, domain.key_suffix())?;
        writer
            .hash_reference("payloadSha256", &sha256_hex(payload.as_bytes()))
            .map_err(canonical_error)?;
    }
    Ok(writer.finish_hex())
}

fn validate_generation_fences(
    generation_id: GenerationId,
    history: &RustAuthorityHistoryOwnerV1,
    journal: &RustAuthorityJournalOwnerV1,
    accounts: &AccountsPartV1,
    market: &RuntimeFillPortfolioSnapshotV1,
) -> Result<(), RustAuthoritySaveErrorV1> {
    if history.generation_id() != generation_id
        || history.live_runtime().generation_id() != generation_id
    {
        return Err(generation_error(
            "HISTORY/live runtime",
            generation_id,
            history.generation_id(),
        ));
    }
    if journal.generation_id() != generation_id {
        return Err(generation_error(
            "JOURNAL owner",
            generation_id,
            journal.generation_id(),
        ));
    }
    if accounts.generation_id() != generation_id {
        return Err(generation_error(
            "ACCOUNTS envelope",
            generation_id,
            accounts.generation_id(),
        ));
    }
    let market_generation = GenerationId::parse(market.generation_id()).map_err(|failure| {
        RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::GenerationMismatch,
            format!("MARKET generation is not a canonical generation id: {failure}"),
        )
    })?;
    if market_generation != generation_id {
        return Err(generation_error(
            "MARKET evidence",
            generation_id,
            market_generation,
        ));
    }
    Ok(())
}

fn validate_accounts_projection(
    live_runtime: &LiveCashStockSnapshotV1,
    accounts: &AccountsPartV1,
) -> Result<(), RustAuthoritySaveErrorV1> {
    if live_runtime.ledger() != accounts.ledger()
        || live_runtime.positions() != accounts.positions()
        || live_runtime.orders() != accounts.orders()
        || live_runtime.reservation_policy() != accounts.reservation_policy()
        || live_runtime.ledger().state_hash() != accounts.ledger().state_hash()
        || live_runtime.positions().state_hash() != accounts.positions().state_hash()
        || live_runtime.orders().state_hash() != accounts.orders().state_hash()
    {
        return Err(RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::OwnerMismatch,
            "ACCOUNTS envelope does not exactly project live ledger, orders, positions, and policy",
        ));
    }
    Ok(())
}

fn canonical(writer: &mut CanonicalWriter, value: &str) -> Result<(), RustAuthoritySaveErrorV1> {
    writer.text(value).map_err(canonical_error)
}

fn canonical_error(error: sxb_canonical::CanonicalError) -> RustAuthoritySaveErrorV1 {
    RustAuthoritySaveErrorV1::new(
        RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
        format!("save snapshot canonical encoding failed: {error}"),
    )
}

fn require_sha256(value: &str, label: &str) -> Result<(), RustAuthoritySaveErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::RootBinding,
            format!("{label} must be 64 lower-case hexadecimal characters"),
        ));
    }
    Ok(())
}

fn generation_error(
    label: &str,
    expected: GenerationId,
    actual: impl Display,
) -> RustAuthoritySaveErrorV1 {
    RustAuthoritySaveErrorV1::new(
        RustAuthoritySaveErrorCodeV1::GenerationMismatch,
        format!("{label} generation mismatch: expected {expected}, actual {actual}"),
    )
}

fn owner_error(
    code: RustAuthoritySaveErrorCodeV1,
    label: &str,
    failure: impl Display,
) -> RustAuthoritySaveErrorV1 {
    RustAuthoritySaveErrorV1::new(code, format!("{label} failed: {failure}"))
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut result = String::with_capacity(64);
    for value in digest {
        result.push(char::from_digit(u32::from(value >> 4), 16).unwrap_or('0'));
        result.push(char::from_digit(u32::from(value & 0x0f), 16).unwrap_or('0'));
    }
    result
}
