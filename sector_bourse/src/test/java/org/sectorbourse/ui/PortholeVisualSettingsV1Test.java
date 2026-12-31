/*
 * 测试职责：锁定观景台视觉设置的默认值、范围校验、不可变更新与动画换算，防止运行时与预览各自解释。
 * 边界：纯值对象测试，不启动渲染后端、不读取游戏或存档。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;

class PortholeVisualSettingsV1Test {
  @Test
  void defaultsMatchThePublishedObservationDeckReference() {
    PortholeVisualSettingsV1 defaults = PortholeVisualSettingsV1.defaults();
    assertEquals(68, defaults.glassReflectionPercent());
    assertEquals(42, defaults.flowSpeedPercent());
    assertTrue(defaults.dynamicLight());
    assertTrue(defaults.frameHighlight());
    assertEquals(PortholeVisualSettingsV1.GlassTintV1.COOL_WHITE, defaults.glassTint());
    assertEquals(1f, defaults.reflectionMultiplier(), 0.0001f);
    assertEquals(0L, defaults.effectiveAnimationTimeNanos(0L));
  }

  @Test
  void immutableUpdatesDoNotMutateTheOriginalSnapshot() {
    PortholeVisualSettingsV1 defaults = PortholeVisualSettingsV1.defaults();
    PortholeVisualSettingsV1 changed =
        defaults
            .withGlassReflectionPercent(100)
            .withFlowSpeedPercent(50)
            .withDynamicLight(false)
            .withFrameHighlight(false)
            .withGlassTint(PortholeVisualSettingsV1.GlassTintV1.INDIGO);
    assertEquals(68, defaults.glassReflectionPercent());
    assertEquals(100, changed.glassReflectionPercent());
    assertEquals(50, changed.flowSpeedPercent());
    assertFalse(changed.dynamicLight());
    assertFalse(changed.frameHighlight());
    assertEquals(PortholeVisualSettingsV1.GlassTintV1.INDIGO, changed.glassTint());
  }

  @Test
  void animationTimeHonoursFlowSpeedAndDynamicLight() {
    PortholeVisualSettingsV1 defaults = PortholeVisualSettingsV1.defaults();
    assertEquals(420_000_000L, defaults.effectiveAnimationTimeNanos(1_000_000_000L));
    PortholeVisualSettingsV1 staticLight = defaults.withDynamicLight(false);
    assertEquals(0L, staticLight.effectiveAnimationTimeNanos(1_000_000_000L));
    PortholeVisualSettingsV1 stoppedFlow = defaults.withFlowSpeedPercent(0);
    assertEquals(0L, stoppedFlow.effectiveAnimationTimeNanos(1_000_000_000L));
    assertEquals(0f, staticLight.reflectionMultiplier(), 0.0001f);
    assertEquals(
        100f / 68f, defaults.withGlassReflectionPercent(100).reflectionMultiplier(), 0.0001f);
    assertEquals(0f, defaults.withGlassReflectionPercent(0).reflectionMultiplier(), 0.0001f);
  }

  @Test
  @SuppressFBWarnings(
      value = "RV_RETURN_VALUE_IGNORED_INFERRED",
      justification = "测试只验证非法输入被不可变设置构造器拒绝，不产生可观察状态。")
  void rejectsOutOfRangePercentagesAndRestoresKnownTintIds() {
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          PortholeVisualSettingsV1 invalid =
              PortholeVisualSettingsV1.defaults().withGlassReflectionPercent(-1);
          throw new AssertionError("expected rejection, got " + invalid);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          PortholeVisualSettingsV1 invalid =
              PortholeVisualSettingsV1.defaults().withFlowSpeedPercent(101);
          throw new AssertionError("expected rejection, got " + invalid);
        });
    assertEquals(
        PortholeVisualSettingsV1.GlassTintV1.WARM_GOLD,
        PortholeVisualSettingsV1.GlassTintV1.fromId("warm_gold"));
    assertEquals(
        PortholeVisualSettingsV1.GlassTintV1.COOL_WHITE,
        PortholeVisualSettingsV1.GlassTintV1.fromId("missing"));
  }
}
