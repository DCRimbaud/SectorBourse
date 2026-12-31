from __future__ import annotations

import re
import sys
from collections import defaultdict
from pathlib import Path

import derive_schema as schema


PROTOCOL_ROOT = Path(__file__).resolve().parent
SECTOR_ROOT = PROTOCOL_ROOT.parent
WORKSPACE = SECTOR_ROOT / "rust" / "crates"
CHECK_MODE = "--check" in sys.argv[1:]
POSITIONAL_ARGUMENTS = [argument for argument in sys.argv[1:] if argument != "--check"]
GENERATED_RUST = Path(POSITIONAL_ARGUMENTS[0]).resolve() if POSITIONAL_ARGUMENTS else (
    WORKSPACE / "sxb-protocol" / "src" / "generated" / "sxb_protocol_generated.rs"
)
ABI_ROOT = WORKSPACE / "sxb-abi" / "src"
APPLICATION_ROOT = WORKSPACE / "sxb-application" / "src"


def snake(name: str) -> str:
    name = name.replace("V1", "")
    return re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()


def parse_generated_structs(text: str) -> dict[str, list[tuple[str, str]]]:
    result: dict[str, list[tuple[str, str]]] = {}
    for match in re.finditer(r"(?m)^\s*pub struct (\w+T) \{\n(.*?)^\s*\}", text, re.S):
        fields: list[tuple[str, str]] = []
        for line in match.group(2).splitlines():
            field = re.match(r"\s*pub ([A-Za-z_][A-Za-z0-9_]*): (.+),$", line)
            if field:
                generated_type = field.group(2).strip()
                generated_type = generated_type.replace("alloc::string::String", "String")
                generated_type = generated_type.replace("alloc::vec::Vec", "Vec")
                generated_type = generated_type.replace("alloc::boxed::Box", "Box")
                fields.append((field.group(1), generated_type))
        result[match.group(1)] = fields
    return result


def module_path(record: schema.Record) -> str:
    relative = record.path.relative_to(WORKSPACE / record.crate / "src")
    if relative.name == "lib.rs":
        return ""
    parts = list(relative.with_suffix("").parts)
    if parts[-1] == "mod":
        parts.pop()
    return "::".join(parts)


def function_suffix(table_name: str) -> str:
    return snake(table_name)

TABLE_RESULT_MODELS = {
    "SxbOrderPreviewResultV1": ("live_protocol_result_models.rs", "OrderPreviewResultModel"),
    "SxbMarginLongPreviewV1": ("live_protocol_result_models.rs", "MarginLongPreviewModel"),
    "SxbOrderCommandResultV1": ("live_protocol_result_models.rs", "OrderCommandResultModel"),
    "SxbTerminationSettlementResultV1": (
        "live_protocol_result_models.rs",
        "TerminationSettlementResultModel",
    ),
    "SxbMarginCapacityEntryV1": (
        "live_protocol_result_models.rs",
        "MarginCapacityEntryModel",
    ),
    "SxbMarginCapacityMutationResultV1": (
        "live_protocol_result_models.rs",
        "MarginCapacityMutationResultModel",
    ),
    "SxbProductCatalogMutationResultV1": (
        "live_protocol_result_models.rs",
        "ProductCatalogMutationResultModel",
    ),
    "SxbCommodityKeyViewV1": ("live_protocol_result_models.rs", "CommodityKeyViewModel"),
    "SxbCommodityContractViewV1": (
        "live_protocol_result_models.rs",
        "CommodityContractViewModel",
    ),
    "SxbCurrentCommodityContractsResultV1": (
        "live_protocol_result_models.rs",
        "CurrentCommodityContractsResultModel",
    ),
    "SxbCommodityQuoteViewV1": (
        "live_protocol_result_models.rs",
        "CommodityQuoteViewModel",
    ),
    "SxbProductQuoteMutationResultV1": (
        "live_protocol_result_models.rs",
        "ProductQuoteMutationResultModel",
    ),
    "SxbProductQuoteReadResultV1": (
        "live_protocol_result_models.rs",
        "ProductQuoteReadResultModel",
    ),
    "SxbQuoteHistorySeriesV1": (
        "live_protocol_result_models.rs",
        "QuoteHistorySeriesModel",
    ),
    "SxbQuoteDailyBarViewV1": ("live_protocol_result_models.rs", "QuoteDailyBarViewModel"),
    "SxbProductIndexLevelViewV1": (
        "live_protocol_result_models.rs",
        "ProductIndexLevelViewModel",
    ),
    "SxbProductIndexLevelsResultV1": (
        "live_protocol_result_models.rs",
        "ProductIndexLevelsResultModel",
    ),
    "SxbDayConsumedEntryV1": ("live_protocol_result_models.rs", "DayConsumedEntryModel"),
    "SxbDayConsumedResultV1": ("live_protocol_result_models.rs", "DayConsumedResultModel"),
    "SxbTransactionStatusResultV1": (
        "live_protocol_result_models.rs",
        "TransactionStatusResultModel",
    ),
    "SxbCommodityCashContractViewV1": (
        "live_protocol_result_models.rs",
        "CommodityCashContractViewModel",
    ),
    "SxbCommodityTradePreviewResultV1": (
        "live_protocol_result_models.rs",
        "CommodityTradePreviewResultModel",
    ),
    "SxbCommodityTradeResultV1": (
        "live_protocol_result_models.rs",
        "CommodityTradeResultModel",
    ),
    "SxbCommodityMarkResultV1": (
        "live_protocol_result_models.rs",
        "CommodityMarkResultModel",
    ),
    "SxbCommodityFinalMarkV1": (
        "live_protocol_result_models.rs",
        "CommodityFinalMarkModel",
    ),
    "SxbCommodityExpirySettlementV1": (
        "live_protocol_result_models.rs",
        "CommodityExpirySettlementModel",
    ),
    "SxbCommodityExpiryResultV1": (
        "live_protocol_result_models.rs",
        "CommodityExpiryResultModel",
    ),
    "SxbCommodityPositionMarkV1": (
        "live_protocol_result_models.rs",
        "CommodityPositionMarkModel",
    ),
    "SxbCommodityBookPositionV1": (
        "live_protocol_result_models.rs",
        "CommodityBookPositionModel",
    ),
    "SxbCommodityBookMarkV1": ("live_protocol_result_models.rs", "CommodityBookMarkModel"),
    "SxbCommodityBookResultV1": (
        "live_protocol_result_models.rs",
        "CommodityBookResultModel",
    ),
}

MODEL_WIRE_TABLES = {
    (file_name, model_name): table_name
    for table_name, (file_name, model_name) in TABLE_RESULT_MODELS.items()
}

OPTIONAL_TABLE_RESULT_CODES = {15}


def generated_enum_name(record: schema.Record) -> str:
    return record.table_name.replace("Sxb", "SxbEnum", 1)


def is_simple_enum(record: schema.Record) -> bool:
    return record.kind == "enum" and not any(record.variant_fields.values())


def is_tagged_enum(record: schema.Record) -> bool:
    return record.kind == "enum" and any(record.variant_fields.values())


def has_derive(record: schema.Record, trait_name: str) -> bool:
    return any(
        re.search(rf"\b{re.escape(trait_name)}\b", derive)
        for derive in re.findall(r"#\[derive\((.*?)\)\]", record.attrs, re.S)
    )


def generic_inner(text: str, outer: str) -> str | None:
    prefix = outer + "<"
    if text.startswith(prefix) and text.endswith(">"):
        return text[len(prefix):-1]
    return None


def split_generic_args(text: str) -> list[str]:
    result: list[str] = []
    depth = 0
    start = 0
    for index, char in enumerate(text):
        if char in "<([":
            depth += 1
        elif char in ">)]":
            depth -= 1
        elif char == "," and depth == 0:
            result.append(text[start:index].strip())
            start = index + 1
    tail = text[start:].strip()
    if tail:
        result.append(tail)
    return result


def source_field_name(record: schema.Record, field_name: str) -> str:
    if not field_name.endswith("_json"):
        return field_name
    return schema.JSON_FIELD_RENAMES.get(
        field_name, field_name.removesuffix("_json") + "_snapshot"
    )


class BindingGenerator:
    def __init__(self) -> None:
        self.generated = parse_generated_structs(
            GENERATED_RUST.read_text(encoding="utf-8")
        )
        self.records = {
            (record.crate, record.path.name, record.name): record
            for record in schema.ALL_RECORDS
            if record.serializable
        }
        self.reachable: dict[tuple[str, str, str], schema.Record] = {}
        self.queue: list[schema.Record] = []
        self.files: dict[Path, list[str]] = defaultdict(list)
        self.include_paths: dict[Path, Path] = {}
        self.typed_invocations: dict[int, str] = {}
        self.live_invocations: dict[int, str] = {}
        self.direct_invocations: dict[int, str] = {}
        self.abi_modules: dict[str, str] = {}
        self.abi_root_modules: dict[str, str] = {}
        self.extra_files: dict[Path, str] = {}
        for source in (ABI_ROOT / "lib.rs",):
            source_text = source.read_text(encoding="utf-8")
            for match in re.finditer(
                r"(?m)^mod\s+([A-Za-z0-9_]+)\s*;",
                source_text,
            ):
                self.abi_root_modules[match.group(1) + ".rs"] = match.group(1)
        handle_source = (ABI_ROOT / "live_runtime_handle.rs").read_text(
            encoding="utf-8"
        )
        for match in re.finditer(
            r'#\[path = "([^"]+)"\]\s*(?:pub(?:\([^)]*\))?\s+)?mod\s+([A-Za-z0-9_]+)\s*;',
            handle_source,
        ):
            self.abi_modules[match.group(1)] = match.group(2)

    def register(self, record: schema.Record) -> None:
        key = (record.crate, record.path.name, record.name)
        if key in self.reachable:
            return
        self.reachable[key] = record
        self.queue.append(record)

    def collect(self) -> None:
        for record in schema.ABI_RECORDS:
            if record.path.name in schema.SKIP_FILES:
                continue
            if (record.path.name, record.name) in schema.SKIP_TABLES:
                continue
            if record.serializable:
                self.register(record)
        for code, descriptors in schema.OP_BINDINGS.items():
            if code not in schema.OP_NAMES:
                continue
            for descriptor in descriptors:
                if descriptor[0] == "record":
                    self.register(
                        schema.SchemaGenerator().find_record(
                            descriptor[1], descriptor[2]
                        )
                    )
        for _, result_descriptor in schema.OP_BINDINGS.values():
            if result_descriptor[0] != "table":
                continue
            model = TABLE_RESULT_MODELS.get(result_descriptor[1])
            if model is not None:
                self.register(schema.SchemaGenerator().find_record(*model))
        while self.queue:
            record = self.queue.pop()
            if record.crate not in {"sxb-abi", "sxb-application"}:
                continue
            if record.crate == "sxb-application" and record.path.name != "host_runtime_bootstrap.rs":
                continue
            for _, field_type, _ in record.fields:
                self.collect_type(schema.parse_type(field_type), record)
            for variant_fields in record.variant_fields.values():
                for _, field_type, _ in variant_fields:
                    self.collect_type(schema.parse_type(field_type), record)

    def collect_type(self, type_ref: schema.TypeRef, context: schema.Record) -> None:
        if type_ref.kind == "named":
            if (
                type_ref.name in schema.MANUAL_TYPE_FBS
                or type_ref.name in schema.MANUAL_ENUMS
                or type_ref.name in {"Diagnostic", "RawValue", "DividendPositionSnapshotV1"}
            ):
                return
            target = schema.resolve_named(type_ref.name, context)
            if target is not None:
                if target.crate == "sxb-abi" or (
                    target.crate == "sxb-application"
                    and target.path.name == "host_runtime_bootstrap.rs"
                ):
                    self.register(target)
                return
        for arg in type_ref.args:
            self.collect_type(arg, context)

    def current_module(self, record: schema.Record) -> str:
        if record.crate == "sxb-abi":
            if record.path.name == "live_runtime_handle.rs":
                return "live_runtime_handle"
            root = self.abi_root_modules.get(record.path.name)
            if root is not None:
                return root
            nested = self.abi_modules.get(record.path.name)
            if nested is None:
                raise RuntimeError(
                    f"sxb-abi source is not registered under live_runtime_handle: {record.path.name}"
                )
            return f"live_runtime_handle::{nested}"
        return module_path(record)

    def wire_table_name(self, record: schema.Record) -> str:
        return MODEL_WIRE_TABLES.get((record.path.name, record.name), record.table_name)

    def result_record(self, descriptor: tuple) -> schema.Record | None:
        if descriptor[0] == "record":
            return schema.SchemaGenerator().find_record(descriptor[1], descriptor[2])
        if descriptor[0] == "table":
            model = TABLE_RESULT_MODELS.get(descriptor[1])
            if model is not None:
                return schema.SchemaGenerator().find_record(*model)
        return None

    def target_call(self, target: schema.Record, function: str, current: schema.Record) -> str:
        if target.crate == "sxb-application":
            return function
        if target.crate == "sxb-abi":
            target_module = self.current_module(target)
            current_module = self.current_module(current)
            if target_module == current_module:
                return function
            if target_module:
                return f"crate::{target_module}::{function}"
            return f"crate::{function}"
        target_module = module_path(target)
        if target_module == module_path(current):
            return function
        if target_module:
            return f"crate::{target_module}::{function}"
        return f"crate::{function}"

    def generated_fields_for(
        self, table_name: str, record: schema.Record
    ) -> dict[str, str]:
        generated = self.generated.get(table_name + "T")
        if generated is None:
            raise RuntimeError(f"generated object table is missing: {table_name}T")
        return dict(generated)

    def emit_decode_named(
        self,
        type_ref: schema.TypeRef,
        expression: str,
        generated_type: str,
        lines: list[str],
        indent: str,
        variable: str,
        context: schema.Record,
    ) -> str:
        if type_ref.name == "DividendPositionSnapshotV1":
            snapshot = (
                f"{expression}.as_ref()"
                if generic_inner(generated_type, "Box")
                else expression
            )
            lines.append(
                f"{indent}let {variable}_accounts = {snapshot}.accounts.as_ref()"
                f".ok_or_else(|| \"missing dividend position accounts\".to_owned())?;"
            )
            lines.append(f"{indent}let mut {variable} = BTreeMap::new();")
            lines.append(f"{indent}for {variable}_account in {variable}_accounts {{")
            lines.append(
                f"{indent}    let {variable}_account_id = {variable}_account.account_id.clone()"
                f".ok_or_else(|| \"missing dividend position account id\".to_owned())?;"
            )
            lines.append(
                f"{indent}    let {variable}_positions = {variable}_account.positions.as_ref()"
                f".ok_or_else(|| \"missing dividend position instruments\".to_owned())?;"
            )
            lines.append(f"{indent}    let mut {variable}_by_instrument = BTreeMap::new();")
            lines.append(
                f"{indent}    for {variable}_position in {variable}_positions {{"
            )
            lines.append(
                f"{indent}        let {variable}_instrument_id = "
                f"{variable}_position.instrument_id.clone()"
                f".ok_or_else(|| \"missing dividend position instrument id\".to_owned())?;"
            )
            lines.append(
                f"{indent}        if {variable}_by_instrument.insert("
                f"{variable}_instrument_id, {variable}_position.units).is_some() {{"
            )
            lines.append(
                f"{indent}            return Err(\"duplicate dividend position instrument\".to_owned());"
            )
            lines.append(f"{indent}        }}")
            lines.append(f"{indent}    }}")
            lines.append(
                f"{indent}    if {variable}.insert({variable}_account_id, "
                f"{variable}_by_instrument).is_some() {{"
            )
            lines.append(
                f"{indent}        return Err(\"duplicate dividend position account\".to_owned());"
            )
            lines.append(f"{indent}    }}")
            lines.append(f"{indent}}}")
            return variable
        if type_ref.name == "CompanyCatalogRustRekeyV1":
            inner_expression = (
                f"{expression}.as_ref()"
                if generic_inner(generated_type, "Box")
                else expression
            )
            lines.append(
                f"{indent}let {variable} = decode_company_catalog_rust_rekey("
                f"{inner_expression})?;"
            )
            return variable
        if type_ref.name in schema.MANUAL_ENUMS:
            enum_name = f"Sxb{type_ref.name}V1"
            arms = [
                f"wire::{enum_name}::{variant} => {type_ref.name}::{variant}"
                for variant in schema.MANUAL_ENUMS[type_ref.name]
            ]
            arms.append(
                f"_ => return Err(\"unknown generated enum for {type_ref.name}\".to_owned())"
            )
            lines.append(
                f"{indent}let {variable} = match {expression} {{ "
                + ", ".join(arms)
                + " };"
            )
            return variable
        if type_ref.name in schema.MANUAL_TYPE_FBS:
            if type_ref.name == "Money":
                lines.append(
                    f"{indent}let {variable} = Money::from_minor_units({expression});"
                )
            elif type_ref.name == "Price":
                lines.append(
                    f"{indent}let {variable} = Price::from_raw({expression})"
                    f".map_err(|error| error.to_string())?;"
                )
            elif type_ref.name == "Quantity":
                lines.append(
                    f"{indent}let {variable} = Quantity::from_units({expression})"
                    f".map_err(|error| error.to_string())?;"
                )
            elif type_ref.name == "RateBps":
                lines.append(
                    f"{indent}let {variable} = RateBps::from_minor_units({expression})"
                    f".map_err(|error| error.to_string())?;"
                )
            elif type_ref.name == "RatePpm":
                lines.append(
                    f"{indent}let {variable} = RatePpm::from_ppm({expression})"
                    f".map_err(|error| error.to_string())?;"
                )
            elif type_ref.name == "GenerationId":
                lines.append(
                    f"{indent}let {variable} = GenerationId::parse({expression})"
                    f".map_err(|error| error.to_string())?;"
                )
            elif type_ref.name == "Diagnostic":
                source_text = context.path.read_text(encoding="utf-8")
                diagnostics = sorted(
                    set(re.findall(r'"(SXB-[A-Z0-9_-]+)"', source_text))
                )
                arms = ", ".join(
                    f'"{code}" => "{code}"' for code in diagnostics
                )
                if arms:
                    arms += ", "
                lines.append(
                    f"{indent}let {variable} = match {expression} {{ {arms}"
                    f"_ => return Err(\"unknown diagnostic code\".to_owned()) }};"
                )
            else:
                raise RuntimeError(f"unsupported manual scalar type {type_ref.name}")
            return variable

        target = schema.resolve_named(type_ref.name, context)
        if target is None:
            raise RuntimeError(
                f"{context.path.name}:{context.name}: unresolved named type {type_ref.name}"
            )
        if is_simple_enum(target):
            enum_name = generated_enum_name(target)
            arms = []
            for variant in target.variants:
                arms.append(
                    f"wire::{enum_name}::{variant} => {type_ref.name}::{variant}"
                )
            arms.append(
                f"_ => return Err(\"unknown generated enum for {type_ref.name}\".to_owned())"
            )
            lines.append(
                f"{indent}let {variable} = match {expression} {{ "
                + ", ".join(arms)
                + " };"
            )
            return variable

        function = "decode_" + function_suffix(self.wire_table_name(target))
        call = self.target_call(target, function, context)
        inner_expression = (
            f"{expression}.as_ref()" if generic_inner(generated_type, "Box") else expression
        )
        lines.append(
            f"{indent}let {variable} = {call}({inner_expression})?;"
        )
        return variable

    def decode_scalar_is_reference(self, type_ref: schema.TypeRef, context: schema.Record) -> bool:
        if type_ref.kind in {
            "bool", "u8", "u16", "u32", "u64", "i8", "i16", "i32", "i64", "f32", "f64"
        }:
            return True
        if type_ref.kind == "named":
            if type_ref.name in schema.MANUAL_ENUMS:
                return True
            if type_ref.name in schema.MANUAL_TYPE_FBS:
                return type_ref.name != "GenerationId"
            target = schema.resolve_named(type_ref.name, context)
            return target is not None and is_simple_enum(target)
        if type_ref.kind == "wrap":
            return self.decode_scalar_is_reference(type_ref.args[0], context)
        return False

    @staticmethod
    def nullable_is_enum(type_ref: schema.TypeRef, record: schema.Record) -> bool:
        return (
            type_ref.name == "RequiredNullable"
            and record.path.name
            in {"host_runtime_bootstrap.rs", "live_runtime_diagnostic_report.rs"}
        )

    def decode_reference_expression(
        self,
        type_ref: schema.TypeRef,
        variable: str,
        context: schema.Record,
    ) -> str:
        return f"*{variable}" if self.decode_scalar_is_reference(type_ref, context) else variable

    def emit_decode_value(
        self,
        type_ref: schema.TypeRef,
        expression: str,
        generated_type: str,
        lines: list[str],
        indent: str,
        variable: str,
        context: schema.Record,
        raw_type: str,
    ) -> str:
        if type_ref.kind in {"bool", "u8", "u16", "u32", "u64", "i8", "i16", "i32", "i64", "f32", "f64"}:
            if type_ref.kind == "u64" and "usize" in raw_type:
                lines.append(
                    f"{indent}let {variable} = usize::try_from({expression})"
                    f".map_err(|_| \"unsigned count exceeds usize\".to_owned())?;"
                )
            elif type_ref.kind == "i64" and "isize" in raw_type:
                lines.append(
                    f"{indent}let {variable} = isize::try_from({expression})"
                    f".map_err(|_| \"signed count exceeds isize\".to_owned())?;"
                )
            else:
                lines.append(f"{indent}let {variable} = {expression};")
            return variable
        if type_ref.kind == "string":
            lines.append(f"{indent}let {variable} = {expression}.clone();")
            return variable
        if type_ref.kind == "named":
            return self.emit_decode_named(
                type_ref, expression, generated_type, lines, indent, variable, context
            )
        if type_ref.kind == "wrap":
            inner = type_ref.args[0]
            inner_type = generic_inner(generated_type, "Box") or generated_type
            inner_expression = (
                f"{expression}.as_ref()" if generic_inner(generated_type, "Box") else expression
            )
            inner_var = self.emit_decode_value(
                inner,
                inner_expression,
                inner_type,
                lines,
                indent,
                variable + "_inner",
                context,
                raw_type,
            )
            lines.append(f"{indent}let {variable} = Box::new({inner_var});")
            return variable
        if type_ref.kind == "vec":
            item = type_ref.args[0]
            if item.kind in {"u8"}:
                lines.append(f"{indent}let {variable} = {expression}.clone();")
                return variable
            items_type = generic_inner(generated_type, "Vec")
            if items_type is None:
                raise RuntimeError(f"unexpected generated vector type {generated_type}")
            lines.append(f"{indent}let mut {variable} = Vec::with_capacity({expression}.len());")
            lines.append(f"{indent}for {variable}_item in {expression} {{")
            if item.kind == "option":
                wrapper_fields = self.generated_fields_for(
                    items_type.removesuffix("T"), context
                )
                presence_field = (
                    "present"
                    if "present" in wrapper_fields
                    else "has_value" if "has_value" in wrapper_fields else ""
                )
                if not presence_field or "value" not in wrapper_fields:
                    raise RuntimeError(
                        f"optional wrapper {items_type} is missing presence/value"
                    )
                inner = item.args[0]
                inner_gtype = wrapper_fields["value"]
                lines.append(
                    f"{indent}    let {variable}_decoded = if {variable}_item.{presence_field} {{"
                )
                if generic_inner(inner_gtype, "Option"):
                    lines.append(
                        f"{indent}        let {variable}_value_wire = {variable}_item.value.as_ref()"
                        f".ok_or_else(|| \"missing optional vector value\".to_owned())?;"
                    )
                    inner_gtype = generic_inner(inner_gtype, "Option")
                    value_var = self.decode_reference_expression(
                        inner, f"{variable}_value_wire", context
                    )
                else:
                    value_var = f"{variable}_item.value"
                inner_var = self.emit_decode_value(
                    inner,
                    value_var,
                    inner_gtype,
                    lines,
                    indent + "        ",
                    variable + "_value",
                    context,
                    raw_type,
                )
                lines.append(f"{indent}        Some({inner_var})")
                lines.append(f"{indent}    }} else {{ None }};")
                lines.append(
                    f"{indent}    {variable}.push({variable}_decoded);"
                )
            else:
                if generic_inner(items_type, "Option"):
                    lines.append(
                        f"{indent}    let {variable}_value_wire = {variable}_item.as_ref()"
                        f".ok_or_else(|| \"missing vector value\".to_owned())?;"
                    )
                    items_inner = generic_inner(items_type, "Option")
                    item_expr = self.decode_reference_expression(
                        item, f"{variable}_value_wire", context
                    )
                else:
                    items_inner = items_type
                    item_expr = self.decode_reference_expression(
                        item, f"{variable}_item", context
                    )
                inner_var = self.emit_decode_value(
                    item,
                    item_expr,
                    items_inner,
                    lines,
                    indent + "    ",
                    variable + "_value",
                    context,
                    raw_type,
                )
                lines.append(
                    f"{indent}    {variable}.push({inner_var});"
                )
            lines.append(f"{indent}}}")
            return variable
        if type_ref.kind == "map":
            key_type, value_type = type_ref.args
            if key_type.kind != "string":
                raise RuntimeError("only string-keyed maps are supported")
            items_type = generic_inner(generated_type, "Vec")
            if items_type is None:
                raise RuntimeError(
                    f"{context.path.name}:{context.name}.{variable}: "
                    f"unexpected generated map type {generated_type} ({raw_type})"
                )
            wrapper_fields = self.generated_fields_for(
                items_type.removesuffix("T"), context
            )
            lines.append(f"{indent}let mut {variable} = BTreeMap::new();")
            lines.append(f"{indent}for {variable}_item in {expression} {{")
            lines.append(
                f"{indent}    let {variable}_key = {variable}_item.key.clone()"
                f".ok_or_else(|| \"missing map key\".to_owned())?;"
            )
            value_wire_type = wrapper_fields["value"]
            if generic_inner(value_wire_type, "Option"):
                lines.append(
                    f"{indent}    let {variable}_value_wire = {variable}_item.value.as_ref()"
                    f".ok_or_else(|| \"missing map value\".to_owned())?;"
                )
                value_wire_type = generic_inner(value_wire_type, "Option")
                value_expr = self.decode_reference_expression(
                    value_type, f"{variable}_value_wire", context
                )
            else:
                value_expr = f"{variable}_item.value"
            value_var = self.emit_decode_value(
                value_type,
                value_expr,
                value_wire_type,
                lines,
                indent + "    ",
                variable + "_value",
                context,
                raw_type,
            )
            lines.append(
                f"{indent}    {variable}.insert({variable}_key, {value_var});"
            )
            lines.append(f"{indent}}}")
            return variable
        if type_ref.kind == "set":
            item = type_ref.args[0]
            vec_ref = schema.TypeRef("vec", args=(item,))
            vec_var = self.emit_decode_value(
                vec_ref,
                expression,
                generated_type,
                lines,
                indent,
                variable + "_vec",
                context,
                raw_type,
            )
            lines.append(
                f"{indent}let {variable} = {vec_var}.into_iter().collect::<BTreeSet<_>>();"
            )
            return variable
        raise RuntimeError(f"unsupported decode type: {type_ref} ({raw_type})")

    def emit_encode_named(
        self,
        type_ref: schema.TypeRef,
        expression: str,
        generated_type: str,
        lines: list[str],
        indent: str,
        variable: str,
        context: schema.Record,
    ) -> str:
        if type_ref.name == "DividendPositionSnapshotV1":
            lines.append(
                f"{indent}let mut {variable}_accounts = "
                f"Vec::with_capacity({expression}.len());"
            )
            lines.append(
                f"{indent}for ({variable}_account_id, {variable}_positions) in {expression} {{"
            )
            lines.append(
                f"{indent}    let mut {variable}_instruments = "
                f"Vec::with_capacity({variable}_positions.len());"
            )
            lines.append(
                f"{indent}    for ({variable}_instrument_id, {variable}_units) in {variable}_positions {{"
            )
            lines.append(f"{indent}        let mut {variable}_instrument = "
                         f"wire::SxbDividendPositionInstrumentV1T::default();")
            lines.append(
                f"{indent}        {variable}_instrument.instrument_id = Some({variable}_instrument_id);"
            )
            lines.append(f"{indent}        {variable}_instrument.units = {variable}_units;")
            lines.append(
                f"{indent}        {variable}_instruments.push({variable}_instrument);"
            )
            lines.append(f"{indent}    }}")
            lines.append(
                f"{indent}    let mut {variable}_account = wire::SxbDividendPositionAccountV1T::default();"
            )
            lines.append(
                f"{indent}    {variable}_account.account_id = Some({variable}_account_id);"
            )
            lines.append(
                f"{indent}    {variable}_account.positions = Some({variable}_instruments);"
            )
            lines.append(
                f"{indent}    {variable}_accounts.push({variable}_account);"
            )
            lines.append(f"{indent}}}")
            lines.append(
                f"{indent}let mut {variable} = wire::SxbDividendPositionSnapshotV1T::default();"
            )
            lines.append(f"{indent}{variable}.accounts = Some({variable}_accounts);")
            lines.append(f"{indent}let {variable} = Box::new({variable});")
            return variable
        if type_ref.name == "CompanyCatalogRustRekeyV1":
            lines.append(
                f"{indent}let {variable} = encode_company_catalog_rust_rekey("
                f"{expression})?;"
            )
            if generic_inner(generated_type, "Box"):
                lines.append(
                    f"{indent}let {variable} = Box::new({variable});"
                )
            return variable
        if type_ref.name in schema.MANUAL_ENUMS:
            enum_name = f"Sxb{type_ref.name}V1"
            arms = [
                f"{type_ref.name}::{variant} => wire::{enum_name}::{variant}"
                for variant in schema.MANUAL_ENUMS[type_ref.name]
            ]
            lines.append(
                f"{indent}let {variable} = match {expression} {{ "
                + ", ".join(arms)
                + " };"
            )
            return variable
        if type_ref.name in schema.MANUAL_TYPE_FBS:
            if type_ref.name == "Money":
                lines.append(f"{indent}let {variable} = {expression}.minor_units();")
            elif type_ref.name == "Price":
                lines.append(f"{indent}let {variable} = {expression}.raw();")
            elif type_ref.name == "Quantity":
                lines.append(f"{indent}let {variable} = {expression}.units();")
            elif type_ref.name == "RateBps":
                lines.append(f"{indent}let {variable} = {expression}.minor_units();")
            elif type_ref.name == "RatePpm":
                lines.append(f"{indent}let {variable} = {expression}.ppm();")
            elif type_ref.name == "GenerationId":
                lines.append(f"{indent}let {variable} = {expression}.to_string();")
            elif type_ref.name == "Diagnostic":
                lines.append(f"{indent}let {variable} = {expression}.to_string();")
            else:
                raise RuntimeError(f"unsupported manual scalar type {type_ref.name}")
            return variable
        target = schema.resolve_named(type_ref.name, context)
        if target is None:
            raise RuntimeError(
                f"{context.path.name}:{context.name}: unresolved named type {type_ref.name}"
            )
        if is_simple_enum(target):
            enum_name = generated_enum_name(target)
            arms = []
            for variant in target.variants:
                arms.append(
                    f"{type_ref.name}::{variant} => wire::{enum_name}::{variant}"
                )
            lines.append(
                f"{indent}let {variable} = match {expression} {{ "
                + ", ".join(arms)
                + " };"
            )
            return variable
        function = "encode_" + function_suffix(self.wire_table_name(target))
        call = self.target_call(target, function, context)
        if generic_inner(generated_type, "Box"):
            lines.append(
                f"{indent}let {variable} = Box::new({call}({expression})?);"
            )
        else:
            lines.append(f"{indent}let {variable} = {call}({expression})?;")
        return variable

    def emit_encode_value(
        self,
        type_ref: schema.TypeRef,
        expression: str,
        generated_type: str,
        lines: list[str],
        indent: str,
        variable: str,
        context: schema.Record,
        raw_type: str,
    ) -> str:
        if type_ref.kind in {"bool", "u16", "u32", "u64", "i8", "i16", "i32", "i64", "f32", "f64"}:
            if type_ref.kind == "u64" and "usize" in raw_type:
                lines.append(
                    f"{indent}let {variable} = u64::try_from({expression})"
                    f".map_err(|_| \"usize exceeds u64\".to_owned())?;"
                )
            elif type_ref.kind == "i64" and "isize" in raw_type:
                lines.append(
                    f"{indent}let {variable} = i64::try_from({expression})"
                    f".map_err(|_| \"isize exceeds i64\".to_owned())?;"
                )
            else:
                lines.append(f"{indent}let {variable} = {expression};")
            return variable
        if type_ref.kind == "u8":
            lines.append(f"{indent}let {variable} = {expression};")
            return variable
        if type_ref.kind == "string":
            lines.append(f"{indent}let {variable} = {expression}.to_owned();")
            return variable
        if type_ref.kind == "named":
            return self.emit_encode_named(
                type_ref, expression, generated_type, lines, indent, variable, context
            )
        if type_ref.kind == "wrap":
            inner = type_ref.args[0]
            if type_ref.name == "Box":
                inner_expr = f"*{expression}"
            elif type_ref.name == "Arc":
                inner_expr = f"std::sync::Arc::try_unwrap({expression}).map_err(|_| \"shared {type_ref.name} cannot be encoded\".to_owned())?"
            else:
                raise RuntimeError(f"unsupported wrapper {type_ref.name}")
            return self.emit_encode_value(
                inner,
                inner_expr,
                generated_type,
                lines,
                indent,
                variable,
                context,
                raw_type,
            )
        if type_ref.kind == "vec":
            item = type_ref.args[0]
            if item.kind == "u8":
                lines.append(f"{indent}let {variable} = {expression};")
                return variable
            items_type = generic_inner(generated_type, "Vec")
            if items_type is None:
                raise RuntimeError(f"unexpected generated vector type {generated_type}")
            lines.append(f"{indent}let mut {variable}_wire = Vec::with_capacity({expression}.len());")
            lines.append(f"{indent}for {variable}_item in {expression} {{")
            if item.kind == "option":
                wrapper_fields = self.generated_fields_for(
                    items_type.removesuffix("T"), context
                )
                lines.append(f"{indent}    let mut {variable}_wrapper = wire::{items_type}::default();")
                lines.append(
                    f"{indent}    if let Some({variable}_inner) = {variable}_item {{"
                )
                presence_field = (
                    "present"
                    if "present" in wrapper_fields
                    else "has_value" if "has_value" in wrapper_fields else ""
                )
                if not presence_field:
                    raise RuntimeError(
                        f"optional wrapper {items_type} is missing presence flag"
                    )
                lines.append(
                    f"{indent}        {variable}_wrapper.{presence_field} = true;"
                )
                item_gtype = wrapper_fields["value"]
                item_optional = generic_inner(item_gtype, "Option")
                if item_optional is not None:
                    item_gtype = item_optional
                inner_var = self.emit_encode_value(
                    item.args[0],
                    f"{variable}_inner",
                    item_gtype,
                    lines,
                    indent + "        ",
                    variable + "_value",
                    context,
                    raw_type,
                )
                lines.append(
                    f"{indent}        {variable}_wrapper.value = "
                    + (f"Some({inner_var});" if item_optional is not None else f"{inner_var};")
                )
                lines.append(f"{indent}    }}")
                lines.append(
                    f"{indent}    {variable}_wire.push({variable}_wrapper);"
                )
            else:
                if (
                    context.path.name == "live_runtime_market_advance.rs"
                    and variable == "value_day_open_facts"
                ):
                    lines.append(
                        f"{indent}    #[cfg(test)] let {variable}_item = "
                        f"match {variable}_item {{ "
                        f"{item.name}::Raw(value) => value, "
                        f"{item.name}::Legacy(_) => return Err("
                        f"\"legacy day open facts cannot be encoded\".to_owned()) }};"
                    )
                inner_var = self.emit_encode_value(
                    item,
                    f"{variable}_item",
                    items_type,
                    lines,
                    indent + "    ",
                    variable + "_value",
                    context,
                    raw_type,
                )
                lines.append(
                    f"{indent}    {variable}_wire.push({inner_var});"
                )
            lines.append(f"{indent}}}")
            lines.append(f"{indent}let {variable} = {variable}_wire;")
            return variable
        if type_ref.kind == "map":
            key_type, value_type = type_ref.args
            items_type = generic_inner(generated_type, "Vec")
            if items_type is None:
                raise RuntimeError(
                    f"{context.path.name}:{context.name}.{variable}: "
                    f"unexpected generated map type {generated_type} ({raw_type})"
                )
            wrapper_fields = self.generated_fields_for(
                items_type.removesuffix("T"), context
            )
            lines.append(
                f"{indent}let mut {variable}_wire = Vec::with_capacity({expression}.len());"
            )
            lines.append(f"{indent}for ({variable}_key, {variable}_value_src) in {expression} {{")
            lines.append(f"{indent}    let mut {variable}_wrapper = wire::{items_type}::default();")
            lines.append(f"{indent}    {variable}_wrapper.key = Some({variable}_key);")
            value_var = self.emit_encode_value(
                value_type,
                f"{variable}_value_src",
                (
                    generic_inner(wrapper_fields["value"], "Option")
                    or wrapper_fields["value"]
                ),
                lines,
                indent + "    ",
                variable + "_value",
                context,
                raw_type,
            )
            value_expression = (
                f"Some({value_var})"
                if generic_inner(wrapper_fields["value"], "Option")
                else value_var
            )
            lines.append(f"{indent}    {variable}_wrapper.value = {value_expression};")
            lines.append(f"{indent}    {variable}_wire.push({variable}_wrapper);")
            lines.append(f"{indent}}}")
            lines.append(f"{indent}let {variable} = {variable}_wire;")
            return variable
        if type_ref.kind == "set":
            vec_ref = schema.TypeRef("vec", args=(type_ref.args[0],))
            lines.append(f"{indent}let {variable}_vec: Vec<_> = {expression}.into_iter().collect();")
            return self.emit_encode_value(
                vec_ref,
                f"{variable}_vec",
                generated_type,
                lines,
                indent,
                variable,
                context,
                raw_type,
            )
        raise RuntimeError(f"unsupported encode type: {type_ref} ({raw_type})")

    def decode_field(
        self,
        record: schema.Record,
        field_name: str,
        field_type: str,
        generated_fields: dict[str, str],
        lines: list[str],
        indent: str,
        source_expression: str,
        generated_name: str | None = None,
        field_attrs: str = "",
    ) -> str:
        type_ref = schema.parse_type(field_type)
        gen_name = generated_name or source_field_name(record, field_name)
        if field_name.endswith("_json"):
            raise RuntimeError(
                f"{record.path.name}:{record.name}.{field_name} must be migrated from string to binary snapshot"
            )
        var = f"field_{field_name}"
        if type_ref.kind == "option" and type_ref.args[0].kind == "nullable":
            nullable = type_ref.args[0]
            inner = nullable.args[0]
            if f"has_{gen_name}" not in generated_fields or f"{gen_name}_is_null" not in generated_fields:
                raise RuntimeError(f"missing nullable presence fields for {record.name}.{field_name}")
            lines.append(f"{indent}let {var} = if {source_expression}.has_{gen_name} {{")
            constructor = (
                f"{nullable.name}::Present("
                if self.nullable_is_enum(nullable, record)
                else f"{nullable.name}("
            )
            lines.append(
                f"{indent}    Some({constructor}if {source_expression}.{gen_name}_is_null {{"
            )
            lines.append(f"{indent}        None")
            lines.append(f"{indent}    }} else {{")
            main_type = generated_fields[gen_name]
            inner_type = generic_inner(main_type, "Option")
            if inner_type is not None:
                lines.append(
                    f"{indent}        let {var}_wire = {source_expression}.{gen_name}.as_ref()"
                    f".ok_or_else(|| \"missing nullable value {field_name}\".to_owned())?;"
                )
                expression = self.decode_reference_expression(
                    inner, f"{var}_wire", record
                )
                main_type = inner_type
            else:
                expression = f"{source_expression}.{gen_name}"
            inner_var = self.emit_decode_value(
                inner,
                expression,
                main_type,
                lines,
                indent + "        ",
                var + "_inner",
                record,
                field_type,
            )
            lines.append(f"{indent}        Some({inner_var})")
            lines.append(f"{indent}    }}))")
            lines.append(f"{indent}}} else {{ None }};")
            return var
        if type_ref.kind == "nullable":
            inner = type_ref.args[0]
            if f"has_{gen_name}" not in generated_fields or f"{gen_name}_is_null" not in generated_fields:
                raise RuntimeError(f"missing nullable presence fields for {record.name}.{field_name}")
            lines.append(
                f"{indent}if !{source_expression}.has_{gen_name} {{ return Err(\"missing nullable field {field_name}\".to_owned()); }}"
            )
            constructor = (
                f"{type_ref.name}::Present("
                if self.nullable_is_enum(type_ref, record)
                else f"{type_ref.name}("
            )
            lines.append(
                f"{indent}let {var} = {constructor}if {source_expression}.{gen_name}_is_null {{"
            )
            lines.append(f"{indent}    None")
            lines.append(f"{indent}}} else {{")
            main_type = generated_fields[gen_name]
            inner_type = generic_inner(main_type, "Option")
            if inner_type is not None:
                lines.append(
                    f"{indent}    let {var}_wire = {source_expression}.{gen_name}.as_ref()"
                    f".ok_or_else(|| \"missing nullable value {field_name}\".to_owned())?;"
                )
                expression = self.decode_reference_expression(
                    inner, f"{var}_wire", record
                )
                main_type = inner_type
            else:
                expression = f"{source_expression}.{gen_name}"
            inner_var = self.emit_decode_value(
                inner,
                expression,
                main_type,
                lines,
                indent + "    ",
                var + "_inner",
                record,
                field_type,
            )
            lines.append(f"{indent}    Some({inner_var})")
            lines.append(f"{indent}}});")
            return var
        if type_ref.kind == "option":
            inner = type_ref.args[0]
            if f"has_{gen_name}" in generated_fields:
                lines.append(f"{indent}let {var} = if {source_expression}.has_{gen_name} {{")
                main_type = generated_fields[gen_name]
                inner_gtype = generic_inner(main_type, "Option")
                if inner_gtype is not None:
                    lines.append(
                        f"{indent}    let {var}_wire = {source_expression}.{gen_name}.as_ref()"
                        f".ok_or_else(|| \"missing optional value {field_name}\".to_owned())?;"
                    )
                    inner_var = self.emit_decode_value(
                        inner,
                        self.decode_reference_expression(
                            inner, f"{var}_wire", record
                        ),
                        inner_gtype,
                        lines,
                        indent + "    ",
                        var + "_value",
                        record,
                        field_type,
                    )
                else:
                    inner_var = self.emit_decode_value(
                        inner,
                        f"{source_expression}.{gen_name}",
                        main_type,
                        lines,
                        indent + "    ",
                        var + "_value",
                        record,
                        field_type,
                    )
                lines.append(f"{indent}    Some({inner_var})")
                lines.append(f"{indent}}} else {{ None }};")
                return var
            gtype = generated_fields.get(gen_name)
            if gtype is None:
                raise RuntimeError(
                    f"missing generated field {gen_name} on {record.name}.{field_name}"
                )
            inner_gtype = generic_inner(gtype, "Option")
            if inner_gtype is None:
                raise RuntimeError(
                    f"option field {record.name}.{field_name} has generated type {gtype}"
                )
            lines.append(
                f"{indent}let {var} = if let Some({var}_wire) = "
                f"{source_expression}.{gen_name}.as_ref() {{"
            )
            inner_var = self.emit_decode_value(
                inner,
                self.decode_reference_expression(inner, f"{var}_wire", record),
                inner_gtype,
                lines,
                indent + "    ",
                var + "_value",
                record,
                field_type,
            )
            lines.append(f"{indent}    Some({inner_var})")
            lines.append(f"{indent}}} else {{ None }};")
            return var
        main_type = generated_fields.get(gen_name)
        if main_type is None:
            raise RuntimeError(
                f"missing generated field {gen_name} on {record.name}.{field_name}"
            )
        inner_type = generic_inner(main_type, "Option")
        if inner_type is not None:
            # FlatBuffers 无法区分“未写入默认值”和“缺必填字段”；Rust 源结构明确标注
            # 裸 #[serde(default)] 时，按 serde 语义在 wire 字段缺失时回落到 Default。
            if re.search(
                r"#\s*\[\s*serde\s*\(\s*default\s*\)\s*\]", field_attrs, re.S
            ):
                # 先声明输出再在分支中赋值，避免生成 `let value = ...; value`，
                # 该模式会被生产 Clippy 的 let_and_return 规则拒绝。
                lines.append(f"{indent}let {var};")
                lines.append(
                    f"{indent}if let Some({var}_wire) = "
                    f"{source_expression}.{gen_name}.as_ref() {{"
                )
                decoded = self.emit_decode_value(
                    type_ref,
                    self.decode_reference_expression(type_ref, f"{var}_wire", record),
                    inner_type,
                    lines,
                    indent + "    ",
                    var + "_decoded",
                    record,
                    field_type,
                )
                lines.append(f"{indent}    {var} = {decoded};")
                lines.append(f"{indent}}} else {{")
                lines.append(f"{indent}    {var} = Default::default();")
                lines.append(f"{indent}}}")
                return var
            lines.append(
                f"{indent}let {var}_wire = {source_expression}.{gen_name}.as_ref()"
                f".ok_or_else(|| \"missing required field {field_name}\".to_owned())?;"
            )
            decoded = self.emit_decode_value(
                type_ref,
                self.decode_reference_expression(type_ref, f"{var}_wire", record),
                inner_type,
                lines,
                indent,
                var,
                record,
                field_type,
            )
            if (
                record.path.name == "live_runtime_market_advance.rs"
                and field_name == "day_open_facts"
            ):
                lines.append(
                    f"{indent}#[cfg(test)] let {decoded}: Vec<DayOpenEntryDto> = "
                    f"{decoded}.into_iter().map(DayOpenEntryDto::Raw).collect();"
                )
            return decoded
        decoded = self.emit_decode_value(
            type_ref,
            f"{source_expression}.{gen_name}",
            main_type,
            lines,
            indent,
            var,
            record,
            field_type,
        )
        if (
            record.path.name == "live_runtime_market_advance.rs"
            and field_name == "day_open_facts"
        ):
            lines.append(
                f"{indent}#[cfg(test)] let {decoded}: Vec<DayOpenEntryDto> = "
                f"{decoded}.into_iter().map(DayOpenEntryDto::Raw).collect();"
            )
        return decoded

    def encode_field(
        self,
        record: schema.Record,
        field_name: str,
        field_type: str,
        generated_fields: dict[str, str],
        lines: list[str],
        indent: str,
        source_expression: str,
        target_expression: str,
        generated_name: str | None = None,
    ) -> None:
        type_ref = schema.parse_type(field_type)
        gen_name = generated_name or source_field_name(record, field_name)
        if field_name.endswith("_json"):
            raise RuntimeError(
                f"{record.path.name}:{record.name}.{field_name} must be migrated from string to binary snapshot"
            )

        def assign_generated(gtype: str, variable: str, statement_indent: str) -> None:
            if generic_inner(gtype, "Option") is not None:
                lines.append(
                    f"{statement_indent}{target_expression}.{gen_name} = Some({variable});"
                )
            else:
                lines.append(
                    f"{statement_indent}{target_expression}.{gen_name} = {variable};"
                )

        if type_ref.kind == "option" and type_ref.args[0].kind == "nullable":
            nullable = type_ref.args[0]
            inner = nullable.args[0]
            nullable_name = f"encoded_{field_name}_nullable"
            lines.append(f"{indent}let {nullable_name} = {source_expression};")
            lines.append(
                f"{indent}{target_expression}.has_{gen_name} = "
                + (
                    f"matches!({nullable_name}, Some({nullable.name}::Present(_)));"
                    if self.nullable_is_enum(nullable, record)
                    else f"{nullable_name}.is_some();"
                )
            )
            if self.nullable_is_enum(nullable, record):
                lines.append(
                    f"{indent}if let Some({nullable.name}::Present({nullable_name}_inner)) = {nullable_name} {{"
                )
            else:
                lines.append(
                    f"{indent}if let Some({nullable.name}({nullable_name}_inner)) = {nullable_name} {{"
                )
            lines.append(
                f"{indent}    {target_expression}.{gen_name}_is_null = {nullable_name}_inner.is_none();"
            )
            value_name = f"encoded_{field_name}_value"
            lines.append(f"{indent}    if let Some({value_name}) = {nullable_name}_inner {{")
            main_type = generated_fields[gen_name]
            inner_type = generic_inner(main_type, "Option") or main_type
            inner_var = self.emit_encode_value(
                inner,
                value_name,
                inner_type,
                lines,
                indent + "        ",
                f"value_{field_name}",
                record,
                field_type,
            )
            lines.append(
                f"{indent}        {target_expression}.{gen_name} = "
                + (
                    f"Some({inner_var});"
                    if generic_inner(main_type, "Option")
                    else f"{inner_var};"
                )
            )
            lines.append(f"{indent}    }}")
            lines.append(f"{indent}}}")
            return
        if type_ref.kind == "nullable":
            inner = type_ref.args[0]
            value_name = f"encoded_{field_name}_value"
            nullable_name = f"encoded_{field_name}_nullable"
            if self.nullable_is_enum(type_ref, record):
                lines.append(
                    f"{indent}let {nullable_name} = {source_expression};"
                )
                lines.append(
                    f"{indent}match {nullable_name} {{"
                )
                lines.append(
                    f"{indent}    {type_ref.name}::Missing => {{"
                    f"{target_expression}.has_{gen_name} = false; }}"
                )
                lines.append(
                    f"{indent}    {type_ref.name}::Present({nullable_name}_inner) => {{"
                )
                lines.append(
                    f"{indent}        {target_expression}.has_{gen_name} = true;"
                )
                lines.append(
                    f"{indent}        {target_expression}.{gen_name}_is_null = "
                    f"{nullable_name}_inner.is_none();"
                )
                lines.append(
                    f"{indent}        if let Some({value_name}) = {nullable_name}_inner {{"
                )
                main_type = generated_fields[gen_name]
                inner_type = generic_inner(main_type, "Option") or main_type
                inner_var = self.emit_encode_value(
                    inner,
                    value_name,
                    inner_type,
                    lines,
                    indent + "            ",
                    f"value_{field_name}",
                    record,
                    field_type,
                )
                lines.append(
                    f"{indent}            {target_expression}.{gen_name} = "
                    + (
                        f"Some({inner_var});"
                        if generic_inner(main_type, "Option")
                        else f"{inner_var};"
                    )
                )
                lines.append(f"{indent}        }}")
                lines.append(f"{indent}    }}")
                lines.append(f"{indent}}}")
            else:
                lines.append(f"{indent}{target_expression}.has_{gen_name} = true;")
                lines.append(
                    f"{indent}let {nullable_name} = {source_expression};"
                )
                lines.append(
                    f"{indent}let {type_ref.name}({nullable_name}_inner) = {nullable_name};"
                )
                lines.append(
                    f"{indent}{target_expression}.{gen_name}_is_null = {nullable_name}_inner.is_none();"
                )
                lines.append(f"{indent}if let Some({value_name}) = {nullable_name}_inner {{")
                main_type = generated_fields[gen_name]
                inner_type = generic_inner(main_type, "Option") or main_type
                inner_var = self.emit_encode_value(
                    inner,
                    value_name,
                    inner_type,
                    lines,
                    indent + "    ",
                    f"value_{field_name}",
                    record,
                    field_type,
                )
                lines.append(
                    f"{indent}    {target_expression}.{gen_name} = "
                    + (
                        f"Some({inner_var});"
                        if generic_inner(main_type, "Option")
                        else f"{inner_var};"
                    )
                )
                lines.append(f"{indent}}}")
            return
        if type_ref.kind == "option":
            inner = type_ref.args[0]
            value_name = f"encoded_{field_name}_value"
            if f"has_{gen_name}" in generated_fields:
                lines.append(
                    f"{indent}{target_expression}.has_{gen_name} = {source_expression}.is_some();"
                )
                lines.append(
                    f"{indent}if let Some({value_name}) = {source_expression} {{"
                )
                main_type = generated_fields[gen_name]
                inner_type = generic_inner(main_type, "Option") or main_type
                inner_var = self.emit_encode_value(
                    inner,
                    value_name,
                    inner_type,
                    lines,
                    indent + "    ",
                    f"value_{field_name}",
                    record,
                    field_type,
                )
                lines.append(
                    f"{indent}    {target_expression}.{gen_name} = "
                    + (
                        f"Some({inner_var});"
                        if generic_inner(main_type, "Option")
                        else f"{inner_var};"
                    )
                )
                lines.append(f"{indent}}}")
                return
            gtype = generated_fields.get(gen_name)
            if gtype is None:
                raise RuntimeError(
                    f"missing generated field {gen_name} on {record.name}.{field_name}"
                )
            inner_gtype = generic_inner(gtype, "Option")
            if inner_gtype is None:
                raise RuntimeError(
                    f"option field {record.name}.{field_name} has generated type {gtype}"
                )
            lines.append(
                f"{indent}if let Some({value_name}) = {source_expression} {{"
            )
            inner_var = self.emit_encode_value(
                inner,
                value_name,
                inner_gtype,
                lines,
                indent + "    ",
                f"value_{field_name}",
                record,
                field_type,
            )
            lines.append(
                f"{indent}    {target_expression}.{gen_name} = Some({inner_var});"
            )
            lines.append(f"{indent}}}")
            return
        main_type = generated_fields.get(gen_name)
        if main_type is None:
            raise RuntimeError(
                f"missing generated field {gen_name} on {record.name}.{field_name}"
            )
        inner_type = generic_inner(main_type, "Option") or main_type
        inner_var = self.emit_encode_value(
            type_ref,
            source_expression,
            inner_type,
            lines,
            indent,
            f"value_{field_name}",
            record,
            field_type,
        )
        assign_generated(main_type, inner_var, indent)

    def decode_struct_like(
        self,
        record: schema.Record,
        generated_name: str,
        function_name: str,
        *,
        skip_fields: set[str] | None = None,
    ) -> None:
        skip_fields = skip_fields or set()
        generated_fields = self.generated_fields_for(generated_name, record)
        lines = [
            f"pub(crate) fn {function_name}(",
            f"    source: &wire::{generated_name}T,",
            f") -> Result<{record.name}, String> {{",
        ]
        if is_tagged_enum(record):
            kind_name = record.table_name + "KindV1"
            tag_field = "kind" if "kind" in generated_fields else "tag"
            lines.append(f"    match source.{tag_field} {{")
            variant_names = schema.variant_generated_fields(record)
            for variant in record.variants:
                lines.append(f"        wire::{kind_name}::{variant} => {{")
                field_names: list[str] = []
                for field_name, field_type, field_attrs in record.variant_fields.get(
                    variant, []
                ):
                    if field_name in skip_fields:
                        continue
                    variable = "field_" + field_name
                    self.decode_field(
                        record,
                        field_name,
                        field_type,
                        generated_fields,
                        lines,
                        "            ",
                        "source",
                        generated_name=variant_names[(variant, field_name)],
                        field_attrs=field_attrs,
                    )
                    field_names.append(f"{field_name}: {variable}")
                joined = ", ".join(field_names)
                lines.append(f"            Ok({record.name}::{variant} {{ {joined} }})")
                lines.append("        }")
            lines.append(
                f"        _ => Err(\"unsupported {record.name} tag\".to_owned()),"
            )
            lines.append("    }")
        else:
            field_names: list[str] = []
            for field_name, field_type, field_attrs in record.fields:
                if field_name in skip_fields:
                    continue
                variable = self.decode_field(
                    record,
                    field_name,
                    field_type,
                    generated_fields,
                    lines,
                    "    ",
                    "source",
                    field_attrs=field_attrs,
                )
                field_names.append(f"{field_name}: {variable}")
            lines.append(f"    Ok({record.name} {{")
            for field in field_names:
                lines.append(f"        {field},")
            lines.append("    })")
        lines.append("}")
        lines.append("")
        self.append(record, function_name, lines)

    def encode_struct_like(
        self,
        record: schema.Record,
        generated_name: str,
        function_name: str,
        *,
        skip_fields: set[str] | None = None,
    ) -> None:
        skip_fields = skip_fields or set()
        generated_fields = self.generated_fields_for(generated_name, record)
        lines = [
            f"pub(crate) fn {function_name}(",
            f"    source: {record.name},",
            f") -> Result<wire::{generated_name}T, String> {{",
            f"    let mut output = wire::{generated_name}T::default();",
        ]
        if is_tagged_enum(record):
            kind_name = record.table_name + "KindV1"
            tag_field = "kind" if "kind" in generated_fields else "tag"
            lines.append("    match source {")
            variant_names = schema.variant_generated_fields(record)
            for variant in record.variants:
                fields = [
                    (field_name, field_type)
                    for field_name, field_type, _ in record.variant_fields.get(variant, [])
                    if field_name not in skip_fields
                ]
                bindings = ", ".join(field_name for field_name, _ in fields)
                lines.append(f"        {record.name}::{variant} {{ {bindings} }} => {{")
                lines.append(
                    f"            output.{tag_field} = wire::{kind_name}::{variant};"
                )
                for field_name, field_type in fields:
                    self.encode_field(
                        record,
                        field_name,
                        field_type,
                        generated_fields,
                        lines,
                        "            ",
                        field_name,
                        "output",
                        generated_name=variant_names[(variant, field_name)],
                    )
                lines.append("        }")
            lines.append("    }")
        else:
            for field_name, field_type, _ in record.fields:
                if field_name in skip_fields:
                    continue
                self.encode_field(
                    record,
                    field_name,
                    field_type,
                    generated_fields,
                    lines,
                    "    ",
                    f"source.{field_name}",
                    "output",
                )
        lines.append("    Ok(output)")
        lines.append("}")
        lines.append("")
        self.append(record, function_name, lines)

    def append(self, record: schema.Record, function_name: str, lines: list[str]) -> None:
        if record.crate == "sxb-abi":
            root = ABI_ROOT
        elif record.crate == "sxb-application":
            root = APPLICATION_ROOT
        else:
            raise RuntimeError(f"unsupported record crate {record.crate}")
        relative = record.path.relative_to(root)
        generated_path = relative.parent / "wire_generated" / f"{relative.stem}.rs"
        self.files[root / generated_path].extend(lines)

    def generate_records(self) -> None:
        for record in self.reachable.values():
            if record.crate == "sxb-abi":
                pass
            elif record.crate != "sxb-application" or record.path.name != "host_runtime_bootstrap.rs":
                continue
            table_name = self.wire_table_name(record)
            generated = self.generated.get(table_name + "T")
            if generated is None:
                continue
            suffix = function_suffix(table_name)
            if has_derive(record, "Deserialize"):
                self.decode_struct_like(record, table_name, "decode_" + suffix)
            if has_derive(record, "Serialize"):
                self.encode_struct_like(record, table_name, "encode_" + suffix)

    def generate_operations(self) -> None:
        typed_handler_overrides = {
            78: "project_condition_rows_typed",
            79: "project_feed_typed",
            85: "normalize_check_typed",
            86: "project_report_typed",
            127: "resolve_typed",
            128: "evaluate_typed",
        }
        for code in sorted(schema.OP_BINDINGS):
            if code not in schema.OP_NAMES:
                continue
            request_descriptor, result_descriptor = schema.OP_BINDINGS[code]
            request_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}RequestV1"
            result_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1"
            if request_descriptor[0] == "record":
                record = schema.SchemaGenerator().find_record(
                    request_descriptor[1], request_descriptor[2]
                )
                if record.crate == "sxb-abi":
                    self.decode_struct_like(
                        record,
                        request_name,
                        f"decode_op_{code:03}_request",
                    )
            if result_descriptor[0] == "record":
                record = schema.SchemaGenerator().find_record(
                    result_descriptor[1], result_descriptor[2]
                )
                if record.crate == "sxb-abi":
                    business_status = (
                        record.path.name == "live_runtime_dividends.rs"
                        and record.name == "DividendCommandResult"
                    ) or (
                        record.path.name == "live_runtime_company_lifecycle.rs"
                        and record.name == "CompanyLifecycleCommandResult"
                    )
                    self.encode_struct_like(
                        record,
                        result_name,
                        f"encode_op_{code:03}_result",
                        skip_fields=(
                            {
                                "schema_version",
                                "diagnostic_code",
                                "diagnostic",
                            }
                            if business_status
                            else {
                                "schema_version",
                                "status",
                                "diagnostic_code",
                                "diagnostic",
                            }
                        ),
                    )
                    field_types = {
                        field_name: field_type
                        for field_name, field_type, _ in record.fields
                    }
                    field_names = set(field_types)
                    if (
                        not business_status
                        and "status" in field_names
                        and not field_types["status"].startswith("Option<")
                    ):
                        lines = [
                            f"pub(crate) fn op_{code:03}_result_meta(",
                            f"    source: &{record.name},",
                            ") -> Result<(wire::LiveStatus, Option<String>, Option<String>), String> {",
                            "    let status_name = source.status.to_string();",
                            "    let status = wire::LiveStatus::ENUM_VALUES",
                            "        .iter()",
                            "        .copied()",
                            "        .find(|candidate| candidate.variant_name() == Some(status_name.as_str()))",
                            "        .ok_or_else(|| format!(\"unknown live status: {status_name}\"))?;",
                        ]
                        if "diagnostic_code" in field_names:
                            lines.append(
                                "    let diagnostic_code = source.diagnostic_code.as_ref().map(ToString::to_string);"
                            )
                        else:
                            lines.append("    let diagnostic_code = None;")
                        if "diagnostic" in field_names:
                            lines.append("    let diagnostic = source.diagnostic.clone();")
                        else:
                            lines.append("    let diagnostic = None;")
                        lines.extend(
                            [
                                "    Ok((status, diagnostic_code, diagnostic))",
                                "}",
                                "",
                            ]
                        )
                        self.append(record, f"op_{code:03}_result_meta", lines)

        for code in sorted(schema.OP_BINDINGS):
            if code not in schema.OP_NAMES:
                continue
            _, result_descriptor = schema.OP_BINDINGS[code]
            if result_descriptor[0] != "table":
                continue
            table_name = result_descriptor[1]
            model = TABLE_RESULT_MODELS.get(table_name)
            if model is None:
                continue
            result_record = schema.SchemaGenerator().find_record(*model)
            result_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1"
            encoder = "encode_" + function_suffix(table_name)
            if code in OPTIONAL_TABLE_RESULT_CODES:
                lines = [
                    f"pub(crate) fn encode_op_{code:03}_result(",
                    f"    source: Option<{result_record.name}>,",
                    f") -> Result<wire::{result_name}T, String> {{",
                    f"    let mut output = wire::{result_name}T::default();",
                    "    if let Some(source) = source {",
                    f"        let payload = {encoder}(source)?;",
                    "        output.payload = Some(Box::new(payload));",
                    "    }",
                    "    Ok(output)",
                    "}",
                    "",
                ]
            else:
                lines = [
                    f"pub(crate) fn encode_op_{code:03}_result(",
                    f"    source: {result_record.name},",
                    f") -> Result<wire::{result_name}T, String> {{",
                    f"    let payload = {encoder}(source)?;",
                    f"    let mut output = wire::{result_name}T::default();",
                    "    output.payload = Some(Box::new(payload));",
                    "    Ok(output)",
                    "}",
                    "",
                ]
            self.append(result_record, f"encode_op_{code:03}_result", lines)

        for code in sorted(schema.OP_BINDINGS):
            if code not in schema.OP_NAMES:
                continue
            request_descriptor, result_descriptor = schema.OP_BINDINGS[code]
            if request_descriptor[0] != "record" or result_descriptor[0] != "record":
                continue
            request_record = schema.SchemaGenerator().find_record(
                request_descriptor[1], request_descriptor[2]
            )
            result_record = schema.SchemaGenerator().find_record(
                result_descriptor[1], result_descriptor[2]
            )
            if request_record.crate != "sxb-abi" or result_record.crate != "sxb-abi":
                continue
            request_source = request_record.path.read_text(encoding="utf-8")
            typed_handlers = re.findall(
                r"(?:pub(?:\([^)]*\))?\s+)?fn\s+([a-z0-9_]+_typed)\s*\(\s*_?request\s*:",
                request_source,
            )
            handler = typed_handler_overrides.get(code)
            if handler is None and len(typed_handlers) == 1:
                handler = typed_handlers[0]
            if handler is None:
                continue
            request_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}RequestV1"
            result_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1"
            meta_call = self.target_call(
                result_record,
                f"op_{code:03}_result_meta",
                request_record,
            )
            encode_call = self.target_call(
                result_record,
                f"encode_op_{code:03}_result",
                request_record,
            )
            lines = [
                f"pub(crate) fn invoke_op_{code:03}(",
                "    handle_id: u64,",
                f"    request: &wire::{request_name}T,",
                ") -> Result<(wire::LiveStatus, Option<String>, Option<String>, wire::"
                + result_name
                + "T), String> {",
                "    if handle_id != 0 {",
                f"        return Err(\"operation {code} requires handleId 0\".to_owned());",
                "    }",
                f"    let decoded = decode_op_{code:03}_request(request)?;",
                f"    let result = {handler}(decoded);",
                f"    let (status, diagnostic_code, diagnostic) = {meta_call}(&result)?;",
                f"    let body = {encode_call}(result)?;",
                "    Ok((status, diagnostic_code, diagnostic, body))",
                "}",
                "",
            ]
            self.append(
                request_record,
                f"invoke_op_{code:03}",
                lines,
            )
            self.typed_invocations[code] = self.current_module(request_record)

    def generate_typed_dispatch(self) -> None:
        wire_invocations = {
            84: (
                "live_runtime_handle::terminal_display_settings_policy",
                "op_084_resolve_terminal_display_settings_wire_typed",
            ),
            114: (
                "live_runtime_handle",
                "op_114_bootstrap_host_runtime_wire_typed",
            ),
            117: (
                "live_runtime_handle::market_advance",
                "op_117_advance_market_session_wire_typed",
            ),
            125: (
                "live_runtime_handle::wallet_short_transaction",
                "op_125_wallet_short_transaction_wire_typed",
            ),
            129: (
                "live_runtime_player_settings_policy",
                "op_129_resolve_player_settings_policy_wire_typed",
            ),
            157: (
                "live_runtime_handle::merged_settings_json",
                "op_157_normalize_merged_settings_json_wire_typed",
            ),
        }
        lines = [
            "// @generated by protocol/generate_wire_bindings.py; do not edit.",
            "use sxb_protocol::{",
            "    OperationRequestHighT, OperationRequestLowT, OperationResultHighT, OperationResultLowT,",
            "};",
            "",
            "#[rustfmt::skip]",
            "pub(crate) fn dispatch_typed_arms(",
            "    handle_id: u64,",
            "    operation: u16,",
            "    body: OperationRequestLowT,",
            "    high: OperationRequestHighT,",
            ") -> Result<super::TypedSuccess, super::LiveDispatchFailure> {",
            "    match (operation, body, high) {",
        ]
        for code in sorted(
            set(self.typed_invocations)
            | set(self.live_invocations)
            | set(self.direct_invocations)
            | set(wire_invocations)
        ):
            name = schema.OP_NAMES[code]
            pascal = schema.pascal_operation(name)
            request_variant = f"SxbOp{code:03}{pascal}RequestV1"
            result_variant = f"SxbOp{code:03}{pascal}ResultV1"
            wire_handler = wire_invocations.get(code)
            module = (
                wire_handler[0]
                if wire_handler is not None
                else (
                    self.direct_invocations.get(code)
                    or self.live_invocations.get(code)
                    or self.typed_invocations[code]
                )
            )
            if module.startswith("live_runtime_handle::"):
                path = "super::super::" + module.removeprefix("live_runtime_handle::")
            else:
                path = f"crate::{module}"
            is_low = code < 110
            if is_low:
                match_pattern = (
                    f"({code}, OperationRequestLowT::{request_variant}(request), "
                    "OperationRequestHighT::NONE)"
                )
                low_result = f"OperationResultLowT::{result_variant}(Box::new(result))"
                high_result = "OperationResultHighT::NONE"
            else:
                match_pattern = (
                    f"({code}, OperationRequestLowT::NONE, "
                    f"OperationRequestHighT::{request_variant}(request))"
                )
                low_result = "OperationResultLowT::NONE"
                high_result = f"OperationResultHighT::{result_variant}(Box::new(result))"
            if wire_handler is not None:
                arm_lines = [
                    f"            {path}::{wire_handler[1]}(handle_id, &request)",
                ]
            elif code in self.direct_invocations:
                arm_lines = [
                    f"            {path}::invoke_op_{code:03}_direct(handle_id, &request)",
                ]
            elif code in self.live_invocations:
                arm_lines = [
                    f"            {path}::invoke_op_{code:03}_live(handle_id, &request)",
                ]
            else:
                arm_lines = [
                    f"            let (status, diagnostic_code, diagnostic, result) = {path}::invoke_op_{code:03}(handle_id, &request).map_err(super::LiveDispatchFailure::request)?;",
                    "            Ok(super::TypedSuccess {",
                    "                status,",
                    "                diagnostic_code,",
                    "                diagnostic,",
                    "                handle_id: None,",
                    "                observation: None,",
                    f"                result: {low_result},",
                    f"                high_result: {high_result},",
                    "            })",
                ]
            lines.extend(
                [
                    f"        {match_pattern} => {{",
                    *arm_lines,
                    "        }",
                ]
            )
        lines.extend(
            [
                "        (_, _, _) => Err(super::LiveDispatchFailure::request(\"operation is not enabled on the production typed dispatcher\")),",
                "    }",
                "}",
                "",
            ]
        )
        target = ABI_ROOT / "live_protocol_typed_arms.rs"
        self.extra_files[target] = "\n".join(lines)

    def generate_live_invocations(self) -> None:
        live_handler_overrides = {
            20: "read_borrow_pools_live_typed",
            21: "preview_open_short_live_typed",
            25: "recall_borrow_live_typed",
            26: "execute_buy_in_live_typed",
            27: "accrue_borrow_fee_live_typed",
            30: "read_product_catalog_live_typed",
            37: "read_product_quote_snapshot_live_typed",
            39: "fund_command_live_typed",
            40: "read_fund_snapshot_live_typed",
            41: "read_fund_view_live_typed",
            42: "dividend_command_live_typed",
            43: "read_dividend_snapshot_live_typed",
            44: "read_dividend_view_live_typed",
            100: "company_lifecycle_command_live_typed",
            101: "read_company_lifecycle_snapshot_live_typed",
        }
        requests_per_source: dict[str, int] = defaultdict(int)
        for request_descriptor, _ in schema.OP_BINDINGS.values():
            if request_descriptor[0] == "record":
                requests_per_source[request_descriptor[1]] += 1
        for code in sorted(schema.OP_BINDINGS):
            if code not in schema.OP_NAMES:
                continue
            request_descriptor, result_descriptor = schema.OP_BINDINGS[code]
            if request_descriptor[0] != "record":
                continue
            request_record = schema.SchemaGenerator().find_record(
                request_descriptor[1], request_descriptor[2]
            )
            result_record = self.result_record(result_descriptor)
            if result_record is None:
                continue
            if request_record.crate != "sxb-abi" or result_record.crate != "sxb-abi":
                continue
            source = request_record.path.read_text(encoding="utf-8")
            handlers = re.findall(
                r"(?:pub(?:\([^)]*\))?\s+)?fn\s+([a-z0-9_]+_live_typed)\s*\(\s*_?handle_id\s*:\s*u64\s*,\s*_?request\s*:",
                source,
            )
            handler = live_handler_overrides.get(code)
            if handler is None:
                operation_named = [
                    candidate
                    for candidate in handlers
                    if re.match(r"op_\d{3}_", candidate)
                ]
                prefixed = [
                    candidate
                    for candidate in handlers
                    if candidate.startswith(f"op_{code:03}_")
                ]
                if len(prefixed) == 1:
                    handler = prefixed[0]
                elif (
                    len(handlers) == 1
                    and not operation_named
                    and requests_per_source[request_record.path.name] == 1
                ):
                    handler = handlers[0]
            if handler is None:
                continue
            request_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}RequestV1"
            result_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1"
            encode_call = self.target_call(
                result_record,
                f"encode_op_{code:03}_result",
                request_record,
            )
            is_low = code < 110
            low_result = (
                f"sxb_protocol::OperationResultLowT::SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1(Box::new(body))"
                if is_low
                else "sxb_protocol::OperationResultLowT::NONE"
            )
            high_result = (
                "sxb_protocol::OperationResultHighT::NONE"
                if is_low
                else f"sxb_protocol::OperationResultHighT::SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1(Box::new(body))"
            )
            returns_handle = code == 121
            if returns_handle:
                invoke_line = (
                    f"    let (result_handle_id, observation, status_name, result) = "
                    f"{handler}(handle_id, decoded).map_err(|failure| "
                    "crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::from_live_failure(handle_id, failure))?;"
                )
                response_handle = "        handle_id: Some(result_handle_id),"
            else:
                invoke_line = (
                    f"    let (observation, status_name, result) = "
                    f"{handler}(handle_id, decoded).map_err(|failure| "
                    "crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::from_live_failure(handle_id, failure))?;"
                )
                response_handle = "        handle_id: Some(handle_id),"
            lines = [
                f"pub(crate) fn invoke_op_{code:03}_live(",
                "    handle_id: u64,",
                f"    request: &wire::{request_name}T,",
                ") -> Result<crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess, crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure> {",
                f"    let decoded = decode_op_{code:03}_request(request).map_err(crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request)?;",
                invoke_line,
                f"    let body = {encode_call}(result).map_err(crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request)?;",
                "    let status = crate::live_runtime_handle::live_protocol_dispatch::status_from_name(status_name).map_err(crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request)?;",
                "    Ok(crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {",
                "        status,",
                "        diagnostic_code: (status_name == \"REJECTED\").then(|| \"SXB-LIVE-COMMAND-REJECTED\".to_owned()),",
                "        diagnostic: None,",
                response_handle,
                "        observation: Some(crate::live_runtime_handle::live_protocol_dispatch::wire_observation(&observation)),",
                f"        result: {low_result},",
                f"        high_result: {high_result},",
                "    })",
                "}",
                "",
            ]
            self.append(request_record, f"invoke_op_{code:03}_live", lines)
            self.live_invocations[code] = self.current_module(request_record)

    def generate_direct_invocations(self) -> None:
        handlers = {
            144: "op_144_open_diagnostic_session_direct_typed",
            145: "op_145_capture_diagnostic_incident_direct_typed",
            146: "op_146_flush_diagnostic_session_direct_typed",
            147: "op_147_close_diagnostic_session_direct_typed",
        }
        for code, handler in handlers.items():
            request_descriptor, result_descriptor = schema.OP_BINDINGS[code]
            if request_descriptor[0] != "record" or result_descriptor[0] != "record":
                raise RuntimeError(f"direct operation {code} requires record bindings")
            request_record = schema.SchemaGenerator().find_record(
                request_descriptor[1], request_descriptor[2]
            )
            result_record = schema.SchemaGenerator().find_record(
                result_descriptor[1], result_descriptor[2]
            )
            request_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}RequestV1"
            result_name = f"SxbOp{code:03}{schema.pascal_operation(schema.OP_NAMES[code])}ResultV1"
            encode_call = self.target_call(
                result_record,
                f"encode_op_{code:03}_result",
                request_record,
            )
            is_low = code < 110
            low_result = (
                f"sxb_protocol::OperationResultLowT::{result_name}(Box::new(body))"
                if is_low
                else "sxb_protocol::OperationResultLowT::NONE"
            )
            high_result = (
                "sxb_protocol::OperationResultHighT::NONE"
                if is_low
                else f"sxb_protocol::OperationResultHighT::{result_name}(Box::new(body))"
            )
            lines = [
                f"pub(crate) fn invoke_op_{code:03}_direct(",
                "    handle_id: u64,",
                f"    request: &wire::{request_name}T,",
                ") -> Result<crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess, crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure> {",
                f"    let decoded = decode_op_{code:03}_request(request).map_err(crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request)?;",
                f"    let (result_handle_id, status_name, result) = {handler}(handle_id, decoded).map_err(|failure| crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::from_live_failure(handle_id, failure))?;",
                f"    let body = {encode_call}(result).map_err(crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request)?;",
                "    let status = crate::live_runtime_handle::live_protocol_dispatch::status_from_name(status_name).map_err(crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request)?;",
                "    Ok(crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {",
                "        status,",
                "        diagnostic_code: None,",
                "        diagnostic: None,",
                "        handle_id: result_handle_id,",
                "        observation: None,",
                f"        result: {low_result},",
                f"        high_result: {high_result},",
                "    })",
                "}",
                "",
            ]
            self.append(request_record, f"invoke_op_{code:03}_direct", lines)
            self.direct_invocations[code] = self.current_module(request_record)

    def _generated_text(self, lines: list[str]) -> str:
        header = [
            "// @generated by protocol/generate_wire_bindings.py; do not edit.",
            "#[allow(",
            "    dead_code,",
            "    clippy::arithmetic_side_effects,",
            "    clippy::expect_used,",
            "    clippy::panic,",
            "    clippy::unwrap_used,",
            "    private_interfaces,",
            "    unreachable_patterns,",
            "    unused_imports,",
            "    unused_mut,",
            "    unused_variables",
            ")]",
            "#[rustfmt::skip]",
            "mod _wire_generated_bindings {",
            "    use super::super::*;",
            "    use std::collections::{BTreeMap, BTreeSet};",
            "    use sxb_protocol::generated::sxb::protocol as wire;",
            "",
        ]
        body = ["    " + line if line else "" for line in lines]
        return "\n".join(
            header
            + body
            + [
                "}",
                "#[allow(unused_imports)]",
                "pub(crate) use _wire_generated_bindings::*;",
                "",
            ]
        )

    def write(self, check: bool = False) -> None:
        expected_files = {
            path: self._generated_text(lines) for path, lines in self.files.items()
        }
        expected_files.update(self.extra_files)
        active_marker_names = {path.name for path in self.files}
        expected_sources: dict[Path, str] = {}

        for root in (ABI_ROOT, APPLICATION_ROOT):
            for source_path in root.glob("*.rs"):
                if source_path in self.extra_files:
                    continue
                source_text = source_path.read_text(encoding="utf-8")
                updated = source_text
                for match in reversed(
                    list(
                        re.finditer(
                            r"\n*// @sxb-wire-bindings-begin ([^\n]+).*?"
                            r"// @sxb-wire-bindings-end \1\n*",
                            updated,
                            re.S,
                        )
                    )
                ):
                    if match.group(1) not in active_marker_names:
                        updated = updated[: match.start()] + "\n" + updated[match.end() :]
                expected_sources[source_path] = updated

        for generated_path in self.files:
            source_root = (
                ABI_ROOT
                if generated_path.is_relative_to(ABI_ROOT)
                else APPLICATION_ROOT
            )
            relative_source = generated_path.relative_to(source_root)
            relative_generated = relative_source
            source_path = source_root / (relative_source.stem + ".rs")
            if not source_path.is_file():
                raise RuntimeError(
                    f"generated binding source module is missing: {source_path}"
                )
            marker_name = "_sxb_wire_generated_" + re.sub(
                r"[^A-Za-z0-9_]", "_", relative_source.stem
            )
            begin = f"// @sxb-wire-bindings-begin {relative_source.name}"
            end = f"// @sxb-wire-bindings-end {relative_source.name}"
            declaration = "\n".join(
                [
                    begin,
                    f'#[path = "{relative_generated.as_posix()}"]',
                    f"mod {marker_name};",
                    "#[allow(unused_imports)]",
                    f"pub(crate) use {marker_name}::*;",
                    end,
                ]
            )
            source_text = expected_sources[source_path]
            marker_pattern = re.compile(
                rf"{re.escape(begin)}.*?{re.escape(end)}",
                re.S,
            )
            if marker_pattern.search(source_text):
                updated = marker_pattern.sub(declaration, source_text, count=1)
            else:
                test_marker = "\n#[cfg(test)]\nmod tests"
                position = source_text.find(test_marker)
                if position < 0:
                    updated = source_text.rstrip() + "\n\n" + declaration + "\n"
                else:
                    updated = (
                        source_text[:position].rstrip()
                        + "\n\n"
                        + declaration
                        + "\n"
                        + source_text[position:]
                    )
            expected_sources[source_path] = updated

        if check:
            stale: list[str] = []
            for root in (ABI_ROOT, APPLICATION_ROOT):
                generated_dir = root / "wire_generated"
                expected_here = {
                    path.resolve()
                    for path in self.files
                    if path.is_relative_to(root)
                }
                if generated_dir.is_dir():
                    for path in generated_dir.glob("*.rs"):
                        if path.resolve() not in expected_here:
                            stale.append(f"stale generated file: {path}")
            for path, text in expected_files.items():
                if not path.is_file():
                    stale.append(f"missing generated file: {path}")
                elif path.read_text(encoding="utf-8") != text:
                    stale.append(f"stale generated file: {path}")
            for path, text in expected_sources.items():
                if path.is_file() and path.read_text(encoding="utf-8") != text:
                    stale.append(f"stale wire binding marker: {path}")
            if stale:
                for item in stale:
                    print(item, file=sys.stderr)
                raise SystemExit(1)
            print(
                f"Wire bindings are current: {len(self.files)} generated files for "
                f"{len(self.reachable)} reachable records"
            )
            return

        for root in (ABI_ROOT, APPLICATION_ROOT):
            generated_dir = root / "wire_generated"
            if generated_dir.is_dir():
                for stale in generated_dir.glob("*.rs"):
                    stale.unlink()
        for path, text in expected_files.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8", newline="\n")
        for path, text in expected_sources.items():
            if path.is_file() and path.read_text(encoding="utf-8") != text:
                path.write_text(text, encoding="utf-8", newline="\n")


def main() -> None:
    generator = BindingGenerator()
    generator.collect()
    generator.generate_records()
    generator.generate_operations()
    generator.generate_live_invocations()
    generator.generate_direct_invocations()
    generator.generate_typed_dispatch()
    generator.write(check=CHECK_MODE)
    if not CHECK_MODE:
        print(
            f"Generated {len(generator.files)} typed wire binding files for "
            f"{len(generator.reachable)} reachable records and wired source modules"
        )


if __name__ == "__main__":
    main()
