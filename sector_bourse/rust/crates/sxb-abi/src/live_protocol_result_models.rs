//! 表描述符结果到生成 FlatBuffers 表之间的离线映射模型。
//!
//! 这些模型不定义第二份 wire schema；`generate_wire_bindings.py` 只按既有
//! `sxb_protocol.fbs` 的具名表字段生成静态编码，不在运行时解释字符串键。

use crate::live_runtime_handle::{OrderEventView, OrderView, ReservationView};
use crate::live_runtime_ledger_wire::LedgerTransactionWireV1;
use serde::Serialize;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct MarginLongPreviewModel {
    pub(crate) leverage_half_units: i64,
    pub(crate) estimated_initial_margin_minor_units: i64,
    pub(crate) estimated_maintenance_margin_minor_units: i64,
    pub(crate) max_buy_quantity_units: i64,
    pub(crate) estimated_liquidation_price_raw: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct OrderPreviewResultModel {
    pub(crate) order_id: String,
    pub(crate) account_id: String,
    pub(crate) instrument_id: String,
    pub(crate) side: String,
    pub(crate) order_type: String,
    pub(crate) requested_quantity_units: i64,
    pub(crate) limit_price_raw: Option<i64>,
    pub(crate) reference_price_raw: i64,
    pub(crate) expected_fill_price_raw: i64,
    pub(crate) estimated_notional_minor_units: i64,
    pub(crate) estimated_fee_minor_units: i64,
    pub(crate) reserved_cash_minor_units: i64,
    pub(crate) limit_satisfied: bool,
    pub(crate) bid_price_raw: i64,
    pub(crate) ask_price_raw: i64,
    pub(crate) estimated_impact_bps_minor_units: i64,
    pub(crate) worst_fill_price_raw: i64,
    pub(crate) margin_long: Option<MarginLongPreviewModel>,
    pub(crate) reservation: Option<ReservationView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct OrderCommandResultModel {
    pub(crate) order_status: String,
    pub(crate) reason_code: Option<String>,
    pub(crate) order: Option<OrderView>,
    pub(crate) reservation: Option<ReservationView>,
    pub(crate) events: Vec<OrderEventView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct TerminationSettlementResultModel {
    pub(crate) audit_batch_identity_hash: String,
    pub(crate) transaction_id: String,
    pub(crate) ledger_transaction: Option<LedgerTransactionWireV1>,
    pub(crate) replayed: bool,
    pub(crate) settled_quantity_units: i64,
    pub(crate) reference_price_raw: i64,
    pub(crate) gross_notional_minor_units: i64,
    pub(crate) explicit_haircut_minor_units: i64,
    pub(crate) gross_cashflow_minor_units: i64,
    pub(crate) carrying_amount_minor_units: i64,
    pub(crate) termination_fee_minor_units: i64,
    pub(crate) net_cashflow_minor_units: i64,
    pub(crate) cash_increase_minor_units: i64,
    pub(crate) cash_decrease_minor_units: i64,
    pub(crate) debt_increase_minor_units: i64,
    pub(crate) realized_pnl_minor_units: i64,
    pub(crate) before_position_version: Option<i64>,
    pub(crate) before_position_hash: Option<String>,
    pub(crate) after_position_version: Option<i64>,
    pub(crate) after_position_hash: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct MarginCapacityEntryModel {
    pub(crate) reservation_id: String,
    pub(crate) order_id: String,
    pub(crate) instrument_id: String,
    pub(crate) amount_minor_units: i64,
    pub(crate) account_ledger_version: i64,
    pub(crate) created_tick: i64,
    pub(crate) status: String,
    pub(crate) consumed_amount_minor_units: i64,
    pub(crate) released_amount_minor_units: i64,
    pub(crate) settlement_tick: Option<i64>,
    pub(crate) version: i64,
    pub(crate) reserve_command_id: String,
    pub(crate) settle_command_id: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct MarginCapacityMutationResultModel {
    pub(crate) account_id: String,
    pub(crate) status: String,
    pub(crate) entry: Option<MarginCapacityEntryModel>,
    pub(crate) total_held_minor_units: i64,
    pub(crate) journal_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProductCatalogMutationResultModel {
    pub(crate) changed: bool,
    pub(crate) catalog_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityKeyViewModel {
    pub(crate) source_mod_id: String,
    pub(crate) commodity_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityContractViewModel {
    pub(crate) commodity_key: CommodityKeyViewModel,
    pub(crate) series_id: String,
    pub(crate) contract_instrument_id: String,
    pub(crate) last_trade_game_day: i64,
    pub(crate) expiry_game_day: i64,
    pub(crate) multiplier_units: i64,
    pub(crate) margin_policy_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CurrentCommodityContractsResultModel {
    pub(crate) catalog_state_hash: String,
    pub(crate) contracts: Vec<CommodityContractViewModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityQuoteViewModel {
    pub(crate) commodity_key: CommodityKeyViewModel,
    pub(crate) game_day: u64,
    pub(crate) tick: u64,
    pub(crate) bid_raw: Option<i64>,
    pub(crate) ask_raw: Option<i64>,
    pub(crate) mid_raw: i64,
    pub(crate) supply_units: i64,
    pub(crate) demand_units: i64,
    pub(crate) market_count: u64,
    pub(crate) source_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProductQuoteMutationResultModel {
    pub(crate) changed_count: u64,
    pub(crate) matched_count: u64,
    pub(crate) quotes: Vec<CommodityQuoteViewModel>,
    pub(crate) quote_state_hash: String,
    pub(crate) changed: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct QuoteDailyBarViewModel {
    pub(crate) game_day: u64,
    pub(crate) open_raw: i64,
    pub(crate) high_raw: i64,
    pub(crate) low_raw: i64,
    pub(crate) close_raw: i64,
    pub(crate) first_tick: u64,
    pub(crate) last_tick: u64,
    pub(crate) observation_count: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct QuoteHistorySeriesModel {
    pub(crate) instrument_id: String,
    pub(crate) bars: Vec<QuoteDailyBarViewModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProductQuoteReadResultModel {
    pub(crate) quote_state_hash: String,
    pub(crate) quotes: Vec<CommodityQuoteViewModel>,
    pub(crate) history: Vec<QuoteHistorySeriesModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProductIndexLevelViewModel {
    pub(crate) index_id: String,
    pub(crate) kind: String,
    pub(crate) definition_hash: String,
    pub(crate) status: String,
    pub(crate) level_raw: Option<i64>,
    pub(crate) missing_component_ids: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProductIndexLevelsResultModel {
    pub(crate) catalog_state_hash: String,
    pub(crate) game_day: u64,
    pub(crate) indices: Vec<ProductIndexLevelViewModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct DayConsumedEntryModel {
    pub(crate) instrument_id: String,
    pub(crate) consumed_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct DayConsumedResultModel {
    pub(crate) day_consumed: Vec<DayConsumedEntryModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct TransactionStatusResultModel {
    pub(crate) account_id: String,
    pub(crate) transaction_id: String,
    pub(crate) committed: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityCashContractViewModel {
    pub(crate) contract_instrument_id: String,
    pub(crate) commodity: CommodityKeyViewModel,
    pub(crate) last_trade_game_day: u64,
    pub(crate) expiry_game_day: u64,
    pub(crate) multiplier_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityTradePreviewResultModel {
    pub(crate) schema_version: u32,
    pub(crate) kind: String,
    pub(crate) account_id: String,
    pub(crate) contract: CommodityCashContractViewModel,
    pub(crate) side: String,
    pub(crate) quantity_units: i64,
    pub(crate) price_raw: i64,
    pub(crate) notional_minor_units: i64,
    pub(crate) fee_minor_units: i64,
    pub(crate) margin_delta_minor_units: i64,
    pub(crate) realized_pnl_minor_units: i64,
    pub(crate) cash_delta_minor_units: i64,
    pub(crate) available_cash_minor_units: i64,
    pub(crate) required_cash_minor_units: i64,
    pub(crate) sufficient_cash: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityTradeResultModel {
    pub(crate) schema_version: u32,
    pub(crate) status: String,
    pub(crate) kind: String,
    pub(crate) account_id: String,
    pub(crate) contract: CommodityCashContractViewModel,
    pub(crate) side: String,
    pub(crate) quantity_units: i64,
    pub(crate) price_raw: i64,
    pub(crate) notional_minor_units: i64,
    pub(crate) fee_minor_units: i64,
    pub(crate) margin_delta_minor_units: i64,
    pub(crate) realized_pnl_minor_units: i64,
    pub(crate) cash_delta_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityMarkResultModel {
    pub(crate) schema_version: u32,
    pub(crate) status: String,
    pub(crate) contract_instrument_ids: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityFinalMarkModel {
    pub(crate) game_day: u64,
    pub(crate) price_raw: i64,
    pub(crate) certified_at_tick: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityExpirySettlementModel {
    pub(crate) account_id: String,
    pub(crate) contract: CommodityCashContractViewModel,
    pub(crate) game_day: u64,
    pub(crate) long_quantity_units: i64,
    pub(crate) short_quantity_units: i64,
    pub(crate) cash_delta_minor_units: i64,
    pub(crate) margin_release_minor_units: i64,
    pub(crate) realized_pnl_minor_units: i64,
    pub(crate) final_mark: Option<CommodityFinalMarkModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityExpiryResultModel {
    pub(crate) schema_version: u32,
    pub(crate) status: String,
    pub(crate) settlements: Vec<CommodityExpirySettlementModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityPositionMarkModel {
    pub(crate) game_day: u64,
    pub(crate) price_raw: i64,
    pub(crate) unrealized_pnl_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityBookPositionModel {
    pub(crate) account_id: String,
    pub(crate) contract: CommodityCashContractViewModel,
    pub(crate) side: String,
    pub(crate) quantity_units: i64,
    pub(crate) entry_price_raw: i64,
    pub(crate) opened_game_day: u64,
    pub(crate) initial_margin_minor_units: i64,
    pub(crate) maintenance_margin_minor_units: i64,
    pub(crate) last_mark: Option<CommodityPositionMarkModel>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityBookMarkModel {
    pub(crate) contract_instrument_id: String,
    pub(crate) game_day: u64,
    pub(crate) price_raw: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CommodityBookResultModel {
    pub(crate) schema_version: u32,
    pub(crate) position_count: u64,
    pub(crate) expiry_count: u64,
    pub(crate) positions: Vec<CommodityBookPositionModel>,
    pub(crate) expiries: Vec<CommodityExpirySettlementModel>,
    pub(crate) marks: Vec<CommodityBookMarkModel>,
}

// @sxb-wire-bindings-begin live_protocol_result_models.rs
#[path = "wire_generated/live_protocol_result_models.rs"]
mod _sxb_wire_generated_live_protocol_result_models;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_protocol_result_models::*;
// @sxb-wire-bindings-end live_protocol_result_models.rs

#[cfg(test)]
mod tests {
    use super::encode_op_015_result;
    use sxb_protocol::generated::sxb::protocol::{LiveOperation, LiveStatus};
    use sxb_protocol::{FrameDirection, OperationResultLowT, ResponseEnvelopeV1T, SmallFrame};

    #[test]
    fn op_015_not_found_roundtrips_as_present_result_table_without_payload() {
        let body = encode_op_015_result(None).expect("encode empty result table");
        let mut response = ResponseEnvelopeV1T::default();
        response.schema_version = 1;
        response.operation = LiveOperation(15);
        response.status = LiveStatus::NOT_FOUND;
        response.result =
            OperationResultLowT::SxbOp015ReadTerminationReceiptResultV1(Box::new(body));
        let frame = SmallFrame {
            message_id: 2,
            correlation_id: 1,
            kind: 1,
            flags: 0,
            operation: LiveOperation(15),
            direction: FrameDirection::Response,
            schema_version: 1,
            request: None,
            response: Some(Box::new(response)),
        };

        let encoded = sxb_protocol::encode_small_frame(&frame).expect("encode response frame");
        let decoded = sxb_protocol::decode_small_frame(&encoded).expect("decode response frame");
        let response = decoded.response.expect("decoded response envelope");
        assert_eq!(response.status, LiveStatus::NOT_FOUND);
        match response.result {
            OperationResultLowT::SxbOp015ReadTerminationReceiptResultV1(body) => {
                assert!(body.payload.is_none());
            }
            _ => panic!("unexpected op_015 result union"),
        }
    }
}
