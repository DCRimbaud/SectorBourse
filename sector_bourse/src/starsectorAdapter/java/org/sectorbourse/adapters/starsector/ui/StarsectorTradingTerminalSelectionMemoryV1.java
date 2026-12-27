/*
 * 职责：把交易终端最近一次选中的公司或市场标的保存到当前战役的 PersistentData。
 * 边界：只保存 UI 选择键，不参与市场、持仓或订单权威状态；读取失败时回退到默认选择。
 * 线程/生命周期：只在战役主线程调用，键值随当前存档保存并在读档时恢复。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Map;
import java.util.Objects;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;

/** 交易终端跨存档记忆最近选择的轻量宿主适配器。 */
final class StarsectorTradingTerminalSelectionMemoryV1 {
  static final String KEY = "sector_bourse.ui.selected_company.v1";
  static final String INSTRUMENT_PREFIX = "instrument:";
  static final String CATALOG_PREFIX = "catalog:";

  private static final Logger LOG =
      Logger.getLogger(StarsectorTradingTerminalSelectionMemoryV1.class);

  private StarsectorTradingTerminalSelectionMemoryV1() {}

  /** 返回已保存的完整选择键；没有当前战役或没有记录时返回 null。 */
  static String loadKey() {
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return null;
    }
    try {
      Map<String, Object> persistentData = sector.getPersistentData();
      if (persistentData == null) {
        return null;
      }
      Object value = persistentData.get(KEY);
      if (value == null) {
        return null;
      }
      if (!(value instanceof String)) {
        logFailure("stored selection type is not String", null);
        return null;
      }
      String text = ((String) value).trim();
      return text.isEmpty() ? null : text;
    } catch (RuntimeException failure) {
      logFailure("read selected company", failure);
      return null;
    }
  }

  /** 保存市场标的或公司目录候选；同一选择的重复调用保持幂等。 */
  static void remember(String selectionKey) {
    if (selectionKey == null || selectionKey.trim().isEmpty()) {
      return;
    }
    SectorAPI sector = Global.getSector();
    if (sector == null) {
      return;
    }
    try {
      Map<String, Object> persistentData = sector.getPersistentData();
      if (persistentData != null) {
        persistentData.put(KEY, selectionKey.trim());
      }
    } catch (RuntimeException failure) {
      logFailure("write selected company", failure);
    }
  }

  static String instrumentKey(String instrumentId) {
    return INSTRUMENT_PREFIX + Objects.requireNonNull(instrumentId, "instrumentId");
  }

  static String catalogKey(String companyId) {
    return CATALOG_PREFIX + Objects.requireNonNull(companyId, "companyId");
  }

  private static void logFailure(String context, RuntimeException failure) {
    if (failure == null) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-SELECTION-MEMORY", context);
    } else {
      SectorBourseDiagnosticLog.warnWithReason(LOG, "SXB-UI-SELECTION-MEMORY", context, failure);
    }
  }
}
