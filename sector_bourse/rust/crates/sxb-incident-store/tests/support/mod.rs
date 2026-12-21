//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/tests/support/mod.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   提供集成测试使用的合成 incident 包构造器和可逐调用注入故障/崩溃的内存文件系统 fake。
//!
//! 边界与不变量：
//!   测试辅助只存在于内存或显式 temp 测试路径，不访问生产存档或游戏目录；
//!   fake 记录每次端口调用，并在注入点之前或完成变更之后返回指定稳定错误。
//!
//! 失败语义：
//!   任何路径、调用序号或字节修改失败都返回测试错误，不以 unwrap/expect/panic 代替断言。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(dead_code)]

use std::cell::{RefCell, RefMut};
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::ffi::OsString;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use sxb_incident::{
    AbiContext, ActionBoundary, ActionPhase, ActionRecord, BuildContext, BusinessStateEffect,
    ConfigContext, EnvironmentContext, FailureOperation, FailureRecoverability, FailureSemantics,
    FailureSeverity, GameContext, IncidentPackage, ModContext, ProtocolContext, RecentActionRing,
    RedactedText, RetrySemantics, SafeIdentifier, SchemaContext, Sha256Digest, UiContext,
};
use sxb_incident_store::{DirectoryEntry, FileSystem, FsEntryKind, FsError, FsErrorKind};

pub type TestResult<T = ()> = Result<T, Box<dyn Error>>;

pub fn redacted(value: &str) -> TestResult<RedactedText> {
    Ok(RedactedText::from_untrusted(value)?)
}

pub fn identifier(value: &str) -> TestResult<SafeIdentifier> {
    Ok(SafeIdentifier::new(value)?)
}

pub fn package(tag: u64, detail_len: usize) -> TestResult<IncidentPackage> {
    let environment = EnvironmentContext::new(
        GameContext {
            version: redacted("0.97a-RC11")?,
            locale: identifier("en_US")?,
        },
        ModContext {
            mod_id: identifier("sector_bourse")?,
            version: redacted("1.0.0-dev")?,
            build_id: identifier("build-incident-store")?,
            load_order: u32::try_from(tag % 64)?,
        },
        BuildContext {
            core_version: redacted("sxb-core/0.1.0")?,
            build_id: identifier("core-incident-store")?,
            native_hash: Sha256Digest::from_bytes([u8::try_from(tag % 251)?; 32]),
        },
        AbiContext {
            abi_version: 104,
            minimum_abi_version: 1,
        },
        SchemaContext {
            save_schema_version: 5,
            canonical_encoding_version: 1,
            state_schema_version: 2,
        },
        ProtocolContext {
            protocol_version: 3,
            fingerprint: Sha256Digest::from_bytes([u8::try_from((tag + 1) % 251)?; 32]),
        },
    );
    let config = Some(ConfigContext {
        config_schema_version: 16,
        scope_source: identifier("test")?,
        developer_mode: false,
        runtime_policy_version: 9,
    });
    let ui = Some(UiContext {
        surface: identifier("diagnostics")?,
        view: identifier("incidents")?,
        focused_control: Some(identifier("incidents.export")?),
        last_hit_control: None,
    });
    let mut ring = RecentActionRing::new(4)?;
    ring.push(ActionRecord {
        sequence: 1,
        at_unix_millis: 1_700_000_000_000_u64.saturating_add(tag),
        boundary: ActionBoundary::Diagnostics,
        action: identifier("incident.store.test")?,
        phase: ActionPhase::Completed,
        operation_id: identifier("op.incident.store")?,
        attempt_id: u32::try_from(tag % 32)?,
        outcome_code: Some(identifier("OK")?),
        summary: redacted("bounded action")?,
    })?;
    let detail = "x".repeat(detail_len);
    let failure = FailureSemantics::new(
        identifier(&format!("INC-STORE-{tag:016x}"))?,
        identifier("SXB-STORE-TEST")?,
        identifier("sxb.error.store.test")?,
        FailureSeverity::Error,
        FailureRecoverability::Recoverable,
        BusinessStateEffect::Unchanged,
        FailureOperation {
            operation_id: identifier("op.incident.store")?,
            attempt_id: u32::try_from(tag % 32)?,
        },
        RetrySemantics {
            retryable: true,
            idempotent_replay: true,
            same_operation_id_required: true,
        },
        1_700_000_000_000_u64.saturating_add(tag),
        1_700_000_000_000_u64.saturating_add(tag),
        1,
        redacted(&format!("store test package {tag} {detail}"))?,
    )?;
    Ok(IncidentPackage::new(environment, config, ui, ring, failure))
}

pub fn package_bytes(tag: u64, detail_len: usize) -> TestResult<Vec<u8>> {
    Ok(package(tag, detail_len)?.encode()?)
}

pub fn package_path(root: &Path, sequence: u64) -> PathBuf {
    root.join(format!("incident-{sequence:016x}.sxbi"))
}

pub fn index_path(root: &Path) -> PathBuf {
    root.join("incidents.idx")
}

#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum FakeOperation {
    CreateDirectory,
    ListDirectory,
    WriteFile,
    SyncFile,
    ReadFile,
    Rename,
    RemoveFile,
    SyncDirectory,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CallLog {
    pub call_number: usize,
    pub operation: FakeOperation,
    pub path: PathBuf,
    pub target: Option<PathBuf>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FaultOutcome {
    FailBefore(FsErrorKind),
    After {
        kind: FsErrorKind,
        partial_write: bool,
    },
    CorruptRead,
}

#[derive(Clone, Debug, Default)]
struct FakeState {
    files: BTreeMap<PathBuf, Vec<u8>>,
    directories: BTreeSet<PathBuf>,
    call_count: usize,
    log: Vec<CallLog>,
    faults: BTreeMap<usize, FaultOutcome>,
    operation_faults: BTreeMap<FakeOperation, FsErrorKind>,
}

#[derive(Clone)]
pub struct MemoryFileSystem {
    state: Rc<RefCell<FakeState>>,
}

impl MemoryFileSystem {
    pub fn new() -> Self {
        Self {
            state: Rc::new(RefCell::new(FakeState::default())),
        }
    }

    pub fn fork(&self) -> Result<Self, FsError> {
        let borrowed = self.state.try_borrow().map_err(borrow_error)?;
        Ok(Self {
            state: Rc::new(RefCell::new(FakeState {
                files: borrowed.files.clone(),
                directories: borrowed.directories.clone(),
                call_count: 0,
                log: Vec::new(),
                faults: BTreeMap::new(),
                operation_faults: borrowed.operation_faults.clone(),
            })),
        })
    }

    pub fn reset_log(&self) -> Result<(), FsError> {
        let mut state = self.borrow_mut()?;
        state.call_count = 0;
        state.log.clear();
        Ok(())
    }

    pub fn operation_log(&self) -> Result<Vec<CallLog>, FsError> {
        Ok(self.state.try_borrow().map_err(borrow_error)?.log.clone())
    }

    pub fn set_fault(&self, call_number: usize, outcome: FaultOutcome) -> Result<(), FsError> {
        if call_number == 0 {
            return Err(FsError::new(FsErrorKind::InvalidInput));
        }
        let mut state = self.borrow_mut()?;
        state.faults.insert(call_number, outcome);
        Ok(())
    }

    pub fn set_operation_fault(
        &self,
        operation: FakeOperation,
        kind: FsErrorKind,
    ) -> Result<(), FsError> {
        self.borrow_mut()?.operation_faults.insert(operation, kind);
        Ok(())
    }

    pub fn clear_operation_fault(&self, operation: FakeOperation) -> Result<(), FsError> {
        self.borrow_mut()?.operation_faults.remove(&operation);
        Ok(())
    }

    pub fn put_raw(&self, path: &Path, bytes: &[u8]) -> Result<(), FsError> {
        let mut state = self.borrow_mut()?;
        if let Some(parent) = path.parent() {
            state.directories.insert(parent.to_path_buf());
        }
        state.files.insert(path.to_path_buf(), bytes.to_vec());
        Ok(())
    }

    pub fn raw_file(&self, path: &Path) -> Result<Option<Vec<u8>>, FsError> {
        Ok(self
            .state
            .try_borrow()
            .map_err(borrow_error)?
            .files
            .get(path)
            .cloned())
    }

    pub fn remove_raw(&self, path: &Path) -> Result<(), FsError> {
        let mut state = self.borrow_mut()?;
        state
            .files
            .remove(path)
            .map(|_| ())
            .ok_or(FsError::new(FsErrorKind::NotFound))
    }

    pub fn corrupt_raw_byte(&self, path: &Path, offset: usize) -> Result<(), FsError> {
        let mut state = self.borrow_mut()?;
        let file = state
            .files
            .get_mut(path)
            .ok_or(FsError::new(FsErrorKind::NotFound))?;
        let byte = file
            .get_mut(offset)
            .ok_or(FsError::new(FsErrorKind::InvalidInput))?;
        *byte ^= 0x40;
        Ok(())
    }

    pub fn file_names(&self) -> Result<Vec<String>, FsError> {
        let state = self.state.try_borrow().map_err(borrow_error)?;
        let mut names = Vec::new();
        for path in state.files.keys() {
            if let Some(name) = path.file_name().and_then(|value| value.to_str()) {
                names.push(name.to_owned());
            }
        }
        names.sort();
        Ok(names)
    }

    fn borrow_mut(&self) -> Result<RefMut<'_, FakeState>, FsError> {
        self.state.try_borrow_mut().map_err(borrow_error_mut)
    }

    fn begin(
        &self,
        operation: FakeOperation,
        path: &Path,
        target: Option<&Path>,
    ) -> Result<Option<FaultOutcome>, FsError> {
        let mut state = self.borrow_mut()?;
        state.call_count = state.call_count.saturating_add(1);
        let call_number = state.call_count;
        state.log.push(CallLog {
            call_number,
            operation,
            path: path.to_path_buf(),
            target: target.map(Path::to_path_buf),
        });
        let outcome = state.faults.get(&call_number).copied();
        match outcome {
            Some(FaultOutcome::FailBefore(kind)) => Err(FsError::new(kind)),
            None => match state.operation_faults.get(&operation).copied() {
                Some(kind) => Err(FsError::new(kind)),
                None => Ok(None),
            },
            _ => Ok(outcome),
        }
    }
}

impl Default for MemoryFileSystem {
    fn default() -> Self {
        Self::new()
    }
}

impl FileSystem for MemoryFileSystem {
    fn create_dir_all(&mut self, path: &Path) -> Result<(), FsError> {
        let _ = self.begin(FakeOperation::CreateDirectory, path, None)?;
        let mut state = self.borrow_mut()?;
        if state.files.contains_key(path) {
            return Err(FsError::new(FsErrorKind::AlreadyExists));
        }
        state.directories.insert(path.to_path_buf());
        Ok(())
    }

    fn list_directory(&mut self, path: &Path) -> Result<Vec<DirectoryEntry>, FsError> {
        let _ = self.begin(FakeOperation::ListDirectory, path, None)?;
        let state = self.state.try_borrow().map_err(borrow_error)?;
        if !state.directories.contains(path) {
            return Err(FsError::new(FsErrorKind::NotFound));
        }
        let mut entries = Vec::new();
        for (file_path, bytes) in &state.files {
            if file_path.parent() != Some(path) {
                continue;
            }
            if let Some(name) = file_path.file_name() {
                entries.push(DirectoryEntry::new(
                    OsString::from(name),
                    FsEntryKind::File,
                    u64::try_from(bytes.len()).unwrap_or(u64::MAX),
                ));
            }
        }
        for directory in &state.directories {
            if directory.parent() != Some(path) {
                continue;
            }
            if let Some(name) = directory.file_name() {
                entries.push(DirectoryEntry::new(
                    OsString::from(name),
                    FsEntryKind::Directory,
                    0,
                ));
            }
        }
        Ok(entries)
    }

    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> Result<(), FsError> {
        let outcome = self.begin(FakeOperation::WriteFile, path, None)?;
        let stored = match outcome {
            Some(FaultOutcome::After {
                partial_write: true,
                ..
            }) => {
                let split = bytes.len() / 2;
                bytes.get(..split).unwrap_or(&[]).to_vec()
            }
            _ => bytes.to_vec(),
        };
        let mut state = self.borrow_mut()?;
        state.files.insert(path.to_path_buf(), stored);
        finish_after(outcome)
    }

    fn sync_file(&mut self, path: &Path) -> Result<(), FsError> {
        let outcome = self.begin(FakeOperation::SyncFile, path, None)?;
        let state = self.state.try_borrow().map_err(borrow_error)?;
        if !state.files.contains_key(path) {
            return Err(FsError::new(FsErrorKind::NotFound));
        }
        finish_after(outcome)
    }

    fn read_file(&mut self, path: &Path) -> Result<Vec<u8>, FsError> {
        let outcome = self.begin(FakeOperation::ReadFile, path, None)?;
        let state = self.state.try_borrow().map_err(borrow_error)?;
        let mut bytes = state
            .files
            .get(path)
            .cloned()
            .ok_or(FsError::new(FsErrorKind::NotFound))?;
        if matches!(outcome, Some(FaultOutcome::CorruptRead)) {
            if let Some(first) = bytes.first_mut() {
                *first ^= 0x01;
            }
            return Ok(bytes);
        }
        finish_after(outcome)?;
        Ok(bytes)
    }

    fn rename_replace(&mut self, from: &Path, to: &Path) -> Result<(), FsError> {
        let outcome = self.begin(FakeOperation::Rename, from, Some(to))?;
        let mut state = self.borrow_mut()?;
        let bytes = state
            .files
            .remove(from)
            .ok_or(FsError::new(FsErrorKind::NotFound))?;
        state.files.insert(to.to_path_buf(), bytes);
        finish_after(outcome)
    }

    fn remove_file(&mut self, path: &Path) -> Result<(), FsError> {
        let outcome = self.begin(FakeOperation::RemoveFile, path, None)?;
        let mut state = self.borrow_mut()?;
        state
            .files
            .remove(path)
            .ok_or(FsError::new(FsErrorKind::NotFound))?;
        finish_after(outcome)
    }

    fn sync_directory(&mut self, path: &Path) -> Result<(), FsError> {
        let outcome = self.begin(FakeOperation::SyncDirectory, path, None)?;
        let state = self.state.try_borrow().map_err(borrow_error)?;
        if !state.directories.contains(path) {
            return Err(FsError::new(FsErrorKind::NotFound));
        }
        finish_after(outcome)
    }
}

fn finish_after(outcome: Option<FaultOutcome>) -> Result<(), FsError> {
    match outcome {
        Some(FaultOutcome::After { kind, .. }) => Err(FsError::new(kind)),
        _ => Ok(()),
    }
}

fn borrow_error(_error: std::cell::BorrowError) -> FsError {
    FsError::new(FsErrorKind::Other)
}

fn borrow_error_mut(_error: std::cell::BorrowMutError) -> FsError {
    FsError::new(FsErrorKind::Other)
}
