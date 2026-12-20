//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/error.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   定义 incident 包编解码、脱敏、ring 状态和离线校验的稳定拒绝原因。
//!
//! 边界与不变量：
//!   错误只携带有限标量和 section/字段名称，不回显可能包含敏感内容的原始文本。
//!
//! 失败语义：
//!   每个损坏类别都有独立变体，调用方不需要解析错误字符串即可分支处理。
//!
//! 最近修改：2026-12-19 21:14:57 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::schema::SectionId;
use std::error::Error;
use std::fmt::{Display, Formatter};

/// incident 包或诊断模型违反 v1 契约时返回的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IncidentCodecError {
    /// 包首部 magic 不是 `SXBINCDP`。
    InvalidMagic,
    /// 输入短于声明长度或最短包头。
    Truncated {
        /// 至少需要的字节数。
        expected: usize,
        /// 实际收到的字节数。
        actual: usize,
    },
    /// 包超过诊断传输的固定物理上限。
    PackageTooLarge {
        /// 实际字节数。
        actual: usize,
        /// 允许的最大字节数。
        maximum: usize,
    },
    /// 包头声明的总长度越界。
    InvalidTotalLength {
        /// 包头中的总长度。
        declared: u64,
        /// 实际输入长度。
        actual: usize,
    },
    /// 有效包结束后仍有多余字节。
    TrailingBytes {
        /// 包头声明的总长度。
        declared: u64,
        /// 实际输入长度。
        actual: usize,
    },
    /// wire framing 版本不受当前读取器支持。
    UnsupportedWireVersion(u16),
    /// incident schema 版本不受当前解码器支持。
    UnsupportedSchemaVersion(u32),
    /// 尾部 SHA-256 与包头及 sections 不一致。
    ChecksumMismatch,
    /// section 数量不是 v1 允许的范围。
    InvalidSectionCount(u16),
    /// section 头不足 8 字节。
    InvalidSectionHeader {
        /// 当前剩余字节数。
        remaining: usize,
    },
    /// section 声明长度超过当前包剩余字节。
    InvalidSectionLength {
        /// 出错的 section。
        section: SectionId,
        /// section 头声明的 body 长度。
        declared: u32,
        /// 包内实际可用字节数。
        available: usize,
    },
    /// 同一 section 出现两次。
    DuplicateSection(SectionId),
    /// section 标识不在 v1 已知集合中。
    UnknownSection(u16),
    /// 缺少 schema v1 必选 section。
    MissingRequiredSection(SectionId),
    /// section 自身版本不受支持。
    UnsupportedSectionVersion {
        /// 出错的 section。
        section: SectionId,
        /// 该 section 在当前 schema 中是否必选。
        required: bool,
        /// section 头中的版本。
        version: u16,
    },
    /// section 顺序不是协议规定的严格升序。
    NonCanonicalSectionOrder {
        /// 前一个 section。
        previous: SectionId,
        /// 当前倒序或重复的 section。
        current: SectionId,
    },
    /// 字段声明的长度超过所属 section 剩余字节或不能由当前平台表示。
    InvalidFieldLength {
        /// 字段路径。
        field: &'static str,
        /// 声明长度。
        length: usize,
        /// 实际剩余字节。
        remaining: usize,
    },
    /// 文本或集合超过该诊断字段的物理上限。
    FieldTooLong {
        /// 字段路径。
        field: &'static str,
        /// 实际长度。
        length: usize,
        /// 允许上限。
        maximum: usize,
    },
    /// 文本包含 ISO 控制字符或双向控制字符。
    ControlCharacter {
        /// 字段路径。
        field: &'static str,
    },
    /// 文本不是合法 UTF-8。
    InvalidUtf8 {
        /// 字段路径。
        field: &'static str,
    },
    /// 枚举字节不在当前版本取值集合中。
    InvalidEnum {
        /// 字段路径。
        field: &'static str,
        /// 非法编码。
        value: u8,
    },
    /// 布尔字节不是 0 或 1。
    InvalidBoolean {
        /// 字段路径。
        field: &'static str,
        /// 非法编码。
        value: u8,
    },
    /// 机器标识为空、超长或包含非白名单字符。
    InvalidIdentifier {
        /// 字段路径。
        field: &'static str,
    },
    /// 摘要文本不是精确 64 位十六进制。
    InvalidDigest {
        /// 字段路径。
        field: &'static str,
    },
    /// 文本仍含按脱敏策略必须遮蔽的内容。
    UnredactedSensitiveContent {
        /// 字段路径。
        field: &'static str,
    },
    /// 脱敏策略版本不受当前 schema 支持。
    UnsupportedRedactionPolicyVersion(u16),
    /// 包中出现复制正式存档内容的策略标记。
    FormalSaveCopyForbidden,
    /// 必填文本为空。
    EmptyText {
        /// 字段路径。
        field: &'static str,
    },
    /// ring 容量为 0 或超过诊断上限。
    RingCapacityInvalid {
        /// 请求容量。
        capacity: u32,
    },
    /// 解码得到的动作数量超过 ring 声明容量。
    RingCapacityExceeded {
        /// ring 容量。
        capacity: u32,
        /// 实际动作数量。
        actual: usize,
    },
    /// 丢弃计数与 ring 当前占用不一致。
    RingDiscardStateInvalid,
    /// ring 中动作序号不是严格递增。
    ActionSequenceNotIncreasing {
        /// 前一条动作序号。
        previous: u64,
        /// 当前动作序号。
        current: u64,
    },
    /// 首次发生时间晚于最后发生时间。
    InvalidTimeRange {
        /// 首次发生时间。
        first: u64,
        /// 最后发生时间。
        last: u64,
    },
    /// 重复 incident 的累计次数不能为 0。
    ZeroOccurrenceCount,
    /// 计数或长度无法继续递增。
    CounterOverflow,
    /// 被调用时间早于当前最后发生时间。
    RepetitionTimeRegression {
        /// 当前最后发生时间。
        previous: u64,
        /// 新提交时间。
        current: u64,
    },
    /// section body 解码后仍有未消费字节。
    UnexpectedTrailingBytes {
        /// 字段或 section 路径。
        field: &'static str,
        /// 未消费字节数。
        remaining: usize,
    },
    /// 解析虽然合法，但重新编码不能得到输入原字节。
    NonCanonicalEncoding,
}

impl Display for IncidentCodecError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidMagic => formatter.write_str("incident package magic is invalid"),
            Self::Truncated { expected, actual } => {
                write!(
                    formatter,
                    "incident package is truncated: expected at least {expected}, got {actual}"
                )
            }
            Self::PackageTooLarge { actual, maximum } => {
                write!(
                    formatter,
                    "incident package is too large: {actual} > {maximum}"
                )
            }
            Self::InvalidTotalLength { declared, actual } => {
                write!(
                    formatter,
                    "incident package length is invalid: declared {declared}, actual {actual}"
                )
            }
            Self::TrailingBytes { declared, actual } => {
                write!(
                    formatter,
                    "incident package has trailing bytes: declared {declared}, actual {actual}"
                )
            }
            Self::UnsupportedWireVersion(version) => {
                write!(formatter, "unsupported incident wire version {version}")
            }
            Self::UnsupportedSchemaVersion(version) => {
                write!(formatter, "unsupported incident schema version {version}")
            }
            Self::ChecksumMismatch => formatter.write_str("incident package checksum mismatch"),
            Self::InvalidSectionCount(count) => {
                write!(formatter, "invalid incident section count {count}")
            }
            Self::InvalidSectionHeader { remaining } => {
                write!(
                    formatter,
                    "invalid incident section header: only {remaining} bytes remain"
                )
            }
            Self::InvalidSectionLength {
                section,
                declared,
                available,
            } => write!(
                formatter,
                "invalid {} section length {declared}: only {available} bytes available",
                section.name()
            ),
            Self::DuplicateSection(section) => {
                write!(formatter, "duplicate {} section", section.name())
            }
            Self::UnknownSection(code) => {
                write!(formatter, "unknown incident section id 0x{code:04x}")
            }
            Self::MissingRequiredSection(section) => {
                write!(formatter, "missing required {} section", section.name())
            }
            Self::UnsupportedSectionVersion {
                section,
                required,
                version,
            } => write!(
                formatter,
                "unsupported {} {} section version {version}",
                if *required { "required" } else { "optional" },
                section.name()
            ),
            Self::NonCanonicalSectionOrder { previous, current } => write!(
                formatter,
                "non-canonical section order: {} before {}",
                previous.name(),
                current.name()
            ),
            Self::InvalidFieldLength {
                field,
                length,
                remaining,
            } => write!(
                formatter,
                "invalid {field} length {length}: only {remaining} bytes remain"
            ),
            Self::FieldTooLong {
                field,
                length,
                maximum,
            } => write!(
                formatter,
                "{field} length {length} exceeds diagnostic limit {maximum}"
            ),
            Self::ControlCharacter { field } => {
                write!(formatter, "{field} contains a forbidden control character")
            }
            Self::InvalidUtf8 { field } => write!(formatter, "{field} is not valid UTF-8"),
            Self::InvalidEnum { field, value } => {
                write!(formatter, "{field} has invalid enum value {value}")
            }
            Self::InvalidBoolean { field, value } => {
                write!(formatter, "{field} has invalid boolean value {value}")
            }
            Self::InvalidIdentifier { field } => {
                write!(formatter, "{field} is not a valid diagnostic identifier")
            }
            Self::InvalidDigest { field } => {
                write!(formatter, "{field} is not a valid SHA-256 digest")
            }
            Self::UnredactedSensitiveContent { field } => {
                write!(
                    formatter,
                    "{field} still contains unredacted sensitive content"
                )
            }
            Self::UnsupportedRedactionPolicyVersion(version) => {
                write!(formatter, "unsupported redaction policy version {version}")
            }
            Self::FormalSaveCopyForbidden => {
                formatter.write_str("formal save content copying is forbidden")
            }
            Self::EmptyText { field } => write!(formatter, "{field} must not be empty"),
            Self::RingCapacityInvalid { capacity } => {
                write!(formatter, "invalid diagnostic ring capacity {capacity}")
            }
            Self::RingCapacityExceeded { capacity, actual } => {
                write!(
                    formatter,
                    "diagnostic ring holds {actual} actions, capacity is {capacity}"
                )
            }
            Self::RingDiscardStateInvalid => {
                formatter.write_str("diagnostic ring discard state is inconsistent")
            }
            Self::ActionSequenceNotIncreasing { previous, current } => write!(
                formatter,
                "diagnostic action sequence {current} does not follow {previous}"
            ),
            Self::InvalidTimeRange { first, last } => {
                write!(
                    formatter,
                    "failure first/last time is invalid: {first} > {last}"
                )
            }
            Self::ZeroOccurrenceCount => {
                formatter.write_str("failure occurrence count must be at least one")
            }
            Self::CounterOverflow => formatter.write_str("diagnostic counter overflowed"),
            Self::RepetitionTimeRegression { previous, current } => write!(
                formatter,
                "failure repetition time {current} precedes {previous}"
            ),
            Self::UnexpectedTrailingBytes { field, remaining } => {
                write!(
                    formatter,
                    "{field} has {remaining} unexpected trailing bytes"
                )
            }
            Self::NonCanonicalEncoding => {
                formatter.write_str("incident package is not in canonical wire form")
            }
        }
    }
}

impl Error for IncidentCodecError {}
