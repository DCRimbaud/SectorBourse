//! 六域生成装配、根最后写入发布和稳定回读的单写者组合根。
//!
//! 服务在构造线程接收保存请求，按 owner 精确载荷生成规范清单、根和写入计划，再经注入的
//! 文本存储执行根最后写入并立即从同一存储回读。发布或重载失败返回带下层原因的类型错误。
//!
//! 调用方必须保证注入存储代表唯一物理权威，并在服务存活期间独占写入；本模块不访问文件、
//! 游戏存档、JNI 或进程级锁，也不复制 owner schema。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use crate::{GenerationAssemblyRequestV1, GenerationAssemblyServiceV1, GenerationAssemblyV1};
use std::error::Error;
use std::fmt::{Display, Formatter};
use std::thread::{self, ThreadId};
use sxb_statestore::{
    GenerationManifest, GenerationRootPublicationPlanV1, PublicationRecoveryV1,
    PublicationSaveAttemptSidecarV1, PublicationTextStoreV1, PublishedRootV1, RootEnvelope,
    RootLastLoadFailureV1, RootLastLoadResultV1, RootLastLoaderV1, RootLastPublisherV1,
    RootPublicationFailureV1, StateStoreError,
};

/// 一个保存请求，包含 owner 载荷和可选的辅助发布证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveReloadRequestV1 {
    assembly_request: GenerationAssemblyRequestV1,
    recovery: Option<PublicationRecoveryV1>,
    save_attempt: Option<PublicationSaveAttemptSidecarV1>,
}

impl SaveReloadRequestV1 {
    /// 创建一个保存/重载请求。
    #[must_use]
    pub fn new(
        assembly_request: GenerationAssemblyRequestV1,
        recovery: Option<PublicationRecoveryV1>,
        save_attempt: Option<PublicationSaveAttemptSidecarV1>,
    ) -> Self {
        Self {
            assembly_request,
            recovery,
            save_attempt,
        }
    }

    /// 返回六域 owner 组装请求。
    #[must_use]
    pub const fn assembly_request(&self) -> &GenerationAssemblyRequestV1 {
        &self.assembly_request
    }

    /// 返回可选恢复证据 referenced 由新根。
    #[must_use]
    pub const fn recovery(&self) -> Option<&PublicationRecoveryV1> {
        self.recovery.as_ref()
    }

    /// 返回可选独立保存尝试 sidecar 证据。
    #[must_use]
    pub const fn save_attempt(&self) -> Option<&PublicationSaveAttemptSidecarV1> {
        self.save_attempt.as_ref()
    }
}

/// 成功发布 followed 由稳定根最后写入重载。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveReloadOutcomeV1 {
    assembly: GenerationAssemblyV1,
    root: RootEnvelope,
    publication_plan: GenerationRootPublicationPlanV1,
    published: PublishedRootV1,
    loaded: RootLastLoadResultV1,
}

impl SaveReloadOutcomeV1 {
    /// 返回已解码 owner 和清单的装配结果。
    #[must_use]
    pub const fn assembly(&self) -> &GenerationAssemblyV1 {
        &self.assembly
    }

    /// 返回精确根已写入由 publisher。
    #[must_use]
    pub const fn root(&self) -> &RootEnvelope {
        &self.root
    }

    /// 返回已确认根最后写入发布计划。
    #[must_use]
    pub const fn publication_plan(&self) -> &GenerationRootPublicationPlanV1 {
        &self.publication_plan
    }

    /// 返回稳定回读发布证据。
    #[must_use]
    pub const fn published(&self) -> &PublishedRootV1 {
        &self.published
    }

    /// 返回重载结果读取从 相同存储之后发布。
    #[must_use]
    pub const fn loaded(&self) -> &RootLastLoadResultV1 {
        &self.loaded
    }
}

/// 稳定保存/重载失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveReloadErrorCodeV1 {
    /// 保存/重载曾 called 从线程 other 比 construction 线程。
    OwnerThreadMismatch,
    /// Owner 载荷 decoding 或代组装失败。
    Assembly,
    /// 调用方' 根 builder 失败。
    RootConstruction,
    /// 根/清单/part-set 发布 planning 失败。
    PublicationPlan,
    /// 发布会替换现有 generation，或复活不可写根。
    GenerationFence,
    /// 根-最后写入, 稳定回读, 或回滚失败。
    Publication,
    /// 重载失败之后发布。
    Reload,
}

/// 强类型保存/重载失败 retaining responsible lower-layer 错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum SaveReloadErrorV1 {
    /// Work crossed 显式 construction-线程边界。
    OwnerThreadMismatch {
        /// 服务构造时捕获的所属线程。
        expected: String,
        /// 线程该 attempted 操作。
        actual: String,
    },
    /// 六域组装失败。
    Assembly(crate::ApplicationError),
    /// 根 construction 失败。
    RootConstruction(StateStoreError),
    /// 根发布 planning 失败。
    PublicationPlan(StateStoreError),
    /// 发布 crossed 不可变代或 writable-根边界。
    GenerationFence(String),
    /// 发布或 稳定回读失败。
    Publication(RootPublicationFailureV1),
    /// 重载失败之后发布。
    Reload(RootLastLoadFailureV1),
}

impl SaveReloadErrorV1 {
    /// 返回稳定失败类别。
    #[must_use]
    pub const fn code(&self) -> SaveReloadErrorCodeV1 {
        match self {
            Self::OwnerThreadMismatch { .. } => SaveReloadErrorCodeV1::OwnerThreadMismatch,
            Self::Assembly(_) => SaveReloadErrorCodeV1::Assembly,
            Self::RootConstruction(_) => SaveReloadErrorCodeV1::RootConstruction,
            Self::PublicationPlan(_) => SaveReloadErrorCodeV1::PublicationPlan,
            Self::GenerationFence(_) => SaveReloadErrorCodeV1::GenerationFence,
            Self::Publication(_) => SaveReloadErrorCodeV1::Publication,
            Self::Reload(_) => SaveReloadErrorCodeV1::Reload,
        }
    }
}

impl Display for SaveReloadErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::OwnerThreadMismatch { expected, actual } => {
                write!(
                    formatter,
                    "save/reload owner thread mismatch: expected {expected}, actual {actual}"
                )
            }
            Self::Assembly(failure) => write!(formatter, "generation assembly failed: {failure}"),
            Self::RootConstruction(failure) => {
                write!(formatter, "root construction failed: {failure}")
            }
            Self::PublicationPlan(failure) => {
                write!(formatter, "root publication planning failed: {failure}")
            }
            Self::GenerationFence(diagnostic) => {
                write!(
                    formatter,
                    "generation publication fence failed: {diagnostic}"
                )
            }
            Self::Publication(failure) => write!(formatter, "publication failed: {failure}"),
            Self::Reload(failure) => write!(formatter, "reload failed: {failure}"),
        }
    }
}

impl Error for SaveReloadErrorV1 {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::OwnerThreadMismatch { .. } => None,
            Self::Assembly(failure) => Some(failure),
            Self::RootConstruction(failure) | Self::PublicationPlan(failure) => Some(failure),
            Self::GenerationFence(_) => None,
            Self::Publication(failure) => Some(failure),
            Self::Reload(failure) => Some(failure),
        }
    }
}

/// 一个 single-writer, single-线程纯 Rust 保存/重载 facade。
pub struct SaveReloadServiceV1<S>
where
    S: PublicationTextStoreV1,
{
    store: S,
    owner_thread: ThreadId,
}

impl<S> SaveReloadServiceV1<S>
where
    S: PublicationTextStoreV1,
{
    /// Takes exclusive 所有权的一个 injectable 物理-文本存储。
    #[must_use]
    pub fn new(store: S) -> Self {
        Self {
            store,
            owner_thread: thread::current().id(),
        }
    }

    /// 返回不可变 injected 存储。
    #[must_use]
    pub const fn store(&self) -> &S {
        &self.store
    }

    /// Consumes facade 且返回 injected 存储。
    #[must_use]
    pub fn into_store(self) -> S {
        self.store
    }

    /// 执行装配、根最后写入发布，并立即从同一存储回读。
    ///
    /// 根构建器接收由 owner 载荷派生的精确清单和可选恢复证据；根技术 schema 仍由外部应用
    /// 组装负责。
    pub fn publish_and_load<F>(
        &mut self,
        request: SaveReloadRequestV1,
        root_builder: F,
    ) -> Result<SaveReloadOutcomeV1, SaveReloadErrorV1>
    where
        F: FnOnce(
            &GenerationManifest,
            Option<&PublicationRecoveryV1>,
        ) -> Result<RootEnvelope, StateStoreError>,
    {
        self.ensure_owner_thread()?;
        let current =
            RootLastLoaderV1::load_outcome(&mut self.store).map_err(SaveReloadErrorV1::Reload)?;
        let SaveReloadRequestV1 {
            assembly_request,
            recovery,
            save_attempt,
        } = request;
        let save_attempt_text = save_attempt
            .as_ref()
            .map(PublicationSaveAttemptSidecarV1::text);
        let assembly = GenerationAssemblyServiceV1::new()
            .assemble(assembly_request)
            .map_err(SaveReloadErrorV1::Assembly)?;
        let root = root_builder(assembly.manifest(), recovery.as_ref())
            .map_err(SaveReloadErrorV1::RootConstruction)?;
        let publication_plan = GenerationRootPublicationPlanV1::new_with_auxiliary(
            assembly.part_set(),
            &root,
            recovery.as_ref(),
            save_attempt.as_ref(),
        )
        .map_err(SaveReloadErrorV1::PublicationPlan)?;
        validate_generation_fence(
            &current,
            &assembly,
            &root,
            recovery.as_ref(),
            save_attempt_text,
        )?;
        let published = RootLastPublisherV1::publish(&publication_plan, &mut self.store)
            .map_err(SaveReloadErrorV1::Publication)?;
        let loaded =
            RootLastLoaderV1::load_outcome(&mut self.store).map_err(SaveReloadErrorV1::Reload)?;
        Ok(SaveReloadOutcomeV1 {
            assembly,
            root,
            publication_plan,
            published,
            loaded,
        })
    }

    /// Alias 用于 end-到-end 发布-且-重载操作。
    pub fn execute<F>(
        &mut self,
        request: SaveReloadRequestV1,
        root_builder: F,
    ) -> Result<SaveReloadOutcomeV1, SaveReloadErrorV1>
    where
        F: FnOnce(
            &GenerationManifest,
            Option<&PublicationRecoveryV1>,
        ) -> Result<RootEnvelope, StateStoreError>,
    {
        self.publish_and_load(request, root_builder)
    }

    /// Reloads 当前根结果不包含 writing。
    pub fn load(&mut self) -> Result<RootLastLoadResultV1, SaveReloadErrorV1> {
        self.ensure_owner_thread()?;
        RootLastLoaderV1::load_outcome(&mut self.store).map_err(SaveReloadErrorV1::Reload)
    }

    fn ensure_owner_thread(&self) -> Result<(), SaveReloadErrorV1> {
        let actual = thread::current().id();
        if actual != self.owner_thread {
            return Err(SaveReloadErrorV1::OwnerThreadMismatch {
                expected: format!("{:?}", self.owner_thread),
                actual: format!("{actual:?}"),
            });
        }
        Ok(())
    }
}

fn validate_generation_fence(
    current: &RootLastLoadResultV1,
    assembly: &GenerationAssemblyV1,
    root: &RootEnvelope,
    recovery: Option<&PublicationRecoveryV1>,
    save_attempt_text: Option<&str>,
) -> Result<(), SaveReloadErrorV1> {
    match current {
        RootLastLoadResultV1::New => Ok(()),
        RootLastLoadResultV1::Generation(loaded) => {
            if loaded
                .save_attempt_record()
                .is_some_and(|record| !record.writes_allowed())
            {
                return Err(SaveReloadErrorV1::GenerationFence(
                    "pending save-attempt sidecar blocks generation publication".to_owned(),
                ));
            }
            if !matches!(
                loaded.selection(),
                sxb_statestore::LoadedGenerationSelectionV1::Active
            ) {
                return Err(SaveReloadErrorV1::GenerationFence(
                    "read-only previous generation cannot be replaced".to_owned(),
                ));
            }
            let requested = assembly.part_set().generation_id();
            let existing = loaded.part_set().generation_id();
            if requested < existing {
                return Err(SaveReloadErrorV1::GenerationFence(format!(
                    "requested generation {requested} is older than active generation {existing}"
                )));
            }
            if requested > existing {
                return Ok(());
            }
            let exact_replay = loaded.root() == root
                && loaded.part_set() == assembly.part_set()
                && loaded.recovery() == recovery
                && loaded.save_attempt_text() == save_attempt_text;
            if exact_replay {
                Ok(())
            } else {
                Err(SaveReloadErrorV1::GenerationFence(format!(
                    "generation {requested} already exists with different immutable content"
                )))
            }
        }
        RootLastLoadResultV1::Decommissioned { .. } => Err(SaveReloadErrorV1::GenerationFence(
            "decommissioned root cannot be revived".to_owned(),
        )),
        RootLastLoadResultV1::OrphanReadOnly => Err(SaveReloadErrorV1::GenerationFence(
            "orphan generation evidence is read-only".to_owned(),
        )),
        RootLastLoadResultV1::MigrationRequiredReadOnly => Err(SaveReloadErrorV1::GenerationFence(
            "legacy migration state is read-only".to_owned(),
        )),
    }
}
