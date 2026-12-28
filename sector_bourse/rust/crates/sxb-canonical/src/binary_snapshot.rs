//! 版本化领域二进制快照封装。
//!
//! 职责：以固定宽度 bincode 编码强类型 DTO，并附加独立的魔数、格式版本、快照种类、
//! 载荷长度和 SHA-256。边界：只负责字节封装与完整性校验，不解释业务字段，也不接受 JSON。

use bincode::Options;
use serde::de::DeserializeOwned;
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::error::Error;
use std::fmt::{Display, Formatter};

/// 当前二进制快照封装版本。
pub const BINARY_SNAPSHOT_FORMAT_VERSION: u16 = 1;

/// 固定头部字节数。
pub const BINARY_SNAPSHOT_HEADER_BYTES: usize = 44;

/// 头部 u32 长度字段允许的最大单载荷字节数。
pub const BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES: usize = u32::MAX as usize;

const BINARY_SNAPSHOT_MAGIC: [u8; 4] = *b"SXBS";

/// 独立版本化的领域快照种类。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u16)]
pub enum BinarySnapshotKind {
    /// 产品目录。
    ProductCatalog = 1,
    /// 商品报价注册表。
    CommodityQuotes = 2,
    /// 商品现金合约 book。
    CommodityContractBook = 3,
    /// 公司目录。
    CompanyCatalog = 4,
    /// 公司生命周期。
    CompanyLifecycle = 5,
    /// 公司日组合状态。
    CompanyDay = 6,
    /// 停产基线账本。
    IndustryDisruptionLedger = 7,
    /// 分红运行时。
    DividendRuntime = 8,
    /// 基金状态书。
    FundBook = 9,
    /// 基金运行时。
    FundRuntime = 10,
    /// 账本快照。
    Ledger = 11,
    /// 持仓快照。
    Positions = 12,
    /// 现金订单快照。
    Orders = 13,
    /// 保证金容量簿。
    MarginCapacity = 14,
    /// 股票借券池。
    StockBorrowPool = 15,
    /// 空头持仓簿。
    ShortPositionBook = 16,
    /// 强平确认状态。
    LiquidationConfirmation = 17,
    /// 熔断状态。
    CircuitBreaker = 18,
    /// 强平计划。
    LiquidationPlan = 19,
    /// 终止事件快照。
    TerminationEvents = 20,
    /// 终止 store 快照。
    TerminationStore = 21,
    /// 价格记录。
    TerminationPriceRecord = 22,
    /// 执行计划。
    TerminationExecutionPlan = 23,
    /// 流动性报价。
    TerminationLiquidityQuote = 24,
    /// 结算命令。
    TerminationSettlementCommand = 25,
    /// 结算结果。
    TerminationSettlementResult = 26,
    /// 结算现金流。
    TerminationSettlementCashflow = 27,
    /// 执行队列。
    TerminationExecutionQueue = 28,
    /// 执行批次。
    TerminationExecutionBatch = 29,
    /// 市场会话时钟。
    MarketSessionClock = 30,
    /// 市场状态。
    LiveMarketState = 31,
    /// 实时执行运行时。
    LiveRuntime = 32,
    /// 官方收盘历史。
    OfficialCloseHistory = 33,
    /// 公开事件 store。
    PublicEvents = 34,
    /// 战役开局配置。
    CampaignStartConfiguration = 35,
    /// 市场会话冲击策略。
    MarketImpactPolicy = 36,
    /// committed 市场价格历史。
    MarketPriceHistory = 37,
    /// committed live 状态文档。
    CommittedState = 38,
    /// 市场会话推进请求幂等哈希输入。
    MarketAdvanceRequest = 39,
    /// 市场会话推进结果快照。
    MarketAdvanceResult = 40,
    /// 市场日内逐笔细步轨迹历史。
    MarketIntradayHistory = 41,
}

impl BinarySnapshotKind {
    /// 返回稳定 wire 码。
    #[must_use]
    pub const fn code(self) -> u16 {
        self as u16
    }
}

/// 二进制快照封装/解码失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum BinarySnapshotError {
    /// 输入超出调用方给定的单快照或单载荷边界。
    TooLarge {
        /// 实际字节数。
        actual: usize,
        /// 允许最大字节数。
        maximum: usize,
    },
    /// 魔数不匹配。
    InvalidMagic,
    /// 封装格式版本不支持。
    UnsupportedVersion(u16),
    /// 快照种类不匹配。
    KindMismatch {
        /// 期望种类。
        expected: BinarySnapshotKind,
        /// 实际种类码。
        actual: u16,
    },
    /// 头中长度与输入长度不一致。
    LengthMismatch {
        /// 头内载荷长度。
        declared: usize,
        /// 实际载荷长度。
        actual: usize,
    },
    /// 载荷 SHA-256 不匹配。
    DigestMismatch,
    /// 载荷编码或解码失败。
    Codec(String),
}

impl Display for BinarySnapshotError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::TooLarge { actual, maximum } => {
                write!(
                    formatter,
                    "binary snapshot exceeds limit: {actual} > {maximum}"
                )
            }
            Self::InvalidMagic => formatter.write_str("binary snapshot magic is invalid"),
            Self::UnsupportedVersion(version) => {
                write!(
                    formatter,
                    "binary snapshot version is unsupported: {version}"
                )
            }
            Self::KindMismatch { expected, actual } => write!(
                formatter,
                "binary snapshot kind mismatch: expected {}, got {actual}",
                expected.code()
            ),
            Self::LengthMismatch { declared, actual } => write!(
                formatter,
                "binary snapshot length mismatch: declared {declared}, actual {actual}"
            ),
            Self::DigestMismatch => formatter.write_str("binary snapshot digest mismatch"),
            Self::Codec(message) => write!(formatter, "binary snapshot codec failed: {message}"),
        }
    }
}

impl Error for BinarySnapshotError {}

fn codec(maximum: usize) -> impl Options {
    bincode::DefaultOptions::new()
        .with_fixint_encoding()
        .reject_trailing_bytes()
        .with_limit(maximum as u64)
}

/// 把强类型 DTO 编码成版本化二进制快照。
pub fn encode_binary_snapshot<T: Serialize>(
    kind: BinarySnapshotKind,
    value: &T,
    maximum_payload_bytes: usize,
) -> Result<Vec<u8>, BinarySnapshotError> {
    let payload = codec(maximum_payload_bytes)
        .serialize(value)
        .map_err(|error| BinarySnapshotError::Codec(error.to_string()))?;
    if payload.len() > maximum_payload_bytes {
        return Err(BinarySnapshotError::TooLarge {
            actual: payload.len(),
            maximum: maximum_payload_bytes,
        });
    }
    let payload_len = u32::try_from(payload.len()).map_err(|_| BinarySnapshotError::TooLarge {
        actual: payload.len(),
        maximum: u32::MAX as usize,
    })?;
    let digest = Sha256::digest(&payload);
    let mut output = Vec::with_capacity(
        BINARY_SNAPSHOT_HEADER_BYTES
            .checked_add(payload.len())
            .ok_or(BinarySnapshotError::TooLarge {
                actual: usize::MAX,
                maximum: maximum_payload_bytes,
            })?,
    );
    output.extend_from_slice(&BINARY_SNAPSHOT_MAGIC);
    output.extend_from_slice(&BINARY_SNAPSHOT_FORMAT_VERSION.to_le_bytes());
    output.extend_from_slice(&kind.code().to_le_bytes());
    output.extend_from_slice(&payload_len.to_le_bytes());
    output.extend_from_slice(&digest);
    output.extend_from_slice(&payload);
    Ok(output)
}

/// 严格验证封装并解码强类型 DTO。
pub fn decode_binary_snapshot<T: DeserializeOwned>(
    expected: BinarySnapshotKind,
    source: &[u8],
    maximum_payload_bytes: usize,
) -> Result<T, BinarySnapshotError> {
    let maximum_total = BINARY_SNAPSHOT_HEADER_BYTES.saturating_add(maximum_payload_bytes);
    if source.len() > maximum_total {
        return Err(BinarySnapshotError::TooLarge {
            actual: source.len(),
            maximum: maximum_total,
        });
    }
    if source.len() < BINARY_SNAPSHOT_HEADER_BYTES {
        return Err(BinarySnapshotError::LengthMismatch {
            declared: 0,
            actual: source.len(),
        });
    }
    if source[..4] != BINARY_SNAPSHOT_MAGIC {
        return Err(BinarySnapshotError::InvalidMagic);
    }
    let version = u16::from_le_bytes([source[4], source[5]]);
    if version != BINARY_SNAPSHOT_FORMAT_VERSION {
        return Err(BinarySnapshotError::UnsupportedVersion(version));
    }
    let actual_kind = u16::from_le_bytes([source[6], source[7]]);
    if actual_kind != expected.code() {
        return Err(BinarySnapshotError::KindMismatch {
            expected,
            actual: actual_kind,
        });
    }
    let declared = u32::from_le_bytes([source[8], source[9], source[10], source[11]]) as usize;
    let payload = &source[BINARY_SNAPSHOT_HEADER_BYTES..];
    if declared != payload.len() {
        return Err(BinarySnapshotError::LengthMismatch {
            declared,
            actual: payload.len(),
        });
    }
    if payload.len() > maximum_payload_bytes {
        return Err(BinarySnapshotError::TooLarge {
            actual: payload.len(),
            maximum: maximum_payload_bytes,
        });
    }
    let expected_digest = Sha256::digest(payload);
    if source[12..BINARY_SNAPSHOT_HEADER_BYTES] != expected_digest[..] {
        return Err(BinarySnapshotError::DigestMismatch);
    }
    codec(maximum_payload_bytes)
        .deserialize(payload)
        .map_err(|error| BinarySnapshotError::Codec(error.to_string()))
}

#[cfg(test)]
mod tests {
    use super::{
        decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotError, BinarySnapshotKind,
    };
    use serde::{Deserialize, Serialize};

    #[derive(Debug, Deserialize, Eq, PartialEq, Serialize)]
    struct Sample {
        schema_version: u32,
        value: Option<i64>,
        labels: Vec<String>,
    }

    #[test]
    fn roundtrip_is_framed_versioned_and_rejects_tampering() {
        let sample = Sample {
            schema_version: 1,
            value: Some(42),
            labels: vec!["a".to_owned(), "b".to_owned()],
        };
        let mut encoded = encode_binary_snapshot(BinarySnapshotKind::ProductCatalog, &sample, 1024)
            .unwrap_or_default();
        assert_eq!(&encoded[..4], b"SXBS");
        let decoded: Sample =
            decode_binary_snapshot(BinarySnapshotKind::ProductCatalog, &encoded, 1024).unwrap_or(
                Sample {
                    schema_version: 0,
                    value: None,
                    labels: Vec::new(),
                },
            );
        assert_eq!(decoded, sample);

        encoded[20] ^= 0x80;
        assert_eq!(
            decode_binary_snapshot::<Sample>(BinarySnapshotKind::ProductCatalog, &encoded, 1024),
            Err(BinarySnapshotError::DigestMismatch)
        );
    }
}
