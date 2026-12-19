/*
 * 测试职责：验证有界 fill 分区的自包含 v1、账本引用 v2、容量收益与 canonical 篡改拒绝。
 * 边界：只构造进程内真实 committed fill，不启用生产裁剪，也不读写正式存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** 有界 fill 分区 canonical codec 的往返、压缩收益与篡改回归。 */
class RuntimeFillSealedSnapshotCodecV1Test {
  @Test
  void selfContainedV1RoundTripsPrunedAndUnprunedPartitionsExactly() {
    CodecFixture fixture = fiveFillFixture();
    RuntimeFillSealedSnapshotV1 pruned = fixture.sealed;
    String encoded = RuntimeFillSealedSnapshotCodecV1.encode(pruned);
    RuntimeFillSealedSnapshotV1 decoded = RuntimeFillSealedSnapshotCodecV1.decode(encoded);

    assertEquals(pruned, decoded);
    assertEquals(encoded, RuntimeFillSealedSnapshotCodecV1.encode(decoded));
    assertEquals(pruned.retainedSnapshot(), decoded.retainedSnapshot());
    assertEquals(pruned.archivedRecords(), decoded.archivedRecords());
    assertEquals(pruned.retainedWindowBase(), decoded.retainedWindowBase());
    assertTrue(decoded.isCompacted());

    RuntimeFillSealedSnapshotV1 unpruned =
        RuntimeFillSealedSnapshotV1.fromFull(fixture.full, fixture.full.marketHistory().size());
    String unprunedEncoded = RuntimeFillSealedSnapshotCodecV1.encode(unpruned);
    RuntimeFillSealedSnapshotV1 decodedUnpruned =
        RuntimeFillSealedSnapshotCodecV1.decode(unprunedEncoded);
    assertEquals(unpruned, decodedUnpruned);
    assertFalse(decodedUnpruned.isCompacted());
    assertEquals(unprunedEncoded, RuntimeFillSealedSnapshotCodecV1.encode(decodedUnpruned));
  }

  @Test
  void legacySchemaOneRoundTripsWithoutDisplayHistoryAndRecompactsToCurrent() {
    CodecFixture fixture = fiveFillFixture();
    RuntimeFillSealedSnapshotV1 current = fixture.sealed;
    RuntimeFillSealedSnapshotV1 legacy =
        RuntimeFillSealedSnapshotV1.restore(
            RuntimeFillSealedSnapshotV1.LEGACY_SCHEMA_VERSION,
            current.initialMarketState(),
            current.retainedWindowBase(),
            current.retainedTailStates(),
            current.retainedRecords(),
            current.archivedRecords(),
            current.removedPrefixDigest(),
            current.impactTransitionPolicy());
    String encoded = RuntimeFillSealedSnapshotCodecV1.encode(legacy);

    assertTrue(encoded.contains("\"schema_version\":1"));
    assertFalse(encoded.contains("\"display_history\""));
    RuntimeFillSealedSnapshotV1 decodedLegacy = RuntimeFillSealedSnapshotCodecV1.decode(encoded);
    assertEquals(legacy, decodedLegacy);
    assertEquals(encoded, RuntimeFillSealedSnapshotCodecV1.encode(decodedLegacy));

    RuntimeFillSealedSnapshotV1 upgraded = decodedLegacy.recompact(2);
    assertEquals(RuntimeFillSealedSnapshotV1.SCHEMA_VERSION, upgraded.schemaVersion());
    assertFalse(upgraded.displayHistory().isEmpty());
    String upgradedEncoded = RuntimeFillSealedSnapshotCodecV1.encode(upgraded);
    assertTrue(upgradedEncoded.contains("\"display_history\""));
    assertEquals(upgraded, RuntimeFillSealedSnapshotCodecV1.decode(upgradedEncoded));
    RuntimeFillSealedSnapshotV1 further = upgraded.recompact(1);
    assertTrue(further.archivedRecords().size() > 0);
    String furtherEncoded = RuntimeFillSealedSnapshotCodecV1.encode(further);
    assertTrue(furtherEncoded.contains("\"schema_version\":2"));
    assertEquals(further, RuntimeFillSealedSnapshotCodecV1.decode(furtherEncoded));
  }

  @Test
  void referencedV2UsesLedgerIndexAndIsSmallerThanFullReferencedHistory() {
    CodecFixture fixture = fiveFillFixture();
    RuntimeFillSealedSnapshotV1 sealed = fixture.sealed;
    assertFalse(sealed.retainedRecords().isEmpty());
    String fullReferenced =
        RuntimeFillSnapshotCodec.encodeReferenced(fixture.full, fixture.transactionIndex);
    String sealedReferenced =
        RuntimeFillSealedSnapshotCodecV1.encodeReferenced(sealed, fixture.transactionIndex);

    assertTrue(sealedReferenced.contains("\"transaction_id\":\""));
    assertFalse(sealedReferenced.contains("\"transaction\":{"));
    assertTrue(sealedReferenced.length() < fullReferenced.length());
    RuntimeFillSealedSnapshotV1 decoded =
        RuntimeFillSealedSnapshotCodecV1.decodeReferenced(
            sealedReferenced, fixture.transactionIndex);
    assertEquals(sealed, decoded);
    assertEquals(
        sealedReferenced,
        RuntimeFillSealedSnapshotCodecV1.encodeReferenced(decoded, fixture.transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decodeReferenced(
                fullReferenced, fixture.transactionIndex));
  }

  @Test
  void codecRejectsNoncanonicalNestedStateAndSchemeTampering() {
    CodecFixture fixture = fiveFillFixture();
    String encoded = RuntimeFillSealedSnapshotCodecV1.encode(fixture.sealed);

    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillSealedSnapshotCodecV1.decode(" " + encoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decode(
                encoded.replace("\"retained_snapshot\":{", "\"retained_snapshot\": {")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decode(
                encoded.replace(
                    "{\"schema_version\":2", "{\"schema_version\":2,\"unknown\":null")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decode(
                encoded.replace(
                    "{\"schema_version\":2,\"canonical_encoding_version\":1",
                    "{\"schema_version\":2,\"canonical_encoding_version\":2")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decode(
                encoded.replace("\"display_history\":[", "\"display_history\":[ ")));
    int fieldStart = encoded.indexOf("\"display_history\":");
    int valueStart = fieldStart + "\"display_history\":".length();
    int valueEnd = encoded.indexOf(",\"removed_prefix_digest\":", valueStart);
    assertTrue(fieldStart > 0 && valueEnd > valueStart);
    String missingDisplayHistory =
        encoded.substring(0, fieldStart) + encoded.substring(valueEnd + 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillSealedSnapshotCodecV1.decode(missingDisplayHistory));
    int priceStart = encoded.indexOf("\"price_raw\":", valueStart);
    int priceDigit = priceStart + "\"price_raw\":".length();
    while (!Character.isDigit(encoded.charAt(priceDigit))) {
      priceDigit++;
    }
    char priceChar = encoded.charAt(priceDigit);
    char tamperedPriceChar = priceChar == '9' ? '1' : (char) (priceChar + 1);
    String tamperedDisplayPrice =
        encoded.substring(0, priceDigit) + tamperedPriceChar + encoded.substring(priceDigit + 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillSealedSnapshotCodecV1.decode(tamperedDisplayPrice));
    int displayEnd = encoded.indexOf(']', valueStart);
    StringBuilder oversizedDisplay = new StringBuilder();
    for (int index = 0; index <= RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES; index++) {
      if (index > 0) {
        oversizedDisplay.append(',');
      }
      oversizedDisplay.append("{}");
    }
    String oversized =
        encoded.substring(0, valueStart) + '[' + oversizedDisplay + encoded.substring(displayEnd);
    assertThrows(
        IllegalArgumentException.class, () -> RuntimeFillSealedSnapshotCodecV1.decode(oversized));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decode(
                encoded.replace("\"state_hash\":\"", "\"state_hash\":\"0")));
    String prefix = "\"removed_prefix_digest\":\"";
    int digestStart = encoded.indexOf(prefix) + prefix.length();
    char original = encoded.charAt(digestStart);
    String tamperedDigest =
        encoded.substring(0, digestStart)
            + (original == '0' ? '1' : '0')
            + encoded.substring(digestStart + 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillSealedSnapshotCodecV1.decode(tamperedDigest));

    String referenced =
        RuntimeFillSealedSnapshotCodecV1.encodeReferenced(fixture.sealed, fixture.transactionIndex);
    FillStagedCommitRecordV1 retained = fixture.sealed.retainedRecords().get(0);
    String transactionId = retained.ledgerTransaction().transactionId();
    String missingTransaction = referenced.replace(transactionId, "missing-ledger-transaction");
    assertFalse(missingTransaction.equals(referenced));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillSealedSnapshotCodecV1.decodeReferenced(
                missingTransaction, fixture.transactionIndex));
  }

  @Test
  void legacySchemaRejectsInjectedDisplayHistoryField() {
    CodecFixture fixture = fiveFillFixture();
    RuntimeFillSealedSnapshotV1 legacy =
        RuntimeFillSealedSnapshotV1.restore(
            RuntimeFillSealedSnapshotV1.LEGACY_SCHEMA_VERSION,
            fixture.sealed.initialMarketState(),
            fixture.sealed.retainedWindowBase(),
            fixture.sealed.retainedTailStates(),
            fixture.sealed.retainedRecords(),
            fixture.sealed.archivedRecords(),
            fixture.sealed.removedPrefixDigest(),
            fixture.sealed.impactTransitionPolicy());
    String encoded = RuntimeFillSealedSnapshotCodecV1.encode(legacy);
    String injected =
        encoded.replace(
            "\"removed_prefix_digest\":", "\"display_history\":[],\"removed_prefix_digest\":");
    assertThrows(
        IllegalArgumentException.class, () -> RuntimeFillSealedSnapshotCodecV1.decode(injected));
  }

  private static CodecFixture fiveFillFixture() {
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy());
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < 5; index++) {
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "codec-order-%02d", index),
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
                  String.format(Locale.ROOT, "codec-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    RuntimeFillSnapshotV1 full = fixture.fillRuntime.captureSnapshot();
    RuntimeFillSealedSnapshotV1 sealed = RuntimeFillSealedSnapshotV1.fromFull(full, 4);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(fixture.ledger.captureSnapshot());
    return new CodecFixture(full, sealed, transactionIndex);
  }

  private static OrderReservationPolicyV1 policy() {
    return new OrderReservationPolicyV1(
        "fill-sealed-codec-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class CodecFixture {
    private final RuntimeFillSnapshotV1 full;
    private final RuntimeFillSealedSnapshotV1 sealed;
    private final RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex;

    private CodecFixture(
        RuntimeFillSnapshotV1 full,
        RuntimeFillSealedSnapshotV1 sealed,
        RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
      this.full = full;
      this.sealed = sealed;
      this.transactionIndex = transactionIndex;
    }
  }
}
