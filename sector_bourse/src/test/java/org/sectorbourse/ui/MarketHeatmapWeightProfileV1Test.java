/*
 * 测试职责：验证热力图权重按游戏月冻结、跨月刷新及回档清空。
 * 失败诊断：若同月权重发生变化，检查月份键是否误用了真实月历；若回档仍沿用旧值，检查月份切换是否清表。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MarketHeatmapWeightProfileV1Test {
  @Test
  void freezesCompanyWeightWithinMonthAndRefreshesAcrossMonthOrRollback() {
    MarketHeatmapWeightProfileV1 profile = new MarketHeatmapWeightProfileV1();

    profile.enterGameDay(30L);
    assertEquals(100d, profile.companyWeight("equity:alpha", 100d));
    assertEquals(100d, profile.companyWeight("equity:alpha", 900d), "月内市值变化不能让已布局色块改面积");

    profile.enterGameDay(59L);
    assertEquals(100d, profile.companyWeight("equity:alpha", 900d));

    profile.enterGameDay(60L);
    assertEquals(900d, profile.companyWeight("equity:alpha", 900d), "跨月必须重新取样");

    profile.enterGameDay(30L);
    assertEquals(250d, profile.companyWeight("equity:alpha", 250d), "回档到旧月份必须清空未来缓存");
  }

  @Test
  void rejectsInvalidInputWithoutCreatingPartialWeight() {
    MarketHeatmapWeightProfileV1 profile = new MarketHeatmapWeightProfileV1();

    assertThrows(IllegalArgumentException.class, () -> profile.enterGameDay(-1L));
    assertThrows(IllegalStateException.class, () -> profile.companyWeight("equity:alpha", 100d));

    profile.enterGameDay(0L);
    assertThrows(IllegalArgumentException.class, () -> profile.companyWeight(" ", 100d));
    assertThrows(IllegalArgumentException.class, () -> profile.companyWeight("equity:alpha", 0d));
    assertThrows(
        IllegalArgumentException.class,
        () -> profile.companyWeight("equity:alpha", Double.POSITIVE_INFINITY));
    assertEquals(25d, profile.companyWeight("equity:alpha", 25d));
  }

  @Test
  void clearResetsSameMonthWhenRuntimeSessionChanges() {
    MarketHeatmapWeightProfileV1 profile = new MarketHeatmapWeightProfileV1();
    profile.enterGameDay(90L);
    assertEquals(100d, profile.companyWeight("equity:alpha", 100d));
    assertEquals(40d, profile.companyWeight("equity:beta", 40d));

    profile.clear();
    profile.enterGameDay(90L);
    assertEquals(800d, profile.companyWeight("equity:alpha", 800d));
    assertEquals(40d, profile.companyWeight("equity:beta", 40d));
  }
}
