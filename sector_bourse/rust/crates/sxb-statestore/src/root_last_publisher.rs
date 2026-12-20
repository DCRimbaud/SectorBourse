//! 在文本映射端口上执行根最后写入计划并验证精确回读。
//!
//! 发布器先快照所有旧值，按计划写入并在失败时逆序恢复；根必须是最后一次业务写入。写失败、
//! 回读不一致或连续根读取不稳定时返回结构化失败；恢复无法证明完整时返回需要恢复，禁止继续写。
//!
//! 端口实现必须保序、原样存取且不得合成缺失键。本模块不访问游戏映射、文件、JNI 或进程全局
//! 状态，调用方仍须持有业务写入屏障并负责真实存档和跨进程崩溃恢复。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use super::root_publication_plan::{
    GenerationRootPublicationPlanV1, PublicationWriteKindV1, PublicationWriteV1,
};
use std::collections::BTreeMap;
use std::fmt::{Display, Formatter};

const ROOT_KEY: &str = "sector_bourse.root";

/// Mutable 文本-map port 使用由内存中根最后写入 publisher。
///
/// Implementations 必须不 reorder 写入, normalize 文本, 或 silently synthesize 缺失键。
pub trait PublicationTextStoreV1 {
    /// Lists 一个精确当前键快照。
    ///
    /// # 错误
    ///
    /// 返回 implementation-defined 诊断文本当键 enumeration 不可为已证明。
    fn keys(&mut self) -> Result<Vec<String>, String>;

    /// 读取一个精确值, 或 absence。
    ///
    /// # 错误
    ///
    /// 返回 implementation-defined 诊断文本当读取不可为已证明。
    fn get(&mut self, key: &str) -> Result<Option<String>, String>;

    /// 写入一个精确键/值 pair。
    ///
    /// # 错误
    ///
    /// 写入无法确认时，返回由实现定义的诊断文本。
    fn put(&mut self, key: &str, value: &str) -> Result<(), String>;

    /// 移除一个键当回滚恢复 previously 缺失值。
    ///
    /// # 错误
    ///
    /// 删除无法确认时，返回由实现定义的诊断文本。
    fn remove(&mut self, key: &str) -> Result<(), String>;
}

impl PublicationTextStoreV1 for BTreeMap<String, String> {
    fn keys(&mut self) -> Result<Vec<String>, String> {
        Ok(BTreeMap::keys(self).cloned().collect())
    }

    fn get(&mut self, key: &str) -> Result<Option<String>, String> {
        Ok(BTreeMap::get(self, key).cloned())
    }

    fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
        self.insert(key.to_owned(), value.to_owned());
        Ok(())
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        self.remove(key);
        Ok(())
    }
}

/// 稳定失败类别用于一个根最后写入发布尝试。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RootPublicationFailureCodeV1 {
    /// 任意写入开始前，尚未捕获所有旧值。
    PreflightRead,
    /// 一个 planned 键写入失败。
    Write,
    /// 根或载荷回读未不 match 计划。
    ReadbackMismatch,
    /// 两个 immediate 根读取返回不同值。
    UnstableReadback,
    /// Reverse-订单 restoration 未不完整地完整。
    RecoveryRequired,
}

/// 发布失败后映射处于已恢复、未触碰或恢复受阻三种状态之一。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicationRollbackStatusV1 {
    /// 尚未开始写入，因此不需要回滚。
    NotNeeded,
    /// 每个已触碰键都恢复了精确的先前存在状态和文本。
    Restored,
    /// 至少一个已触碰键未能确认恢复，写入必须继续保持关闭。
    RecoveryRequired,
}

/// 不可变失败证据用于一个发布尝试。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RootPublicationFailureV1 {
    code: RootPublicationFailureCodeV1,
    diagnostic: String,
    rollback_status: PublicationRollbackStatusV1,
}

impl RootPublicationFailureV1 {
    /// 返回稳定失败类别。
    #[must_use]
    pub const fn code(&self) -> RootPublicationFailureCodeV1 {
        self.code
    }

    /// 返回有界 implementation 诊断。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }

    /// 返回 restoration 状态。
    #[must_use]
    pub const fn rollback_status(&self) -> PublicationRollbackStatusV1 {
        self.rollback_status
    }
}

impl Display for RootPublicationFailureV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{:?} ({:?}): {}",
            self.code, self.rollback_status, self.diagnostic
        )
    }
}

impl std::error::Error for RootPublicationFailureV1 {}

/// 根最后写入发布的已确认结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublishedRootV1 {
    root_commit_id: String,
    write_count: usize,
}

impl PublishedRootV1 {
    /// 返回已确认根提交身份。
    #[must_use]
    pub fn root_commit_id(&self) -> &str {
        &self.root_commit_id
    }

    /// 返回编号的精确写入 performed。
    #[must_use]
    pub const fn write_count(&self) -> usize {
        self.write_count
    }
}

/// 执行冻结的七次写入根最后发布计划的无状态执行器。
pub struct RootLastPublisherV1;

impl RootLastPublisherV1 {
    /// 执行一个计划并验证精确回读。
    ///
    /// # 错误
    ///
    /// 预读、写入或回读不变量失败时返回回滚证据。无法确认精确恢复先前状态时，结果会明确标记
    /// 为需要恢复。
    pub fn publish(
        plan: &GenerationRootPublicationPlanV1,
        store: &mut dyn PublicationTextStoreV1,
    ) -> Result<PublishedRootV1, RootPublicationFailureV1> {
        let previous = snapshot_previous(plan.writes(), store)?;
        for write in plan.writes() {
            if let Err(diagnostic) = store.put(write.key(), write.text()) {
                return Err(rollback_failure(
                    RootPublicationFailureCodeV1::Write,
                    format!("write failed for {}: {}", write.key(), diagnostic),
                    plan.writes(),
                    &previous,
                    store,
                ));
            }
        }
        if let Err((code, diagnostic)) = verify_exact_readback(plan, store) {
            return Err(rollback_failure(
                code,
                diagnostic,
                plan.writes(),
                &previous,
                store,
            ));
        }
        Ok(PublishedRootV1 {
            root_commit_id: plan.root_commit_id().to_owned(),
            write_count: plan.writes().len(),
        })
    }
}

fn snapshot_previous(
    writes: &[PublicationWriteV1],
    store: &mut dyn PublicationTextStoreV1,
) -> Result<Vec<Option<String>>, RootPublicationFailureV1> {
    let mut previous = Vec::with_capacity(writes.len());
    for write in writes {
        match store.get(write.key()) {
            Ok(value) => previous.push(value),
            Err(diagnostic) => {
                return Err(RootPublicationFailureV1 {
                    code: RootPublicationFailureCodeV1::PreflightRead,
                    diagnostic: format!(
                        "preflight read failed for {}: {}",
                        write.key(),
                        diagnostic
                    ),
                    rollback_status: PublicationRollbackStatusV1::NotNeeded,
                });
            }
        }
    }
    Ok(previous)
}

fn verify_exact_readback(
    plan: &GenerationRootPublicationPlanV1,
    store: &mut dyn PublicationTextStoreV1,
) -> Result<(), (RootPublicationFailureCodeV1, String)> {
    for write in plan.writes() {
        let observed = store.get(write.key()).map_err(|diagnostic| {
            (
                RootPublicationFailureCodeV1::ReadbackMismatch,
                format!("readback failed for {}: {}", write.key(), diagnostic),
            )
        })?;
        if observed.as_deref() != Some(write.text()) {
            return Err((
                RootPublicationFailureCodeV1::ReadbackMismatch,
                format!("readback differs for {}", write.key()),
            ));
        }
    }
    for write in plan.writes().iter().filter(|write| {
        matches!(
            write.kind(),
            PublicationWriteKindV1::SaveAttemptSidecar | PublicationWriteKindV1::Recovery
        )
    }) {
        let first = store.get(write.key()).map_err(|diagnostic| {
            (
                RootPublicationFailureCodeV1::ReadbackMismatch,
                format!(
                    "first auxiliary readback failed for {}: {diagnostic}",
                    write.key()
                ),
            )
        })?;
        let second = store.get(write.key()).map_err(|diagnostic| {
            (
                RootPublicationFailureCodeV1::ReadbackMismatch,
                format!(
                    "second auxiliary readback failed for {}: {diagnostic}",
                    write.key()
                ),
            )
        })?;
        if first != second {
            return Err((
                RootPublicationFailureCodeV1::UnstableReadback,
                format!("two auxiliary reads differ for {}", write.key()),
            ));
        }
        if first.as_deref() != Some(write.text()) {
            return Err((
                RootPublicationFailureCodeV1::ReadbackMismatch,
                format!("stable auxiliary readback differs for {}", write.key()),
            ));
        }
    }

    let expected_root = plan
        .writes()
        .iter()
        .find(|write| write.kind() == PublicationWriteKindV1::Root)
        .map(PublicationWriteV1::text)
        .ok_or_else(|| {
            (
                RootPublicationFailureCodeV1::ReadbackMismatch,
                "publication plan has no root write".to_owned(),
            )
        })?;
    let first = store.get(ROOT_KEY).map_err(|diagnostic| {
        (
            RootPublicationFailureCodeV1::ReadbackMismatch,
            format!("first root readback failed: {diagnostic}"),
        )
    })?;
    let second = store.get(ROOT_KEY).map_err(|diagnostic| {
        (
            RootPublicationFailureCodeV1::ReadbackMismatch,
            format!("second root readback failed: {diagnostic}"),
        )
    })?;
    if first != second {
        return Err((
            RootPublicationFailureCodeV1::UnstableReadback,
            "two immediate root reads differ".to_owned(),
        ));
    }
    if first.as_deref() != Some(expected_root) {
        return Err((
            RootPublicationFailureCodeV1::ReadbackMismatch,
            "stable root readback differs from the planned root".to_owned(),
        ));
    }
    Ok(())
}

fn rollback_failure(
    code: RootPublicationFailureCodeV1,
    diagnostic: String,
    writes: &[PublicationWriteV1],
    previous: &[Option<String>],
    store: &mut dyn PublicationTextStoreV1,
) -> RootPublicationFailureV1 {
    let mut rollback_errors = Vec::new();
    for (write, prior) in writes.iter().zip(previous.iter()).rev() {
        let result = match prior {
            Some(value) => store.put(write.key(), value),
            None => store.remove(write.key()),
        };
        if let Err(failure) = result {
            rollback_errors.push(format!("{}: {}", write.key(), failure));
        }
    }
    for (write, prior) in writes.iter().zip(previous.iter()) {
        let first = match store.get(write.key()) {
            Ok(value) => value,
            Err(failure) => {
                rollback_errors.push(format!(
                    "{}: rollback read failed: {}",
                    write.key(),
                    failure
                ));
                continue;
            }
        };
        let second = match store.get(write.key()) {
            Ok(value) => value,
            Err(failure) => {
                rollback_errors.push(format!(
                    "{}: second rollback read failed: {}",
                    write.key(),
                    failure
                ));
                continue;
            }
        };
        if first != second {
            rollback_errors.push(format!("{}: unstable rollback readback", write.key()));
        } else if first.as_deref() != prior.as_deref() {
            rollback_errors.push(format!(
                "{}: rollback readback differs from previous state",
                write.key()
            ));
        }
    }
    if rollback_errors.is_empty() {
        RootPublicationFailureV1 {
            code,
            diagnostic,
            rollback_status: PublicationRollbackStatusV1::Restored,
        }
    } else {
        RootPublicationFailureV1 {
            code: RootPublicationFailureCodeV1::RecoveryRequired,
            diagnostic: format!(
                "{}; rollback failed: {}",
                diagnostic,
                rollback_errors.join(" | ")
            ),
            rollback_status: PublicationRollbackStatusV1::RecoveryRequired,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_root, GenerationPartSetV1, GenerationRootPublicationPlanV1, PublicationRecoveryV1,
        PublicationSaveAttemptSidecarV1, RecoveryRef, RootEnvelope,
    };
    use sxb_types::GenerationId;

    const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");

    #[test]
    fn publishes_all_seven_writes_and_verifies_root() -> Result<(), Box<dyn std::error::Error>> {
        let plan = publication_plan()?;
        let mut store = BTreeMap::new();
        let published = RootLastPublisherV1::publish(&plan, &mut store)?;
        assert_eq!(published.write_count(), 7);
        assert_eq!(published.root_commit_id(), plan.root_commit_id());
        assert_eq!(store.len(), 7);
        assert_eq!(
            store.get(ROOT_KEY).map(String::as_str),
            plan.writes().last().map(PublicationWriteV1::text)
        );
        Ok(())
    }

    #[test]
    fn publishes_optional_recovery_before_root() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, recovery) = publication_plan_with_recovery()?;
        assert_eq!(plan.writes().len(), 8);
        let mut store = BTreeMap::new();
        let published = RootLastPublisherV1::publish(&plan, &mut store)?;
        assert_eq!(published.write_count(), 8);
        assert_eq!(
            store.get("sector_bourse.recovery").map(String::as_str),
            Some(recovery.text())
        );
        assert_eq!(
            store.get(ROOT_KEY).map(String::as_str),
            plan.writes().last().map(PublicationWriteV1::text)
        );
        Ok(())
    }

    #[test]
    fn publishes_sidecar_and_recovery_in_java_order() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, recovery, sidecar) = publication_plan_with_all_auxiliaries()?;
        assert_eq!(plan.writes().len(), 9);
        assert_eq!(
            plan.writes()[0].kind(),
            PublicationWriteKindV1::SaveAttemptSidecar
        );
        assert_eq!(plan.writes()[7].kind(), PublicationWriteKindV1::Recovery);
        assert_eq!(plan.writes()[8].kind(), PublicationWriteKindV1::Root);
        let mut store = BTreeMap::new();
        let published = RootLastPublisherV1::publish(&plan, &mut store)?;
        assert_eq!(published.write_count(), 9);
        assert_eq!(
            store.get("sector_bourse.save_attempt").map(String::as_str),
            Some(sidecar.text())
        );
        assert_eq!(
            store.get("sector_bourse.recovery").map(String::as_str),
            Some(recovery.text())
        );
        Ok(())
    }

    #[test]
    fn unstable_sidecar_readback_rolls_back_the_generation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (plan, _, _) = publication_plan_with_all_auxiliaries()?;
        let mut store = FaultStore::new(BTreeMap::new());
        store.corrupt_sidecar_third_read = true;
        let failure = expect_failure(RootLastPublisherV1::publish(&plan, &mut store))?;
        assert_eq!(
            failure.code(),
            RootPublicationFailureCodeV1::UnstableReadback
        );
        assert_eq!(
            failure.rollback_status(),
            PublicationRollbackStatusV1::Restored
        );
        assert!(store.values.is_empty());
        Ok(())
    }

    #[test]
    fn write_failure_restores_every_touched_key() -> Result<(), Box<dyn std::error::Error>> {
        let plan = publication_plan()?;
        let mut values = BTreeMap::new();
        values.insert(plan.writes()[2].key().to_owned(), "old-value".to_owned());
        values.insert(ROOT_KEY.to_owned(), "old-root".to_owned());
        let mut store = FaultStore::new(values);
        store.fail_put_at = Some(5);

        let failure = expect_failure(RootLastPublisherV1::publish(&plan, &mut store))?;
        assert_eq!(failure.code(), RootPublicationFailureCodeV1::Write);
        assert_eq!(
            failure.rollback_status(),
            PublicationRollbackStatusV1::Restored
        );
        assert_eq!(
            store.values.get(plan.writes()[2].key()).map(String::as_str),
            Some("old-value")
        );
        assert_eq!(
            store.values.get(ROOT_KEY).map(String::as_str),
            Some("old-root")
        );
        Ok(())
    }

    #[test]
    fn corrupted_root_readback_rolls_back_the_generation() -> Result<(), Box<dyn std::error::Error>>
    {
        let plan = publication_plan()?;
        let mut store = FaultStore::new(BTreeMap::new());
        store.corrupt_root_reads = true;

        let failure = expect_failure(RootLastPublisherV1::publish(&plan, &mut store))?;
        assert_eq!(
            failure.code(),
            RootPublicationFailureCodeV1::ReadbackMismatch
        );
        assert_eq!(
            failure.rollback_status(),
            PublicationRollbackStatusV1::Restored
        );
        assert!(store.values.is_empty());
        Ok(())
    }

    #[test]
    fn rollback_failure_returns_recovery_required() -> Result<(), Box<dyn std::error::Error>> {
        let plan = publication_plan()?;
        let mut store = FaultStore::new(BTreeMap::new());
        store.fail_put_at = Some(2);
        store.fail_remove_at = Some(1);

        let failure = expect_failure(RootLastPublisherV1::publish(&plan, &mut store))?;
        assert_eq!(
            failure.code(),
            RootPublicationFailureCodeV1::RecoveryRequired
        );
        assert_eq!(
            failure.rollback_status(),
            PublicationRollbackStatusV1::RecoveryRequired
        );
        Ok(())
    }

    fn expect_failure(
        result: Result<PublishedRootV1, RootPublicationFailureV1>,
    ) -> Result<RootPublicationFailureV1, Box<dyn std::error::Error>> {
        match result {
            Ok(_) => Err("publication unexpectedly succeeded".into()),
            Err(failure) => Ok(failure),
        }
    }

    fn publication_plan() -> Result<GenerationRootPublicationPlanV1, Box<dyn std::error::Error>> {
        let set = runtime_part_set()?;
        let root = root_for(&set, None)?;
        Ok(GenerationRootPublicationPlanV1::new(&set, &root)?)
    }

    fn publication_plan_with_recovery(
    ) -> Result<(GenerationRootPublicationPlanV1, PublicationRecoveryV1), Box<dyn std::error::Error>>
    {
        let set = runtime_part_set()?;
        let recovery = PublicationRecoveryV1::new(
            "{\"recovery_schema_version\":1,\"payload\":\"exact\"}".into(),
        )?;
        let root = root_for(&set, Some(&recovery))?;
        Ok((
            GenerationRootPublicationPlanV1::new_with_recovery(&set, &root, Some(&recovery))?,
            recovery,
        ))
    }

    fn publication_plan_with_all_auxiliaries() -> Result<
        (
            GenerationRootPublicationPlanV1,
            PublicationRecoveryV1,
            PublicationSaveAttemptSidecarV1,
        ),
        Box<dyn std::error::Error>,
    > {
        let set = runtime_part_set()?;
        let recovery = PublicationRecoveryV1::new(
            "{\"recovery_schema_version\":1,\"payload\":\"exact\"}".into(),
        )?;
        let sidecar = PublicationSaveAttemptSidecarV1::new(
            "{\"schema_version\":1,\"attempt_id\":\"save-attempt-7\"}".to_owned(),
            |_| Ok(()),
        )?;
        let root = root_for(&set, Some(&recovery))?;
        Ok((
            GenerationRootPublicationPlanV1::new_with_auxiliary(
                &set,
                &root,
                Some(&recovery),
                Some(&sidecar),
            )?,
            recovery,
            sidecar,
        ))
    }

    fn runtime_part_set() -> Result<GenerationPartSetV1, Box<dyn std::error::Error>> {
        let parts = BTreeMap::from([
            (
                crate::GenerationDomain::Accounts,
                "{\"payload\":\"accounts\"}".to_owned(),
            ),
            (
                crate::GenerationDomain::Companies,
                "{\"payload\":\"公司🙂\"}".to_owned(),
            ),
            (
                crate::GenerationDomain::Corporate,
                "{\"payload\":\"corporate\"}".to_owned(),
            ),
            (
                crate::GenerationDomain::History,
                "{\"payload\":\"history\"}".to_owned(),
            ),
            (
                crate::GenerationDomain::Journal,
                "{\"payload\":\"journal\"}".to_owned(),
            ),
            (
                crate::GenerationDomain::Market,
                "{\"payload\":\"market\"}".to_owned(),
            ),
        ]);
        Ok(GenerationPartSetV1::new(
            GenerationId::parse("0000000007")?,
            parts,
        )?)
    }

    fn root_for(
        set: &GenerationPartSetV1,
        recovery: Option<&PublicationRecoveryV1>,
    ) -> Result<RootEnvelope, Box<dyn std::error::Error>> {
        let required_root = decode_root(ROOT_JSON.trim_end_matches(['\r', '\n']))?;
        let recovery_ref = match recovery {
            Some(value) => Some(RecoveryRef::create(
                value.schema_version(),
                value.sha256_utf8().to_owned(),
            )?),
            None => None,
        };
        Ok(RootEnvelope::draft(
            required_root.root_schema_version(),
            5,
            1,
            1,
            12,
            required_root.metadata().clone(),
            Some(set.build_manifest("save-attempt-7".to_owned())?),
            required_root.previous_generation().cloned(),
            recovery_ref,
            None,
        )?
        .bind_root_commit_id()?)
    }

    struct FaultStore {
        values: BTreeMap<String, String>,
        put_count: usize,
        fail_put_at: Option<usize>,
        remove_count: usize,
        fail_remove_at: Option<usize>,
        corrupt_root_reads: bool,
        corrupt_sidecar_third_read: bool,
        present_sidecar_reads: usize,
    }

    impl FaultStore {
        fn new(values: BTreeMap<String, String>) -> Self {
            Self {
                values,
                put_count: 0,
                fail_put_at: None,
                remove_count: 0,
                fail_remove_at: None,
                corrupt_root_reads: false,
                corrupt_sidecar_third_read: false,
                present_sidecar_reads: 0,
            }
        }
    }

    impl PublicationTextStoreV1 for FaultStore {
        fn keys(&mut self) -> Result<Vec<String>, String> {
            Ok(self.values.keys().cloned().collect())
        }

        fn get(&mut self, key: &str) -> Result<Option<String>, String> {
            if self.corrupt_root_reads && key == ROOT_KEY && self.values.contains_key(key) {
                return Ok(Some("{}".to_owned()));
            }
            if self.corrupt_sidecar_third_read
                && key == "sector_bourse.save_attempt"
                && self.values.contains_key(key)
            {
                self.present_sidecar_reads = self.present_sidecar_reads.saturating_add(1);
                if self.present_sidecar_reads == 3 {
                    return Ok(Some("changed-sidecar".to_owned()));
                }
            }
            Ok(self.values.get(key).cloned())
        }

        fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
            self.put_count = self.put_count.saturating_add(1);
            if self.fail_put_at == Some(self.put_count) {
                self.values
                    .insert(key.to_owned(), "ambiguous-write".to_owned());
                return Err("injected put failure".to_owned());
            }
            self.values.insert(key.to_owned(), value.to_owned());
            Ok(())
        }

        fn remove(&mut self, key: &str) -> Result<(), String> {
            self.remove_count = self.remove_count.saturating_add(1);
            if self.fail_remove_at == Some(self.remove_count) {
                return Err("injected remove failure".to_owned());
            }
            self.values.remove(key);
            Ok(())
        }
    }
}
