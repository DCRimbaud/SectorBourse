//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/stateful_shadow.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   维护旧版值型状态影子 handle，提供 create/open/command/save/snapshot/close 的进程内参考实现。
//!
//! 边界与不变量：
//!   同一 handle 只允许所属线程访问；generation/sequence/closed 状态必须闭环，panic 必须转成稳定错误。
//!
//! 已知风险：
//!   该影子只验证 JNI/handle 语义，不承载真实账本、订单或正式存档；活动句柄数量只受进程
//!   内存约束，已分配但不再活动的句柄通过单调高水位识别为关闭。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::thread::{self, ThreadId};

pub(crate) const MAX_STATEFUL_REQUEST_BYTES: usize = 1024 * 1024;

static NEXT_HANDLE_ID: AtomicU64 = AtomicU64::new(1);
static REGISTRY: OnceLock<Mutex<BTreeMap<u64, HandleEntry>>> = OnceLock::new();

#[derive(Clone, Debug, Eq, PartialEq)]
struct ShadowState {
    generation: String,
    sequence: u64,
    save_sequence: u64,
    value: i64,
    version: u64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum ShadowRuntimeError {
    Generation,
    Sequence,
    Range,
    Closed,
    Internal,
}

impl ShadowRuntimeError {
    const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::Generation => "SXB-HANDLE-GENERATION",
            Self::Sequence => "SXB-HANDLE-SEQUENCE",
            Self::Range => "SXB-HANDLE-RANGE",
            Self::Closed => "SXB-HANDLE-CLOSED",
            Self::Internal => "SXB-HANDLE-INTERNAL",
        }
    }
}

/// 供后续替换值型影子的窄接口，未来由 live runtime 适配器实现。
trait StatefulShadowRuntime: Send {
    fn open(&mut self) -> Result<ShadowState, ShadowRuntimeError>;

    fn command(
        &mut self,
        expected_generation: &str,
        expected_sequence: u64,
        operation: ShadowOperation,
        amount: i64,
    ) -> Result<ShadowState, ShadowRuntimeError>;

    fn save(
        &mut self,
        expected_generation: &str,
        expected_sequence: u64,
    ) -> Result<ShadowState, ShadowRuntimeError>;

    fn snapshot(&self) -> Result<ShadowState, ShadowRuntimeError>;

    fn close(&mut self) -> Result<(), ShadowRuntimeError>;
}

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq)]
#[serde(rename_all = "snake_case")]
enum ShadowOperation {
    Set,
    Add,
}

struct InMemoryValueShadowRuntime {
    state: ShadowState,
    closed: bool,
}

impl InMemoryValueShadowRuntime {
    fn new(generation: String, initial_value: i64) -> Result<Self, ShadowRuntimeError> {
        validate_generation(&generation)?;
        Ok(Self {
            state: ShadowState {
                generation,
                sequence: 0,
                save_sequence: 0,
                value: initial_value,
                version: 0,
            },
            closed: false,
        })
    }

    fn require_open(&self) -> Result<(), ShadowRuntimeError> {
        if self.closed {
            Err(ShadowRuntimeError::Closed)
        } else {
            Ok(())
        }
    }

    fn require_fence(
        &self,
        expected_generation: &str,
        expected_sequence: u64,
    ) -> Result<(), ShadowRuntimeError> {
        self.require_open()?;
        if expected_generation != self.state.generation {
            return Err(ShadowRuntimeError::Generation);
        }
        if expected_sequence != self.state.sequence {
            return Err(ShadowRuntimeError::Sequence);
        }
        Ok(())
    }
}

impl StatefulShadowRuntime for InMemoryValueShadowRuntime {
    fn open(&mut self) -> Result<ShadowState, ShadowRuntimeError> {
        self.require_open()?;
        Ok(self.state.clone())
    }

    fn command(
        &mut self,
        expected_generation: &str,
        expected_sequence: u64,
        operation: ShadowOperation,
        amount: i64,
    ) -> Result<ShadowState, ShadowRuntimeError> {
        self.require_fence(expected_generation, expected_sequence)?;
        let next_value = match operation {
            ShadowOperation::Set => amount,
            ShadowOperation::Add => self
                .state
                .value
                .checked_add(amount)
                .ok_or(ShadowRuntimeError::Range)?,
        };
        let next_sequence = self
            .state
            .sequence
            .checked_add(1)
            .ok_or(ShadowRuntimeError::Internal)?;
        let next_version = self
            .state
            .version
            .checked_add(1)
            .ok_or(ShadowRuntimeError::Internal)?;
        self.state.sequence = next_sequence;
        self.state.version = next_version;
        self.state.value = next_value;
        Ok(self.state.clone())
    }

    fn save(
        &mut self,
        expected_generation: &str,
        expected_sequence: u64,
    ) -> Result<ShadowState, ShadowRuntimeError> {
        self.require_fence(expected_generation, expected_sequence)?;
        self.state.save_sequence = self
            .state
            .save_sequence
            .checked_add(1)
            .ok_or(ShadowRuntimeError::Internal)?;
        Ok(self.state.clone())
    }

    fn snapshot(&self) -> Result<ShadowState, ShadowRuntimeError> {
        self.require_open()?;
        Ok(self.state.clone())
    }

    fn close(&mut self) -> Result<(), ShadowRuntimeError> {
        self.require_open()?;
        self.closed = true;
        Ok(())
    }
}

struct HandleEntry {
    owner: ThreadId,
    runtime: Box<dyn StatefulShadowRuntime>,
}

#[derive(Serialize)]
struct StatefulShadowResponse {
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    handle_id: Option<u64>,
    generation: Option<String>,
    sequence: Option<u64>,
    save_sequence: Option<u64>,
    value: Option<i64>,
    version: Option<u64>,
}

impl StatefulShadowResponse {
    fn success(status: &'static str, handle_id: u64, state: &ShadowState) -> Self {
        Self {
            status,
            diagnostic_code: None,
            handle_id: Some(handle_id),
            generation: Some(state.generation.clone()),
            sequence: Some(state.sequence),
            save_sequence: Some(state.save_sequence),
            value: Some(state.value),
            version: Some(state.version),
        }
    }

    fn closed(handle_id: u64) -> Self {
        Self {
            status: "CLOSED",
            diagnostic_code: None,
            handle_id: Some(handle_id),
            generation: None,
            sequence: None,
            save_sequence: None,
            value: None,
            version: None,
        }
    }

    fn error(handle_id: Option<u64>, diagnostic_code: &'static str) -> Self {
        Self {
            status: "ERROR",
            diagnostic_code: Some(diagnostic_code),
            handle_id,
            generation: None,
            sequence: None,
            save_sequence: None,
            value: None,
            version: None,
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CreateShadowRequest {
    generation: String,
    initial_value: i64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CommandShadowRequest {
    expected_generation: String,
    expected_sequence: u64,
    operation: ShadowOperation,
    amount: i64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct SaveShadowRequest {
    expected_generation: String,
    expected_sequence: u64,
}

fn registry() -> &'static Mutex<BTreeMap<u64, HandleEntry>> {
    REGISTRY.get_or_init(|| Mutex::new(BTreeMap::new()))
}

fn lock_registry() -> MutexGuard<'static, BTreeMap<u64, HandleEntry>> {
    match registry().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn validate_generation(value: &str) -> Result<(), ShadowRuntimeError> {
    if value.len() == 10 && value.bytes().all(|byte| byte.is_ascii_digit()) {
        Ok(())
    } else {
        Err(ShadowRuntimeError::Generation)
    }
}

fn handle_id_successor(current: u64) -> Option<u64> {
    if current == 0 || current > i64::MAX as u64 {
        return None;
    }
    current.checked_add(1)
}

fn next_handle_id() -> Result<u64, &'static str> {
    let mut current = NEXT_HANDLE_ID.load(Ordering::Relaxed);
    loop {
        let next = handle_id_successor(current).ok_or("SXB-HANDLE-EXHAUSTED")?;
        match NEXT_HANDLE_ID.compare_exchange_weak(
            current,
            next,
            Ordering::Relaxed,
            Ordering::Relaxed,
        ) {
            Ok(previous) => return Ok(previous),
            Err(actual) => current = actual,
        }
    }
}

fn is_allocated_handle_id(handle_id: u64) -> bool {
    handle_id != 0 && handle_id < NEXT_HANDLE_ID.load(Ordering::Relaxed)
}

fn take_open_handle(handle_id: u64) -> Result<HandleEntry, &'static str> {
    let owner = thread::current().id();
    let mut handles = lock_registry();
    match handles.get(&handle_id) {
        None if is_allocated_handle_id(handle_id) => Err("SXB-HANDLE-CLOSED"),
        None => Err("SXB-HANDLE-NOT-FOUND"),
        Some(entry) if entry.owner != owner => Err("SXB-HANDLE-THREAD"),
        Some(_) => handles.remove(&handle_id).ok_or("SXB-HANDLE-NOT-FOUND"),
    }
}

fn restore_open_handle(handle_id: u64, entry: HandleEntry) {
    lock_registry().insert(handle_id, entry);
}

fn mark_handle_closed(handle_id: u64) {
    lock_registry().remove(&handle_id);
}

fn run_stateful_operation(
    handle_id: u64,
    operation: impl FnOnce(&mut dyn StatefulShadowRuntime) -> Result<ShadowState, ShadowRuntimeError>,
) -> Result<ShadowState, &'static str> {
    let mut entry = take_open_handle(handle_id)?;
    let result = catch_unwind(AssertUnwindSafe(|| operation(entry.runtime.as_mut())));
    match result {
        Ok(Ok(state)) => {
            restore_open_handle(handle_id, entry);
            Ok(state)
        }
        Ok(Err(error)) => {
            restore_open_handle(handle_id, entry);
            Err(error.diagnostic_code())
        }
        Err(_) => {
            mark_handle_closed(handle_id);
            Err("SXB-ABI-PANIC")
        }
    }
}

fn serialize_response(response: &StatefulShadowResponse) -> String {
    match serde_json::to_string(response) {
        Ok(json) => json,
        Err(_) => {
            "{\"status\":\"ERROR\",\"diagnostic_code\":\"SXB-ABI-SERIALIZE\",\"handle_id\":null,\"generation\":null,\"sequence\":null,\"save_sequence\":null,\"value\":null,\"version\":null}".to_owned()
        }
    }
}

fn guarded(handle_id: Option<u64>, operation: impl FnOnce() -> StatefulShadowResponse) -> String {
    let response = match catch_unwind(AssertUnwindSafe(operation)) {
        Ok(response) => response,
        Err(_) => StatefulShadowResponse::error(handle_id, "SXB-ABI-PANIC"),
    };
    serialize_response(&response)
}

fn parse_bounded_json<T: for<'de> Deserialize<'de>>(source: &str) -> Result<T, &'static str> {
    if source.len() > MAX_STATEFUL_REQUEST_BYTES {
        return Err("SXB-ABI-CAPACITY");
    }
    serde_json::from_str(source).map_err(|_| "SXB-ABI-REQUEST")
}

/// 创建一个进程内有状态影子句柄。
pub(crate) fn create(source: &str) -> String {
    guarded(None, || {
        let request: CreateShadowRequest = match parse_bounded_json(source) {
            Ok(request) => request,
            Err(code) => return StatefulShadowResponse::error(None, code),
        };
        if validate_generation(&request.generation).is_err() {
            return StatefulShadowResponse::error(None, "SXB-HANDLE-GENERATION");
        }
        let mut handles = lock_registry();
        let handle_id = match next_handle_id() {
            Ok(handle_id) => handle_id,
            Err(code) => return StatefulShadowResponse::error(None, code),
        };
        let runtime =
            match InMemoryValueShadowRuntime::new(request.generation, request.initial_value) {
                Ok(runtime) => runtime,
                Err(error) => return StatefulShadowResponse::error(None, error.diagnostic_code()),
            };
        let state = match runtime.snapshot() {
            Ok(state) => state,
            Err(error) => return StatefulShadowResponse::error(None, error.diagnostic_code()),
        };
        handles.insert(
            handle_id,
            HandleEntry {
                owner: thread::current().id(),
                runtime: Box::new(runtime),
            },
        );
        StatefulShadowResponse::success("OPENED", handle_id, &state)
    })
}

/// 打开并观察一个现有有状态影子句柄。
pub(crate) fn open(handle_id: u64) -> String {
    guarded(Some(handle_id), || {
        match run_stateful_operation(handle_id, |runtime| runtime.open()) {
            Ok(state) => StatefulShadowResponse::success("OPENED", handle_id, &state),
            Err(code) => StatefulShadowResponse::error(Some(handle_id), code),
        }
    })
}

/// 应用一个受 generation/sequence 栅栏约束的值命令。
pub(crate) fn command(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        let request: CommandShadowRequest = match parse_bounded_json(source) {
            Ok(request) => request,
            Err(code) => return StatefulShadowResponse::error(Some(handle_id), code),
        };
        match run_stateful_operation(handle_id, |runtime| {
            runtime.command(
                &request.expected_generation,
                request.expected_sequence,
                request.operation,
                request.amount,
            )
        }) {
            Ok(state) => StatefulShadowResponse::success("COMMAND_APPLIED", handle_id, &state),
            Err(code) => StatefulShadowResponse::error(Some(handle_id), code),
        }
    })
}

/// 在内存影子中持久化一个仅值型保存进度标记。
pub(crate) fn save(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        let request: SaveShadowRequest = match parse_bounded_json(source) {
            Ok(request) => request,
            Err(code) => return StatefulShadowResponse::error(Some(handle_id), code),
        };
        match run_stateful_operation(handle_id, |runtime| {
            runtime.save(&request.expected_generation, request.expected_sequence)
        }) {
            Ok(state) => StatefulShadowResponse::success("SAVED", handle_id, &state),
            Err(code) => StatefulShadowResponse::error(Some(handle_id), code),
        }
    })
}

/// 返回一个有状态影子快照。
pub(crate) fn snapshot(handle_id: u64) -> String {
    guarded(Some(handle_id), || {
        match run_stateful_operation(handle_id, |runtime| runtime.snapshot()) {
            Ok(state) => StatefulShadowResponse::success("SNAPSHOT", handle_id, &state),
            Err(code) => StatefulShadowResponse::error(Some(handle_id), code),
        }
    })
}

/// 只关闭句柄一次；已分配 ID 的高水位让重复关闭稳定返回关闭错误。
pub(crate) fn close(handle_id: u64) -> String {
    guarded(Some(handle_id), || {
        let mut entry = match take_open_handle(handle_id) {
            Ok(entry) => entry,
            Err(code) => return StatefulShadowResponse::error(Some(handle_id), code),
        };
        let result = catch_unwind(AssertUnwindSafe(|| entry.runtime.as_mut().close()));
        mark_handle_closed(handle_id);
        match result {
            Ok(Ok(())) => StatefulShadowResponse::closed(handle_id),
            Ok(Err(error)) => StatefulShadowResponse::error(
                Some(handle_id),
                if error == ShadowRuntimeError::Closed {
                    "SXB-HANDLE-CLOSED"
                } else {
                    error.diagnostic_code()
                },
            ),
            Err(_) => StatefulShadowResponse::error(Some(handle_id), "SXB-ABI-PANIC"),
        }
    })
}

#[cfg(test)]
mod tests {
    use super::{close, command, create, open, save, snapshot};
    use serde_json::Value;
    use std::sync::{mpsc, Mutex, MutexGuard};

    static TEST_LOCK: Mutex<()> = Mutex::new(());

    fn test_guard() -> MutexGuard<'static, ()> {
        TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn create_handle() -> Result<u64, Box<dyn std::error::Error>> {
        let value = response(&create(
            "{\"generation\":\"0000000009\",\"initial_value\":10}",
        ))?;
        value["handle_id"]
            .as_u64()
            .ok_or_else(|| "handle id missing".into())
    }

    #[test]
    fn lifecycle_commands_save_snapshot_and_close_are_deterministic(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle = create_handle()?;
        assert_eq!(response(&open(handle))?["status"], "OPENED");
        let command_result = response(&command(
            handle,
            "{\"expected_generation\":\"0000000009\",\"expected_sequence\":0,\"operation\":\"add\",\"amount\":5}",
        ))?;
        assert_eq!(command_result["status"], "COMMAND_APPLIED");
        assert_eq!(command_result["sequence"], 1);
        assert_eq!(command_result["value"], 15);
        let saved = response(&save(
            handle,
            "{\"expected_generation\":\"0000000009\",\"expected_sequence\":1}",
        ))?;
        assert_eq!(saved["status"], "SAVED");
        assert_eq!(saved["save_sequence"], 1);
        assert_eq!(response(&snapshot(handle))?["value"], 15);
        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        assert_eq!(
            response(&close(handle))?["diagnostic_code"],
            "SXB-HANDLE-CLOSED"
        );
        Ok(())
    }

    #[test]
    fn generation_sequence_invalid_handle_and_thread_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle = create_handle()?;
        assert_eq!(
            response(&command(
                handle,
                "{\"expected_generation\":\"0000000010\",\"expected_sequence\":0,\"operation\":\"set\",\"amount\":1}",
            ))?["diagnostic_code"],
            "SXB-HANDLE-GENERATION"
        );
        assert_eq!(
            response(&command(
                handle,
                "{\"expected_generation\":\"0000000009\",\"expected_sequence\":99,\"operation\":\"set\",\"amount\":1}",
            ))?["diagnostic_code"],
            "SXB-HANDLE-SEQUENCE"
        );
        assert_eq!(
            response(&snapshot(u64::MAX))?["diagnostic_code"],
            "SXB-HANDLE-NOT-FOUND"
        );
        let (sender, receiver) = mpsc::channel();
        let _thread = std::thread::spawn(move || {
            let _ = sender.send(snapshot(handle));
        });
        assert_eq!(
            response(&receiver.recv()?)?["diagnostic_code"],
            "SXB-HANDLE-THREAD"
        );
        let _ = close(handle);
        Ok(())
    }

    #[test]
    fn bounded_request_and_checked_value_range_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let oversized = create(&"x".repeat(super::MAX_STATEFUL_REQUEST_BYTES + 1));
        assert_eq!(response(&oversized)?["diagnostic_code"], "SXB-ABI-CAPACITY");
        let handle = create_handle()?;
        assert_eq!(
            response(&command(
                handle,
                "{\"expected_generation\":\"0000000009\",\"expected_sequence\":0,\"operation\":\"add\",\"amount\":9223372036854775807}",
            ))?["diagnostic_code"],
            "SXB-HANDLE-RANGE"
        );
        let _ = close(handle);
        Ok(())
    }

    #[test]
    fn panic_is_converted_to_stable_error() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let output = super::guarded(Some(77), || {
            std::panic::resume_unwind(Box::new("injected panic"));
        });
        assert_eq!(response(&output)?["diagnostic_code"], "SXB-ABI-PANIC");
        Ok(())
    }

    #[test]
    fn runtime_panic_tombstones_the_handle() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle = super::next_handle_id().map_err(str::to_owned)?;
        super::lock_registry().insert(
            handle,
            super::HandleEntry {
                owner: std::thread::current().id(),
                runtime: Box::new(PanicRuntime),
            },
        );
        let result = response(&command(
            handle,
            "{\"expected_generation\":\"0000000009\",\"expected_sequence\":0,\"operation\":\"set\",\"amount\":1}",
        ))?;
        assert_eq!(result["diagnostic_code"], "SXB-ABI-PANIC");
        assert_eq!(
            response(&snapshot(handle))?["diagnostic_code"],
            "SXB-HANDLE-CLOSED"
        );
        Ok(())
    }

    #[test]
    fn close_releases_registry_before_adapter_close() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle = super::next_handle_id().map_err(str::to_owned)?;
        super::lock_registry().insert(
            handle,
            super::HandleEntry {
                owner: std::thread::current().id(),
                runtime: Box::new(ReentrantCloseRuntime),
            },
        );
        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn handle_id_allocation_stops_before_signed_long_overflow() {
        assert_eq!(super::handle_id_successor(0), None);
        assert_eq!(super::handle_id_successor(1), Some(2));
        assert_eq!(
            super::handle_id_successor(i64::MAX as u64),
            Some(i64::MAX as u64 + 1)
        );
        assert_eq!(super::handle_id_successor(i64::MAX as u64 + 1), None);
        assert_eq!(super::handle_id_successor(u64::MAX), None);
    }

    #[test]
    fn retired_handles_are_classified_without_retaining_tombstones(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let before_count = super::lock_registry().len();
        let mut previous = 0u64;
        for _ in 0..5_000 {
            let handle_id = create_handle()?;
            assert!(handle_id > previous);
            previous = handle_id;
            assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
            assert!(!super::lock_registry().contains_key(&handle_id));
        }
        assert_eq!(super::lock_registry().len(), before_count);
        Ok(())
    }

    struct ReentrantCloseRuntime;

    struct PanicRuntime;

    impl super::StatefulShadowRuntime for PanicRuntime {
        fn open(&mut self) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn command(
            &mut self,
            _expected_generation: &str,
            _expected_sequence: u64,
            _operation: super::ShadowOperation,
            _amount: i64,
        ) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            std::panic::resume_unwind(Box::new("runtime command panic"));
        }

        fn save(
            &mut self,
            _expected_generation: &str,
            _expected_sequence: u64,
        ) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn snapshot(&self) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn close(&mut self) -> Result<(), super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }
    }

    impl super::StatefulShadowRuntime for ReentrantCloseRuntime {
        fn open(&mut self) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn command(
            &mut self,
            _expected_generation: &str,
            _expected_sequence: u64,
            _operation: super::ShadowOperation,
            _amount: i64,
        ) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn save(
            &mut self,
            _expected_generation: &str,
            _expected_sequence: u64,
        ) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn snapshot(&self) -> Result<super::ShadowState, super::ShadowRuntimeError> {
            Err(super::ShadowRuntimeError::Internal)
        }

        fn close(&mut self) -> Result<(), super::ShadowRuntimeError> {
            match super::registry().try_lock() {
                Ok(_guard) => Ok(()),
                Err(_) => Err(super::ShadowRuntimeError::Internal),
            }
        }
    }
}
