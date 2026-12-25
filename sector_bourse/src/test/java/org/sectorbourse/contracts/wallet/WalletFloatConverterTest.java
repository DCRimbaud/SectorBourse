// 保护规范的钱包浮点转换：零、负零与常见小数必须得到确定的规范文本与最小单位金额。
// 锁定十进制中点采用远离零的半入舍入模式，并验证规范文本可精确往返回原始二进制三十二位。
// 验证非有限、负值与缩放溢出仅被分类为无效状态，绝不伪造零金额或抛出转换异常。
// 失败诊断方向：往返断言失败时检查文本解析精度，分类失败时检查状态判定顺序。

package org.sectorbourse.contracts.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 保护规范的钱包浮点转换以及非修改式的无效值分类。 */
class WalletFloatConverterTest {
  static {
    WalletObservationTestSupportV1.bind();
  }

  @Test
  void convertsZeroNegativeZeroAndCommonDecimals() {
    assertObserved(0.0f, "0.0", 0L);
    assertObserved(-0.0f, "-0.0", 0L);
    assertObserved(0.1f, "0.1", 1_000L);
    assertObserved(1234.5678f, "1234.5677", 12_345_677L);
    assertObserved(Float.MIN_VALUE, "1.4E-45", 0L);
  }

  @Test
  void roundsDecimalTiesHalfAwayFromZero() {
    WalletFloatConversion midpoint = WalletFloatConverter.convert(1.23445f);
    WalletFloatConversion belowMidpoint = WalletFloatConverter.convert(1.23444f);

    assertEquals("1.23445", midpoint.canonicalText());
    assertEquals(12_345L, midpoint.requireMinorUnits());
    assertEquals(12_344L, belowMidpoint.requireMinorUnits());
  }

  @Test
  void preservesJava17FloatTextForBoundaryRoundingVector() {
    WalletFloatConversion conversion =
        WalletFloatConverter.convert(Float.intBitsToFloat(1_779_290_803));

    assertEquals(WalletFloatConversion.Status.OUT_OF_RANGE, conversion.status());
    assertEquals("4.2863384E25", conversion.canonicalText());
    assertTrue(conversion.roundTripsExactly());
  }

  @Test
  void canonicalTextRoundTripsToCapturedBinary32Bits() {
    float[] values = {0.0f, -0.0f, 0.1f, 1.23445f, 1234.5678f, Float.MIN_VALUE, 9.2233718E14f};

    for (float value : values) {
      WalletFloatConversion conversion = WalletFloatConverter.convert(value);
      assertEquals(
          Float.floatToIntBits(value),
          Float.floatToIntBits(Float.parseFloat(conversion.canonicalText())));
      assertTrue(conversion.roundTripsExactly(), conversion.toString());
    }
  }

  @Test
  void classifiesAllNonFiniteValuesWithoutInventingZero() {
    assertInvalid(Float.NaN, WalletFloatConversion.Status.NON_FINITE);
    assertInvalid(Float.POSITIVE_INFINITY, WalletFloatConversion.Status.NON_FINITE);
    assertInvalid(Float.NEGATIVE_INFINITY, WalletFloatConversion.Status.NON_FINITE);
  }

  @Test
  void rejectsNegativeWalletValuesWithoutConvertingThem() {
    assertInvalid(-0.0001f, WalletFloatConversion.Status.NEGATIVE);
    assertInvalid(-1.23445f, WalletFloatConversion.Status.NEGATIVE);
  }

  @Test
  void classifiesScaledOverflow() {
    assertInvalid(Float.MAX_VALUE, WalletFloatConversion.Status.OUT_OF_RANGE);
    assertInvalid(9.2233731E14f, WalletFloatConversion.Status.OUT_OF_RANGE);
  }

  private static void assertObserved(
      float raw, String expectedCanonicalText, long expectedMinorUnits) {
    WalletFloatConversion conversion = WalletFloatConverter.convert(raw);

    assertEquals(WalletFloatConversion.Status.OBSERVED, conversion.status());
    assertTrue(conversion.isObserved());
    assertEquals(expectedCanonicalText, conversion.canonicalText());
    assertEquals(expectedMinorUnits, conversion.requireMinorUnits());
    assertTrue(conversion.minorUnits().isPresent());
  }

  private static void assertInvalid(float raw, WalletFloatConversion.Status expectedStatus) {
    WalletFloatConversion conversion = WalletFloatConverter.convert(raw);

    assertEquals(expectedStatus, conversion.status());
    assertFalse(conversion.isObserved());
    assertFalse(conversion.minorUnits().isPresent());
    assertThrows(IllegalStateException.class, conversion::requireMinorUnits);
  }
}
