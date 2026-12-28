from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
import re
import sys
from collections import defaultdict

SCRIPT_DIRECTORY = Path(__file__).resolve().parent
SECTOR_ROOT = SCRIPT_DIRECTORY.parent
WORKSPACE = SECTOR_ROOT / "rust" / "crates"
ABI_SRC = WORKSPACE / "sxb-abi" / "src"
PROTOCOL_SCHEMA = SCRIPT_DIRECTORY / "sxb_protocol.fbs"


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//.*", "", text)


def split_top_level(text: str) -> list[str]:
    parts: list[str] = []
    start = 0
    depth = 0
    for index, char in enumerate(text):
        if char in "<([{":
            depth += 1
        elif char in ">)]}":
            depth = max(0, depth - 1)
        elif char == "," and depth == 0:
            part = text[start:index].strip()
            if part:
                parts.append(part)
            start = index + 1
    tail = text[start:].strip()
    if tail:
        parts.append(tail)
    return parts


def matching_brace(text: str, start: int) -> int:
    depth = 0
    for index in range(start, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return index
    raise ValueError("unclosed brace")


def attrs_before(text: str, position: int) -> str:
    prefix = text[max(0, position - 2400):position]
    boundary = max(prefix.rfind("}"), prefix.rfind(";"))
    if boundary >= 0:
        prefix = prefix[boundary + 1:]
    return prefix


@dataclass
class Record:
    crate: str
    path: Path
    kind: str
    name: str
    generics: str
    attrs: str
    fields: list[tuple[str, str, str]] = field(default_factory=list)
    variants: list[str] = field(default_factory=list)
    variant_fields: dict[str, list[tuple[str, str, str]]] = field(default_factory=dict)
    module_prefix: str = ""

    @property
    def serializable(self) -> bool:
        return "Serialize" in self.attrs or "Deserialize" in self.attrs

    @property
    def table_name(self) -> str:
        base = f"{self.module_prefix}{self.name.replace('Json', '')}"
        return f"Sxb{base}" if base.endswith("V1") else f"Sxb{base}V1"


@dataclass(frozen=True)
class TypeRef:
    kind: str
    name: str = ""
    args: tuple["TypeRef", ...] = ()


def module_prefix(path: Path) -> str:
    stem = path.stem
    for prefix in ("live_runtime_", "live_"):
        if stem.startswith(prefix):
            stem = stem[len(prefix):]
            break
    words = [part for part in stem.split("_") if part]
    if words == ["lib"]:
        words = ["core"]
    return "".join(word[:1].upper() + word[1:] for word in words)


def parse_crate(crate: str) -> list[Record]:
    result: list[Record] = []
    for path in sorted((WORKSPACE / crate / "src").rglob("*.rs")):
        if "tests" in path.parts:
            continue
        raw = path.read_text(encoding="utf-8")
        test_module = re.search(r"(?m)^#\[cfg\(test\)\]\s*\n\s*mod tests\b", raw)
        production = raw[:test_module.start()] if test_module else raw
        text = strip_comments(production)
        for match in re.finditer(
            r"(?m)^\s*(?:pub(?:\([^)]*\))?\s+)?(struct|enum)\s+([A-Za-z_][A-Za-z0-9_]*)(.*?)\{",
            text,
        ):
            kind = match.group(1)
            name = match.group(2)
            generics = match.group(3).strip()
            attrs = attrs_before(text, match.start())
            if "Serialize" not in attrs and "Deserialize" not in attrs:
                continue
            if re.search(r"#\s*\[\s*cfg\s*\(\s*test\s*\)\s*\]", attrs):
                continue
            body_start = text.find("{", match.end() - 1)
            body_end = matching_brace(text, body_start)
            body = text[body_start + 1:body_end]
            record = Record(
                crate=crate,
                path=path,
                kind=kind,
                name=name,
                generics=generics,
                attrs=attrs,
                module_prefix=module_prefix(path),
            )
            if kind == "struct":
                for raw_field in split_top_level(body):
                    cleaned = re.sub(r"#\[[^\]]*\]", "", raw_field, flags=re.S).strip()
                    fm = re.match(
                        r"(?:pub(?:\([^)]*\))?\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(.+)$",
                        cleaned,
                        flags=re.S,
                    )
                    if fm:
                        field_attrs = " ".join(
                            re.findall(r"#\[[^\]]*\]", raw_field, flags=re.S)
                        )
                        record.fields.append(
                            (
                                fm.group(1),
                                re.sub(r"\s+", " ", fm.group(2).strip()),
                                field_attrs,
                            )
                        )
            else:
                for variant in split_top_level(body):
                    vm = re.match(r"(?:#\[[^\]]*\]\s*)*([A-Za-z_][A-Za-z0-9_]*)", variant.strip())
                    if vm:
                        variant_name = vm.group(1)
                        record.variants.append(variant_name)
                        nested = re.search(r"\{(.*)\}", variant, flags=re.S)
                        if nested:
                            parsed_fields = []
                            for raw_field in split_top_level(nested.group(1)):
                                cleaned = re.sub(r"#\[[^\]]*\]", "", raw_field, flags=re.S).strip()
                                fm = re.match(
                                    r"(?:pub(?:\([^)]*\))?\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(.+)$",
                                    cleaned,
                                    flags=re.S,
                                )
                                if fm:
                                    field_attrs = " ".join(
                                        re.findall(r"#\[[^\]]*\]", raw_field, flags=re.S)
                                    )
                                    parsed_fields.append(
                                        (
                                            fm.group(1),
                                            re.sub(r"\s+", " ", fm.group(2).strip()),
                                            field_attrs,
                                        )
                                    )
                            record.variant_fields[variant_name] = parsed_fields
            result.append(record)
    return result


CRATES = [
    "sxb-abi",
    "sxb-application",
    "sxb-corporate",
    "sxb-funds",
    "sxb-ledger",
    "sxb-market",
    "sxb-orders",
    "sxb-positions",
    "sxb-products",
    "sxb-risk",
    "sxb-settlement",
    "sxb-short",
    "sxb-types",
]

ALL_RECORDS: list[Record] = []
for crate in CRATES:
    ALL_RECORDS.extend(parse_crate(crate))

ABI_RECORDS = [record for record in ALL_RECORDS if record.crate == "sxb-abi"]
BY_CRATE_NAME: dict[tuple[str, str], list[Record]] = defaultdict(list)
BY_NAME: dict[str, list[Record]] = defaultdict(list)
for _record in ALL_RECORDS:
    if _record.serializable and "<" not in _record.generics:
        BY_CRATE_NAME[(_record.crate, _record.name)].append(_record)
        BY_NAME[_record.name].append(_record)

CONTEXTUAL_OVERRIDES = {
    (
        "live_runtime_production_public_signal_assembly.rs",
        "ClassificationRequest",
    ): "live_runtime_public_market_signal_sources.rs",
    (
        "live_runtime_production_public_signal_assembly.rs",
        "CompanyRequest",
    ): "live_runtime_public_market_signal_sources.rs",
    (
        "live_runtime_production_public_signal_assembly.rs",
        "MarketRequest",
    ): "live_runtime_public_market_signal_sources.rs",
    (
        "live_runtime_economy_observation_assembly.rs",
        "ProjectionCatalogEntryRequest",
    ): "live_runtime_economy_company_projection.rs",
    (
        "live_runtime_economy_observation_assembly.rs",
        "ProjectionClassificationBatchRequest",
    ): "live_runtime_economy_company_projection.rs",
    (
        "live_runtime_economy_observation_assembly.rs",
        "ProjectionPolicyRequest",
    ): "live_runtime_economy_company_projection.rs",
    (
        "live_runtime_npc_equity_bootstrap_plan.rs",
        "CatalogEntryRequest",
    ): "live_runtime_economy_company_projection.rs",
    (
        "live_runtime_npc_equity_bootstrap_plan.rs",
        "ClassificationBatchRequest",
    ): "live_runtime_economy_company_projection.rs",
    (
        "live_runtime_npc_equity_bootstrap_plan.rs",
        "PolicyRequest",
    ): "live_runtime_economy_company_projection.rs",
    (
        "live_runtime_npc_equity_bootstrap_plan.rs",
        "BatchView",
    ): "live_runtime_economy_company_projection.rs",
}

FILE_TYPE_ALIASES = {
    ("live_runtime_host_view.rs", "AccountViewResult"): "AccountSnapshotResult",
    ("live_runtime_host_view.rs", "OrderViewResult"): "OrderSnapshotResult",
}


def resolve_named(name: str, context: Record) -> Record | None:
    name = FILE_TYPE_ALIASES.get((context.path.name, name), name)
    if (
        name == "DayOpenEntryDto"
        and context.path.name == "live_runtime_market_advance.rs"
    ):
        name = "RawDayOpenObservationDto"
    alias = {
        "ProjectionCatalogEntryRequest": "CatalogEntryRequest",
        "ProjectionClassificationBatchRequest": "ClassificationBatchRequest",
        "ProjectionPolicyRequest": "PolicyRequest",
    }.get(name, name)
    override = CONTEXTUAL_OVERRIDES.get((context.path.name, name))
    if override:
        for record in ABI_RECORDS:
            if record.path.name == override and record.name == alias and record.serializable:
                return record
    same_file = [
        record
        for record in ABI_RECORDS
        if record.path == context.path and record.name == alias and record.serializable
    ]
    if len(same_file) == 1:
        return same_file[0]
    same_crate = BY_CRATE_NAME.get((context.crate, alias), [])
    if len(same_crate) == 1:
        return same_crate[0]
    global_records = BY_NAME.get(alias, [])
    if len(global_records) == 1:
        return global_records[0]
    return None


def fbs_scalar(kind: str) -> str | None:
    return {
        "bool": "bool",
        "u8": "ubyte",
        "u16": "ushort",
        "u32": "uint",
        "u64": "ulong",
        "i8": "byte",
        "i16": "short",
        "i32": "int",
        "i64": "long",
        "f32": "float",
        "f64": "double",
        "string": "string",
    }.get(kind)


MANUAL_TYPE_FBS = {
    "Diagnostic": "string",
    "Money": "long",
    "Price": "long",
    "Quantity": "long",
    "RateBps": "long",
    "RatePpm": "long",
    "GenerationId": "string",
}

MANUAL_ENUMS = {
    "WalletAbiAction": ["Prepare", "CompleteEffect", "RequestCompensation", "CompleteCompensation", "Status"],
    "WalletAbiMode": ["Deposit", "Withdrawal", "Repayment"],
    "WalletAbiOutcome": ["Confirmed", "Failed", "Unknown", "Compensated"],
}

MANUAL_ENUM_FBS = {
    name: f"enum Sxb{name}V1 : ubyte {{ " + ", ".join(f"{value} = {index}" for index, value in enumerate(values)) + " }"
    for name, values in MANUAL_ENUMS.items()
}

SKIP_TABLES = {
    ("live_committed_snapshot.rs", "CommittedSnapshotDocument"),
    ("live_committed_snapshot.rs", "CommittedSnapshotObservation"),
    ("live_runtime_handle.rs", "LiveHandleResponse"),
    ("live_runtime_diagnostics.rs", "DiagnosticEnvelope"),
    ("live_runtime_player_settings_policy.rs", "SettingsRequest"),
    ("live_runtime_terminal_display_settings_policy.rs", "ResolutionRequest"),
    ("live_runtime_campaign_start_configuration.rs", "Request"),
    ("live_runtime_handle.rs", "CommittedRestoreRequest"),
    ("live_runtime_handle.rs", "SnapshotPayload"),
    ("live_runtime_handle.rs", "FencedLedgerCommitRequest"),
    ("live_runtime_wallet_short_transaction.rs", "WalletAbiRequestEnvelope"),
    ("live_runtime_market_advance.rs", "MarketAdvanceHashInput"),
    ("lib.rs", "SaveAttemptSettlementShadowRequest"),
    ("lib.rs", "SaveAttemptSettlementShadowResult"),
}

SKIP_FILES = {
    "generation_assembly_shadow.rs",
    "live_protocol_result_models.rs",
    "stateful_shadow.rs",
}

JSON_FIELD_OVERRIDES = {
    ("SxbProductIndexDefinitionPlannerPlanResponseV1", "body_json"):
        ("body", "SxbProductIndexDefinitionPlannerReplacementBodyV1"),
    ("SxbTerminalAcceptanceReportReportResultV1", "report_json"):
        ("report", "SxbTerminalAcceptanceReportReportDocumentV1"),
}

JSON_FIELD_RENAMES = {
    "snapshot_json": "snapshot_binary",
}

MANUAL_EXTRA_TABLES = [
    "table SxbDividendPositionAccountV1 { account_id: string; positions: [SxbDividendPositionInstrumentV1]; }",
    "table SxbDividendPositionInstrumentV1 { instrument_id: string; units: long; }",
    "table SxbDividendPositionSnapshotV1 { accounts: [SxbDividendPositionAccountV1]; }",
    "table SxbStringMapEntryV1 { key: string; value: string; }",
    "table SxbTerminalDisplaySettingsInputV1 { has_abbreviate_large_credit_amounts: bool; abbreviate_large_credit_amounts: bool; direction_color_convention: string; has_visible_order_limit: bool; visible_order_limit: long; has_visible_fill_limit: bool; visible_fill_limit: long; has_visible_market_limit: bool; visible_market_limit: long; has_visible_industry_limit: bool; visible_industry_limit: long; has_industry_names_per_market_limit: bool; industry_names_per_market_limit: long; has_show_economy_preview: bool; show_economy_preview: bool; has_show_participant_attribution: bool; show_participant_attribution: bool; has_show_diagnostics_workspace: bool; show_diagnostics_workspace: bool; initial_workspace: string; has_ui_logging_enabled: bool; ui_logging_enabled: bool; has_ui_logging_detailed: bool; ui_logging_detailed: bool; has_developer_mode: bool; developer_mode: bool; has_reduce_motion: bool; reduce_motion: bool; player_faction_color_preset: string; }",
    "table SxbMarketSettingsInputV1 { has_multi_instrument_enabled: bool; multi_instrument_enabled: bool; has_maximum_instrument_count: bool; maximum_instrument_count: long; has_ticks_per_day: bool; ticks_per_day: long; has_maximum_catch_up_ticks_per_frame: bool; maximum_catch_up_ticks_per_frame: long; has_board_lot_size: bool; board_lot_size: long; }",
    "table SxbCompanySettingsInputV1 { has_include_player_owned: bool; include_player_owned: bool; has_include_non_functional: bool; include_non_functional: bool; has_include_building: bool; include_building: bool; has_include_upgrading: bool; include_upgrading: bool; has_bootstrap_shares_outstanding_billions: bool; bootstrap_shares_outstanding_billions: double; has_bootstrap_shares_outstanding_units: bool; bootstrap_shares_outstanding_units: long; has_bootstrap_minimum_market_cap_billions: bool; bootstrap_minimum_market_cap_billions: double; has_bootstrap_maximum_market_cap_billions: bool; bootstrap_maximum_market_cap_billions: double; has_bootstrap_fallback_price_credits: bool; bootstrap_fallback_price_credits: double; has_display_name_overrides_zh: bool; display_name_overrides_zh: string; has_display_name_overrides_en: bool; display_name_overrides_en: string; }",
    "table SxbOrderSettingsInputV1 { has_maximum_active_orders_per_account: bool; maximum_active_orders_per_account: long; }",
    "table SxbProductIndexSettingsInputV1 { has_composite_enabled: bool; composite_enabled: bool; has_industry_enabled: bool; industry_enabled: bool; has_faction_read_only_enabled: bool; faction_read_only_enabled: bool; has_minimum_group_components: bool; minimum_group_components: long; has_maximum_industry_indices: bool; maximum_industry_indices: long; has_maximum_faction_indices: bool; maximum_faction_indices: long; }",
    "table SxbTerminalTradingSettingsInputV1 { has_wallet_deposit_credits: bool; wallet_deposit_credits: long; has_wallet_withdrawal_credits: bool; wallet_withdrawal_credits: long; has_primary_order_quantity: bool; primary_order_quantity: long; has_secondary_order_quantity: bool; secondary_order_quantity: long; has_margin_long_enabled: bool; margin_long_enabled: bool; has_short_selling_enabled: bool; short_selling_enabled: bool; has_maximum_leverage: bool; maximum_leverage: double; default_time_in_force: string; has_stop_loss_percent: bool; stop_loss_percent: double; has_stop_protection_percent: bool; stop_protection_percent: double; }",
    "table SxbCommodityContractSettingsInputV1 { has_enabled: bool; enabled: bool; has_cycle_game_days: bool; cycle_game_days: long; has_settlement_window_game_days: bool; settlement_window_game_days: long; has_multiplier_units: bool; multiplier_units: long; }",
    "table SxbCompanyNamesSettingsInputV1 { has_player_civil: bool; player_civil: string; has_player_resources: bool; player_resources: string; has_player_industry: bool; player_industry: string; has_player_medical_research: bool; player_medical_research: string; has_player_frontier: bool; player_frontier: string; }",
    "table SxbProductsSettingsInputV1 { has_stock_only_mode: bool; stock_only_mode: bool; }",
    "table SxbMergedPlayerSettingsInputV1 { display: SxbTerminalDisplaySettingsInputV1; market: SxbMarketSettingsInputV1; company: SxbCompanySettingsInputV1; orders: SxbOrderSettingsInputV1; index: SxbProductIndexSettingsInputV1; trading: SxbTerminalTradingSettingsInputV1; contracts: SxbCommodityContractSettingsInputV1; company_names: SxbCompanyNamesSettingsInputV1; products: SxbProductsSettingsInputV1; }",
    "enum SxbPlayerSettingsOperationV1 : ubyte { MarketRuntime = 0, Company = 1, Order = 2, ProductIndex = 3, TerminalTrading = 4, CommodityContract = 5, CompanyDisplayNameOverrides = 6, CompanyCatalogOverrides = 7, StockOnlyProductScope = 8 }",
    "table SxbMarketRuntimePolicyResultV1 { multi_instrument_enabled: bool; maximum_instrument_count: uint; synchronized_clock_required: bool; dynamic_instrument_registration_enabled: bool; ticks_per_day: uint; maximum_catch_up_ticks_per_frame: uint; board_lot_size: ulong; }",
    "table SxbCompanyProjectionPolicyResultV1 { policy_version: string; eligible_roles: [string]; eligible_kinds: [string]; allow_player_owned: bool; allow_non_functional: bool; allow_building: bool; allow_upgrading: bool; policy_hash: string; }",
    "table SxbCompanyValuationPolicyResultV1 { policy_version: string; minimum_market_cap_credits: long; maximum_market_cap_credits: long; policy_hash: string; }",
    "table SxbCompanyPolicyResultV1 { projection_policy: SxbCompanyProjectionPolicyResultV1; bootstrap_shares_outstanding_units: long; valuation_policy: SxbCompanyValuationPolicyResultV1; bootstrap_fallback_price_raw: long; }",
    "table SxbOrderReservationPolicyResultV1 { policy_id: string; price_buffer_bps_minor_units: long; impact_buffer_bps_minor_units: long; fee_rate_bps_minor_units: long; minimum_fee_minor_units: long; policy_hash: string; }",
    "table SxbOrderCapacityPolicyResultV1 { policy_id: string; maximum_active_orders_per_account: uint; }",
    "table SxbOrderPolicyResultV1 { reservation_policy: SxbOrderReservationPolicyResultV1; capacity_policy: SxbOrderCapacityPolicyResultV1; }",
    "table SxbProductIndexPolicyResultV1 { composite_enabled: bool; industry_enabled: bool; faction_read_only_enabled: bool; minimum_group_components: uint; maximum_industry_indices: uint; maximum_faction_indices: uint; }",
    "table SxbTerminalTradingPolicyResultV1 { wallet_deposit_credits: long; wallet_withdrawal_credits: long; primary_order_quantity: long; secondary_order_quantity: long; margin_long_enabled: bool; short_selling_enabled: bool; maximum_margin_leverage_half_units: uint; default_time_in_force: string; stop_trigger_discount_minor_units: long; stop_protection_minor_units: long; }",
    "table SxbCommodityContractPolicyResultV1 { enabled: bool; policy_id: string; cycle_game_days: ulong; settlement_window_game_days: ulong; multiplier_units: ulong; margin_policy_id: string; }",
    "table SxbCompanyDisplayNamesPolicyResultV1 { chinese: [SxbStringMapEntryV1]; english: [SxbStringMapEntryV1]; }",
    "table SxbCompanyCatalogOverridesPolicyResultV1 { overrides: [SxbStringMapEntryV1]; }",
    "table SxbStockOnlyPolicyResultV1 { stock_only_mode: bool; }",
    "union SxbPlayerSettingsResultUnion { SxbMarketRuntimePolicyResultV1, SxbCompanyPolicyResultV1, SxbOrderPolicyResultV1, SxbProductIndexPolicyResultV1, SxbTerminalTradingPolicyResultV1, SxbCommodityContractPolicyResultV1, SxbCompanyDisplayNamesPolicyResultV1, SxbCompanyCatalogOverridesPolicyResultV1, SxbStockOnlyPolicyResultV1 }",
    "table SxbPlayerSettingsEnvelopeResultV1 { result: SxbPlayerSettingsResultUnion; warnings: [string]; }",
    "table SxbMarginLongPreviewV1 { leverage_half_units: long; estimated_initial_margin_minor_units: long; estimated_maintenance_margin_minor_units: long; max_buy_quantity_units: long; has_estimated_liquidation_price_raw: bool; estimated_liquidation_price_raw: long; }",
    "table SxbOrderPreviewResultV1 { order_id: string; account_id: string; instrument_id: string; side: string; order_type: string; requested_quantity_units: long; has_limit_price_raw: bool; limit_price_raw: long; reference_price_raw: long; expected_fill_price_raw: long; estimated_notional_minor_units: long; estimated_fee_minor_units: long; reserved_cash_minor_units: long; limit_satisfied: bool; margin_long: SxbMarginLongPreviewV1; reservation: SxbHandleReservationViewV1; }",
    "table SxbOrderCommandResultV1 { order_status: string; reason_code: string; order: SxbHandleOrderViewV1; reservation: SxbHandleReservationViewV1; events: [SxbHandleOrderEventViewV1]; }",
    "table SxbMarginCapacityEntryV1 { reservation_id: string; order_id: string; instrument_id: string; amount_minor_units: long; account_ledger_version: long; created_tick: long; status: string; consumed_amount_minor_units: long; released_amount_minor_units: long; has_settlement_tick: bool; settlement_tick: long; version: long; reserve_command_id: string; settle_command_id: string; }",
    "table SxbMarginCapacityMutationResultV1 { account_id: string; status: string; entry: SxbMarginCapacityEntryV1; total_held_minor_units: long; journal_state_hash: string; }",
    "table SxbTerminationSettlementResultV1 { audit_batch_identity_hash: string; transaction_id: string; ledger_transaction: SxbLedgerWireLedgerTransactionWireV1; replayed: bool; settled_quantity_units: long; reference_price_raw: long; gross_notional_minor_units: long; explicit_haircut_minor_units: long; gross_cashflow_minor_units: long; carrying_amount_minor_units: long; termination_fee_minor_units: long; net_cashflow_minor_units: long; cash_increase_minor_units: long; cash_decrease_minor_units: long; debt_increase_minor_units: long; realized_pnl_minor_units: long; has_before_position_version: bool; before_position_version: long; before_position_hash: string; has_after_position_version: bool; after_position_version: long; after_position_hash: string; }",
    "table SxbProductCatalogMutationResultV1 { changed: bool; catalog_state_hash: string; }",
    "table SxbCommodityKeyViewV1 { source_mod_id: string; commodity_id: string; }",
    "table SxbCommodityContractViewV1 { commodity_key: SxbCommodityKeyViewV1; series_id: string; contract_instrument_id: string; last_trade_game_day: long; expiry_game_day: long; multiplier_units: long; margin_policy_id: string; }",
    "table SxbCurrentCommodityContractsResultV1 { catalog_state_hash: string; contracts: [SxbCommodityContractViewV1]; }",
    "table SxbCommodityQuoteViewV1 { commodity_key: SxbCommodityKeyViewV1; game_day: ulong; tick: ulong; has_bid_raw: bool; bid_raw: long; has_ask_raw: bool; ask_raw: long; mid_raw: long; supply_units: long; demand_units: long; market_count: ulong; source_hash: string; }",
    "table SxbProductQuoteMutationResultV1 { changed_count: ulong; matched_count: ulong; quotes: [SxbCommodityQuoteViewV1]; quote_state_hash: string; changed: bool; }",
    "table SxbProductQuoteReadResultV1 { quote_state_hash: string; quotes: [SxbCommodityQuoteViewV1]; history: [SxbQuoteHistorySeriesV1]; }",
    "table SxbQuoteHistorySeriesV1 { instrument_id: string; bars: [SxbQuoteDailyBarViewV1]; }",
    "table SxbQuoteDailyBarViewV1 { game_day: ulong; open_raw: long; high_raw: long; low_raw: long; close_raw: long; first_tick: ulong; last_tick: ulong; observation_count: ulong; }",
    "table SxbProductIndexLevelViewV1 { index_id: string; kind: string; definition_hash: string; status: string; has_level_raw: bool; level_raw: long; missing_component_ids: [string]; }",
    "table SxbProductIndexLevelsResultV1 { catalog_state_hash: string; game_day: ulong; indices: [SxbProductIndexLevelViewV1]; }",
    "table SxbDayConsumedEntryV1 { instrument_id: string; consumed_units: long; }",
    "table SxbDayConsumedResultV1 { day_consumed: [SxbDayConsumedEntryV1]; }",
    "table SxbTransactionStatusResultV1 { account_id: string; transaction_id: string; committed: bool; }",
    "table SxbScaleVersionV1 { major: uint; minor: uint; }",
    "table SxbCommodityCashContractViewV1 { contract_instrument_id: string; commodity: SxbCommodityKeyViewV1; last_trade_game_day: ulong; expiry_game_day: ulong; multiplier_units: long; }",
    "table SxbCommodityTradePreviewResultV1 { schema_version: uint; kind: string; account_id: string; contract: SxbCommodityCashContractViewV1; side: string; quantity_units: long; price_raw: long; notional_minor_units: long; fee_minor_units: long; margin_delta_minor_units: long; realized_pnl_minor_units: long; cash_delta_minor_units: long; available_cash_minor_units: long; required_cash_minor_units: long; sufficient_cash: bool; }",
    "table SxbCommodityTradeResultV1 { schema_version: uint; status: string; kind: string; account_id: string; contract: SxbCommodityCashContractViewV1; side: string; quantity_units: long; price_raw: long; notional_minor_units: long; fee_minor_units: long; margin_delta_minor_units: long; realized_pnl_minor_units: long; cash_delta_minor_units: long; }",
    "table SxbCommodityMarkResultV1 { schema_version: uint; status: string; contract_instrument_ids: [string]; }",
    "table SxbCommodityFinalMarkV1 { game_day: ulong; price_raw: long; certified_at_tick: ulong; }",
    "table SxbCommodityExpirySettlementV1 { account_id: string; contract: SxbCommodityCashContractViewV1; game_day: ulong; long_quantity_units: long; short_quantity_units: long; cash_delta_minor_units: long; margin_release_minor_units: long; realized_pnl_minor_units: long; final_mark: SxbCommodityFinalMarkV1; }",
    "table SxbCommodityExpiryResultV1 { schema_version: uint; status: string; settlements: [SxbCommodityExpirySettlementV1]; }",
    "table SxbCommodityPositionMarkV1 { game_day: ulong; price_raw: long; unrealized_pnl_minor_units: long; }",
    "table SxbCommodityBookPositionV1 { account_id: string; contract: SxbCommodityCashContractViewV1; side: string; quantity_units: long; entry_price_raw: long; opened_game_day: ulong; initial_margin_minor_units: long; maintenance_margin_minor_units: long; last_mark: SxbCommodityPositionMarkV1; }",
    "table SxbCommodityBookMarkV1 { contract_instrument_id: string; game_day: ulong; price_raw: long; }",
    "table SxbCommodityBookResultV1 { schema_version: uint; position_count: ulong; expiry_count: ulong; positions: [SxbCommodityBookPositionV1]; expiries: [SxbCommodityExpirySettlementV1]; marks: [SxbCommodityBookMarkV1]; }",
]

OP_NAMES: dict[int, str] = {}
_schema_text = PROTOCOL_SCHEMA.read_text(encoding="utf-8")
_operation_enum = re.search(
    r"enum\s+LiveOperation\s*:\s*ushort\s*\{(.*?)\}",
    _schema_text,
    re.S,
)
if _operation_enum is None:
    raise RuntimeError("sxb_protocol.fbs is missing enum LiveOperation")
for _name, _code in re.findall(
    r"([A-Z0-9_]+)\s*=\s*(\d+)",
    _operation_enum.group(1),
):
    OP_NAMES[int(_code)] = _name

OP_NAMES.update(
    {
        5: "SET_QUOTES",
        6: "ADVANCE_TICK",
        76: "PROJECT_MONTHLY_DIVIDEND_INCOME",
        91: "RESERVED_091",
        92: "PROJECT_PARTICIPANT_SIGNAL",
        96: "PROJECT_CONFLICT_ADAPTATION",
        97: "PREPARE_PARTICIPANT_MARKET_DAY_PLAN",
        98: "SELECT_PARTICIPANT_MARKET_SIGNALS",
        99: "RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY",
        59: "RETIRED_EQUITY_BOOTSTRAP_VALUATION",
        60: "RETIRED_EQUITY_BOOTSTRAP_PROJECTION",
        89: "RETIRED_EQUITY_BOOTSTRAP_ACTION",
        105: "RETIRED_LIQUIDITY_CATALYST",
        112: "RETIRED_LEDGER_SNAPSHOT",
        150: "PROJECT_SESSION_PRESENTER",
        153: "PROJECT_COMPANY_NEWS_ARCHIVE",
        154: "PROJECT_MARKET_ORDER_RISK",
        155: "PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS",
        156: "PROJECT_CONTRACT_CLOSURE",
        157: "NORMALIZE_MERGED_SETTINGS_JSON",
        158: "RECORD_MARKET_DATASET",
        159: "READ_COMPANY_OBSERVATION_CONTEXT",
        160: "READ_MARKET_DAY_OPEN_CARRY",
        161: "READ_COMPANY_NEWS_ARCHIVE",
        162: "SYNC_COMPANY_CATALOG",
    }
)


def pascal_operation(name: str) -> str:
    return "".join(part[:1] + part[1:].lower() for part in name.split("_"))


def record_descriptor(file: str, name: str, *, strip_common: bool = False) -> tuple:
    return ("record", file, name, strip_common)


def table_descriptor(table: str) -> tuple:
    return ("table", table)


def manual_descriptor(fields: str) -> tuple:
    return ("manual", fields)


def op_table_name(code: int, suffix: str) -> str:
    return f"SxbOp{code:03}{pascal_operation(OP_NAMES[code])}{suffix}V1"


OP_BINDINGS: dict[int, tuple[tuple, tuple]] = {
    # Lifecycle and order entrypoints.
    0: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    1: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    2: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderPreviewResultV1")),
    3: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderCommandResultV1")),
    4: (record_descriptor("live_runtime_handle.rs", "FencedCancelRequest"), table_descriptor("SxbOrderCommandResultV1")),
    5: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    6: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    7: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    8: (
        record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"),
        record_descriptor("live_runtime_handle.rs", "EmptyTypedResult"),
    ),
    9: (record_descriptor("live_runtime_read_view.rs", "ReadViewRequest"), record_descriptor("live_runtime_read_view.rs", "ReadViewResult")),
    10: (record_descriptor("live_runtime_risk.rs", "RiskReadRequest"), record_descriptor("live_runtime_risk.rs", "RiskReadResult")),
    11: (record_descriptor("live_runtime_account_snapshot.rs", "AccountSnapshotRequest"), record_descriptor("live_runtime_account_snapshot.rs", "AccountSnapshotResult")),
    12: (record_descriptor("live_runtime_order_snapshot.rs", "OrderSnapshotRequest"), record_descriptor("live_runtime_order_snapshot.rs", "OrderSnapshotResult")),
    13: (
        record_descriptor("live_runtime_handle.rs", "FencedLedgerCommitTypedRequest"),
        record_descriptor("live_runtime_handle.rs", "LedgerCommitTypedResult"),
    ),
    14: (record_descriptor("live_runtime_handle.rs", "FencedTerminationSettlementRequest"), table_descriptor("SxbTerminationSettlementResultV1")),
    15: (record_descriptor("live_runtime_handle.rs", "FencedTerminationReceiptLookupRequest"), table_descriptor("SxbTerminationSettlementResultV1")),
    16: (record_descriptor("live_runtime_handle.rs", "FencedMarginCapacityReserveRequest"), table_descriptor("SxbMarginCapacityMutationResultV1")),
    17: (record_descriptor("live_runtime_handle.rs", "FencedMarginCapacitySettleRequest"), table_descriptor("SxbMarginCapacityMutationResultV1")),
    18: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderPreviewResultV1")),
    19: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderCommandResultV1")),
    20: (record_descriptor("live_runtime_borrow.rs", "BorrowPoolReadRequest"), record_descriptor("live_runtime_borrow.rs", "BorrowPoolReadResult")),
    21: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), record_descriptor("live_runtime_short.rs", "ShortPreviewView")),
    22: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderCommandResultV1")),
    23: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderPreviewResultV1")),
    24: (record_descriptor("live_runtime_handle.rs", "FencedSubmissionRequest"), table_descriptor("SxbOrderCommandResultV1")),
    25: (record_descriptor("live_runtime_borrow.rs", "BorrowRecallRequest"), record_descriptor("live_runtime_borrow.rs", "RecallResultView")),
    26: (record_descriptor("live_runtime_borrow.rs", "BuyInRequest"), record_descriptor("live_runtime_borrow.rs", "BuyInResultView")),
    27: (record_descriptor("live_runtime_borrow.rs", "AccrueBorrowFeeRequest"), record_descriptor("live_runtime_borrow.rs", "AccrueBorrowFeeResultView")),
    28: (record_descriptor("live_runtime_debt.rs", "DebtRepaymentRequest"), record_descriptor("live_runtime_debt.rs", "DebtRepaymentResultView")),
    29: (record_descriptor("live_runtime_handle.rs", "FencedProductCatalogInstallRequest"), table_descriptor("SxbProductCatalogMutationResultV1")),
    30: (
        record_descriptor("live_runtime_handle.rs", "FencedProductCatalogReadRequest"),
        record_descriptor("live_runtime_handle.rs", "ProductCatalogReadResult"),
    ),
    31: (record_descriptor("live_runtime_handle.rs", "FencedProductCatalogObservationRequest"), table_descriptor("SxbProductCatalogMutationResultV1")),
    32: (record_descriptor("live_runtime_handle.rs", "FencedProductIndexReplacementRequest"), table_descriptor("SxbProductCatalogMutationResultV1")),
    33: (record_descriptor("live_runtime_handle.rs", "FencedCommodityContractReadRequest"), table_descriptor("SxbCurrentCommodityContractsResultV1")),
    34: (record_descriptor("live_runtime_product_quotes.rs", "FencedProductQuoteObservationRequest"), table_descriptor("SxbProductQuoteMutationResultV1")),
    35: (record_descriptor("live_runtime_product_quotes.rs", "FencedProductQuoteReadRequest"), table_descriptor("SxbProductQuoteReadResultV1")),
    36: (record_descriptor("live_runtime_product_quotes.rs", "FencedProductQuoteInstallRequest"), table_descriptor("SxbProductQuoteMutationResultV1")),
    37: (
        record_descriptor("live_runtime_product_quotes.rs", "FencedProductQuoteSnapshotReadRequest"),
        record_descriptor("live_runtime_product_quotes.rs", "ProductQuoteSnapshotReadResult"),
    ),
    38: (record_descriptor("live_runtime_product_quotes.rs", "FencedProductIndexLevelReadRequest"), table_descriptor("SxbProductIndexLevelsResultV1")),
    39: (record_descriptor("live_runtime_funds.rs", "FencedFundCommandRequest"), record_descriptor("live_runtime_funds.rs", "FundCommandResult")),
    40: (record_descriptor("live_runtime_funds.rs", "FencedFundReadRequest"), record_descriptor("live_runtime_funds.rs", "FundSnapshotReadResult")),
    41: (record_descriptor("live_runtime_funds.rs", "FencedFundViewRequest"), record_descriptor("live_runtime_funds.rs", "FundViewReadResult")),
    42: (record_descriptor("live_runtime_dividends.rs", "FencedDividendCommandRequest"), record_descriptor("live_runtime_dividends.rs", "DividendCommandResult")),
    43: (record_descriptor("live_runtime_dividends.rs", "FencedDividendReadRequest"), record_descriptor("live_runtime_dividends.rs", "DividendSnapshotReadResult")),
    44: (record_descriptor("live_runtime_dividends.rs", "FencedDividendViewRequest"), record_descriptor("live_runtime_dividends.rs", "DividendViewReadResult")),
    45: (record_descriptor("live_runtime_commodities.rs", "PreviewCommodityOrderRequest"), table_descriptor("SxbCommodityTradePreviewResultV1")),
    46: (record_descriptor("live_runtime_commodities.rs", "OpenCommodityPositionRequest"), table_descriptor("SxbCommodityTradeResultV1")),
    47: (record_descriptor("live_runtime_commodities.rs", "CloseCommodityPositionRequest"), table_descriptor("SxbCommodityTradeResultV1")),
    48: (record_descriptor("live_runtime_commodities.rs", "MarkCommodityContractsRequest"), table_descriptor("SxbCommodityMarkResultV1")),
    49: (record_descriptor("live_runtime_commodities.rs", "SettleCommodityExpiryRequest"), table_descriptor("SxbCommodityExpiryResultV1")),
    50: (record_descriptor("live_runtime_commodities.rs", "ReadCommodityBookRequest"), table_descriptor("SxbCommodityBookResultV1")),
    51: (record_descriptor("live_runtime_official_close.rs", "OfficialCloseHistoryReadRequest"), record_descriptor("live_runtime_official_close.rs", "OfficialCloseHistoryReadResult")),
    52: (record_descriptor("live_runtime_handle.rs", "FencedDayConsumedReadRequest"), table_descriptor("SxbDayConsumedResultV1")),
    53: (
        record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"),
        record_descriptor("live_runtime_handle.rs", "EmptyTypedResult"),
    ),
    54: (record_descriptor("live_runtime_handle.rs", "FencedTransactionLookupRequest"), table_descriptor("SxbTransactionStatusResultV1")),
    55: (
        record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"),
        record_descriptor("live_runtime_handle.rs", "EmptyTypedResult"),
    ),
    56: (record_descriptor("live_runtime_company_rekey.rs", "CompanyCatalogHistoryRekeyRequestV1"), record_descriptor("live_runtime_company_rekey.rs", "CompanyCatalogHistoryRekeyResponseV1")),
    57: (record_descriptor("live_runtime_company_valuation.rs", "CompanyValuationRequest"), record_descriptor("live_runtime_company_valuation.rs", "CompanyValuationResult")),
    58: (record_descriptor("live_runtime_fundamental_price_anchor.rs", "ConvergeFundamentalPriceRequest"), record_descriptor("live_runtime_fundamental_price_anchor.rs", "ConvergeFundamentalPriceResult")),
    59: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    60: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    61: (record_descriptor("live_runtime_market_period_return.rs", "ReferenceRequest"), record_descriptor("live_runtime_market_period_return.rs", "ReferenceResult")),
    62: (record_descriptor("live_runtime_price_direction_color.rs", "ConventionRequest"), record_descriptor("live_runtime_price_direction_color.rs", "ConventionResult")),
    63: (record_descriptor("live_runtime_credit_amount_format.rs", "FormatRequest"), record_descriptor("live_runtime_credit_amount_format.rs", "FormatResult")),
    64: (record_descriptor("live_runtime_company_catalog_candidate.rs", "CandidateRequest"), record_descriptor("live_runtime_company_catalog_candidate.rs", "CandidateResult")),
    65: (record_descriptor("live_runtime_participant_attribution.rs", "ProjectionRequest"), record_descriptor("live_runtime_participant_attribution.rs", "ProjectionResult")),
    66: (record_descriptor("live_runtime_stock_liquidation_price.rs", "EstimateRequest"), record_descriptor("live_runtime_stock_liquidation_price.rs", "EstimateResult")),
    67: (record_descriptor("live_runtime_cash_sellable_quantity.rs", "SellableRequest"), record_descriptor("live_runtime_cash_sellable_quantity.rs", "SellableResult")),
    68: (record_descriptor("live_runtime_holding_price_display.rs", "HoldingPriceRequest"), record_descriptor("live_runtime_holding_price_display.rs", "HoldingPriceResult")),
    69: (record_descriptor("live_runtime_player_market_impact.rs", "ImpactRequest"), record_descriptor("live_runtime_player_market_impact.rs", "ImpactResult")),
    70: (record_descriptor("live_runtime_market_liquidity_bootstrap.rs", "LiquidityRequest"), record_descriptor("live_runtime_market_liquidity_bootstrap.rs", "LiquidityResult")),
    71: (record_descriptor("live_runtime_player_numeric_input.rs", "NumericRequest"), record_descriptor("live_runtime_player_numeric_input.rs", "NumericResult")),
    72: (record_descriptor("live_runtime_economy_metric_allocation.rs", "AllocationRequest"), record_descriptor("live_runtime_economy_metric_allocation.rs", "AllocationResult")),
    73: (record_descriptor("live_runtime_market_performance_period.rs", "PeriodRequest"), record_descriptor("live_runtime_market_performance_period.rs", "PeriodResult")),
    74: (record_descriptor("live_runtime_market_return_presentation.rs", "ReturnRequest"), record_descriptor("live_runtime_market_return_presentation.rs", "ReturnResult")),
    75: (record_descriptor("live_runtime_company_catalog_instrument_eligibility.rs", "EligibilityRequest"), record_descriptor("live_runtime_company_catalog_instrument_eligibility.rs", "EligibilityResult")),
    76: (record_descriptor("live_runtime_monthly_dividend_income_projection.rs", "DividendRequest"), record_descriptor("live_runtime_monthly_dividend_income_projection.rs", "DividendResult")),
    77: (record_descriptor("live_runtime_risk_event_timeline_projection.rs", "TimelineRequest"), record_descriptor("live_runtime_risk_event_timeline_projection.rs", "TimelineResult")),
    78: (record_descriptor("live_runtime_company_news_projection.rs", "ConditionRowsRequest"), record_descriptor("live_runtime_company_news_projection.rs", "ConditionRowsResult")),
    79: (record_descriptor("live_runtime_company_news_projection.rs", "FeedRequest"), record_descriptor("live_runtime_company_news_projection.rs", "FeedResult")),
    80: (record_descriptor("live_runtime_dividend_ui_projection.rs", "DividendUiRequest"), record_descriptor("live_runtime_dividend_ui_projection.rs", "ProjectionResult")),
    81: (record_descriptor("live_runtime_dividend_ui_view_projection.rs", "ViewRequest"), record_descriptor("live_runtime_dividend_ui_view_projection.rs", "ViewResult")),
    82: (record_descriptor("live_runtime_price_chart_trade_summary_projection.rs", "ProjectionRequest"), record_descriptor("live_runtime_price_chart_trade_summary_projection.rs", "ProjectionResult")),
    83: (record_descriptor("live_runtime_public_market_signal_interpreter.rs", "InterpreterRequest"), record_descriptor("live_runtime_public_market_signal_interpreter.rs", "InterpreterResult")),
    84: (manual_descriptor("settings: SxbTerminalDisplaySettingsInputV1;"), record_descriptor("live_runtime_terminal_display_settings_policy.rs", "ResolutionResult")),
    85: (record_descriptor("live_runtime_terminal_acceptance_report.rs", "CheckRequest"), record_descriptor("live_runtime_terminal_acceptance_report.rs", "NormalizeResult")),
    86: (record_descriptor("live_runtime_terminal_acceptance_report.rs", "ReportRequest"), record_descriptor("live_runtime_terminal_acceptance_report.rs", "ReportResult")),
    87: (record_descriptor("live_runtime_committed_stock_risk.rs", "EvaluationRequest"), record_descriptor("live_runtime_committed_stock_risk.rs", "EvaluationResponse")),
    88: (record_descriptor("live_runtime_economy_sector_classifier.rs", "ClassificationRequest"), record_descriptor("live_runtime_economy_sector_classifier.rs", "ClassificationResponse")),
    89: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    90: (record_descriptor("live_runtime_product_index_definition_planner.rs", "PlanRequest"), record_descriptor("live_runtime_product_index_definition_planner.rs", "PlanResponse")),
    91: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    92: (record_descriptor("live_runtime_participant_deterministic_signal.rs", "SignalRequest"), record_descriptor("live_runtime_participant_deterministic_signal.rs", "SignalResponse")),
    93: (record_descriptor("live_runtime_participant_day_accumulator.rs", "AccumulationRequest"), record_descriptor("live_runtime_participant_day_accumulator.rs", "AccumulationResponse")),
    94: (record_descriptor("live_runtime_opening_balance_bootstrap.rs", "BootstrapRequest"), record_descriptor("live_runtime_opening_balance_bootstrap.rs", "BootstrapResponse")),
    95: (record_descriptor("live_runtime_participant_flow_engine.rs", "FlowRequest"), record_descriptor("live_runtime_participant_flow_engine.rs", "FlowResponse")),
    96: (record_descriptor("live_runtime_conflict_adaptation.rs", "ConflictAdaptationRequest"), record_descriptor("live_runtime_conflict_adaptation.rs", "ConflictAdaptationResponse")),
    97: (record_descriptor("live_runtime_participant_market_day_plan.rs", "DayPlanRequest"), record_descriptor("live_runtime_participant_market_day_plan.rs", "DayPlanResponse")),
    98: (record_descriptor("live_runtime_participant_signal_selection.rs", "SelectionRequest"), record_descriptor("live_runtime_participant_signal_selection.rs", "SelectionResponse")),
    99: (record_descriptor("live_runtime_participant_flow_policy.rs", "DefaultPolicyRequest"), record_descriptor("live_runtime_participant_flow_policy.rs", "DefaultPolicyResponse")),
    100: (record_descriptor("live_runtime_company_lifecycle.rs", "FencedCompanyLifecycleCommandRequest"), record_descriptor("live_runtime_company_lifecycle.rs", "CompanyLifecycleCommandResult")),
    101: (record_descriptor("live_runtime_company_lifecycle.rs", "FencedCompanyLifecycleReadRequest"), record_descriptor("live_runtime_company_lifecycle.rs", "CompanyLifecycleSnapshotReadResult")),
    102: (record_descriptor("live_runtime_economy_company_projection.rs", "ProjectionRequest"), record_descriptor("live_runtime_economy_company_projection.rs", "ProjectionResponse")),
    103: (record_descriptor("live_runtime_market_price_transition.rs", "TransitionRequest"), record_descriptor("live_runtime_market_price_transition.rs", "TransitionResponse")),
    104: (record_descriptor("live_runtime_market_day_open_quote.rs", "QuoteRequest"), record_descriptor("live_runtime_market_day_open_quote.rs", "QuoteResponse")),
    105: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    106: (record_descriptor("live_runtime_industry_disruption_valuation.rs", "RequestJson"), record_descriptor("live_runtime_industry_disruption_valuation.rs", "Response")),
    107: (record_descriptor("live_runtime_market_lane_transition.rs", "RequestJson"), record_descriptor("live_runtime_market_lane_transition.rs", "Response")),
    108: (record_descriptor("live_runtime_fill_impact_transition.rs", "Request"), record_descriptor("live_runtime_fill_impact_transition.rs", "Response")),
    109: (record_descriptor("live_runtime_fill_market_state_transition.rs", "Request"), record_descriptor("live_runtime_fill_market_state_transition.rs", "Response")),
    110: (record_descriptor("live_runtime_company_catalog_lifecycle_migration.rs", "Request"), record_descriptor("live_runtime_company_catalog_lifecycle_migration.rs", "Response")),
    111: (record_descriptor("live_runtime_market_lane_set_transition.rs", "RequestJson"), record_descriptor("live_runtime_market_lane_set_transition.rs", "Response")),
    112: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_runtime_handle.rs", "EmptyTypedResult")),
    113: (record_descriptor("live_runtime_runtime_composition_identity.rs", "RequestJson"), record_descriptor("live_runtime_runtime_composition_identity.rs", "Response")),
    114: (
        record_descriptor("host_runtime_bootstrap.rs", "BootstrapRequestDto"),
        record_descriptor("live_runtime_handle.rs", "BootstrapHostRuntimeResult"),
    ),
    115: (
        record_descriptor("live_runtime_host_view.rs", "HostViewRequest"),
        record_descriptor("live_runtime_host_view.rs", "HostViewResultModel"),
    ),
    116: (record_descriptor("live_runtime_company_day.rs", "FencedCompanyDayRequest"), record_descriptor("live_runtime_company_day.rs", "CompanyDayResult")),
    117: (record_descriptor("live_runtime_market_advance.rs", "AdvanceMarketSessionRequest"), record_descriptor("live_runtime_market_advance.rs", "AdvanceMarketSessionResult")),
    118: (record_descriptor("live_runtime_termination.rs", "TerminationCommandRequest"), record_descriptor("live_runtime_termination.rs", "TerminationCommandResult")),
    119: (record_descriptor("live_runtime_termination.rs", "ReadTerminationStateRequest"), record_descriptor("live_runtime_termination.rs", "TerminationStateResult")),
    120: (record_descriptor("live_runtime_handle.rs", "EmptyTypedRequest"), record_descriptor("live_committed_snapshot.rs", "CommittedSnapshotExportResult")),
    121: (record_descriptor("live_committed_snapshot.rs", "RestoreCommittedSnapshotRequest"), record_descriptor("live_committed_snapshot.rs", "RestoreCommittedSnapshotResult")),
    122: (record_descriptor("live_runtime_host_snapshot.rs", "HostRuntimeSnapshotRequest"), record_descriptor("live_runtime_host_snapshot.rs", "HostRuntimeSnapshotResult")),
    123: (record_descriptor("live_runtime_termination.rs", "ExecuteNpcTerminationRequest"), record_descriptor("live_runtime_termination.rs", "ExecuteNpcTerminationResult")),
    124: (record_descriptor("live_runtime_host_snapshot.rs", "HostRuntimePriceHistoryRequest"), record_descriptor("live_runtime_host_snapshot.rs", "HostRuntimePriceHistoryResult")),
    125: (record_descriptor("live_runtime_wallet_short_transaction.rs", "WalletShortTransactionRequest"), record_descriptor("live_runtime_wallet_short_transaction.rs", "WalletShortTransactionResult")),
    126: (record_descriptor("live_runtime_npc_equity_bootstrap_plan.rs", "Request"), record_descriptor("live_runtime_npc_equity_bootstrap_plan.rs", "Response")),
    127: (record_descriptor("live_runtime_wallet_credit_limit_policy.rs", "ResolveRequest"), record_descriptor("live_runtime_wallet_credit_limit_policy.rs", "ResolveResponse")),
    128: (record_descriptor("live_runtime_wallet_credit_limit_policy.rs", "EvaluateRequest"), record_descriptor("live_runtime_wallet_credit_limit_policy.rs", "EvaluateResponse")),
    129: (
        manual_descriptor("operation: SxbPlayerSettingsOperationV1; settings: SxbMergedPlayerSettingsInputV1;"),
        manual_descriptor("envelope: SxbPlayerSettingsEnvelopeResultV1;"),
    ),
    130: (
        record_descriptor("live_runtime_campaign_start_configuration.rs", "CampaignStartConfigurationRequest"),
        record_descriptor("live_runtime_campaign_start_configuration.rs", "Response"),
    ),
    131: (record_descriptor("live_runtime_public_market_signal_sources.rs", "Request"), record_descriptor("live_runtime_public_market_signal_sources.rs", "Response")),
    132: (record_descriptor("live_runtime_public_events.rs", "RecordPublicEventRequest"), record_descriptor("live_runtime_public_events.rs", "PublicEventRecordResult")),
    133: (record_descriptor("live_runtime_public_events.rs", "ReadPublicEventsRequest"), record_descriptor("live_runtime_public_events.rs", "PublicEventsReadResult")),
    134: (record_descriptor("live_runtime_cash_order_ticket_factory.rs", "Request"), record_descriptor("live_runtime_cash_order_ticket_factory.rs", "Response")),
    135: (record_descriptor("live_runtime_price_chart_calculations.rs", "Request"), record_descriptor("live_runtime_price_chart_calculations.rs", "Response")),
    136: (record_descriptor("live_runtime_price_chart_projections.rs", "Request"), record_descriptor("live_runtime_price_chart_projections.rs", "Response")),
    137: (record_descriptor("live_runtime_participant_market_bootstrap.rs", "BootstrapRequest"), record_descriptor("live_runtime_participant_market_bootstrap.rs", "BootstrapResponse")),
    138: (record_descriptor("live_runtime_economy_observation_assembly.rs", "Request"), record_descriptor("live_runtime_economy_observation_assembly.rs", "Response")),
    139: (record_descriptor("live_runtime_production_public_signal_assembly.rs", "Request"), record_descriptor("live_runtime_public_market_signal_sources.rs", "Response")),
    140: (record_descriptor("live_runtime_diagnostic_report.rs", "Request"), record_descriptor("live_runtime_diagnostic_report.rs", "Response")),
    141: (record_descriptor("live_runtime_participant_derived_tick.rs", "DerivedTickRequest"), record_descriptor("live_runtime_participant_derived_tick.rs", "DerivedTickResponse")),
    142: (record_descriptor("live_runtime_market_performance_period_profile.rs", "PeriodProfileRequest"), record_descriptor("live_runtime_market_performance_period_profile.rs", "PeriodProfileResult")),
    143: (record_descriptor("live_runtime_order_ticket_quantity.rs", "OrderTicketQuantityRequest"), record_descriptor("live_runtime_order_ticket_quantity.rs", "OrderTicketQuantityResponse")),
    144: (record_descriptor("live_runtime_diagnostics.rs", "OpenRequest"), record_descriptor("live_runtime_diagnostics.rs", "OpenDiagnosticSessionResult")),
    145: (record_descriptor("live_runtime_diagnostics.rs", "CaptureRequest"), record_descriptor("live_runtime_diagnostics.rs", "CaptureDiagnosticIncidentResult")),
    146: (record_descriptor("live_runtime_diagnostics.rs", "FlushRequest"), record_descriptor("live_runtime_diagnostics.rs", "FlushDiagnosticSessionResult")),
    147: (record_descriptor("live_runtime_diagnostics.rs", "FlushRequest"), record_descriptor("live_runtime_diagnostics.rs", "CloseDiagnosticSessionResult")),
    148: (record_descriptor("live_runtime_session_market.rs", "ProjectionRequest"), record_descriptor("live_runtime_session_market.rs", "ProjectionResult")),
    149: (record_descriptor("live_runtime_session_workstation.rs", "WorkstationContextRequest"), record_descriptor("live_runtime_session_workstation.rs", "WorkstationContextResult")),
    150: (record_descriptor("live_runtime_session_presenter.rs", "PresenterRequest"), record_descriptor("live_runtime_session_presenter.rs", "ProjectionResult")),
    151: (record_descriptor("live_runtime_day_end.rs", "RuntimeDayEndRequest"), record_descriptor("live_runtime_day_end.rs", "RuntimeDayEndResponse")),
    152: (record_descriptor("live_runtime_wallet_observation.rs", "WalletObservationRequest"), record_descriptor("live_runtime_wallet_observation.rs", "WalletObservationResponse")),
    153: (record_descriptor("live_runtime_company_news_archive.rs", "ArchiveRequest"), record_descriptor("live_runtime_company_news_archive.rs", "ArchiveResponse")),
    154: (record_descriptor("live_runtime_market_order_risk.rs", "Request"), record_descriptor("live_runtime_market_order_risk.rs", "Response")),
    155: (record_descriptor("live_runtime_company_economy_equity_closure.rs", "Request"), record_descriptor("live_runtime_company_economy_equity_closure.rs", "Response")),
    156: (record_descriptor("live_runtime_contract_closure.rs", "Request"), record_descriptor("live_runtime_contract_closure.rs", "Response")),
    157: (
        manual_descriptor("merged_settings_json: string;"),
        manual_descriptor(
            "schema_version: uint;\n"
            "  status: string;\n"
            "  diagnostic_code: string;\n"
            "  settings: SxbMergedPlayerSettingsInputV1;\n"
            "  campaign_start_valid: bool;\n"
            "  campaign_start_diagnostic_code: string;\n"
            "  has_wallet_extend_credit_limit: bool;\n"
            "  wallet_extend_credit_limit: bool;"
        ),
    ),
    158: (
        record_descriptor("live_runtime_market_dataset.rs", "RecordMarketDatasetRequest"),
        record_descriptor("live_runtime_market_dataset.rs", "RecordMarketDatasetResult"),
    ),
    159: (
        record_descriptor("live_runtime_host_snapshot.rs", "ReadCompanyObservationContextRequest"),
        record_descriptor("live_runtime_host_snapshot.rs", "ReadCompanyObservationContextResult"),
    ),
    160: (
        record_descriptor("live_runtime_host_snapshot.rs", "ReadMarketDayOpenCarryRequest"),
        record_descriptor("live_runtime_host_snapshot.rs", "ReadMarketDayOpenCarryResult"),
    ),
    161: (
        record_descriptor("live_runtime_host_snapshot.rs", "ReadCompanyNewsArchiveRequest"),
        record_descriptor("live_runtime_host_snapshot.rs", "ReadCompanyNewsArchiveResult"),
    ),
    162: (
        record_descriptor("live_runtime_company_catalog_sync.rs", "FencedCompanyCatalogSyncRequest"),
        record_descriptor("live_runtime_company_catalog_sync.rs", "CompanyCatalogSyncResult"),
    ),
}

# These are filled in as the schema generator discovers actual tagged request/result shapes.
MANUAL_EXTRA_ENUMS: list[str] = []


class SchemaGenerator:
    def __init__(self) -> None:
        self.included: dict[int, Record] = {}
        self.errors: list[str] = []
        self.pending: list[Record] = list(ABI_RECORDS)

    def include_record(self, record: Record) -> None:
        if id(record) in self.included:
            return
        self.included[id(record)] = record
        if record.kind == "struct":
            for _, field_type, _ in record.fields:
                self.collect_type(parse_type(field_type), record)
        else:
            for variant_name in record.variants:
                for _, field_type, _ in record.variant_fields.get(variant_name, []):
                    self.collect_type(parse_type(field_type), record)

    def collect_type(self, type_ref: TypeRef, context: Record) -> None:
        if type_ref.kind == "named":
            name = type_ref.name
            if name == "RawValue":
                return
            if name in MANUAL_TYPE_FBS or name in MANUAL_ENUMS or name == "DividendPositionSnapshotV1":
                return
            target = resolve_named(name, context)
            if target is None:
                self.errors.append(
                    f"{context.path.name}:{context.name} unresolved type {name}"
                )
                return
            self.include_record(target)
        for arg in type_ref.args:
            self.collect_type(arg, context)

    def fbs_type(self, type_ref: TypeRef, context: Record, for_vector: bool = False) -> str:
        scalar = fbs_scalar(type_ref.kind)
        if scalar:
            return scalar
        if type_ref.kind == "wrap":
            return self.fbs_type(type_ref.args[0], context, for_vector)
        if type_ref.kind == "named":
            if type_ref.name in MANUAL_TYPE_FBS:
                return MANUAL_TYPE_FBS[type_ref.name]
            if type_ref.name == "Diagnostic":
                return "string"
            if type_ref.name == "DividendPositionSnapshotV1":
                return "SxbDividendPositionSnapshotV1"
            if type_ref.name in MANUAL_ENUMS:
                return f"Sxb{type_ref.name}V1"
            target = resolve_named(type_ref.name, context)
            if target is None:
                raise ValueError(f"{context.path.name}:{context.name} unresolved {type_ref.name}")
            if target.kind == "enum" and not any(target.variant_fields.values()):
                return target.table_name.replace("Sxb", "SxbEnum").replace("V1V1", "V1")
            return target.table_name
        raise ValueError(
            f"{context.path.name}:{context.name} unsupported field type {type_ref}"
        )

    def generate(self) -> str:
        lines: list[str] = [
            "namespace sxb.protocol;",
            "",
            'file_identifier "SXPB";',
            'file_extension "sxpb";',
            "",
            "enum MessageKind : ushort { Handshake = 1, SmallFrame = 2, PayloadFragment = 3, ReadOnlyMarketQuote = 4 }",
            "enum OperationOrigin : ubyte { UNSPECIFIED = 0, LOAD = 1, UI_CLICK = 2, TICK = 3, WALLET = 4, FEE = 5, TIME_RATE_CHANGE = 6, DIVIDEND = 7, SETTLEMENT = 8, SAVE = 9, OBSERVER = 10, MONTHLY_REPORT = 11, RESTART = 12 }",
            "enum ErrorSeverity : ubyte { UNSPECIFIED = 0, ERROR = 1, CRITICAL = 2 }",
            "enum ErrorRecoverability : ubyte { UNSPECIFIED = 0, RECOVERABLE = 1, RECOVERY_REQUIRED = 2, FATAL = 3 }",
            "enum FrameDirection : ubyte { Request = 0, Response = 1 }",
        ]
        statuses = self.collect_live_statuses()
        lines.append(
            "enum LiveStatus : ushort { "
            + ", ".join(
                f"{status} = {index}" for index, status in enumerate(["UNSPECIFIED", *statuses])
            )
            + " }"
        )
        lines.append(
            "enum LiveOperation : ushort { "
            + ", ".join(f"{OP_NAMES[code]} = {code}" for code in sorted(OP_NAMES))
            + " }"
        )
        lines.append("")
        for record in ABI_RECORDS:
            if record.path.name in SKIP_FILES:
                continue
            if (record.path.name, record.name) in SKIP_TABLES:
                continue
            if not record.serializable:
                continue
            self.include_record(record)
        for code, descriptors in OP_BINDINGS.items():
            if code not in OP_NAMES:
                continue
            for descriptor in descriptors:
                if descriptor[0] == "record":
                    self.include_record(
                        self.find_record(descriptor[1], descriptor[2])
                    )
        if self.errors:
            raise RuntimeError("\n".join(sorted(set(self.errors))))
        enum_records = [
            record
            for record in self.included.values()
            if record.kind == "enum" and not any(record.variant_fields.values())
        ]
        for record in sorted(enum_records, key=lambda item: item.table_name):
            enum_name = record.table_name.replace("Sxb", "SxbEnum")
            values = ", ".join(
                f"{variant} = {index}" for index, variant in enumerate(record.variants)
            )
            lines.append(f"enum {enum_name} : ubyte {{ {values} }}")
        if enum_records:
            lines.append("")
        for name, declaration in MANUAL_ENUM_FBS.items():
            lines.append(declaration)
        lines.append("")
        lines.extend(MANUAL_EXTRA_ENUMS)
        lines.extend(MANUAL_EXTRA_TABLES)
        lines.append("")
        for record in sorted(self.included.values(), key=lambda item: item.table_name):
            if record.kind == "struct":
                self.emit_struct(lines, record)
            elif any(record.variant_fields.values()):
                self.emit_tagged_enum_table(lines, record)
        for name in sorted(getattr(self, "wrappers", {})):
            lines.append(self.wrappers[name])
        request_tables: list[str] = []
        result_tables: list[str] = []
        for code in sorted(OP_BINDINGS):
            if code not in OP_NAMES:
                continue
            request_descriptor, result_descriptor = OP_BINDINGS[code]
            request_name = self.emit_operation_table(
                lines, code, "Request", request_descriptor, strip_common=False
            )
            result_name = self.emit_operation_table(
                lines, code, "Result", result_descriptor, strip_common=True
            )
            request_tables.append(request_name)
            result_tables.append(result_name)
        request_tables = list(dict.fromkeys(request_tables))
        result_tables = list(dict.fromkeys(result_tables))
        request_split = 110
        result_split = 110
        lines.extend(
            [
                "union OperationRequestLow {",
                "  " + ", ".join(request_tables[:request_split]),
                "}",
                "",
                "union OperationRequestHigh {",
                "  " + ", ".join(request_tables[request_split:]),
                "}",
                "",
                "union OperationResultLow {",
                "  " + ", ".join(result_tables[:result_split]),
                "}",
                "",
                "union OperationResultHigh {",
                "  " + ", ".join(result_tables[result_split:]),
                "}",
                "",
                "table OperationContextV1 {",
                "  schema_version: uint;",
                "  origin: OperationOrigin;",
                "  operation_id: string;",
                "  attempt_number: uint;",
                "  attempt_id: string;",
                "  incident_id: string;",
                "}",
                "",
                "table ErrorContractV1 {",
                "  severity: ErrorSeverity;",
                "  recoverability: ErrorRecoverability;",
                "  retryable: bool;",
                "  player_message_key: string;",
                "  operation_id: string;",
                "  domain_reason_code: string;",
                "}",
                "",
                "table ObservationV1 {",
                "  sequence: ulong;",
                "  generation: string;",
                "  day_id: ulong;",
                "  tick: ulong;",
                "  ledger_tick: ulong;",
                "  state_hash: string;",
                "}",
                "",
                "table RequestEnvelopeV1 {",
                "  schema_version: uint = 1;",
                "  operation: LiveOperation;",
                "  operation_context: OperationContextV1;",
                "  diagnostic_session_handle_id: ulong;",
                "  body: OperationRequestLow;",
                "  high_body: OperationRequestHigh;",
                "}",
                "",
                "table ResponseEnvelopeV1 {",
                "  schema_version: uint = 1;",
                "  operation: LiveOperation;",
                "  status: LiveStatus;",
                "  diagnostic_code: string;",
                "  diagnostic: string;",
                "  has_handle_id: bool;",
                "  handle_id: ulong;",
                "  observation: ObservationV1;",
                "  result: OperationResultLow;",
                "  high_result: OperationResultHigh;",
                "  error_contract: ErrorContractV1;",
                "  operation_context: OperationContextV1;",
                "}",
                "",
                "table HandshakeV1 {",
                "  abi_version: uint;",
                "  core_version: uint;",
                "  build_id: string;",
                "  schema_version: ushort;",
                "  min_supported_schema_version: ushort;",
                "  max_supported_schema_version: ushort;",
                "  protocol_fingerprint: [ubyte];",
                "}",
                "",
                "union SmallFrameBody { RequestEnvelopeV1, ResponseEnvelopeV1 }",
                "",
                "table SmallFrameV1 {",
                "  message_id: ulong;",
                "  correlation_id: ulong;",
                "  kind: ushort;",
                "  flags: ushort;",
                "  operation: LiveOperation;",
                "  direction: FrameDirection;",
                "  schema_version: uint = 1;",
                "  body: SmallFrameBody;",
                "}",
                "",
                "table PayloadFragmentV1 {",
                "  transfer_id: string;",
                "  total_bytes: ulong;",
                "  payload_offset: ulong;",
                "  chunk_index: uint;",
                "  chunk_count: uint;",
                "  payload_sha256: [ubyte];",
                "  chunk: [ubyte];",
                "  operation: LiveOperation;",
                "  direction: FrameDirection;",
                "  schema_version: uint = 1;",
                "}",
                "",
                "// Every operation has a typed request/result table, including empty rejected paths.",
                "",
                "table ReadOnlyMarketQuoteV1 {",
                "  instrument_id: string;",
                "  game_day: uint;",
                "  state_generation: ulong;",
                "  best_bid_minor_units: long;",
                "  best_ask_minor_units: long;",
                "  last_price_minor_units: long;",
                "  quote_hash: [ubyte];",
                "}",
                "",
                "table ProtocolStringEntryV1 { key: string; value: string; }",
                "",
                "union MessageBody { HandshakeV1, SmallFrameV1, PayloadFragmentV1, ReadOnlyMarketQuoteV1 }",
                "table ProtocolEnvelope { body: MessageBody; }",
                "root_type ProtocolEnvelope;",
                "",
            ]
        )
        while lines and not lines[-1]:
            lines.pop()
        return "\n".join(lines) + "\n"

    def collect_live_statuses(self) -> list[str]:
        names = {
            "INITIALIZED",
            "RESTORED",
            "PREVIEWED",
            "APPLIED",
            "REPLAYED",
            "DEFERRED",
            "REJECTED",
            "UNCHANGED",
            "SNAPSHOT",
            "COMMITTED_SNAPSHOT",
            "CLOSED",
            "ERROR",
            "INVALID_INPUT",
            "PROJECTED",
            "FORMATTED",
            "CALCULATED",
            "RESOLVED",
            "CLASSIFIED",
            "ASSEMBLED",
            "BOOTSTRAPPED",
            "COMMITTED_HOST_VIEW",
            "COMPANY_DAY_RESULT",
        }
        status_enum = re.search(
            r"enum\s+LiveStatus\s*:\s*ushort\s*\{(.*?)\}",
            PROTOCOL_SCHEMA.read_text(encoding="utf-8"),
            flags=re.S,
        )
        if status_enum is not None:
            for item in re.findall(r"\b[A-Z][A-Z0-9_]*\b", status_enum.group(1)):
                names.add(item)
        for path in ABI_SRC.glob("*.rs"):
            raw = path.read_text(encoding="utf-8")
            match = re.search(r"(?m)^#\[cfg\(test\)\]\s*\n\s*mod tests\b", raw)
            text = raw[:match.start()] if match else raw
            names.update(re.findall(r'status\s*[:=!]+\s*"([A-Z][A-Z0-9_]*)"', text))
        names.discard("UNSPECIFIED")
        return sorted(names)

    def find_record(self, file: str, name: str) -> Record:
        for record in ALL_RECORDS:
            if record.path.name == file and record.name == name and record.serializable:
                return record
        raise KeyError(f"record {file}:{name} is missing")

    def emit_operation_table(
        self,
        lines: list[str],
        code: int,
        suffix: str,
        descriptor: tuple,
        *,
        strip_common: bool,
    ) -> str:
        name = op_table_name(code, suffix)
        kind = descriptor[0]
        if kind == "record":
            _, file, record_name, _strip = descriptor
            record = self.find_record(file, record_name)
            self.include_record(record)
            lines.append(f"table {name} {{")
            if record.kind == "struct":
                business_status = (
                    record.path.name == "live_runtime_dividends.rs"
                    and record.name == "DividendCommandResult"
                )
                for field_name, field_type, _ in record.fields:
                    if strip_common and field_name in {
                        "schema_version",
                        "diagnostic_code",
                        "diagnostic",
                    }:
                        continue
                    if strip_common and field_name == "status" and not business_status:
                        continue
                    self.emit_field(lines, field_name, parse_type(field_type), record)
            else:
                lines.append(f"  tag: {record.table_name}KindV1;")
                variant_names = variant_generated_fields(record)
                seen: set[str] = set()
                for variant in record.variants:
                    for field_name, field_type, _ in record.variant_fields.get(variant, []):
                        emitted_name = variant_names[(variant, field_name)]
                        if emitted_name in seen or emitted_name == "operation":
                            continue
                        seen.add(emitted_name)
                        self.emit_field(
                            lines, emitted_name, parse_type(field_type), record
                        )
            lines.append("}")
            lines.append("")
            return name
        if kind == "table":
            lines.append(f"table {name} {{ payload: {descriptor[1]}; }}")
            lines.append("")
            return name
        if kind == "manual":
            manual_fields = descriptor[1]
            if manual_fields:
                lines.append(f"table {name} {{")
                lines.extend("  " + line for line in manual_fields.splitlines())
                lines.append("}")
            else:
                lines.append(f"table {name} {{}}")
            lines.append("")
            return name
        raise ValueError(f"unknown descriptor {descriptor}")

    def emit_struct(self, lines: list[str], record: Record) -> None:
        lines.append(f"table {record.table_name} {{")
        for field_name, field_type, _ in record.fields:
            self.emit_field(lines, field_name, parse_type(field_type), record)
        lines.append("}")
        lines.append("")

    def emit_tagged_enum_table(self, lines: list[str], record: Record) -> None:
        kinds = ", ".join(
            f"{variant} = {index}" for index, variant in enumerate(record.variants)
        )
        lines.append(f"enum {record.table_name}KindV1 : ubyte {{ {kinds} }}")
        lines.append(f"table {record.table_name} {{")
        lines.append(f"  kind: {record.table_name}KindV1;")
        variant_names = variant_generated_fields(record)
        seen: set[str] = set()
        for variant in record.variants:
            for field_name, field_type, _ in record.variant_fields.get(variant, []):
                emitted_name = variant_names[(variant, field_name)]
                if emitted_name in seen:
                    continue
                seen.add(emitted_name)
                self.emit_field(lines, emitted_name, parse_type(field_type), record)
        lines.append("}")
        lines.append("")

    def emit_field(
        self, lines: list[str], field_name: str, type_ref: TypeRef, context: Record
    ) -> None:
        if field_name.endswith("_json"):
            override = JSON_FIELD_OVERRIDES.get((context.table_name, field_name))
            if override is not None:
                target_field, target_type = override
                lines.append(f"  {target_field}: {target_type};")
                return
            renamed = JSON_FIELD_RENAMES.get(
                field_name,
                field_name.removesuffix("_json") + "_snapshot",
            )
            lines.append(f"  {renamed}: [ubyte];")
            return
        if type_ref.kind == "option":
            inner = type_ref.args[0]
            if inner.kind == "nullable":
                lines.append(f"  has_{field_name}: bool;")
                lines.append(f"  {field_name}_is_null: bool;")
                self.emit_non_option(lines, field_name, inner.args[0], context)
            elif inner.kind == "named":
                target = resolve_named(inner.name, context)
                scalar_named = (
                    inner.name in MANUAL_TYPE_FBS
                    or (
                        target is not None
                        and target.kind == "enum"
                        and not any(target.variant_fields.values())
                    )
                )
                if scalar_named:
                    lines.append(f"  has_{field_name}: bool;")
                    self.emit_non_option(lines, field_name, inner, context)
                else:
                    self.emit_non_option(lines, field_name, inner, context)
            elif inner.kind in {"string", "vec", "map", "set", "wrap"}:
                self.emit_non_option(lines, field_name, inner, context)
            else:
                lines.append(f"  has_{field_name}: bool;")
                self.emit_non_option(lines, field_name, inner, context)
            return
        if type_ref.kind == "nullable":
            lines.append(f"  has_{field_name}: bool;")
            lines.append(f"  {field_name}_is_null: bool;")
            self.emit_non_option(lines, field_name, type_ref.args[0], context)
            return
        self.emit_non_option(lines, field_name, type_ref, context)

    def emit_non_option(
        self, lines: list[str], field_name: str, type_ref: TypeRef, context: Record
    ) -> None:
        if type_ref.kind == "wrap":
            self.emit_non_option(lines, field_name, type_ref.args[0], context)
            return
        if type_ref.kind == "vec":
            item = type_ref.args[0]
            if item.kind == "option":
                wrapper = self.ensure_optional_wrapper(item.args[0], context)
                lines.append(f"  {field_name}: [{wrapper}];")
            else:
                lines.append(
                    f"  {field_name}: [{self.fbs_type(item, context, for_vector=True)}];"
                )
            return
        if type_ref.kind == "map":
            key, value = type_ref.args
            if key.kind != "string":
                raise ValueError(f"unsupported map key in {context.name}.{field_name}: {key}")
            wrapper = self.ensure_map_entry(value, context)
            lines.append(f"  {field_name}: [{wrapper}];")
            return
        if type_ref.kind == "set":
            item = type_ref.args[0]
            lines.append(
                f"  {field_name}: [{self.fbs_type(item, context, for_vector=True)}];"
            )
            return
        if type_ref.kind == "array":
            item = type_ref.args[0]
            lines.append(f"  {field_name}: [{self.fbs_type(item, context, for_vector=True)}];")
            return
        if type_ref.kind == "tuple":
            wrapper = self.ensure_tuple_wrapper(type_ref, context)
            lines.append(f"  {field_name}: {wrapper};")
            return
        lines.append(f"  {field_name}: {self.fbs_type(type_ref, context)};")

    def ensure_optional_wrapper(self, inner: TypeRef, context: Record) -> str:
        # Generated in a later pass; record names are deterministic.
        value_type = self.wrapper_value_type(inner, context)
        wrapper = f"SxbOptional{self.wrapper_type_suffix(inner, context)}V1"
        self._register_wrapper(
            wrapper,
            f"table {wrapper} {{ has_value: bool; value: {self.wrapper_value_type(inner, context)}; }}",
        )
        return wrapper

    def ensure_map_entry(self, value: TypeRef, context: Record) -> str:
        value_type = self.wrapper_value_type(value, context)
        wrapper = f"SxbMapEntry{self.wrapper_type_suffix(value, context)}V1"
        self._register_wrapper(
            wrapper,
            f"table {wrapper} {{ key: string; value: {self.wrapper_value_type(value, context)}; }}",
        )
        return wrapper

    def ensure_tuple_wrapper(self, type_ref: TypeRef, context: Record) -> str:
        types = [self.wrapper_value_type(arg, context) for arg in type_ref.args]
        suffix = "".join(self.type_name_suffix(item) for item in types)
        wrapper = f"SxbTuple{suffix}V1"
        fields = " ".join(f"v{index}: {item};" for index, item in enumerate(types))
        self._register_wrapper(wrapper, f"table {wrapper} {{ {fields} }}")
        return wrapper

    @staticmethod
    def type_name_suffix(value_type: str) -> str:
        cleaned = value_type.replace("Sxb", "").replace("V1", "")
        parts = re.findall(r"[A-Za-z0-9]+", cleaned)
        return "".join(part[:1].upper() + part[1:] for part in parts) or "Value"

    def wrapper_type_suffix(self, type_ref: TypeRef, context: Record) -> str:
        if type_ref.kind == "wrap":
            return self.wrapper_type_suffix(type_ref.args[0], context)
        if type_ref.kind == "vec":
            return "Array" + self.wrapper_type_suffix(type_ref.args[0], context)
        if type_ref.kind == "map":
            return (
                "Map"
                + self.wrapper_type_suffix(type_ref.args[0], context)
                + self.wrapper_type_suffix(type_ref.args[1], context)
            )
        if type_ref.kind == "option":
            return "Optional" + self.wrapper_type_suffix(type_ref.args[0], context)
        if type_ref.kind == "set":
            return "Set" + self.wrapper_type_suffix(type_ref.args[0], context)
        return self.type_name_suffix(self.wrapper_value_type(type_ref, context))

    def wrapper_value_type(self, type_ref: TypeRef, context: Record) -> str:
        if type_ref.kind == "wrap":
            return self.wrapper_value_type(type_ref.args[0], context)
        if type_ref.kind == "vec":
            return f"[{self.wrapper_value_type(type_ref.args[0], context)}]"
        return self.fbs_type(type_ref, context, for_vector=True)

    def _register_wrapper(self, name: str, declaration: str) -> None:
        if not hasattr(self, "wrappers"):
            self.wrappers = {}
        self.wrappers.setdefault(name, declaration)


def split_generics(body: str) -> list[str]:
    return split_top_level(body)


def parse_type(text: str) -> TypeRef:
    text = text.strip()
    text = re.sub(r"^&(?:'[A-Za-z_][A-Za-z0-9_]*\s+)?(?:mut\s+)?", "", text)
    text = re.sub(r"\s+", " ", text)
    if text.startswith("["):
        match = re.match(r"^\[(.+);\s*(\d+)\]$", text)
        if match:
            return TypeRef("array", name=match.group(2), args=(parse_type(match.group(1)),))
        if text.endswith("]"):
            return TypeRef("vec", args=(parse_type(text[1:-1]),))
    if text.startswith("("):
        if not text.endswith(")"):
            return TypeRef("unknown", text)
        return TypeRef("tuple", args=tuple(parse_type(p) for p in split_generics(text[1:-1])))
    if text in {"bool"}:
        return TypeRef("bool")
    if text in {"u8"}:
        return TypeRef("u8")
    if text in {"u16"}:
        return TypeRef("u16")
    if text in {"u32"}:
        return TypeRef("u32")
    if text in {"u64", "usize"}:
        return TypeRef("u64")
    if text in {"i8"}:
        return TypeRef("i8")
    if text in {"i16"}:
        return TypeRef("i16")
    if text in {"i32"}:
        return TypeRef("i32")
    if text in {"i64", "isize"}:
        return TypeRef("i64")
    if text in {"f32"}:
        return TypeRef("f32")
    if text in {"f64"}:
        return TypeRef("f64")
    if text in {"String", "str"}:
        return TypeRef("string")
    match = re.match(r"^([A-Za-z_][A-Za-z0-9_:]*)(?:<(.*)>)?$", text)
    if not match:
        return TypeRef("unknown", text)
    raw_name = match.group(1)
    name = raw_name.split("::")[-1]
    args = tuple(parse_type(part) for part in split_generics(match.group(2) or ""))
    if name == "Option":
        return TypeRef("option", args=args)
    if name in {"Vec", "VecDeque"}:
        return TypeRef("vec", args=args)
    if name in {"BTreeMap", "HashMap"}:
        return TypeRef("map", args=args)
    if name in {"Box", "Arc", "Weak"}:
        return TypeRef("wrap", name=name, args=args)
    if name == "Cow":
        return TypeRef("wrap", name=name, args=args[1:])
    if name in {"PresentNullable", "Nullable", "RequiredNullable"}:
        return TypeRef("nullable", name=name, args=args)
    if name in {"BTreeSet", "HashSet"}:
        return TypeRef("set", args=args)
    return TypeRef("named", name=name)


def variant_generated_fields(record: Record) -> dict[tuple[str, str], str]:
    used: dict[str, set[str]] = defaultdict(set)
    for variant in record.variants:
        for field_name, field_type, _ in record.variant_fields.get(variant, []):
            used[field_name].add(re.sub(r"\s+", "", field_type))
    result: dict[tuple[str, str], str] = {}
    for variant in record.variants:
        variant_prefix = re.sub(r"(?<!^)(?=[A-Z])", "_", variant).lower()
        for field_name, _, _ in record.variant_fields.get(variant, []):
            if len(used[field_name]) > 1 or field_name == "kind":
                result[(variant, field_name)] = f"{variant_prefix}_{field_name}"
            else:
                result[(variant, field_name)] = field_name
    return result


def collect_ids(type_ref: TypeRef) -> list[str]:
    result = []
    if type_ref.kind == "named":
        result.append(type_ref.name)
    for arg in type_ref.args:
        result.extend(collect_ids(arg))
    return result


if __name__ == "__main__":
    if "--emit" in sys.argv:
        generator = SchemaGenerator()
        try:
            schema = generator.generate()
        except Exception as error:
            print(error, file=sys.stderr)
            raise
        output_index = sys.argv.index("--emit") + 1
        output = Path(sys.argv[output_index]) if output_index < len(sys.argv) else None
        if output:
            output.write_text(schema, encoding="utf-8", newline="\n")
            print(f"wrote {output} ({len(schema.splitlines())} lines)")
        else:
            sys.stdout.write(schema)
        raise SystemExit(0)
    abi = parse_crate("sxb-abi")
    print("abi records", len(abi))
    for record in abi:
        if record.serializable:
            if record.kind == "enum":
                print("ENUM", record.path.name, record.name, record.variants)
            else:
                print("TABLE", record.path.name, record.name, len(record.fields))
    if "--unresolved" in sys.argv:
        all_records = abi[:]
        for crate in [
            "sxb-application",
            "sxb-corporate",
            "sxb-funds",
            "sxb-ledger",
            "sxb-market",
            "sxb-orders",
            "sxb-positions",
            "sxb-products",
            "sxb-risk",
            "sxb-settlement",
            "sxb-short",
            "sxb-types",
        ]:
            all_records.extend(parse_crate(crate))
        by_name = defaultdict(list)
        for rec in all_records:
            if rec.serializable and "<" not in rec.generics:
                by_name[rec.name].append(rec)
        unresolved = defaultdict(set)
        for rec in [r for r in abi if r.serializable]:
            for field_name, field_type, _ in rec.fields:
                parsed = parse_type(field_type)
                for name in collect_ids(parsed):
                    local = any(x.name == name for x in abi if x.path == rec.path)
                    same_crate = [x for x in all_records if x.crate == rec.crate and x.name == name and x.serializable]
                    if local or len(same_crate) == 1 or len(by_name.get(name, [])) == 1:
                        continue
                    unresolved[name].add(f"{rec.path.name}:{rec.name}.{field_name}: {field_type}")
        for name in sorted(unresolved):
            print("UNRESOLVED", name)
            for sample in sorted(unresolved[name])[:4]:
                print("   ", sample)
