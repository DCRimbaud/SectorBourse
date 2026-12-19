// 验证借券合同快照编解码器的 canonical 哈希和字段闭包。

package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class StockBorrowContractSnapshotCodecTest {
  private static final String FIXTURE =
      "{\"schemaVersion\":1,\"contract\":{\"schemaVersion\":1,\"borrowId\":\"borrow-a\","
          + "\"accountId\":\"acct-a\",\"instrumentId\":\"equity:aaa\",\"lenderPoolId\":\"pool-a\","
          + "\"originalQuantityUnits\":10,\"remainingQuantityUnits\":10,\"dailyFeeRateBps\":50,"
          + "\"openedTick\":3,\"recallEligibleTick\":5,\"recallTick\":null,"
          + "\"buyInDeadlineTick\":null,\"buyInTick\":null,\"buyInEvidenceHash\":null,"
          + "\"status\":\"ACTIVE\",\"closedTick\":null,\"accruals\":[],"
          + "\"totalAccruedFeeMinorUnits\":0,\"lastAccrualDay\":null,\"lastCloseTick\":null,"
          + "\"closeRecords\":[]},\"stateHash\":"
          + "\"ea20c6cf027618c9656573f69da0e03efd74f50ee168d44ac34410024e3fe6ee\"}";

  @Test
  void validatesRustFixtureAndRejectsTampering() {
    StockBorrowContractSnapshotCodec.ValidatedSnapshotV1 snapshot =
        StockBorrowContractSnapshotCodec.validate(FIXTURE);
    assertEquals("borrow-a", snapshot.borrowId());
    assertEquals("acct-a", snapshot.accountId());
    assertEquals("equity:aaa", snapshot.instrumentId());
    assertEquals("pool-a", snapshot.lenderPoolId());

    String tamperedHash =
        FIXTURE.replace(
            "ea20c6cf027618c9656573f69da0e03efd74f50ee168d44ac34410024e3fe6ee",
            "0a20c6cf027618c9656573f69da0e03efd74f50ee168d44ac34410024e3fe6ee");
    assertThrows(
        IllegalArgumentException.class,
        () -> StockBorrowContractSnapshotCodec.validate(tamperedHash));

    String unknown = FIXTURE.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"unknown\":0");
    assertThrows(
        IllegalArgumentException.class, () -> StockBorrowContractSnapshotCodec.validate(unknown));
  }
}
