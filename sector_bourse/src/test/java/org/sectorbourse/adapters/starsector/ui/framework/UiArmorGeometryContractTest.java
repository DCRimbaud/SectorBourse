/*
 * 测试职责：防止生产 UI 组件绕过共享装甲原语，重新引入圆角卡片、胶囊按钮或圆角芯片。
 * 检查范围：Starsector UI framework 的生产源码；真正的数据圆点、图表标记与图例色块保留在固定白名单。
 * 失败语义：新增或修改的组件文件出现裸圆角绘制调用时立即失败，并指出越权文件路径。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class UiArmorGeometryContractTest {
  private static final Path FRAMEWORK_ROOT =
      Paths.get("src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework");

  /** 仅允许数据图形文件使用圆角命令；它们画的是点位、图例色块或曲率标记，不是可点击组件外壳。 */
  private static final Set<String> ROUNDED_DATA_GRAPHICS_FILES =
      new HashSet<String>(
          Arrays.asList(
              "UiRoundedGlassPaintV1.java",
              "AccountActivityPanelViewV1.java",
              "AccountCalendarBodyViewsV1.java",
              "AccountCalendarInspectorViewV1.java",
              "AccountDashboardViewV1.java",
              "PriceChartCanvasV1.java"));

  /**
   * 仅数据面允许保留“平涂 + 细轮廓”的组合：日历格、进度轨和图表绘图区本身就是数据坐标空间， 不能被三层装饰装甲压缩。 卡片、表头、页签、标签、弹窗、按钮和辅助徽章必须直接调用
   * fillPanel/fillArmorControl，不能在平底外再挂一道轮廓。
   */
  private static final Set<String> OUTLINED_DATA_SURFACE_FILES =
      new HashSet<String>(
          Arrays.asList(
              "AccountCalendarBodyViewsV1.java",
              "AccountDashboardViewV1.java",
              "Button.java",
              "MarketScreenerViewV1.java",
              "OrdersInspectorViewV1.java",
              "SignalBalanceViewV1.java"));

  @Test
  void componentSourcesRouteRoundedShapesOnlyThroughDataGraphicsAllowlist() throws IOException {
    List<String> violations;
    try (Stream<Path> files = Files.walk(FRAMEWORK_ROOT)) {
      violations =
          files
              .filter(path -> path.toString().endsWith(".java"))
              .filter(path -> !ROUNDED_DATA_GRAPHICS_FILES.contains(fileName(path)))
              .filter(UiArmorGeometryContractTest::containsRawRoundedCall)
              .map(path -> FRAMEWORK_ROOT.relativize(path).toString().replace('\\', '/'))
              .sorted()
              .collect(Collectors.toList());
    }
    assertTrue(
        violations.isEmpty(),
        "component sources must use fillArmor/outlineArmor or fillPanel/outlinePanel "
            + "instead of raw rounded primitives: "
            + violations);
  }

  @Test
  void componentSurfacesDoNotRevertToFillPlusThinOutline() throws IOException {
    List<String> violations;
    try (Stream<Path> files = Files.walk(FRAMEWORK_ROOT)) {
      violations =
          files
              .filter(path -> path.toString().endsWith(".java"))
              .filter(path -> !OUTLINED_DATA_SURFACE_FILES.contains(fileName(path)))
              .filter(UiArmorGeometryContractTest::containsPanelOutlineCall)
              .map(path -> FRAMEWORK_ROOT.relativize(path).toString().replace('\\', '/'))
              .sorted()
              .collect(Collectors.toList());
    }
    assertTrue(
        violations.isEmpty(),
        "component surfaces must use solid fillPanel/fillArmorControl armor instead of "
            + "flat fill plus outline; only allowlisted data surfaces may keep outlines: "
            + violations);
  }

  private static String fileName(Path path) {
    Path fileName = path.getFileName();
    if (fileName == null) {
      throw new IllegalStateException("UI framework source path has no file name: " + path);
    }
    return fileName.toString();
  }

  private static boolean containsRawRoundedCall(Path path) {
    try {
      String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
      return source.contains(".fillRounded(")
          || source.contains(".strokeRounded(")
          || source.contains("UiRoundedGlassPaintV1.fill(")
          || source.contains("UiRoundedGlassPaintV1.outline(");
    } catch (IOException failure) {
      throw new IllegalStateException("failed to inspect UI framework source: " + path, failure);
    }
  }

  private static boolean containsPanelOutlineCall(Path path) {
    try {
      String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
      return source.contains(".outlineArmor(") || source.contains(".outlinePanel(");
    } catch (IOException failure) {
      throw new IllegalStateException("failed to inspect UI framework source: " + path, failure);
    }
  }
}
