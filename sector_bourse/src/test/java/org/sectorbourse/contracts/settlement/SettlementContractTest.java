// 保护终止定价契约：股票默认策略固定十个认证收盘日、快照与延期收集上限，策略哈希可重算。
// 验证延期与认证记录版本哈希互异且各自可重算，认证记录必须携带中位价与替代关系。
// 验证费用策略与结算命令拒绝非法证据：负金额与负数量必须失败关闭。
// 失败诊断方向：哈希不一致查重算函数，误接受查构造期校验。

package org.sectorbourse.contracts.settlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对仅追加终止定价与计划证据的契约测试。 */
class SettlementContractTest {
  @Test
  void stockPolicyDefaultsToTenCertifiedClosesAndStableHash() {
    TerminationReferencePricePolicyV1 policy =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));
    TerminationReferencePricePolicyV1 same =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));

    assertEquals(10, policy.targetWindowDays());
    assertEquals(10, policy.minimumCertifiedDays());
    assertEquals(3, policy.maxLatestSnapshotAgeDays());
    assertEquals(10, policy.maxDeferredCollectionDays());
    assertEquals(policy.policyHash(), same.policyHash());
    assertEquals(policy.policyHash(), SettlementHashV1.recomputeTerminationPricePolicyHash(policy));
  }

  @Test
  void deferredAndCertifiedRecordVersionsHaveDistinctImmutableHashes() {
    TerminationReferencePricePolicyV1 policy =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));
    java.util.List<TerminationPriceSampleV1> samples =
        new java.util.ArrayList<TerminationPriceSampleV1>();
    for (long day = 1L; day <= 10L; day++) {
      samples.add(
          new TerminationPriceSampleV1(
              "close-" + day,
              day,
              Price.ofRaw(1000000L),
              Price.ofRaw(1000000L),
              RatePpm.ofUnitInterval(100000L),
              sha('a'),
              TerminationPriceSampleStatusV1.CERTIFIED));
    }
    String windowHash = SettlementHashV1.recomputeSampleWindowHash(samples, 10L, policy);
    TerminationPriceRecordV1 deferred =
        record(
            1,
            "record-1",
            null,
            samples,
            windowHash,
            null,
            null,
            TerminationPriceStatusV1.DEFERRED,
            TerminationPriceReasonCodeV1.SAMPLE_INSUFFICIENT,
            -1L);
    TerminationPriceRecordV1 certified =
        record(
            2,
            "record-2",
            "record-1",
            samples,
            windowHash,
            Price.ofRaw(1000000L),
            TerminationReferenceBasisV1.OBSERVED_WINDOW,
            TerminationPriceStatusV1.CERTIFIED,
            TerminationPriceReasonCodeV1.CERTIFIED,
            10L);

    assertTrue(!deferred.certifiedMedian().isPresent());
    assertTrue(certified.certifiedMedian().isPresent());
    assertEquals("record-1", certified.supersedesRecordId().get());
    assertNotEquals(deferred.recordHash(), certified.recordHash());
    assertEquals(deferred.recordHash(), SettlementHashV1.recomputePriceRecordHash(deferred));
    assertEquals(certified.recordHash(), SettlementHashV1.recomputePriceRecordHash(certified));
  }

  @Test
  void feePolicyAndSettlementCommandRejectInvalidSettlementEvidence() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationFeePolicyV1(
                "fee",
                1,
                RatePpm.ofUnitInterval(1L),
                Money.ofCredits(-1L),
                RateBps.ofMinorUnits(0L)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TerminationSettlementCommandV1(
                "key",
                "account",
                "company",
                "equity:a",
                "plan",
                "quote",
                sha('c'),
                sha('a'),
                sha('b'),
                org.sectorbourse.contracts.persistence.GenerationId.of(1L),
                -1L,
                1L));
  }

  private static TerminationPriceRecordV1 record(
      int version,
      String recordId,
      String supersedes,
      java.util.List<TerminationPriceSampleV1> samples,
      String sampleWindowHash,
      Price median,
      TerminationReferenceBasisV1 basis,
      TerminationPriceStatusV1 status,
      TerminationPriceReasonCodeV1 reason,
      long certifiedTick) {
    return new TerminationPriceRecordV1(
        "series",
        version,
        recordId,
        "series|v" + version,
        "equity:a",
        "event-a",
        TerminationKindV1.STOCK_DELIST,
        TerminationValueKindV1.OFFICIAL_CLOSE,
        10L,
        10L,
        10,
        10,
        3,
        10,
        Price.ofRaw(1L),
        "policy",
        1,
        sha('b'),
        "official-close-median-v1",
        TerminationMedianRuleV1.AVERAGE_CENTER,
        samples,
        sampleWindowHash,
        median,
        basis,
        1L,
        status,
        reason,
        supersedes,
        1L,
        certifiedTick);
  }

  private static String sha(char value) {
    StringBuilder builder = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      builder.append(value);
    }
    return builder.toString();
  }
}
