//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/src/store.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   实现 incident 包目录的原子发布、索引提交、配额轮转、崩溃恢复和稳定读取。
//!
//! 边界与不变量：
//!   根目录只创建固定索引、固定包临时文件、固定索引临时文件和派生名称的不可变包文件；
//!   包必须先稳定回读并 rename 且完成目录同步，索引才可提交，内存索引只在索引完整回读后
//!   更新；轮转在索引提交后删除旧包。存在已提交索引时，恢复删除未引用包与临时文件；
//!   索引缺失但仍有派生包文件时无法判定提交归属，必须保留文件并明确失败。
//!
//! 失败语义：
//!   提交前失败保留旧索引；提交后清理失败返回明确删除/同步错误并标记待恢复；
//!   失败路径不执行递归写日志，包/索引/文件系统错误按原阶段直接返回，绝不 panic。
//!
//! 已知风险：
//!   临时文件采用单 owner 固定名，不支持多个写者并发打开同一目录；固定容量只约束诊断
//!   历史配额，不会截断 incident 包或业务状态。
//!
//! 最近修改：2026-12-22 18:43:19 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::{ReadbackStage, StoreError, StoreOperation};
use crate::fs::{DirectoryEntry, FileSystem, FsEntryKind};
use crate::index::{decode_index, encode_index, StoredIncident};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::path::{Path, PathBuf};
use sxb_incident::{validate_offline, IncidentPackage, Sha256Digest};

const INDEX_FILE_NAME: &str = "incidents.idx";
const INDEX_TEMP_FILE_NAME: &str = "incidents.idx.tmp";
const PACKAGE_TEMP_FILE_NAME: &str = "incident.tmp";
const PACKAGE_PREFIX: &str = "incident-";
const PACKAGE_SUFFIX: &str = ".sxbi";

/// 固定诊断存储配额。
///
/// 该配额只限制保留的 incident 文件数量和总字节数，不是业务状态容量；超限时轮转最旧诊断
/// 记录，单个包本身大于字节配额时明确拒绝而不是截断。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StorePolicy {
    max_files: usize,
    max_bytes: u64,
}

impl StorePolicy {
    /// 构造正数量、正字节且可由索引表示的固定诊断配额。
    pub fn new(max_files: usize, max_bytes: u64) -> Result<Self, StoreError> {
        if max_files == 0 || max_bytes == 0 || u32::try_from(max_files).is_err() {
            return Err(StoreError::InvalidPolicy {
                max_files,
                max_bytes,
            });
        }
        Ok(Self {
            max_files,
            max_bytes,
        })
    }

    /// 返回保留的 incident 包文件数量上限。
    #[must_use]
    pub const fn max_files(self) -> usize {
        self.max_files
    }

    /// 返回保留的 incident 包总字节上限。
    #[must_use]
    pub const fn max_bytes(self) -> u64 {
        self.max_bytes
    }
}

/// 一次成功发布后的稳定结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublishSummary {
    stored: StoredIncident,
    evicted: Vec<StoredIncident>,
}

impl PublishSummary {
    /// 返回新发布包的元数据。
    #[must_use]
    pub const fn stored(&self) -> &StoredIncident {
        &self.stored
    }

    /// 返回因数量或字节配额被逻辑轮转的旧包，按从旧到新排列。
    #[must_use]
    pub fn evicted(&self) -> &[StoredIncident] {
        &self.evicted
    }
}

/// 打开或显式恢复后得到的清理与校验摘要。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RecoveryReport {
    verified_records: usize,
    removed_temporary_files: usize,
    removed_orphaned_packages: usize,
}

impl RecoveryReport {
    /// 返回通过索引、大小、摘要与离线 codec 校验的记录数。
    #[must_use]
    pub const fn verified_records(self) -> usize {
        self.verified_records
    }

    /// 返回删除的固定临时文件数。
    #[must_use]
    pub const fn removed_temporary_files(self) -> usize {
        self.removed_temporary_files
    }

    /// 返回删除的未引用包文件数。
    #[must_use]
    pub const fn removed_orphaned_packages(self) -> usize {
        self.removed_orphaned_packages
    }
}

/// incident 诊断包持久化核心。
///
/// 单实例按单 owner 使用，不承诺同一目录多写者并发；打开时会先完成崩溃恢复并 fail closed
/// 校验全部已提交记录。
#[derive(Debug)]
pub struct IncidentStore<F: FileSystem> {
    fs: F,
    root: PathBuf,
    policy: StorePolicy,
    records: Vec<StoredIncident>,
    recovery_required: bool,
}

impl<F: FileSystem> IncidentStore<F> {
    /// 创建或打开存储根目录并恢复已提交现场。
    ///
    /// 存在索引时清理临时/未引用产物并完整校验；索引缺失但仍存在派生包文件时保留文件并
    /// 返回 [`StoreError::IndexMissingWithPackages`]。
    pub fn open(
        mut fs: F,
        root: impl Into<PathBuf>,
        policy: StorePolicy,
    ) -> Result<Self, StoreError> {
        let root = root.into();
        if root.as_os_str().is_empty() {
            return Err(StoreError::InvalidRoot);
        }
        fs.create_dir_all(&root)
            .map_err(|source| StoreError::FileSystem {
                operation: StoreOperation::CreateRoot,
                path: root.clone(),
                source,
            })?;
        let mut store = Self {
            fs,
            root,
            policy,
            records: Vec::new(),
            recovery_required: true,
        };
        store.recover()?;
        Ok(store)
    }

    /// 返回存储根目录。
    #[must_use]
    pub fn root(&self) -> &Path {
        &self.root
    }

    /// 返回当前固定诊断配额。
    #[must_use]
    pub const fn policy(&self) -> StorePolicy {
        self.policy
    }

    /// 返回已提交记录，按发布序号严格递增。
    #[must_use]
    pub fn records(&self) -> &[StoredIncident] {
        &self.records
    }

    /// 指示上一次提交/清理失败后是否需要先重新恢复。
    #[must_use]
    pub const fn is_recovery_required(&self) -> bool {
        self.recovery_required
    }

    /// 显式重新读取索引、校验引用并清理固定临时文件和未引用包。
    ///
    /// 索引缺失但仍有派生包文件时不会把包当作孤儿删除，而是返回
    /// [`StoreError::IndexMissingWithPackages`]。
    pub fn recover(&mut self) -> Result<RecoveryReport, StoreError> {
        self.recovery_required = true;
        let (report, records) = self.recover_internal()?;
        self.records = records;
        self.recovery_required = false;
        Ok(report)
    }

    /// 校验并原子发布原始 incident 包字节。
    ///
    /// 包必须在调用前由 `sxb-incident` 编码；本方法再次执行完整离线校验，成功后先提交包
    /// 文件与索引，再更新内存索引并按固定配额删除旧包。
    pub fn publish(&mut self, package_bytes: &[u8]) -> Result<PublishSummary, StoreError> {
        validate_offline(package_bytes).map_err(StoreError::InvalidPackage)?;
        let package_len = u64::try_from(package_bytes.len()).unwrap_or(u64::MAX);
        if package_len > self.policy.max_bytes {
            return Err(StoreError::PackageExceedsQuota {
                package_bytes: package_len,
                max_bytes: self.policy.max_bytes,
            });
        }
        if self.recovery_required {
            self.recover()?;
        }
        let sequence = match self.records.last() {
            Some(record) => record
                .sequence()
                .checked_add(1)
                .ok_or(StoreError::SequenceExhausted)?,
            None => 1,
        };
        let file_digest = Sha256::digest(package_bytes);
        let digest_array: [u8; 32] = file_digest.into();
        let stored = StoredIncident::new(
            sequence,
            package_len,
            Sha256Digest::from_bytes(digest_array),
        );

        let mut candidates = self.records.clone();
        candidates.push(stored.clone());
        let retained = retain_within_policy(candidates, self.policy);
        let removed_count = self
            .records
            .len()
            .saturating_sub(retained.len().saturating_sub(1));
        let evicted: Vec<StoredIncident> =
            self.records.iter().take(removed_count).cloned().collect();
        let index_bytes = encode_index(&retained)?;
        let final_package_path = self.package_path(sequence);

        self.recovery_required = true;
        self.write_atomic_artifact(
            Artifact::Package,
            &self.root.join(PACKAGE_TEMP_FILE_NAME),
            &final_package_path,
            package_bytes,
        )?;
        self.write_atomic_artifact(
            Artifact::Index,
            &self.root.join(INDEX_TEMP_FILE_NAME),
            &self.root.join(INDEX_FILE_NAME),
            &index_bytes,
        )?;

        self.records = retained;
        for record in &evicted {
            let path = self.package_path(record.sequence());
            if let Err(source) = self.fs.remove_file(&path) {
                return Err(StoreError::RotationDeleteFailed { path, source });
            }
        }
        if !evicted.is_empty() {
            self.fs
                .sync_directory(&self.root)
                .map_err(|source| StoreError::FileSystem {
                    operation: StoreOperation::SyncCleanupDirectory,
                    path: self.root.clone(),
                    source,
                })?;
        }
        self.recovery_required = false;
        Ok(PublishSummary { stored, evicted })
    }

    /// 编码并发布一个已构造的 incident 包。
    pub fn publish_package(
        &mut self,
        package: &IncidentPackage,
    ) -> Result<PublishSummary, StoreError> {
        let bytes = package.encode().map_err(StoreError::InvalidPackage)?;
        self.publish(&bytes)
    }

    /// 按序号稳定读取并再次校验一个已提交 incident 包。
    pub fn read_package(&mut self, sequence: u64) -> Result<Vec<u8>, StoreError> {
        if self.recovery_required {
            self.recover()?;
        }
        let record = self
            .records
            .iter()
            .find(|entry| entry.sequence() == sequence)
            .cloned()
            .ok_or(StoreError::StoredIncidentNotFound(sequence))?;
        let path = self.package_path(sequence);
        let bytes = self
            .fs
            .read_file(&path)
            .map_err(|source| StoreError::FileSystem {
                operation: StoreOperation::ReadReferencedPackage,
                path: path.clone(),
                source,
            })?;
        self.verify_package_bytes(&record, &path, &bytes)?;
        Ok(bytes)
    }

    /// 返回最新提交记录的元数据；空存储返回 `None`。
    #[must_use]
    pub fn latest_record(&self) -> Option<&StoredIncident> {
        self.records.last()
    }

    fn recover_internal(&mut self) -> Result<(RecoveryReport, Vec<StoredIncident>), StoreError> {
        let entries =
            self.fs
                .list_directory(&self.root)
                .map_err(|source| StoreError::FileSystem {
                    operation: StoreOperation::ListRoot,
                    path: self.root.clone(),
                    source,
                })?;
        let mut artifacts = BTreeMap::new();
        for entry in entries {
            if let Some(name) = entry.name().to_str() {
                artifacts.insert(name.to_owned(), entry);
            }
        }

        let mut removed_temporary_files = 0_usize;
        for name in [INDEX_TEMP_FILE_NAME, PACKAGE_TEMP_FILE_NAME] {
            if let Some(entry) = artifacts.get(name) {
                let path = self.root.join(name);
                Self::require_regular_file(entry, &path)?;
                self.fs
                    .remove_file(&path)
                    .map_err(|source| StoreError::FileSystem {
                        operation: StoreOperation::CleanupTemporaryFile,
                        path,
                        source,
                    })?;
                removed_temporary_files = removed_temporary_files.saturating_add(1);
            }
        }
        if removed_temporary_files > 0 {
            self.fs
                .sync_directory(&self.root)
                .map_err(|source| StoreError::FileSystem {
                    operation: StoreOperation::SyncRecoveryDirectory,
                    path: self.root.clone(),
                    source,
                })?;
        }

        let package_files = artifacts
            .keys()
            .filter(|name| parse_package_sequence(name).is_some())
            .count();
        let index_path = self.root.join(INDEX_FILE_NAME);
        let records = match artifacts.get(INDEX_FILE_NAME) {
            Some(entry) => {
                Self::require_regular_file(entry, &index_path)?;
                let bytes =
                    self.fs
                        .read_file(&index_path)
                        .map_err(|source| StoreError::FileSystem {
                            operation: StoreOperation::ReadIndex,
                            path: index_path.clone(),
                            source,
                        })?;
                decode_index(&bytes, &self.policy)?
            }
            None if package_files > 0 => {
                return Err(StoreError::IndexMissingWithPackages { package_files });
            }
            None => Vec::new(),
        };

        let mut referenced = BTreeSet::new();
        for record in &records {
            referenced.insert(record.sequence());
            self.verify_referenced_package(record, &artifacts)?;
        }

        let mut removed_orphaned_packages = 0_usize;
        for (name, entry) in &artifacts {
            let Some(sequence) = parse_package_sequence(name) else {
                continue;
            };
            if referenced.contains(&sequence) {
                continue;
            }
            let path = self.root.join(name);
            Self::require_regular_file(entry, &path)?;
            self.fs
                .remove_file(&path)
                .map_err(|source| StoreError::FileSystem {
                    operation: StoreOperation::CleanupOrphanedPackage,
                    path,
                    source,
                })?;
            removed_orphaned_packages = removed_orphaned_packages.saturating_add(1);
        }
        if removed_orphaned_packages > 0 {
            self.fs
                .sync_directory(&self.root)
                .map_err(|source| StoreError::FileSystem {
                    operation: StoreOperation::SyncRecoveryDirectory,
                    path: self.root.clone(),
                    source,
                })?;
        }

        Ok((
            RecoveryReport {
                verified_records: records.len(),
                removed_temporary_files,
                removed_orphaned_packages,
            },
            records,
        ))
    }

    fn verify_referenced_package(
        &mut self,
        record: &StoredIncident,
        artifacts: &BTreeMap<String, DirectoryEntry>,
    ) -> Result<(), StoreError> {
        let name = package_file_name(record.sequence());
        let path = self.root.join(&name);
        let entry = artifacts
            .get(&name)
            .ok_or_else(|| StoreError::ReferencedPackageMissing {
                sequence: record.sequence(),
                path: path.clone(),
            })?;
        Self::require_regular_file(entry, &path)?;
        if entry.byte_len() != record.package_bytes() {
            return Err(StoreError::ReferencedPackageSizeMismatch {
                sequence: record.sequence(),
                path,
                expected: record.package_bytes(),
                actual: entry.byte_len(),
            });
        }
        let bytes = self
            .fs
            .read_file(&path)
            .map_err(|source| StoreError::FileSystem {
                operation: StoreOperation::ReadReferencedPackage,
                path: path.clone(),
                source,
            })?;
        self.verify_package_bytes(record, &path, &bytes)
    }

    fn verify_package_bytes(
        &self,
        record: &StoredIncident,
        path: &Path,
        bytes: &[u8],
    ) -> Result<(), StoreError> {
        let actual = u64::try_from(bytes.len()).unwrap_or(u64::MAX);
        if actual != record.package_bytes() {
            return Err(StoreError::ReferencedPackageSizeMismatch {
                sequence: record.sequence(),
                path: path.to_path_buf(),
                expected: record.package_bytes(),
                actual,
            });
        }
        let digest = Sha256::digest(bytes);
        if digest.as_slice() != record.file_sha256().as_bytes() {
            return Err(StoreError::ReferencedPackageDigestMismatch {
                sequence: record.sequence(),
                path: path.to_path_buf(),
            });
        }
        validate_offline(bytes).map_err(|source| StoreError::ReferencedPackageInvalid {
            sequence: record.sequence(),
            path: path.to_path_buf(),
            source,
        })?;
        Ok(())
    }

    fn write_atomic_artifact(
        &mut self,
        artifact: Artifact,
        temp_path: &Path,
        final_path: &Path,
        bytes: &[u8],
    ) -> Result<(), StoreError> {
        let operations = artifact.operations();
        self.fs
            .write_file(temp_path, bytes)
            .map_err(|source| StoreError::FileSystem {
                operation: operations.write_temp,
                path: temp_path.to_path_buf(),
                source,
            })?;
        self.fs
            .sync_file(temp_path)
            .map_err(|source| StoreError::FileSystem {
                operation: operations.sync_temp,
                path: temp_path.to_path_buf(),
                source,
            })?;
        let temporary = self
            .fs
            .read_file(temp_path)
            .map_err(|source| StoreError::FileSystem {
                operation: operations.read_temp,
                path: temp_path.to_path_buf(),
                source,
            })?;
        if temporary.as_slice() != bytes {
            return Err(StoreError::ReadbackMismatch {
                stage: ReadbackStage::Temporary,
                path: temp_path.to_path_buf(),
                expected_len: bytes.len(),
                actual_len: temporary.len(),
            });
        }
        self.fs
            .rename_replace(temp_path, final_path)
            .map_err(|source| StoreError::FileSystem {
                operation: operations.rename,
                path: final_path.to_path_buf(),
                source,
            })?;
        self.fs
            .sync_directory(&self.root)
            .map_err(|source| StoreError::FileSystem {
                operation: operations.sync_directory,
                path: self.root.clone(),
                source,
            })?;
        let published = self
            .fs
            .read_file(final_path)
            .map_err(|source| StoreError::FileSystem {
                operation: operations.read_published,
                path: final_path.to_path_buf(),
                source,
            })?;
        if published.as_slice() != bytes {
            return Err(StoreError::ReadbackMismatch {
                stage: ReadbackStage::Published,
                path: final_path.to_path_buf(),
                expected_len: bytes.len(),
                actual_len: published.len(),
            });
        }
        Ok(())
    }

    fn package_path(&self, sequence: u64) -> PathBuf {
        self.root.join(package_file_name(sequence))
    }

    fn require_regular_file(entry: &DirectoryEntry, path: &Path) -> Result<(), StoreError> {
        if entry.kind() == FsEntryKind::File {
            Ok(())
        } else {
            Err(StoreError::UnexpectedArtifactKind {
                path: path.to_path_buf(),
            })
        }
    }
}

#[derive(Clone, Copy)]
enum Artifact {
    Package,
    Index,
}

#[derive(Clone, Copy)]
struct ArtifactOperations {
    write_temp: StoreOperation,
    sync_temp: StoreOperation,
    read_temp: StoreOperation,
    rename: StoreOperation,
    sync_directory: StoreOperation,
    read_published: StoreOperation,
}

impl Artifact {
    const fn operations(self) -> ArtifactOperations {
        match self {
            Self::Package => ArtifactOperations {
                write_temp: StoreOperation::WriteTempPackage,
                sync_temp: StoreOperation::SyncTempPackage,
                read_temp: StoreOperation::ReadTempPackage,
                rename: StoreOperation::RenamePackage,
                sync_directory: StoreOperation::SyncPackageDirectory,
                read_published: StoreOperation::ReadPublishedPackage,
            },
            Self::Index => ArtifactOperations {
                write_temp: StoreOperation::WriteTempIndex,
                sync_temp: StoreOperation::SyncTempIndex,
                read_temp: StoreOperation::ReadTempIndex,
                rename: StoreOperation::RenameIndex,
                sync_directory: StoreOperation::SyncIndexDirectory,
                read_published: StoreOperation::ReadPublishedIndex,
            },
        }
    }
}

fn retain_within_policy(entries: Vec<StoredIncident>, policy: StorePolicy) -> Vec<StoredIncident> {
    let mut retained_reversed = Vec::new();
    let mut total_bytes = 0_u64;
    for entry in entries.iter().rev() {
        if retained_reversed.len() >= policy.max_files {
            break;
        }
        let Some(next_total) = total_bytes.checked_add(entry.package_bytes()) else {
            break;
        };
        if next_total > policy.max_bytes {
            break;
        }
        total_bytes = next_total;
        retained_reversed.push(entry.clone());
    }
    retained_reversed.reverse();
    retained_reversed
}

fn package_file_name(sequence: u64) -> String {
    format!("{PACKAGE_PREFIX}{sequence:016x}{PACKAGE_SUFFIX}")
}

fn parse_package_sequence(name: &str) -> Option<u64> {
    let digits = name
        .strip_prefix(PACKAGE_PREFIX)?
        .strip_suffix(PACKAGE_SUFFIX)?;
    if digits.len() != 16 {
        return None;
    }
    let sequence = u64::from_str_radix(digits, 16).ok()?;
    if package_file_name(sequence) == name {
        Some(sequence)
    } else {
        None
    }
}
