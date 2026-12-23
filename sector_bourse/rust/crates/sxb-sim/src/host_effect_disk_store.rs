//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/host_effect_disk_store.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   把宿主效果仿真的完整检查点写成真实临时目录中的双槽原子快照。每次提交先写非活动槽的
//!   临时文件、同步并稳定回读，再原子替换槽文件，最后才以临时文件、同步、稳定回读和原子替换
//!   发布唯一 manifest；manifest 永远指向一个完整可校验槽。
//!
//! 边界与不变量：
//!   存储根固定包含两个内容槽、一个 manifest 与一个单写者锁文件，重复提交覆盖非活动槽而不是
//!   累积代次文件；业务历史只存在于当前完整检查点内。槽与 manifest 都携带版本、长度、代次
//!   和 SHA-256；损坏、截断、尾随字节、槽身份漂移或 manifest 摘要不符全部 fail closed。
//!
//! 失败与恢复：
//!   manifest 替换前的失败保留旧完整检查点；manifest 替换后的错误表示新检查点已经可见，
//!   调用方必须重新打开并读回判定，不能把错误直接解释为旧状态。临时文件失败会尽力清理，
//!   异常残留由下一次打开在验证正式 manifest 后清理。
//!
//! 线程与生命周期：
//!   实例由单写者独占；锁文件在同进程内阻止第二打开者。无全局可变状态、后台线程、系统时间
//!   或游戏路径。Unix 目录项同步使用目录句柄；Windows 无可用标准库目录同步入口时明确退化，
//!   不把文件 `sync_all` 冒充目录刷新。
//!
//! 已知风险：
//!   SXB-LIMITATION：锁文件不是操作系统字节锁，进程强杀可能留下待人工判定锁文件；Windows
//!   目录项刷盘仍需外层真实磁盘适配器或 B12 实机验证。该离线临时存储不替代 Campaign 存档。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fmt::{Display, Formatter};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use crate::hash::{digest_parts, HashDigest};

const SLOT_MAGIC: &[u8; 8] = b"SXBHEF01";
const MANIFEST_MAGIC: &[u8; 8] = b"SXBHEM01";
const FORMAT_VERSION: u8 = 1;
const MANIFEST_FILE: &str = "manifest.bin";
const MANIFEST_TEMP_FILE: &str = "manifest.tmp";
const SLOT_A_FILE: &str = "slot-a.bin";
const SLOT_B_FILE: &str = "slot-b.bin";
const SLOT_A_TEMP_FILE: &str = "slot-a.tmp";
const SLOT_B_TEMP_FILE: &str = "slot-b.tmp";
const OWNER_LOCK_FILE: &str = ".owner.lock";
const SLOT_HASH_DOMAIN: &[u8] = b"SXB_HOST_EFFECT_SLOT_V1";
const MANIFEST_HASH_DOMAIN: &[u8] = b"SXB_HOST_EFFECT_MANIFEST_V1";

/// 真实临时磁盘提交中可注入的单次 I/O 或回读故障。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum HostEffectDiskFaultV1 {
    /// 临时内容文件只写入前缀后返回失败。
    PartialTemporaryWrite,
    /// 临时内容文件完成写入与同步后返回失败。
    TemporarySync,
    /// 槽文件原子替换前返回失败。
    BeforeSlotRename,
    /// 槽文件原子替换已经发生，但在 manifest 发布前返回失败。
    AfterSlotRename,
    /// 在 manifest 回读前破坏临时 manifest，稳定回读必须拒绝提交。
    ManifestReadbackMismatch,
    /// manifest 原子替换前返回失败。
    ManifestBeforeRename,
    /// manifest 原子替换后返回失败，新检查点已经可见。
    ManifestAfterRename,
}

impl HostEffectDiskFaultV1 {
    /// 返回稳定故障名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::PartialTemporaryWrite => "PARTIAL_TEMPORARY_WRITE",
            Self::TemporarySync => "TEMPORARY_SYNC",
            Self::BeforeSlotRename => "BEFORE_SLOT_RENAME",
            Self::AfterSlotRename => "AFTER_SLOT_RENAME",
            Self::ManifestReadbackMismatch => "MANIFEST_READBACK_MISMATCH",
            Self::ManifestBeforeRename => "MANIFEST_BEFORE_RENAME",
            Self::ManifestAfterRename => "MANIFEST_AFTER_RENAME",
        }
    }
}

/// 真实临时磁盘宿主效果存储的错误类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum HostEffectDiskStoreErrorCodeV1 {
    /// 路径创建、读取、写入、同步或替换失败。
    Io,
    /// 另一实例已持有同一目录锁。
    StoreBusy,
    /// manifest、槽格式、长度、身份或摘要损坏。
    Corrupt,
    /// 注入故障已经触发。
    InjectedFault,
}

/// 真实临时磁盘宿主效果存储的结构化错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct HostEffectDiskStoreErrorV1 {
    code: HostEffectDiskStoreErrorCodeV1,
    diagnostic: String,
}

impl HostEffectDiskStoreErrorV1 {
    fn new(code: HostEffectDiskStoreErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> HostEffectDiskStoreErrorCodeV1 {
        self.code
    }

    /// 返回稳定错误码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        match self.code {
            HostEffectDiskStoreErrorCodeV1::Io => "SXB-HOST-EFFECT-DISK-IO",
            HostEffectDiskStoreErrorCodeV1::StoreBusy => "SXB-HOST-EFFECT-DISK-BUSY",
            HostEffectDiskStoreErrorCodeV1::Corrupt => "SXB-HOST-EFFECT-DISK-CORRUPT",
            HostEffectDiskStoreErrorCodeV1::InjectedFault => "SXB-HOST-EFFECT-DISK-FAULT",
        }
    }

    /// 返回实际 I/O、损坏或注入故障诊断。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for HostEffectDiskStoreErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl Error for HostEffectDiskStoreErrorV1 {}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct ActiveSlotV1 {
    slot: u8,
    generation: u64,
    payload_hash: HashDigest,
}

/// 固定双槽、真实文件系统、单写者的宿主效果检查点存储。
#[derive(Debug)]
pub struct HostEffectDiskStoreV1 {
    root: PathBuf,
    active: Option<ActiveSlotV1>,
    lock_path: PathBuf,
    _lock: File,
}

impl HostEffectDiskStoreV1 {
    /// 打开或创建真实临时目录，取得独占锁并验证当前可见 manifest 与活动槽。
    pub fn open(root: impl Into<PathBuf>) -> Result<Self, HostEffectDiskStoreErrorV1> {
        let root = root.into();
        fs::create_dir_all(&root).map_err(|error| io_error("create root", &root, error))?;
        let lock_path = root.join(OWNER_LOCK_FILE);
        let lock = OpenOptions::new()
            .create_new(true)
            .write(true)
            .open(&lock_path)
            .map_err(|error| {
                if error.kind() == io::ErrorKind::AlreadyExists {
                    HostEffectDiskStoreErrorV1::new(
                        HostEffectDiskStoreErrorCodeV1::StoreBusy,
                        format!("host effect store is busy: {}", root.display()),
                    )
                } else {
                    io_error("acquire writer lock", &lock_path, error)
                }
            })?;
        let mut store = Self {
            root,
            active: None,
            lock_path,
            _lock: lock,
        };
        match store.read_active() {
            Ok(active) => {
                store.active = active;
                if let Some(selected) = active {
                    let _ = store.read_slot(selected)?;
                }
            }
            Err(error) => {
                let _ = fs::remove_file(&store.lock_path);
                return Err(error);
            }
        }
        store.cleanup_temporary_files()?;
        Ok(store)
    }

    /// 返回真实临时目录根。
    #[must_use]
    pub fn root(&self) -> &Path {
        &self.root
    }

    /// 返回当前已提交代次；空存储为零。
    #[must_use]
    pub const fn generation(&self) -> u64 {
        match self.active {
            Some(active) => active.generation,
            None => 0,
        }
    }

    /// 返回当前活动槽编号；空存储为 `None`。
    #[must_use]
    pub const fn active_slot(&self) -> Option<u8> {
        match self.active {
            Some(active) => Some(active.slot),
            None => None,
        }
    }

    /// 读取当前完整检查点；活动槽缺失、截断、摘要不符或尾随字节均 fail closed。
    pub fn load(&self) -> Result<Option<Vec<u8>>, HostEffectDiskStoreErrorV1> {
        let Some(active) = self.active else {
            return Ok(None);
        };
        Ok(Some(self.read_slot(active)?))
    }

    /// 以无注入故障的真实文件操作提交完整检查点。
    pub fn commit(&mut self, payload: &[u8]) -> Result<u64, HostEffectDiskStoreErrorV1> {
        self.commit_with_fault(payload, None)
    }

    /// 提交完整检查点，并可在真实文件操作边界注入一次故障。
    pub fn commit_with_fault(
        &mut self,
        payload: &[u8],
        fault: Option<HostEffectDiskFaultV1>,
    ) -> Result<u64, HostEffectDiskStoreErrorV1> {
        let next_slot = match self.active {
            Some(active) => 1_u8.checked_sub(active.slot).ok_or_else(|| {
                HostEffectDiskStoreErrorV1::new(
                    HostEffectDiskStoreErrorCodeV1::Corrupt,
                    "active slot is outside the fixed slot set",
                )
            })?,
            None => 0,
        };
        let next_generation = match self.active {
            Some(active) => active.generation.checked_add(1).ok_or_else(|| {
                HostEffectDiskStoreErrorV1::new(
                    HostEffectDiskStoreErrorCodeV1::Corrupt,
                    "host effect disk generation overflow",
                )
            })?,
            None => 1,
        };
        let slot_record = encode_slot(next_slot, next_generation, payload)?;
        let payload_hash = digest_parts(SLOT_HASH_DOMAIN, &[payload]);
        let final_slot_path = self.slot_path(next_slot);
        let temp_slot_path = self.slot_temp_path(next_slot);
        let slot_result = self.publish_slot(&temp_slot_path, &final_slot_path, &slot_record, fault);
        if let Err(error) = slot_result {
            self.cleanup_temporary_file(&temp_slot_path);
            return Err(error);
        }
        if fault == Some(HostEffectDiskFaultV1::AfterSlotRename) {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::InjectedFault,
                HostEffectDiskFaultV1::AfterSlotRename.persisted_name(),
            ));
        }

        let next_active = ActiveSlotV1 {
            slot: next_slot,
            generation: next_generation,
            payload_hash,
        };
        let manifest = encode_manifest(next_active)?;
        let temp_manifest = self.root.join(MANIFEST_TEMP_FILE);
        let final_manifest = self.root.join(MANIFEST_FILE);
        let manifest_result =
            self.publish_manifest(&temp_manifest, &final_manifest, &manifest, fault);
        match manifest_result {
            Ok(()) => {
                self.active = Some(next_active);
                Ok(next_generation)
            }
            Err(error) => {
                if fault == Some(HostEffectDiskFaultV1::ManifestAfterRename) {
                    self.active = Some(next_active);
                }
                self.cleanup_temporary_file(&temp_manifest);
                Err(error)
            }
        }
    }

    /// 返回存储根的直接物理文件数与字节数，用于证明重复提交不累积代次文件。
    pub fn physical_stats(&self) -> Result<(usize, u64), HostEffectDiskStoreErrorV1> {
        let mut count = 0_usize;
        let mut bytes = 0_u64;
        let entries =
            fs::read_dir(&self.root).map_err(|error| io_error("list root", &self.root, error))?;
        for entry in entries {
            let entry = entry.map_err(|error| io_error("read root entry", &self.root, error))?;
            let metadata = entry
                .metadata()
                .map_err(|error| io_error("read entry metadata", &entry.path(), error))?;
            if metadata.is_file() {
                count = count.checked_add(1).ok_or_else(|| {
                    HostEffectDiskStoreErrorV1::new(
                        HostEffectDiskStoreErrorCodeV1::Io,
                        "physical file count overflow",
                    )
                })?;
                bytes = bytes.checked_add(metadata.len()).ok_or_else(|| {
                    HostEffectDiskStoreErrorV1::new(
                        HostEffectDiskStoreErrorCodeV1::Io,
                        "physical byte count overflow",
                    )
                })?;
            }
        }
        Ok((count, bytes))
    }

    fn publish_slot(
        &mut self,
        temporary: &Path,
        final_path: &Path,
        bytes: &[u8],
        fault: Option<HostEffectDiskFaultV1>,
    ) -> Result<(), HostEffectDiskStoreErrorV1> {
        if fault == Some(HostEffectDiskFaultV1::PartialTemporaryWrite) {
            let prefix_length = bytes.len().checked_div(2).unwrap_or(0);
            let prefix = bytes.get(..prefix_length).ok_or_else(|| {
                HostEffectDiskStoreErrorV1::new(
                    HostEffectDiskStoreErrorCodeV1::Io,
                    "temporary prefix exceeds slot record",
                )
            })?;
            let mut file = OpenOptions::new()
                .create(true)
                .truncate(true)
                .write(true)
                .open(temporary)
                .map_err(|error| io_error("open temporary slot", temporary, error))?;
            file.write_all(prefix)
                .map_err(|error| io_error("partial temporary slot write", temporary, error))?;
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::InjectedFault,
                HostEffectDiskFaultV1::PartialTemporaryWrite.persisted_name(),
            ));
        }
        write_and_sync(temporary, bytes, "write temporary slot")?;
        if fault == Some(HostEffectDiskFaultV1::TemporarySync) {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::InjectedFault,
                HostEffectDiskFaultV1::TemporarySync.persisted_name(),
            ));
        }
        let readback = fs::read(temporary)
            .map_err(|error| io_error("read temporary slot", temporary, error))?;
        if readback != bytes {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::Corrupt,
                "temporary slot readback mismatch",
            ));
        }
        if fault == Some(HostEffectDiskFaultV1::BeforeSlotRename) {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::InjectedFault,
                HostEffectDiskFaultV1::BeforeSlotRename.persisted_name(),
            ));
        }
        fs::rename(temporary, final_path)
            .map_err(|error| io_error("rename slot", final_path, error))?;
        let observed =
            fs::read(final_path).map_err(|error| io_error("read final slot", final_path, error))?;
        if observed != bytes {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::Corrupt,
                "final slot readback mismatch",
            ));
        }
        sync_directory(&self.root)?;
        Ok(())
    }

    fn publish_manifest(
        &self,
        temporary: &Path,
        final_path: &Path,
        bytes: &[u8],
        fault: Option<HostEffectDiskFaultV1>,
    ) -> Result<(), HostEffectDiskStoreErrorV1> {
        write_and_sync(temporary, bytes, "write temporary manifest")?;
        if fault == Some(HostEffectDiskFaultV1::ManifestReadbackMismatch) {
            let mut damaged = fs::read(temporary)
                .map_err(|error| io_error("read temporary manifest", temporary, error))?;
            if let Some(last) = damaged.last_mut() {
                *last ^= 0x01;
            }
            write_and_sync(temporary, &damaged, "damage temporary manifest")?;
        }
        let readback = fs::read(temporary)
            .map_err(|error| io_error("read temporary manifest", temporary, error))?;
        if readback != bytes {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::Corrupt,
                "temporary manifest readback mismatch",
            ));
        }
        if fault == Some(HostEffectDiskFaultV1::ManifestBeforeRename) {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::InjectedFault,
                HostEffectDiskFaultV1::ManifestBeforeRename.persisted_name(),
            ));
        }
        fs::rename(temporary, final_path)
            .map_err(|error| io_error("rename manifest", final_path, error))?;
        sync_directory(&self.root)?;
        if fault == Some(HostEffectDiskFaultV1::ManifestAfterRename) {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::InjectedFault,
                HostEffectDiskFaultV1::ManifestAfterRename.persisted_name(),
            ));
        }
        Ok(())
    }

    fn read_active(&self) -> Result<Option<ActiveSlotV1>, HostEffectDiskStoreErrorV1> {
        let path = self.root.join(MANIFEST_FILE);
        let bytes = match fs::read(&path) {
            Ok(bytes) => bytes,
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
            Err(error) => return Err(io_error("read manifest", &path, error)),
        };
        decode_manifest(&bytes).map(Some)
    }

    fn read_slot(&self, active: ActiveSlotV1) -> Result<Vec<u8>, HostEffectDiskStoreErrorV1> {
        let path = self.slot_path(active.slot);
        let bytes = fs::read(&path).map_err(|error| io_error("read active slot", &path, error))?;
        let decoded = decode_slot(&bytes)?;
        if decoded.slot != active.slot || decoded.generation != active.generation {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::Corrupt,
                "manifest slot or generation differs from active slot record",
            ));
        }
        let recomputed_hash = digest_parts(SLOT_HASH_DOMAIN, &[&decoded.payload]);
        if recomputed_hash != active.payload_hash || decoded.payload_hash != active.payload_hash {
            return Err(HostEffectDiskStoreErrorV1::new(
                HostEffectDiskStoreErrorCodeV1::Corrupt,
                "manifest payload hash differs from active slot",
            ));
        }
        Ok(decoded.payload)
    }

    fn cleanup_temporary_files(&self) -> Result<(), HostEffectDiskStoreErrorV1> {
        for path in [
            self.root.join(MANIFEST_TEMP_FILE),
            self.root.join(SLOT_A_TEMP_FILE),
            self.root.join(SLOT_B_TEMP_FILE),
        ] {
            self.cleanup_temporary_file(&path);
        }
        sync_directory(&self.root)
    }

    fn cleanup_temporary_file(&self, path: &Path) {
        match fs::remove_file(path) {
            Ok(()) => {}
            Err(error) if error.kind() == io::ErrorKind::NotFound => {}
            Err(_) => {}
        }
    }

    fn slot_path(&self, slot: u8) -> PathBuf {
        if slot == 0 {
            self.root.join(SLOT_A_FILE)
        } else {
            self.root.join(SLOT_B_FILE)
        }
    }

    fn slot_temp_path(&self, slot: u8) -> PathBuf {
        if slot == 0 {
            self.root.join(SLOT_A_TEMP_FILE)
        } else {
            self.root.join(SLOT_B_TEMP_FILE)
        }
    }
}

impl Drop for HostEffectDiskStoreV1 {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.lock_path);
    }
}

struct DecodedSlotV1 {
    slot: u8,
    generation: u64,
    payload: Vec<u8>,
    payload_hash: HashDigest,
}

fn encode_slot(
    slot: u8,
    generation: u64,
    payload: &[u8],
) -> Result<Vec<u8>, HostEffectDiskStoreErrorV1> {
    if slot > 1 {
        return Err(HostEffectDiskStoreErrorV1::new(
            HostEffectDiskStoreErrorCodeV1::Corrupt,
            "slot identity exceeds the fixed pair",
        ));
    }
    let payload_length = u64::try_from(payload.len()).map_err(|_| {
        HostEffectDiskStoreErrorV1::new(
            HostEffectDiskStoreErrorCodeV1::Corrupt,
            "payload length exceeds u64",
        )
    })?;
    let mut output = Vec::new();
    output.extend_from_slice(SLOT_MAGIC);
    output.push(FORMAT_VERSION);
    output.push(slot);
    output.extend_from_slice(&generation.to_be_bytes());
    output.extend_from_slice(&payload_length.to_be_bytes());
    output.extend_from_slice(payload);
    let payload_hash = digest_parts(SLOT_HASH_DOMAIN, &[payload]);
    output.extend_from_slice(payload_hash.as_bytes());
    Ok(output)
}

fn decode_slot(bytes: &[u8]) -> Result<DecodedSlotV1, HostEffectDiskStoreErrorV1> {
    let mut reader = FormatReader::new(bytes);
    if reader.read_exact(SLOT_MAGIC.len())? != SLOT_MAGIC {
        return Err(corrupt("slot magic mismatch"));
    }
    let version = reader.read_u8()?;
    if version != FORMAT_VERSION {
        return Err(corrupt("unsupported slot format version"));
    }
    let slot = reader.read_u8()?;
    if slot > 1 {
        return Err(corrupt("slot identity exceeds the fixed pair"));
    }
    let generation = reader.read_u64()?;
    if generation == 0 {
        return Err(corrupt("slot generation must be positive"));
    }
    let payload_length = reader.read_u64()?;
    let payload_length = usize::try_from(payload_length)
        .map_err(|_| corrupt("slot payload length exceeds usize"))?;
    let payload = reader.read_exact(payload_length)?.to_vec();
    let stored_hash = reader.read_hash()?;
    reader.require_finished()?;
    let computed_hash = digest_parts(SLOT_HASH_DOMAIN, &[&payload]);
    if stored_hash != computed_hash {
        return Err(corrupt("slot payload hash mismatch"));
    }
    Ok(DecodedSlotV1 {
        slot,
        generation,
        payload,
        payload_hash: stored_hash,
    })
}

fn encode_manifest(active: ActiveSlotV1) -> Result<Vec<u8>, HostEffectDiskStoreErrorV1> {
    if active.slot > 1 || active.generation == 0 {
        return Err(corrupt("active manifest descriptor is invalid"));
    }
    let mut output = Vec::new();
    output.extend_from_slice(MANIFEST_MAGIC);
    output.push(FORMAT_VERSION);
    output.extend_from_slice(&active.generation.to_be_bytes());
    output.push(active.slot);
    output.extend_from_slice(active.payload_hash.as_bytes());
    let checksum = digest_parts(MANIFEST_HASH_DOMAIN, &[&output]);
    output.extend_from_slice(checksum.as_bytes());
    Ok(output)
}

fn decode_manifest(bytes: &[u8]) -> Result<ActiveSlotV1, HostEffectDiskStoreErrorV1> {
    let checksum_bytes = 32_usize;
    if bytes.len() <= checksum_bytes {
        return Err(corrupt("manifest is truncated"));
    }
    let body_length = bytes
        .len()
        .checked_sub(checksum_bytes)
        .ok_or_else(|| corrupt("manifest length underflow"))?;
    let body = bytes
        .get(..body_length)
        .ok_or_else(|| corrupt("manifest body is missing"))?;
    let checksum_raw = bytes
        .get(body_length..)
        .ok_or_else(|| corrupt("manifest checksum is missing"))?;
    let checksum = hash_from_slice(checksum_raw)?;
    if digest_parts(MANIFEST_HASH_DOMAIN, &[body]) != checksum {
        return Err(corrupt("manifest checksum mismatch"));
    }
    let mut reader = FormatReader::new(body);
    if reader.read_exact(MANIFEST_MAGIC.len())? != MANIFEST_MAGIC {
        return Err(corrupt("manifest magic mismatch"));
    }
    let version = reader.read_u8()?;
    if version != FORMAT_VERSION {
        return Err(corrupt("unsupported manifest version"));
    }
    let generation = reader.read_u64()?;
    let slot = reader.read_u8()?;
    let payload_hash = reader.read_hash()?;
    reader.require_finished()?;
    if slot > 1 || generation == 0 {
        return Err(corrupt("manifest active descriptor is invalid"));
    }
    Ok(ActiveSlotV1 {
        slot,
        generation,
        payload_hash,
    })
}

fn write_and_sync(
    path: &Path,
    bytes: &[u8],
    operation: &'static str,
) -> Result<(), HostEffectDiskStoreErrorV1> {
    let mut file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .write(true)
        .open(path)
        .map_err(|error| io_error(operation, path, error))?;
    file.write_all(bytes)
        .map_err(|error| io_error(operation, path, error))?;
    file.flush()
        .map_err(|error| io_error(operation, path, error))?;
    file.sync_all()
        .map_err(|error| io_error(operation, path, error))
}

#[cfg(unix)]
fn sync_directory(path: &Path) -> Result<(), HostEffectDiskStoreErrorV1> {
    File::open(path)
        .and_then(|directory| directory.sync_all())
        .map_err(|error| io_error("sync directory", path, error))
}

#[cfg(not(unix))]
fn sync_directory(_path: &Path) -> Result<(), HostEffectDiskStoreErrorV1> {
    Ok(())
}

fn corrupt(detail: &'static str) -> HostEffectDiskStoreErrorV1 {
    HostEffectDiskStoreErrorV1::new(HostEffectDiskStoreErrorCodeV1::Corrupt, detail)
}

fn hash_from_slice(bytes: &[u8]) -> Result<HashDigest, HostEffectDiskStoreErrorV1> {
    let raw: [u8; 32] = bytes
        .try_into()
        .map_err(|_| corrupt("hash field is not exactly 32 bytes"))?;
    Ok(HashDigest::from_bytes(raw))
}

fn io_error(operation: &'static str, path: &Path, error: io::Error) -> HostEffectDiskStoreErrorV1 {
    HostEffectDiskStoreErrorV1::new(
        HostEffectDiskStoreErrorCodeV1::Io,
        format!("{operation} failed for {}: {error}", path.display()),
    )
}

struct FormatReader<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> FormatReader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    fn remaining(&self) -> usize {
        self.bytes.len().saturating_sub(self.offset)
    }

    fn require_finished(&self) -> Result<(), HostEffectDiskStoreErrorV1> {
        if self.remaining() == 0 {
            Ok(())
        } else {
            Err(corrupt("record has trailing bytes"))
        }
    }

    fn read_exact(&mut self, length: usize) -> Result<&'a [u8], HostEffectDiskStoreErrorV1> {
        let end = self
            .offset
            .checked_add(length)
            .ok_or_else(|| corrupt("record offset overflow"))?;
        let value = self
            .bytes
            .get(self.offset..end)
            .ok_or_else(|| corrupt("record is truncated"))?;
        self.offset = end;
        Ok(value)
    }

    fn read_u8(&mut self) -> Result<u8, HostEffectDiskStoreErrorV1> {
        self.read_exact(1)?
            .first()
            .copied()
            .ok_or_else(|| corrupt("record byte is missing"))
    }

    fn read_u64(&mut self) -> Result<u64, HostEffectDiskStoreErrorV1> {
        let raw: [u8; 8] = self
            .read_exact(8)?
            .try_into()
            .map_err(|_| corrupt("record u64 is truncated"))?;
        Ok(u64::from_be_bytes(raw))
    }

    fn read_hash(&mut self) -> Result<HashDigest, HostEffectDiskStoreErrorV1> {
        hash_from_slice(self.read_exact(32)?)
    }
}
