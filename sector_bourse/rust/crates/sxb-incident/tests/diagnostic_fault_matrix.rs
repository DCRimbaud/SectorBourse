//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/diagnostic_fault_matrix.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   注入日志器失败、panic、同步重入、满队列背压、超长堆栈和控制字符，验证诊断边界有界、
//!   非递归且不会改变调用方交易与账本哨兵状态。
//!
//! 边界与不变量：
//!   日志队列只持有已脱敏文本，累计丢弃与重入抑制可复核；测试不访问文件、游戏或生产状态。
//!
//! 失败语义：
//!   任一日志异常逃逸到调用方、二次重入到达日志器、队列越过容量或业务哨兵变化都会失败。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

use std::cell::{Cell, RefCell};
use std::error::Error;
use std::rc::{Rc, Weak};
use sxb_incident::{
    DiagnosticLogEnqueue, DiagnosticLogFlushReport, DiagnosticLogRelay, DiagnosticLogSink,
    DiagnosticLogWriteFailure, IncidentCodecError, RedactedText, MAX_TEXT_BYTES,
};

type TestResult<T = ()> = Result<T, Box<dyn Error>>;

fn redacted(value: &str) -> Result<RedactedText, IncidentCodecError> {
    RedactedText::from_untrusted(value)
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct LedgerSentinel {
    cash_minor_units: i64,
    shares: u64,
    committed_orders: Vec<u64>,
}

fn commit_trade_with_diagnostic<S: DiagnosticLogSink>(
    ledger: &mut LedgerSentinel,
    relay: &DiagnosticLogRelay<S>,
    line: &RedactedText,
) -> DiagnosticLogFlushReport {
    ledger.cash_minor_units -= 125_000;
    ledger.shares += 25;
    ledger.committed_orders.push(7);
    let outcome = relay.enqueue(line.clone());
    assert!(matches!(
        outcome,
        DiagnosticLogEnqueue::Queued | DiagnosticLogEnqueue::Backpressured
    ));
    relay.flush_bounded(1)
}

#[derive(Clone)]
struct ScriptedSink {
    mode: Rc<Cell<u8>>,
    calls: Rc<Cell<usize>>,
    last_len: Rc<Cell<usize>>,
}

impl DiagnosticLogSink for ScriptedSink {
    fn write(&mut self, line: &RedactedText) -> Result<(), DiagnosticLogWriteFailure> {
        self.calls.set(self.calls.get().saturating_add(1));
        self.last_len.set(line.as_str().len());
        match self.mode.get() {
            0 => Err(DiagnosticLogWriteFailure),
            1 => std::panic::resume_unwind(Box::new("injected diagnostic sink panic")),
            _ => Ok(()),
        }
    }
}

#[test]
fn logger_failure_and_panic_are_swallowed_without_mutating_financial_state() -> TestResult {
    let mode = Rc::new(Cell::new(0_u8));
    let calls = Rc::new(Cell::new(0_usize));
    let last_len = Rc::new(Cell::new(0_usize));
    let relay = DiagnosticLogRelay::new(
        ScriptedSink {
            mode: Rc::clone(&mode),
            calls: Rc::clone(&calls),
            last_len: Rc::clone(&last_len),
        },
        4,
    )?;
    let line = redacted("token=[REDACTED]; trade committed")?;
    let mut ledger = LedgerSentinel {
        cash_minor_units: 9_876_543_210,
        shares: 120,
        committed_orders: vec![1, 2, 3],
    };
    let mut expected = ledger.clone();
    expected.cash_minor_units -= 125_000;
    expected.shares += 25;
    expected.committed_orders.push(7);

    let failed = commit_trade_with_diagnostic(&mut ledger, &relay, &line);
    assert_eq!(failed.sink_failures(), 1);
    assert_eq!(failed.delivered(), 0);
    assert_eq!(failed.remaining(), 1);
    assert_eq!(ledger, expected);

    mode.set(1);
    let panicked = relay.flush_bounded(1);
    assert_eq!(panicked.panics(), 1);
    assert_eq!(panicked.delivered(), 0);
    assert_eq!(panicked.remaining(), 1);
    assert_eq!(ledger, expected);

    mode.set(2);
    let delivered = relay.flush_bounded(1);
    assert_eq!(delivered.delivered(), 1);
    assert_eq!(delivered.remaining(), 0);
    assert_eq!(calls.get(), 3);
    assert_eq!(last_len.get(), line.as_str().len());
    assert_eq!(ledger, expected);
    assert_eq!(relay.counters().sink_failures(), 1);
    assert_eq!(relay.counters().panics(), 1);
    assert_eq!(relay.counters().delivered(), 1);
    assert!(!relay.counters().counter_exhausted());
    Ok(())
}

type ReentrantRelay = DiagnosticLogRelay<ReentrantSink>;

struct ReentrantState {
    relay: RefCell<Option<Weak<ReentrantRelay>>>,
    sink_calls: Cell<usize>,
    nested_enqueue: Cell<Option<DiagnosticLogEnqueue>>,
    nested_flush: Cell<Option<DiagnosticLogFlushReport>>,
}

struct ReentrantSink {
    state: Rc<ReentrantState>,
}

impl DiagnosticLogSink for ReentrantSink {
    fn write(&mut self, _line: &RedactedText) -> Result<(), DiagnosticLogWriteFailure> {
        self.state
            .sink_calls
            .set(self.state.sink_calls.get().saturating_add(1));
        let relay = self
            .state
            .relay
            .borrow()
            .as_ref()
            .and_then(Weak::upgrade)
            .ok_or(DiagnosticLogWriteFailure)?;
        let secondary = redacted("recursive diagnostic").map_err(|_| DiagnosticLogWriteFailure)?;
        self.state
            .nested_enqueue
            .set(Some(relay.enqueue(secondary)));
        self.state.nested_flush.set(Some(relay.flush_bounded(1)));
        Ok(())
    }
}

#[test]
fn recursive_error_logging_is_suppressed_before_a_second_sink_call() -> TestResult {
    let state = Rc::new(ReentrantState {
        relay: RefCell::new(None),
        sink_calls: Cell::new(0),
        nested_enqueue: Cell::new(None),
        nested_flush: Cell::new(None),
    });
    let relay = Rc::new(DiagnosticLogRelay::new(
        ReentrantSink {
            state: Rc::clone(&state),
        },
        4,
    )?);
    *state.relay.borrow_mut() = Some(Rc::downgrade(&relay));

    assert_eq!(
        relay.enqueue(redacted("primary diagnostic")?),
        DiagnosticLogEnqueue::Queued
    );
    let report = relay.flush_bounded(1);
    assert_eq!(report.delivered(), 1);
    assert_eq!(report.remaining(), 0);
    assert_eq!(state.sink_calls.get(), 1);
    assert_eq!(
        state.nested_enqueue.get(),
        Some(DiagnosticLogEnqueue::Reentrant)
    );
    let nested = state
        .nested_flush
        .get()
        .ok_or("recursive flush report was not captured")?;
    assert_eq!(nested.reentrant_suppressed(), 1);
    assert_eq!(nested.attempted(), 0);
    assert_eq!(relay.counters().reentrant_suppressed(), 2);
    assert_eq!(relay.counters().delivered(), 1);
    assert_eq!(relay.pending_len(), 0);
    Ok(())
}

#[derive(Clone)]
struct CountingSink {
    delivered: Rc<Cell<usize>>,
    observed_control: Rc<Cell<bool>>,
}

impl DiagnosticLogSink for CountingSink {
    fn write(&mut self, line: &RedactedText) -> Result<(), DiagnosticLogWriteFailure> {
        self.delivered.set(self.delivered.get().saturating_add(1));
        if line.as_str().chars().any(char::is_control) {
            self.observed_control.set(true);
        }
        Ok(())
    }
}

#[test]
fn high_frequency_flood_backpressures_without_growth_or_business_change() -> TestResult {
    const CAPACITY: usize = 32;
    const ATTEMPTS: usize = 50_000;
    let delivered = Rc::new(Cell::new(0_usize));
    let observed_control = Rc::new(Cell::new(false));
    let relay = DiagnosticLogRelay::new(
        CountingSink {
            delivered: Rc::clone(&delivered),
            observed_control: Rc::clone(&observed_control),
        },
        CAPACITY,
    )?;
    let line = redacted("bounded high-frequency diagnostic")?;
    let ledger = LedgerSentinel {
        cash_minor_units: -42_000,
        shares: 50_000,
        committed_orders: (0_u64..32).collect(),
    };
    let before = ledger.clone();

    let mut queued = 0_usize;
    let mut backpressured = 0_usize;
    for _ in 0..ATTEMPTS {
        match relay.enqueue(line.clone()) {
            DiagnosticLogEnqueue::Queued => queued += 1,
            DiagnosticLogEnqueue::Backpressured => backpressured += 1,
            other => return Err(format!("unexpected flood outcome: {other:?}").into()),
        }
    }
    assert_eq!(queued, CAPACITY);
    assert_eq!(backpressured, ATTEMPTS - CAPACITY);
    assert_eq!(relay.pending_len(), CAPACITY);
    assert_eq!(delivered.get(), 0);
    assert_eq!(ledger, before);

    let partial = relay.flush_bounded(8);
    assert_eq!(partial.delivered(), 8);
    assert_eq!(partial.remaining(), CAPACITY - 8);
    let rest = relay.flush_bounded(usize::MAX);
    assert_eq!(rest.delivered(), CAPACITY - 8);
    assert_eq!(rest.remaining(), 0);
    assert_eq!(delivered.get(), CAPACITY);
    assert_eq!(
        relay.counters().backpressured(),
        u128::try_from(backpressured)?
    );
    assert!(!observed_control.get());
    assert_eq!(ledger, before);
    Ok(())
}

#[test]
fn oversized_stack_and_control_payloads_are_rejected_before_logging() -> TestResult {
    let oversized_stack = "at crate::module::frame; ".repeat(MAX_TEXT_BYTES / 8);
    assert!(oversized_stack.len() > MAX_TEXT_BYTES);
    assert!(matches!(
        redacted(&oversized_stack),
        Err(IncidentCodecError::FieldTooLong {
            length,
            maximum,
            ..
        }) if length == oversized_stack.len() && maximum == MAX_TEXT_BYTES
    ));

    let multiline_stack =
        "java.lang.IllegalStateException: token=stack-secret\n\tat Game.advance(Game.java:1)";
    assert_eq!(
        redacted(multiline_stack),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
    assert_eq!(
        redacted("\u{1b}[31mred\u{1b}[0m"),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
    assert_eq!(
        redacted("safe\u{202e}txt"),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
    assert_eq!(
        redacted("safe\u{200b}txt"),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
    Ok(())
}
