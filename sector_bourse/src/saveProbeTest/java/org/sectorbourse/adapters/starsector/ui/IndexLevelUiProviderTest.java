/*
 * 测试职责：验证指数只读 UI 视图的稳定排序、可用性耦合和 Rust 枚举映射。
 * 边界：只构造纯 UI 值，不加载 DLL、不读取游戏存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** 指数水平 UI 视图测试。 */
class IndexLevelUiProviderTest {
  private static final String HASH = repeat('a');

  @Test
  void viewSortsIndicesAndAcceptsAvailableAndUnavailableCousins() {
    IndexLevelUiProvider.IndexLevelV1 available =
        new IndexLevelUiProvider.IndexLevelV1(
            "sxb-industry-b",
            IndexLevelUiProvider.Kind.INDUSTRY,
            IndexLevelUiProvider.Status.AVAILABLE,
            OptionalLong.of(10_000L),
            Collections.<String>emptyList());
    IndexLevelUiProvider.IndexLevelV1 unavailable =
        new IndexLevelUiProvider.IndexLevelV1(
            "sxb-composite",
            IndexLevelUiProvider.Kind.COMPOSITE,
            IndexLevelUiProvider.Status.UNAVAILABLE,
            OptionalLong.empty(),
            Arrays.asList("equity:missing"));

    IndexLevelUiProvider.IndexLevelUiViewV1 view =
        new IndexLevelUiProvider.IndexLevelUiViewV1(
            3L, HASH, 7L, Arrays.asList(available, unavailable));

    assertEquals("sxb-composite", view.indices().get(0).indexId());
    assertEquals("sxb-industry-b", view.indices().get(1).indexId());
    assertEquals(7L, view.gameDay());
  }

  @Test
  void unavailableIndexCannotCarryAPriceAndKnowsItsMissingComponents() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexLevelUiProvider.IndexLevelV1(
                "sxb-composite",
                IndexLevelUiProvider.Kind.COMPOSITE,
                IndexLevelUiProvider.Status.UNAVAILABLE,
                OptionalLong.of(1L),
                Arrays.asList("equity:missing")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndexLevelUiProvider.IndexLevelV1(
                "sxb-composite",
                IndexLevelUiProvider.Kind.COMPOSITE,
                IndexLevelUiProvider.Status.AVAILABLE,
                OptionalLong.of(1L),
                Arrays.asList("equity:missing")));
  }

  @Test
  void rustEnumNamesMapThroughTheUiBoundary() {
    assertEquals(
        IndexLevelUiProvider.Kind.COMPOSITE, StarsectorIndexLevelUiProvider.kind("COMPOSITE"));
    assertEquals(
        IndexLevelUiProvider.Status.UNAVAILABLE,
        StarsectorIndexLevelUiProvider.status("UNAVAILABLE"));
    assertThrows(
        IllegalArgumentException.class, () -> StarsectorIndexLevelUiProvider.kind("UNKNOWN"));
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
