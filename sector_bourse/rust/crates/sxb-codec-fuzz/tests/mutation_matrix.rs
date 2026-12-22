//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-codec-fuzz/tests/mutation_matrix.rs
//! Crate：sxb-codec-fuzz
//!
//! 职责：
//!   以固定 seed 对生产 JSON/二进制编解码器执行更广的截断、替换、插入、删除和复制变异，
//!   并在失败时保留输入长度与 SHA-256，便于将样本直接回放到对应 fuzz 目标。
//!
//! 边界与不变量：
//!   测试只操作内存字节和静态夹夹具，不访问磁盘、游戏或存档；每个变异样本都必须
//!   不 panic，且任一解码成功的结果必须可规范重编码并稳定往返。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::any::Any;
use std::panic::{self, AssertUnwindSafe};

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

const APPLICATION_FIXTURES: &[(&str, &str)] = &[
    (
        "sector-bourse-journal-v2-bindings",
        include_str!("../../../fixtures/journal/sector-bourse-journal-v2-bindings.json"),
    ),
    (
        "wallet-journal-v1",
        include_str!("../../../fixtures/journal/wallet-journal-v1.json"),
    ),
    (
        "live-cash-stock-snapshot-v1",
        include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json"),
    ),
    (
        "runtime-fill-snapshot-v1",
        include_str!("../../../fixtures/fill/runtime-fill-snapshot-v1.json"),
    ),
    (
        "runtime-fill-portfolio-snapshot-v1",
        include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json"),
    ),
];

const DOMAIN_FIXTURES: &[(&str, &str)] = &[
    (
        "company-lifecycle-snapshot-v1",
        include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json"),
    ),
    (
        "ledger-fill-base-snapshot-v1",
        include_str!("../../../fixtures/ledger/ledger-fill-base-snapshot-v1.json"),
    ),
    (
        "order-fill-restore-snapshot-v1",
        include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json"),
    ),
    (
        "position-v1",
        include_str!("../../../fixtures/position/position-v1.json"),
    ),
    (
        "margin-capacity-journal-v1",
        include_str!("../../../fixtures/risk/margin-capacity-journal-v1.json"),
    ),
    (
        "root-envelope-v1",
        include_str!("../../../fixtures/statestore/root-envelope-v1.json"),
    ),
];

const SETTLEMENT_FIXTURES: &[(&str, &str)] = &[
    (
        "termination-settlement-cashflow-v1",
        include_str!("../../../fixtures/settlement/termination-settlement-cashflow-v1.json"),
    ),
    (
        "termination-store-snapshot-v1",
        include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json"),
    ),
    (
        "termination-price-record-certified-v1",
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json"),
    ),
    (
        "termination-execution-plan-v1",
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json"),
    ),
];

const TOKENS: &[char] = &[
    '"', '\\', '{', '}', '[', ']', ':', ',', '0', '1', 'x', ' ', '\n',
];
const SEED_COUNT: u64 = 32;
const TRUNCATION_COUNT: usize = 8;

#[test]
fn application_json_mutation_matrix_is_stable() -> TestResult {
    run_group_matrix(
        "application",
        APPLICATION_FIXTURES,
        sxb_codec_fuzz::exercise_application_json,
    )
}

#[test]
fn domain_json_mutation_matrix_is_stable() -> TestResult {
    run_group_matrix(
        "domain",
        DOMAIN_FIXTURES,
        sxb_codec_fuzz::exercise_domain_json,
    )
}

#[test]
fn settlement_json_mutation_matrix_is_stable() -> TestResult {
    run_group_matrix(
        "settlement",
        SETTLEMENT_FIXTURES,
        sxb_codec_fuzz::exercise_settlement_json,
    )
}

#[test]
fn binary_seed_mutation_matrix_is_stable() -> TestResult {
    for seed in 0_u64..256 {
        let mut rng = Rng::new(0xb1a5_0000_0000_0001 ^ seed);
        let mut input = Vec::with_capacity(48);
        input.push((rng.bounded(256)) as u8);
        for _ in 0..47 {
            input.push(rng.bounded(256) as u8);
        }
        run_case(
            "binary",
            &format!("seed-{seed}"),
            &input,
            sxb_codec_fuzz::exercise_binary_fuzz,
        )?;
    }
    Ok(())
}

fn run_group_matrix(group: &str, fixtures: &[(&str, &str)], exercise: fn(&str)) -> TestResult {
    let mut cases = 0_usize;
    for (fixture_name, fixture) in fixtures {
        let baseline = fixture.trim_end_matches(['\r', '\n']);
        run_text_case(group, fixture_name, "baseline", baseline, exercise)?;
        cases = cases.saturating_add(1);
        let characters: Vec<char> = baseline.chars().collect();
        for boundary_index in 0..TRUNCATION_COUNT {
            let end = if boundary_index == 0 {
                0
            } else if boundary_index.saturating_add(1) == TRUNCATION_COUNT {
                characters.len().saturating_sub(1)
            } else {
                characters
                    .len()
                    .saturating_sub(1)
                    .checked_mul(boundary_index)
                    .and_then(|value| value.checked_div(TRUNCATION_COUNT.saturating_sub(1)))
                    .unwrap_or(0)
                    .min(characters.len())
            };
            let candidate: String = characters.iter().take(end).copied().collect();
            run_text_case(
                group,
                fixture_name,
                &format!("truncate-{boundary_index}-{end}"),
                &candidate,
                exercise,
            )?;
            cases = cases.saturating_add(1);
        }
        for seed in 0..SEED_COUNT {
            let mut rng = Rng::new(
                seed ^ 0x9e37_79b9_7f4a_7c15 ^ u64::try_from(baseline.len()).unwrap_or(u64::MAX),
            );
            for operation in 0..5 {
                let candidate = mutate_text(&characters, operation, &mut rng);
                run_text_case(
                    group,
                    fixture_name,
                    &format!("seed-{seed}-op-{operation}"),
                    &candidate,
                    exercise,
                )?;
                cases = cases.saturating_add(1);
            }
        }
    }
    println!("{group} mutation cases={cases}");
    Ok(())
}

fn run_text_case(
    group: &str,
    fixture: &str,
    case: &str,
    candidate: &str,
    exercise: fn(&str),
) -> TestResult {
    let result = panic::catch_unwind(AssertUnwindSafe(|| exercise(candidate)));
    if let Err(payload) = result {
        return Err(format!(
            "{group}/{fixture}/{case} failed: {} len={} sha256={}",
            panic_payload_message(payload),
            candidate.len(),
            sha256_hex(candidate.as_bytes())
        )
        .into());
    }
    Ok(())
}

fn run_case(group: &str, case: &str, input: &[u8], exercise: fn(&[u8])) -> TestResult {
    let result = panic::catch_unwind(AssertUnwindSafe(|| exercise(input)));
    if let Err(payload) = result {
        return Err(format!(
            "{group}/{case} failed: {} len={} sha256={}",
            panic_payload_message(payload),
            input.len(),
            sha256_hex(input)
        )
        .into());
    }
    Ok(())
}

fn mutate_text(source: &[char], operation: u64, rng: &mut Rng) -> String {
    if source.is_empty() {
        return String::new();
    }
    let mut characters = source.to_vec();
    let index = rng.bounded(characters.len());
    let width = rng.bounded(8).saturating_add(1);
    let end = index.saturating_add(width).min(characters.len());
    match operation {
        0 => {
            if let Some(slot) = characters.get_mut(index) {
                let original = *slot as u32;
                let bit = 1_u32 << rng.bounded(7);
                *slot = char::from_u32(original ^ bit).unwrap_or(*slot);
            }
        }
        1 => {
            let token = TOKENS[rng.bounded(TOKENS.len())];
            if let Some(slot) = characters.get_mut(index) {
                *slot = token;
            }
        }
        2 => {
            let token = TOKENS[rng.bounded(TOKENS.len())];
            characters.insert(index, token);
        }
        3 => {
            let _ = characters.drain(index..end);
        }
        _ => {
            let duplicate: Vec<char> = characters[index..end].to_vec();
            characters.splice(index..index, duplicate);
        }
    }
    characters.into_iter().collect()
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut output = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
}

fn panic_payload_message(payload: Box<dyn Any + Send>) -> String {
    if let Some(message) = payload.downcast_ref::<&str>() {
        return (*message).to_owned();
    }
    if let Some(message) = payload.downcast_ref::<String>() {
        return message.clone();
    }
    "non-string panic payload".to_owned()
}

struct Rng {
    state: u64,
}

impl Rng {
    fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let value = self.next();
        let remainder = value.checked_rem(upper as u64).unwrap_or(0);
        usize::try_from(remainder).unwrap_or(0)
    }
}
