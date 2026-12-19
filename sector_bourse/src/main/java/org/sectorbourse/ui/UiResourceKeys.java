/*
 * 职责：集中定义纯 UI 层使用的稳定本地化、状态、列头和诊断键。
 * 边界：键常量不包含玩家可见文本，不能由当前语言标题反推命名。
 */
package org.sectorbourse.ui;

/** 纯 UI 层消费的稳定本地化键。 */
final class UiResourceKeys {
  public static final String COMMON_MOD_NAME = "sxb.common.mod.name";
  public static final String COMMON_CONFIRM = "sxb.common.action.confirm";
  public static final String COMMON_CANCEL = "sxb.common.action.cancel";
  public static final String COMMON_READY = "sxb.common.status.ready";

  public static final String NAV_OVERVIEW = "sxb.ui.nav.overview";
  public static final String NAV_MARKETS = "sxb.ui.nav.markets";
  public static final String NAV_INSTRUMENT = "sxb.ui.nav.instrument";
  public static final String NAV_ORDERS = "sxb.ui.nav.orders";
  public static final String NAV_ACCOUNT = "sxb.ui.nav.account";
  public static final String NAV_COMPANY_RESEARCH = "sxb.ui.nav.company_research";
  public static final String NAV_DIAGNOSTICS = "sxb.ui.nav.diagnostics";
  public static final String NAV_ACCOUNTS_RISK = "sxb.ui.nav.accounts_risk";

  public static final String TERMINAL_TITLE = "sxb.ui.terminal.title";
  public static final String TERMINAL_SEARCH_PLACEHOLDER = "sxb.ui.terminal.search_placeholder";

  public static final String COMMAND_PREVIEW = "sxb.ui.command.preview";
  public static final String COMMAND_PREVIEW_ACCESSIBILITY = "sxb.ui.command.preview.accessibility";
  public static final String COMMAND_SUBMIT = "sxb.ui.command.submit";
  public static final String COMMAND_SUBMIT_ACCESSIBILITY = "sxb.ui.command.submit.accessibility";
  public static final String COMMAND_CANCEL = "sxb.ui.command.cancel";
  public static final String COMMAND_CANCEL_ACCESSIBILITY = "sxb.ui.command.cancel.accessibility";
  public static final String COMMAND_NAVIGATE = "sxb.ui.command.navigate";
  public static final String COMMAND_NAVIGATE_ACCESSIBILITY =
      "sxb.ui.command.navigate.accessibility";
  public static final String COMMAND_REFRESH = "sxb.ui.command.refresh";
  public static final String COMMAND_REFRESH_ACCESSIBILITY = "sxb.ui.command.refresh.accessibility";
  public static final String COMMAND_EXPORT_DIAGNOSTICS = "sxb.ui.command.export_diagnostics";
  public static final String COMMAND_EXPORT_DIAGNOSTICS_ACCESSIBILITY =
      "sxb.ui.command.export_diagnostics.accessibility";
  public static final String COMMAND_DISABLED_NO_SELECTION = "sxb.ui.command.disabled.no_selection";
  public static final String COMMAND_DISABLED_PREVIEW_REQUIRED =
      "sxb.ui.command.disabled.preview_required";
  public static final String COMMAND_DISABLED_STALE_SNAPSHOT =
      "sxb.ui.command.disabled.stale_snapshot";
  public static final String COMMAND_DISABLED_SAVE_UNKNOWN = "sxb.ui.command.disabled.save_unknown";
  public static final String COMMAND_DISABLED_READ_ONLY = "sxb.ui.command.disabled.read_only";
  public static final String COMMAND_DISABLED_LOADING = "sxb.ui.command.disabled.loading";
  public static final String COMMAND_DISABLED_AUDIT = "sxb.ui.command.disabled.audit";

  public static final String STATUS_PRODUCT_STAGE = "sxb.ui.status.product_stage";
  public static final String STATUS_GENERATION = "sxb.ui.status.generation";
  public static final String STATUS_COMMITTED_TICK = "sxb.ui.status.committed_tick";
  public static final String STATUS_SAVE_STATE = "sxb.ui.status.save_state";
  public static final String STATUS_DATA_AGE = "sxb.ui.status.data_age";
  public static final String STATUS_READ_ONLY = "sxb.ui.status.read_only";
  public static final String STATUS_WRITABLE = "sxb.ui.status.writable";
  public static final String STATUS_RECOVERY = "sxb.ui.status.recovery";

  public static final String STATE_LOADING = "sxb.ui.state.loading";
  public static final String STATE_READ_ONLY = "sxb.ui.state.read_only";
  public static final String STATE_RECOVERY = "sxb.ui.state.recovery";
  public static final String STATE_ERROR = "sxb.ui.state.error";
  public static final String STATE_INCONSISTENT_SNAPSHOT = "sxb.ui.state.inconsistent_snapshot";

  public static final String COLUMN_CODE = "sxb.ui.column.code";
  public static final String COLUMN_NAME = "sxb.ui.column.name";
  public static final String COLUMN_LAST_PRICE = "sxb.ui.column.last_price";
  public static final String COLUMN_CHANGE = "sxb.ui.column.change";
  public static final String COLUMN_SPREAD = "sxb.ui.column.spread";
  public static final String COLUMN_EXECUTABLE_BUDGET = "sxb.ui.column.executable_budget";
  public static final String COLUMN_STATUS = "sxb.ui.column.status";
  public static final String COLUMN_FIELD = "sxb.ui.column.field";
  public static final String COLUMN_VALUE = "sxb.ui.column.value";
  public static final String COLUMN_SOURCE = "sxb.ui.column.source";
  public static final String COLUMN_GAME_DAY = "sxb.ui.column.game_day";
  public static final String COLUMN_ORDER_ID = "sxb.ui.column.order_id";
  public static final String COLUMN_INSTRUMENT = "sxb.ui.column.instrument";
  public static final String COLUMN_SIDE = "sxb.ui.column.side";
  public static final String COLUMN_ORDER_TYPE = "sxb.ui.column.order_type";
  public static final String COLUMN_QUANTITY = "sxb.ui.column.quantity";
  public static final String COLUMN_FILLED = "sxb.ui.column.filled";
  public static final String COLUMN_REMAINING = "sxb.ui.column.remaining";
  public static final String COLUMN_PRICE = "sxb.ui.column.price";
  public static final String COLUMN_TIME_IN_FORCE = "sxb.ui.column.time_in_force";
  public static final String COLUMN_LAST_REASON = "sxb.ui.column.last_reason";
  public static final String COLUMN_COST = "sxb.ui.column.cost";
  public static final String COLUMN_MARK_PRICE = "sxb.ui.column.mark_price";
  public static final String COLUMN_UNREALIZED_PNL = "sxb.ui.column.unrealized_pnl";
  public static final String COLUMN_EXPOSURE = "sxb.ui.column.exposure";
  public static final String COLUMN_POSITION_RATIO = "sxb.ui.column.position_ratio";
  public static final String COLUMN_CLOSABLE = "sxb.ui.column.closable";
  public static final String COLUMN_EVENT_TYPE = "sxb.ui.column.event_type";
  public static final String COLUMN_SEVERITY = "sxb.ui.column.severity";
  public static final String COLUMN_SOURCE_OWNER = "sxb.ui.column.source_owner";
  public static final String COLUMN_SOURCE_VERSION = "sxb.ui.column.source_version";
  public static final String COLUMN_RECORD_HASH = "sxb.ui.column.record_hash";
  public static final String COLUMN_CASH = "sxb.ui.column.cash";

  public static final String ERROR_READ_FAILED = "sxb.error.ui.read_failed";
  public static final String ERROR_STALE_SNAPSHOT = "sxb.error.ui.stale_snapshot";
  public static final String ERROR_LOCALE_FALLBACK = "sxb.error.ui.locale_fallback";
  public static final String ERROR_RECOVERY_REQUIRED = "sxb.error.ui.recovery_required";
  public static final String ERROR_INCONSISTENT_SNAPSHOT = "sxb.error.ui.inconsistent_snapshot";
  public static final String ERROR_INCONSISTENT_SNAPSHOT_DETAIL =
      "sxb.error.ui.inconsistent_snapshot_detail";
  public static final String ERROR_CODE_INCONSISTENT_SNAPSHOT = "INCONSISTENT_SNAPSHOT";

  public static final String DIAGNOSTIC_TITLE = "sxb.diagnostic.title.main";
  public static final String DIAGNOSTIC_LOCALE_REQUESTED = "sxb.diagnostic.locale.requested";
  public static final String DIAGNOSTIC_LOCALE_RESOLVED = "sxb.diagnostic.locale.resolved";
  public static final String DIAGNOSTIC_LOCALE_FALLBACK_DEPTH =
      "sxb.diagnostic.locale.fallback_depth";
  public static final String DIAGNOSTIC_LOCALE_MISSING_COUNT =
      "sxb.diagnostic.locale.missing_count";
  public static final String DIAGNOSTIC_EXPORT_READY = "sxb.diagnostic.export.ready";
  public static final String DIAGNOSTIC_SNAPSHOT_HASH = "sxb.diagnostic.field.snapshot_hash";
  public static final String DIAGNOSTIC_SOURCE_OWNER = "sxb.diagnostic.field.source_owner";
  public static final String DIAGNOSTIC_SOURCE_VERSION = "sxb.diagnostic.field.source_version";
  public static final String DIAGNOSTIC_GAME_DAY = "sxb.diagnostic.field.game_day";
  public static final String DIAGNOSTIC_RECORD_HASH = "sxb.diagnostic.field.record_hash";

  private UiResourceKeys() {}
}
