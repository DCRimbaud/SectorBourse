/*
 * 测试职责：验证已提交 fill 封条归档的排序、索引、合并冲突、严格 canonical 往返与篡改拒绝。
 * 边界：只构造进程内真实 committed fill，不触发裁剪、读档或正式存档读写。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.RuntimeFillHistoryArchiveV1;
import org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** fill 历史封条归档及严格 canonical codec 回归。 */
class RuntimeFillHistoryArchiveCodecV1Test {
  @Test
  void archiveSortsIndexesMergesAndRoundTripsCanonicalJson() {
    ArchiveFixture fixture = archiveFixture();
    RuntimeFillHistoryArchiveV1 reversed =
        RuntimeFillHistoryArchiveV1.fromRecords(Arrays.asList(fixture.second, fixture.first));
    RuntimeFillHistoryArchiveV1 forward =
        RuntimeFillHistoryArchiveV1.fromRecords(Arrays.asList(fixture.first, fixture.second));

    assertEquals(2, reversed.size());
    assertFalse(reversed.isEmpty());
    assertEquals(forward, reversed);
    assertEquals(forward.stateHash(), reversed.stateHash());
    assertEquals(forward.seals(), reversed.seals());
    assertTrue(
        forward.findByJournalKey(fixture.first.journalEntry().journalIdempotencyKey()).isPresent());
    assertTrue(forward.findByFillId(fixture.first.fillId()).isPresent());
    assertTrue(
        forward
            .findByLedgerTransactionId(fixture.first.ledgerTransaction().transactionId())
            .isPresent());
    assertFalse(forward.findByFillId("missing-fill").isPresent());
    RuntimeFillRecordSealV1 firstSeal =
        forward.findByFillId(fixture.first.fillId()).orElseThrow(AssertionError::new);
    assertTrue(forward.containsMarketStateDigest(firstSeal.beforeMarketStateDigest()));
    assertTrue(forward.containsMarketStateDigest(firstSeal.afterMarketStateDigest()));
    assertTrue(forward.matches(fixture.first));
    assertTrue(forward.matches(fixture.second));
    assertFalse(forward.matches(null));
    assertEquals(forward, forward.merge(RuntimeFillHistoryArchiveV1.empty()));
    assertEquals(forward, RuntimeFillHistoryArchiveV1.empty().merge(forward));

    String encoded = RuntimeFillHistoryArchiveCodecV1.encode(forward);
    RuntimeFillHistoryArchiveV1 decoded = RuntimeFillHistoryArchiveCodecV1.decode(encoded);
    assertEquals(forward, decoded);
    assertEquals(encoded, RuntimeFillHistoryArchiveCodecV1.encode(decoded));
    assertTrue(decoded.matches(fixture.first));
    assertTrue(decoded.matches(fixture.second));

    String emptyEncoded =
        RuntimeFillHistoryArchiveCodecV1.encode(RuntimeFillHistoryArchiveV1.empty());
    assertEquals(
        RuntimeFillHistoryArchiveV1.empty(), RuntimeFillHistoryArchiveCodecV1.decode(emptyEncoded));

    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillHistoryArchiveV1.of(Arrays.asList(firstSeal, firstSeal)));
    RuntimeFillRecordSealV1 conflicting =
        RuntimeFillRecordSealV1.restore(
            firstSeal.schemaVersion(),
            firstSeal.fillId(),
            firstSeal.accountId(),
            firstSeal.generationId(),
            firstSeal.journalIdempotencyKey(),
            firstSeal.ledgerTransactionId(),
            firstSeal.ledgerStagingTokenId(),
            firstSeal.instrumentId(),
            firstSeal.dayId(),
            firstSeal.tick(),
            firstSeal.impactTransitionPolicyHash(),
            repeat('0'),
            firstSeal.beforeMarketStateDigest(),
            firstSeal.afterMarketStateDigest());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            forward.merge(RuntimeFillHistoryArchiveV1.of(Collections.singletonList(conflicting))));
  }

  @Test
  void codecRejectsNoncanonicalSchemaVersionHashAndDigestTampering() {
    ArchiveFixture fixture = archiveFixture();
    RuntimeFillHistoryArchiveV1 archive =
        RuntimeFillHistoryArchiveV1.fromRecords(Arrays.asList(fixture.first, fixture.second));
    String encoded = RuntimeFillHistoryArchiveCodecV1.encode(archive);

    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillHistoryArchiveCodecV1.decode(" " + encoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillHistoryArchiveCodecV1.decode(
                encoded.replace(
                    "{\"schema_version\":1", "{\"schema_version\":1,\"unknown\":null")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillHistoryArchiveCodecV1.decode(
                encoded.replace(
                    "\"canonical_encoding_version\":1", "\"canonical_encoding_version\":2")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillHistoryArchiveCodecV1.decode(
                encoded.replace("\"state_hash\":\"", "\"state_hash\":\"0")));
    String recordDigestPrefix = "\"record_digest\":\"";
    int digestStart = encoded.indexOf(recordDigestPrefix) + recordDigestPrefix.length();
    char original = encoded.charAt(digestStart);
    char replacement = original == '0' ? '1' : '0';
    String tamperedDigest =
        encoded.substring(0, digestStart) + replacement + encoded.substring(digestStart + 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillHistoryArchiveCodecV1.decode(tamperedDigest));
    String reordered = swapFirstTwoSeals(encoded);
    assertFalse(reordered.equals(encoded));
    assertThrows(
        IllegalArgumentException.class, () -> RuntimeFillHistoryArchiveCodecV1.decode(reordered));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillHistoryArchiveCodecV1.decode(
                encoded.replace(
                    "\"schema_version\":1,\"fill_id\"", "\"schema_version\":2,\"fill_id\"")));
  }

  @Test
  void sealRestoreRejectsVersionNegativeTimeAndNonLowercaseDigest() {
    RuntimeFillRecordSealV1 seal = RuntimeFillRecordSealV1.from(archiveFixture().first);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillRecordSealV1.restore(
                2,
                seal.fillId(),
                seal.accountId(),
                seal.generationId(),
                seal.journalIdempotencyKey(),
                seal.ledgerTransactionId(),
                seal.ledgerStagingTokenId(),
                seal.instrumentId(),
                seal.dayId(),
                seal.tick(),
                seal.impactTransitionPolicyHash(),
                seal.recordDigest(),
                seal.beforeMarketStateDigest(),
                seal.afterMarketStateDigest()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillRecordSealV1.restore(
                seal.schemaVersion(),
                seal.fillId(),
                seal.accountId(),
                seal.generationId(),
                seal.journalIdempotencyKey(),
                seal.ledgerTransactionId(),
                seal.ledgerStagingTokenId(),
                seal.instrumentId(),
                -1L,
                seal.tick(),
                seal.impactTransitionPolicyHash(),
                seal.recordDigest(),
                seal.beforeMarketStateDigest(),
                seal.afterMarketStateDigest()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillRecordSealV1.restore(
                seal.schemaVersion(),
                seal.fillId(),
                seal.accountId(),
                seal.generationId(),
                seal.journalIdempotencyKey(),
                seal.ledgerTransactionId(),
                seal.ledgerStagingTokenId(),
                seal.instrumentId(),
                seal.dayId(),
                seal.tick(),
                seal.impactTransitionPolicyHash(),
                seal.recordDigest().toUpperCase(Locale.ROOT),
                seal.beforeMarketStateDigest(),
                seal.afterMarketStateDigest()));
  }

  private static ArchiveFixture archiveFixture() {
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy());
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < 2; index++) {
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "archive-order-%02d", index),
                  index));
      OrderV2 order = submitted.orderView().orElseThrow(AssertionError::new).order();
      OrderResultV1 filled =
          fixture.application.processTick(
              fixture.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "archive-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    List<FillStagedCommitRecordV1> records = fixture.fillRuntime.captureSnapshot().records();
    return new ArchiveFixture(records.get(0), records.get(1));
  }

  private static OrderReservationPolicyV1 policy() {
    return new OrderReservationPolicyV1(
        "fill-archive-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static String swapFirstTwoSeals(String encoded) {
    String marker = "\"archived_records\":[";
    int firstStart = encoded.indexOf(marker) + marker.length();
    int firstEnd = objectEnd(encoded, firstStart);
    int secondStart = firstEnd + 2;
    int secondEnd = objectEnd(encoded, secondStart);
    return encoded.substring(0, firstStart)
        + encoded.substring(secondStart, secondEnd + 1)
        + ','
        + encoded.substring(firstStart, firstEnd + 1)
        + encoded.substring(secondEnd + 1);
  }

  private static int objectEnd(String source, int start) {
    int depth = 0;
    boolean inString = false;
    boolean escaped = false;
    for (int index = start; index < source.length(); index++) {
      char character = source.charAt(index);
      if (inString) {
        if (escaped) {
          escaped = false;
        } else if (character == '\\') {
          escaped = true;
        } else if (character == '"') {
          inString = false;
        }
        continue;
      }
      if (character == '"') {
        inString = true;
      } else if (character == '{') {
        depth++;
      } else if (character == '}' && --depth == 0) {
        return index;
      }
    }
    throw new IllegalStateException("archive seal object is unterminated");
  }

  private static final class ArchiveFixture {
    private final FillStagedCommitRecordV1 first;
    private final FillStagedCommitRecordV1 second;

    private ArchiveFixture(FillStagedCommitRecordV1 first, FillStagedCommitRecordV1 second) {
      this.first = first;
      this.second = second;
    }
  }
}
