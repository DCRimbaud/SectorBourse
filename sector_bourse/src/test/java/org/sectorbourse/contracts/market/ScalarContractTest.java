// 验证市场标量契约的取值边界、工厂拒绝语义与定点常量。
// 保护的不变量：Price 仅接受正原始值且不超过上限，Quantity 接受零到上限，RateBps 与 RatePpm 保持有符号与单位区间边界。
// 同时锁定值相等、哈希一致与原始值排序语义，跨类型不得相等。
// 失败诊断方向：若工厂未拒绝越界或 Long 极值，优先检查工厂边界常量与比较实现。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 针对不可变市场标量契约的边界与值语义测试。 */
class ScalarContractTest {
  @Test
  void priceAcceptsOnlyPositiveRawValuesThroughMaximum() {
    Price maximum = Price.ofRaw(Price.MAX_RAW);

    assertEquals(Price.MAX_RAW, maximum.raw());
    assertEquals(Price.ofRaw(1L), Price.ofRaw(1L));
    assertEquals("10000", Price.ofRaw(Price.SCALE).toString());
    assertThrows(IllegalArgumentException.class, () -> Price.ofRaw(0L));
    assertThrows(IllegalArgumentException.class, () -> Price.ofRaw(-1L));
    assertThrows(IllegalArgumentException.class, () -> Price.ofRaw(Price.MAX_RAW + 1L));
  }

  @Test
  void priceComparableUsesRawOrdering() {
    Price low = Price.ofRaw(1L);
    Price high = Price.ofRaw(2L);

    assertTrue(low.compareTo(high) < 0);
    assertTrue(high.compareTo(low) > 0);
    assertEquals(0, low.compareTo(Price.ofRaw(1L)));
  }

  @Test
  void quantityAcceptsZeroThroughMaximumOnly() {
    Quantity zero = Quantity.ofUnits(0L);
    Quantity maximum = Quantity.ofUnits(Quantity.MAX_UNITS);

    assertEquals(0L, zero.units());
    assertEquals(Quantity.MAX_UNITS, maximum.units());
    assertEquals(Quantity.ofUnits(7L), Quantity.ofUnits(7L));
    assertEquals("7", Quantity.ofUnits(7L).toString());
    assertThrows(IllegalArgumentException.class, () -> Quantity.ofUnits(-1L));
    assertThrows(IllegalArgumentException.class, () -> Quantity.ofUnits(Quantity.MAX_UNITS + 1L));
  }

  @Test
  void quantityComparableUsesWholeUnitOrdering() {
    Quantity low = Quantity.ofUnits(1L);
    Quantity high = Quantity.ofUnits(2L);

    assertTrue(low.compareTo(high) < 0);
    assertTrue(high.compareTo(low) > 0);
    assertEquals(0, low.compareTo(Quantity.ofUnits(1L)));
  }

  @Test
  void rateBpsPreservesHalfBasisPointAndSignedBounds() {
    RateBps minimum = RateBps.ofMinorUnits(RateBps.MIN_MINOR_UNITS);
    RateBps maximum = RateBps.ofMinorUnits(RateBps.MAX_MINOR_UNITS);

    assertEquals(10000L, RateBps.ofMinorUnits(10000L).minorUnits());
    assertEquals(5000L, RateBps.ofMinorUnits(5000L).minorUnits());
    assertEquals(RateBps.MIN_MINOR_UNITS, minimum.minorUnits());
    assertEquals(RateBps.MAX_MINOR_UNITS, maximum.minorUnits());
    assertEquals(0L, RateBps.ofMinorUnits(0L).minorUnits());
    assertThrows(
        IllegalArgumentException.class, () -> RateBps.ofMinorUnits(RateBps.MIN_MINOR_UNITS - 1L));
    assertThrows(
        IllegalArgumentException.class, () -> RateBps.ofMinorUnits(RateBps.MAX_MINOR_UNITS + 1L));
  }

  @Test
  void rateConstantsMatchFixedPointContract() {
    assertEquals(10000L, RateBps.RAW_PER_BPS);
    assertEquals(100000000L, RateBps.RATIO_DENOMINATOR);
    assertEquals(1000000L, RatePpm.RATIO_DENOMINATOR);
  }

  @Test
  void rateBpsUsesCanonicalValueEqualityAndOrdering() {
    RateBps negative = RateBps.ofMinorUnits(-1L);
    RateBps zero = RateBps.ofMinorUnits(0L);
    RateBps positive = RateBps.ofMinorUnits(1L);

    assertEquals(negative, RateBps.ofMinorUnits(-1L));
    assertEquals(negative.hashCode(), RateBps.ofMinorUnits(-1L).hashCode());
    assertFalse(negative.equals(zero));
    assertTrue(negative.compareTo(zero) < 0);
    assertEquals(0, zero.compareTo(RateBps.ofMinorUnits(0L)));
    assertTrue(positive.compareTo(zero) > 0);
  }

  @Test
  void ratePpmSupportsGeneralRangeAndRestrictedUnitInterval() {
    RatePpm minimum = RatePpm.ofPpm(RatePpm.MIN_PPM);
    RatePpm maximum = RatePpm.ofPpm(RatePpm.MAX_PPM);
    RatePpm unitMinimum = RatePpm.ofUnitInterval(0L);
    RatePpm unitMaximum = RatePpm.ofUnitInterval(RatePpm.UNIT_INTERVAL_MAX_PPM);

    assertEquals(RatePpm.MIN_PPM, minimum.ppm());
    assertEquals(RatePpm.MAX_PPM, maximum.ppm());
    assertEquals(0L, unitMinimum.ppm());
    assertEquals(RatePpm.UNIT_INTERVAL_MAX_PPM, unitMaximum.ppm());
    assertEquals(RatePpm.ofPpm(500000L), RatePpm.ofUnitInterval(500000L));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofPpm(RatePpm.MIN_PPM - 1L));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofPpm(RatePpm.MAX_PPM + 1L));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofUnitInterval(-1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> RatePpm.ofUnitInterval(RatePpm.UNIT_INTERVAL_MAX_PPM + 1L));
  }

  @Test
  void ratePpmUsesCanonicalValueOrdering() {
    RatePpm negative = RatePpm.ofPpm(-1L);
    RatePpm zero = RatePpm.ofPpm(0L);
    RatePpm positive = RatePpm.ofPpm(1L);

    assertTrue(negative.compareTo(zero) < 0);
    assertEquals(0, zero.compareTo(RatePpm.ofPpm(0L)));
    assertTrue(positive.compareTo(zero) > 0);
  }

  @Test
  void scalarFactoriesRejectFullSignedLongExtremes() {
    assertThrows(IllegalArgumentException.class, () -> Price.ofRaw(Long.MIN_VALUE));
    assertThrows(IllegalArgumentException.class, () -> Price.ofRaw(Long.MAX_VALUE));
    assertThrows(IllegalArgumentException.class, () -> Quantity.ofUnits(Long.MIN_VALUE));
    assertThrows(IllegalArgumentException.class, () -> Quantity.ofUnits(Long.MAX_VALUE));
    assertThrows(IllegalArgumentException.class, () -> RateBps.ofMinorUnits(Long.MIN_VALUE));
    assertThrows(IllegalArgumentException.class, () -> RateBps.ofMinorUnits(Long.MAX_VALUE));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofPpm(Long.MIN_VALUE));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofPpm(Long.MAX_VALUE));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofUnitInterval(Long.MIN_VALUE));
    assertThrows(IllegalArgumentException.class, () -> RatePpm.ofUnitInterval(Long.MAX_VALUE));
  }

  @Test
  void scalarTypesHaveNoObjectIdentitySemantics() {
    assertEquals(Price.ofRaw(9L).hashCode(), Price.ofRaw(9L).hashCode());
    assertEquals(Quantity.ofUnits(9L).hashCode(), Quantity.ofUnits(9L).hashCode());
    assertEquals(RateBps.ofMinorUnits(9L).hashCode(), RateBps.ofMinorUnits(9L).hashCode());
    assertEquals(RatePpm.ofPpm(9L).hashCode(), RatePpm.ofPpm(9L).hashCode());
    assertFalse(Price.ofRaw(9L).equals(Quantity.ofUnits(9L)));
    assertFalse(RateBps.ofMinorUnits(9L).equals(RatePpm.ofPpm(9L)));
  }
}
