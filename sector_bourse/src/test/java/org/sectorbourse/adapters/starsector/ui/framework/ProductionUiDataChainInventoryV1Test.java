/*
 * 测试职责：锁定从真实生产 View 构造自动汇总的完整 inventory、真实处理器解析与主要交互覆盖。
 * 边界：不读取游戏、存档或共享证据；在虚拟 uiFrameworkTest source set 内运行。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.UiDataChainBindingV1;
import org.sectorbourse.ui.UiDataChainCollectorV1;
import org.sectorbourse.ui.UiDataChainInventoryV1;
import org.sectorbourse.ui.WorkspaceId;

class ProductionUiDataChainInventoryV1Test {
  @org.junit.jupiter.api.BeforeAll
  static void bindOfflineChartProjection() {
    PriceChartProjectionPreviewTransportV1.bind();
  }

  @Test
  void productionSceneAutomaticallyCollectsCompleteValidatedInventory() {
    UiDataChainInventoryV1 inventory = TradingWorkstationProductionSceneV1.productionInventory();
    UiDataChainInventoryV1.Report report = inventory.validate();

    assertTrue(report.passed(), report.summary());
    assertTrue(inventory.entries().size() > 70, "inventory must cover full production scene");
    assertTrue(hasKind(inventory, UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL));
    assertTrue(hasKind(inventory, UiDataChainInventoryV1.Kind.DYNAMIC_FIELD));
    for (String required :
        Arrays.asList(
            "workspace.navigation",
            "market.watchlist.rows",
            "market.screener.rows",
            "company.rail.rows",
            "chart.visible.window",
            "ticket.side",
            "ticket.leverage",
            "ticket.quantity",
            "position.close",
            "exit_plan.mode",
            "numeric_input.state",
            "orders.rows",
            "account.calendar",
            "account.activity.rows",
            "account.fills",
            "risk.timeline",
            "market.view.tab",
            "ticket-leverage-slider",
            "exit-plan-apply",
            "numeric.confirm",
            "account.calendar.day",
            "account-calendar-close")) {
      assertTrue(entry(inventory, required) != null, "missing production chain " + required);
    }
  }

  @Test
  void everyProductionControlActionResolvesThroughSingleRegistry() {
    UiDataChainInventoryV1 inventory = TradingWorkstationProductionSceneV1.productionInventory();
    for (UiDataChainInventoryV1.Entry entry : inventory.entries()) {
      if (entry.kind != UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL) {
        continue;
      }
      String concrete = concreteActionSample(entry.actionId);
      assertTrue(
          UiProductionDataChainV1.handlesAction(concrete),
          "registered control action cannot resolve runtime route: " + entry.id + " " + concrete);
    }
  }

  @Test
  void unknownProductionControlBindingFailsAtConstruction() {
    Button button =
        new Button(
            UiStyle.of(),
            "未登记",
            UiTextStyle.singleLine("body", 14),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    UiDataChainCollectorV1 collector = new UiDataChainCollectorV1();
    UiProductionDataChainV1.Scope scope = UiProductionDataChainV1.collect(collector);
    try {
      assertThrows(
          IllegalArgumentException.class,
          () -> UiProductionDataChainV1.bindControl(button, "@missing-production-control"));
    } finally {
      scope.close();
    }
  }

  @Test
  void rootReportsUnboundInteractiveControlWhenObserverIsInstalled() {
    Button button =
        new Button(
            UiStyle.of(),
            "未绑定",
            UiTextStyle.singleLine("body", 14),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    UiRoot root = new UiRoot(button);
    final int[] mismatches = {0};
    root.setDataChainObserver(
        new UiDataChainObserverV1() {
          @Override
          public void mismatch(String code, String detail) {
            mismatches[0]++;
          }

          @Override
          public void onFrame(UiRoot root, long frameRevision, java.util.Set<String> painted) {}

          @Override
          public void onAction(UiRoot root, UiNode node, UiDataChainBindingV1 binding) {}
        });
    assertEquals(1, mismatches[0], "observer installation must report before first paint");
  }

  @Test
  void rowActionObserverCountsOnlyReleaseInsideThePressedRow() {
    Table table =
        new Table(
            UiStyle.fixed(240, 140),
            Arrays.asList(
                new Table.Column("公司", 2f, 100, UiTextAlignment.LEFT),
                new Table.Column("涨跌", 1f, 70, UiTextAlignment.RIGHT)),
            Arrays.asList(
                new Table.Row("a", Arrays.asList("天工集团", "+1.25%")),
                new Table.Row("b", Arrays.asList("深锚资源站", "-0.30%"))),
            UiTextStyle.singleLine("test", 16),
            UiTheme.defaults().colors().text(),
            UiTheme.defaults().colors().text(),
            24,
            4,
            26,
            (row, index) -> {});
    UiProductionDataChainV1.bindControl(table, "@market-screener-row-select");
    UiRoot root = new UiRoot(table);
    final int[] observed = {0};
    root.setDataChainObserver(
        new UiDataChainObserverV1() {
          @Override
          public void mismatch(String code, String detail) {
            throw new AssertionError(code + ": " + detail);
          }

          @Override
          public void onFrame(UiRoot root, long frameRevision, Set<String> painted) {}

          @Override
          public void onAction(UiRoot root, UiNode node, UiDataChainBindingV1 binding) {
            observed[0]++;
          }
        });
    root.layout(
        UiRect.viewport(240f, 140f),
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults()));

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 62f, 0)));
    assertEquals(0, observed[0], "pressing a row must not be recorded as a completed action");
    assertTrue(root.releasePointerCapture());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerUp(20f, 62f, 0)));
    assertEquals(0, observed[0], "cancelled pointer capture must not record an action");

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(20f, 62f, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(20f, 62f, 0)));
    assertEquals(1, observed[0], "only a completed press/release inside the same row is an action");
  }

  @Test
  void switchActionObserverTracksCompletedPointerAndKeyboardActivations() {
    UiToggleSwitchV1 toggle = new UiToggleSwitchV1(true, true, () -> {});
    UiProductionDataChainV1.bindControl(toggle, "@porthole-toggle-crosshair");
    UiRoot root = new UiRoot(toggle);
    root.registerFocusTarget(toggle);
    final int[] observed = {0};
    root.setDataChainObserver(
        new UiDataChainObserverV1() {
          @Override
          public void mismatch(String code, String detail) {
            throw new AssertionError(code + ": " + detail);
          }

          @Override
          public void onFrame(UiRoot root, long frameRevision, Set<String> painted) {}

          @Override
          public void onAction(UiRoot root, UiNode node, UiDataChainBindingV1 binding) {
            observed[0]++;
          }
        });
    root.layout(
        UiRect.viewport(42f, 24f),
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults()));

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(21f, 12f, 0)));
    assertEquals(0, observed[0], "switch press must not count before pointer-up");
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(21f, 12f, 0)));
    assertEquals(1, observed[0], "completed toggle click must be recorded once");

    root.requestFocus(toggle);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_SPACE, 0)));
    assertEquals(2, observed[0], "keyboard toggle must enter the same production action stream");
  }

  @Test
  void portholeWorkspaceLeavesMeasuredTransparentOpening() {
    TradingWorkstationProductionSceneV1.SceneV1 scene =
        TradingWorkstationProductionSceneV1.scene(1920, 1080, null);
    TradingWorkstationProductionSceneV1.SurfaceV1 porthole = scene.surface("porthole.page");
    PortholeDeckViewV1 view = (PortholeDeckViewV1) porthole.root.content();
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    porthole.root.layout(
        UiRect.viewport(porthole.shellBounds.width(), porthole.shellBounds.height()), context);
    UiRect opening = view.portholeBounds();
    assertTrue(
        opening.isPositive(), "dedicated porthole page must expose a real transparent opening");
    assertTrue(
        opening.width() >= porthole.shellBounds.width() * 0.50f,
        "observation deck should reserve the majority of width for the window: " + opening);
    assertTrue(
        opening.height() >= porthole.shellBounds.height() * 0.50f,
        "observation deck should reserve the majority of height for the window: " + opening);
    assertEquals(
        5,
        view.focusTargets().size(),
        "frame glow slider, three observation toggles and return must all be focusable");
    assertFalse(
        opening.x() + opening.width() > view.assistBounds().x(),
        "control column must not overlap the transparent opening");
    assertTrue(
        opening.height() >= TradingWorkstationPortholeV1.MIN_VISIBLE_HEIGHT, opening.toString());
  }

  @Test
  void productionInventoryMatchesCheckedInRustGateFixture() throws Exception {
    Path fixture =
        Paths.get(
            "rust",
            "crates",
            "sxb-application",
            "tests",
            "fixtures",
            "ui_data_chain_production_inventory.json");
    String expected = new String(Files.readAllBytes(fixture), StandardCharsets.UTF_8);
    String actual = TradingWorkstationProductionSceneV1.productionInventory().toJson();
    assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
  }

  @Test
  void everyProductionUiRootAttachesSharedDataChainHealthObserver() throws Exception {
    Path uiRoot =
        Paths.get(
            "src",
            "starsectorAdapter",
            "java",
            "org",
            "sectorbourse",
            "adapters",
            "starsector",
            "ui");
    Pattern rootCreation = Pattern.compile("new\\s+UiRoot\\s*\\(");
    List<Path> sources = new ArrayList<Path>();
    try (Stream<Path> stream = Files.walk(uiRoot)) {
      stream
          .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
          .filter(path -> !path.toString().contains("\\framework\\"))
          .filter(path -> !path.toString().contains("/framework/"))
          .sorted()
          .forEach(sources::add);
    }
    List<String> failures = new ArrayList<String>();
    for (Path source : sources) {
      String content = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
      Matcher matcher = rootCreation.matcher(content);
      while (matcher.find()) {
        int lineStart = content.lastIndexOf('\n', matcher.start()) + 1;
        int lineEnd = content.indexOf('\n', matcher.end());
        String line = content.substring(lineStart, lineEnd < 0 ? content.length() : lineEnd).trim();
        if (!line.contains("attachDataChainHealth(new UiRoot(")) {
          failures.add(uiRoot.relativize(source) + ": " + line);
        }
      }
    }
    assertTrue(
        failures.isEmpty(),
        "production UiRoot bypasses data-chain observer installation: "
            + String.join("; ", failures));
  }

  @Test
  void everyWorkspaceHasAProductionSurfaceGroup() {
    TradingWorkstationProductionSceneV1.SceneV1 scene =
        TradingWorkstationProductionSceneV1.scene(1920, 1080, null);
    Set<String> groups = new java.util.TreeSet<String>();
    for (TradingWorkstationProductionSceneV1.SurfaceV1 surface : scene.surfaces) {
      groups.add(surface.group);
    }
    for (WorkspaceId workspace : WorkspaceId.values()) {
      String expectedGroup;
      switch (workspace) {
        case OVERVIEW:
        case INSTRUMENT:
          expectedGroup = "trading";
          break;
        case MARKETS:
          expectedGroup = "markets";
          break;
        case ORDERS:
          expectedGroup = "orders";
          break;
        case ACCOUNT:
          expectedGroup = "account";
          break;
        case COMPANY_RESEARCH:
          expectedGroup = "company";
          break;
        case PORTHOLE:
          expectedGroup = "porthole";
          break;
        case DIAGNOSTICS:
          expectedGroup = "diagnostics";
          break;
        default:
          throw new AssertionError(
              "new WorkspaceId requires an explicit production surface group: " + workspace);
      }
      assertTrue(
          groups.contains(expectedGroup),
          "workspace " + workspace.id() + " lacks production surfaces in group " + expectedGroup);
    }
  }

  @Test
  void productionRuntimeSourcesAvoidScriptClassLoaderForbiddenApis() throws Exception {
    List<String> forbidden =
        Arrays.asList(
            "java.lang.reflect.Field",
            "java.lang.reflect.Method",
            "java.lang.reflect.Modifier",
            "java.lang.reflect.Constructor",
            "getDeclaredFields(",
            "getDeclaredField(",
            "getDeclaredMethods(",
            "getDeclaredMethod(",
            "setAccessible(",
            "Class.forName(",
            "java.nio.file.Files;",
            "java.nio.file.Paths;",
            "java.nio.file.Path;",
            "java.nio.file.DirectoryStream;",
            "Paths.get(",
            "Files.",
            "DirectoryStream<",
            "java.io.ByteArrayOutputStream",
            "new ByteArrayOutputStream(",
            "java.io.File;",
            "new File(",
            "java.io.FileInputStream",
            "java.io.FileOutputStream",
            "java.io.RandomAccessFile");
    for (String root : Arrays.asList("src/main/java", "src/starsectorAdapter/java")) {
      List<Path> sources = new ArrayList<Path>();
      try (Stream<Path> stream = Files.walk(Paths.get(root))) {
        stream
            .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
            .forEach(sources::add);
      }
      Collections.sort(sources);
      for (Path path : sources) {
        String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        for (String token : forbidden) {
          assertFalse(
              source.contains(token),
              path + " contains script-classloader-forbidden runtime API: " + token);
        }
      }
    }
  }

  @Test
  void handlerOwnerTableMatchesDeclaredMethodsForEveryFrameworkNode() throws Exception {
    Path directory =
        Paths.get("src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework");
    List<Path> sources = new ArrayList<Path>();
    try (Stream<Path> stream = Files.list(directory)) {
      stream
          .filter(path -> path.toString().endsWith(".java"))
          .filter(
              path -> {
                Path fileName = path.getFileName();
                return fileName != null && !fileName.toString().equals("package-info.java");
              })
          .forEach(sources::add);
    }
    Collections.sort(sources);
    for (Path source : sources) {
      String fileName = Objects.requireNonNull(source.getFileName(), "source file name").toString();
      String simpleName = fileName.substring(0, fileName.length() - ".java".length());
      Class<?> type =
          Class.forName(
              "org.sectorbourse.adapters.starsector.ui.framework." + simpleName,
              false,
              ProductionUiDataChainInventoryV1Test.class.getClassLoader());
      if (!UiNode.class.isAssignableFrom(type)) {
        continue;
      }
      assertEquals(
          declaringOwner(type, "paint", UiRenderContext.class),
          UiProductionDataChainV1.paintHandlerOwner(type),
          "paint owner drift: " + simpleName);
      assertEquals(
          declaringOwner(type, "handleInput", UiInputEventV1.class),
          UiProductionDataChainV1.inputHandlerOwner(type),
          "input owner drift: " + simpleName);
    }
  }

  @Test
  void heatmapPresenterNormalizesBothSectorAndCompanyTilesBeforeConstruction() throws Exception {
    String presenter =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                        + "TradingTerminalSessionPresenterV1.java")),
            StandardCharsets.UTF_8);

    // 两条热力图入口都必须通过同一个收敛函数，而不是只在其中一种筛选维度上打补丁。
    assertTrue(presenter.contains("MarketScreenerContentV1.heatmapTone(aggregate.tone())"));
    assertTrue(presenter.contains("MarketScreenerContentV1.heatmapTone(tone)"));
  }

  private static Class<?> declaringOwner(Class<?> type, String name, Class<?> parameter)
      throws Exception {
    for (Class<?> current = type; current != null; current = current.getSuperclass()) {
      try {
        Method ignored = current.getDeclaredMethod(name, parameter);
        assertTrue(ignored != null);
        return current;
      } catch (NoSuchMethodException ignored) {
        // 继续检查父类声明。
      }
    }
    throw new AssertionError("method not found: " + type.getName() + "." + name);
  }

  @Test
  void watchlistViewportIsPagedAndNeverSilentlyTruncated() {
    UiDataChainInventoryV1.Entry watchlist =
        entry(TradingWorkstationProductionSceneV1.productionInventory(), "market.watchlist.rows");

    assertEquals(64, watchlist.viewportCapacity);
    assertEquals("PAGE", watchlist.overflowPolicy);
    assertEquals("market.watchlist.total_count", watchlist.totalCountField);
    assertEquals("market.watchlist.visible_count", watchlist.visibleCountField);
    assertFalse(watchlist.overflowPolicy.equals("SILENT_TRUNCATE"));
  }

  @Test
  void forgedHandlerAndMissingConsumerFailInventoryGate() {
    UiDataChainBindingV1.HandlerV1 realDraw = UiDataChainBindingV1.HandlerV1.paint(Button.class);
    Map<String, String> states = new LinkedHashMap<String, String>();
    for (String state :
        Arrays.asList("AVAILABLE", "EMPTY", "UNAVAILABLE", "STALE", "UNSUPPORTED", "UNBOUND")) {
      states.put(state, "test");
    }
    UiDataChainInventoryV1.Entry forged =
        UiDataChainInventoryV1.Entry.dynamic(
            "fake.handler",
            "test",
            UiDataChainInventoryV1.Kind.DYNAMIC_FIELD,
            "RustCommittedSnapshot.test",
            "RUST_COMMITTED_SNAPSHOT",
            true,
            "snapshot.test",
            "StrictTestParserV1",
            "test.field",
            true,
            Collections.singletonList("FakeViewV1.paintRows"),
            "FakeViewV1.paintRows",
            null,
            null,
            Collections.<String>emptyList(),
            false,
            0,
            "SCROLL",
            null,
            null,
            states,
            realDraw,
            null);
    UiDataChainInventoryV1.Report forgedReport =
        UiDataChainInventoryV1.of(
                Collections.singletonList(forged), Collections.<String, String>emptyMap())
            .validate();
    assertFalse(forgedReport.passed());
    assertTrue(forgedReport.summary().contains("SXB-UI-CHAIN-HANDLER-UNRESOLVED"));

    UiDataChainInventoryV1.Entry missingConsumer =
        UiDataChainInventoryV1.Entry.dynamic(
            "missing.consumer",
            "test",
            UiDataChainInventoryV1.Kind.DYNAMIC_FIELD,
            "RustCommittedSnapshot.test",
            "RUST_COMMITTED_SNAPSHOT",
            true,
            "snapshot.test",
            "StrictTestParserV1",
            "test.field",
            true,
            Collections.<String>emptyList(),
            realDraw.canonicalName(),
            null,
            null,
            Collections.<String>emptyList(),
            false,
            0,
            "SCROLL",
            null,
            null,
            states,
            realDraw,
            null);
    UiDataChainInventoryV1.Report consumerReport =
        UiDataChainInventoryV1.of(
                Collections.singletonList(missingConsumer), Collections.<String, String>emptyMap())
            .validate();
    assertFalse(consumerReport.passed());
    assertTrue(consumerReport.summary().contains("SXB-UI-CHAIN-VIEW-MODEL-MISSING"));
  }

  @Test
  void collectorProducesSameBindingsWithoutManualInventoryEnumeration() {
    UiDataChainCollectorV1 collector = new UiDataChainCollectorV1();
    UiProductionDataChainV1.Scope scope = UiProductionDataChainV1.collect(collector);
    try {
      new TradingFormViewV1(ticketLikeForm());
    } finally {
      scope.close();
    }
    assertTrue(collector.bindings().size() >= 2);
    assertTrue(collector.conflicts().isEmpty());
    assertTrue(
        collector.inventory().validate().passed(), collector.inventory().validate().summary());
  }

  @Test
  void literalProductionControlsAndInputsAllResolveToRegisteredContracts() throws Exception {
    Pattern pattern =
        Pattern.compile(
            "(?:new\\s+[A-Za-z0-9_.]*(?:ActionV1|SliderSpecV1|TextInputSpecV1)|readOnlyAction)"
                + "\\s*\\(\\s*\"([^\"]+)\"");
    Path uiRoot =
        Paths.get(
            "src",
            "starsectorAdapter",
            "java",
            "org",
            "sectorbourse",
            "adapters",
            "starsector",
            "ui");
    List<Path> sources = new ArrayList<Path>();
    try (Stream<Path> stream = Files.walk(uiRoot)) {
      stream
          .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
          .sorted()
          .forEach(sources::add);
    }
    for (Path relative : sources) {
      String source = new String(Files.readAllBytes(relative), StandardCharsets.UTF_8);
      Matcher matcher = pattern.matcher(source);
      while (matcher.find()) {
        String id = matcher.group(1);
        assertTrue(
            UiProductionDataChainV1.hasControl(id),
            "literal production control lacks registered data-chain contract: "
                + id
                + " in "
                + uiRoot.relativize(relative));
      }
    }
  }

  private static TradingFormContentV1 ticketLikeForm() {
    return new TradingFormContentV1(
        Arrays.<TradingFormContentV1.BlockV1>asList(
            TradingFormContentV1.row(
                30,
                4,
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "ticket-buy",
                        "做多",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.POSITIVE,
                        () -> {
                          return;
                        }),
                    1f,
                    60))));
  }

  private static boolean hasKind(
      UiDataChainInventoryV1 inventory, UiDataChainInventoryV1.Kind kind) {
    for (UiDataChainInventoryV1.Entry entry : inventory.entries()) {
      if (entry.kind == kind) {
        return true;
      }
    }
    return false;
  }

  private static UiDataChainInventoryV1.Entry entry(UiDataChainInventoryV1 inventory, String id) {
    for (UiDataChainInventoryV1.Entry entry : inventory.entries()) {
      if (entry.id.equals(id)) {
        return entry;
      }
    }
    return null;
  }

  private static String concreteActionSample(String expression) {
    String first = expression.split("\\|", -1)[0].trim();
    return first.endsWith("*") ? first.substring(0, first.length() - 1) + "sample" : first;
  }
}
