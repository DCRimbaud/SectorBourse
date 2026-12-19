// 验证借券池快照编解码器的 canonical 哈希、合同归属和数量闭包。
// 最近修改：2026-12-19 15:26:51 +08:00。

package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.junit.jupiter.api.Test;

class StockBorrowPoolSnapshotCodecTest {
  private static final String FIXTURE =
      "{\"schemaVersion\":1,\"pool\":{\"schemaVersion\":1,\"poolId\":\"pool-a\","
          + "\"instrumentId\":\"equity:aaa\",\"dailyFeeRateBps\":50,\"totalSupplyUnits\":100,"
          + "\"unencumberedQuantityUnits\":100,\"reservedQuantityUnits\":0,"
          + "\"borrowedQuantityUnits\":0,\"reservations\":[],\"releasedRequests\":[],"
          + "\"committedRequests\":[],\"releaseRecords\":[],\"contractSnapshots\":[]},"
          + "\"stateHash\":\"1ed451b078f0b1bd02e9164c9ebb28458df0a1b485486bf200b99db461e55cd1\"}";
  private static final String NON_EMPTY_CONTRACT =
      "{\"schemaVersion\":1,\"contract\":{\"schemaVersion\":1,\"borrowId\":\"borrow-a\","
          + "\"accountId\":\"acct-a\",\"instrumentId\":\"equity:aaa\",\"lenderPoolId\":\"pool-a\","
          + "\"originalQuantityUnits\":10,\"remainingQuantityUnits\":10,\"dailyFeeRateBps\":50,"
          + "\"openedTick\":1,\"recallEligibleTick\":3,\"recallTick\":null,"
          + "\"buyInDeadlineTick\":null,\"buyInTick\":null,\"buyInEvidenceHash\":null,"
          + "\"status\":\"ACTIVE\",\"closedTick\":null,\"accruals\":[],"
          + "\"totalAccruedFeeMinorUnits\":0,\"lastAccrualDay\":null,\"lastCloseTick\":null,"
          + "\"closeRecords\":[]},\"stateHash\":"
          + "\"1f428a8249c89723c276b7d587e9eea83453781a5a9c5e010b831fd592af75c8\"}";
  private static final String NON_EMPTY_FIXTURE =
      "{\"schemaVersion\":1,\"pool\":{\"schemaVersion\":1,\"poolId\":\"pool-a\","
          + "\"instrumentId\":\"equity:aaa\",\"dailyFeeRateBps\":50,\"totalSupplyUnits\":100,"
          + "\"unencumberedQuantityUnits\":90,\"reservedQuantityUnits\":0,"
          + "\"borrowedQuantityUnits\":10,\"reservations\":[],\"releasedRequests\":[],"
          + "\"committedRequests\":[{\"requestId\":\"request-a\",\"borrowId\":\"borrow-a\","
          + "\"quantityUnits\":10,\"accountId\":\"acct-a\",\"openedTick\":1,"
          + "\"recallEligibleTick\":3}],\"releaseRecords\":[],\"contractSnapshots\":[\""
          + NON_EMPTY_CONTRACT.replace("\"", "\\\"")
          + "\"]},\"stateHash\":"
          + "\"df9edd6a1917da2dc7e510f2e34598f3260695dda4850d0cf3717fe8f176a48b\"}";

  @Test
  void validatesRustFixtureAndRejectsTampering() {
    StockBorrowPoolSnapshotCodec.ValidatedSnapshotV1 snapshot =
        StockBorrowPoolSnapshotCodec.validate(FIXTURE);
    assertEquals("pool-a", snapshot.poolId());
    assertEquals("equity:aaa", snapshot.instrumentId());
    assertEquals(
        "1ed451b078f0b1bd02e9164c9ebb28458df0a1b485486bf200b99db461e55cd1", snapshot.stateHash());

    String tamperedHash =
        FIXTURE.replace(
            "1ed451b078f0b1bd02e9164c9ebb28458df0a1b485486bf200b99db461e55cd1",
            "0ed451b078f0b1bd02e9164c9ebb28458df0a1b485486bf200b99db461e55cd1");
    assertThrows(
        IllegalArgumentException.class, () -> StockBorrowPoolSnapshotCodec.validate(tamperedHash));

    String unknown = FIXTURE.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"unknown\":0");
    assertThrows(
        IllegalArgumentException.class, () -> StockBorrowPoolSnapshotCodec.validate(unknown));
  }

  @Test
  void validatesNonEmptyRustFixtureWithCommittedContractClosure() {
    StockBorrowPoolSnapshotCodec.ValidatedSnapshotV1 snapshot =
        StockBorrowPoolSnapshotCodec.validate(NON_EMPTY_FIXTURE);
    assertEquals("pool-a", snapshot.poolId());
    assertEquals("equity:aaa", snapshot.instrumentId());
    assertTrue(snapshot.contractAccountIds().contains("acct-a"));
    assertEquals(
        "df9edd6a1917da2dc7e510f2e34598f3260695dda4850d0cf3717fe8f176a48b", snapshot.stateHash());
    StockBorrowPoolSnapshotCodec.ValidatedSnapshotV1 embedded =
        StockBorrowPoolSnapshotCodec.validateObject(StrictJson.parseObject(NON_EMPTY_FIXTURE));
    assertEquals(snapshot.stateHash(), embedded.stateHash());
  }

  @Test
  void rejectsTamperedContractHashInsideNonEmptyPool() {
    String tampered =
        NON_EMPTY_FIXTURE.replace(
            "1f428a8249c89723c276b7d587e9eea83453781a5a9c5e010b831fd592af75c8",
            "0f428a8249c89723c276b7d587e9eea83453781a5a9c5e010b831fd592af75c8");
    assertThrows(
        IllegalArgumentException.class, () -> StockBorrowPoolSnapshotCodec.validate(tampered));
  }

  @Test
  void rejectsCommittedRequestQuantityAndAccountMismatch() {
    String quantityMismatch =
        rehashPool(
            NON_EMPTY_FIXTURE.replace(
                "\"requestId\":\"request-a\",\"borrowId\":\"borrow-a\","
                    + "\"quantityUnits\":10,\"accountId\":\"acct-a\"",
                "\"requestId\":\"request-a\",\"borrowId\":\"borrow-a\","
                    + "\"quantityUnits\":9,\"accountId\":\"acct-a\""));
    assertThrows(
        IllegalArgumentException.class,
        () -> StockBorrowPoolSnapshotCodec.validate(quantityMismatch));

    String accountMismatch =
        rehashPool(
            NON_EMPTY_FIXTURE.replace(
                "\"quantityUnits\":10,\"accountId\":\"acct-a\",\"openedTick\":1",
                "\"quantityUnits\":10,\"accountId\":\"acct-b\",\"openedTick\":1"));
    assertThrows(
        IllegalArgumentException.class,
        () -> StockBorrowPoolSnapshotCodec.validate(accountMismatch));
  }

  @Test
  void rejectsBorrowedQuantityThatDoesNotMatchContractRemainingQuantity() {
    String mismatch =
        rehashPool(
            NON_EMPTY_FIXTURE
                .replace("\"unencumberedQuantityUnits\":90", "\"unencumberedQuantityUnits\":91")
                .replace("\"borrowedQuantityUnits\":10", "\"borrowedQuantityUnits\":9"));
    assertThrows(
        IllegalArgumentException.class, () -> StockBorrowPoolSnapshotCodec.validate(mismatch));
  }

  private static String rehashPool(String source) {
    int poolStart = source.indexOf("\"pool\":") + "\"pool\":".length();
    int poolEnd = source.lastIndexOf(",\"stateHash\":");
    String poolJson = source.substring(poolStart, poolEnd);
    String stateHash = hashTextDomain("SXB_STOCK_BORROW_POOL_SNAPSHOT_V1", "pool", poolJson);
    return source.substring(0, poolEnd) + ",\"stateHash\":\"" + stateHash + "\"}";
  }

  private static String hashTextDomain(String domain, String tag, String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      updateText(digest, domain);
      updateText(digest, tag);
      updateText(digest, value);
      byte[] bytes = digest.digest();
      StringBuilder output = new StringBuilder(64);
      for (byte valueByte : bytes) {
        output.append(Character.forDigit((valueByte >> 4) & 0xf, 16));
        output.append(Character.forDigit(valueByte & 0xf, 16));
      }
      return output.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new AssertionError(exception);
    }
  }

  private static void updateText(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
