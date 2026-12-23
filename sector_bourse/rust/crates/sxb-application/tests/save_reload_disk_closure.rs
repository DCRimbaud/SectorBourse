//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/save_reload_disk_closure.rs
//! Crate：sxb-application
//!
//! 职责：
//!   以真实系统临时目录承载 `PublicationTextStoreV1`，验证生产六域 `SaveReloadServiceV1`
//!   的写入、文件同步、原子替换、根最后可见、重开读取、故障回滚、损坏拒绝和重复发布不增长。
//!
//! 边界与不变量：
//!   测试适配器只映射测试键到十六进制文件名，不解释业务载荷；每个用例拥有独立临时目录并在
//!   结束时清理。
//!
//! 失败语义：
//!   任一写入序号注入失败后，重新打开独立实例必须只看到完整旧代或无代次；已提交文件损坏必须
//!   fail closed，不能静默回退。
//!
//! 已知风险：
//!   Windows 不提供安全的目录句柄同步包装，目录项刷盘在此测试适配器上退化；这不能替代
//!   B12 的真实 Campaign `PersistentData` 重载与掉电证据。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use sxb_application::{
    GenerationAssemblyRequestV1, GenerationOwnerPayloadsV1, SaveReloadRequestV1,
    SaveReloadServiceV1,
};
use sxb_corporate::{
    decode_company_lifecycle_snapshot, CompaniesStatePartV1, CorporateStatePartV1,
};
use sxb_ledger::decode_snapshot as decode_ledger_snapshot;
use sxb_orders::{decode_order_snapshot, OrderReservationPolicyV1};
use sxb_positions::decode_position_snapshot;
use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
use sxb_statestore::{
    decode_root, encode_accounts_part, encode_domain_placeholder, GenerationDomain,
    GenerationManifest, PublicationTextStoreV1, RootEnvelope, RootLastLoadResultV1,
    StateStoreError,
};
use sxb_types::{GenerationId, Money, RateBps};

const MARKET_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const POSITIONS_JSON: &str = include_str!("../../../fixtures/position/position-v1.json");
const ORDERS_JSON: &str =
    include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const LEDGER_JSON: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
const COMPANIES_JSON: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const JOURNAL_JSON: &str =
    include_str!("../../../fixtures/journal/sector-bourse-journal-empty-wallet-v1.json");
const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

static NEXT_DIRECTORY: AtomicU64 = AtomicU64::new(1);

struct TemporaryDirectory {
    path: PathBuf,
}

impl TemporaryDirectory {
    fn new() -> TestResult<Self> {
        let base = std::env::temp_dir();
        loop {
            let sequence = NEXT_DIRECTORY.fetch_add(1, Ordering::Relaxed);
            let path = base.join(format!(
                "sxb-save-reload-disk-{}-{sequence}",
                std::process::id()
            ));
            match fs::create_dir(&path) {
                Ok(()) => return Ok(Self { path }),
                Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(error) => return Err(error.into()),
            }
        }
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TemporaryDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

struct FilePublicationStore {
    root: PathBuf,
    fail_put_at: Option<usize>,
    put_count: usize,
}

impl FilePublicationStore {
    fn new(root: PathBuf, fail_put_at: Option<usize>) -> TestResult<Self> {
        fs::create_dir_all(&root)?;
        Ok(Self {
            root,
            fail_put_at,
            put_count: 0,
        })
    }

    fn path_for_key(&self, key: &str) -> PathBuf {
        self.root
            .join(format!("{}.key", encode_hex(key.as_bytes())))
    }

    fn temporary_path_for_key(&self, key: &str) -> PathBuf {
        self.root
            .join(format!("{}.tmp", encode_hex(key.as_bytes())))
    }

    fn file_count(&self) -> TestResult<usize> {
        let mut count = 0_usize;
        for entry in fs::read_dir(&self.root)? {
            let entry = entry?;
            if entry.path().extension().and_then(|value| value.to_str()) == Some("key") {
                count = count.checked_add(1).ok_or("file count overflow")?;
            }
        }
        Ok(count)
    }

    fn corrupt_first_value(&self) -> TestResult<()> {
        let mut paths = Vec::new();
        for entry in fs::read_dir(&self.root)? {
            let path = entry?.path();
            if path.extension().and_then(|value| value.to_str()) == Some("key") {
                paths.push(path);
            }
        }
        paths.sort();
        let path = paths.first().ok_or("disk publication has no key files")?;
        let mut bytes = fs::read(path)?;
        if let Some(last) = bytes.last_mut() {
            *last ^= 0x01;
        }
        fs::write(path, bytes)?;
        Ok(())
    }
}

impl PublicationTextStoreV1 for FilePublicationStore {
    fn keys(&mut self) -> Result<Vec<String>, String> {
        let mut keys = Vec::new();
        let entries = fs::read_dir(&self.root).map_err(|error| error.to_string())?;
        for entry in entries {
            let path = entry.map_err(|error| error.to_string())?.path();
            if path.extension().and_then(|value| value.to_str()) != Some("key") {
                continue;
            }
            let stem = path
                .file_stem()
                .and_then(|value| value.to_str())
                .ok_or_else(|| "disk publication filename is not UTF-8".to_owned())?;
            let key = decode_hex(stem)
                .and_then(|bytes| String::from_utf8(bytes).ok())
                .ok_or_else(|| "disk publication filename is not canonical hex".to_owned())?;
            keys.push(key);
        }
        keys.sort();
        Ok(keys)
    }

    fn get(&mut self, key: &str) -> Result<Option<String>, String> {
        let path = self.path_for_key(key);
        match fs::read(&path) {
            Ok(bytes) => String::from_utf8(bytes)
                .map(Some)
                .map_err(|error| format!("stored publication value is not UTF-8: {error}")),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
            Err(error) => Err(format!("read publication key {key}: {error}")),
        }
    }

    fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
        self.put_count = self
            .put_count
            .checked_add(1)
            .ok_or_else(|| "publication put count overflow".to_owned())?;
        if self.fail_put_at == Some(self.put_count) {
            return Err(format!(
                "injected disk put failure at call {}",
                self.put_count
            ));
        }
        let final_path = self.path_for_key(key);
        let temporary = self.temporary_path_for_key(key);
        let write_result = (|| -> std::io::Result<()> {
            let mut file = OpenOptions::new()
                .create(true)
                .truncate(true)
                .write(true)
                .open(&temporary)?;
            file.write_all(value.as_bytes())?;
            file.flush()?;
            file.sync_all()?;
            let readback = fs::read(&temporary)?;
            if readback != value.as_bytes() {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::InvalidData,
                    "temporary publication readback mismatch",
                ));
            }
            fs::rename(&temporary, &final_path)?;
            sync_directory(&self.root)
        })();
        if let Err(error) = write_result {
            let _ = fs::remove_file(&temporary);
            return Err(format!("write publication key {key}: {error}"));
        }
        Ok(())
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        let path = self.path_for_key(key);
        match fs::remove_file(&path) {
            Ok(()) => sync_directory(&self.root)
                .map_err(|error| format!("sync publication root: {error}")),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(error) => Err(format!("remove publication key {key}: {error}")),
        }
    }
}

#[cfg(unix)]
fn sync_directory(path: &Path) -> std::io::Result<()> {
    std::fs::File::open(path)?.sync_all()
}

#[cfg(not(unix))]
fn sync_directory(_path: &Path) -> std::io::Result<()> {
    Ok(())
}

fn encode_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::new();
    for byte in bytes {
        let high = usize::from(byte >> 4);
        let low = usize::from(byte & 0x0f);
        if let (Some(high), Some(low)) = (HEX.get(high), HEX.get(low)) {
            output.push(char::from(*high));
            output.push(char::from(*low));
        }
    }
    output
}

fn decode_hex(value: &str) -> Option<Vec<u8>> {
    if value.len().checked_rem(2) != Some(0) {
        return None;
    }
    let bytes = value.as_bytes();
    let mut output = Vec::with_capacity(bytes.len().checked_div(2)?);
    for pair in bytes.chunks_exact(2) {
        let high = char::from(*pair.first()?).to_digit(16)?;
        let low = char::from(*pair.get(1)?).to_digit(16)?;
        output.push(u8::try_from(high.checked_mul(16)?.checked_add(low)?).ok()?);
    }
    Some(output)
}

fn canonical(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn generation_one() -> TestResult<GenerationId> {
    Ok(GenerationId::parse("0000000001")?)
}

fn complete_parts(generation_id: GenerationId) -> TestResult<BTreeMap<String, String>> {
    let positions = decode_position_snapshot(canonical(POSITIONS_JSON))?;
    let orders = decode_order_snapshot(canonical(ORDERS_JSON))?;
    let ledger = decode_ledger_snapshot(canonical(LEDGER_JSON))?;
    let policy = OrderReservationPolicyV1::new(
        "cash-reservation-v1".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )?;
    let accounts = sxb_statestore::AccountsPartV1::new(
        "runtime-assembly".to_owned(),
        generation_id,
        vec![
            "org.sectorbourse.ledger".to_owned(),
            "org.sectorbourse.orders".to_owned(),
            "org.sectorbourse.positions".to_owned(),
        ],
        "a".repeat(64),
        policy,
        positions,
        orders,
        ledger,
    )?;
    let accounts = encode_accounts_part(&accounts)?;
    let companies_snapshot = decode_company_lifecycle_snapshot(canonical(COMPANIES_JSON))?;
    let companies = CompaniesStatePartV1::new(generation_id, &companies_snapshot)?;
    let corporate = CorporateStatePartV1::new(
        generation_id,
        &TerminationEventSnapshotV1::empty()?,
        &TerminationStoreSnapshotV1::empty()?,
        &companies_snapshot,
    )?;
    let history = encode_domain_placeholder(GenerationDomain::History)?;
    let market_source = canonical(MARKET_JSON).to_owned();
    sxb_application::decode_runtime_fill_market_part(&market_source)?;
    let journal_source = canonical(JOURNAL_JSON).to_owned();
    let journal = sxb_application::decode_sector_bourse_journal(&journal_source)?;
    if sxb_application::encode_sector_bourse_journal(&journal)? != journal_source {
        return Err("journal fixture is not canonical".into());
    }
    Ok(BTreeMap::from([
        (GenerationDomain::Market.key(generation_id), market_source),
        (GenerationDomain::Accounts.key(generation_id), accounts),
        (
            GenerationDomain::Companies.key(generation_id),
            companies.payload().to_owned(),
        ),
        (
            GenerationDomain::Corporate.key(generation_id),
            corporate.payload().to_owned(),
        ),
        (GenerationDomain::History.key(generation_id), history),
        (GenerationDomain::Journal.key(generation_id), journal_source),
    ]))
}

fn save_request() -> TestResult<SaveReloadRequestV1> {
    let generation_id = generation_one()?;
    let parts = complete_parts(generation_id)?;
    Ok(SaveReloadRequestV1::new(
        GenerationAssemblyRequestV1::new(
            generation_id,
            "disk-save-attempt".to_owned(),
            GenerationOwnerPayloadsV1::new(parts),
        ),
        None,
        None,
    ))
}

fn root_builder(manifest: &GenerationManifest) -> Result<RootEnvelope, StateStoreError> {
    let template = decode_root(canonical(ROOT_JSON))?;
    RootEnvelope::draft(
        template.root_schema_version(),
        5,
        1,
        1,
        13,
        template.metadata().clone(),
        Some(manifest.clone()),
        None,
        None,
        None,
    )?
    .bind_root_commit_id()
}

#[test]
fn real_disk_save_reload_reopens_replays_and_fails_closed_on_corruption() -> TestResult<()> {
    let directory = TemporaryDirectory::new()?;
    let root = directory.path().join("publication");
    let request = save_request()?;
    {
        let store = FilePublicationStore::new(root.clone(), None)?;
        let mut service = SaveReloadServiceV1::new(store);
        let first = service.execute(request.clone(), |manifest, _| root_builder(manifest))?;
        let loaded = match first.loaded() {
            RootLastLoadResultV1::Generation(loaded) => loaded,
            other => return Err(format!("expected active generation, got {other:?}").into()),
        };
        assert!(loaded.selection() == &sxb_statestore::LoadedGenerationSelectionV1::Active);
        let files_after_first = service.store().file_count()?;
        let replay = service.execute(request, |manifest, _| root_builder(manifest))?;
        assert_eq!(first.publication_plan(), replay.publication_plan());
        assert_eq!(service.store().file_count()?, files_after_first);
        let store = service.into_store();
        assert_eq!(files_after_first, 7);
        drop(store);
    }
    {
        let reopened = FilePublicationStore::new(root.clone(), None)?;
        let mut service = SaveReloadServiceV1::new(reopened);
        let loaded = match service.load()? {
            RootLastLoadResultV1::Generation(loaded) => loaded,
            other => return Err(format!("expected reopened generation, got {other:?}").into()),
        };
        assert_eq!(loaded.part_set().generation_id(), generation_one()?);
    }
    {
        let store = FilePublicationStore::new(root.clone(), None)?;
        store.corrupt_first_value()?;
        let mut reopened = SaveReloadServiceV1::new(store);
        assert!(reopened.load().is_err());
    }
    Ok(())
}

#[test]
fn real_disk_failure_at_each_publish_write_rolls_back_before_root() -> TestResult<()> {
    for fail_at in 1_usize..=7 {
        let directory = TemporaryDirectory::new()?;
        let root = directory.path().join("publication");
        {
            let store = FilePublicationStore::new(root.clone(), Some(fail_at))?;
            let mut service = SaveReloadServiceV1::new(store);
            let outcome = service.execute(save_request()?, |manifest, _| root_builder(manifest));
            assert!(
                outcome.is_err(),
                "injected real disk write {fail_at} unexpectedly published"
            );
            let store = service.into_store();
            assert_eq!(store.file_count()?, 0);
        }
        let reopened = FilePublicationStore::new(root, None)?;
        let mut service = SaveReloadServiceV1::new(reopened);
        assert!(matches!(service.load()?, RootLastLoadResultV1::New));
    }
    Ok(())
}
