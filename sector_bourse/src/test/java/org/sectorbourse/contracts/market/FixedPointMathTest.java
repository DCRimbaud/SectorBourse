// 锁定受检算术与宽乘除的数学语义：向下取整为数学地板、半舍入远离零、精确模式拒绝任何舍入损失。
// 保护不变量：中间乘积溢出时走宽路径仍保持边界语义、非正分母在除法前被拒绝并返回稳定错误码。
// 覆盖 BigDecimal 与 Money 的精确换算：允许尾随零、拒绝低于最小货币单位的值及超出有符号长整型范围的金额。
// 失败诊断方向：先核对异常消息码（LONG_OVERFLOW、DIVISION_BY_ZERO 等），再检查正负数舍入对称性。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;

/** 受检算术、宽乘法以及精确现金换算测试。 */
class FixedPointMathTest {
  @Test
  void checkedPrimitiveOperationsRejectOverflow() {
    assertLongOverflowFailure(
        () -> assertEquals(0L, FixedPointMath.checkedAdd(Long.MAX_VALUE, 1L)));
    assertLongOverflowFailure(
        () -> assertEquals(0L, FixedPointMath.checkedSubtract(Long.MIN_VALUE, 1L)));
    assertLongOverflowFailure(
        () -> assertEquals(0L, FixedPointMath.checkedMultiply(Long.MAX_VALUE, 2L)));
    assertLongOverflowFailure(
        () ->
            assertEquals(0L, FixedPointMath.exactProductToLong(Quantity.MAX_UNITS, Price.MAX_RAW)));
    assertEquals(6L, FixedPointMath.checkedAdd(2L, 4L));
    assertEquals(-2L, FixedPointMath.checkedSubtract(2L, 4L));
    assertEquals(8L, FixedPointMath.checkedMultiply(2L, 4L));
  }

  @Test
  void floorUsesMathematicalFloorForPositiveAndNegativeProducts() {
    assertEquals(1L, FixedPointMath.mulDivFloor(100000L, 1000L, 100000000L));
    assertEquals(0L, FixedPointMath.mulDivFloor(1L, 50000000L, 100000000L));
    assertEquals(-1L, FixedPointMath.mulDivFloor(-1L, 50000000L, 100000000L));
    assertEquals(-2L, FixedPointMath.mulDivFloor(-3L, 1L, 2L));
    assertEquals(-2L, FixedPointMath.mulDivFloor(-4L, 1L, 2L));
  }

  @Test
  void halfAwayRoundsBothSignsAndTiesAwayFromZero() {
    assertEquals(1L, FixedPointMath.roundHalfAway(1L, 2L));
    assertEquals(-1L, FixedPointMath.roundHalfAway(-1L, 2L));
    assertEquals(2L, FixedPointMath.roundHalfAway(3L, 2L));
    assertEquals(-2L, FixedPointMath.roundHalfAway(-3L, 2L));
    assertEquals(2L, FixedPointMath.roundHalfAway(5L, 3L));
    assertEquals(-2L, FixedPointMath.roundHalfAway(-5L, 3L));
    assertEquals(1L, FixedPointMath.mulDivHalfAway(1L, 50000000L, 100000000L));
    assertEquals(-1L, FixedPointMath.mulDivHalfAway(-1L, 50000000L, 100000000L));
  }

  @Test
  void wideFastPathsMatchBoundarySemanticsWhenTheIntermediateOverflows() {
    assertEquals(Long.MAX_VALUE, FixedPointMath.mulDivFloor(Long.MAX_VALUE, 2L, 2L));
    assertEquals(-2L, FixedPointMath.mulDivFloor(Long.MIN_VALUE, 1L, Long.MAX_VALUE));
    assertEquals(-1L, FixedPointMath.mulDivHalfAway(Long.MIN_VALUE, 1L, Long.MAX_VALUE));
    assertEquals(-3074457345618258603L, FixedPointMath.roundHalfAway(Long.MIN_VALUE, 3L));
    assertEquals(1L, FixedPointMath.mulDivFloor(Long.MAX_VALUE, 1L, Long.MAX_VALUE));
    assertEquals(1L, FixedPointMath.mulDivHalfAway(Long.MAX_VALUE, 1L, Long.MAX_VALUE));
  }

  @Test
  void wideOperationsRejectZeroAndNegativeDenominatorsBeforeDivision() {
    assertDenominatorRejected(0L);
    assertDenominatorRejected(-1L);
  }

  @Test
  void wideOperationsRejectLongOverflow() {
    assertThrows(
        ArithmeticException.class,
        () -> assertEquals(0L, FixedPointMath.mulDivExact(Long.MAX_VALUE, 2L, 1L)));
    assertThrows(
        ArithmeticException.class,
        () -> assertEquals(0L, FixedPointMath.mulDivCeiling(Long.MAX_VALUE, 2L, 1L)));
    assertThrows(
        ArithmeticException.class, () -> FixedPointMath.mulDivFloor(Long.MAX_VALUE, 2L, 1L));
    assertThrows(
        ArithmeticException.class, () -> FixedPointMath.mulDivHalfAway(Long.MAX_VALUE, 2L, 1L));
    assertThrows(
        ArithmeticException.class,
        () -> assertEquals(0L, FixedPointMath.mulDivExact(Long.MIN_VALUE, 2L, 1L)));
    assertThrows(
        ArithmeticException.class,
        () -> assertEquals(0L, FixedPointMath.mulDivCeiling(Long.MIN_VALUE, 2L, 1L)));
    assertThrows(
        ArithmeticException.class, () -> FixedPointMath.mulDivFloor(Long.MIN_VALUE, 2L, 1L));
    assertThrows(
        ArithmeticException.class, () -> FixedPointMath.mulDivHalfAway(Long.MIN_VALUE, 2L, 1L));
  }

  @Test
  void exactMoneyAcceptsExactTrailingZeroesAndRejectsSubMinorUnitValues() {
    Money exact = FixedPointMath.exactMoney(new BigDecimal("1.2300"));

    assertEquals(12300L, exact.minorUnits());
    assertEquals("1.2300", exact.toString());
    ArithmeticException failure =
        assertThrows(
            ArithmeticException.class, () -> FixedPointMath.exactMoney(new BigDecimal("0.00001")));

    assertEquals("NON_EXACT_MONEY_VALUE", failure.getMessage());
    assertNotNull(failure.getCause());
  }

  @Test
  void exactMoneyRoundTripsEntireSignedLongRange() {
    Money minimum = Money.ofMinorUnits(Long.MIN_VALUE);
    Money maximum = Money.ofMinorUnits(Long.MAX_VALUE);

    assertEquals(minimum, FixedPointMath.exactMoney(minimum.toBigDecimal()));
    assertEquals(maximum, FixedPointMath.exactMoney(maximum.toBigDecimal()));
    assertEquals("-922337203685477.5808", minimum.toBigDecimal().toPlainString());
    assertEquals("922337203685477.5807", maximum.toBigDecimal().toPlainString());
  }

  @Test
  void exactMoneyRejectsValuesJustOutsideSignedLongRange() {
    BigDecimal belowMinimum = new BigDecimal("-922337203685477.5809");
    BigDecimal aboveMaximum = new BigDecimal("922337203685477.5808");

    assertThrows(ArithmeticException.class, () -> FixedPointMath.exactMoney(belowMinimum));
    assertThrows(ArithmeticException.class, () -> FixedPointMath.exactMoney(aboveMaximum));
  }

  @Test
  void denominatorFailuresUseStableArithmeticCodes() {
    ArithmeticException zero =
        assertThrows(ArithmeticException.class, () -> FixedPointMath.mulDivFloor(1L, 2L, 0L));
    ArithmeticException negative =
        assertThrows(ArithmeticException.class, () -> FixedPointMath.roundHalfAway(1L, -2L));

    assertEquals("DIVISION_BY_ZERO", zero.getMessage());
    assertEquals("DENOMINATOR_NOT_POSITIVE", negative.getMessage());
  }

  private static void assertDenominatorRejected(long denominator) {
    assertThrows(
        ArithmeticException.class,
        () -> assertEquals(0L, FixedPointMath.mulDivExact(1L, 1L, denominator)));
    assertThrows(
        ArithmeticException.class,
        () -> assertEquals(0L, FixedPointMath.mulDivCeiling(1L, 1L, denominator)));
    assertThrows(ArithmeticException.class, () -> FixedPointMath.mulDivFloor(1L, 1L, denominator));
    assertThrows(
        ArithmeticException.class, () -> FixedPointMath.mulDivHalfAway(1L, 1L, denominator));
    assertThrows(ArithmeticException.class, () -> FixedPointMath.roundHalfAway(1L, denominator));
  }

  private static void assertLongOverflowFailure(Runnable operation) {
    ArithmeticException failure = assertThrows(ArithmeticException.class, operation::run);

    assertEquals("LONG_OVERFLOW", failure.getMessage());
    assertNotNull(failure.getCause());
  }
}
