//! 终端显示配置策略的无状态 ABI。
//!
//! 职责：解析 merged settings JSON 中已知显示字段并调用 `sxb-application` 归一策略。
//! 边界：不读取活体句柄、文件、LunaLib、游戏 API、存档或业务账本。

#[cfg(test)]
use serde::Deserialize;
use serde::Serialize;
#[cfg(test)]
use serde_json::{Map, Value};
use sxb_application::{
    resolve_terminal_display_settings, TerminalDisplaySettingsInputV1,
    TerminalDisplaySettingsResolutionV1,
};

const SCHEMA_VERSION: u32 = 1;

macro_rules! wire_table {
    ($ty:path { $($field:ident: $value:expr),* $(,)? }) => {{
        let mut output = <$ty>::default();
        $(output.$field = $value;)*
        output
    }};
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
#[cfg(test)]
struct ResolutionRequest {
    settings: Value,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ResolutionResult {
    schema_version: u32,
    status: &'static str,
    settings: Option<SettingsResult>,
    warnings: Vec<&'static str>,
    diagnostic_code: Option<&'static str>,
}

impl ResolutionResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            settings: None,
            warnings: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SettingsResult {
    abbreviate_large_credit_amounts: bool,
    direction_color_convention: &'static str,
    visible_order_limit: i64,
    visible_fill_limit: i64,
    visible_market_limit: i64,
    visible_industry_limit: i64,
    industry_names_per_market_limit: i64,
    show_economy_preview: bool,
    show_participant_attribution: bool,
    show_diagnostics_workspace: bool,
    initial_workspace: &'static str,
    ui_logging_enabled: bool,
    ui_logging_detailed: bool,
    reduce_motion: bool,
    player_faction_color_preset: &'static str,
}

impl From<TerminalDisplaySettingsResolutionV1> for ResolutionResult {
    fn from(value: TerminalDisplaySettingsResolutionV1) -> Self {
        let settings = value.settings;
        Self {
            schema_version: SCHEMA_VERSION,
            status: "RESOLVED",
            settings: Some(SettingsResult {
                abbreviate_large_credit_amounts: settings.abbreviate_large_credit_amounts,
                direction_color_convention: settings.direction_color_convention.persisted_name(),
                visible_order_limit: settings.visible_order_limit,
                visible_fill_limit: settings.visible_fill_limit,
                visible_market_limit: settings.visible_market_limit,
                visible_industry_limit: settings.visible_industry_limit,
                industry_names_per_market_limit: settings.industry_names_per_market_limit,
                show_economy_preview: settings.show_economy_preview,
                show_participant_attribution: settings.show_participant_attribution,
                show_diagnostics_workspace: settings.show_diagnostics_workspace,
                initial_workspace: settings.initial_workspace.persisted_name(),
                ui_logging_enabled: settings.ui_logging_enabled,
                ui_logging_detailed: settings.ui_logging_detailed,
                reduce_motion: settings.reduce_motion,
                player_faction_color_preset: settings.player_faction_color_preset.persisted_name(),
            }),
            warnings: value
                .warnings
                .into_iter()
                .map(|warning| warning.as_str())
                .collect(),
            diagnostic_code: None,
        }
    }
}

pub(crate) fn op_084_resolve_terminal_display_settings_wire_typed(
    handle_id: u64,
    request: &sxb_protocol::generated::sxb::protocol::SxbOp084ResolveTerminalDisplaySettingsRequestV1T,
) -> Result<
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess,
    crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure,
> {
    if handle_id != 0 {
        return Err(
            crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request(
                "operation 84 requires handleId 0",
            ),
        );
    }
    let Some(settings) = request.settings.as_deref() else {
        return resolve_wire_result(ResolutionResult::invalid("SXB-DISPLAY-SETTINGS-REQUEST"));
    };
    let input = display_input_from_wire(settings);
    resolve_wire_result(resolve_terminal_display_settings(&input).into())
}

pub(crate) fn display_input_from_wire(
    settings: &sxb_protocol::generated::sxb::protocol::SxbTerminalDisplaySettingsInputV1T,
) -> TerminalDisplaySettingsInputV1 {
    TerminalDisplaySettingsInputV1 {
        abbreviate_large_credit_amounts: settings
            .has_abbreviate_large_credit_amounts
            .then_some(settings.abbreviate_large_credit_amounts),
        direction_color_convention: settings.direction_color_convention.clone(),
        visible_order_limit: settings
            .has_visible_order_limit
            .then_some(settings.visible_order_limit),
        visible_fill_limit: settings
            .has_visible_fill_limit
            .then_some(settings.visible_fill_limit),
        visible_market_limit: settings
            .has_visible_market_limit
            .then_some(settings.visible_market_limit),
        visible_industry_limit: settings
            .has_visible_industry_limit
            .then_some(settings.visible_industry_limit),
        industry_names_per_market_limit: settings
            .has_industry_names_per_market_limit
            .then_some(settings.industry_names_per_market_limit),
        show_economy_preview: settings
            .has_show_economy_preview
            .then_some(settings.show_economy_preview),
        show_participant_attribution: settings
            .has_show_participant_attribution
            .then_some(settings.show_participant_attribution),
        show_diagnostics_workspace: settings
            .has_show_diagnostics_workspace
            .then_some(settings.show_diagnostics_workspace),
        initial_workspace: settings.initial_workspace.clone(),
        ui_logging_enabled: settings
            .has_ui_logging_enabled
            .then_some(settings.ui_logging_enabled),
        ui_logging_detailed: settings
            .has_ui_logging_detailed
            .then_some(settings.ui_logging_detailed),
        developer_mode: settings
            .has_developer_mode
            .then_some(settings.developer_mode),
        reduce_motion: settings.has_reduce_motion.then_some(settings.reduce_motion),
        player_faction_color_preset: settings.player_faction_color_preset.clone(),
    }
}

fn resolve_wire_result(
    result: ResolutionResult,
) -> Result<
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess,
    crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure,
> {
    let status =
        crate::live_runtime_handle::live_protocol_dispatch::status_from_name(result.status)
            .map_err(
                crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request,
            )?;
    let settings = result.settings.map(|settings| {
        Box::new(wire_table!(
            sxb_protocol::generated::sxb::protocol::SxbTerminalDisplaySettingsPolicySettingsResultV1T {
                abbreviate_large_credit_amounts: settings.abbreviate_large_credit_amounts,
                direction_color_convention: Some(
                    settings.direction_color_convention.to_owned(),
                ),
                visible_order_limit: settings.visible_order_limit,
                visible_fill_limit: settings.visible_fill_limit,
                visible_market_limit: settings.visible_market_limit,
                visible_industry_limit: settings.visible_industry_limit,
                industry_names_per_market_limit: settings.industry_names_per_market_limit,
                show_economy_preview: settings.show_economy_preview,
                show_participant_attribution: settings.show_participant_attribution,
                show_diagnostics_workspace: settings.show_diagnostics_workspace,
                initial_workspace: Some(settings.initial_workspace.to_owned()),
                ui_logging_enabled: settings.ui_logging_enabled,
                ui_logging_detailed: settings.ui_logging_detailed,
                reduce_motion: settings.reduce_motion,
                player_faction_color_preset: Some(
                    settings.player_faction_color_preset.to_owned(),
                ),
            }
        ))
    });
    let body = wire_table!(
        sxb_protocol::generated::sxb::protocol::SxbOp084ResolveTerminalDisplaySettingsResultV1T {
            settings: settings,
            warnings: Some(result.warnings.into_iter().map(str::to_owned).collect(),),
        }
    );
    Ok(
        crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
            status,
            diagnostic_code: result.diagnostic_code.map(str::to_owned),
            diagnostic: None,
            handle_id: None,
            observation: None,
            result:
                sxb_protocol::OperationResultLowT::SxbOp084ResolveTerminalDisplaySettingsResultV1(
                    Box::new(body),
                ),
            high_result: sxb_protocol::OperationResultHighT::NONE,
        },
    )
}

#[cfg(test)]
pub(crate) fn resolve_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ResolutionResult::invalid("SXB-DISPLAY-SETTINGS-CAPACITY"));
    }
    let request: ResolutionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ResolutionResult::invalid("SXB-DISPLAY-SETTINGS-REQUEST")),
    };
    let Value::Object(root) = request.settings else {
        return serialize(ResolutionResult::invalid("SXB-DISPLAY-SETTINGS-REQUEST"));
    };
    let display = root
        .get("display")
        .and_then(Value::as_object)
        .unwrap_or(&root);
    serialize(resolve_terminal_display_settings(&input(display)).into())
}

#[cfg(test)]
fn input(source: &Map<String, Value>) -> TerminalDisplaySettingsInputV1 {
    TerminalDisplaySettingsInputV1 {
        abbreviate_large_credit_amounts: boolean(source, "abbreviateLargeCreditAmounts"),
        direction_color_convention: text(source, "directionColorConvention"),
        visible_order_limit: integer(source, "visibleOrderLimit"),
        visible_fill_limit: integer(source, "visibleFillLimit"),
        visible_market_limit: integer(source, "visibleMarketLimit"),
        visible_industry_limit: integer(source, "visibleIndustryLimit"),
        industry_names_per_market_limit: integer(source, "industryNamesPerMarketLimit"),
        show_economy_preview: boolean(source, "showEconomyPreview"),
        show_participant_attribution: boolean(source, "showParticipantAttribution"),
        show_diagnostics_workspace: boolean(source, "showDiagnosticsWorkspace"),
        initial_workspace: text(source, "initialWorkspace"),
        ui_logging_enabled: boolean(source, "uiLoggingEnabled"),
        ui_logging_detailed: boolean(source, "uiLoggingDetailed"),
        developer_mode: boolean(source, "developerMode"),
        reduce_motion: boolean(source, "reduceMotion"),
        player_faction_color_preset: text(source, "playerFactionColorPreset"),
    }
}

#[cfg(test)]
fn boolean(source: &Map<String, Value>, key: &str) -> Option<bool> {
    source.get(key).and_then(Value::as_bool)
}

#[cfg(test)]
fn integer(source: &Map<String, Value>, key: &str) -> Option<i64> {
    source.get(key).and_then(Value::as_i64)
}

#[cfg(test)]
fn text(source: &Map<String, Value>, key: &str) -> Option<String> {
    source.get(key).and_then(Value::as_str).map(str::to_owned)
}

#[cfg(test)]
fn serialize(result: ResolutionResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"settings\":null,\"warnings\":[],\"diagnosticCode\":\"SXB-DISPLAY-SETTINGS-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_terminal_display_settings_policy.rs
#[path = "wire_generated/live_runtime_terminal_display_settings_policy.rs"]
mod _sxb_wire_generated_live_runtime_terminal_display_settings_policy;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_terminal_display_settings_policy::*;
// @sxb-wire-bindings-end live_runtime_terminal_display_settings_policy.rs

#[cfg(test)]
mod tests {
    use super::resolve_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn resolves_nested_display_settings_and_defaults() {
        let result = parse(&resolve_json(
            r#"{"settings":{"display":{"directionColorConvention":"red_up_green_down","playerFactionColorPreset":"green","visibleOrderLimit":12,"visibleFillLimit":14,"visibleMarketLimit":20,"visibleIndustryLimit":40,"industryNamesPerMarketLimit":6,"initialWorkspace":"overview","showParticipantAttribution":false,"reduceMotion":true}}}"#,
        ));
        assert_eq!(result["status"], "RESOLVED");
        assert_eq!(result["settings"]["directionColorConvention"], "CHINESE");
        assert_eq!(result["settings"]["playerFactionColorPreset"], "GREEN");
        assert_eq!(result["settings"]["visibleOrderLimit"], 12);
        assert_eq!(result["settings"]["initialWorkspace"], "instrument");
        assert_eq!(result["settings"]["showParticipantAttribution"], false);
        assert_eq!(result["warnings"].as_array().expect("warnings").len(), 0);
    }

    #[test]
    fn resolves_root_fallback_hidden_diagnostics_and_logging_gate() {
        let result = parse(&resolve_json(
            r#"{"settings":{"showDiagnosticsWorkspace":false,"initialWorkspace":"diagnostics","uiLoggingEnabled":false,"developerMode":true,"visibleOrderLimit":0}}"#,
        ));
        assert_eq!(result["status"], "RESOLVED");
        assert_eq!(result["settings"]["initialWorkspace"], "instrument");
        assert_eq!(result["settings"]["uiLoggingEnabled"], false);
        assert_eq!(result["settings"]["uiLoggingDetailed"], false);
        assert_eq!(result["warnings"].as_array().expect("warnings").len(), 2);
        assert!(result["warnings"]
            .as_array()
            .expect("warnings")
            .contains(&Value::String("INVALID_VISIBLE_ORDER_LIMIT".to_owned())));
        assert!(result["warnings"]
            .as_array()
            .expect("warnings")
            .contains(&Value::String("HIDDEN_DIAGNOSTICS_WORKSPACE".to_owned())));
    }

    #[test]
    fn non_object_and_extra_top_level_fields_fail_closed() {
        let non_object = parse(&resolve_json(r#"{"settings":[]}"#));
        assert_eq!(non_object["diagnosticCode"], "SXB-DISPLAY-SETTINGS-REQUEST");
        let extra = parse(&resolve_json(r#"{"settings":{},"extra":true}"#));
        assert_eq!(extra["diagnosticCode"], "SXB-DISPLAY-SETTINGS-REQUEST");
        assert!(extra["settings"].is_null());
    }
}
