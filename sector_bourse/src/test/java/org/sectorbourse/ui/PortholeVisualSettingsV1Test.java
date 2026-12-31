/*
 * 测试职责：锁定观景台装甲边框与静态观测辅助的默认值、范围校验和不可变更新。
 * 边界：纯值对象测试，不启动渲染后端、不读取游戏或存档。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PortholeVisualSettingsV1Test {
  @Test
  void defaultsEnableArmoredFrameAndObservationAids() {
    PortholeVisualSettingsV1 defaults = PortholeVisualSettingsV1.defaults();
    assertEquals(PortholeVisualSettingsV1.DEFAULT_FRAME_GLOW_PERCENT, defaults.frameGlowPercent());
    assertTrue(defaults.crosshairEnabled());
    assertTrue(defaults.bearingTicksEnabled());
    assertTrue(defaults.reinforcedFrame());
    assertEquals(1f, defaults.frameGlowMultiplier(), 0.0001f);
  }

  @Test
  void immutableUpdatesDoNotMutateTheOriginalSnapshot() {
    PortholeVisualSettingsV1 defaults = PortholeVisualSettingsV1.defaults();
    PortholeVisualSettingsV1 changed =
        defaults
            .withFrameGlowPercent(100)
            .withCrosshairEnabled(false)
            .withBearingTicksEnabled(false)
            .withReinforcedFrame(false);
    assertEquals(PortholeVisualSettingsV1.DEFAULT_FRAME_GLOW_PERCENT, defaults.frameGlowPercent());
    assertEquals(100, changed.frameGlowPercent());
    assertFalse(changed.crosshairEnabled());
    assertFalse(changed.bearingTicksEnabled());
    assertFalse(changed.reinforcedFrame());
    assertTrue(defaults.crosshairEnabled());
    assertTrue(defaults.bearingTicksEnabled());
    assertTrue(defaults.reinforcedFrame());
  }

  @Test
  void frameGlowScalesFromNoHighlightToOneHundredPercent() {
    PortholeVisualSettingsV1 defaults = PortholeVisualSettingsV1.defaults();
    assertEquals(0f, defaults.withFrameGlowPercent(0).frameGlowMultiplier(), 0.0001f);
    assertEquals(
        100f / PortholeVisualSettingsV1.DEFAULT_FRAME_GLOW_PERCENT,
        defaults.withFrameGlowPercent(100).frameGlowMultiplier(),
        0.0001f);
  }

  @Test
  void rejectsOutOfRangeGlowPercentages() {
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          throw new AssertionError(PortholeVisualSettingsV1.defaults().withFrameGlowPercent(-1));
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          throw new AssertionError(PortholeVisualSettingsV1.defaults().withFrameGlowPercent(101));
        });
  }
}
