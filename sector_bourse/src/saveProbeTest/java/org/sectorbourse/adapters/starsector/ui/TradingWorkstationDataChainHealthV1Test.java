/*
 * 测试职责：用真实 UiRoot 绘制/命中验证未登记控件和无 committed 刷新的点击都会进入现有诊断日志边界。
 * 边界：离线内存诊断不打开 Rust incident 句柄；测试验证生产观察器与诊断桥接，不证明游戏主循环或 GL。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.Column;
import org.sectorbourse.adapters.starsector.ui.framework.Table;
import org.sectorbourse.adapters.starsector.ui.framework.Tabs;
import org.sectorbourse.adapters.starsector.ui.framework.Text;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTicketViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiContainer;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiProductionDataChainV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRenderContext;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiStyle;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextStyle;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.UiDataChainBindingV1;
import org.sectorbourse.ui.UiDataChainBindingV1.HandlerV1;

class TradingWorkstationDataChainHealthV1Test {
  @org.junit.jupiter.api.BeforeAll
  static void bindOfflineChartProjection() {
    PriceChartProjectionPreviewTransportV1.bind();
  }

  @Test
  void unregisteredInteractiveControlRaisesMismatchIncident() {
    Probe probe = probe();
    TradingFormViewV1 form =
        new TradingFormViewV1(
            new TradingFormContentV1(
                Arrays.<TradingFormContentV1.BlockV1>asList(
                    TradingFormContentV1.row(
                        30,
                        0,
                        TradingFormContentV1.buttonCell(
                            new TradingFormContentV1.ActionV1(
                                "unregistered-control",
                                "未登记控件",
                                true,
                                false,
                                TradingFormContentV1.ToneV1.TEXT,
                                () -> {
                                  return;
                                }),
                            1f,
                            80)))));
    UiRoot root = new UiRoot(form);
    TradingWorkstationDataChainHealthV1.attach(root, probe.diagnostics, probe.runtimeLog);
    paint(root, 360, 200);

    String log = probe.runtimeLog.recentLines();
    assertTrue(log.contains("CONTROL_WITHOUT_HANDLER"), log);
  }

  @Test
  @SuppressFBWarnings(
      value = "DP_DO_INSIDE_DO_PRIVILEGED",
      justification = "离线测试只反射读取本模组编译期常量类，不加载或调用外部不可信代码。")
  void explicitActionPatternsCoverEveryProductionOptionConstant() throws Exception {
    int checked = 0;
    for (Field field : TradingTerminalSessionStateV1.class.getDeclaredFields()) {
      if (!Modifier.isStatic(field.getModifiers())
          || !Modifier.isFinal(field.getModifiers())
          || field.getType() != String.class
          || !field.getName().startsWith("OPTION_")) {
        continue;
      }
      field.setAccessible(true);
      String value = (String) field.get(null);
      assertTrue(value != null && !value.isEmpty(), field.getName());
      if (field.getName().equals("OPTION_EXIT_PLAN_BASIS_PREFIX")) {
        // 退出计划依据是封闭枚举；必须逐个验证真实值，并确认未知后缀不会被宽松前缀路由放行。
        for (TradingTerminalSessionStateV1.ExitPlanTriggerBasis basis :
            TradingTerminalSessionStateV1.ExitPlanTriggerBasis.values()) {
          assertTrue(
              TradingWorkstationDataChainHealthV1.isRegisteredAction(value + basis.name()),
              "missing closed option value: " + field.getName() + "." + basis.name());
        }
        assertFalse(
            TradingWorkstationDataChainHealthV1.isRegisteredAction(value + "probe"),
            "closed option prefix must not accept unknown values");
      } else {
        assertTrue(
            TradingWorkstationDataChainHealthV1.isRegisteredAction(value),
            "missing action pattern: " + field.getName());
        if (field.getName().endsWith("_PREFIX")) {
          assertTrue(
              TradingWorkstationDataChainHealthV1.isRegisteredAction(value + "probe"),
              "missing prefix action pattern: " + field.getName());
        }
      }
      checked++;
    }
    assertTrue(checked >= 100, "expected full production option table, checked=" + checked);
    assertFalse(TradingWorkstationDataChainHealthV1.isRegisteredAction("sxb.unregistered"));
  }

  @Test
  void everyProductionInventoryHandlerAndParserResolvesRealProductionMethod() throws Exception {
    for (org.sectorbourse.ui.UiDataChainInventoryV1.Entry entry :
        TradingWorkstationDataChainHealthV1.productionInventory().entries()) {
      if (entry.kind == org.sectorbourse.ui.UiDataChainInventoryV1.Kind.DECORATION_CONSTANT) {
        continue;
      }
      assertMethod(
          "org.sectorbourse.adapters.starsector.ui.framework.", entry.drawHandler, entry.id);
      if (entry.hitHandler != null) {
        assertMethod(
            "org.sectorbourse.adapters.starsector.ui.framework.", entry.hitHandler, entry.id);
      }
      assertMethod("org.sectorbourse.adapters.starsector.nativebridge.", entry.parser, entry.id);
    }
  }

  private static void assertMethod(String packagePrefix, String reference, String entryId)
      throws Exception {
    int separator = reference.indexOf('.');
    assertTrue(separator > 0, "invalid production declaration: " + entryId + " " + reference);
    Class<?> owner = Class.forName(packagePrefix + reference.substring(0, separator));
    String methodName = reference.substring(separator + 1);
    boolean found = false;
    for (Method method : owner.getDeclaredMethods()) {
      if (method.getName().equals(methodName)) {
        found = true;
        break;
      }
    }
    assertTrue(
        found,
        "missing production method for " + entryId + ": " + owner.getName() + "." + methodName);
  }

  @Test
  void clickWithoutVisibleCommittedRefreshRaisesMismatchIncident() {
    Probe probe = probe();
    AtomicReference<Button> clicked = new AtomicReference<Button>();
    TradingFormContentV1 form =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.row(
                    32,
                    0,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "ticket-buy",
                            "做多",
                            true,
                            false,
                            TradingFormContentV1.ToneV1.POSITIVE,
                            // 模拟点击后没有更新任何 committed ViewModel 字段。
                            () -> {}),
                        1f,
                        96))));
    TradingTicketViewV1 view =
        new TradingTicketViewV1(360, 260, new TradingTicketViewV1.Content(form, null, 0));
    UiRoot root = new UiRoot(view);
    TradingWorkstationDataChainHealthV1.attach(root, probe.diagnostics, probe.runtimeLog);
    Button button = firstButton(view);
    clicked.set(button);
    paint(root, 360, 260);
    float x = (button.bounds().x() + button.bounds().right()) * 0.5f;
    float y = (button.bounds().y() + button.bounds().bottom()) * 0.5f;
    root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0));
    root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0));
    paint(root, 360, 260);
    paint(root, 360, 260);

    String log = probe.runtimeLog.recentLines();
    assertTrue(log.contains("ACTION_WITHOUT_COMMITTED_REFRESH"), log);
  }

  @Test
  void clickWithVisibleFieldChangeSatisfiesPostcondition() {
    Probe probe = probe();
    AtomicReference<Button> clicked = new AtomicReference<Button>();
    TradingFormContentV1 form =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.row(
                    32,
                    0,
                    TradingFormContentV1.buttonCell(
                        new TradingFormContentV1.ActionV1(
                            "ticket-buy",
                            "做多",
                            true,
                            false,
                            TradingFormContentV1.ToneV1.POSITIVE,
                            () -> {
                              Button button = clicked.get();
                              button.setSelected(true);
                              button.setLabel("已确认");
                            }),
                        1f,
                        96))));
    TradingTicketViewV1 view =
        new TradingTicketViewV1(360, 260, new TradingTicketViewV1.Content(form, null, 0));
    UiRoot root = new UiRoot(view);
    TradingWorkstationDataChainHealthV1.attach(root, probe.diagnostics, probe.runtimeLog);
    Button button = firstButton(view);
    clicked.set(button);
    paint(root, 360, 260);
    float x = (button.bounds().x() + button.bounds().right()) * 0.5f;
    float y = (button.bounds().y() + button.bounds().bottom()) * 0.5f;
    root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0));
    root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0));
    paint(root, 360, 260);
    paint(root, 360, 260);

    String log = probe.runtimeLog.recentLines();
    assertFalse(log.contains("ACTION_WITHOUT_COMMITTED_REFRESH"), log);
  }

  @Test
  void unregisteredTabsPointerDownRaisesMismatchIncident() {
    Probe probe = probe();
    TabsFixture fixture = tabsFixture(false, false, false, 0);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 280, 90);
    clickSecondTab(root, fixture.tabs);

    assertIncident(probe, "CONTROL_WITHOUT_HANDLER");
  }

  @Test
  void unregisteredInteractiveTablePointerDownRaisesMismatchIncident() {
    Probe probe = probe();
    TableFixture fixture = tableFixture(false, false, false);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 320, 170);
    clickFirstTableRow(root, fixture.table);

    assertIncident(probe, "CONTROL_WITHOUT_HANDLER");
  }

  @Test
  void registeredTabsWithWrongHandlerRaisesMismatchIncident() {
    Probe probe = probe();
    TabsFixture fixture = tabsFixture(true, true, false, 0);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 280, 90);
    clickSecondTab(root, fixture.tabs);

    assertIncident(probe, "HANDLER_DRIFT");
  }

  @Test
  void registeredTableWithWrongHandlerRaisesMismatchIncident() {
    Probe probe = probe();
    TableFixture fixture = tableFixture(true, true, false);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 320, 170);
    clickFirstTableRow(root, fixture.table);

    assertIncident(probe, "HANDLER_DRIFT");
  }

  @Test
  void tabsPointerDownWithoutCommittedRefreshRaisesMismatchIncident() {
    Probe probe = probe();
    TabsFixture fixture = tabsFixture(true, false, false, 0);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 280, 90);
    clickSecondTab(root, fixture.tabs);
    paint(root, 280, 90);
    paint(root, 280, 90);

    assertIncident(probe, "ACTION_WITHOUT_COMMITTED_REFRESH");
  }

  @Test
  void tableClickWithoutCommittedRefreshRaisesMismatchIncident() {
    Probe probe = probe();
    TableFixture fixture = tableFixture(true, false, false);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 320, 170);
    clickFirstTableRow(root, fixture.table);
    paint(root, 320, 170);
    paint(root, 320, 170);

    assertIncident(probe, "ACTION_WITHOUT_COMMITTED_REFRESH");
  }

  @Test
  void tabsPointerDownWithRealRefreshDoesNotRaiseMismatchIncident() {
    Probe probe = probe();
    TabsFixture fixture = tabsFixture(true, false, true, 0);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 280, 90);
    clickSecondTab(root, fixture.tabs);
    paint(root, 280, 90);
    paint(root, 280, 90);

    assertFalse(
        probe.runtimeLog.recentLines().contains("ACTION_WITHOUT_COMMITTED_REFRESH"),
        probe.runtimeLog.recentLines());
  }

  @Test
  void tablePointerDownWithRealRefreshDoesNotRaiseMismatchIncident() {
    Probe probe = probe();
    TableFixture fixture = tableFixture(true, false, true);
    UiRoot root = attach(fixture.panel, probe);
    layoutOnly(root, 320, 170);
    clickFirstTableRow(root, fixture.table);
    paint(root, 320, 170);
    paint(root, 320, 170);

    assertFalse(
        probe.runtimeLog.recentLines().contains("ACTION_WITHOUT_COMMITTED_REFRESH"),
        probe.runtimeLog.recentLines());
  }

  @Test
  void tabsKeyboardArrowFollowsActualSelectionAndCommittedState() {
    Probe mismatchProbe = probe();
    TabsFixture noRefresh = tabsFixture(true, false, false, 0);
    UiRoot mismatchRoot = attach(noRefresh.panel, mismatchProbe);
    layoutOnly(mismatchRoot, 280, 90);
    mismatchRoot.requestFocus(noRefresh.tabs);
    mismatchRoot.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0));
    paint(mismatchRoot, 280, 90);
    paint(mismatchRoot, 280, 90);
    assertIncident(mismatchProbe, "ACTION_WITHOUT_COMMITTED_REFRESH");

    Probe boundaryProbe = probe();
    TabsFixture atBoundary = tabsFixture(true, false, false, 1);
    UiRoot boundaryRoot = attach(atBoundary.panel, boundaryProbe);
    layoutOnly(boundaryRoot, 280, 90);
    boundaryRoot.requestFocus(atBoundary.tabs);
    boundaryRoot.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0));
    paint(boundaryRoot, 280, 90);
    paint(boundaryRoot, 280, 90);
    assertFalse(
        boundaryProbe.runtimeLog.recentLines().contains("ACTION_WITHOUT_COMMITTED_REFRESH"),
        boundaryProbe.runtimeLog.recentLines());

    Probe refreshedProbe = probe();
    TabsFixture refreshed = tabsFixture(true, false, true, 0);
    UiRoot refreshedRoot = attach(refreshed.panel, refreshedProbe);
    layoutOnly(refreshedRoot, 280, 90);
    refreshedRoot.requestFocus(refreshed.tabs);
    refreshedRoot.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0));
    paint(refreshedRoot, 280, 90);
    paint(refreshedRoot, 280, 90);
    assertFalse(
        refreshedProbe.runtimeLog.recentLines().contains("ACTION_WITHOUT_COMMITTED_REFRESH"),
        refreshedProbe.runtimeLog.recentLines());
  }

  private static UiRoot attach(UiNode content, Probe probe) {
    UiRoot root = new UiRoot(content);
    TradingWorkstationDataChainHealthV1.attach(root, probe.diagnostics, probe.runtimeLog);
    return root;
  }

  private static TabsFixture tabsFixture(
      boolean bind, boolean forgedHandler, boolean refreshStatus, int initialIndex) {
    Text status =
        new Text(
            UiStyle.fixed(120, 20),
            initialIndex == 1 ? "HEATMAP" : "LIST",
            UiTextStyle.singleLine("default", 14).ellipsize(false),
            UiTheme.defaults().colors().text(),
            1f);
    Tabs tabs =
        new Tabs(
            UiStyle.fixed(240, 32).padding(4),
            Arrays.asList("LIST", "HEATMAP"),
            UiTextStyle.singleLine("default", 14).ellipsize(false),
            UiTheme.defaults().colors().text(),
            UiTheme.defaults().colors().mutedText(),
            initialIndex,
            index -> {
              if (refreshStatus) {
                status.setText(index == 1 ? "HEATMAP" : "LIST");
              }
            });
    Column panel = new Column(UiStyle.fixed(260, 62).gap(2), tabs, status);
    UiProductionDataChainV1.bindField(panel, "market.screener.view");
    if (bind) {
      if (forgedHandler) {
        tabs.bindDataChain(
            forgedBinding("market.view.tab", "market.screener.view", "sxb.market.screener.view:*"));
      } else {
        UiProductionDataChainV1.bindControl(tabs, "@market-view-tab");
      }
    }
    return new TabsFixture(panel, tabs, status);
  }

  private static TableFixture tableFixture(
      boolean bind, boolean forgedHandler, boolean refreshStatus) {
    Text status =
        new Text(
            UiStyle.fixed(120, 20),
            "none",
            UiTextStyle.singleLine("default", 14).ellipsize(false),
            UiTheme.defaults().colors().text(),
            1f);
    Table table =
        new Table(
            UiStyle.of().fillWidth(true).height(100),
            Arrays.asList(
                new Table.Column("Order", 0.5f, 80, UiTextAlignment.LEFT),
                new Table.Column("Status", 0.5f, 80, UiTextAlignment.LEFT)),
            Arrays.asList(
                new Table.Row("order-1", Arrays.asList("order-1", "active")),
                new Table.Row("order-2", Arrays.asList("order-2", "history"))),
            UiTextStyle.singleLine("default", 14).ellipsize(false),
            UiTheme.defaults().colors().mutedText(),
            UiTheme.defaults().colors().text(),
            24,
            4,
            24,
            (row, index) -> {
              if (refreshStatus) {
                status.setText(row.rowId());
              }
            });
    Column panel = new Column(UiStyle.fixed(280, 128).gap(2), table, status);
    UiProductionDataChainV1.bindField(panel, "market.screener.rows");
    if (bind) {
      if (forgedHandler) {
        table.bindDataChain(
            forgedBinding(
                "market.screener.row.select",
                "market.screener.rows",
                "sxb.market.screener.select:*"));
      } else {
        UiProductionDataChainV1.bindControl(table, "@market-screener-row-select");
      }
    }
    return new TableFixture(panel, table, status);
  }

  private static UiDataChainBindingV1 forgedBinding(
      String entryId, String viewModelField, String actionId) {
    return UiDataChainBindingV1.control(
            entryId,
            "market",
            "RustCommittedSnapshot.test",
            "snapshot.test",
            "StrictTestParserV1",
            viewModelField,
            HandlerV1.paint(Button.class),
            HandlerV1.handleInput(Button.class),
            actionId,
            viewModelField)
        .build();
  }

  private static void clickSecondTab(UiRoot root, Tabs tabs) {
    UiRect bounds = tabs.bounds();
    root.dispatchInput(
        UiInputEventV1.pointerDown(
            bounds.x() + bounds.width() * 0.75f, bounds.y() + bounds.height() * 0.5f, 0));
  }

  private static void clickFirstTableRow(UiRoot root, Table table) {
    UiRect bounds = table.bounds();
    float x = bounds.x() + table.style().padding() + 16f;
    float y =
        bounds.y() + table.style().padding() + 24f + table.rowHeights().get(0).intValue() * 0.5f;
    // 表格与按钮、持仓行一致：pointer-down 只挂起起点，必须在原行内 pointer-up 才提交选择，
    // 因而数据链健康探针需要发送完整点击，不能再用单独按下伪造一次已完成动作。
    root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0));
    root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0));
  }

  private static void layoutOnly(UiRoot root, int width, int height) {
    root.layout(UiRect.viewport(width, height), new HeadlessRenderContext());
  }

  private static void assertIncident(Probe probe, String detail) {
    String log = probe.runtimeLog.recentLines();
    assertTrue(log.contains("SXB-UI-CHAIN-MISMATCH"), log);
    assertTrue(log.contains(detail), log);
  }

  private static Probe probe() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, true);
    return new Probe(
        diagnostics, new TerminalUiRuntimeLog(TerminalDisplaySettingsV1.defaults(), diagnostics));
  }

  private static void paint(UiRoot root, int width, int height) {
    HeadlessRenderContext context = new HeadlessRenderContext();
    root.layout(UiRect.viewport(width, height), context);
    root.paint(context);
  }

  private static Button firstButton(UiNode node) {
    if (node instanceof Button) {
      return (Button) node;
    }
    if (node instanceof UiContainer) {
      for (UiNode child : ((UiContainer) node).children()) {
        Button found = firstButtonOrNull(child);
        if (found != null) {
          return found;
        }
      }
    }
    throw new AssertionError("button not found");
  }

  private static Button firstButtonOrNull(UiNode node) {
    if (node instanceof Button) {
      return (Button) node;
    }
    if (node instanceof UiContainer) {
      for (UiNode child : ((UiContainer) node).children()) {
        Button found = firstButtonOrNull(child);
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private static final class Probe {
    final StarsectorCampaignDiagnosticsV1 diagnostics;
    final TerminalUiRuntimeLog runtimeLog;

    Probe(StarsectorCampaignDiagnosticsV1 diagnostics, TerminalUiRuntimeLog runtimeLog) {
      this.diagnostics = diagnostics;
      this.runtimeLog = runtimeLog;
    }
  }

  private static final class TabsFixture {
    final Column panel;
    final Tabs tabs;
    final Text status;

    TabsFixture(Column panel, Tabs tabs, Text status) {
      this.panel = panel;
      this.tabs = tabs;
      this.status = status;
    }
  }

  private static final class TableFixture {
    final Column panel;
    final Table table;
    final Text status;

    TableFixture(Column panel, Table table, Text status) {
      this.panel = panel;
      this.table = table;
      this.status = status;
    }
  }

  private static final class HeadlessRenderContext implements UiRenderContext {
    @Override
    public UiTheme theme() {
      return UiTheme.defaults();
    }

    @Override
    public void pushClip(UiRect clip) {}

    @Override
    public void popClip() {}
  }
}
