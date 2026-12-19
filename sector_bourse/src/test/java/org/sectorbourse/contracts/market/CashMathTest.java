// 用黄金向量锁定显式跨类型现金算术：价格乘数量按原始值乘单位精确计算，费率应用支持四种舍入模式。
// 保护不变量：溢出抛出 ArithmeticException、EXACT 模式对非精确结果拒绝并返回稳定会计码、零费率对所有模式精确。
// 同时通过反射断言公共 ABI 冻结：恰好两个公共方法、四种舍入模式、标量接口不含浮点或宽整数类型。
// 失败诊断方向：先核对异常消息码，再检查舍入方向在正负金额上的对称性。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;

/** 针对显式跨类型现金算术的黄金向量与公共 ABI 测试。 */
class CashMathTest {
  @Test
  void priceTimesQuantityUsesExactRawTimesUnitsContract() {
    Money notional = CashMath.priceTimesQuantity(Price.ofRaw(123456L), Quantity.ofUnits(250L));

    assertEquals(30864000L, notional.minorUnits());
    assertEquals(Money.ofMinorUnits(30864000L), notional);
  }

  @Test
  void priceTimesQuantityRejectsSignedLongOverflow() {
    assertThrows(
        ArithmeticException.class,
        () ->
            CashMath.priceTimesQuantity(
                Price.ofRaw(Price.MAX_RAW), Quantity.ofUnits(Quantity.MAX_UNITS)));
  }

  @Test
  void applyRateBpsMatchesAllFourContractGoldenVectors() {
    Money whole = Money.ofMinorUnits(100000L);
    RateBps oneTenthBasisPoint = RateBps.ofMinorUnits(1000L);
    for (CashMath.RoundingMode mode : CashMath.RoundingMode.values()) {
      assertEquals(Money.ofMinorUnits(1L), CashMath.applyRateBps(whole, oneTenthBasisPoint, mode));
    }

    Money one = Money.ofMinorUnits(1L);
    Money negativeOne = Money.ofMinorUnits(-1L);
    RateBps half = RateBps.ofMinorUnits(50000000L);
    assertThrows(
        ArithmeticException.class,
        () -> CashMath.applyRateBps(one, half, CashMath.RoundingMode.EXACT));
    assertThrows(
        ArithmeticException.class,
        () -> CashMath.applyRateBps(negativeOne, half, CashMath.RoundingMode.EXACT));
    assertEquals(Money.zero(), CashMath.applyRateBps(one, half, CashMath.RoundingMode.FLOOR));
    assertEquals(
        Money.ofMinorUnits(1L), CashMath.applyRateBps(one, half, CashMath.RoundingMode.CEILING));
    assertEquals(
        Money.ofMinorUnits(1L),
        CashMath.applyRateBps(one, half, CashMath.RoundingMode.HALF_AWAY_FROM_ZERO));
    assertEquals(
        Money.ofMinorUnits(-1L),
        CashMath.applyRateBps(negativeOne, half, CashMath.RoundingMode.FLOOR));
    assertEquals(
        Money.zero(), CashMath.applyRateBps(negativeOne, half, CashMath.RoundingMode.CEILING));
    assertEquals(
        Money.ofMinorUnits(-1L),
        CashMath.applyRateBps(negativeOne, half, CashMath.RoundingMode.HALF_AWAY_FROM_ZERO));
  }

  @Test
  void applyRateBpsHandlesNegativeRatesAndRejectsOverflowForEveryMode() {
    Money one = Money.ofMinorUnits(1L);
    RateBps negativeHalf = RateBps.ofMinorUnits(-50000000L);
    assertThrows(
        ArithmeticException.class,
        () -> CashMath.applyRateBps(one, negativeHalf, CashMath.RoundingMode.EXACT));
    assertEquals(
        Money.ofMinorUnits(-1L),
        CashMath.applyRateBps(one, negativeHalf, CashMath.RoundingMode.FLOOR));
    assertEquals(
        Money.zero(), CashMath.applyRateBps(one, negativeHalf, CashMath.RoundingMode.CEILING));
    assertEquals(
        Money.ofMinorUnits(-1L),
        CashMath.applyRateBps(one, negativeHalf, CashMath.RoundingMode.HALF_AWAY_FROM_ZERO));

    Money minimum = Money.ofMinorUnits(Long.MIN_VALUE);
    RateBps negativeOne = RateBps.ofMinorUnits(-100000000L);
    for (CashMath.RoundingMode mode : CashMath.RoundingMode.values()) {
      ArithmeticException failure =
          assertThrows(
              ArithmeticException.class, () -> CashMath.applyRateBps(minimum, negativeOne, mode));
      assertEquals("LONG_OVERFLOW", failure.getMessage());
    }
  }

  @Test
  void zeroRateIsExactForEveryRoundingMode() {
    RateBps zeroRate = RateBps.ofMinorUnits(0L);

    for (CashMath.RoundingMode mode : CashMath.RoundingMode.values()) {
      assertEquals(
          Money.zero(), CashMath.applyRateBps(Money.ofMinorUnits(Long.MIN_VALUE), zeroRate, mode));
      assertEquals(
          Money.zero(), CashMath.applyRateBps(Money.ofMinorUnits(Long.MAX_VALUE), zeroRate, mode));
    }
  }

  @Test
  void exactRateFailureUsesStableAccountingCode() {
    ArithmeticException failure =
        assertThrows(
            ArithmeticException.class,
            () ->
                CashMath.applyRateBps(
                    Money.ofMinorUnits(1L), RateBps.ofMinorUnits(1L), CashMath.RoundingMode.EXACT));

    assertEquals("NON_EXACT_CASH_RESULT", failure.getMessage());
  }

  @Test
  void cashMathExposesExactlyTwoPublicMethodsAndFourRoundingModes() {
    List<String> publicSignatures =
        Arrays.stream(CashMath.class.getDeclaredMethods())
            .filter(method -> Modifier.isPublic(method.getModifiers()))
            .sorted(Comparator.comparing(Method::getName).thenComparing(Method::toString))
            .map(CashMathTest::publicSignature)
            .collect(Collectors.toList());

    assertEquals(
        Arrays.asList(
            "org.sectorbourse.contracts.ledger.Money applyRateBps("
                + "org.sectorbourse.contracts.ledger.Money,"
                + "org.sectorbourse.contracts.market.RateBps,"
                + "org.sectorbourse.contracts.market.CashMath$RoundingMode)",
            "org.sectorbourse.contracts.ledger.Money priceTimesQuantity("
                + "org.sectorbourse.contracts.market.Price,"
                + "org.sectorbourse.contracts.market.Quantity)"),
        publicSignatures);
    assertEquals(
        Arrays.asList("EXACT", "FLOOR", "CEILING", "HALF_AWAY_FROM_ZERO"),
        Arrays.stream(CashMath.RoundingMode.values()).map(Enum::name).collect(Collectors.toList()));
  }

  @Test
  void publicScalarAbiContainsNoFloatingPointOrWideIntegerTypes() {
    List<String> publicSignatures =
        Arrays.stream(FixedPointMath.class.getDeclaredMethods())
            .filter(method -> Modifier.isPublic(method.getModifiers()))
            .map(CashMathTest::publicSignature)
            .collect(Collectors.toList());

    // 公共标量 ABI 新增了 mulDivCeiling，使纯风险模块可以复用相同的
    // 保守舍入实现，而不是重复 BigInteger 算术。
    assertEquals(9, publicSignatures.size());
    publicSignatures.forEach(
        signature -> {
          assertFalse(signature.contains("double"));
          assertFalse(signature.contains("float"));
          assertFalse(signature.contains("BigInteger"));
        });
  }

  private static String publicSignature(Method method) {
    return method.getReturnType().getName()
        + " "
        + method.getName()
        + Arrays.stream(method.getParameterTypes())
            .map(Class::getName)
            .collect(Collectors.joining(",", "(", ")"));
  }
}
