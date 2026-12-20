//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/schema.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   固定 incident 包 v1 的独立 schema、wire 常量、section 必选性和 SHA-256 摘要类型。
//!
//! 边界与不变量：
//!   该版本与正式存档、ABI 和协议 schema 独立；v1 只接受精确版本 1 与规范 section 顺序。
//!
//! 失败语义：
//!   未知 schema、wire 或 section 版本均 fail closed，不猜测兼容范围。
//!
//! 已知风险：
//!   修改任何常量、section 编号或字段顺序都会改变包兼容性，必须提升版本并保留旧读取器。
//!
//! 最近修改：2026-12-19 21:14:57 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::IncidentCodecError;
use std::fmt::{Display, Formatter};

/// incident 包固定 magic。
pub const MAGIC: [u8; 8] = *b"SXBINCDP";
/// 当前二进制 framing 版本。
pub const WIRE_FORMAT_VERSION: u16 = 1;
/// 当前独立 incident schema 版本。
pub const INCIDENT_SCHEMA_VERSION: u32 = 1;
/// section 在 schema v1 中唯一支持的版本。
pub const SECTION_VERSION_V1: u16 = 1;
/// 校验和算法标识。
pub const CHECKSUM_ALGORITHM: &str = "SHA-256";
/// 固定包头字节数。
pub const HEADER_LEN: usize = 24;
/// 固定 section 头字节数。
pub const SECTION_HEADER_LEN: usize = 8;
/// 固定尾部 SHA-256 字节数。
pub const CHECKSUM_LEN: usize = 32;
/// 不含 sections 的最小包长度。
pub const MIN_PACKAGE_LEN: usize = HEADER_LEN + CHECKSUM_LEN;
/// 单个诊断包的物理传输上限，只约束诊断包，不代表业务状态容量。
pub const MAX_PACKAGE_BYTES: usize = 16 * 1024 * 1024;

/// incident 包中的稳定 section 标识。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(u16)]
pub enum SectionId {
    /// 游戏、Mod、构建、ABI、schema、协议与脱敏策略上下文。
    Environment = 0x0001,
    /// 可选配置上下文。
    Config = 0x0002,
    /// 可选 UI 表面、焦点与最近命中上下文。
    Ui = 0x0003,
    /// 必选的有界近期诊断动作环。
    RecentActions = 0x0004,
    /// 必选的结构化失败语义。
    Failure = 0x0005,
}

impl SectionId {
    /// 返回 wire 编码值。
    #[must_use]
    pub const fn code(self) -> u16 {
        self as u16
    }

    /// 从 wire 编码值解析已知 section。
    #[must_use]
    pub const fn from_code(code: u16) -> Option<Self> {
        match code {
            0x0001 => Some(Self::Environment),
            0x0002 => Some(Self::Config),
            0x0003 => Some(Self::Ui),
            0x0004 => Some(Self::RecentActions),
            0x0005 => Some(Self::Failure),
            _ => None,
        }
    }

    /// 返回该 section 在 schema v1 中是否必选。
    #[must_use]
    pub const fn is_required(self) -> bool {
        matches!(
            self,
            Self::Environment | Self::RecentActions | Self::Failure
        )
    }

    /// 返回用于错误文本的稳定 section 名称。
    #[must_use]
    pub const fn name(self) -> &'static str {
        match self {
            Self::Environment => "environment",
            Self::Config => "config",
            Self::Ui => "ui",
            Self::RecentActions => "recent-actions",
            Self::Failure => "failure",
        }
    }
}

/// 固定 32 字节 SHA-256 摘要。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct Sha256Digest([u8; 32]);

impl Sha256Digest {
    /// 从原始 32 字节构造摘要。
    #[must_use]
    pub const fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    /// 返回原始摘要字节。
    #[must_use]
    pub const fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    /// 解析 64 位十六进制摘要，大小写均可，输出始终规范为小写。
    pub fn parse_hex(value: &str) -> Result<Self, IncidentCodecError> {
        Self::parse_hex_field(value, "digest")
    }

    pub(crate) fn parse_hex_field(
        value: &str,
        field: &'static str,
    ) -> Result<Self, IncidentCodecError> {
        let bytes = value.as_bytes();
        if bytes.len() != 64 {
            return Err(IncidentCodecError::InvalidDigest { field });
        }
        let mut output = [0_u8; 32];
        for (index, pair) in bytes.chunks_exact(2).enumerate() {
            let high = hex_nibble(pair[0]).ok_or(IncidentCodecError::InvalidDigest { field })?;
            let low = hex_nibble(pair[1]).ok_or(IncidentCodecError::InvalidDigest { field })?;
            let combined = high
                .checked_shl(4)
                .and_then(|value| value.checked_add(low))
                .ok_or(IncidentCodecError::InvalidDigest { field })?;
            let slot = output
                .get_mut(index)
                .ok_or(IncidentCodecError::InvalidDigest { field })?;
            *slot = combined;
        }
        Ok(Self(output))
    }

    /// 返回 64 位小写十六进制文本。
    #[must_use]
    pub fn to_hex(self) -> String {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let mut output = String::with_capacity(64);
        for byte in self.0 {
            let high = usize::from(byte >> 4);
            let low = usize::from(byte & 0x0f);
            if let Some(character) = HEX.get(high).copied() {
                output.push(char::from(character));
            }
            if let Some(character) = HEX.get(low).copied() {
                output.push(char::from(character));
            }
        }
        output
    }
}

impl Display for Sha256Digest {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.to_hex())
    }
}

fn hex_nibble(value: u8) -> Option<u8> {
    match value {
        b'0'..=b'9' => value.checked_sub(b'0'),
        b'a'..=b'f' => value
            .checked_sub(b'a')
            .and_then(|nibble| nibble.checked_add(10)),
        b'A'..=b'F' => value
            .checked_sub(b'A')
            .and_then(|nibble| nibble.checked_add(10)),
        _ => None,
    }
}

/// 离线校验成功后返回的可审计摘要，不复制文本或业务载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OfflineValidationReport {
    wire_format_version: u16,
    schema_version: u32,
    checksum_sha256: Sha256Digest,
    package_bytes: u64,
    present_sections: Vec<SectionId>,
    action_count: u32,
    discarded_action_count: u64,
    incident_occurrence_count: u64,
}

impl OfflineValidationReport {
    #[allow(clippy::too_many_arguments)]
    pub(crate) const fn new(
        wire_format_version: u16,
        schema_version: u32,
        checksum_sha256: Sha256Digest,
        package_bytes: u64,
        present_sections: Vec<SectionId>,
        action_count: u32,
        discarded_action_count: u64,
        incident_occurrence_count: u64,
    ) -> Self {
        Self {
            wire_format_version,
            schema_version,
            checksum_sha256,
            package_bytes,
            present_sections,
            action_count,
            discarded_action_count,
            incident_occurrence_count,
        }
    }

    /// 返回已验证的 wire framing 版本。
    #[must_use]
    pub const fn wire_format_version(&self) -> u16 {
        self.wire_format_version
    }

    /// 返回已验证的独立 incident schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回包尾部校验和摘要。
    #[must_use]
    pub const fn checksum_sha256(&self) -> Sha256Digest {
        self.checksum_sha256
    }

    /// 返回已验证的包总字节数。
    #[must_use]
    pub const fn package_bytes(&self) -> u64 {
        self.package_bytes
    }

    /// 返回实际出现的 sections，顺序与 wire 规范顺序一致。
    #[must_use]
    pub fn present_sections(&self) -> &[SectionId] {
        &self.present_sections
    }

    /// 返回当前包内保留的诊断动作数量。
    #[must_use]
    pub const fn action_count(&self) -> u32 {
        self.action_count
    }

    /// 返回动作环累计丢弃数量。
    #[must_use]
    pub const fn discarded_action_count(&self) -> u64 {
        self.discarded_action_count
    }

    /// 返回失败语义记录的累计发生次数。
    #[must_use]
    pub const fn incident_occurrence_count(&self) -> u64 {
        self.incident_occurrence_count
    }
}
