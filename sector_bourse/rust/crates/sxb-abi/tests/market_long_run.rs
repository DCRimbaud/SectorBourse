//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/tests/market_long_run.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   通过公开生产应用 API 驱动完整多标的股票运行时，在真实临时目录上验证 1,000 游戏日
//!   市场推进、运行时/订单/账本提交、公开事件窗口、磁盘多轮发布与重启重建。
//!
//! 边界与不变量：
//!   测试只使用生产 `HostRuntimeBootstrap`、`LiveCashStockRuntimeV1`、`LiveMarketStateV1`、
//!   `advance_live_market_session` 与规范编解码器，不复制或伪造业务状态转换；测试侧文档只把
//!   这些生产 owner 的规范快照绑定为一个可持久化载荷，不构成第二套生产存档格式。
//!   每次磁盘发布、回读、重建都逐字节比较同一规范载荷，恢复后的 owner 必须再次通过生产哈希
//!   与跨 owner 校验后才能继续推进。失败注入只改变真实文件系统包装器的单步结果。
//!
//! 失败与恢复：
//!   任一候选块写入、同步、回读或 manifest 替换失败都不得替换已确认 manifest；截断与位翻转
//!   必须 fail closed，不得返回部分状态。已确认 manifest 与内容块损坏时只允许恢复失败。
//!
//! 已知风险：
//!   ABI120/121 的私有 JNI 分派胶水由 `sxb-abi` 单元测试覆盖，本黑盒测试覆盖其依赖的生产
//!   应用 owner、规范快照内容与真实磁盘存储；进程掉电和真实 Campaign 宿主仍属实机验收。
//!
//! 最近修改：2026-12-30
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::ffi::OsString;
use std::fs;
use std::hint::black_box;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Instant, SystemTime, UNIX_EPOCH};
use sxb_application::pending_public_events::{
    PublicEventFactV1, PublicEventRecordOutcomeV1, PublicEventStoreV1, PublicPriceUpdateFactV1,
    PublicPriceUpdateStateV1,
};
use sxb_application::{
    advance_live_market_session, decode_host_runtime_bootstrap_json,
    decode_live_cash_stock_snapshot, decode_live_market_state, encode_live_cash_stock_snapshot,
    encode_live_market_state, live_committed_state_hash_v5, market_advance_request_hash,
    LiveCashStockRuntimeV1, LiveMarketAdvancePlanV1, LiveMarketSideDomainStateV1,
    LiveMarketStateV1,
};
use sxb_market::{
    MarketClockTargetV1, MarketDayOpenFactsV1, MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1,
};
use sxb_orders::{OrderSubmissionCommandV1, OrderType, TimeInForce};
use sxb_snapshot_vnext::{
    encode_snapshot, DiskSnapshotStore, SnapshotBlobStore, SnapshotErrorKind, SnapshotFileSystem,
    SnapshotLimits, SnapshotOptions, SnapshotRepository, StdSnapshotFileSystem,
    DISK_STORE_LOCK_FILE_NAME, MANIFEST_KEY,
};
use sxb_types::{OrderSide, Price, Quantity};

const FULL_MARKET_INSTRUMENTS: usize = 16;
const LONG_RUN_DAYS: u64 = 1_000;
const EVENTS_PER_DAY: usize = 6;
const ORDER_INTERVAL_DAYS: u64 = 5;
const ADVANCE_BATCH_DAYS: u64 = 5;
const CHECKPOINT_INTERVAL_DAYS: u64 = 100;
const REPEATED_PUBLISH_COUNT: usize = 3;
const CORE_BUILD_ID: &str = "sxb-wp5-market-long-run-v1";
const DOCUMENT_SCHEMA_VERSION: u32 = 1;
const ACCOUNT_IDS: [&str; 2] = ["acct-long-run-a", "acct-long-run-b"];
const ACCOUNT_CASH_MINOR_UNITS: i64 = 1_000_000_000_000_000;
const PRICE_VARIATION_SEED: u64 = 0x5eed_2026_1222;
const MAX_TEST_PRICE_RAW: i64 = 10_000_000_000;
const EXPECTED_FINAL_PAYLOAD_BYTES: usize = 22_777_354;
const EXPECTED_FINAL_CHUNK_COUNT: usize = 87;
const EXPECTED_FINAL_LEDGER_TRANSACTIONS: usize = 402;
const EXPECTED_FINAL_MARKET_STATE_HASH: &str =
    "dd6b7fa109e06ec533a93d05633df3332afe165b6217f3c8a3b446ed57f2e449";
const EXPECTED_FINAL_RUNTIME_STATE_HASH: &str =
    "21a76922f92e508cd180cd2d27dcd43460010ef5e8e9b25ebdb97e1918ea7bbe";
const EXPECTED_FINAL_COMMITTED_STATE_HASH: &str =
    "ac4ff9bd5730b9c6176b866454d7dcb827ce986f2101b241c236487b503f7e29";

type TestResult<T> = Result<T, Box<dyn Error>>;

static NEXT_TEMP_ID: AtomicU64 = AtomicU64::new(1);

#[derive(Clone)]
struct PersistentWorld {
    runtime: LiveCashStockRuntimeV1,
    market: LiveMarketStateV1,
    public_events: PublicEventStoreV1,
    primary_instrument_id: String,
    bootstrap_hash: String,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DurableDocument {
    schema_version: u32,
    generation_id: String,
    primary_instrument_id: String,
    bootstrap_hash: String,
    runtime_state_hash: String,
    market_state_hash: String,
    public_event_state_hash: String,
    committed_state_hash: String,
    runtime_snapshot_json: String,
    market_state_json: String,
    public_events_json: String,
}

#[derive(Clone, Debug)]
struct CheckpointObservation {
    day_id: u64,
    payload_bytes: usize,
    chunk_count: usize,
    physical_files: usize,
    public_events: usize,
    receipts: usize,
    official_closes: usize,
    fills: usize,
    nonterminal_orders: usize,
    reserved_minor_units: i128,
    market_state_hash: String,
    runtime_state_hash: String,
    committed_state_hash: String,
}

struct TestDirectory {
    path: PathBuf,
}

impl TestDirectory {
    fn new(label: &str) -> TestResult<Self> {
        let base = PathBuf::from(env!("CARGO_TARGET_TMPDIR"));
        fs::create_dir_all(&base)?;
        let clock = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |duration| duration.as_nanos());
        let id = NEXT_TEMP_ID.fetch_add(1, Ordering::Relaxed);
        let path = base.join(format!(
            "sxb-wp5-market-{label}-{}-{clock}-{id}",
            std::process::id()
        ));
        fs::create_dir_all(&path)?;
        Ok(Self { path })
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TestDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum FaultOperation {
    Write,
    SyncFile,
    Rename,
    Remove,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum FaultEffect {
    ErrorBefore(io::ErrorKind),
    FlipLastByteAfterWrite,
    TruncateHalfAfterWrite,
}

#[derive(Clone, Debug)]
struct ArmedFault {
    operation: FaultOperation,
    target: PathBuf,
    effect: FaultEffect,
}

#[derive(Debug, Default)]
struct FaultFileSystem {
    inner: StdSnapshotFileSystem,
    fault: Option<ArmedFault>,
}

impl FaultFileSystem {
    fn arm(&mut self, operation: FaultOperation, target: &Path, effect: FaultEffect) {
        self.fault = Some(ArmedFault {
            operation,
            target: target.to_path_buf(),
            effect,
        });
    }

    fn clear_fault(&mut self) {
        self.fault = None;
    }

    fn take_fault(&mut self, operation: FaultOperation, target: &Path) -> Option<FaultEffect> {
        let matches = self
            .fault
            .as_ref()
            .is_some_and(|fault| fault.operation == operation && fault.target == target);
        if matches {
            self.fault.take().map(|fault| fault.effect)
        } else {
            None
        }
    }
}

impl SnapshotFileSystem for FaultFileSystem {
    fn create_dir_all(&mut self, path: &Path) -> io::Result<()> {
        self.inner.create_dir_all(path)
    }

    fn list_file_names(&mut self, path: &Path) -> io::Result<Vec<OsString>> {
        self.inner.list_file_names(path)
    }

    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        match self.take_fault(FaultOperation::Write, path) {
            None => self.inner.write_file(path, bytes),
            Some(FaultEffect::ErrorBefore(kind)) => Err(io::Error::new(
                kind,
                format!("injected write failure for {}", path.display()),
            )),
            Some(FaultEffect::FlipLastByteAfterWrite) => {
                self.inner.write_file(path, bytes)?;
                let mut written = self.inner.read_file(path)?;
                let last = written.last_mut().ok_or_else(|| {
                    io::Error::new(io::ErrorKind::InvalidData, "injected empty candidate write")
                })?;
                *last ^= 0x40;
                self.inner.write_file(path, &written)
            }
            Some(FaultEffect::TruncateHalfAfterWrite) => {
                let half = bytes.len().checked_div(2).unwrap_or(0);
                let prefix = bytes.get(..half).ok_or_else(|| {
                    io::Error::new(io::ErrorKind::InvalidData, "injected truncation bound")
                })?;
                self.inner.write_file(path, prefix)
            }
        }
    }

    fn sync_file(&mut self, path: &Path) -> io::Result<()> {
        match self.take_fault(FaultOperation::SyncFile, path) {
            None => self.inner.sync_file(path),
            Some(FaultEffect::ErrorBefore(kind)) => Err(io::Error::new(
                kind,
                format!("injected sync failure for {}", path.display()),
            )),
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported sync fault effect",
            )),
        }
    }

    fn read_file(&mut self, path: &Path) -> io::Result<Vec<u8>> {
        self.inner.read_file(path)
    }

    fn rename_replace(&mut self, from: &Path, to: &Path) -> io::Result<()> {
        match self.take_fault(FaultOperation::Rename, to) {
            None => self.inner.rename_replace(from, to),
            Some(FaultEffect::ErrorBefore(kind)) => Err(io::Error::new(
                kind,
                format!("injected rename failure for {}", to.display()),
            )),
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported rename fault effect",
            )),
        }
    }

    fn remove_file(&mut self, path: &Path) -> io::Result<()> {
        match self.take_fault(FaultOperation::Remove, path) {
            None => self.inner.remove_file(path),
            Some(FaultEffect::ErrorBefore(kind)) => Err(io::Error::new(
                kind,
                format!("injected remove failure for {}", path.display()),
            )),
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported remove fault effect",
            )),
        }
    }

    fn sync_directory(&mut self, path: &Path) -> io::Result<()> {
        self.inner.sync_directory(path)
    }
}

#[cfg_attr(
    debug_assertions,
    ignore = "显式 WP5 1,000 日发布构建门禁；调试门禁运行短故障与恢复场景"
)]
#[test]
fn full_market_thousand_day_real_disk_recovery_is_deterministic() -> TestResult<()> {
    assert_eq!(
        LONG_RUN_DAYS.checked_rem(ADVANCE_BATCH_DAYS),
        Some(0),
        "long-run days must divide into exact production advance batches"
    );
    let temporary_directory = TestDirectory::new("thousand-day")?;
    let root = temporary_directory.path().join("snapshots");
    let mut world = bootstrap_full_market()?;
    let mut orders_submitted = 0_usize;
    let mut checkpoints = Vec::new();
    let mut previous_receipts = 0_usize;
    let mut previous_official_closes = 0_usize;
    let mut previous_checkpoint_fills = 0_usize;
    let batch_count = LONG_RUN_DAYS / ADVANCE_BATCH_DAYS;

    // 每批仍由生产协调器逐日执行收盘、官方收盘认证与次日开市，只把 5 日合成一次候选事务；
    // 这样保留每个游戏日的真实状态转换，同时限制测试自身的重复克隆成本。
    for batch_index in 0..batch_count {
        run_market_advance_batch(&mut world, batch_index, &mut orders_submitted)?;
        let day_id = world.market.clock().day_id();
        let receipts = world.market.receipts().len();
        let official_closes = world.market.official_close_history().snapshot_count();
        assert_eq!(
            receipts,
            usize::try_from(batch_index + 1)?,
            "one committed receipt must exist per production advance transaction"
        );
        assert!(
            receipts >= previous_receipts,
            "market receipt history must not shrink between commits"
        );
        assert_eq!(
            official_closes,
            usize::try_from(batch_index + 1)?
                .checked_mul(usize::try_from(ADVANCE_BATCH_DAYS)?)
                .ok_or("closed day count overflow")?
                .checked_mul(FULL_MARKET_INSTRUMENTS)
                .ok_or("official close count overflow")?
        );
        assert!(official_closes >= previous_official_closes);
        previous_receipts = receipts;
        previous_official_closes = official_closes;
        assert!(
            world.public_events.len() <= EVENTS_PER_DAY,
            "evicted public-event window must keep at most one committed day after market advance"
        );

        if day_id > 1 && (day_id - 1) % CHECKPOINT_INTERVAL_DAYS == 0 {
            let repeats = if day_id == LONG_RUN_DAYS + 1 {
                REPEATED_PUBLISH_COUNT
            } else {
                1
            };
            let observation = persist_reload_and_compare(&root, &mut world, repeats)?;
            assert_eq!(observation.day_id, day_id);
            assert_eq!(observation.receipts, receipts);
            assert_eq!(observation.official_closes, official_closes);
            assert!(observation.fills >= previous_checkpoint_fills);
            previous_checkpoint_fills = observation.fills;
            assert_eq!(observation.public_events, world.public_events.len());
            assert_eq!(observation.nonterminal_orders, 0);
            assert_eq!(observation.reserved_minor_units, 0);
            assert!(observation.physical_files >= 2);
            assert_eq!(
                observation.physical_files,
                1_usize
                    .checked_add(observation.chunk_count)
                    .ok_or("physical file count overflow")?
            );
            checkpoints.push(observation);
        }
    }

    assert_eq!(
        checkpoints.len(),
        usize::try_from(LONG_RUN_DAYS / CHECKPOINT_INTERVAL_DAYS)?,
        "every configured checkpoint must complete through a fresh disk open"
    );
    let final_world = world.clone();
    assert_eq!(final_world.market.clock().day_id(), 1_001);
    assert_eq!(final_world.market.ledger_tick(), LONG_RUN_DAYS);
    assert_eq!(
        final_world.market.clock().lanes().markets().len(),
        FULL_MARKET_INSTRUMENTS
    );
    for instrument_id in full_market_instrument_ids() {
        assert_eq!(
            final_world
                .market
                .price_history()
                .samples(&instrument_id)
                .len(),
            usize::try_from(LONG_RUN_DAYS + 1)?,
            "each market lane must retain one committed sample per game day"
        );
    }
    assert_eq!(
        final_world.market.official_close_history().snapshot_count(),
        usize::try_from(LONG_RUN_DAYS)?
            .checked_mul(FULL_MARKET_INSTRUMENTS)
            .ok_or("final official close count overflow")?
    );
    assert_eq!(
        final_world.market.receipts().len(),
        usize::try_from(batch_count)?
    );
    assert_eq!(final_world.public_events.len(), EVENTS_PER_DAY);
    assert_eq!(
        final_world
            .public_events
            .observations_for_signal(1_001)?
            .len(),
        EVENTS_PER_DAY
    );
    let final_snapshot = final_world.runtime.capture_snapshot()?;
    assert_eq!(final_snapshot.orders().fills().len(), orders_submitted);
    assert_eq!(
        final_snapshot
            .orders()
            .orders()
            .iter()
            .filter(|order| !order.status().is_terminal())
            .count(),
        0
    );
    let mut final_ledger_transactions = 0_usize;
    for transactions in final_snapshot.ledger().transactions_by_account().values() {
        final_ledger_transactions = final_ledger_transactions
            .checked_add(transactions.len())
            .ok_or("final ledger transaction count overflow")?;
    }
    assert_eq!(
        final_ledger_transactions,
        EXPECTED_FINAL_LEDGER_TRANSACTIONS
    );
    assert_eq!(
        orders_submitted,
        usize::try_from(LONG_RUN_DAYS / ORDER_INTERVAL_DAYS)?
    );

    let before_repeat = encode_world(&final_world)?;
    let before_receipts = final_world.market.receipts().len();
    let before_events = final_world.public_events.len();
    let mut repeat_world = final_world.clone();
    let repeat_observation =
        persist_reload_and_compare(&root, &mut repeat_world, REPEATED_PUBLISH_COUNT)?;
    assert_eq!(repeat_observation.payload_bytes, before_repeat.len());
    assert_eq!(repeat_world.market.receipts().len(), before_receipts);
    assert_eq!(repeat_world.public_events.len(), before_events);
    assert_eq!(encode_world(&repeat_world)?, before_repeat);
    let first = checkpoints.first().ok_or("first checkpoint is missing")?;
    let last = checkpoints.last().ok_or("last checkpoint is missing")?;
    assert!(
        last.payload_bytes > first.payload_bytes,
        "committed historical evidence should grow with retained market days"
    );
    // 业务历史按设计增长，但保存/重载自身不得增加回执、事件或订单工作集；
    // 固定完整 1,000 日轨迹后，后续任何漂移都会在哈希或字节长度上暴露。
    assert_eq!(
        last.payload_bytes,
        EXPECTED_FINAL_PAYLOAD_BYTES,
        "actual chunks={} marketHash={} runtimeHash={} committedHash={}",
        last.chunk_count,
        last.market_state_hash,
        last.runtime_state_hash,
        last.committed_state_hash
    );
    assert_eq!(last.chunk_count, EXPECTED_FINAL_CHUNK_COUNT);
    assert_eq!(last.market_state_hash, EXPECTED_FINAL_MARKET_STATE_HASH);
    assert_eq!(last.runtime_state_hash, EXPECTED_FINAL_RUNTIME_STATE_HASH);
    assert_eq!(
        last.committed_state_hash,
        EXPECTED_FINAL_COMMITTED_STATE_HASH
    );
    assert!(
        last.physical_files > 0 && last.physical_files == 1 + last.chunk_count,
        "manifest plus referenced chunks must equal physical files"
    );
    let runtime_clone_ns = average_clone_nanos(&final_world.runtime, 8);
    let market_clone_ns = average_clone_nanos(&final_world.market, 8);
    let ledger_clone_ns = average_clone_nanos(final_world.runtime.ledger(), 8);
    let positions_clone_ns = average_clone_nanos(final_world.runtime.positions(), 8);
    let orders_clone_ns = average_clone_nanos(final_world.runtime.orders(), 8);
    let runtime_hash_ns = average_result_nanos(|| final_world.runtime.state_hash(), 8);
    let ledger_hash_ns = average_result_nanos(|| final_world.runtime.ledger().state_hash(), 8);
    let positions_hash_ns =
        average_result_nanos(|| final_world.runtime.positions().state_hash(), 8);
    println!(
        "wp5-full-market-long-run instruments={} accounts={} days={} orders={} fills={} ledger_transactions={} checkpoints={} first_payload={} final_payload={} final_chunks={} final_physical_files={} receipts={} official_closes={} public_events={} market_state_hash={} runtime_state_hash={} committed_state_hash={} runtime_clone_ns={} market_clone_ns={} ledger_clone_ns={} positions_clone_ns={} orders_clone_ns={} runtime_hash_ns={} ledger_hash_ns={} positions_hash_ns={}",
        FULL_MARKET_INSTRUMENTS,
        ACCOUNT_IDS.len(),
        LONG_RUN_DAYS,
        orders_submitted,
        final_snapshot.orders().fills().len(),
        final_ledger_transactions,
        checkpoints.len(),
        first.payload_bytes,
        last.payload_bytes,
        last.chunk_count,
        last.physical_files,
        final_world.market.receipts().len(),
        final_world.market.official_close_history().snapshot_count(),
        final_world.public_events.len(),
        last.market_state_hash,
        last.runtime_state_hash,
        last.committed_state_hash,
        runtime_clone_ns,
        market_clone_ns,
        ledger_clone_ns,
        positions_clone_ns,
        orders_clone_ns,
        runtime_hash_ns,
        ledger_hash_ns,
        positions_hash_ns
    );
    drop(temporary_directory);
    assert!(!root.exists());
    Ok(())
}

fn average_clone_nanos<T: Clone>(value: &T, iterations: u32) -> u128 {
    let started = Instant::now();
    for _ in 0..iterations {
        black_box(value.clone());
    }
    started.elapsed().as_nanos() / u128::from(iterations)
}

fn average_result_nanos<T, E>(
    mut operation: impl FnMut() -> Result<T, E>,
    iterations: u32,
) -> u128 {
    let started = Instant::now();
    for _ in 0..iterations {
        let _ = black_box(operation());
    }
    started.elapsed().as_nanos() / u128::from(iterations)
}

#[test]
fn candidate_faults_keep_last_valid_market_snapshot_and_physical_file_count() -> TestResult<()> {
    let mut baseline = bootstrap_full_market()?;
    let mut orders = 0_usize;
    for step in 0..40_u64 {
        run_one_day(&mut baseline, step, &mut orders)?;
    }
    let baseline_payload = encode_world(&baseline)?;
    let mut candidate = baseline.clone();
    run_one_day(&mut candidate, 40, &mut orders)?;
    let candidate_payload = encode_world(&candidate)?;
    assert_ne!(baseline_payload, candidate_payload);
    let options = SnapshotOptions::default();

    #[derive(Clone, Copy, Debug)]
    enum CandidateFault {
        ContentBitFlip,
        ContentTruncate,
        ContentSyncError,
        ManifestSyncError,
        ManifestTruncate,
        ManifestRenameError,
    }

    for (case_index, case) in [
        CandidateFault::ContentBitFlip,
        CandidateFault::ContentTruncate,
        CandidateFault::ContentSyncError,
        CandidateFault::ManifestSyncError,
        CandidateFault::ManifestTruncate,
        CandidateFault::ManifestRenameError,
    ]
    .into_iter()
    .enumerate()
    {
        let temporary_directory = TestDirectory::new(&format!("candidate-fault-{case_index}"))?;
        let root = temporary_directory.path().join("store");
        let mut store =
            DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
        let baseline_published =
            SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &baseline_payload, options)?;
        assert!(baseline_published.cleanup().is_complete());
        let baseline_files = entry_names(&root)?;
        let baseline_count = baseline_files.len();
        let candidate_blocks = encode_snapshot(CORE_BUILD_ID, &candidate_payload, options)?;
        let new_content_block = candidate_blocks
            .blocks()
            .iter()
            .find(|block| !store.path_for_key(block.key()).exists())
            .ok_or("candidate snapshot did not create a new content block")?;
        let content_final = store.path_for_key(new_content_block.key());
        let content_temporary = store.temporary_path_for_key(new_content_block.key());
        let manifest_final = store.path_for_key(MANIFEST_KEY);
        let manifest_temporary = store.temporary_path_for_key(MANIFEST_KEY);

        let (operation, target, effect) = match case {
            CandidateFault::ContentBitFlip => (
                FaultOperation::Write,
                content_temporary.as_path(),
                FaultEffect::FlipLastByteAfterWrite,
            ),
            CandidateFault::ContentTruncate => (
                FaultOperation::Write,
                content_temporary.as_path(),
                FaultEffect::TruncateHalfAfterWrite,
            ),
            CandidateFault::ContentSyncError => (
                FaultOperation::SyncFile,
                content_temporary.as_path(),
                FaultEffect::ErrorBefore(io::ErrorKind::StorageFull),
            ),
            CandidateFault::ManifestSyncError => (
                FaultOperation::SyncFile,
                manifest_temporary.as_path(),
                FaultEffect::ErrorBefore(io::ErrorKind::PermissionDenied),
            ),
            CandidateFault::ManifestTruncate => (
                FaultOperation::Write,
                manifest_temporary.as_path(),
                FaultEffect::TruncateHalfAfterWrite,
            ),
            CandidateFault::ManifestRenameError => (
                FaultOperation::Rename,
                manifest_final.as_path(),
                FaultEffect::ErrorBefore(io::ErrorKind::Other),
            ),
        };
        store.file_system_mut().arm(operation, target, effect);

        let failure =
            SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &candidate_payload, options)
                .err()
                .ok_or_else(|| format!("candidate fault {case:?} unexpectedly published"))?;
        assert!(
            matches!(
                failure.kind(),
                SnapshotErrorKind::StoreFailure | SnapshotErrorKind::ReadbackMismatch
            ),
            "{case:?}: unexpected failure kind {:?}: {}",
            failure.kind(),
            failure.diagnostic()
        );
        assert_eq!(entry_names(&root)?.len(), baseline_count, "{case:?}");
        assert_no_temporary_files(&root, &format!("{case:?}"))?;
        assert!(!content_final.exists(), "{case:?}");
        drop(store);

        let mut reopened = DiskSnapshotStore::open(&root)?;
        let opened = SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())?;
        assert_eq!(
            opened.payload(),
            baseline_payload.as_slice(),
            "{case:?}: last valid snapshot was not preserved"
        );
        drop(reopened);
        assert_cleaned(temporary_directory)?;
    }
    Ok(())
}

#[test]
fn failed_rotation_cleanup_is_recoverable_without_snapshot_or_key_growth() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("rotation-failure")?;
    let root = temporary_directory.path().join("store");
    let mut baseline = bootstrap_full_market()?;
    let mut orders = 0_usize;
    for step in 0..40_u64 {
        run_one_day(&mut baseline, step, &mut orders)?;
    }
    let baseline_payload = encode_world(&baseline)?;
    let mut candidate = baseline.clone();
    run_one_day(&mut candidate, 40, &mut orders)?;
    let candidate_payload = encode_world(&candidate)?;
    let options = SnapshotOptions::default();
    let candidate_keys = encode_snapshot(CORE_BUILD_ID, &candidate_payload, options)?
        .blocks()
        .iter()
        .map(|block| block.key().to_owned())
        .collect::<BTreeSet<_>>();

    let mut store = DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
    let baseline_published =
        SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &baseline_payload, options)?;
    assert!(baseline_published.cleanup().is_complete());
    let obsolete_key = baseline_published
        .manifest()
        .chunks()
        .iter()
        .map(|descriptor| descriptor.content_key().to_owned())
        .find(|key| !candidate_keys.contains(key))
        .ok_or("candidate did not replace any baseline content block")?;
    let obsolete_path = store.path_for_key(&obsolete_key);
    store.file_system_mut().arm(
        FaultOperation::Remove,
        &obsolete_path,
        FaultEffect::ErrorBefore(io::ErrorKind::PermissionDenied),
    );

    let candidate_published =
        SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &candidate_payload, options)?;
    assert!(!candidate_published.cleanup().is_complete());
    assert!(obsolete_path.exists());
    let reopened_payload = SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?
        .payload()
        .to_vec();
    assert_eq!(reopened_payload, candidate_payload);

    store.file_system_mut().clear_fault();
    let retry =
        SnapshotRepository::cleanup_unreferenced(&mut store, candidate_published.manifest());
    assert!(retry.is_complete());
    assert!(!obsolete_path.exists());
    let expected_files = 1_usize
        .checked_add(candidate_published.manifest().chunk_count())
        .ok_or("expected physical file count overflow")?;
    assert_eq!(entry_names(&root)?.len(), expected_files);
    drop(store);

    let mut reopened = DiskSnapshotStore::open(&root)?;
    assert_eq!(
        SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())?.payload(),
        candidate_payload.as_slice()
    );
    drop(reopened);
    assert_cleaned(temporary_directory)?;
    Ok(())
}

#[test]
fn committed_truncation_and_bit_flips_fail_closed() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("committed-corruption")?;
    let root = temporary_directory.path().join("store");
    let mut world = bootstrap_full_market()?;
    let mut orders = 0_usize;
    run_one_day(&mut world, 0, &mut orders)?;
    let payload = encode_world(&world)?;
    let options = SnapshotOptions::default();
    let mut store = DiskSnapshotStore::open(&root)?;
    let published = SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &payload, options)?;
    assert!(published.cleanup().is_complete());
    let manifest_path = store.path_for_key(MANIFEST_KEY);
    let content_key = published
        .manifest()
        .chunks()
        .first()
        .ok_or("published snapshot has no content block")?
        .content_key();
    let content_path = store.path_for_key(&content_key);
    let manifest_bytes = fs::read(&manifest_path)?;
    let content_bytes = fs::read(&content_path)?;
    drop(store);

    truncate_file_half(&manifest_path)?;
    let failure = reopen_failure(&root)?;
    assert_eq!(failure.kind(), SnapshotErrorKind::Truncated);
    fs::write(&manifest_path, &manifest_bytes)?;

    let mut flipped_manifest = manifest_bytes.clone();
    flip_last_byte(&mut flipped_manifest)?;
    fs::write(&manifest_path, flipped_manifest)?;
    let failure = reopen_failure(&root)?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ManifestHashMismatch);
    fs::write(&manifest_path, &manifest_bytes)?;

    truncate_file_half(&content_path)?;
    let failure = reopen_failure(&root)?;
    assert_eq!(failure.kind(), SnapshotErrorKind::Truncated);
    fs::write(&content_path, &content_bytes)?;

    let mut flipped_content = content_bytes.clone();
    flip_last_byte(&mut flipped_content)?;
    fs::write(&content_path, flipped_content)?;
    let failure = reopen_failure(&root)?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ContentHashMismatch);
    fs::write(&content_path, &content_bytes)?;

    let mut reopened = DiskSnapshotStore::open(&root)?;
    assert_eq!(
        SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())?.payload(),
        payload.as_slice()
    );
    drop(reopened);
    assert_cleaned(temporary_directory)?;
    Ok(())
}

fn bootstrap_full_market() -> TestResult<PersistentWorld> {
    let result = decode_host_runtime_bootstrap_json(&full_market_request().to_string())?;
    assert_eq!(result.market_count, FULL_MARKET_INSTRUMENTS);
    assert_eq!(result.account_count, ACCOUNT_IDS.len());
    assert_eq!(
        result.primary_instrument_id,
        full_market_instrument_ids()[0]
    );
    let public_events = PublicEventStoreV1::empty()?;
    Ok(PersistentWorld {
        runtime: result.runtime,
        market: result.market_state,
        public_events,
        primary_instrument_id: result.primary_instrument_id,
        bootstrap_hash: result.bootstrap_hash,
    })
}

fn full_market_request() -> Value {
    let instrument_ids = full_market_instrument_ids();
    let mut markets = Vec::with_capacity(FULL_MARKET_INSTRUMENTS);
    let mut lanes = Vec::with_capacity(FULL_MARKET_INSTRUMENTS);
    for (index, instrument_id) in instrument_ids.iter().enumerate() {
        markets.push(market_metadata(instrument_id, index));
        lanes.push(observed_lane(instrument_id, base_price(index)));
    }
    let accounts = ACCOUNT_IDS
        .iter()
        .map(|account_id| {
            json!({
                "accountId": account_id,
                "cashMinorUnits": ACCOUNT_CASH_MINOR_UNITS,
                "positions": []
            })
        })
        .collect::<Vec<_>>();
    json!({
        "schemaVersion": 1,
        "runtimeId": "runtime-wp5-full-market",
        "generation": "0000000001",
        "dayId": 1,
        "tick": 0,
        "ticksPerDay": 1,
        "maxActiveOrders": 64,
        "primaryInstrumentId": instrument_ids[0],
        "reservationPolicy": {
            "policyId": "wp5-reservation-v1",
            "priceBufferBps": 0,
            "impactBufferBps": 0,
            "feeRateBps": 5,
            "minimumFeeMinorUnits": 1
        },
        "impactPolicy": {
            "pressureRetentionPpm": 1_000_000,
            "pressurePerTurnoverBps": 20,
            "playerPressureCapBps": 100,
            "regimePressureTargetBps": 0,
            "mathAlgorithmVersion": "market-math-liquidity-v2"
        },
        "marketConfiguration": {
            "multiInstrumentEnabled": true,
            "maximumInstrumentCount": FULL_MARKET_INSTRUMENTS,
            "synchronizedClockRequired": true,
            "dynamicInstrumentRegistrationEnabled": false
        },
        "markets": markets,
        "firstDayObservation": {
            "dayId": 1,
            "lanes": lanes
        },
        "accounts": accounts
    })
}

fn full_market_instrument_ids() -> Vec<String> {
    (0..FULL_MARKET_INSTRUMENTS)
        .map(|index| format!("equity:market-{index:02}"))
        .collect()
}

fn market_metadata(instrument_id: &str, index: usize) -> Value {
    json!({
        "instrumentId": instrument_id,
        "instrumentKind": "STOCK",
        "code": format!("MKT{:02}", index),
        "lotSizeUnits": 1,
        "tickSizeRaw": 1,
        "marginPolicyId": "margin-default-v1",
        "liquidityPolicyId": "liquidity-default-v1",
        "displayNameKey": format!("sxb.company.equity.market{index:02}"),
        "status": "ACTIVE",
        "terminationPolicyId": null,
        "frozenFallbackReferencePriceRaw": null,
        "volatilityState": "NORMAL",
        "eventTags": [],
        "instrumentAvailability": "TRADABLE"
    })
}

fn observed_lane(instrument_id: &str, reference_price_raw: i64) -> Value {
    json!({
        "kind": "OBSERVED",
        "instrumentId": instrument_id,
        "externalReferencePriceRaw": reference_price_raw,
        "sharesOutstandingUnits": 1_000_000,
        "liquidityPolicy": {
            "dailyLiquidityRatePpm": 10_000,
            "totalSpreadRatePpm": 10_000,
            "maximumDailyVolumeUnits": 1_000_000_000_i64
        },
        "tickAllocationPolicyVersion": 1,
        "tickShareFactorPpm": 1_000_000,
        "companyEvidenceHash": "a".repeat(64),
        "valuationEvidenceHash": "b".repeat(64),
        "participant": {
            "expectedWarRiskBpsMinorUnits": 0,
            "previousLiquiditySnapshotHash": "0".repeat(64),
            "open": {
                "inputId": format!("participant-open-{instrument_id}"),
                "configHash": "c".repeat(64),
                "participantPolicyVersion": 1,
                "instrumentStateVersion": 1,
                "participantStateHash": "d".repeat(64),
                "previousDaySummaryHash": null,
                "retailActivityDeltaPpm": 0,
                "institutionActivityDeltaPpm": 0,
                "factionActivityDeltaPpm": 0,
                "retailParticipationPpm": 250_000,
                "institutionParticipationPpm": 250_000,
                "factionParticipationPpm": 250_000,
                "externalFlowPressureBpsMinorUnits": 0,
                "attentionPpm": 0,
                "liquidityStressPpm": 0,
                "borrowSupplyHintUnits": 0,
                "dataQuality": "VALID"
            },
            "liquidity": {
                "inputId": format!("participant-liquidity-{instrument_id}"),
                "retailFlowPpm": 0,
                "institutionFlowPpm": 0,
                "factionFlowPpm": 0,
                "retailParticipationPpm": 250_000,
                "institutionParticipationPpm": 250_000,
                "factionParticipationPpm": 250_000,
                "flowPressureBpsMinorUnits": 0
            }
        }
    })
}

fn base_price(index: usize) -> i64 {
    100_000_i64.saturating_add(i64::try_from(index).unwrap_or(0).saturating_mul(5_000))
}

fn run_one_day(
    world: &mut PersistentWorld,
    step: u64,
    orders_submitted: &mut usize,
) -> TestResult<()> {
    let day_id = world.market.clock().day_id();
    assert_eq!(day_id, step.saturating_add(1));
    if day_id.checked_rem(ORDER_INTERVAL_DAYS) == Some(0) {
        let order_index = day_id
            .checked_div(ORDER_INTERVAL_DAYS)
            .and_then(|value| value.checked_sub(1))
            .ok_or("single-day order index underflow")?;
        submit_market_order(world, order_index, day_id)?;
        *orders_submitted = orders_submitted
            .checked_add(1)
            .ok_or("submitted order count overflow")?;
    }
    record_public_events(world, day_id)?;
    let target_day = day_id.checked_add(1).ok_or("next day overflow")?;
    let facts = build_next_day_facts(&world.market, target_day)?;
    let request_id = format!("wp5-market-advance-{target_day:04}");
    let request_hash = market_advance_request_hash(&request_id)?;
    let target = MarketClockTargetV1::new(target_day, 0)?;
    let plan = LiveMarketAdvancePlanV1 {
        request_id,
        request_hash,
        target,
        day_open_facts: BTreeMap::from([(target_day, facts)]),
        company_day_observations: Vec::new(),
    };
    let outcome = advance_live_market_session(
        world.runtime.clone(),
        world.market.clone(),
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan,
    )?;
    assert!(
        !outcome.replayed,
        "fresh deterministic request must not replay an old receipt"
    );
    world.runtime = outcome.runtime;
    world.market = outcome.market;
    world
        .public_events
        .advance_to_day(i64::try_from(target_day)?)?;
    Ok(())
}

fn run_market_advance_batch(
    world: &mut PersistentWorld,
    batch_index: u64,
    orders_submitted: &mut usize,
) -> TestResult<()> {
    let start_day = world.market.clock().day_id();
    let expected_start = batch_index
        .checked_mul(ADVANCE_BATCH_DAYS)
        .and_then(|value| value.checked_add(1))
        .ok_or("batch start day overflow")?;
    assert_eq!(start_day, expected_start);
    submit_market_order(world, batch_index, start_day)?;
    *orders_submitted = orders_submitted
        .checked_add(1)
        .ok_or("submitted order count overflow")?;
    record_public_events_range(world, start_day, ADVANCE_BATCH_DAYS)?;
    let target_day = start_day
        .checked_add(ADVANCE_BATCH_DAYS)
        .ok_or("batch target day overflow")?;
    let mut day_open_facts = BTreeMap::new();
    for offset in 0..ADVANCE_BATCH_DAYS {
        let open_day = start_day
            .checked_add(offset)
            .and_then(|value| value.checked_add(1))
            .ok_or("batch day-open day overflow")?;
        day_open_facts.insert(open_day, build_next_day_facts(&world.market, open_day)?);
    }
    let request_id = format!("wp5-market-batch-{target_day:04}");
    let request_hash = market_advance_request_hash(&request_id)?;
    let plan = LiveMarketAdvancePlanV1 {
        request_id,
        request_hash,
        target: MarketClockTargetV1::new(target_day, 0)?,
        day_open_facts,
        company_day_observations: Vec::new(),
    };
    let outcome = advance_live_market_session(
        world.runtime.clone(),
        world.market.clone(),
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan,
    )?;
    assert!(!outcome.replayed);
    world.runtime = outcome.runtime;
    world.market = outcome.market;
    world
        .public_events
        .advance_to_day(i64::try_from(target_day)?)?;
    assert_eq!(world.public_events.len(), EVENTS_PER_DAY);
    Ok(())
}

fn submit_market_order(
    world: &mut PersistentWorld,
    interval_index: u64,
    day_id: u64,
) -> TestResult<()> {
    let instrument_index = usize::try_from(interval_index)?
        .checked_rem(FULL_MARKET_INSTRUMENTS)
        .ok_or("instrument index remainder")?;
    let account_index = usize::try_from(interval_index)?
        .checked_div(FULL_MARKET_INSTRUMENTS)
        .and_then(|value| value.checked_rem(ACCOUNT_IDS.len()))
        .ok_or("account index remainder")?;
    let instrument_id = full_market_instrument_ids()
        .get(instrument_index)
        .cloned()
        .ok_or("instrument id missing")?;
    let account_id = ACCOUNT_IDS
        .get(account_index)
        .copied()
        .ok_or("account id missing")?;
    let ask = world
        .market
        .view()
        .quote(&instrument_id)
        .ok_or("market quote missing")?
        .ask();
    let quantity = Quantity::from_units(10)?;
    let command = OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id,
        OrderType::Limit,
        OrderSide::Buy,
        quantity,
        Some(ask),
        None,
        None,
        TimeInForce::Day,
        world.runtime.generation_id(),
        format!("wp5-order-idem-{day_id:04}"),
        world.market.ledger_tick(),
        0,
    )?;
    world.runtime.submit(&command, world.market.view())?;
    Ok(())
}

fn record_public_events(world: &mut PersistentWorld, day_id: u64) -> TestResult<()> {
    append_public_events_for_day(world, day_id)?;
    let expected = if day_id == 1 {
        EVENTS_PER_DAY
    } else {
        EVENTS_PER_DAY
            .checked_mul(2)
            .ok_or("public event window overflow")?
    };
    assert_eq!(world.public_events.len(), expected);
    Ok(())
}

fn record_public_events_range(
    world: &mut PersistentWorld,
    first_day: u64,
    days: u64,
) -> TestResult<()> {
    for offset in 0..days {
        let day_id = first_day
            .checked_add(offset)
            .ok_or("public event day overflow")?;
        append_public_events_for_day(world, day_id)?;
    }
    let maximum_active_days = days
        .checked_add(1)
        .ok_or("public event active day overflow")?;
    let maximum_window = usize::try_from(maximum_active_days)?
        .checked_mul(EVENTS_PER_DAY)
        .ok_or("public event window overflow")?;
    assert!(world.public_events.len() >= EVENTS_PER_DAY);
    assert!(world.public_events.len() <= maximum_window);
    Ok(())
}

fn append_public_events_for_day(world: &mut PersistentWorld, day_id: u64) -> TestResult<()> {
    for slot in 0..EVENTS_PER_DAY {
        let fact = public_event(day_id, slot)?;
        let first = world.public_events.record_fact(fact.clone())?;
        assert!(matches!(
            first,
            PublicEventRecordOutcomeV1::Added | PublicEventRecordOutcomeV1::UpdatedFirstObservedDay
        ));
        let duplicate = world.public_events.record_fact(fact)?;
        assert_eq!(duplicate, PublicEventRecordOutcomeV1::Duplicate);
    }
    Ok(())
}

fn public_event(day_id: u64, slot: usize) -> TestResult<PublicEventFactV1> {
    let day_u64 = day_id;
    let slot_u64 = u64::try_from(slot)?;
    let instrument_count = u64::try_from(FULL_MARKET_INSTRUMENTS)?;
    let market_index = day_u64
        .wrapping_add(slot_u64)
        .checked_rem(instrument_count)
        .unwrap_or(0);
    let event_type = [
        "market.transaction",
        "facility.status",
        "convoy.arrival",
        "price.signal",
        "participant.flow",
        "company.disclosure",
    ]
    .get(slot.checked_rem(6).unwrap_or(0))
    .copied()
    .ok_or("event type missing")?;
    let event_id = format!("wp5-event-{day_id:04}-{slot:02}");
    let market_id = format!("market-{market_index:02}");
    let faction_id = format!("faction-{:02}", day_u64.checked_rem(8).unwrap_or(0));
    let related = vec![
        "commodity-00".to_owned(),
        "commodity-01".to_owned(),
        "commodity-02".to_owned(),
    ];
    let slot_offset = i64::try_from(slot)?
        .checked_mul(10)
        .ok_or("event slot timestamp overflow")?;
    let timestamp = i64::try_from(day_id)?
        .checked_mul(1_000)
        .and_then(|value| value.checked_add(slot_offset))
        .ok_or("event timestamp overflow")?;
    let price_updates = if slot.checked_rem(2) == Some(0) {
        vec![PublicPriceUpdateFactV1::new(
            &market_id,
            "commodity-00",
            PublicPriceUpdateStateV1::Cheap,
            Some(100_i64.saturating_add(i64::try_from(day_id.checked_rem(50).unwrap_or(0))?)),
            Some(120_i64.saturating_add(i64::try_from(day_id.checked_rem(50).unwrap_or(0))?)),
            Some(50),
            Some(10),
            timestamp,
        )?]
    } else {
        Vec::new()
    };
    Ok(PublicEventFactV1::new(
        i64::try_from(day_id)?,
        true,
        event_type,
        &event_id,
        "signal-attention",
        &market_id,
        &faction_id,
        &related,
        price_updates,
    )?)
}

fn build_next_day_facts(
    market: &LiveMarketStateV1,
    target_day: u64,
) -> TestResult<MarketDayOpenFactsV1> {
    let clock = market.clock();
    let mut lanes = BTreeMap::new();
    for (index, (instrument_id, lane)) in clock.lanes().markets().iter().enumerate() {
        let snapshot = lane.snapshot();
        let day_state = lane.day_state();
        let facts = MarketDayOpenLaneFactsV1::new(MarketDayOpenLaneInputV1 {
            instrument_id: instrument_id.clone(),
            reference_price: next_reference_price(target_day, index)?,
            spread_bps: snapshot.spread_bps(),
            effective_spread_bps: snapshot.effective_spread_bps(),
            base_volume_at_open: snapshot.base_volume_at_open(),
            tick_budgets: day_state.tick_budget().to_vec(),
            liquidity_policy_version: snapshot.liquidity_policy_version(),
            liquidity_policy_hash: snapshot.liquidity_policy_hash().to_owned(),
            tick_allocation_policy_version: day_state.tick_allocation_policy_version(),
            tick_allocation_policy_hash: day_state.tick_allocation_policy_hash().to_owned(),
            tick_allocation_curve_hash: day_state.tick_allocation_curve_hash().to_owned(),
            participant_open_input_id: snapshot.participant_open_input_id().to_owned(),
            participant_open_input_hash: snapshot.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: snapshot.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: snapshot
                .participant_liquidity_input_hash()
                .to_owned(),
            market_base_snapshot_hash: snapshot.market_base_snapshot_hash().to_owned(),
            instrument_status: lane.instrument_status(),
            instrument_availability: lane.availability(),
            participant_context: None,
        })?;
        lanes.insert(instrument_id.clone(), facts);
    }
    Ok(MarketDayOpenFactsV1::new(
        target_day,
        clock.generation_id().to_string(),
        clock.ticks_per_day(),
        lanes,
    )?)
}

fn next_reference_price(day_id: u64, instrument_index: usize) -> TestResult<Price> {
    let base = base_price(instrument_index);
    let mixed = mix64(
        PRICE_VARIATION_SEED
            ^ day_id.wrapping_mul(0x9e37_79b9_7f4a_7c15)
            ^ u64::try_from(instrument_index)?.wrapping_mul(0xbf58_476d_1ce4_e5b9),
    );
    let basis_points = i64::try_from(mixed.checked_rem(201).unwrap_or(0))?
        .checked_sub(100)
        .ok_or("basis point underflow")?;
    let delta = base
        .checked_mul(basis_points)
        .and_then(|value| value.checked_div(10_000))
        .ok_or("price delta overflow")?;
    let raw = base.checked_add(delta).ok_or("reference price overflow")?;
    if raw <= 0 || raw > MAX_TEST_PRICE_RAW {
        return Err("reference price outside test market domain".into());
    }
    Ok(Price::from_raw(raw)?)
}

fn mix64(mut value: u64) -> u64 {
    value = value.wrapping_add(0x9e37_79b9_7f4a_7c15);
    value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    value ^ (value >> 31)
}

fn encode_world(world: &PersistentWorld) -> TestResult<Vec<u8>> {
    // 测试侧文档只组合生产 owner 的规范快照并绑定生产 v5 committed hash；
    // 所有业务转换、恢复校验与哈希都以 sxb-application 输出为准。
    let snapshot = world.runtime.capture_snapshot()?;
    let runtime_state_hash = snapshot.state_hash().to_owned();
    let market_state_hash = world.market.state_hash().to_owned();
    let public_event_state_hash = world.public_events.state_hash().to_owned();
    let committed_state_hash = compute_committed_state_hash(
        &runtime_state_hash,
        &market_state_hash,
        &public_event_state_hash,
        &world.primary_instrument_id,
        &world.bootstrap_hash,
    )?;
    let document = DurableDocument {
        schema_version: DOCUMENT_SCHEMA_VERSION,
        generation_id: world.runtime.generation_id().to_string(),
        primary_instrument_id: world.primary_instrument_id.clone(),
        bootstrap_hash: world.bootstrap_hash.clone(),
        runtime_state_hash,
        market_state_hash,
        public_event_state_hash,
        committed_state_hash,
        runtime_snapshot_json: encode_live_cash_stock_snapshot(&snapshot)?,
        market_state_json: encode_live_market_state(&world.market)?,
        public_events_json: world.public_events.encode_snapshot()?,
    };
    Ok(serde_json::to_vec(&document)?)
}

fn decode_world(bytes: &[u8]) -> TestResult<PersistentWorld> {
    let document: DurableDocument = serde_json::from_slice(bytes)?;
    if document.schema_version != DOCUMENT_SCHEMA_VERSION {
        return Err("durable document schema version is unsupported".into());
    }
    if serde_json::to_vec(&document)?.as_slice() != bytes {
        return Err("durable document is not canonical JSON".into());
    }
    let market = decode_live_market_state(&document.market_state_json)?;
    if encode_live_market_state(&market)? != document.market_state_json {
        return Err("market snapshot is not canonical".into());
    }
    let snapshot = decode_live_cash_stock_snapshot(&document.runtime_snapshot_json)?;
    if encode_live_cash_stock_snapshot(&snapshot)? != document.runtime_snapshot_json {
        return Err("runtime snapshot is not canonical".into());
    }
    let runtime = LiveCashStockRuntimeV1::restore(snapshot.clone(), market.view())?;
    if runtime.capture_snapshot()? != snapshot {
        return Err("restored runtime differs from decoded snapshot".into());
    }
    let public_events = PublicEventStoreV1::decode_snapshot(&document.public_events_json)?;
    if public_events.encode_snapshot()? != document.public_events_json {
        return Err("public event snapshot is not canonical".into());
    }
    if document.runtime_state_hash != snapshot.state_hash()
        || document.market_state_hash != market.state_hash()
        || document.public_event_state_hash != public_events.state_hash()
    {
        return Err("durable document state hash field is inconsistent".into());
    }
    let expected_committed = live_committed_state_hash_v5(
        &document.runtime_state_hash,
        &document.market_state_hash,
        Some(&document.primary_instrument_id),
        Some(&document.bootstrap_hash),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(&document.public_event_state_hash),
    )?;
    if expected_committed != document.committed_state_hash {
        return Err("durable document committed state hash does not re-derive".into());
    }
    if document.generation_id != runtime.generation_id().to_string() {
        return Err("durable document generation differs from runtime".into());
    }
    Ok(PersistentWorld {
        runtime,
        market,
        public_events,
        primary_instrument_id: document.primary_instrument_id,
        bootstrap_hash: document.bootstrap_hash,
    })
}

fn persist_reload_and_compare(
    root: &Path,
    world: &mut PersistentWorld,
    repeat_count: usize,
) -> TestResult<CheckpointObservation> {
    if repeat_count == 0 {
        return Err("repeat publish count must be positive".into());
    }
    let payload = encode_world(world)?;
    let options = SnapshotOptions::default();
    let mut store = DiskSnapshotStore::open(root)?;
    let published = SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &payload, options)?;
    assert!(published.cleanup().is_complete());
    assert!(root.join(DISK_STORE_LOCK_FILE_NAME).is_file());
    let expected_chunks = published.manifest().chunk_count();
    let expected_files = 1_usize
        .checked_add(expected_chunks)
        .ok_or("physical file count overflow")?;
    let stable_names = entry_names(root)?;
    assert_eq!(stable_names.len(), expected_files);
    assert_no_temporary_files(root, "successful publish")?;
    let stable_keys = store.keys()?;
    for _ in 1..repeat_count {
        let repeated = SnapshotRepository::publish(&mut store, CORE_BUILD_ID, &payload, options)?;
        assert!(repeated.cleanup().is_complete());
        assert_eq!(entry_names(root)?, stable_names);
        assert_eq!(store.keys()?, stable_keys);
    }
    assert_eq!(store.keys()?.len(), expected_files);
    drop(store);

    let mut reopened_store = DiskSnapshotStore::open(root)?;
    let opened = SnapshotRepository::reopen(&mut reopened_store, SnapshotLimits::default())?;
    assert_eq!(opened.payload(), payload.as_slice());
    assert_eq!(opened.manifest().core_build_id(), CORE_BUILD_ID);
    let restored = decode_world(opened.payload())?;
    let restored_payload = encode_world(&restored)?;
    assert_eq!(restored_payload, payload);
    assert_eq!(
        restored.runtime.capture_snapshot()?.state_hash(),
        world.runtime.capture_snapshot()?.state_hash()
    );
    assert_eq!(restored.market.state_hash(), world.market.state_hash());
    assert_eq!(restored.public_events, world.public_events);
    let observation = observe_world(&restored, payload.len(), expected_chunks, expected_files)?;
    assert_eq!(entry_names(root)?.len(), expected_files);
    assert_no_temporary_files(root, "fresh reopen")?;
    drop(reopened_store);
    *world = restored;
    Ok(observation)
}

fn observe_world(
    world: &PersistentWorld,
    payload_bytes: usize,
    chunk_count: usize,
    physical_files: usize,
) -> TestResult<CheckpointObservation> {
    let snapshot = world.runtime.capture_snapshot()?;
    let nonterminal_orders = snapshot
        .orders()
        .orders()
        .iter()
        .filter(|order| !order.status().is_terminal())
        .count();
    let mut reserved_minor_units = 0_i128;
    for account_id in ACCOUNT_IDS {
        let (_, reserved) = world.runtime.cash_free_and_reserved(account_id)?;
        reserved_minor_units = reserved_minor_units
            .checked_add(i128::from(reserved.minor_units()))
            .ok_or("reserved amount overflow")?;
    }
    let runtime_state_hash = snapshot.state_hash().to_owned();
    let market_state_hash = world.market.state_hash().to_owned();
    let committed_state_hash = compute_committed_state_hash(
        &runtime_state_hash,
        &market_state_hash,
        world.public_events.state_hash(),
        &world.primary_instrument_id,
        &world.bootstrap_hash,
    )?;
    Ok(CheckpointObservation {
        day_id: world.market.clock().day_id(),
        payload_bytes,
        chunk_count,
        physical_files,
        public_events: world.public_events.len(),
        receipts: world.market.receipts().len(),
        official_closes: world.market.official_close_history().snapshot_count(),
        fills: snapshot.orders().fills().len(),
        nonterminal_orders,
        reserved_minor_units,
        market_state_hash,
        runtime_state_hash,
        committed_state_hash,
    })
}

fn compute_committed_state_hash(
    runtime_state_hash: &str,
    market_state_hash: &str,
    public_event_state_hash: &str,
    primary_instrument_id: &str,
    bootstrap_hash: &str,
) -> TestResult<String> {
    Ok(live_committed_state_hash_v5(
        runtime_state_hash,
        market_state_hash,
        Some(primary_instrument_id),
        Some(bootstrap_hash),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(public_event_state_hash),
    )?)
}

fn entry_names(root: &Path) -> TestResult<Vec<OsString>> {
    let mut names = Vec::new();
    for entry in fs::read_dir(root)? {
        let name = entry?.file_name();
        if name.to_str() == Some(DISK_STORE_LOCK_FILE_NAME) {
            continue;
        }
        names.push(name);
    }
    names.sort();
    Ok(names)
}

fn assert_no_temporary_files(root: &Path, label: &str) -> TestResult<()> {
    for name in entry_names(root)? {
        let text = name.to_string_lossy();
        assert!(
            !text.starts_with("sxb-tmp-") && !text.ends_with(".tmp"),
            "{label}: temporary file was not cleaned: {text}"
        );
        assert!(
            text.starts_with("sxb-key-"),
            "{label}: unexpected non-snapshot artifact exists: {text}"
        );
    }
    Ok(())
}

fn truncate_file_half(path: &Path) -> TestResult<()> {
    let mut bytes = fs::read(path)?;
    let half = bytes.len().checked_div(2).unwrap_or(0);
    bytes.truncate(half);
    fs::write(path, bytes)?;
    Ok(())
}

fn flip_last_byte(bytes: &mut [u8]) -> TestResult<()> {
    let last = bytes
        .last_mut()
        .ok_or("cannot flip an empty persisted file")?;
    *last ^= 0x01;
    Ok(())
}

fn reopen_failure(root: &Path) -> TestResult<sxb_snapshot_vnext::SnapshotError> {
    let mut store = DiskSnapshotStore::open(root)?;
    SnapshotRepository::reopen(&mut store, SnapshotLimits::default())
        .err()
        .ok_or_else(|| "damaged snapshot unexpectedly reopened".into())
}

fn assert_cleaned(directory: TestDirectory) -> TestResult<()> {
    let path = directory.path().to_path_buf();
    drop(directory);
    assert!(
        !path.exists(),
        "test directory was not cleaned: {}",
        path.display()
    );
    Ok(())
}
