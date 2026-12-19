/*
 * 职责：定义每个终端工作区固定、稳定顺序的表格列规格。
 * 边界：目录只描述列结构，不保存行值、排序状态或业务计算结果。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 每个终端工作区使用的固定高密度表格列目录。 */
public final class UiTableCatalog {
  private static final Map<WorkspaceId, List<TableColumnSpec>> COLUMNS = createColumnsByWorkspace();

  private UiTableCatalog() {}

  /** 返回指定工作区的不可变列定义；未知工作区会被拒绝。 */
  public static List<TableColumnSpec> columnsFor(WorkspaceId workspace) {
    List<TableColumnSpec> columns = COLUMNS.get(workspace);
    if (columns == null) {
      throw new IllegalArgumentException("missing table columns for workspace: " + workspace);
    }
    return Collections.unmodifiableList(new ArrayList<TableColumnSpec>(columns));
  }

  private static Map<WorkspaceId, List<TableColumnSpec>> createColumnsByWorkspace() {
    Map<WorkspaceId, List<TableColumnSpec>> result =
        new EnumMap<WorkspaceId, List<TableColumnSpec>>(WorkspaceId.class);
    result.put(WorkspaceId.OVERVIEW, marketColumns("overview_watchlist"));
    result.put(WorkspaceId.MARKETS, marketColumns("market_instruments"));
    result.put(
        WorkspaceId.INSTRUMENT,
        immutable(
            column(
                "instrument_quote",
                "field",
                UiResourceKeys.COLUMN_FIELD,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                100,
                140,
                220,
                36),
            column(
                "instrument_quote",
                "value",
                UiResourceKeys.COLUMN_VALUE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                140,
                220,
                360,
                72),
            column(
                "instrument_quote",
                "source",
                UiResourceKeys.COLUMN_SOURCE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                100,
                140,
                220,
                36),
            column(
                "instrument_quote",
                "game_day",
                UiResourceKeys.COLUMN_GAME_DAY,
                TableColumnSpec.ValueType.GAME_DAY,
                TableColumnSpec.Alignment.RIGHT,
                TableColumnSpec.OverflowPolicy.HORIZONTAL_SCROLL,
                72,
                88,
                120,
                18),
            statusColumn("instrument_quote")));
    result.put(
        WorkspaceId.ORDERS,
        immutable(
            column(
                "order_blotter",
                "order_id",
                UiResourceKeys.COLUMN_ORDER_ID,
                TableColumnSpec.ValueType.CODE,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                112,
                136,
                200,
                32),
            column(
                "order_blotter",
                "instrument",
                UiResourceKeys.COLUMN_INSTRUMENT,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                112,
                152,
                260,
                40),
            column(
                "order_blotter",
                "side",
                UiResourceKeys.COLUMN_SIDE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.WRAP,
                56,
                68,
                96,
                12),
            column(
                "order_blotter",
                "order_type",
                UiResourceKeys.COLUMN_ORDER_TYPE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                80,
                96,
                140,
                20),
            quantityColumn("order_blotter", "quantity", UiResourceKeys.COLUMN_QUANTITY),
            quantityColumn("order_blotter", "filled", UiResourceKeys.COLUMN_FILLED),
            quantityColumn("order_blotter", "remaining", UiResourceKeys.COLUMN_REMAINING),
            priceColumn("order_blotter", "price", UiResourceKeys.COLUMN_PRICE),
            column(
                "order_blotter",
                "time_in_force",
                UiResourceKeys.COLUMN_TIME_IN_FORCE,
                TableColumnSpec.ValueType.CODE,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.HORIZONTAL_SCROLL,
                72,
                88,
                112,
                12),
            statusColumn("order_blotter"),
            column(
                "order_blotter",
                "last_reason",
                UiResourceKeys.COLUMN_LAST_REASON,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                120,
                164,
                280,
                48)));
    result.put(
        WorkspaceId.ACCOUNT,
        immutable(
            column(
                "account_positions",
                "instrument",
                UiResourceKeys.COLUMN_INSTRUMENT,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                112,
                152,
                260,
                40),
            column(
                "account_positions",
                "side",
                UiResourceKeys.COLUMN_SIDE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.WRAP,
                56,
                68,
                96,
                12),
            quantityColumn("account_positions", "quantity", UiResourceKeys.COLUMN_QUANTITY),
            priceColumn("account_positions", "cost", UiResourceKeys.COLUMN_COST),
            priceColumn("account_positions", "mark_price", UiResourceKeys.COLUMN_MARK_PRICE),
            tableColumn(
                "account_positions",
                "unrealized_pnl",
                UiResourceKeys.COLUMN_UNREALIZED_PNL,
                TableColumnSpec.ValueType.MONEY,
                112,
                132,
                184,
                24),
            tableColumn(
                "account_positions",
                "exposure",
                UiResourceKeys.COLUMN_EXPOSURE,
                TableColumnSpec.ValueType.MONEY,
                112,
                132,
                184,
                24),
            tableColumn(
                "account_positions",
                "position_ratio",
                UiResourceKeys.COLUMN_POSITION_RATIO,
                TableColumnSpec.ValueType.PERCENT,
                80,
                96,
                128,
                16),
            quantityColumn("account_positions", "closable", UiResourceKeys.COLUMN_CLOSABLE),
            statusColumn("account_positions")));
    result.put(
        WorkspaceId.COMPANY_RESEARCH,
        immutable(
            tableColumn(
                "company_events",
                "game_day",
                UiResourceKeys.COLUMN_GAME_DAY,
                TableColumnSpec.ValueType.GAME_DAY,
                72,
                88,
                120,
                18),
            column(
                "company_events",
                "event_type",
                UiResourceKeys.COLUMN_EVENT_TYPE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                112,
                148,
                240,
                32),
            column(
                "company_events",
                "instrument",
                UiResourceKeys.COLUMN_INSTRUMENT,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                112,
                152,
                260,
                40),
            column(
                "company_events",
                "source",
                UiResourceKeys.COLUMN_SOURCE,
                TableColumnSpec.ValueType.TEXT,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                100,
                140,
                220,
                36),
            statusColumn("company_events")));
    result.put(
        WorkspaceId.DIAGNOSTICS,
        immutable(
            column(
                "diagnostic_events",
                "severity",
                UiResourceKeys.COLUMN_SEVERITY,
                TableColumnSpec.ValueType.STATUS,
                TableColumnSpec.Alignment.CENTER,
                TableColumnSpec.OverflowPolicy.WRAP,
                80,
                96,
                128,
                16),
            column(
                "diagnostic_events",
                "code",
                UiResourceKeys.COLUMN_CODE,
                TableColumnSpec.ValueType.CODE,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                128,
                176,
                280,
                48),
            column(
                "diagnostic_events",
                "source_owner",
                UiResourceKeys.COLUMN_SOURCE_OWNER,
                TableColumnSpec.ValueType.CODE,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                112,
                152,
                260,
                40),
            column(
                "diagnostic_events",
                "source_version",
                UiResourceKeys.COLUMN_SOURCE_VERSION,
                TableColumnSpec.ValueType.QUANTITY,
                TableColumnSpec.Alignment.RIGHT,
                TableColumnSpec.OverflowPolicy.HORIZONTAL_SCROLL,
                80,
                96,
                128,
                18),
            tableColumn(
                "diagnostic_events",
                "game_day",
                UiResourceKeys.COLUMN_GAME_DAY,
                TableColumnSpec.ValueType.GAME_DAY,
                72,
                88,
                120,
                18),
            column(
                "diagnostic_events",
                "record_hash",
                UiResourceKeys.COLUMN_RECORD_HASH,
                TableColumnSpec.ValueType.CODE,
                TableColumnSpec.Alignment.LEFT,
                TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
                120,
                180,
                320,
                64)));
    return Collections.unmodifiableMap(result);
  }

  private static List<TableColumnSpec> marketColumns(String tableId) {
    return immutable(
        column(
            tableId,
            "code",
            UiResourceKeys.COLUMN_CODE,
            TableColumnSpec.ValueType.CODE,
            TableColumnSpec.Alignment.LEFT,
            TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
            72,
            88,
            120,
            16),
        column(
            tableId,
            "name",
            UiResourceKeys.COLUMN_NAME,
            TableColumnSpec.ValueType.TEXT,
            TableColumnSpec.Alignment.LEFT,
            TableColumnSpec.OverflowPolicy.ELLIPSIS_WITH_TOOLTIP,
            160,
            220,
            320,
            48),
        priceColumn(tableId, "last_price", UiResourceKeys.COLUMN_LAST_PRICE),
        tableColumn(
            tableId,
            "change",
            UiResourceKeys.COLUMN_CHANGE,
            TableColumnSpec.ValueType.PERCENT,
            88,
            104,
            144,
            24),
        priceColumn(tableId, "spread", UiResourceKeys.COLUMN_SPREAD),
        tableColumn(
            tableId,
            "executable_budget",
            UiResourceKeys.COLUMN_EXECUTABLE_BUDGET,
            TableColumnSpec.ValueType.MONEY,
            120,
            148,
            224,
            32),
        statusColumn(tableId));
  }

  private static TableColumnSpec quantityColumn(String tableId, String columnId, String key) {
    return tableColumn(
        tableId, columnId, key, TableColumnSpec.ValueType.QUANTITY, 88, 108, 148, 24);
  }

  private static TableColumnSpec priceColumn(String tableId, String columnId, String key) {
    return tableColumn(tableId, columnId, key, TableColumnSpec.ValueType.PRICE, 88, 108, 148, 24);
  }

  private static TableColumnSpec statusColumn(String tableId) {
    return column(
        tableId,
        "status",
        UiResourceKeys.COLUMN_STATUS,
        TableColumnSpec.ValueType.STATUS,
        TableColumnSpec.Alignment.CENTER,
        TableColumnSpec.OverflowPolicy.WRAP,
        96,
        116,
        160,
        24);
  }

  private static TableColumnSpec tableColumn(
      String tableId,
      String columnId,
      String key,
      TableColumnSpec.ValueType type,
      int minWidth,
      int preferredWidth,
      int maxWidth,
      int maxTextLength) {
    return column(
        tableId,
        columnId,
        key,
        type,
        TableColumnSpec.Alignment.RIGHT,
        TableColumnSpec.OverflowPolicy.HORIZONTAL_SCROLL,
        minWidth,
        preferredWidth,
        maxWidth,
        maxTextLength);
  }

  private static TableColumnSpec column(
      String tableId,
      String columnId,
      String key,
      TableColumnSpec.ValueType type,
      TableColumnSpec.Alignment alignment,
      TableColumnSpec.OverflowPolicy overflowPolicy,
      int minWidth,
      int preferredWidth,
      int maxWidth,
      int maxTextLength) {
    return new TableColumnSpec(
        tableId,
        columnId,
        key,
        type,
        alignment,
        overflowPolicy,
        minWidth,
        preferredWidth,
        maxWidth,
        maxTextLength);
  }

  private static List<TableColumnSpec> immutable(TableColumnSpec... columns) {
    Set<String> ids = new HashSet<String>();
    List<TableColumnSpec> result = new ArrayList<TableColumnSpec>(columns.length);
    for (TableColumnSpec column : columns) {
      if (!ids.add(column.columnId())) {
        throw new IllegalArgumentException("duplicate table column: " + column.columnId());
      }
      result.add(column);
    }
    return Collections.unmodifiableList(result);
  }
}
