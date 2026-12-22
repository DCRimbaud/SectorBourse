//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-flight-recorder/src/model.rs
//! Crate：sxb-flight-recorder
//!
//! 职责：
//!   定义 flight recorder 的不可变输入、保留记录、异常标记、业务坐标和快照视图。
//!
//! 边界与不变量：
//!   时间戳只表示调用方注入的单调 tick，不绑定 wall clock；标识符和状态哈希使用定长内联存储；
//!   标识符拒绝空白、控制字符和可用于日志欺骗的双向或零宽格式字符。
//!   `elapsed_ticks` 在结束时间不早于开始时间时给出精确差值，否则为空并带异常标记。
//!
//! 已知风险：
//!   单个标识符上限为 160 个 UTF-8 字节；超长值必须在进入 recorder 前被调用方拒绝或截断为稳定摘要。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 可选操作身份的最大 UTF-8 字节数，与统一操作上下文的最大标识符宽度一致。
pub const MAX_IDENTIFIER_BYTES: usize = 160;

/// 调用方注入的单调时间戳，单位由调用方统一约定。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct MonotonicTimestamp(u64);

impl MonotonicTimestamp {
    /// 使用调用方单调时钟的原始 tick 构造时间戳。
    #[must_use]
    pub const fn new(ticks: u64) -> Self {
        Self(ticks)
    }

    /// 返回原始单调 tick。
    #[must_use]
    pub const fn ticks(self) -> u64 {
        self.0
    }
}

impl From<u64> for MonotonicTimestamp {
    fn from(ticks: u64) -> Self {
        Self::new(ticks)
    }
}

/// 记录类别；`Incident` 由调用方在写入、刷盘或其他故障后显式上报。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
#[repr(u8)]
pub enum RecordKind {
    /// 正常边界的前后耗时记录。
    Boundary = 1,
    /// 调用方上报的 incident 结果事件；recorder 不据此执行 I/O。
    Incident = 2,
}

impl RecordKind {
    /// 返回稳定的线上编码。
    #[must_use]
    pub const fn code(self) -> u8 {
        self as u8
    }

    /// 从线上编码恢复记录类别。
    #[must_use]
    pub const fn from_code(code: u8) -> Option<Self> {
        match code {
            value if value == Self::Boundary as u8 => Some(Self::Boundary),
            value if value == Self::Incident as u8 => Some(Self::Incident),
            _ => None,
        }
    }
}

/// 稳定的边界阶段编码；零保留为非法值。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct Stage(u16);

impl Stage {
    /// 游戏 tick 边界。
    pub const TICK: Self = Self(1);
    /// JNI 调用边界。
    pub const JNI: Self = Self(2);
    /// 业务命令边界。
    pub const COMMAND: Self = Self(3);
    /// 市场推进边界。
    pub const MARKET: Self = Self(4);
    /// 订单处理边界。
    pub const ORDER: Self = Self(5);
    /// 账本提交边界。
    pub const LEDGER: Self = Self(6);
    /// 风险计算边界。
    pub const RISK: Self = Self(7);
    /// 钱包副作用边界。
    pub const WALLET: Self = Self(8);
    /// 分红处理边界。
    pub const DIVIDEND: Self = Self(9);
    /// 结算边界。
    pub const SETTLEMENT: Self = Self(10);
    /// 存档写入边界。
    pub const SAVE: Self = Self(11);
    /// 读档恢复边界。
    pub const LOAD: Self = Self(12);
    /// 诊断写入边界。
    pub const DIAGNOSTIC_WRITE: Self = Self(13);
    /// 诊断刷盘边界。
    pub const DIAGNOSTIC_FLUSH: Self = Self(14);
    /// 调用方已确认的故障结果边界。
    pub const INCIDENT: Self = Self(15);

    /// 使用非零稳定编码构造阶段，供后续调用方扩展阶段集合。
    #[must_use]
    pub const fn from_code(code: u16) -> Option<Self> {
        if code == 0 {
            None
        } else {
            Some(Self(code))
        }
    }

    /// 返回稳定的阶段编码。
    #[must_use]
    pub const fn code(self) -> u16 {
        self.0
    }
}

/// 定长内联的 `operationId` 或 `attemptId`。
#[derive(Clone, Copy, Eq, PartialEq)]
pub struct Identifier {
    bytes: [u8; MAX_IDENTIFIER_BYTES],
    len: u8,
}

impl Identifier {
    /// 校验并复制一个不含控制字符、不可见格式字符和空白字符的标识符。
    pub fn new(value: &str) -> Result<Self, IdentifierError> {
        let bytes = value.as_bytes();
        if bytes.is_empty() {
            return Err(IdentifierError::Empty);
        }
        if bytes.len() > MAX_IDENTIFIER_BYTES {
            return Err(IdentifierError::TooLong);
        }
        if value.chars().any(is_forbidden_identifier_character) {
            return Err(IdentifierError::ControlOrWhitespace);
        }
        let len = match u8::try_from(bytes.len()) {
            Ok(value) => value,
            Err(_) => return Err(IdentifierError::TooLong),
        };
        let mut storage = [0_u8; MAX_IDENTIFIER_BYTES];
        for (slot, byte) in storage.iter_mut().zip(bytes.iter()) {
            *slot = *byte;
        }
        Ok(Self {
            bytes: storage,
            len,
        })
    }

    /// 返回标识符文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        let length = usize::from(self.len);
        self.bytes
            .get(..length)
            .and_then(|bytes| std::str::from_utf8(bytes).ok())
            .unwrap_or_default()
    }

    /// 返回不含填充字节的 UTF-8 原始字节。
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        let length = usize::from(self.len);
        match self.bytes.get(..length) {
            Some(bytes) => bytes,
            None => &[],
        }
    }

    pub(crate) const fn encoded_len(self) -> u8 {
        self.len
    }

    pub(crate) fn from_encoded(bytes: &[u8]) -> Result<Self, IdentifierError> {
        let value = std::str::from_utf8(bytes).map_err(|_| IdentifierError::InvalidUtf8)?;
        Self::new(value)
    }
}

fn is_forbidden_identifier_character(character: char) -> bool {
    character.is_control()
        || character.is_whitespace()
        || matches!(
            character,
            '\u{061c}'
                | '\u{180e}'
                | '\u{200b}'..='\u{200f}'
                | '\u{202a}'..='\u{202e}'
                | '\u{2060}'..='\u{206f}'
                | '\u{feff}'
        )
}

impl std::fmt::Debug for Identifier {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_tuple("Identifier")
            .field(&self.as_str())
            .finish()
    }
}

/// 标识符校验失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IdentifierError {
    /// 标识符为空。
    Empty,
    /// UTF-8 字节数超过 [`MAX_IDENTIFIER_BYTES`]。
    TooLong,
    /// 标识符包含控制字符、不可见格式字符或空白字符。
    ControlOrWhitespace,
    /// 线上字节不是合法 UTF-8。
    InvalidUtf8,
}

impl Display for IdentifierError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Empty => formatter.write_str("identifier must not be empty"),
            Self::TooLong => formatter.write_str("identifier exceeds 160 UTF-8 bytes"),
            Self::ControlOrWhitespace => formatter.write_str(
                "identifier contains a forbidden formatting, control, or whitespace character",
            ),
            Self::InvalidUtf8 => formatter.write_str("identifier is not valid UTF-8"),
        }
    }
}

impl Error for IdentifierError {}

/// 内联保存的 32 字节状态哈希。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub struct StateHash([u8; 32]);

impl StateHash {
    /// 从原始 32 字节摘要构造状态哈希。
    #[must_use]
    pub const fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    /// 从恰好 64 位小写十六进制文本解析状态哈希。
    pub fn from_hex(value: &str) -> Result<Self, StateHashError> {
        let text = value.as_bytes();
        if text.len() != 64 {
            return Err(StateHashError::InvalidLength);
        }
        let mut output = [0_u8; 32];
        for (slot, pair) in output.iter_mut().zip(text.chunks_exact(2)) {
            let high_byte = match pair.first() {
                Some(value) => *value,
                None => return Err(StateHashError::InvalidHex),
            };
            let low_byte = match pair.get(1) {
                Some(value) => *value,
                None => return Err(StateHashError::InvalidHex),
            };
            let high = decode_nibble(high_byte).ok_or(StateHashError::InvalidHex)?;
            let low = decode_nibble(low_byte).ok_or(StateHashError::InvalidHex)?;
            let shifted = high.checked_shl(4).ok_or(StateHashError::InvalidHex)?;
            *slot = shifted | low;
        }
        Ok(Self(output))
    }

    /// 返回原始 32 字节摘要。
    #[must_use]
    pub const fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }
}

impl Display for StateHash {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        for byte in self.0 {
            let high = byte.checked_shr(4).unwrap_or(0);
            let low = byte & 0x0f;
            for nibble in [high, low] {
                let digit = char::from_digit(u32::from(nibble), 16).unwrap_or('?');
                write!(formatter, "{digit}")?;
            }
        }
        Ok(())
    }
}

/// 状态哈希文本或长度非法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StateHashError {
    /// 输入不是 64 个 ASCII 字符。
    InvalidLength,
    /// 输入不是严格小写十六进制。
    InvalidHex,
}

impl Display for StateHashError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidLength => {
                formatter.write_str("state hash must contain exactly 64 hexadecimal characters")
            }
            Self::InvalidHex => {
                formatter.write_str("state hash must use lower-case hexadecimal characters")
            }
        }
    }
}

impl Error for StateHashError {}

/// 记录时检测到的诊断异常位集；异常不会阻止记录写入。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct AnomalyFlags(u16);

impl AnomalyFlags {
    /// 没有异常。
    pub const NONE: Self = Self(0);
    /// 结束时间早于开始时间，耗时为负。
    pub const INVALID_TIME_RANGE: Self = Self(1);
    /// 当前开始时间早于此前观察到的最大开始时间。
    pub const OUT_OF_ORDER_TIMESTAMP: Self = Self(2);
    /// 当前保留窗口已存在同类别、同业务坐标与同阶段身份的记录。
    pub const DUPLICATE_STAGE: Self = Self(4);

    const KNOWN_BITS: u16 = 7;

    /// 从线上位集恢复异常标记，拒绝未知位。
    #[must_use]
    pub const fn from_bits(bits: u16) -> Option<Self> {
        if bits & !Self::KNOWN_BITS == 0 {
            Some(Self(bits))
        } else {
            None
        }
    }

    /// 返回线上位集。
    #[must_use]
    pub const fn bits(self) -> u16 {
        self.0
    }

    /// 判断是否包含全部给定标记。
    #[must_use]
    pub const fn contains(self, flag: Self) -> bool {
        self.0 & flag.0 == flag.0
    }

    /// 判断是否没有任何异常。
    #[must_use]
    pub const fn is_empty(self) -> bool {
        self.0 == 0
    }

    pub(crate) const fn union(self, other: Self) -> Self {
        Self(self.0 | other.0)
    }
}

/// 调用方提交的一条不可变边界记录。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct BoundaryRecord {
    /// 正常边界或调用方上报的 incident 结果。
    pub kind: RecordKind,
    /// 关键边界所属阶段。
    pub stage: Stage,
    /// 边界开始前后的调用方单调 tick。
    pub started_at: MonotonicTimestamp,
    /// 边界结束时的调用方单调 tick。
    pub finished_at: MonotonicTimestamp,
    /// 可选业务操作身份；重试应共享同一值。
    pub operation_id: Option<Identifier>,
    /// 可选单次尝试身份；每次重试应使用独立值。
    pub attempt_id: Option<Identifier>,
    /// 记录所属业务 generation。
    pub generation: u64,
    /// 记录所属业务提交序列。
    pub sequence: u64,
    /// 记录所属游戏日。
    pub game_day: u64,
    /// 记录所属游戏 tick。
    pub tick: u64,
    /// 记录所属账本 tick。
    pub ledger_tick: u64,
    /// 记录发生时已知的 32 字节状态哈希。
    pub state_hash: StateHash,
}

impl BoundaryRecord {
    /// 返回精确耗时；当结束时间早于开始时间时返回 `None`。
    #[must_use]
    pub const fn elapsed_ticks(&self) -> Option<u64> {
        if self.finished_at.ticks() >= self.started_at.ticks() {
            self.finished_at
                .ticks()
                .checked_sub(self.started_at.ticks())
        } else {
            None
        }
    }

    pub(crate) fn duplicate_identity_matches(&self, retained: &Self) -> bool {
        self.kind == retained.kind
            && self.stage == retained.stage
            && self.operation_id == retained.operation_id
            && self.attempt_id == retained.attempt_id
            && self.generation == retained.generation
            && self.sequence == retained.sequence
            && self.game_day == retained.game_day
            && self.tick == retained.tick
            && self.ledger_tick == retained.ledger_tick
    }
}

/// 已写入窗口、带派生耗时与异常标记的记录。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RecordedBoundary {
    record: BoundaryRecord,
    elapsed_ticks: Option<u64>,
    anomalies: AnomalyFlags,
}

impl RecordedBoundary {
    pub(crate) const fn new(
        record: BoundaryRecord,
        elapsed_ticks: Option<u64>,
        anomalies: AnomalyFlags,
    ) -> Self {
        Self {
            record,
            elapsed_ticks,
            anomalies,
        }
    }

    /// 返回原始记录类别。
    #[must_use]
    pub const fn kind(&self) -> RecordKind {
        self.record.kind
    }

    /// 返回阶段。
    #[must_use]
    pub const fn stage(&self) -> Stage {
        self.record.stage
    }

    /// 返回开始时间。
    #[must_use]
    pub const fn started_at(&self) -> MonotonicTimestamp {
        self.record.started_at
    }

    /// 返回结束时间。
    #[must_use]
    pub const fn finished_at(&self) -> MonotonicTimestamp {
        self.record.finished_at
    }

    /// 返回可选操作身份。
    #[must_use]
    pub const fn operation_id(&self) -> Option<Identifier> {
        self.record.operation_id
    }

    /// 返回可选尝试身份。
    #[must_use]
    pub const fn attempt_id(&self) -> Option<Identifier> {
        self.record.attempt_id
    }

    /// 返回业务 generation。
    #[must_use]
    pub const fn generation(&self) -> u64 {
        self.record.generation
    }

    /// 返回业务 sequence。
    #[must_use]
    pub const fn sequence(&self) -> u64 {
        self.record.sequence
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.record.game_day
    }

    /// 返回游戏 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.record.tick
    }

    /// 返回账本 tick。
    #[must_use]
    pub const fn ledger_tick(&self) -> u64 {
        self.record.ledger_tick
    }

    /// 返回状态哈希。
    #[must_use]
    pub const fn state_hash(&self) -> StateHash {
        self.record.state_hash
    }

    /// 返回精确耗时；开始/结束时间倒置时为空。
    #[must_use]
    pub const fn elapsed_ticks(&self) -> Option<u64> {
        self.elapsed_ticks
    }

    /// 返回写入时记录的异常标记。
    #[must_use]
    pub const fn anomalies(&self) -> AnomalyFlags {
        self.anomalies
    }

    pub(crate) const fn record(&self) -> BoundaryRecord {
        self.record
    }
}

/// 单次写入的无分配回执。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RecordReceipt {
    evicted_oldest: bool,
    retained_count: usize,
    accepted_count: u128,
    dropped_count: u128,
    anomalies: AnomalyFlags,
}

impl RecordReceipt {
    pub(crate) const fn new(
        evicted_oldest: bool,
        retained_count: usize,
        accepted_count: u128,
        dropped_count: u128,
        anomalies: AnomalyFlags,
    ) -> Self {
        Self {
            evicted_oldest,
            retained_count,
            accepted_count,
            dropped_count,
            anomalies,
        }
    }

    /// 表示本次写入是否因窗口已满而淘汰最旧记录。
    #[must_use]
    pub const fn evicted_oldest(&self) -> bool {
        self.evicted_oldest
    }

    /// 返回写入后保留的记录数。
    #[must_use]
    pub const fn retained_count(&self) -> usize {
        self.retained_count
    }

    /// 返回自上次 `clear`/`rotate` 以来累计接收的记录数。
    #[must_use]
    pub const fn accepted_count(&self) -> u128 {
        self.accepted_count
    }

    /// 返回自上次 `clear`/`rotate` 以来累计淘汰的记录数。
    #[must_use]
    pub const fn dropped_count(&self) -> u128 {
        self.dropped_count
    }

    /// 返回本次记录计算出的异常标记。
    #[must_use]
    pub const fn anomalies(&self) -> AnomalyFlags {
        self.anomalies
    }
}

/// 不可变快照，记录按最旧到最新的顺序排列。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FlightSnapshot {
    capacity: usize,
    accepted_count: u128,
    dropped_count: u128,
    records: Vec<RecordedBoundary>,
}

impl FlightSnapshot {
    pub(crate) fn from_parts(
        capacity: usize,
        accepted_count: u128,
        dropped_count: u128,
        records: Vec<RecordedBoundary>,
    ) -> Self {
        Self {
            capacity,
            accepted_count,
            dropped_count,
            records,
        }
    }

    /// 返回构造 recorder 时固定的逻辑容量。
    #[must_use]
    pub const fn capacity(&self) -> usize {
        self.capacity
    }

    /// 返回快照生成前累计接收的记录数。
    #[must_use]
    pub const fn accepted_count(&self) -> u128 {
        self.accepted_count
    }

    /// 返回快照生成前累计因容量淘汰的记录数。
    #[must_use]
    pub const fn dropped_count(&self) -> u128 {
        self.dropped_count
    }

    /// 返回保留记录数。
    #[must_use]
    pub fn len(&self) -> usize {
        self.records.len()
    }

    /// 判断快照是否不含任何保留记录。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.records.is_empty()
    }

    /// 返回按最旧到最新顺序排列的记录。
    #[must_use]
    pub fn records(&self) -> &[RecordedBoundary] {
        &self.records
    }

    /// 编码为稳定二进制快照。
    pub fn encode(&self) -> Result<Vec<u8>, SnapshotError> {
        crate::encode_snapshot(self)
    }

    /// 从稳定二进制快照离线解析。
    pub fn decode(source: &[u8]) -> Result<Self, SnapshotError> {
        crate::decode_snapshot(source)
    }
}

/// 快照编解码失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum SnapshotError {
    /// 输入长度不足或记录在声明边界前截断。
    Truncated,
    /// 固定 magic 不匹配。
    InvalidMagic,
    /// 快照格式版本不受支持。
    UnsupportedVersion(u16),
    /// 头部长度字段与当前格式不符。
    InvalidHeaderLength(u16),
    /// 头部容量为零。
    ZeroCapacity,
    /// 容量无法表示为目标平台 `usize`。
    CapacityOutOfRange,
    /// 记录数超过容量或无法表示为目标平台 `usize`。
    RecordCountOutOfRange,
    /// 载荷长度与输入实际长度不符。
    PayloadLengthMismatch,
    /// 累计接收、保留与丢弃计数不满足固定窗口生命周期关系。
    AccountingMismatch,
    /// SHA-256 校验和不匹配。
    ChecksumMismatch,
    /// 记录类别编码非法。
    InvalidRecordKind(u8),
    /// 记录保留字节非零。
    NonZeroReservedByte(u8),
    /// 阶段编码为零。
    InvalidStage(u16),
    /// 可选字段存在标记不是零或一。
    InvalidOptionalMarker(u8),
    /// 标识符空、过长、含控制/空白字符或不是 UTF-8。
    InvalidIdentifier,
    /// 耗时存在标记、值或与开始/结束时间的关系不符合规范。
    InvalidElapsedEncoding,
    /// 异常标记包含未知位、与时间范围矛盾或与已保留记录历史不一致。
    InvalidAnomalyFlags(u16),
    /// 声明的记录载荷解码后仍有剩余字节。
    TrailingBytes,
    /// 为快照输出分配内存失败。
    AllocationFailed,
    /// 编码长度溢出。
    LengthOverflow,
}

impl Display for SnapshotError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Truncated => formatter.write_str("snapshot is truncated"),
            Self::InvalidMagic => formatter.write_str("snapshot magic does not match"),
            Self::UnsupportedVersion(version) => {
                write!(formatter, "unsupported snapshot version {version}")
            }
            Self::InvalidHeaderLength(length) => {
                write!(formatter, "invalid snapshot header length {length}")
            }
            Self::ZeroCapacity => formatter.write_str("snapshot capacity must be non-zero"),
            Self::CapacityOutOfRange => {
                formatter.write_str("snapshot capacity does not fit this platform")
            }
            Self::RecordCountOutOfRange => {
                formatter.write_str("snapshot record count does not fit capacity or platform")
            }
            Self::PayloadLengthMismatch => {
                formatter.write_str("snapshot payload length does not match input")
            }
            Self::AccountingMismatch => formatter.write_str(
                "snapshot counters do not match fixed-window retained and dropped counts",
            ),
            Self::ChecksumMismatch => formatter.write_str("snapshot checksum does not match"),
            Self::InvalidRecordKind(code) => write!(formatter, "invalid record kind {code}"),
            Self::NonZeroReservedByte(value) => {
                write!(formatter, "reserved record byte must be zero, got {value}")
            }
            Self::InvalidStage(code) => write!(formatter, "invalid stage code {code}"),
            Self::InvalidOptionalMarker(value) => {
                write!(formatter, "invalid optional field marker {value}")
            }
            Self::InvalidIdentifier => formatter.write_str("snapshot identifier is invalid"),
            Self::InvalidElapsedEncoding => {
                formatter.write_str("snapshot elapsed encoding is not canonical")
            }
            Self::InvalidAnomalyFlags(bits) => {
                write!(
                    formatter,
                    "snapshot anomaly flags are invalid or inconsistent with retained history: {bits:#06x}"
                )
            }
            Self::TrailingBytes => formatter.write_str("snapshot contains trailing bytes"),
            Self::AllocationFailed => formatter.write_str("snapshot allocation failed"),
            Self::LengthOverflow => formatter.write_str("snapshot length overflow"),
        }
    }
}

impl Error for SnapshotError {}

fn decode_nibble(value: u8) -> Option<u8> {
    match value {
        b'0'..=b'9' => value.checked_sub(b'0'),
        b'a'..=b'f' => value
            .checked_sub(b'a')
            .and_then(|nibble| nibble.checked_add(10)),
        _ => None,
    }
}
