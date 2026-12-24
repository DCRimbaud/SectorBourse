/*
 * 职责：把自动生产清单门禁和真实 retained 绘制/命中观察到的 mismatch 接入当前 Campaign 诊断 incident。
 * 边界：只产生稳定诊断码与摘要，不修改 UI 数据或交易状态；incident 持久化仍由 Rust 诊断 owner 完成。
 * 失败语义：缺来源/消费者/真实处理器、未登记控件、动作无 committed 刷新或静默截断均 fail closed。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationProductionSceneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiDataChainObserverV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.UiDataChainBindingV1;
import org.sectorbourse.ui.UiDataChainInventoryV1;

/** UI 数据链生产门禁与既有诊断 incident 的唯一桥接器。 */
final class TradingWorkstationDataChainHealthV1 {
  static final String INCIDENT_CODE = "SXB-UI-CHAIN-MISMATCH";
  private static final UiDataChainInventoryV1 PRODUCTION_INVENTORY =
      TradingWorkstationProductionSceneV1.productionInventory();
  private static final Map<String, UiDataChainInventoryV1.Entry> ENTRIES = indexProduction();
  private static final List<ActionPattern> ACTION_PATTERNS = actionPatterns();

  private TradingWorkstationDataChainHealthV1() {}

  static UiDataChainInventoryV1 productionInventory() {
    return PRODUCTION_INVENTORY;
  }

  static void verifyManifest(
      StarsectorCampaignDiagnosticsV1 diagnostics, TerminalUiRuntimeLog runtimeLog) {
    UiDataChainInventoryV1.Report report = PRODUCTION_INVENTORY.validate();
    if (report.passed()) {
      return;
    }
    if (runtimeLog != null) {
      runtimeLog.summary("ui data chain mismatch: " + report.summary());
    }
    capture(diagnostics, INCIDENT_CODE, report.summary());
  }

  /** 给单个 production UiRoot 安装真实绘制/命中观察器。 */
  static ObserverV1 attach(
      UiRoot root, StarsectorCampaignDiagnosticsV1 diagnostics, TerminalUiRuntimeLog runtimeLog) {
    ObserverV1 observer = new ObserverV1(diagnostics, runtimeLog);
    root.setDataChainObserver(observer);
    return observer;
  }

  /** 保留兼容入口，但只核对由真实场景自动收集出的条目。 */
  static void observe(
      StarsectorCampaignDiagnosticsV1 diagnostics,
      String entryId,
      String abiField,
      String viewModelField,
      String handler) {
    UiDataChainInventoryV1.Entry expected = ENTRIES.get(entryId);
    if (expected == null) {
      capture(diagnostics, INCIDENT_CODE, "unknown production UI chain entry: " + entryId);
      return;
    }
    boolean matches =
        expected.abiField.equals(abiField)
            && expected.viewModelField.equals(viewModelField)
            && ((expected.drawHandler != null && expected.drawHandler.equals(handler))
                || (expected.hitHandler != null && expected.hitHandler.equals(handler)));
    if (!matches) {
      capture(
          diagnostics,
          INCIDENT_CODE,
          "production UI chain drift entry="
              + entryId
              + " abi="
              + abiField
              + " viewModel="
              + viewModelField
              + " handler="
              + handler);
    }
  }

  /** 在真实 buttonPressed 入口核对动作常量仍由生产输入层登记，未知路由直接进入诊断 incident。 */
  static void verifyDispatchedAction(
      StarsectorCampaignDiagnosticsV1 diagnostics, Object optionData) {
    if (!(optionData instanceof String)) {
      return;
    }
    String actionId = (String) optionData;
    for (ActionPattern pattern : ACTION_PATTERNS) {
      if (pattern.matches(actionId)) {
        return;
      }
    }
    capture(diagnostics, INCIDENT_CODE, "UNREGISTERED_ACTION_ROUTE action=" + actionId);
  }

  private static List<ActionPattern> actionPatterns() {
    List<ActionPattern> patterns = new ArrayList<ActionPattern>();
    for (Field field : TradingTerminalSessionStateV1.class.getDeclaredFields()) {
      if (!Modifier.isStatic(field.getModifiers())
          || field.getType() != String.class
          || !field.getName().startsWith("OPTION_")) {
        continue;
      }
      try {
        field.setAccessible(true);
        Object value = field.get(null);
        if (value instanceof String && !((String) value).isEmpty()) {
          patterns.add(new ActionPattern((String) value, field.getName().endsWith("_PREFIX")));
        }
      } catch (IllegalAccessException failure) {
        throw new IllegalStateException("cannot read production action constant", failure);
      }
    }
    return patterns;
  }

  private static Map<String, UiDataChainInventoryV1.Entry> indexProduction() {
    Map<String, UiDataChainInventoryV1.Entry> entries =
        new HashMap<String, UiDataChainInventoryV1.Entry>();
    for (UiDataChainInventoryV1.Entry entry : PRODUCTION_INVENTORY.entries()) {
      entries.put(entry.id, entry);
    }
    return entries;
  }

  private static void capture(
      StarsectorCampaignDiagnosticsV1 diagnostics, String code, String summary) {
    if (diagnostics == null) {
      return;
    }
    diagnostics.captureUiWarning(code, summary);
  }

  /** 绑定到单个 UiRoot 的观察器；pending 动作只保留当前根的两帧验证窗口。 */
  static final class ObserverV1 implements UiDataChainObserverV1 {
    private static final int REFRESH_GRACE_FRAMES = 2;

    private final StarsectorCampaignDiagnosticsV1 diagnostics;
    private final TerminalUiRuntimeLog runtimeLog;
    private final List<PendingAction> pending = new ArrayList<PendingAction>();
    private long paintedFrames;

    ObserverV1(StarsectorCampaignDiagnosticsV1 diagnostics, TerminalUiRuntimeLog runtimeLog) {
      this.diagnostics = diagnostics;
      this.runtimeLog = runtimeLog;
    }

    @Override
    public void mismatch(String code, String detail) {
      String summary = INCIDENT_CODE + " " + code + " " + detail;
      if (runtimeLog != null) {
        runtimeLog.summary("ui data chain mismatch: " + summary);
      }
      capture(diagnostics, INCIDENT_CODE, summary);
    }

    @Override
    public void onFrame(UiRoot root, long frameRevision, Set<String> paintedEntryIds) {
      paintedFrames = frameRevision;
      for (String entryId : paintedEntryIds) {
        if (!ENTRIES.containsKey(entryId)) {
          mismatch("UNREGISTERED_DYNAMIC_FIELD", "entry=" + entryId);
        }
      }
      Iterator<PendingAction> iterator = pending.iterator();
      while (iterator.hasNext()) {
        PendingAction action = iterator.next();
        boolean fieldConsumed = false;
        for (String field : action.changedFields) {
          if (paintedEntryIds.contains(field)) {
            fieldConsumed = true;
            break;
          }
        }
        long currentFingerprint = root.dataChainFingerprint(action.changedFields);
        if (fieldConsumed && currentFingerprint != action.viewModelFingerprint) {
          iterator.remove();
          continue;
        }
        if (paintedFrames - action.startFrame >= REFRESH_GRACE_FRAMES) {
          mismatch(
              "ACTION_WITHOUT_COMMITTED_REFRESH",
              "entry="
                  + action.entryId
                  + " action="
                  + action.actionId
                  + " changed="
                  + action.changedFields);
          iterator.remove();
        }
      }
    }

    @Override
    public void onAction(UiRoot root, UiNode node, UiDataChainBindingV1 binding) {
      UiDataChainInventoryV1.Entry expected = ENTRIES.get(binding.id);
      if (expected == null) {
        mismatch("CONTROL_NOT_INVENTORIED", binding.id + " " + node.getClass().getSimpleName());
        return;
      }
      if (!expected.viewModelField.equals(binding.viewModelField)) {
        mismatch(
            "VIEW_MODEL_DRIFT",
            "entry="
                + binding.id
                + " expected="
                + expected.viewModelField
                + " actual="
                + binding.viewModelField);
        return;
      }
      if (!binding.drawHandler.matches(node.getClass(), "paint")
          || !binding.hitHandler.matches(node.getClass(), "handleInput")) {
        mismatch(
            "HANDLER_DRIFT", "entry=" + binding.id + " node=" + node.getClass().getSimpleName());
        return;
      }
      if (binding.changedFields.isEmpty() || !binding.requiresCommittedRefresh) {
        mismatch("CLICK_WITHOUT_POSTCONDITION", "entry=" + binding.id);
        return;
      }
      pending.add(
          new PendingAction(
              binding.id,
              binding.actionId,
              binding.changedFields,
              root.dataChainFingerprint(binding.changedFields),
              paintedFrames));
    }

    @Override
    public void onUnboundControl(UiRoot root, UiNode node, String path) {
      mismatch(
          "CONTROL_WITHOUT_HANDLER",
          path + " node=" + node.getClass().getSimpleName() + " bounds=" + node.bounds());
    }
  }

  private static final class PendingAction {
    final String entryId;
    final String actionId;
    final List<String> changedFields;
    final long viewModelFingerprint;
    final long startFrame;

    PendingAction(
        String entryId,
        String actionId,
        List<String> changedFields,
        long viewModelFingerprint,
        long startFrame) {
      this.entryId = entryId;
      this.actionId = actionId;
      this.changedFields = changedFields;
      this.viewModelFingerprint = viewModelFingerprint;
      this.startFrame = startFrame;
    }
  }

  private static final class ActionPattern {
    final String value;
    final boolean prefix;

    ActionPattern(String value, boolean prefix) {
      this.value = value;
      this.prefix = prefix;
    }

    boolean matches(String actionId) {
      return prefix ? actionId.startsWith(value) : actionId.equals(value);
    }
  }
}
