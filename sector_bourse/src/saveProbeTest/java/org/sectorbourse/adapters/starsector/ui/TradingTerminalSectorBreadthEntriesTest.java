/*
 * 职责：验证顶部行业表只显示真实返回的行业，并保留动态追加行业的排序通路。
 * 边界：只测试纯列表排序，不读取游戏会话、市场快照或 UI 绘制。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.SectorBreadthTableViewV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;

/** 顶部行业表排序与空行业过滤测试。 */
class TradingTerminalSectorBreadthEntriesTest {
  @Test
  void omitsUnlistedCoreSectorsButKeepsReturnedDynamicSectors() {
    TradingTerminalSessionStateV1.SectorBreadthAccumulator aquaculture = row("水产", true, 0.0012d);
    TradingTerminalSessionStateV1.SectorBreadthAccumulator mining = row("采矿", true, -0.0007d);
    TradingTerminalSessionStateV1.SectorBreadthAccumulator research = row("科研服务", false, 0d);

    List<SectorBreadthTableViewV1.EntryV1> entries =
        TradingTerminalSessionPresenterV1.orderSectorBreadthEntries(
            Arrays.asList(research, mining, aquaculture),
            Arrays.asList("农业", "水产", "采矿", "精炼", "能源加工", "重工业", "消费品"));

    assertEquals(3, entries.size());
    assertEquals("水产", entries.get(0).name());
    assertEquals("+0.12%", entries.get(0).value());
    assertEquals(SectorBreadthTableViewV1.ToneV1.POSITIVE, entries.get(0).tone());
    assertEquals("采矿", entries.get(1).name());
    assertEquals("-0.07%", entries.get(1).value());
    assertEquals(SectorBreadthTableViewV1.ToneV1.NEGATIVE, entries.get(1).tone());
    assertEquals("科研服务", entries.get(2).name());
    assertEquals("--", entries.get(2).value());
    assertEquals(SectorBreadthTableViewV1.ToneV1.MUTED, entries.get(2).tone());
  }

  @Test
  void returnsEmptyListWhenNoSectorRowsExist() {
    List<SectorBreadthTableViewV1.EntryV1> entries =
        TradingTerminalSessionPresenterV1.orderSectorBreadthEntries(
            Collections.<TradingTerminalSessionStateV1.SectorBreadthAccumulator>emptyList(),
            Arrays.asList("农业", "水产", "采矿", "精炼", "能源加工", "重工业", "消费品"));

    assertEquals(0, entries.size());
  }

  private static TradingTerminalSessionStateV1.SectorBreadthAccumulator row(
      String name, boolean hasChange, double averageRatio) {
    TradingRuntimeSessionV1.SectorBreadthRowV1 source =
        new TradingRuntimeSessionV1.SectorBreadthRowV1();
    source.name = name;
    source.hasChange = hasChange;
    source.averageRatio = averageRatio;
    return new TradingTerminalSessionStateV1.SectorBreadthAccumulator(source);
  }
}
