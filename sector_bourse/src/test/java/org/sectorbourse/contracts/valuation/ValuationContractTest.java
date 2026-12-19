// 验证公允价值区间必须满足下界不大于中值且中值不大于上界的有序正价约束。
// 保护相对估值输入的哈希稳定性：缺失样本保持为空，任一字段变化必须改变哈希。
// 锁定默认估值策略的确定性、可组合性与权重总和恰为一百万百万分之一的单位不变量。
// 拒绝非单位区间、越界权重与负置信惩罚的非法策略构造，失败时以非法参数异常暴露。

package org.sectorbourse.contracts.valuation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对估值值契约的验证与哈希测试。 */
class ValuationContractTest {
  @Test
  void fairValueRangeRequiresOrderedPositivePrices() {
    FairValueRangeV1 range =
        new FairValueRangeV1(Price.ofRaw(100L), Price.ofRaw(200L), Price.ofRaw(300L));

    assertTrue(range.contains(Price.ofRaw(200L)));
    assertFalse(range.contains(Price.ofRaw(99L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new FairValueRangeV1(Price.ofRaw(300L), Price.ofRaw(200L), Price.ofRaw(100L)));
  }

  @Test
  void relativeEvidencePreservesMissingSamplesAndHashesStableFields() {
    RelativeValuationInputV1 first =
        new RelativeValuationInputV1(
            Optional.of(RatePpm.ofPpm(18_000_000L)), 8, Optional.<RatePpm>empty(), 0);
    RelativeValuationInputV1 same =
        new RelativeValuationInputV1(
            Optional.of(RatePpm.ofPpm(18_000_000L)), 8, Optional.<RatePpm>empty(), 0);
    RelativeValuationInputV1 changed =
        new RelativeValuationInputV1(
            Optional.of(RatePpm.ofPpm(19_000_000L)), 8, Optional.<RatePpm>empty(), 0);

    assertEquals(first, same);
    assertEquals(first.relativeInputHash(), same.relativeInputHash());
    assertNotEquals(first.relativeInputHash(), changed.relativeInputHash());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RelativeValuationInputV1(
                Optional.of(RatePpm.ofPpm(18_000_000L)), 0, Optional.<RatePpm>empty(), 0));
  }

  @Test
  void defaultPolicyIsDeterministicComposableAndWithinUnitWeights() {
    EquityValuationPolicyV1 first = EquityValuationPolicyV1.defaultPolicy();
    EquityValuationPolicyV1 second = EquityValuationPolicyV1.defaultPolicy();

    assertEquals(first, second);
    assertEquals(first.policyHash(), second.policyHash());
    assertEquals(1_000_000, first.totalConfiguredWeightPpm());
    assertTrue(first.earnings().isPresent());
    assertTrue(first.revenue().isPresent());
    assertTrue(first.bookValue().isPresent());
    assertEquals(18_000_000L, first.earnings().get().baseMultiple().ppm());
  }

  @Test
  void policyRejectsNonUnitRangesWeightsAndConfidencePenalties() {
    RatePpm earningsBase = RatePpm.ofPpm(18_000_000L);
    RatePpm minimum = RatePpm.ofPpm(8_000_000L);
    RatePpm maximum = RatePpm.ofPpm(40_000_000L);
    RatePpm unit = RatePpm.ofUnitInterval(1_000_000L);
    RatePpm outOfUnit = RatePpm.ofPpm(1_000_001L);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new EquityValuationPolicyV1.EarningsPolicy(
                earningsBase, minimum, maximum, outOfUnit, unit, 12));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EquityValuationPolicyV1.RevenuePolicy(earningsBase, outOfUnit, unit));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EquityValuationPolicyV1.BookValuePolicy(earningsBase, outOfUnit, unit));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EquityValuationPolicyV1.RelativePolicy(RatePpm.ofPpm(-1L), unit, 5, 10));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new EquityValuationPolicyV1.ConfidencePolicy(
                RatePpm.ofUnitInterval(900_000L),
                RatePpm.ofPpm(-1L),
                RatePpm.ofUnitInterval(150_000L),
                RatePpm.ofUnitInterval(50_000L),
                RatePpm.ofUnitInterval(250_000L),
                RatePpm.ofUnitInterval(700_000L),
                RatePpm.ofUnitInterval(400_000L)));
  }
}
