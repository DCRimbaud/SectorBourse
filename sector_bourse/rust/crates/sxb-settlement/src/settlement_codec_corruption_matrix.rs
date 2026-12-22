//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/settlement_codec_corruption_matrix.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   为结算 codec 测试提供固定种子损坏语料与统一 oracle；每个规范样本先证明逐字往返，再覆盖
//!   全部字节截断边界及位翻转、字节替换、插入、删除的固定样本。
//!
//! 边界与不变量：
//!   仅在测试构建存在，只处理内存 ASCII 规范 JSON；解码 panic、非规范接受或静默归一化都必须
//!   在失败中包含 codec、变异类别、位置、固定种子和候选长度。
//!
//! 已知风险：
//!   每类随机变异固定为 128 例，并非穷举所有字节组合；本辅助不证明持久化、JNI 或游戏宿主。
//!
//! 最近修改：2026-12-22 23:11:17 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::panic::{catch_unwind, AssertUnwindSafe};

use crate::SettlementError;

const FIXED_SEED: u64 = 0x5342_5345_5454_4c31;
const CASES_PER_OPERATION: usize = 128;

struct FixedSeedRng {
    state: u64,
}

impl FixedSeedRng {
    const fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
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
        let Ok(divisor) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(divisor) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

pub(crate) fn canonical_round_trip<T>(
    decoded: Result<T, SettlementError>,
    encode: impl FnOnce(&T) -> Result<String, SettlementError>,
) -> Result<String, String> {
    let value = decoded.map_err(|error| error.to_string())?;
    encode(&value).map_err(|error| error.to_string())
}

fn seed_for(name: &str) -> u64 {
    name.bytes().fold(FIXED_SEED, |seed, byte| {
        seed.rotate_left(5) ^ u64::from(byte)
    })
}

fn diagnostic(
    codec: &str,
    operation: &str,
    seed: u64,
    position: usize,
    candidate_len: usize,
    reason: &str,
) -> String {
    format!(
        "{codec}: {reason}; operation={operation} seed={seed:#018x} \
         position={position} candidate_len={candidate_len}"
    )
}

fn assert_safe_canonical<F>(
    codec: &str,
    operation: &str,
    seed: u64,
    position: usize,
    candidate: &str,
    decode: &F,
) -> Result<(), Box<dyn Error>>
where
    F: Fn(&str) -> Result<String, String>,
{
    match catch_unwind(AssertUnwindSafe(|| decode(candidate))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(encoded)) if encoded == candidate => Ok(()),
        Ok(Ok(_)) => Err(diagnostic(
            codec,
            operation,
            seed,
            position,
            candidate.len(),
            "mutated payload was accepted noncanonically",
        )
        .into()),
        Err(_) => Err(diagnostic(
            codec,
            operation,
            seed,
            position,
            candidate.len(),
            "codec panicked on corrupted input",
        )
        .into()),
    }
}

pub(crate) fn exercise_codec<F>(name: &str, source: &str, decode: F) -> Result<(), Box<dyn Error>>
where
    F: Fn(&str) -> Result<String, String>,
{
    if !source.is_ascii() {
        return Err(format!("{name}: canonical fixture is not ASCII").into());
    }
    let base_seed = seed_for(name);
    match catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(encoded)) if encoded == source => {}
        Ok(Ok(_)) => {
            return Err(diagnostic(
                name,
                "baseline",
                base_seed,
                0,
                source.len(),
                "canonical fixture re-encoded differently",
            )
            .into())
        }
        Ok(Err(error)) => {
            return Err(diagnostic(
                name,
                "baseline",
                base_seed,
                0,
                source.len(),
                &format!("canonical fixture was rejected: {error}"),
            )
            .into())
        }
        Err(_) => {
            return Err(diagnostic(
                name,
                "baseline",
                base_seed,
                0,
                source.len(),
                "codec panicked on canonical fixture",
            )
            .into())
        }
    }

    for end in 0..source.len() {
        let prefix = source
            .get(..end)
            .ok_or_else(|| format!("{name}: truncation boundary escaped source"))?;
        assert_safe_canonical(name, "truncate", base_seed, end, prefix, &decode)?;
    }

    let operations = [
        (base_seed ^ 0x4249_545f_464c_4950, "bit-flip"),
        (base_seed ^ 0x5245_504c_4143_4531, "replace"),
        (base_seed ^ 0x494e_5345_5254_3031, "insert"),
        (base_seed ^ 0x4445_4c45_5445_3031, "delete"),
    ];
    if source.is_empty() {
        return Err(format!("{name}: cannot mutate an empty fixture").into());
    }
    for (seed, operation) in operations {
        let mut rng = FixedSeedRng::new(seed);
        for case_index in 0..CASES_PER_OPERATION {
            let mut bytes = source.as_bytes().to_vec();
            let (position, detail) = match operation {
                "bit-flip" => {
                    let offset = rng.bounded(bytes.len());
                    let bit = u8::try_from(rng.bounded(7))?;
                    let target = bytes
                        .get_mut(offset)
                        .ok_or_else(|| format!("{name}: bit-flip offset escaped"))?;
                    *target ^= 1u8 << bit;
                    (offset, format!("bit={bit}"))
                }
                "replace" => {
                    let offset = rng.bounded(bytes.len());
                    let target = bytes
                        .get_mut(offset)
                        .ok_or_else(|| format!("{name}: replace offset escaped"))?;
                    let mut replacement = 0x21_u8
                        .checked_add(u8::try_from(rng.bounded(94))?)
                        .ok_or("replacement byte escaped ASCII")?;
                    if replacement == *target {
                        replacement = if replacement == 0x7e {
                            0x21
                        } else {
                            replacement
                                .checked_add(1)
                                .ok_or("alternate replacement escaped ASCII")?
                        };
                    }
                    *target = replacement;
                    (offset, format!("byte={replacement:#04x}"))
                }
                "insert" => {
                    let offset = rng.bounded(bytes.len().saturating_add(1));
                    let replacement = 0x21_u8
                        .checked_add(u8::try_from(rng.bounded(94))?)
                        .ok_or("inserted byte escaped ASCII")?;
                    bytes.insert(offset, replacement);
                    (offset, format!("byte={replacement:#04x}"))
                }
                "delete" => {
                    let offset = rng.bounded(bytes.len());
                    let removed = bytes.remove(offset);
                    (offset, format!("removed={removed:#04x}"))
                }
                _ => {
                    return Err(format!("{name}: unknown mutation operation {operation}").into());
                }
            };
            let mutated_len = bytes.len();
            let mutated = String::from_utf8(bytes).map_err(|error| {
                diagnostic(
                    name,
                    &format!("{operation}/case={case_index}/{detail}"),
                    seed,
                    position,
                    mutated_len,
                    &error.to_string(),
                )
            })?;
            assert_safe_canonical(
                name,
                &format!("{operation}/case={case_index}/{detail}"),
                seed,
                position,
                &mutated,
                &decode,
            )?;
        }
    }
    Ok(())
}
