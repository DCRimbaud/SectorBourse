//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-types/src/generation.rs
//! Crate：sxb-types
//!
//! 职责：
//!   表示固定十位十进制保存代，供账本暂存和 StateStore generation 栅栏共享。
//!
//! 边界与不变量：
//!   不可变进程内值，不分配物理 generation，也不执行 I/O。
//!
//! 已知风险：
//!   解析不去除前导零，数值和持久化宽度同时参与顺序与身份。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::{DomainError, DomainResult};
use std::fmt::{Display, Formatter};

/// 固定十进制位数。
pub const GENERATION_WIDTH: usize = 10;

/// 十位十进制数可表示的最大值。
pub const GENERATION_MAX_VALUE: u64 = 9_999_999_999;

/// 固定宽度的不可变保存代身份。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct GenerationId(u64);

impl GenerationId {
    /// 解析精确十位 ASCII 十进制数字，不去除前导零。
    pub fn parse(value: &str) -> DomainResult<Self> {
        if value.len() != GENERATION_WIDTH || !value.bytes().all(|byte| byte.is_ascii_digit()) {
            return Err(DomainError::OutOfRange {
                field: "generationId",
            });
        }
        let numeric = value.parse::<u64>().map_err(|_| DomainError::OutOfRange {
            field: "generationId",
        })?;
        Self::from_numeric(numeric)
    }

    /// 从 `[0, 9_999_999_999]` 内的值创建一个代。
    pub fn from_numeric(value: u64) -> DomainResult<Self> {
        if value > GENERATION_MAX_VALUE {
            return Err(DomainError::OutOfRange {
                field: "generationId",
            });
        }
        Ok(Self(value))
    }

    /// 返回代的数值。
    #[must_use]
    pub const fn numeric_value(self) -> u64 {
        self.0
    }

    /// 返回下一个代。
    pub fn next(self) -> DomainResult<Self> {
        self.0
            .checked_add(1)
            .filter(|value| *value <= GENERATION_MAX_VALUE)
            .map(Self)
            .ok_or(DomainError::OutOfRange {
                field: "generationId",
            })
    }
}

impl Display for GenerationId {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:010}", self.0)
    }
}

#[cfg(test)]
mod tests {
    use super::{GenerationId, GENERATION_MAX_VALUE};
    use crate::DomainError;

    #[test]
    fn parsing_preserves_width_and_numeric_order() {
        let first = GenerationId::parse("0000000001");
        let second = GenerationId::parse("0000000002");
        assert_eq!(first.map(GenerationId::numeric_value), Ok(1));
        assert_eq!(
            first.map(|value| value.to_string()),
            Ok("0000000001".to_owned())
        );
        assert!(first.unwrap_or(GenerationId(0)) < second.unwrap_or(GenerationId(0)));
    }

    #[test]
    fn width_digits_and_range_fail_closed() {
        assert_eq!(
            GenerationId::parse("1"),
            Err(DomainError::OutOfRange {
                field: "generationId"
            })
        );
        assert_eq!(
            GenerationId::parse("00000x0001"),
            Err(DomainError::OutOfRange {
                field: "generationId"
            })
        );
        assert_eq!(
            GenerationId::from_numeric(GENERATION_MAX_VALUE + 1),
            Err(DomainError::OutOfRange {
                field: "generationId"
            })
        );
    }

    #[test]
    fn next_rejects_terminal_generation() {
        let terminal = GenerationId::from_numeric(GENERATION_MAX_VALUE);
        assert_eq!(
            terminal.and_then(GenerationId::next),
            Err(DomainError::OutOfRange {
                field: "generationId"
            })
        );
    }
}
