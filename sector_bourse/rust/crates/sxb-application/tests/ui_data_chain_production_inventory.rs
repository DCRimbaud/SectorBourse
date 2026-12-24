//! 用 Rust 清单验证核心校验 Java 生产 UI 自动生成的完整 inventory 夹具。
/* 文件职责：用 Rust 清单验证核心校验 Java 生产 UI 自动生成的完整 inventory 夹具。
 * 边界：夹具由 tools/ui_preview/UiDataChainInventoryGeneratorV1 从生产声明生成；测试只读不修改。
 * 最近修改：2026-12-24。 */

use sxb_application::validate_ui_data_chain_json;

const PRODUCTION_INVENTORY: &str = include_str!("fixtures/ui_data_chain_production_inventory.json");

#[test]
fn production_ui_inventory_passes_full_rust_validation() {
    let report = validate_ui_data_chain_json(PRODUCTION_INVENTORY);

    assert!(report.passed, "{:?}", report.violations);
    assert!(report.error_codes.is_empty());
    assert!(report.summary.coverage_complete);
    assert_eq!(report.summary.manifest_id, "terminal-production");
    assert!(
        report.summary.entry_count > 100,
        "production inventory must cover the complete scene, got {}",
        report.summary.entry_count
    );
    assert_eq!(
        report.summary.expected_inventory_count + 1,
        report.summary.entry_count
    );
    assert!(report.summary.interactive_control_count > 80);
    assert!(report.summary.dynamic_field_count > 50);
}

#[test]
fn production_inventory_rejects_forged_draw_handler() {
    let mutated = PRODUCTION_INVENTORY.replacen(
        "\"handlers\": {\"draw\": \"Button.paint\", \"hit\": \"Button.handleInput\"}",
        "\"handlers\": {\"draw\": \"MarketRailViewV1.hitRows\", \"hit\": \"Button.handleInput\"}",
        1,
    );
    assert_ne!(mutated, PRODUCTION_INVENTORY);

    let report = validate_ui_data_chain_json(&mutated);

    assert!(!report.passed);
    assert!(report
        .error_codes
        .iter()
        .any(|code| code.as_str() == "SXB-UI-CHAIN-HANDLER-NOT-CONSUMER"));
}

#[test]
fn production_inventory_rejects_removed_dynamic_field_consumer() {
    let mutated = PRODUCTION_INVENTORY.replacen(
        "\"consumers\": [\"MarketRailViewV1.paint\"]",
        "\"consumers\": []",
        1,
    );
    assert_ne!(mutated, PRODUCTION_INVENTORY);

    let report = validate_ui_data_chain_json(&mutated);

    assert!(!report.passed);
    assert!(report
        .error_codes
        .iter()
        .any(|code| code.as_str() == "SXB-UI-CHAIN-VIEW-MODEL-CONSUMER-MISSING"));
}

#[test]
fn production_watchlist_viewport_is_paged_not_silently_truncated() {
    let report = validate_ui_data_chain_json(&PRODUCTION_INVENTORY.replace(
        "\"overflow_policy\": \"PAGE\"",
        "\"overflow_policy\": \"SILENT_TRUNCATE\"",
    ));

    assert!(!report.passed);
    assert!(report
        .error_codes
        .iter()
        .any(|code| code.as_str() == "SXB-UI-CHAIN-VIEWPORT-SILENT-TRUNCATION"));
}
