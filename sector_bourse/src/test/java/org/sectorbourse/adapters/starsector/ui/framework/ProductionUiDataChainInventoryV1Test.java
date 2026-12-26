/*
 * 测试职责：锁定从真实生产 View 构造自动汇总的完整 inventory、真实处理器解析与主要交互覆盖。
 * 边界：不读取游戏、存档或共享证据；在虚拟 uiFrameworkTest source set 内运行。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import org.sectorbourse.ui.UiDataChainBindingV1;
import org.sectorbourse.ui.UiDataChainCollectorV1;
import org.sectorbourse.ui.UiDataChainInventoryV1;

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
            "account.activity.rows",
            "account.fills",
            "risk.timeline",
            "market.view.tab",
            "ticket-leverage-slider",
            "exit-plan-apply",
            "numeric.confirm")) {
      assertTrue(entry(inventory, required) != null, "missing production chain " + required);
    }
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
          .filter(path -> !path.getFileName().toString().equals("package-info.java"))
          .forEach(sources::add);
    }
    Collections.sort(sources);
    for (Path source : sources) {
      String fileName = source.getFileName().toString();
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
    for (String relative :
        Arrays.asList(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/TradingTerminalWorkstationLayoutV1.java",
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/TradingTerminalWorkstationPresenterV1.java")) {
      String source = new String(Files.readAllBytes(Paths.get(relative)), StandardCharsets.UTF_8);
      Matcher matcher = pattern.matcher(source);
      while (matcher.find()) {
        String id = matcher.group(1);
        assertTrue(
            UiProductionDataChainV1.hasControl(id),
            "literal production control lacks registered data-chain contract: " + id);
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
                        () -> {}),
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
}
