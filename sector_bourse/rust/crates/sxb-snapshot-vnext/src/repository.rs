//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/repository.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   在字节键值端口上发布唯一 manifest、稳定回读不可变 contents 块、提交 manifest 并回收无引用旧块。
//!
//! 边界与不变量：
//!   单 key 替换必须按整值原子语义工作，写入方必须串行化；contents 块一旦存在不得改写。
//!
//! 失败与恢复：
//!   块或 manifest 回读不稳定时回滚旧 manifest；提交前失败清理新孤儿块，提交后回收失败只报告而不否定已确认的新快照。
//!
//! 已知风险：
//!   端口不提供跨进程事务；并发 reader 可能在清理旧块前读到旧 manifest，真实宿主必须在单一保存栅栏内协调读写。
//!
//! 最近修改：2026-12-19 21:12:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::codec::{
    decode_content_block, decode_manifest_with_limits, encode_snapshot, verify_state_payload,
};
use crate::{
    SnapshotError, SnapshotErrorKind, SnapshotLimits, SnapshotManifest, SnapshotOptions,
    CONTENT_KEY_PREFIX, MANIFEST_KEY,
};
use std::collections::{BTreeMap, BTreeSet};

/// 单 key 整值原子替换的字节键值端口。
///
/// `put` 必须一次替换完整值，`remove` 必须删除完整 key，`get` 必须返回精确字节；
/// 存储实现不得把部分写入暴露给后续读取。调用方必须串行化写操作，并在读取时提供稳定快照。
pub trait SnapshotBlobStore {
    /// 返回当前全部物理 key。
    ///
    /// # 错误
    ///
    /// 返回实现相关诊断文本表示枚举失败。
    fn keys(&mut self) -> Result<Vec<String>, String>;

    /// 读取一个物理 key 的精确字节。
    ///
    /// # 错误
    ///
    /// 返回实现相关诊断文本表示读取失败。
    fn get(&mut self, key: &str) -> Result<Option<Vec<u8>>, String>;

    /// 原子替换一个物理 key 的完整字节值。
    ///
    /// # 错误
    ///
    /// 返回实现相关诊断文本表示替换失败。
    fn put(&mut self, key: &str, value: &[u8]) -> Result<(), String>;

    /// 删除一个物理 key。
    ///
    /// # 错误
    ///
    /// 返回实现相关诊断文本表示删除失败。
    fn remove(&mut self, key: &str) -> Result<(), String>;
}

/// 仅用于核心契约和故障注入测试的内存字节存储。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct MemorySnapshotStore {
    entries: BTreeMap<String, Vec<u8>>,
}

impl MemorySnapshotStore {
    /// 创建空存储。
    #[must_use]
    pub const fn new() -> Self {
        Self {
            entries: BTreeMap::new(),
        }
    }

    /// 返回物理 key 数量。
    #[must_use]
    pub fn len(&self) -> usize {
        self.entries.len()
    }

    /// 判断存储是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// 只读查看一个物理 key 的当前值。
    #[must_use]
    pub fn value(&self, key: &str) -> Option<&[u8]> {
        self.entries.get(key).map(Vec::as_slice)
    }
}

impl SnapshotBlobStore for MemorySnapshotStore {
    fn keys(&mut self) -> Result<Vec<String>, String> {
        Ok(self.entries.keys().cloned().collect())
    }

    fn get(&mut self, key: &str) -> Result<Option<Vec<u8>>, String> {
        Ok(self.entries.get(key).cloned())
    }

    fn put(&mut self, key: &str, value: &[u8]) -> Result<(), String> {
        self.entries.insert(key.to_owned(), value.to_vec());
        Ok(())
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        self.entries.remove(key);
        Ok(())
    }
}

/// 提交后块回收结果；失败项不会撤销已经确认的新 manifest。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CleanupReport {
    removed_block_keys: Vec<String>,
    failures: Vec<String>,
}

impl CleanupReport {
    /// 返回已删除的无引用块 key。
    #[must_use]
    pub fn removed_block_keys(&self) -> &[String] {
        &self.removed_block_keys
    }

    /// 返回枚举或删除失败的诊断文本。
    #[must_use]
    pub fn failures(&self) -> &[String] {
        &self.failures
    }

    /// 判断全部无引用块是否已经回收。
    #[must_use]
    pub fn is_complete(&self) -> bool {
        self.failures.is_empty()
    }
}

/// 已确认的新快照发布结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublishedSnapshot {
    manifest: SnapshotManifest,
    manifest_bytes: Vec<u8>,
    cleanup: CleanupReport,
}

impl PublishedSnapshot {
    /// 返回已提交的版本化 envelope。
    #[must_use]
    pub const fn manifest(&self) -> &SnapshotManifest {
        &self.manifest
    }

    /// 返回已提交 manifest 的稳定物理字节。
    #[must_use]
    pub fn manifest_bytes(&self) -> &[u8] {
        &self.manifest_bytes
    }

    /// 返回 manifest 切换后的块回收结果。
    #[must_use]
    pub const fn cleanup(&self) -> &CleanupReport {
        &self.cleanup
    }
}

/// 一次严格校验后的恢复结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OpenedSnapshot {
    manifest: SnapshotManifest,
    payload: Vec<u8>,
}

impl OpenedSnapshot {
    /// 返回恢复所用的版本化 envelope。
    #[must_use]
    pub const fn manifest(&self) -> &SnapshotManifest {
        &self.manifest
    }

    /// 返回完整重建并校验过的状态字节。
    #[must_use]
    pub fn payload(&self) -> &[u8] {
        &self.payload
    }
}

/// 在字节键值端口上执行单 manifest 快照发布、恢复与清理的无状态入口。
pub struct SnapshotRepository;

impl SnapshotRepository {
    /// 编码并发布一份完整新快照。
    ///
    /// 新 contents 块全部稳定回读后才会替换 manifest。manifest 替换失败时尝试恢复旧值；
    /// 只有稳定读到新 manifest 才返回成功，提交后回收错误记录在结果中而不再返回整体失败。
    ///
    /// # 错误
    ///
    /// 输入、上限、碰撞、缺失、回读或提交无法证明旧/新完整快照时返回对应错误。
    pub fn publish<S>(
        store: &mut S,
        core_build_id: &str,
        payload: &[u8],
        options: SnapshotOptions,
    ) -> Result<PublishedSnapshot, SnapshotError>
    where
        S: SnapshotBlobStore + ?Sized,
    {
        let encoded = encode_snapshot(core_build_id, payload, options)?;
        let previous_manifest_bytes = stable_get(store, MANIFEST_KEY)?;
        let previous_manifest = match previous_manifest_bytes.as_deref() {
            Some(bytes) => Some(decode_manifest_with_limits(bytes, options.limits())?),
            None => None,
        };
        let previous_keys = previous_manifest
            .as_ref()
            .map(referenced_block_keys)
            .unwrap_or_default();

        let mut newly_written = Vec::new();
        for block in encoded.blocks() {
            match ensure_content_block(store, block.key(), block.bytes()) {
                Ok(true) => newly_written.push(block.key().to_owned()),
                Ok(false) => {}
                Err(failure) => {
                    cleanup_newly_written(store, &newly_written, &previous_keys);
                    return Err(failure);
                }
            }
        }

        if let Err(failure) = commit_manifest(
            store,
            encoded.manifest_bytes(),
            previous_manifest_bytes.as_deref(),
        ) {
            if failure.kind() != SnapshotErrorKind::RecoveryRequired {
                cleanup_newly_written(store, &newly_written, &previous_keys);
            }
            return Err(failure);
        }

        let cleanup = cleanup_unreferenced(store, encoded.manifest());
        Ok(PublishedSnapshot {
            manifest: encoded.manifest().clone(),
            manifest_bytes: encoded.manifest_bytes().to_vec(),
            cleanup,
        })
    }

    /// 稳定读取当前 manifest 与全部引用块并完整恢复状态。
    ///
    /// # 错误
    ///
    /// manifest 缺失或损坏、块缺失或哈希不符、解压越界以及状态哈希不符时 fail closed。
    pub fn reopen<S>(store: &mut S, limits: SnapshotLimits) -> Result<OpenedSnapshot, SnapshotError>
    where
        S: SnapshotBlobStore + ?Sized,
    {
        let manifest_bytes = stable_get(store, MANIFEST_KEY)?.ok_or_else(|| {
            SnapshotError::new(
                SnapshotErrorKind::MissingManifest,
                "snapshot manifest key is absent",
            )
        })?;
        let manifest = decode_manifest_with_limits(&manifest_bytes, limits)?;
        let declared_payload_len = usize::try_from(manifest.payload_len()).map_err(|_| {
            SnapshotError::new(
                SnapshotErrorKind::LimitExceeded,
                "declared payload length does not fit usize",
            )
        })?;

        let mut payload = Vec::new();
        for descriptor in manifest.chunks() {
            let key = descriptor.content_key();
            let block = stable_get(store, &key)?.ok_or_else(|| {
                SnapshotError::new(
                    SnapshotErrorKind::MissingChunk,
                    format!("referenced content block is missing: {key}"),
                )
            })?;
            let raw = decode_content_block(&block, descriptor, limits)?;
            let next_len = payload.len().checked_add(raw.len()).ok_or_else(|| {
                SnapshotError::new(
                    SnapshotErrorKind::PayloadLengthMismatch,
                    "reconstructed payload length overflows usize",
                )
            })?;
            if next_len > declared_payload_len {
                return Err(SnapshotError::new(
                    SnapshotErrorKind::PayloadLengthMismatch,
                    "reconstructed payload exceeds manifest declaration",
                ));
            }
            payload.extend_from_slice(&raw);
        }
        verify_state_payload(&manifest, &payload)?;
        Ok(OpenedSnapshot { manifest, payload })
    }

    /// 删除当前 manifest 未引用的全部 contents 块，并返回逐项结果。
    ///
    /// 该方法可在提交后重复调用；任何枚举或删除失败都会保留在新报告内。
    pub fn cleanup_unreferenced<S>(store: &mut S, manifest: &SnapshotManifest) -> CleanupReport
    where
        S: SnapshotBlobStore + ?Sized,
    {
        cleanup_unreferenced(store, manifest)
    }
}

fn ensure_content_block<S>(store: &mut S, key: &str, expected: &[u8]) -> Result<bool, SnapshotError>
where
    S: SnapshotBlobStore + ?Sized,
{
    match stable_get(store, key)? {
        Some(existing) => {
            if existing.as_slice() != expected {
                return Err(SnapshotError::new(
                    SnapshotErrorKind::ContentCollision,
                    format!("existing immutable content differs at key {key}"),
                ));
            }
            stable_exact(store, key, expected)?;
            Ok(false)
        }
        None => {
            let put_failure = store.put(key, expected).err();
            match stable_exact(store, key, expected) {
                Ok(()) => Ok(true),
                Err(readback_failure) => match put_failure {
                    Some(diagnostic) => Err(SnapshotError::new(
                        SnapshotErrorKind::StoreFailure,
                        format!(
                            "content put failed for {key}: {diagnostic}; readback then failed: {}",
                            readback_failure.diagnostic()
                        ),
                    )),
                    None => Err(readback_failure),
                },
            }
        }
    }
}

fn commit_manifest<S>(
    store: &mut S,
    new_bytes: &[u8],
    previous_bytes: Option<&[u8]>,
) -> Result<(), SnapshotError>
where
    S: SnapshotBlobStore + ?Sized,
{
    let put_failure = store.put(MANIFEST_KEY, new_bytes).err();
    let first_observation = stable_get(store, MANIFEST_KEY);

    match &first_observation {
        Ok(Some(observed)) if observed.as_slice() == new_bytes => return Ok(()),
        Ok(observed) if observed.as_deref() == previous_bytes => {
            return Err(match put_failure {
                Some(diagnostic) => store_failure("manifest put", MANIFEST_KEY, diagnostic),
                None => SnapshotError::new(
                    SnapshotErrorKind::ReadbackMismatch,
                    "manifest put reported success but stable readback kept the old value",
                ),
            });
        }
        _ => {}
    }

    let initial_error = match put_failure {
        Some(diagnostic) => store_failure("manifest put", MANIFEST_KEY, diagnostic),
        None => match &first_observation {
            Ok(_) => SnapshotError::new(
                SnapshotErrorKind::ReadbackMismatch,
                "stable manifest readback differs from both old and new values",
            ),
            Err(failure) => failure.clone(),
        },
    };

    let restore_failure = restore_manifest(store, previous_bytes);
    let second_observation = stable_get(store, MANIFEST_KEY);
    match &second_observation {
        Ok(observed) if observed.as_deref() == previous_bytes => Err(initial_error),
        Ok(Some(observed)) if observed.as_slice() == new_bytes => Ok(()),
        Ok(_) => Err(SnapshotError::new(
            SnapshotErrorKind::RecoveryRequired,
            recovery_diagnostic(
                "manifest rollback ended at neither old nor new exact bytes",
                restore_failure.as_deref(),
                second_observation.as_ref().err(),
            ),
        )),
        Err(failure) => Err(SnapshotError::new(
            SnapshotErrorKind::RecoveryRequired,
            recovery_diagnostic(
                failure.diagnostic(),
                restore_failure.as_deref(),
                Some(failure),
            ),
        )),
    }
}

fn restore_manifest<S>(store: &mut S, previous_bytes: Option<&[u8]>) -> Option<String>
where
    S: SnapshotBlobStore + ?Sized,
{
    match previous_bytes {
        Some(previous) => store.put(MANIFEST_KEY, previous).err(),
        None => store.remove(MANIFEST_KEY).err(),
    }
}

fn recovery_diagnostic(
    primary: &str,
    restore_failure: Option<&str>,
    readback_failure: Option<&SnapshotError>,
) -> String {
    let mut diagnostic = primary.to_owned();
    if let Some(restore) = restore_failure {
        diagnostic.push_str("; restore failed: ");
        diagnostic.push_str(restore);
    }
    if let Some(readback) = readback_failure {
        diagnostic.push_str("; readback failed: ");
        diagnostic.push_str(readback.diagnostic());
    }
    diagnostic
}

fn cleanup_newly_written<S>(
    store: &mut S,
    newly_written: &[String],
    protected_keys: &BTreeSet<String>,
) where
    S: SnapshotBlobStore + ?Sized,
{
    for key in newly_written {
        if !protected_keys.contains(key) {
            let _ = store.remove(key);
        }
    }
}

fn cleanup_unreferenced<S>(store: &mut S, manifest: &SnapshotManifest) -> CleanupReport
where
    S: SnapshotBlobStore + ?Sized,
{
    let referenced = referenced_block_keys(manifest);
    let mut report = CleanupReport::default();
    let keys = match store.keys() {
        Ok(keys) => keys,
        Err(diagnostic) => {
            report
                .failures
                .push(format!("failed to enumerate snapshot keys: {diagnostic}"));
            return report;
        }
    };

    for key in BTreeSet::from_iter(keys) {
        if !key.starts_with(CONTENT_KEY_PREFIX) || referenced.contains(&key) {
            continue;
        }
        match store.remove(&key) {
            Ok(()) => report.removed_block_keys.push(key),
            Err(diagnostic) => report.failures.push(format!(
                "failed to remove unreferenced block {key}: {diagnostic}"
            )),
        }
    }
    report
}

fn referenced_block_keys(manifest: &SnapshotManifest) -> BTreeSet<String> {
    manifest
        .chunks()
        .iter()
        .map(|descriptor| descriptor.content_key())
        .collect()
}

fn stable_get<S>(store: &mut S, key: &str) -> Result<Option<Vec<u8>>, SnapshotError>
where
    S: SnapshotBlobStore + ?Sized,
{
    let first = store
        .get(key)
        .map_err(|diagnostic| store_failure("get", key, diagnostic))?;
    let second = store
        .get(key)
        .map_err(|diagnostic| store_failure("get", key, diagnostic))?;
    if first != second {
        return Err(SnapshotError::new(
            SnapshotErrorKind::UnstableReadback,
            format!("two consecutive reads differ for key {key}"),
        ));
    }
    Ok(first)
}

fn stable_exact<S>(store: &mut S, key: &str, expected: &[u8]) -> Result<(), SnapshotError>
where
    S: SnapshotBlobStore + ?Sized,
{
    match stable_get(store, key)? {
        Some(observed) if observed.as_slice() == expected => Ok(()),
        Some(_) => Err(SnapshotError::new(
            SnapshotErrorKind::ReadbackMismatch,
            format!("stable readback differs from expected bytes at key {key}"),
        )),
        None => Err(SnapshotError::new(
            SnapshotErrorKind::ReadbackMismatch,
            format!("stable readback found no value at key {key}"),
        )),
    }
}

fn store_failure(operation: &str, key: &str, diagnostic: String) -> SnapshotError {
    SnapshotError::new(
        SnapshotErrorKind::StoreFailure,
        format!("{operation} failed for key {key}: {diagnostic}"),
    )
}
