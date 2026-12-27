//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_committed_snapshot.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   为完整 `LiveCommittedStateV1` 提供 ABI120/121 单 key 保存与恢复：同一份规范状态文档
//!   经单 key zstd envelope 编码为不透明 `SXB1:` 文本，恢复时先完成全部解码和域闭合校验，
//!   再原子创建新 handle。
//!
//! 边界与不变量：
//!   状态文档包含执行 runtime、唯一市场 owner、primary/bootstrap、全部侧域、observation、
//!   sequence 与 committed state hash；外 envelope 与内文档分别复核规范编码和哈希，不设置
//!   业务总量上限，不读取或回退旧 JSON 多字段恢复路径。
//!
//! 失败语义：
//!   截断、尾随、非法 Base64、坏 hash、未知版本/buildId、域漂移、冲突 observation 或规范
//!   重编码不一致均返回错误且不创建 handle；恢复过程不会修改原 handle。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use super::{
    create_restored_committed_handle, restore_committed_state_binary_parts, run_handle,
    runtime_failure, CommittedStateBinaryRestoreParts, LiveCommittedStateV1, LiveFailure,
    Observation,
};
#[cfg(test)]
use super::{guarded, LiveHandleResponse};
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::json;
use sxb_application::{
    encode_live_cash_stock_snapshot_binary, encode_live_market_state_binary,
    pending_public_events::PublicEventStoreV1, CampaignStartConfigurationV1,
};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_corporate::{
    encode_company_catalog_binary, encode_company_day_snapshot_binary,
    encode_dividend_runtime_snapshot_binary,
};
use sxb_funds::encode_fund_runtime_snapshot_binary;
use sxb_products::{encode_commodity_quotes_binary, encode_product_catalog_binary};
use sxb_settlement::{
    encode_termination_event_snapshot_binary, encode_termination_store_snapshot_binary,
};
use sxb_snapshot_vnext::{
    decode_single_key_snapshot, encode_single_key_snapshot, DecodedSingleKeySnapshot,
    SingleKeySnapshotMetadata, SINGLE_KEY_SCHEMA_VERSION, SINGLE_KEY_SNAPSHOT_KEY,
};
#[cfg(test)]
use sxb_snapshot_vnext::{decode_single_key_snapshot_text, SINGLE_KEY_TEXT_PREFIX};

/// 外层单 key envelope 之后的状态文档 schema 版本。
pub(crate) const COMMITTED_SNAPSHOT_SCHEMA_VERSION: u32 = 2;
/// 当前构建可接受的单 key 状态文档 build 标识。
pub(crate) const LIVE_COMMITTED_SNAPSHOT_BUILD_ID: &str = concat!(
    "sector-bourse-core-",
    env!("CARGO_PKG_VERSION"),
    "-committed-snapshot-v2"
);

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct RestoreCommittedSnapshotRequest {
    pub(super) snapshot_envelope: Vec<u8>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CommittedSnapshotExportResult {
    pub(super) snapshot_envelope: Vec<u8>,
    pub(super) snapshot_key: String,
    pub(super) build_id: String,
    pub(super) state_schema_version: u32,
    pub(super) envelope_schema_version: u32,
    pub(super) committed_state_hash: String,
    pub(super) sequence: u64,
    pub(super) state_len: u64,
    pub(super) compressed_len: u64,
    pub(super) envelope_len: u64,
    pub(super) state_sha256: String,
    pub(super) compressed_sha256: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct RestoreCommittedSnapshotResult {
    pub(super) snapshot_key: String,
    pub(super) build_id: String,
    pub(super) state_schema_version: u32,
    pub(super) envelope_schema_version: u32,
    pub(super) committed_state_hash: String,
    pub(super) sequence: u64,
    pub(super) state_len: u64,
    pub(super) compressed_len: u64,
    pub(super) envelope_len: u64,
    pub(super) state_sha256: String,
    pub(super) compressed_sha256: String,
}

#[cfg(any())]
#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommittedSnapshotDocument {
    schema_version: u32,
    observation: CommittedSnapshotObservation,
    primary_instrument_id: Option<String>,
    bootstrap_hash: Option<String>,
    runtime: Box<RawValue>,
    market: Box<RawValue>,
    product_catalog: Option<Box<RawValue>>,
    product_quotes: Option<Box<RawValue>>,
    fund_runtime: Option<Box<RawValue>>,
    dividend_runtime: Option<Box<RawValue>>,
    company_day: Option<Box<RawValue>>,
    company_catalog: Option<Box<RawValue>>,
    termination_events: Option<Box<RawValue>>,
    termination_store: Option<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    campaign_start_configuration: Option<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    public_events: Option<Box<RawValue>>,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct CommittedSnapshotBinaryDocument {
    schema_version: u32,
    observation: CommittedSnapshotObservation,
    primary_instrument_id: Option<String>,
    bootstrap_hash: Option<String>,
    runtime_snapshot: Vec<u8>,
    market_state_snapshot: Vec<u8>,
    product_catalog_snapshot: Option<Vec<u8>>,
    product_quote_snapshot: Option<Vec<u8>>,
    fund_runtime_snapshot: Option<Vec<u8>>,
    dividend_runtime_snapshot: Option<Vec<u8>>,
    company_day_snapshot: Option<Vec<u8>>,
    company_catalog_snapshot: Option<Vec<u8>>,
    termination_events_snapshot: Option<Vec<u8>>,
    termination_store_snapshot: Option<Vec<u8>>,
    campaign_start_configuration_snapshot: Option<Vec<u8>>,
    pub(super) public_events_snapshot: Option<Vec<u8>>,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommittedSnapshotObservation {
    sequence: u64,
    generation: String,
    day_id: u64,
    local_tick: u32,
    ledger_tick: u64,
    committed_state_hash: String,
}

struct DecodedCommittedSnapshot {
    committed: LiveCommittedStateV1,
    observation: Observation,
    metadata: SingleKeySnapshotMetadata,
}

fn snapshot_failure(label: &str, error: impl std::fmt::Display) -> LiveFailure {
    LiveFailure::diagnostic("SXB-LIVE-SNAPSHOT", format!("{label}: {error}"))
}

fn canonical_failure(label: &str, error: impl std::fmt::Display) -> LiveFailure {
    LiveFailure::diagnostic("SXB-LIVE-CANONICAL", format!("{label}: {error}"))
}

#[cfg(any())]
fn parse_raw(
    source: String,
    code: &'static str,
    label: &str,
) -> Result<Box<RawValue>, LiveFailure> {
    serde_json::from_str(&source).map_err(|error| {
        LiveFailure::diagnostic(code, format!("{label} is not a JSON value: {error}"))
    })
}

#[cfg(any())]
fn encode_committed_document(
    committed: &LiveCommittedStateV1,
    observation: &Observation,
) -> Result<String, LiveFailure> {
    if i64::try_from(observation.sequence).is_err() {
        return Err(canonical_failure(
            "committed snapshot sequence",
            "sequence exceeds signed long range",
        ));
    }
    let local_tick = u32::try_from(observation.tick)
        .map_err(|error| canonical_failure("committed snapshot observation", error))?;
    let runtime_json = committed
        .runtime
        .encode_canonical_snapshot()
        .map_err(|error| runtime_failure(error, None))?;
    let market_json = encode_live_market_state(&committed.market).map_err(|error| {
        LiveFailure::diagnostic("SXB-LIVE-MARKET", format!("snapshot market state: {error}"))
    })?;
    let product_catalog_json = committed
        .product_catalog
        .as_deref()
        .map(|value| encode_product_catalog(value.snapshot.catalog()))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PRODUCT-CATALOG",
                format!("snapshot catalog: {error}"),
            )
        })?;
    let product_quote_json = committed
        .product_quotes
        .as_deref()
        .map(|value| encode_commodity_quotes(&value.snapshot))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PRODUCT-QUOTE",
                format!("snapshot product quotes: {error}"),
            )
        })?;
    let fund_runtime_json = committed
        .fund_runtime
        .as_deref()
        .map(|value| encode_fund_runtime_snapshot(&value.owner))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic("SXB-LIVE-FUND", format!("snapshot fund runtime: {error}"))
        })?;
    let dividend_runtime_json = committed
        .dividend_runtime
        .as_deref()
        .map(|value| encode_dividend_runtime_snapshot(&value.owner))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-DIVIDEND",
                format!("snapshot dividend runtime: {error}"),
            )
        })?;
    let company_day_json = committed
        .company_day
        .as_deref()
        .map(|value| {
            value.domain.capture_snapshot().map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("snapshot company day: {error}"),
                )
            })
        })
        .transpose()?
        .map(|snapshot| encode_company_day_snapshot(&snapshot))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-COMPANY-DAY",
                format!("snapshot company day encoding: {error}"),
            )
        })?;
    let company_catalog_json = committed
        .company_day
        .as_deref()
        .map(|value| encode_company_catalog(value.domain.lifecycle().catalog()))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-COMPANY-LIFECYCLE",
                format!("snapshot company catalog: {error}"),
            )
        })?;
    let termination_events_json = committed
        .termination_events
        .as_deref()
        .map(|value| encode_termination_event_snapshot(&value.snapshot))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-TERMINATION",
                format!("snapshot termination events: {error}"),
            )
        })?;
    let termination_store_json = committed
        .termination_store
        .as_deref()
        .map(|value| encode_termination_store_snapshot(value.workflow.store_snapshot()))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-TERMINATION",
                format!("snapshot termination store: {error}"),
            )
        })?;
    let campaign_start_configuration = committed
        .campaign_start_configuration
        .as_ref()
        .map(CampaignStartConfigurationV1::encode_binary)
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-CANONICAL",
                format!("campaign start configuration encoding: {error}"),
            )
        })?
        .map(|bytes| {
            parse_raw(
                String::from_utf8(bytes).map_err(|error| {
                    LiveFailure::diagnostic("SXB-LIVE-CANONICAL", error.to_string())
                })?,
                "SXB-LIVE-SNAPSHOT",
                "campaign start configuration",
            )
        })
        .transpose()?;
    let public_events_json = committed
        .public_events
        .as_deref()
        .map(PublicEventStoreV1::encode_snapshot)
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PUBLIC-EVENT",
                format!("snapshot public events: {error}"),
            )
        })?;
    let document = CommittedSnapshotDocument {
        schema_version: COMMITTED_SNAPSHOT_SCHEMA_VERSION,
        observation: CommittedSnapshotObservation {
            sequence: observation.sequence,
            generation: observation.generation.clone(),
            day_id: observation.day_id,
            local_tick,
            ledger_tick: observation.ledger_tick,
            committed_state_hash: observation.state_hash.clone(),
        },
        primary_instrument_id: committed.primary_instrument_id.clone(),
        bootstrap_hash: committed.bootstrap_hash.clone(),
        runtime: parse_raw(runtime_json, "SXB-LIVE-SNAPSHOT", "runtime snapshot")?,
        market: parse_raw(market_json, "SXB-LIVE-SNAPSHOT", "market state")?,
        product_catalog: product_catalog_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "product catalog"))
            .transpose()?,
        product_quotes: product_quote_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "product quotes"))
            .transpose()?,
        fund_runtime: fund_runtime_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "fund runtime"))
            .transpose()?,
        dividend_runtime: dividend_runtime_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "dividend runtime"))
            .transpose()?,
        company_day: company_day_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "company day"))
            .transpose()?,
        company_catalog: company_catalog_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "company catalog"))
            .transpose()?,
        termination_events: termination_events_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "termination events"))
            .transpose()?,
        termination_store: termination_store_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "termination store"))
            .transpose()?,
        campaign_start_configuration,
        public_events: public_events_json
            .map(|source| parse_raw(source, "SXB-LIVE-SNAPSHOT", "public events"))
            .transpose()?,
    };
    serde_json::to_string(&document)
        .map_err(|error| canonical_failure("committed snapshot document", error))
}

fn encode_committed_binary_document(
    committed: &LiveCommittedStateV1,
    observation: &Observation,
) -> Result<Vec<u8>, LiveFailure> {
    if i64::try_from(observation.sequence).is_err() {
        return Err(canonical_failure(
            "committed snapshot sequence",
            "sequence exceeds signed long range",
        ));
    }
    let local_tick = u32::try_from(observation.tick)
        .map_err(|error| canonical_failure("committed snapshot observation", error))?;
    let runtime = committed
        .runtime
        .capture_snapshot()
        .map_err(|error| runtime_failure(error, None))?;
    let runtime_snapshot = encode_live_cash_stock_snapshot_binary(&runtime)
        .map_err(|error| canonical_failure("runtime snapshot", error))?;
    let market_state_snapshot =
        encode_live_market_state_binary(&committed.market).map_err(|error| {
            LiveFailure::diagnostic("SXB-LIVE-MARKET", format!("snapshot market state: {error}"))
        })?;
    let product_catalog_snapshot = committed
        .product_catalog
        .as_deref()
        .map(|value| encode_product_catalog_binary(value.snapshot.catalog()))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PRODUCT-CATALOG",
                format!("snapshot catalog: {error}"),
            )
        })?;
    let product_quote_snapshot = committed
        .product_quotes
        .as_deref()
        .map(|value| encode_commodity_quotes_binary(&value.snapshot))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PRODUCT-QUOTE",
                format!("snapshot product quotes: {error}"),
            )
        })?;
    let fund_runtime_snapshot = committed
        .fund_runtime
        .as_deref()
        .map(|value| encode_fund_runtime_snapshot_binary(&value.owner))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic("SXB-LIVE-FUND", format!("snapshot fund runtime: {error}"))
        })?;
    let dividend_runtime_snapshot = committed
        .dividend_runtime
        .as_deref()
        .map(|value| encode_dividend_runtime_snapshot_binary(&value.owner))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-DIVIDEND",
                format!("snapshot dividend runtime: {error}"),
            )
        })?;
    let company_day_snapshot = committed
        .company_day
        .as_deref()
        .map(|value| {
            value.domain.capture_snapshot().map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("snapshot company day: {error}"),
                )
            })
        })
        .transpose()?
        .map(|snapshot| encode_company_day_snapshot_binary(&snapshot))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-COMPANY-DAY",
                format!("snapshot company day encoding: {error}"),
            )
        })?;
    let company_catalog_snapshot = committed
        .company_day
        .as_deref()
        .map(|value| encode_company_catalog_binary(value.domain.lifecycle().catalog()))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-COMPANY-LIFECYCLE",
                format!("snapshot company catalog: {error}"),
            )
        })?;
    let termination_events_snapshot = committed
        .termination_events
        .as_deref()
        .map(|value| encode_termination_event_snapshot_binary(&value.snapshot))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-TERMINATION",
                format!("snapshot termination events: {error}"),
            )
        })?;
    let termination_store_snapshot = committed
        .termination_store
        .as_deref()
        .map(|value| encode_termination_store_snapshot_binary(value.workflow.store_snapshot()))
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-TERMINATION",
                format!("snapshot termination store: {error}"),
            )
        })?;
    let campaign_start_configuration_snapshot = committed
        .campaign_start_configuration
        .as_ref()
        .map(CampaignStartConfigurationV1::encode_binary)
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-CANONICAL",
                format!("snapshot campaign start configuration: {error}"),
            )
        })?;
    let public_events_snapshot = committed
        .public_events
        .as_deref()
        .map(PublicEventStoreV1::encode_binary)
        .transpose()
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PUBLIC-EVENT",
                format!("snapshot public events: {error}"),
            )
        })?;
    let document = CommittedSnapshotBinaryDocument {
        schema_version: COMMITTED_SNAPSHOT_SCHEMA_VERSION,
        observation: CommittedSnapshotObservation {
            sequence: observation.sequence,
            generation: observation.generation.clone(),
            day_id: observation.day_id,
            local_tick,
            ledger_tick: observation.ledger_tick,
            committed_state_hash: observation.state_hash.clone(),
        },
        primary_instrument_id: committed.primary_instrument_id.clone(),
        bootstrap_hash: committed.bootstrap_hash.clone(),
        runtime_snapshot,
        market_state_snapshot,
        product_catalog_snapshot,
        product_quote_snapshot,
        fund_runtime_snapshot,
        dividend_runtime_snapshot,
        company_day_snapshot,
        company_catalog_snapshot,
        termination_events_snapshot,
        termination_store_snapshot,
        campaign_start_configuration_snapshot,
        public_events_snapshot,
    };
    encode_binary_snapshot(
        BinarySnapshotKind::CommittedState,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| canonical_failure("committed snapshot state document", error))
}

#[cfg(test)]
fn decode_committed_snapshot(source: &str) -> Result<DecodedCommittedSnapshot, LiveFailure> {
    if !source.starts_with(SINGLE_KEY_TEXT_PREFIX) {
        return Err(snapshot_failure(
            "committed single-key snapshot",
            "request must be the opaque SXB1: text produced by ABI120",
        ));
    }
    let decoded = decode_single_key_snapshot_text(source)
        .map_err(|error| snapshot_failure("single-key snapshot envelope", error))?;
    decode_committed_snapshot_decoded(decoded)
}

fn decode_committed_snapshot_envelope(
    source: &[u8],
) -> Result<DecodedCommittedSnapshot, LiveFailure> {
    let decoded = decode_single_key_snapshot(source)
        .map_err(|error| snapshot_failure("single-key snapshot envelope", error))?;
    decode_committed_snapshot_decoded(decoded)
}

fn decode_committed_snapshot_decoded(
    decoded: DecodedSingleKeySnapshot,
) -> Result<DecodedCommittedSnapshot, LiveFailure> {
    if decoded.metadata().schema_version() != SINGLE_KEY_SCHEMA_VERSION {
        return Err(snapshot_failure(
            "single-key snapshot envelope",
            "envelope schema version is unsupported",
        ));
    }
    if decoded.metadata().core_build_id() != LIVE_COMMITTED_SNAPSHOT_BUILD_ID {
        return Err(snapshot_failure(
            "single-key snapshot buildId",
            format!(
                "expected {}, got {}",
                LIVE_COMMITTED_SNAPSHOT_BUILD_ID,
                decoded.metadata().core_build_id()
            ),
        ));
    }
    let document: CommittedSnapshotBinaryDocument = decode_binary_snapshot(
        BinarySnapshotKind::CommittedState,
        decoded.state(),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| canonical_failure("committed snapshot state document", error))?;
    if document.schema_version != COMMITTED_SNAPSHOT_SCHEMA_VERSION {
        return Err(canonical_failure(
            "committed snapshot state document",
            format!(
                "unsupported state schema version {}",
                document.schema_version
            ),
        ));
    }

    let parts = CommittedStateBinaryRestoreParts {
        runtime_snapshot: &document.runtime_snapshot,
        market_state_snapshot: &document.market_state_snapshot,
        primary_instrument_id: document.primary_instrument_id.as_deref(),
        bootstrap_hash: document.bootstrap_hash.as_deref(),
        committed_state_hash: Some(document.observation.committed_state_hash.as_str()),
        product_catalog_snapshot: document.product_catalog_snapshot.as_deref(),
        product_quote_snapshot: document.product_quote_snapshot.as_deref(),
        fund_runtime_snapshot: document.fund_runtime_snapshot.as_deref(),
        dividend_runtime_snapshot: document.dividend_runtime_snapshot.as_deref(),
        company_day_snapshot: document.company_day_snapshot.as_deref(),
        company_catalog_snapshot: document.company_catalog_snapshot.as_deref(),
        termination_events_snapshot: document.termination_events_snapshot.as_deref(),
        termination_store_snapshot: document.termination_store_snapshot.as_deref(),
        campaign_start_configuration_snapshot: document
            .campaign_start_configuration_snapshot
            .as_deref(),
        public_events_snapshot: document.public_events_snapshot.as_deref(),
    };
    let restored = restore_committed_state_binary_parts(&parts)?;
    let legacy_committed_state_hash = restored.legacy_committed_state_hash.clone();
    let requires_canonical_rewrite = restored.requires_canonical_rewrite;
    let committed = restored.committed;
    let actual_observation =
        super::committed_observation(&committed, document.observation.sequence)?;
    let observation_hash_matches = actual_observation.state_hash
        == document.observation.committed_state_hash
        || legacy_committed_state_hash.as_deref()
            == Some(document.observation.committed_state_hash.as_str());
    if actual_observation.generation != document.observation.generation
        || actual_observation.day_id != document.observation.day_id
        || actual_observation.tick != u64::from(document.observation.local_tick)
        || actual_observation.ledger_tick != document.observation.ledger_tick
        || !observation_hash_matches
    {
        return Err(canonical_failure(
            "committed snapshot observation",
            "observation metadata conflicts with the reconstructed committed state",
        ));
    }
    if i64::try_from(actual_observation.sequence).is_err() {
        return Err(canonical_failure(
            "committed snapshot observation",
            "sequence exceeds signed long range",
        ));
    }
    if requires_canonical_rewrite {
        let rebuilt = encode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| canonical_failure("committed snapshot state document", error))?;
        if rebuilt.as_slice() != decoded.state() {
            return Err(canonical_failure(
                "committed snapshot state document",
                "legacy committed state document is not canonical",
            ));
        }
    } else {
        let rebuilt = encode_committed_binary_document(&committed, &actual_observation)?;
        if rebuilt.as_slice() != decoded.state() {
            return Err(canonical_failure(
                "committed snapshot state document",
                "re-encoded committed state differs from the decoded state",
            ));
        }
    }
    Ok(DecodedCommittedSnapshot {
        committed,
        observation: actual_observation,
        metadata: decoded.metadata().clone(),
    })
}

fn export_result(
    envelope: Vec<u8>,
    metadata: &SingleKeySnapshotMetadata,
    observation: &Observation,
) -> CommittedSnapshotExportResult {
    CommittedSnapshotExportResult {
        snapshot_envelope: envelope,
        snapshot_key: SINGLE_KEY_SNAPSHOT_KEY.to_owned(),
        build_id: LIVE_COMMITTED_SNAPSHOT_BUILD_ID.to_owned(),
        state_schema_version: COMMITTED_SNAPSHOT_SCHEMA_VERSION,
        envelope_schema_version: SINGLE_KEY_SCHEMA_VERSION,
        committed_state_hash: observation.state_hash.clone(),
        sequence: observation.sequence,
        state_len: metadata.state_len(),
        compressed_len: metadata.compressed_len(),
        envelope_len: metadata.envelope_len(),
        state_sha256: metadata.state_sha256_hex().to_owned(),
        compressed_sha256: metadata.compressed_sha256_hex().to_owned(),
    }
}

fn restore_result(
    metadata: &SingleKeySnapshotMetadata,
    observation: &Observation,
) -> RestoreCommittedSnapshotResult {
    RestoreCommittedSnapshotResult {
        snapshot_key: SINGLE_KEY_SNAPSHOT_KEY.to_owned(),
        build_id: LIVE_COMMITTED_SNAPSHOT_BUILD_ID.to_owned(),
        state_schema_version: COMMITTED_SNAPSHOT_SCHEMA_VERSION,
        envelope_schema_version: SINGLE_KEY_SCHEMA_VERSION,
        committed_state_hash: observation.state_hash.clone(),
        sequence: observation.sequence,
        state_len: metadata.state_len(),
        compressed_len: metadata.compressed_len(),
        envelope_len: metadata.envelope_len(),
        state_sha256: metadata.state_sha256_hex().to_owned(),
        compressed_sha256: metadata.compressed_sha256_hex().to_owned(),
    }
}

pub(crate) fn op_120_export_committed_snapshot_live_typed(
    handle_id: u64,
    _request: super::EmptyTypedRequest,
) -> Result<(Observation, &'static str, CommittedSnapshotExportResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        let state_document = encode_committed_binary_document(&entry.committed, &observation)?;
        let encoded = encode_single_key_snapshot(LIVE_COMMITTED_SNAPSHOT_BUILD_ID, &state_document)
            .map_err(|error| snapshot_failure("single-key snapshot encoding", error))?;
        let result = export_result(
            encoded.envelope().to_vec(),
            encoded.metadata(),
            &observation,
        );
        Ok((observation, "COMMITTED_SNAPSHOT", result))
    })
}

pub(crate) fn op_121_restore_committed_snapshot_live_typed(
    _handle_id: u64,
    request: RestoreCommittedSnapshotRequest,
) -> Result<
    (
        u64,
        Observation,
        &'static str,
        RestoreCommittedSnapshotResult,
    ),
    LiveFailure,
> {
    let decoded = decode_committed_snapshot_envelope(&request.snapshot_envelope)?;
    let DecodedCommittedSnapshot {
        committed,
        observation: expected_observation,
        metadata,
    } = decoded;
    let (handle_id, observation) =
        create_restored_committed_handle(committed, expected_observation)?;
    let result = restore_result(&metadata, &observation);
    Ok((handle_id, observation, "RESTORED", result))
}

/// 导出完整已提交状态的单个 `sector_bourse.save` 不透明文本。
#[cfg(test)]
pub(crate) fn export_committed_snapshot(handle_id: u64) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let state_document = encode_committed_binary_document(&entry.committed, &observation)?;
            let encoded =
                encode_single_key_snapshot(LIVE_COMMITTED_SNAPSHOT_BUILD_ID, &state_document)
                    .map_err(|error| snapshot_failure("single-key snapshot encoding", error))?;
            let text = encoded
                .to_storage_string()
                .map_err(|error| snapshot_failure("single-key snapshot text", error))?;
            Ok((observation, text, encoded.metadata().clone()))
        }) {
            Ok((observation, text, metadata)) => {
                let result = json!({
                    "singleKeySnapshot": text,
                    "snapshotKey": SINGLE_KEY_SNAPSHOT_KEY,
                    "buildId": LIVE_COMMITTED_SNAPSHOT_BUILD_ID,
                    "stateSchemaVersion": COMMITTED_SNAPSHOT_SCHEMA_VERSION,
                    "envelopeSchemaVersion": SINGLE_KEY_SCHEMA_VERSION,
                    "committedStateHash": observation.state_hash.clone(),
                    "sequence": observation.sequence,
                    "stateLen": metadata.state_len(),
                    "compressedLen": metadata.compressed_len(),
                    "envelopeLen": metadata.envelope_len(),
                    "stateSha256": metadata.state_sha256_hex(),
                    "compressedSha256": metadata.compressed_sha256_hex(),
                });
                LiveHandleResponse::success(
                    "COMMITTED_SNAPSHOT",
                    handle_id,
                    observation,
                    Some(result),
                    None,
                )
            }
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 从 ABI120 导出的不透明文本原子恢复一个新的 committed handle。
#[cfg(test)]
pub(crate) fn restore_committed_snapshot(source: &str) -> String {
    guarded(None, || {
        let decoded = match decode_committed_snapshot(source) {
            Ok(value) => value,
            Err(failure) => return LiveHandleResponse::failure(None, failure),
        };
        let DecodedCommittedSnapshot {
            committed,
            observation: expected_observation,
            metadata,
        } = decoded;
        let (handle_id, observation) =
            match create_restored_committed_handle(committed, expected_observation) {
                Ok(value) => value,
                Err(failure) => return LiveHandleResponse::failure(None, failure),
            };
        let result = json!({
            "snapshotKey": SINGLE_KEY_SNAPSHOT_KEY,
            "buildId": LIVE_COMMITTED_SNAPSHOT_BUILD_ID,
            "stateSchemaVersion": COMMITTED_SNAPSHOT_SCHEMA_VERSION,
            "envelopeSchemaVersion": SINGLE_KEY_SCHEMA_VERSION,
            "committedStateHash": observation.state_hash.clone(),
            "sequence": observation.sequence,
            "stateLen": metadata.state_len(),
            "compressedLen": metadata.compressed_len(),
            "envelopeLen": metadata.envelope_len(),
            "stateSha256": metadata.state_sha256_hex(),
            "compressedSha256": metadata.compressed_sha256_hex(),
        });
        LiveHandleResponse::success("RESTORED", handle_id, observation, Some(result), None)
    })
}

// @sxb-wire-bindings-begin live_committed_snapshot.rs
#[path = "wire_generated/live_committed_snapshot.rs"]
mod _sxb_wire_generated_live_committed_snapshot;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_committed_snapshot::*;
// @sxb-wire-bindings-end live_committed_snapshot.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::Value;
    use sxb_corporate::{CompanyCatalogV1, CompanyDaySnapshotV1};
    use sxb_products::{
        encode_product_catalog_binary, CommodityKeyV1, CommodityListingPolicyV1,
        CommodityObservationV1, CommodityRegistryV1, ExchangeVenuePolicyV1, ProductCatalogV1,
    };
    use sxb_snapshot_vnext::{
        decode_single_key_snapshot_text, encode_single_key_snapshot_string, SINGLE_KEY_TEXT_PREFIX,
    };

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn live_failure(failure: LiveFailure) -> Box<dyn std::error::Error> {
        Box::new(std::io::Error::new(
            std::io::ErrorKind::Other,
            format!(
                "{}: {}",
                failure.code,
                failure.diagnostic.unwrap_or_default()
            ),
        ))
    }

    fn dispatch(
        handle_id: u64,
        operation: i32,
        request: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let encoded = dispatch_live_runtime_buffer_operation(handle_id, operation, request)
            .map_err(|status| format!("dispatch failed with status {status}"))?;
        response(&encoded)
    }

    fn handle_id(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn initialized_handle() -> Result<u64, Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        handle_id(&initialized)
    }

    fn export(handle_id: u64) -> Result<(Value, String), Box<dyn std::error::Error>> {
        let response = dispatch(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        let text = response["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?
            .to_owned();
        Ok((response, text))
    }

    fn storage_decode(text: &str) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
        let body = text
            .strip_prefix(SINGLE_KEY_TEXT_PREFIX)
            .ok_or("SXB1 prefix is missing")?;
        let bytes = body.as_bytes();
        if bytes.is_empty() || bytes.len() % 4 != 0 {
            return Err("invalid Base64 length".into());
        }
        let mut output = Vec::new();
        let groups = bytes.len() / 4;
        for (index, chunk) in bytes.chunks_exact(4).enumerate() {
            let is_last = index + 1 == groups;
            let first = base64_value(chunk[0])?;
            let second = base64_value(chunk[1])?;
            if chunk[2] == b'=' {
                if !is_last || chunk[3] != b'=' {
                    return Err("invalid padding".into());
                }
                output.push((first << 2) | (second >> 4));
                continue;
            }
            let third = base64_value(chunk[2])?;
            if chunk[3] == b'=' {
                if !is_last {
                    return Err("invalid padding".into());
                }
                output.push((first << 2) | (second >> 4));
                output.push((second << 4) | (third >> 2));
                continue;
            }
            let fourth = base64_value(chunk[3])?;
            output.push((first << 2) | (second >> 4));
            output.push((second << 4) | (third >> 2));
            output.push((third << 6) | fourth);
        }
        Ok(output)
    }

    fn storage_encode(bytes: &[u8]) -> String {
        const ALPHABET: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let mut output = String::from(SINGLE_KEY_TEXT_PREFIX);
        for chunk in bytes.chunks(3) {
            let first = chunk[0];
            let second = chunk.get(1).copied().unwrap_or(0);
            let third = chunk.get(2).copied().unwrap_or(0);
            output.push(char::from(ALPHABET[usize::from(first >> 2)]));
            output.push(char::from(
                ALPHABET[usize::from(((first & 0x03) << 4) | (second >> 4))],
            ));
            if chunk.len() >= 2 {
                output.push(char::from(
                    ALPHABET[usize::from(((second & 0x0f) << 2) | (third >> 6))],
                ));
            } else {
                output.push('=');
            }
            if chunk.len() == 3 {
                output.push(char::from(ALPHABET[usize::from(third & 0x3f)]));
            } else {
                output.push('=');
            }
        }
        output
    }

    fn base64_value(value: u8) -> Result<u8, Box<dyn std::error::Error>> {
        match value {
            b'A'..=b'Z' => Ok(value - b'A'),
            b'a'..=b'z' => Ok(value - b'a' + 26),
            b'0'..=b'9' => Ok(value - b'0' + 52),
            b'+' => Ok(62),
            b'/' => Ok(63),
            _ => Err("invalid Base64 character".into()),
        }
    }

    fn encode_document(
        document: &CommittedSnapshotBinaryDocument,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let bytes = encode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        Ok(encode_single_key_snapshot_string(
            LIVE_COMMITTED_SNAPSHOT_BUILD_ID,
            &bytes,
        )?)
    }

    #[derive(Serialize)]
    struct LegacyEmptyLifecycleBinaryDocument {
        schema_version: u32,
        canonical_encoding_version: u32,
        environment_generation: i64,
        states: Vec<()>,
        events: Vec<()>,
        batches: Vec<()>,
        state_hash: String,
    }

    #[derive(Serialize)]
    struct LegacyCompanyDayBinaryDocument {
        schema_version: u32,
        canonical_encoding_version: u32,
        lifecycle_snapshot: Vec<u8>,
        shutdown_baseline: Vec<u8>,
        last_lifecycle_game_day: Option<u64>,
        last_capture_sequence: Option<u64>,
        state_hash: String,
    }

    fn encode_legacy_empty_company_day(
    ) -> Result<(Vec<u8>, String, String), Box<dyn std::error::Error>> {
        use sxb_canonical::CanonicalWriter;

        let snapshot = CompanyDaySnapshotV1::empty()?;
        let mut lifecycle_writer = CanonicalWriter::new("COMPANY_LIFECYCLE_SNAPSHOT_V1")?;
        for value in [
            snapshot.lifecycle().environment_generation().to_string(),
            "0".to_owned(),
            "0".to_owned(),
            "0".to_owned(),
        ] {
            lifecycle_writer.text(&value)?;
        }
        let legacy_lifecycle_hash = lifecycle_writer.finish_hex();
        let legacy_lifecycle = encode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &LegacyEmptyLifecycleBinaryDocument {
                schema_version: 1,
                canonical_encoding_version: 1,
                environment_generation: snapshot.lifecycle().environment_generation(),
                states: Vec::new(),
                events: Vec::new(),
                batches: Vec::new(),
                state_hash: legacy_lifecycle_hash.clone(),
            },
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let mut day_writer = CanonicalWriter::new("SXB_COMPANY_DAY_SNAPSHOT_V1")?;
        for value in [
            "1",
            "1",
            legacy_lifecycle_hash.as_str(),
            snapshot.shutdown_baseline().state_hash(),
            "none",
            "none",
        ] {
            day_writer.text(value)?;
        }
        let legacy_day_hash = day_writer.finish_hex();
        let bytes = encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &LegacyCompanyDayBinaryDocument {
                schema_version: 1,
                canonical_encoding_version: 1,
                lifecycle_snapshot: legacy_lifecycle,
                shutdown_baseline: sxb_corporate::encode_industry_disruption_ledger_binary(
                    snapshot.shutdown_baseline(),
                )?,
                last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
                last_capture_sequence: snapshot.last_capture_sequence(),
                state_hash: legacy_day_hash.clone(),
            },
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        Ok((bytes, legacy_lifecycle_hash, legacy_day_hash))
    }

    fn encode_old_encoding_current_hash_empty_company_day(
    ) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
        let snapshot = CompanyDaySnapshotV1::empty()?;
        let lifecycle = encode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &LegacyEmptyLifecycleBinaryDocument {
                schema_version: 1,
                canonical_encoding_version: 1,
                environment_generation: snapshot.lifecycle().environment_generation(),
                states: Vec::new(),
                events: Vec::new(),
                batches: Vec::new(),
                state_hash: snapshot.lifecycle().state_hash().to_owned(),
            },
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        Ok(encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &LegacyCompanyDayBinaryDocument {
                schema_version: 1,
                canonical_encoding_version: 1,
                lifecycle_snapshot: lifecycle,
                shutdown_baseline: sxb_corporate::encode_industry_disruption_ledger_binary(
                    snapshot.shutdown_baseline(),
                )?,
                last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
                last_capture_sequence: snapshot.last_capture_sequence(),
                state_hash: snapshot.state_hash().to_owned(),
            },
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?)
    }

    #[test]
    fn legacy_company_day_snapshot_restores_after_hash_verification_and_rejects_tamper(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle = initialized_handle()?;
        let (_, text) = export(handle)?;
        let decoded = decode_single_key_snapshot_text(&text)?;
        let mut document: CommittedSnapshotBinaryDocument = decode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            decoded.state(),
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let (legacy_company_day, legacy_lifecycle_hash, legacy_day_hash) =
            encode_legacy_empty_company_day()?;
        let (_, lifecycle_candidates, day_candidates, requires_canonical_rewrite) =
            sxb_corporate::decode_company_day_snapshot_binary_with_state_hash_candidates(
                &legacy_company_day,
            )?;
        assert!(requires_canonical_rewrite);
        assert_eq!(
            lifecycle_candidates,
            vec![
                CompanyDaySnapshotV1::empty()?
                    .lifecycle()
                    .state_hash()
                    .to_owned(),
                legacy_lifecycle_hash
            ]
        );
        assert_eq!(
            day_candidates,
            vec![
                CompanyDaySnapshotV1::empty()?.state_hash().to_owned(),
                legacy_day_hash
            ]
        );
        let original_parts = CommittedStateBinaryRestoreParts {
            runtime_snapshot: &document.runtime_snapshot,
            market_state_snapshot: &document.market_state_snapshot,
            primary_instrument_id: document.primary_instrument_id.as_deref(),
            bootstrap_hash: document.bootstrap_hash.as_deref(),
            committed_state_hash: Some(document.observation.committed_state_hash.as_str()),
            product_catalog_snapshot: document.product_catalog_snapshot.as_deref(),
            product_quote_snapshot: document.product_quote_snapshot.as_deref(),
            fund_runtime_snapshot: document.fund_runtime_snapshot.as_deref(),
            dividend_runtime_snapshot: document.dividend_runtime_snapshot.as_deref(),
            company_day_snapshot: None,
            company_catalog_snapshot: None,
            termination_events_snapshot: document.termination_events_snapshot.as_deref(),
            termination_store_snapshot: document.termination_store_snapshot.as_deref(),
            campaign_start_configuration_snapshot: document
                .campaign_start_configuration_snapshot
                .as_deref(),
            public_events_snapshot: document.public_events_snapshot.as_deref(),
        };
        let mut committed = restore_committed_state_binary_parts(&original_parts)
            .map_err(live_failure)?
            .committed;
        let catalog_bytes = encode_company_catalog_binary(&CompanyCatalogV1::empty())?;
        let catalog = sxb_corporate::decode_company_catalog_binary(&catalog_bytes)?;
        let domain = sxb_corporate::CompanyDayDomainV1::restore(
            sxb_corporate::decode_company_day_snapshot_binary(&legacy_company_day)?,
            catalog,
        )?;
        committed.company_day =
            Some(super::super::share_company_day_domain(domain).map_err(live_failure)?);
        document.company_day_snapshot = Some(legacy_company_day);
        document.company_catalog_snapshot = Some(catalog_bytes);
        let runtime_state_hash = committed
            .runtime
            .capture_snapshot()?
            .state_hash()
            .to_owned();
        let current_state_hash = committed
            .state_hash_for_runtime_hash(runtime_state_hash.as_str())
            .map_err(live_failure)?;
        let (market_state, market_candidates) =
            sxb_application::decode_live_market_state_binary_with_state_hash_candidates(
                &document.market_state_snapshot,
            )?;
        assert_eq!(
            market_candidates,
            vec![market_state.state_hash().to_owned()]
        );
        let candidate_hashes = committed
            .state_hash_candidates_for_runtime_hash(
                runtime_state_hash.as_str(),
                &market_candidates,
                Some(&lifecycle_candidates),
            )
            .map_err(live_failure)?;
        let legacy_committed_state_hash = candidate_hashes
            .into_iter()
            .find(|candidate| candidate != &current_state_hash)
            .ok_or("legacy committed state hash candidate is missing")?;

        document.observation.committed_state_hash = legacy_committed_state_hash;
        let legacy_state_document = encode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let legacy_envelope = encode_single_key_snapshot_string(
            LIVE_COMMITTED_SNAPSHOT_BUILD_ID,
            &legacy_state_document,
        )?;
        let restored = decode_committed_snapshot(&legacy_envelope).map_err(live_failure)?;
        assert_eq!(restored.observation.state_hash, current_state_hash);
        assert_eq!(
            restored
                .committed
                .company_day
                .as_deref()
                .ok_or("restored company day is missing")?
                .domain
                .capture_snapshot()?,
            CompanyDaySnapshotV1::empty()?
        );

        let current_hash_company_day = encode_old_encoding_current_hash_empty_company_day()?;
        let (_, current_lifecycle_candidates, _, requires_rewrite) =
            sxb_corporate::decode_company_day_snapshot_binary_with_state_hash_candidates(
                &current_hash_company_day,
            )?;
        assert_eq!(
            current_lifecycle_candidates,
            vec![CompanyDaySnapshotV1::empty()?
                .lifecycle()
                .state_hash()
                .to_owned()]
        );
        assert!(requires_rewrite);
        document.observation.committed_state_hash = current_state_hash.clone();
        document.company_day_snapshot = Some(current_hash_company_day);
        let rewritten_state = encode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let rewritten_envelope =
            encode_single_key_snapshot_string(LIVE_COMMITTED_SNAPSHOT_BUILD_ID, &rewritten_state)?;
        let rewritten = decode_committed_snapshot(&rewritten_envelope).map_err(live_failure)?;
        assert_eq!(rewritten.observation.state_hash, current_state_hash);

        let mut tampered = document;
        tampered.observation.committed_state_hash = "0".repeat(64);
        let tampered_state = encode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            &tampered,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let tampered_envelope =
            encode_single_key_snapshot_string(LIVE_COMMITTED_SNAPSHOT_BUILD_ID, &tampered_state)?;
        assert!(decode_committed_snapshot(&tampered_envelope).is_err());
        assert_eq!(
            dispatch(handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn round_trip_is_deterministic_and_preserves_observation_sequence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle = initialized_handle()?;
        let advanced = response(&super::super::advance_market_request(
            handle,
            0,
            "single-key-basic-advance",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "{advanced}");
        assert_eq!(advanced["sequence"], 1);

        let before = response(&super::super::snapshot(handle))?;
        let (first, text) = export(handle)?;
        assert_eq!(first["status"], "COMMITTED_SNAPSHOT", "{first}");
        assert_eq!(first["sequence"], 1);
        assert_eq!(first["stateHash"], before["stateHash"]);
        assert_eq!(first["result"]["snapshotKey"], SINGLE_KEY_SNAPSHOT_KEY);
        assert_eq!(first["result"]["buildId"], LIVE_COMMITTED_SNAPSHOT_BUILD_ID);
        assert_eq!(first["result"]["sequence"], 1);
        assert_eq!(first["result"]["committedStateHash"], before["stateHash"]);
        assert!(first["result"]["stateLen"]
            .as_u64()
            .is_some_and(|len| len > 0));
        assert!(text.starts_with(SINGLE_KEY_TEXT_PREFIX));
        let decoded = decode_single_key_snapshot_text(&text)?;
        assert_eq!(
            decoded.metadata().core_build_id(),
            LIVE_COMMITTED_SNAPSHOT_BUILD_ID
        );
        assert_eq!(
            decoded.metadata().state_len(),
            first["result"]["stateLen"].as_u64().unwrap_or(0)
        );

        let (second, repeated) = export(handle)?;
        assert_eq!(second["result"]["singleKeySnapshot"], text);
        assert_eq!(repeated, text);

        let restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            &text,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], 1);
        assert_eq!(restored["generation"], first["generation"]);
        assert_eq!(restored["dayId"], first["dayId"]);
        assert_eq!(restored["tick"], first["tick"]);
        assert_eq!(restored["ledgerTick"], first["ledgerTick"]);
        assert_eq!(restored["stateHash"], first["stateHash"]);
        let restored_handle = handle_id(&restored)?;
        let after = response(&super::super::snapshot(restored_handle))?;
        assert_eq!(after["result"], before["result"]);
        assert_eq!(after["sequence"], 1);
        let (_, restored_text) = export(restored_handle)?;
        assert_eq!(restored_text, text);
        assert_eq!(
            dispatch(handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        assert_eq!(
            dispatch(restored_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn new_and_legacy_restore_paths_cannot_impersonate_each_other(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle = initialized_handle()?;
        let before = response(&super::super::snapshot(handle))?;
        let (_, single_key) = export(handle)?;
        let old_request = super::super::committed_restore_request_from_snapshot(&before)?;

        let new_with_old = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            &old_request,
        )?;
        assert_eq!(new_with_old["status"], "ERROR", "{new_with_old}");
        assert!(new_with_old["handleId"].is_null());

        let new_with_runtime_json = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            before["snapshotJson"]
                .as_str()
                .ok_or("snapshotJson is missing")?,
        )?;
        assert_eq!(
            new_with_runtime_json["status"], "ERROR",
            "{new_with_runtime_json}"
        );
        assert!(new_with_runtime_json["handleId"].is_null());

        let old_with_new = dispatch(0, crate::LIVE_BUFFER_OPERATION_RESTORE, &single_key)?;
        assert_eq!(old_with_new["status"], "ERROR", "{old_with_new}");
        assert!(old_with_new["handleId"].is_null());
        assert_eq!(response(&super::super::snapshot(handle))?, before);
        assert_eq!(
            dispatch(handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn committed_snapshot_preserves_history_longer_than_one_read_page(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let request = json!({
            "schemaVersion": 1,
            "runtimeId": "runtime-live-test",
            "generation": "0000000001",
            "dayId": 1001,
            "tick": 0,
            "ticksPerDay": 4096,
            "maxActiveOrders": 16,
            "primaryInstrumentId": "equity:history",
            "reservationPolicy": {
                "policyId": "cash-standard",
                "priceBufferBps": 0,
                "impactBufferBps": 0,
                "feeRateBps": 0,
                "minimumFeeMinorUnits": 0
            },
            "impactPolicy": {
                "pressureRetentionPpm": 1000000,
                "pressurePerTurnoverBps": 20,
                "playerPressureCapBps": 100,
                "regimePressureTargetBps": 0,
                "mathAlgorithmVersion": "market-math-liquidity-v2"
            },
            "marketConfiguration": {
                "multiInstrumentEnabled": false,
                "maximumInstrumentCount": 1,
                "synchronizedClockRequired": true,
                "dynamicInstrumentRegistrationEnabled": false
            },
            "markets": [{
                "instrumentId": "equity:history",
                "instrumentKind": "STOCK",
                "code": "HIS",
                "lotSizeUnits": 1,
                "tickSizeRaw": 1,
                "marginPolicyId": "margin-default-v1",
                "liquidityPolicyId": "liquidity-default-v1",
                "displayNameKey": "sxb.company.equity.history",
                "status": "ACTIVE",
                "terminationPolicyId": null,
                "referencePriceRaw": 100000,
                "volatilityState": "NORMAL",
                "eventTags": [],
                "instrumentAvailability": "TRADABLE",
                "sharesOutstandingUnits": 100000,
                "liquidityPolicy": {
                    "dailyLiquidityRatePpm": 10000,
                    "totalSpreadRatePpm": 20000,
                    "maximumDailyVolumeUnits": 8192
                },
                "playerParticipationPpm": 1000000,
                "tickAllocation": {
                    "policyVersion": 1,
                    "seed": 42,
                    "tickShareFactorPpm": 1000000
                }
            }],
            "accounts": [{
                "accountId": "acct-alpha",
                "cashMinorUnits": 20000000,
                "positions": []
            }]
        });
        let bootstrapped = response(&super::super::bootstrap_host_runtime(&request.to_string()))?;
        let handle = bootstrapped["handleId"]
            .as_u64()
            .ok_or_else(|| format!("long-history bootstrap failed: {bootstrapped}"))?;
        super::super::seed_long_price_history_for_test(handle)?;
        let snapshot_request = json!({
            "schemaVersion": 1,
            "accountId": "acct-alpha",
            "riskPolicyId": "stock-risk-retail-2x-v1",
            "expectedGeneration": "0000000001",
            "expectedSequence": 1
        });
        let before_projection = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
            &snapshot_request.to_string(),
        )?;
        assert_eq!(
            before_projection["status"], "HOST_RUNTIME_SNAPSHOT",
            "{before_projection}"
        );
        let before_result = before_projection["result"].clone();
        assert_eq!(
            before_result["recentCleanMarks"]["equity:history"]
                .as_array()
                .map(Vec::len),
            Some(120)
        );
        assert!(before_result["previousCleanMarks"]["equity:history"]
            .as_i64()
            .is_some());
        let (_, text) = export(handle)?;
        assert_eq!(
            dispatch(handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        let restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            &text,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        let restored_handle = handle_id(&restored)?;
        let after_projection = dispatch(
            restored_handle,
            crate::LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
            &snapshot_request.to_string(),
        )?;
        assert_eq!(
            after_projection["status"], "HOST_RUNTIME_SNAPSHOT",
            "{after_projection}"
        );
        assert_eq!(
            before_projection["stateHash"],
            after_projection["stateHash"]
        );
        assert_eq!(before_result, after_projection["result"]);
        let latest = dispatch(
            restored_handle,
            crate::LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": "0000000001",
                "expectedSequence": 1,
                "instrumentId": "equity:history",
                "maximumSamples": 5000
            })
            .to_string(),
        )?;
        assert_eq!(latest["status"], "HOST_RUNTIME_PRICE_HISTORY", "{latest}");
        let samples = latest["result"]["samples"]
            .as_array()
            .ok_or("restored price history samples are missing")?;
        assert_eq!(samples.len(), 5000);
        assert_eq!(samples[0]["dayId"], 1);
        assert_eq!(samples[0]["tick"], 1);
        assert_eq!(
            samples[4_999]["dayId"], 1001,
            "restored page must retain the current market-day tail"
        );
        let mut distinct_days = std::collections::BTreeSet::new();
        for sample in samples {
            distinct_days.insert(sample["dayId"].as_u64().ok_or("sample dayId is missing")?);
        }
        assert!(distinct_days.len() >= 1_000);

        let older = dispatch(
            restored_handle,
            crate::LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": "0000000001",
                "expectedSequence": 1,
                "instrumentId": "equity:history",
                "maximumSamples": 5000,
                "beforeDayId": 1,
                "beforeTick": 1
            })
            .to_string(),
        )?;
        let older_samples = older["result"]["samples"]
            .as_array()
            .ok_or("older restored price history samples are missing")?;
        assert_eq!(older_samples.len(), 6);
        assert_eq!(older_samples[0]["dayId"], 0);
        assert_eq!(older_samples[0]["tick"], 0);
        assert_eq!(older_samples[5]["dayId"], 1);
        assert_eq!(older_samples[5]["tick"], 0);
        let (_, restored_text) = export(restored_handle)?;
        assert_eq!(restored_text, text);
        assert_eq!(
            dispatch(restored_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn corrupted_envelopes_and_commit_drift_fail_without_creating_a_handle(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle = initialized_handle()?;
        let before = response(&super::super::snapshot(handle))?;
        let (_, valid_text) = export(handle)?;
        let decoded = decode_single_key_snapshot_text(&valid_text)?;
        let state_bytes = decoded.state().to_vec();
        let document: CommittedSnapshotBinaryDocument = decode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            decoded.state(),
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let valid_envelope = storage_decode(&valid_text)?;

        let mut candidates = Vec::new();
        candidates.push((
            "truncated text",
            valid_text
                .get(..valid_text.len().saturating_sub(4))
                .ok_or("truncate bound is invalid")?
                .to_owned(),
        ));
        candidates.push(("trailing text", format!("{valid_text}\n")));
        candidates.push((
            "bad Base64",
            format!("{}*", &valid_text[..valid_text.len() - 1]),
        ));

        let mut truncated_envelope = valid_envelope.clone();
        truncated_envelope.truncate(truncated_envelope.len().saturating_sub(8));
        candidates.push(("truncated envelope", storage_encode(&truncated_envelope)));
        let mut trailing_envelope = valid_envelope.clone();
        trailing_envelope.push(0);
        candidates.push(("trailing envelope", storage_encode(&trailing_envelope)));

        let mut bad_hash = valid_envelope.clone();
        let last = bad_hash.len().checked_sub(1).ok_or("envelope is empty")?;
        bad_hash[last] ^= 0xff;
        candidates.push(("bad envelope hash", storage_encode(&bad_hash)));

        let mut unknown_schema = valid_envelope.clone();
        let version_start = 8_usize;
        let version_end = 12_usize;
        unknown_schema
            .get_mut(version_start..version_end)
            .ok_or("schema header is missing")?
            .copy_from_slice(&2_u32.to_be_bytes());
        candidates.push(("unknown envelope schema", storage_encode(&unknown_schema)));

        candidates.push((
            "bad core buildId",
            encode_single_key_snapshot_string("unknown-build-id", &state_bytes)?,
        ));

        let mut inner_schema = document.clone();
        inner_schema.schema_version = COMMITTED_SNAPSHOT_SCHEMA_VERSION + 1;
        candidates.push(("unknown state schema", encode_document(&inner_schema)?));

        let mut bad_state_hash = document.clone();
        bad_state_hash.observation.committed_state_hash = "0".repeat(64);
        candidates.push((
            "bad committed state hash",
            encode_document(&bad_state_hash)?,
        ));

        let mut conflicting_observation = document.clone();
        conflicting_observation.observation.local_tick =
            if conflicting_observation.observation.local_tick == u32::MAX {
                0
            } else {
                conflicting_observation.observation.local_tick + 1
            };
        candidates.push((
            "conflicting observation",
            encode_document(&conflicting_observation)?,
        ));

        let mut primary_drift = document.clone();
        primary_drift.primary_instrument_id = Some("equity:missing".to_owned());
        candidates.push(("primary instrument drift", encode_document(&primary_drift)?));

        let mut tampered_state = decoded.state().to_vec();
        let last = tampered_state.last_mut().ok_or("state document is empty")?;
        *last ^= 0xff;
        candidates.push((
            "tampered state document",
            encode_single_key_snapshot_string(LIVE_COMMITTED_SNAPSHOT_BUILD_ID, &tampered_state)?,
        ));

        for (label, candidate) in candidates {
            assert!(
                decode_committed_snapshot(&candidate).is_err(),
                "{label}: invalid snapshot decoded"
            );
            let failed = dispatch(
                0,
                crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
                &candidate,
            )?;
            assert_eq!(failed["status"], "ERROR", "{label}: {failed}");
            assert!(failed["handleId"].is_null(), "{label}: {failed}");
            assert_eq!(
                response(&super::super::snapshot(handle))?,
                before,
                "{label}"
            );
        }
        assert_eq!(
            dispatch(handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn state_over_four_megabytes_round_trips_without_business_total_limit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle = initialized_handle()?;
        let policy = CommodityListingPolicyV1::current_default()?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let mut registry = CommodityRegistryV1::new(policy, venue);
        for index in 0..48_000_u32 {
            registry.observe(CommodityObservationV1::new(
                CommodityKeyV1::new("vanilla".to_owned(), format!("item-{index:05}"))?,
                0,
                30,
                30,
                20,
                1,
                1,
                100,
                true,
                true,
                false,
                false,
                false,
                false,
            )?)?;
        }
        let catalog = ProductCatalogV1::new(registry, Vec::new())?;
        let catalog_snapshot = encode_product_catalog_binary(&catalog)?;
        let installed = dispatch(
            handle,
            crate::LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 0,
                "catalogSnapshot": catalog_snapshot
            })
            .to_string(),
        )?;
        assert_eq!(
            installed["status"], "PRODUCT_CATALOG_INSTALLED",
            "{}",
            installed["diagnosticCode"]
        );

        let before = response(&super::super::snapshot(handle))?;
        let (first, text) = export(handle)?;
        let state_len = first["result"]["stateLen"]
            .as_u64()
            .ok_or("stateLen is missing")?;
        assert!(
            state_len > 4_194_304,
            "stateLen should exceed the old 4 MiB boundary, got {state_len}"
        );
        let (_, repeated) = export(handle)?;
        assert_eq!(repeated, text);

        let restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            &text,
        )?;
        assert_eq!(restored["status"], "RESTORED");
        let restored_handle = handle_id(&restored)?;
        let after = response(&super::super::snapshot(restored_handle))?;
        assert_eq!(after["result"], before["result"]);
        let (_, restored_text) = export(restored_handle)?;
        assert_eq!(restored_text, text);
        assert_eq!(
            dispatch(handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        assert_eq!(
            dispatch(restored_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?["status"],
            "CLOSED"
        );
        Ok(())
    }
}
