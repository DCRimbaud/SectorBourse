/*
 * 测试职责：把 10,000 笔 ACCOUNTS 紧凑容量和编解码数量级纳入自动回归。
 * 失败不变量：v3 必须显著小于展开文本，并保持在宽松时间上限内，防止恢复路径数量级退化。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SaveCapacityRegressionTest {
  @Test
  void tenThousandLedgerEntriesRemainCompactAndDecodable() {
    SaveCapacityAccountsFixture.Result result = SaveCapacityAccountsFixture.measure(10_000);

    assertTrue(result.compactJavaChars() < 500_000);
    assertTrue(result.compactJavaChars() * 20L < result.expandedJavaChars());
    assertTrue(result.encodeNanos() < 5_000_000_000L);
    assertTrue(result.decodeNanos() < 5_000_000_000L);
  }

  @Test
  void realCommittedFillHistoryRoundTripsAndCompactsBothParts() {
    SaveCapacityFillHistoryFixture.Result result = SaveCapacityFillHistoryFixture.measure(10);

    assertEquals(10, result.fillCount());
    assertTrue(result.marketCompactJavaChars() < result.marketExpandedJavaChars());
    assertTrue(result.accountsCompactJavaChars() < result.accountsExpandedJavaChars());
    assertTrue(result.partsTotalJavaChars() < 4_000_000L);
    assertTrue(result.encodeNanos() < 10_000_000_000L);
    assertTrue(result.decodeNanos() < 10_000_000_000L);
  }

  @Test
  void productionSealedV5RoundTripsHundredFillsAndBoundedWindowShrinksCarrier() {
    SaveCapacityFillHistoryFixture.SealedResult production =
        SaveCapacityFillHistoryFixture.measureSealed(100, Integer.MAX_VALUE);
    SaveCapacityFillHistoryFixture.SealedResult bounded =
        SaveCapacityFillHistoryFixture.measureSealed(
            100,
            org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator
                .PRODUCTION_RETAINED_STATES_PER_LANE);

    assertEquals(100, production.fillCount());
    assertEquals(0, production.archivedRecords());
    assertEquals(100, production.retainedRecords());
    assertEquals(201, production.displayHistorySamples());
    assertTrue(production.partsTotalJavaChars() < 4_000_000L);
    assertTrue(production.encodeNanos() < 10_000_000_000L);
    assertTrue(production.decodeNanos() < 10_000_000_000L);

    assertEquals(16, bounded.retainedHistoryStates());
    assertTrue(bounded.retainedRecords() < 100);
    assertTrue(bounded.archivedRecords() > 0);
    assertEquals(100, bounded.retainedRecords() + bounded.archivedRecords());
    assertEquals(201, bounded.displayHistorySamples());
    assertTrue(bounded.marketJavaChars() < production.marketJavaChars());
    assertTrue(bounded.partsTotalJavaChars() < production.partsTotalJavaChars());
    assertTrue(bounded.encodeNanos() < 10_000_000_000L);
    assertTrue(bounded.decodeNanos() < 10_000_000_000L);
  }
}
