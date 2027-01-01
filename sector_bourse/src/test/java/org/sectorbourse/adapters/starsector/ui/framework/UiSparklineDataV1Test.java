/*
 * 测试职责：锁定所有账户、公司和共享指标条共用的迷你趋势输入复制契约。
 * 边界：只验证纯数组校验与防御性复制，不读取游戏状态、主题或渲染上下文。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

final class UiSparklineDataV1Test {
  /**
   * 输入工具必须是内容模型与共享视图之间的唯一门禁：接受空数组和 2..720 个有限点，并复制 调用方存储。这样 Presenter 后续复用或改写工作数组时，不会污染已构造的
   * retained 内容。
   */
  @Test
  void copiesSupportedSeriesAndRejectsInvalidShape() {
    float[] source = new float[] {100f, 101f, 99f};
    float[] copied = UiSparklineDataV1.copy(source, "test sparkline");
    assertEquals(3, copied.length);
    assertNotSame(source, copied);
    source[1] = -1f;
    assertEquals(101f, copied[1]);

    assertEquals(0, UiSparklineDataV1.copy(null, "empty").length);
    assertEquals(0, UiSparklineDataV1.copy(new float[0], "empty").length);
    assertEquals(720, UiSparklineDataV1.copy(new float[720], "maximum").length);
  }

  @Test
  void rejectsSinglePointOversizeAndNonFiniteSamples() {
    // 单点无法表示趋势、721 点会绕过展示预算、NaN/Infinity 会破坏几何，
    // 三类坏数据都在生产者边界抛错，不能留给视图静默吞掉。
    assertThrows(
        IllegalArgumentException.class,
        () -> UiSparklineDataV1.copy(new float[] {1f}, "single point"));
    assertThrows(
        IllegalArgumentException.class, () -> UiSparklineDataV1.copy(new float[721], "oversize"));
    assertThrows(
        IllegalArgumentException.class,
        () -> UiSparklineDataV1.copy(new float[] {1f, Float.NaN}, "nan"));
    assertThrows(
        IllegalArgumentException.class,
        () -> UiSparklineDataV1.copy(new float[] {1f, Float.POSITIVE_INFINITY}, "infinite"));
  }
}
