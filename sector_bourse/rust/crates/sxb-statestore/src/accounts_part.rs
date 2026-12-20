//! 严格规范的 ACCOUNTS generation part 载荷。
//!
//! 载荷绑定运行时和 generation 身份、有序组件身份、组合哈希、现金预占策略、持仓、订单及账本
//! 快照。构造与解码必须复核全部子 owner 哈希，并保持冻结字段顺序和 state hash。
//!
//! 本模块不写物理 StateStore、不访问游戏或 JNI，也不选择活动根。物理保存和崩溃恢复由外层
//! generation 发布协议负责。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use crate::{error, AccountsPartStateV1, StateStoreError, StateStoreErrorCode};
use serde::Deserialize;
use serde_json::value::RawValue;
use sxb_ledger::LedgerSnapshot;
use sxb_orders::{OrderReservationPolicyV1, RuntimeCashOrderSnapshotV1};
use sxb_positions::{
    decode_position_snapshot, encode_position_snapshot, RuntimePositionSnapshotV1,
};
use sxb_types::{GenerationId, Money, RateBps};

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;

/// 不可变完整 ACCOUNTS generation-domain 载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountsPartV1 {
    runtime_id: String,
    generation_id: GenerationId,
    component_ids: Vec<String>,
    composition_hash: String,
    reservation_policy: OrderReservationPolicyV1,
    positions: RuntimePositionSnapshotV1,
    orders: RuntimeCashOrderSnapshotV1,
    ledger: LedgerSnapshot,
    state_hash: String,
}

impl AccountsPartV1 {
    /// 创建一个完整地已校验 ACCOUNTS 载荷。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        runtime_id: String,
        generation_id: GenerationId,
        component_ids: Vec<String>,
        composition_hash: String,
        reservation_policy: OrderReservationPolicyV1,
        positions: RuntimePositionSnapshotV1,
        orders: RuntimeCashOrderSnapshotV1,
        ledger: LedgerSnapshot,
    ) -> Result<Self, StateStoreError> {
        validate_orders_generation(generation_id, &orders)?;
        let state = AccountsPartStateV1::new(
            runtime_id.clone(),
            generation_id,
            component_ids.clone(),
            composition_hash.clone(),
            reservation_policy.policy_hash().to_owned(),
            positions.state_hash().to_owned(),
            orders.state_hash().to_owned(),
            ledger.state_hash().to_owned(),
        )?;
        Ok(Self {
            runtime_id,
            generation_id,
            component_ids,
            composition_hash,
            reservation_policy,
            positions,
            orders,
            ledger,
            state_hash: state.state_hash().to_owned(),
        })
    }

    /// 返回运行时身份。
    #[must_use]
    pub fn runtime_id(&self) -> &str {
        &self.runtime_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回组件身份在 declaration 订单。
    #[must_use]
    pub fn component_ids(&self) -> &[String] {
        &self.component_ids
    }

    /// 返回组合哈希。
    #[must_use]
    pub fn composition_hash(&self) -> &str {
        &self.composition_hash
    }

    /// 返回预占策略。
    #[must_use]
    pub const fn reservation_policy(&self) -> &OrderReservationPolicyV1 {
        &self.reservation_policy
    }

    /// 返回持仓快照。
    #[must_use]
    pub const fn positions(&self) -> &RuntimePositionSnapshotV1 {
        &self.positions
    }

    /// 返回订单快照。
    #[must_use]
    pub const fn orders(&self) -> &RuntimeCashOrderSnapshotV1 {
        &self.orders
    }

    /// 返回账本快照。
    #[must_use]
    pub const fn ledger(&self) -> &LedgerSnapshot {
        &self.ledger
    }

    /// 返回 ACCOUNTS 载荷状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回规范物理键用于此 载荷。
    #[must_use]
    pub fn part_key(&self) -> String {
        format!("sector_bourse.gen.{}.accounts", self.generation_id)
    }
}

fn validate_orders_generation(
    generation_id: GenerationId,
    orders: &RuntimeCashOrderSnapshotV1,
) -> Result<(), StateStoreError> {
    let order_mismatch = orders
        .orders()
        .iter()
        .any(|order| order.generation_id() != generation_id)
        || orders
            .reservations()
            .iter()
            .any(|reservation| reservation.generation_id() != generation_id)
        || orders
            .submissions()
            .iter()
            .any(|evidence| evidence.command().generation_id() != generation_id)
        || orders.fills().iter().any(|evidence| {
            let command = evidence.command();
            command.generation_id() != generation_id
                || command.proposal().generation_id() != generation_id
                || evidence
                    .tick_command()
                    .is_some_and(|tick| tick.generation_id() != generation_id)
        });
    if order_mismatch {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "ACCOUNTS orders snapshot generation differs from the part generation",
        ));
    }
    Ok(())
}

/// 编码一个完整 ACCOUNTS 载荷为精确规范 JSON。
pub fn encode_accounts_part(part: &AccountsPartV1) -> Result<String, StateStoreError> {
    let positions = encode_position_snapshot(&part.positions)
        .map_err(|failure| child_error("positions", failure))?;
    let orders = sxb_orders::encode_order_snapshot(&part.orders)
        .map_err(|failure| child_error("orders", failure))?;
    let ledger = sxb_ledger::encode_snapshot(&part.ledger)
        .map_err(|failure| child_error("ledger", failure))?;
    let mut result = String::with_capacity(8192);
    result
        .push_str("{\"schema_version\":1,\"canonical_encoding_version\":1,\"runtime_identity\":{");
    result.push_str("\"runtime_id\":");
    append_string(&mut result, part.runtime_id())?;
    result.push_str(",\"generation_id\":");
    append_string(&mut result, &part.generation_id.to_string())?;
    result.push_str(",\"component_ids\":[");
    for (index, component) in part.component_ids().iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append_string(&mut result, component)?;
    }
    result.push_str("],\"composition_hash\":");
    append_string(&mut result, part.composition_hash())?;
    result.push_str("},\"reservation_policy\":{");
    result.push_str("\"policy_id\":");
    append_string(&mut result, part.reservation_policy.policy_id())?;
    result.push_str(",\"price_buffer_bps\":");
    result.push_str(
        &part
            .reservation_policy
            .price_buffer_bps()
            .minor_units()
            .to_string(),
    );
    result.push_str(",\"impact_buffer_bps\":");
    result.push_str(
        &part
            .reservation_policy
            .impact_buffer_bps()
            .minor_units()
            .to_string(),
    );
    result.push_str(",\"fee_rate_bps\":");
    result.push_str(
        &part
            .reservation_policy
            .fee_rate_bps()
            .minor_units()
            .to_string(),
    );
    result.push_str(",\"minimum_fee_minor_units\":");
    result.push_str(
        &part
            .reservation_policy
            .minimum_fee()
            .minor_units()
            .to_string(),
    );
    result.push_str(",\"policy_hash\":");
    append_string(&mut result, part.reservation_policy.policy_hash())?;
    result.push_str("},\"positions\":");
    result.push_str(&positions);
    result.push_str(",\"orders\":");
    result.push_str(&orders);
    result.push_str(",\"ledger\":");
    result.push_str(&ledger);
    result.push_str(",\"state_hash\":");
    append_string(&mut result, part.state_hash())?;
    result.push('}');
    Ok(result)
}

/// 解码且验证一个精确规范 ACCOUNTS 载荷。
pub fn decode_accounts_part(source: &str) -> Result<AccountsPartV1, StateStoreError> {
    let document: AccountsDocument = serde_json::from_str(source)
        .map_err(|failure| error(StateStoreErrorCode::InvalidJson, failure.to_string()))?;
    if document.schema_version != SCHEMA_VERSION
        || document.canonical_encoding_version != CANONICAL_ENCODING_VERSION
    {
        return Err(error(
            StateStoreErrorCode::InvalidField,
            "ACCOUNTS schema version mismatch",
        ));
    }
    let generation_id = GenerationId::parse(&document.runtime_identity.generation_id)
        .map_err(|failure| error(StateStoreErrorCode::InvalidIdentity, failure.to_string()))?;
    let policy = OrderReservationPolicyV1::new(
        document.reservation_policy.policy_id.clone(),
        RateBps::from_minor_units(document.reservation_policy.price_buffer_bps)
            .map_err(|failure| error(StateStoreErrorCode::InvalidField, failure.to_string()))?,
        RateBps::from_minor_units(document.reservation_policy.impact_buffer_bps)
            .map_err(|failure| error(StateStoreErrorCode::InvalidField, failure.to_string()))?,
        RateBps::from_minor_units(document.reservation_policy.fee_rate_bps)
            .map_err(|failure| error(StateStoreErrorCode::InvalidField, failure.to_string()))?,
        Money::from_minor_units(document.reservation_policy.minimum_fee_minor_units),
    )
    .map_err(|failure| child_error("reservation_policy", failure))?;
    if policy.policy_hash() != document.reservation_policy.policy_hash {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            "reservation policy hash mismatch",
        ));
    }
    let positions = decode_position_snapshot(document.positions.get())
        .map_err(|failure| child_error("positions", failure))?;
    let orders = sxb_orders::decode_order_snapshot(document.orders.get())
        .map_err(|failure| child_error("orders", failure))?;
    let ledger = sxb_ledger::decode_snapshot(document.ledger.get())
        .map_err(|failure| child_error("ledger", failure))?;
    let part = AccountsPartV1::new(
        document.runtime_identity.runtime_id,
        generation_id,
        document.runtime_identity.component_ids,
        document.runtime_identity.composition_hash,
        policy,
        positions,
        orders,
        ledger,
    )?;
    if part.state_hash() != document.state_hash || encode_accounts_part(&part)? != source {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            "ACCOUNTS state hash or canonical JSON mismatch",
        ));
    }
    Ok(part)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct AccountsDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    runtime_identity: RuntimeIdentityDocument,
    reservation_policy: ReservationPolicyDocument,
    positions: Box<RawValue>,
    orders: Box<RawValue>,
    ledger: Box<RawValue>,
    state_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RuntimeIdentityDocument {
    runtime_id: String,
    generation_id: String,
    component_ids: Vec<String>,
    composition_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ReservationPolicyDocument {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee_minor_units: i64,
    policy_hash: String,
}

fn append_string(target: &mut String, value: &str) -> Result<(), StateStoreError> {
    let encoded = serde_json::to_string(value)
        .map_err(|failure| error(StateStoreErrorCode::InvalidJson, failure.to_string()))?;
    target.push_str(&encoded);
    Ok(())
}

fn child_error(label: &str, failure: impl std::fmt::Display) -> StateStoreError {
    error(
        StateStoreErrorCode::InvalidField,
        format!("{label} codec failed: {failure}"),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_orders::OrderReservationPolicyV1;
    use sxb_types::{GenerationId, Money, RateBps};

    const FIXTURE: &str = include_str!("../../../fixtures/statestore/accounts-part-v1.properties");
    const POSITIONS: &str = include_str!("../../../fixtures/position/position-v1.json");
    const ORDERS: &str =
        include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
    const LEDGER: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    #[test]
    fn accounts_payload_round_trips_and_matches_java_envelope_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let positions = decode_position_snapshot(POSITIONS.trim_end_matches(['\r', '\n']))?;
        let orders = sxb_orders::decode_order_snapshot(ORDERS.trim_end_matches(['\r', '\n']))?;
        let ledger = sxb_ledger::decode_snapshot(LEDGER.trim_end_matches(['\r', '\n']))?;
        let policy = OrderReservationPolicyV1::new(
            "cash-reservation-v1".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            Money::zero(),
        )?;
        let part = AccountsPartV1::new(
            "runtime-test".to_owned(),
            GenerationId::parse("0000000001")?,
            vec![
                "org.sectorbourse.ledger".to_owned(),
                "org.sectorbourse.orders".to_owned(),
                "org.sectorbourse.positions".to_owned(),
            ],
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".to_owned(),
            policy,
            positions,
            orders,
            ledger,
        )?;
        assert_eq!(part.state_hash(), value("stateHash")?);
        let encoded = encode_accounts_part(&part)?;
        assert_eq!(decode_accounts_part(&encoded)?, part);
        assert_eq!(part.part_key(), "sector_bourse.gen.0000000001.accounts");
        Ok(())
    }
}
