//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/ui_data_chain_validator.rs
//! Crate：sxb-application
//!
//! 职责：
//!   通过完整 JSON 清单和逐项负例验证 UI 数据链、状态语义、后置条件、视口与装饰白名单门禁。
//!
//! 边界与不变量：
//!   测试只构造离线清单，不启动游戏、不访问 JNI 或真实 UI；所有失败必须返回稳定错误码与摘要。
//!
//! 已知风险：
//!   本集成测试证明验证器规则，不证明真实页面 inventory 已完整生成，也不覆盖游戏内绘制和命中。
//!
//! 最近修改：2026-12-20 07:54:41 +08:00
//! SXB-RUST-FILE-HEADER:END

use serde_json::{json, Value};
use sxb_application::{
    validate_ui_data_chain_json, UiDataChainErrorCodeV1, UiDataChainValidationReportV1,
};

const VALID_MANIFEST_JSON: &str = r##"
{
  "schema_version": "SXB_UI_DATA_CHAIN_MANIFEST_V1",
  "manifest_id": "terminal-main",
  "inventory": {
    "complete": true,
    "expected": [
      {
        "id": "market.quote.last",
        "surface": "market.table",
        "kind": "DYNAMIC_FIELD"
      },
      {
        "id": "account.orders.rows",
        "surface": "account.orders",
        "kind": "DYNAMIC_FIELD"
      },
      {
        "id": "market.quote.total_count",
        "surface": "market.table",
        "kind": "DYNAMIC_FIELD"
      },
      {
        "id": "market.quote.visible_count",
        "surface": "market.table",
        "kind": "DYNAMIC_FIELD"
      },
      {
        "id": "order.submit",
        "surface": "order.ticket",
        "kind": "INTERACTIVE_CONTROL"
      }
    ]
  },
  "decoration_constants": [
    {
      "key": "shell.header.divider",
      "value": "#374151"
    }
  ],
  "entries": [
    {
      "id": "market.quote.last",
      "kind": "DYNAMIC_FIELD",
      "sources": [
        {
          "name": "LiveCommittedStateV1.market.quotes[].last_price_raw",
          "owner": "RUST_COMMITTED_SNAPSHOT",
          "read_only": true
        }
      ],
      "abi_field": "quote.last_price_raw",
      "parser": {
        "name": "StrictMarketQuoteViewParserV1",
        "strict": true
      },
      "view_model": {
        "field": "quote.last_price_text",
        "read_only": true,
        "consumers": [
          "MarketTablePainter.paintLastPrice"
        ]
      },
      "handlers": {
        "draw": "MarketTablePainter.paintLastPrice"
      },
      "state_semantics": {
        "AVAILABLE": "显示 committed 最新价文本",
        "EMPTY": "显示空价占位，不伪造数值",
        "UNAVAILABLE": "显示不可用短码且保持只读",
        "STALE": "显示最后 committed 快照并标注 STALE",
        "UNSUPPORTED": "显示不支持短码且不换算",
        "UNBOUND": "显示未绑定短码且不注册动作"
      },
      "viewport": {
        "capacity": 20,
        "overflow_policy": "SCROLL",
        "total_count_field": "market.quote.total_count",
        "visible_count_field": "market.quote.visible_count"
      }
    },
    {
      "id": "account.orders.rows",
      "kind": "DYNAMIC_FIELD",
      "sources": [
        {
          "name": "LiveCommittedStateV1.account.orders.rows[]",
          "owner": "RUST_COMMITTED_SNAPSHOT",
          "read_only": true
        }
      ],
      "abi_field": "account.orders.rows",
      "parser": {
        "name": "StrictOrdersViewParserV1",
        "strict": true
      },
      "view_model": {
        "field": "account.orders.rows",
        "read_only": true,
        "consumers": [
          "OrdersTablePainter.paintRows"
        ]
      },
      "handlers": {
        "draw": "OrdersTablePainter.paintRows"
      },
      "state_semantics": {
        "AVAILABLE": "显示 committed 订单行",
        "EMPTY": "显示空订单列表",
        "UNAVAILABLE": "显示不可用短码",
        "STALE": "只展示最后 committed 订单快照",
        "UNSUPPORTED": "显示不支持短码",
        "UNBOUND": "显示未绑定短码"
      }
    },
    {
      "id": "market.quote.total_count",
      "kind": "DYNAMIC_FIELD",
      "sources": [
        {
          "name": "LiveCommittedStateV1.market.quote.total_count",
          "owner": "RUST_COMMITTED_SNAPSHOT",
          "read_only": true
        }
      ],
      "abi_field": "market.quote.total_count",
      "parser": {
        "name": "StrictMarketQuoteViewParserV1",
        "strict": true
      },
      "view_model": {
        "field": "market.quote.total_count",
        "read_only": true,
        "consumers": [
          "MarketTablePainter.paintTotalCount"
        ]
      },
      "handlers": {
        "draw": "MarketTablePainter.paintTotalCount"
      },
      "state_semantics": {
        "AVAILABLE": "显示 committed 行情总量",
        "EMPTY": "显示零总量",
        "UNAVAILABLE": "显示不可用短码",
        "STALE": "只展示最后 committed 总量",
        "UNSUPPORTED": "显示不支持短码",
        "UNBOUND": "显示未绑定短码"
      }
    },
    {
      "id": "market.quote.visible_count",
      "kind": "DYNAMIC_FIELD",
      "sources": [
        {
          "name": "LiveCommittedStateV1.market.quote.visible_count",
          "owner": "RUST_COMMITTED_SNAPSHOT",
          "read_only": true
        }
      ],
      "abi_field": "market.quote.visible_count",
      "parser": {
        "name": "StrictMarketQuoteViewParserV1",
        "strict": true
      },
      "view_model": {
        "field": "market.quote.visible_count",
        "read_only": true,
        "consumers": [
          "MarketTablePainter.paintVisibleCount"
        ]
      },
      "handlers": {
        "draw": "MarketTablePainter.paintVisibleCount"
      },
      "state_semantics": {
        "AVAILABLE": "显示 committed 当前可见数量",
        "EMPTY": "显示零可见数量",
        "UNAVAILABLE": "显示不可用短码",
        "STALE": "只展示最后 committed 可见数量",
        "UNSUPPORTED": "显示不支持短码",
        "UNBOUND": "显示未绑定短码"
      }
    },
    {
      "id": "order.submit",
      "kind": "INTERACTIVE_CONTROL",
      "sources": [
        {
          "name": "LiveCommittedStateV1.order_ticket.preview",
          "owner": "RUST_COMMITTED_SNAPSHOT",
          "read_only": true
        }
      ],
      "abi_field": "order_ticket.preview",
      "parser": {
        "name": "StrictOrderTicketPreviewParserV1",
        "strict": true
      },
      "view_model": {
        "field": "order_ticket.submit_state",
        "read_only": true,
        "consumers": [
          "OrderTicketPainter.paintSubmit",
          "OrderTicketHitTester.hitSubmit"
        ]
      },
      "handlers": {
        "draw": "OrderTicketPainter.paintSubmit",
        "hit": "OrderTicketHitTester.hitSubmit"
      },
      "state_semantics": {
        "AVAILABLE": "按 committed preview 启用提交按钮",
        "EMPTY": "无票据时隐藏按钮并保留空态",
        "UNAVAILABLE": "禁用按钮并显示稳定原因",
        "STALE": "禁用命令入口并只展示旧快照",
        "UNSUPPORTED": "禁用按钮并显示不支持原因",
        "UNBOUND": "禁用按钮并显示未绑定原因"
      },
      "action": {
        "action_id": "SUBMIT_ORDER",
        "postcondition": {
          "changed_view_model_fields": [
            "order_ticket.submit_state",
            "account.orders.rows"
          ],
          "requires_committed_refresh": true
        }
      }
    },
    {
      "id": "shell.header.divider",
      "kind": "DECORATION_CONSTANT",
      "decoration_key": "shell.header.divider",
      "constant_value": "#374151"
    }
  ]
}
"##;

#[test]
fn ui_data_chain_validator_complete_manifest_passes_with_full_coverage_and_summary(
) -> Result<(), Box<dyn std::error::Error>> {
    let report = validate_ui_data_chain_json(VALID_MANIFEST_JSON);

    assert!(report.passed, "{:?}", report.violations);
    assert!(report.error_codes.is_empty());
    assert!(report.violations.is_empty());
    assert_eq!(report.summary.manifest_id, "terminal-main");
    assert_eq!(report.summary.entry_count, 6);
    assert_eq!(report.summary.dynamic_field_count, 4);
    assert_eq!(report.summary.interactive_control_count, 1);
    assert_eq!(report.summary.decoration_constant_count, 1);
    assert_eq!(report.summary.expected_inventory_count, 5);
    assert_eq!(report.summary.covered_inventory_count, 5);
    assert!(report.summary.coverage_complete);
    assert_eq!(report.summary.passed_entry_count, 6);
    assert_eq!(report.summary.failed_entry_count, 0);
    assert_eq!(report.summary.violation_count, 0);
    assert!(report.summary.text.starts_with("UI DATA CHAIN PASS"));
    assert!(report.summary.text.contains("coverage=5/5 complete=true"));
    Ok(())
}

#[test]
fn ui_data_chain_validator_missing_source_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["sources"] = json!([]);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::MissingSource);
    assert_entry_failed(&report, "market.quote.last");
    Ok(())
}

#[test]
fn ui_data_chain_validator_missing_consumer_is_rejected() -> Result<(), Box<dyn std::error::Error>>
{
    let mut value = valid_manifest_value()?;
    value["entries"][0]["view_model"]["consumers"] = json!([]);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::MissingViewModelConsumer);
    Ok(())
}

#[test]
fn ui_data_chain_validator_missing_draw_handler_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["handlers"]["draw"] = Value::Null;

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::MissingDrawHandler);
    Ok(())
}

#[test]
fn ui_data_chain_validator_missing_hit_handler_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][4]["handlers"]["hit"] = Value::Null;

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::MissingHitHandler);
    Ok(())
}

#[test]
fn ui_data_chain_validator_click_without_observable_effect_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][4]["action"]["postcondition"]["changed_view_model_fields"] = json!([]);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::ClickWithoutEffect);
    Ok(())
}

#[test]
fn ui_data_chain_validator_fixed_constant_masquerading_as_dynamic_value_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["sources"][0]["owner"] = json!("DECORATION_CONSTANT");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::ConstantAsDynamicValue);
    Ok(())
}

#[test]
fn ui_data_chain_validator_legacy_java_state_read_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["sources"][0]["owner"] = json!("LEGACY_JAVA_STATE");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::LegacyJavaStateSource);
    Ok(())
}

#[test]
fn ui_data_chain_validator_silent_viewport_truncation_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["viewport"]["overflow_policy"] = json!("SILENT_TRUNCATE");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::SilentViewportTruncation);
    Ok(())
}

#[test]
fn ui_data_chain_validator_missing_state_semantics_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    let Some(state_semantics) = value["entries"][0]["state_semantics"].as_object_mut() else {
        return Err("state_semantics 必须是对象".into());
    };
    state_semantics.remove("STALE");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::MissingStateSemantics);
    assert!(report
        .violations
        .iter()
        .any(|violation| violation.path.ends_with(".STALE")));
    Ok(())
}

#[test]
fn ui_data_chain_validator_non_strict_parser_is_rejected() -> Result<(), Box<dyn std::error::Error>>
{
    let mut value = valid_manifest_value()?;
    value["entries"][0]["parser"]["strict"] = json!(false);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::NonStrictParser);
    Ok(())
}

#[test]
fn ui_data_chain_validator_decoration_constant_must_be_whitelisted(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][5]["decoration_key"] = json!("shell.header.unknown");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::DecorationNotWhitelisted);
    Ok(())
}

#[test]
fn ui_data_chain_validator_incomplete_inventory_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["inventory"]["complete"] = json!(false);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::InventoryIncomplete);
    assert!(!report.summary.coverage_complete);
    Ok(())
}

#[test]
fn ui_data_chain_validator_dynamic_entry_outside_inventory_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    if let Some(expected) = value["inventory"]["expected"].as_array_mut() {
        expected.pop();
    } else {
        return Err("inventory.expected 必须是数组".into());
    }

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::EntryNotInInventory);
    assert!(!report.summary.coverage_complete);
    Ok(())
}

#[test]
fn ui_data_chain_validator_uncovered_inventory_item_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["inventory"]["expected"][0]["id"] = json!("market.quote.missing");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::UncoveredInventoryItem);
    assert!(!report.summary.coverage_complete);
    Ok(())
}

#[test]
fn ui_data_chain_validator_missing_decoration_whitelist_field_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    let Some(root) = value.as_object_mut() else {
        return Err("清单根节点必须是对象".into());
    };
    root.remove("decoration_constants");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::InvalidJson);
    Ok(())
}

#[test]
fn ui_data_chain_validator_decoration_value_must_be_explicit_and_match_whitelist(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut missing_value = valid_manifest_value()?;
    let Some(decoration) = missing_value["entries"][5].as_object_mut() else {
        return Err("装饰条目必须是对象".into());
    };
    decoration.remove("constant_value");
    let missing_report = validate_value(&missing_value)?;
    assert_failure(
        &missing_report,
        UiDataChainErrorCodeV1::DecorationValueMismatch,
    );

    let mut mismatched_value = valid_manifest_value()?;
    mismatched_value["entries"][5]["constant_value"] = json!("#111111");
    let mismatched_report = validate_value(&mismatched_value)?;
    assert_failure(
        &mismatched_report,
        UiDataChainErrorCodeV1::DecorationValueMismatch,
    );
    Ok(())
}

#[test]
fn ui_data_chain_validator_decoration_entry_cannot_smuggle_dynamic_chain_or_legacy_source(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][5]["sources"] = json!([
        {
            "name": "LegacyUiState.quote",
            "owner": "LEGACY_JAVA_STATE",
            "read_only": true
        }
    ]);
    value["entries"][5]["abi_field"] = json!("legacy.quote");

    let report = validate_value(&value)?;
    assert_failure(
        &report,
        UiDataChainErrorCodeV1::DecorationDeclaresDynamicChain,
    );
    assert_failure(&report, UiDataChainErrorCodeV1::LegacyJavaStateSource);
    assert_entry_failed(&report, "shell.header.divider");
    Ok(())
}

#[test]
fn ui_data_chain_validator_dynamic_entry_rejects_any_decoration_key(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["decoration_key"] = json!("   ");

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::ConstantAsDynamicValue);
    Ok(())
}

#[test]
fn ui_data_chain_validator_dynamic_field_cannot_declare_click_action(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["action"] = json!({
        "action_id": "HIDDEN_ACTION",
        "postcondition": {
            "changed_view_model_fields": ["quote.last_price_text"],
            "requires_committed_refresh": true
        }
    });

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::ActionKindMismatch);
    Ok(())
}

#[test]
fn ui_data_chain_validator_blank_consumer_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["view_model"]["consumers"] =
        json!(["MarketTablePainter.paintLastPrice", "   "]);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::MissingViewModelConsumer);
    assert!(report
        .violations
        .iter()
        .any(|violation| violation.path.ends_with(".consumers[1]")));
    Ok(())
}

#[test]
fn ui_data_chain_validator_blank_postcondition_field_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][4]["action"]["postcondition"]["changed_view_model_fields"] =
        json!(["order_ticket.submit_state", "   "]);

    let report = validate_value(&value)?;
    assert_failure(&report, UiDataChainErrorCodeV1::ClickWithoutEffect);
    assert!(report
        .violations
        .iter()
        .any(|violation| violation.path.ends_with(".changed_view_model_fields[1]")));
    Ok(())
}

#[test]
fn ui_data_chain_validator_unknown_postcondition_field_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][4]["action"]["postcondition"]["changed_view_model_fields"] =
        json!(["phantom.order.submit"]);

    let report = validate_value(&value)?;
    assert_failure(
        &report,
        UiDataChainErrorCodeV1::UnknownPostconditionViewModelField,
    );
    Ok(())
}

#[test]
fn ui_data_chain_validator_viewport_fields_must_be_declared_and_distinct(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut unknown_field = valid_manifest_value()?;
    unknown_field["entries"][0]["viewport"]["total_count_field"] =
        json!("market.quote.undeclared_total");
    let unknown_report = validate_value(&unknown_field)?;
    assert_failure(
        &unknown_report,
        UiDataChainErrorCodeV1::UnknownViewportViewModelField,
    );

    let mut duplicate_field = valid_manifest_value()?;
    duplicate_field["entries"][0]["viewport"]["visible_count_field"] =
        json!("market.quote.total_count");
    let duplicate_report = validate_value(&duplicate_field)?;
    assert_failure(
        &duplicate_report,
        UiDataChainErrorCodeV1::MissingViewportOverflowSemantics,
    );
    Ok(())
}

#[test]
fn ui_data_chain_validator_viewport_capacity_has_no_artificial_upper_bound(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["viewport"]["capacity"] = json!(u64::MAX);

    let report = validate_value(&value)?;
    assert!(report.passed, "{:?}", report.violations);
    Ok(())
}

#[test]
fn ui_data_chain_validator_strict_json_unknown_field_returns_stable_invalid_json_report() {
    let source = VALID_MANIFEST_JSON.replacen(
        "\"handlers\": {",
        "\"unexpected\": true,\n      \"handlers\": {",
        1,
    );
    let report = validate_ui_data_chain_json(&source);

    assert_failure(&report, UiDataChainErrorCodeV1::InvalidJson);
    assert_eq!(report.summary.entry_count, 0);
    assert!(!report.summary.coverage_complete);
}

#[test]
fn ui_data_chain_validator_repeated_validation_is_deterministic_and_error_codes_are_sorted(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut value = valid_manifest_value()?;
    value["entries"][0]["sources"] = json!([]);
    value["entries"][0]["parser"]["strict"] = json!(false);
    value["entries"][0]["view_model"]["read_only"] = json!(false);
    value["entries"][0]["handlers"]["draw"] = Value::Null;
    if let Some(state_semantics) = value["entries"][0]["state_semantics"].as_object_mut() {
        state_semantics.remove("STALE");
    } else {
        return Err("state_semantics 必须是对象".into());
    }
    value["entries"][0]["viewport"]["overflow_policy"] = json!("SILENT_TRUNCATE");

    let first = validate_value(&value)?;
    let second = validate_value(&value)?;
    assert_eq!(first, second);
    assert_failure(&first, UiDataChainErrorCodeV1::MissingSource);
    assert!(first
        .error_codes
        .windows(2)
        .all(|window| window[0].as_str() <= window[1].as_str()));
    assert!(first.error_codes.len() >= 5);
    Ok(())
}

fn valid_manifest_value() -> Result<Value, Box<dyn std::error::Error>> {
    Ok(serde_json::from_str(VALID_MANIFEST_JSON)?)
}

fn validate_value(
    value: &Value,
) -> Result<UiDataChainValidationReportV1, Box<dyn std::error::Error>> {
    let source = serde_json::to_string(value)?;
    Ok(validate_ui_data_chain_json(&source))
}

fn assert_failure(report: &UiDataChainValidationReportV1, expected: UiDataChainErrorCodeV1) {
    assert!(!report.passed);
    assert!(
        report.error_codes.contains(&expected),
        "缺少错误码 {:?}: {:?}",
        expected,
        report.error_codes
    );
    assert!(report.summary.text.starts_with("UI DATA CHAIN FAIL"));
}

fn assert_entry_failed(report: &UiDataChainValidationReportV1, entry_id: &str) {
    assert!(report
        .violations
        .iter()
        .any(|violation| violation.entry_id.as_deref() == Some(entry_id)));
}
