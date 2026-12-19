/*
 * 测试职责：验证快速定点转换与旧 BigDecimal HALF_UP 路径在代表性输入上逐值一致。
 * 边界：纯数值单元测试，不加载游戏、不读取市场或存档。
 * 最近修改：2026-12-10。
 */

package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalLong;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ObservationFixedPointV1Test {
  @Test
  void matchesBigDecimalHalfUpForRepresentativeAndRandomFloats() {
    double[] scales = {1_000.0d, 10_000.0d};
    float[] boundaries = {
      0.0f,
      -0.0f,
      0.00005f,
      -0.00005f,
      0.00015f,
      -0.00015f,
      1.23455f,
      -1.23455f,
      12_345.678f,
      -12_345.678f
    };
    SplittableRandom random = new SplittableRandom(20261210L);
    for (double scale : scales) {
      for (float value : boundaries) {
        assertMatchesLegacy(value, scale);
      }
      for (int index = 0; index < 20_000; index++) {
        assertMatchesLegacy((float) random.nextDouble(-1_000_000.0d, 1_000_000.0d), scale);
      }
    }
  }

  @Test
  void rejectsNonFiniteAndOverflowingValues() {
    assertFalse(ObservationFixedPointV1.optionalFixed(Float.NaN, 10_000.0d).isPresent());
    assertFalse(
        ObservationFixedPointV1.optionalFixed(Float.POSITIVE_INFINITY, 10_000.0d).isPresent());
    assertFalse(ObservationFixedPointV1.optionalFixed(Float.MAX_VALUE, 10_000.0d).isPresent());
  }

  private static void assertMatchesLegacy(float value, double scale) {
    OptionalLong expected =
        OptionalLong.of(
            BigDecimal.valueOf((double) value)
                .multiply(BigDecimal.valueOf(scale))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact());
    assertEquals(expected, ObservationFixedPointV1.optionalFixed(value, scale));
  }
}
