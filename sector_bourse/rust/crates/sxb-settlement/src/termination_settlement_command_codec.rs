//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_settlement_command_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码 generation 绑定终止结算命令并验证命令身份。
//!
//! 边界与不变量：
//!   只保存和解析值，不执行结算，也不读取公司或持仓权威。
//!
//! 已知风险：
//!   Corporate owner 不得自行重算或伪造命令哈希。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::GenerationId;

use super::{SettlementError, TerminationSettlementCommandV1};

/// 把结算命令编码为精确规范 JSON。
pub fn encode_termination_settlement_command(
    command: &TerminationSettlementCommandV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&CommandDto::from(command)).map_err(|failure| {
        SettlementError::new(format!("settlement-command encoding failed: {failure}"))
    })
}

/// 解码并验证一份精确规范结算命令。
pub fn decode_termination_settlement_command(
    source: &str,
) -> Result<TerminationSettlementCommandV1, SettlementError> {
    let dto: CommandDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "settlement-command JSON decoding failed: {failure}"
        ))
    })?;
    let command = decode_settlement_command_dto(dto)?;
    if encode_termination_settlement_command(&command)? != source {
        return Err(SettlementError::new(
            "termination settlement command is not canonical JSON",
        ));
    }
    Ok(command)
}

/// 把终止结算命令编码为版本化二进制快照。
pub fn encode_termination_settlement_command_binary(
    command: &TerminationSettlementCommandV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementCommand,
        &CommandDto::from(command),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-command binary encoding failed: {failure}"
        ))
    })
}

/// 严格解码版本化二进制终止结算命令并复核命令哈希。
pub fn decode_termination_settlement_command_binary(
    source: &[u8],
) -> Result<TerminationSettlementCommandV1, SettlementError> {
    let dto: CommandDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementCommand,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-command binary decoding failed: {failure}"
        ))
    })?;
    decode_settlement_command_dto(dto)
}

fn decode_settlement_command_dto(
    dto: CommandDto,
) -> Result<TerminationSettlementCommandV1, SettlementError> {
    let command = TerminationSettlementCommandV1::new(
        dto.idempotency_key,
        dto.account_id,
        dto.company_id,
        dto.instrument_id,
        dto.plan_id,
        dto.quote_id,
        dto.quote_hash,
        dto.expected_company_state_hash,
        dto.expected_market_evidence_hash,
        GenerationId::parse(&dto.expected_generation_id)
            .map_err(|_| SettlementError::new("expected_generation_id is invalid"))?,
        to_u64(dto.settlement_game_day, "settlement_game_day")?,
        to_u64(dto.state_generation, "state_generation")?,
    )?;
    if command.command_hash() != dto.command_hash {
        return Err(SettlementError::new(
            "termination settlement command hash mismatch",
        ));
    }
    Ok(command)
}

fn to_u64(value: i64, label: &str) -> Result<u64, SettlementError> {
    u64::try_from(value).map_err(|_| SettlementError::new(format!("{label} must be non-negative")))
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CommandDto {
    idempotency_key: String,
    account_id: String,
    company_id: String,
    instrument_id: String,
    plan_id: String,
    quote_id: String,
    quote_hash: String,
    expected_company_state_hash: String,
    expected_market_evidence_hash: String,
    expected_generation_id: String,
    settlement_game_day: i64,
    state_generation: i64,
    command_hash: String,
}

impl From<&TerminationSettlementCommandV1> for CommandDto {
    fn from(value: &TerminationSettlementCommandV1) -> Self {
        Self {
            idempotency_key: value.idempotency_key().to_owned(),
            account_id: value.account_id().to_owned(),
            company_id: value.company_id().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            plan_id: value.plan_id().to_owned(),
            quote_id: value.quote_id().to_owned(),
            quote_hash: value.quote_hash().to_owned(),
            expected_company_state_hash: value.expected_company_state_hash().to_owned(),
            expected_market_evidence_hash: value.expected_market_evidence_hash().to_owned(),
            expected_generation_id: value.expected_generation_id().to_string(),
            settlement_game_day: i64::try_from(value.settlement_game_day()).unwrap_or(i64::MAX),
            state_generation: i64::try_from(value.state_generation()).unwrap_or(i64::MAX),
            command_hash: value.command_hash().to_owned(),
        }
    }
}
