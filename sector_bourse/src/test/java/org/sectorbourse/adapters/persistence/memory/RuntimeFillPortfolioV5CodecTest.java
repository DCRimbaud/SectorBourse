/*
 * 测试职责：验证 MARKET portfolio v5 有界组合的展开/压缩往返、相对 v4 容量收益与篡改拒绝。
 * 边界：只构造进程内真实 committed fill，不切换生产 mapper，也不读写正式存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** MARKET portfolio v5 有界组合 codec 的严格往返与失败闭合。 */
class RuntimeFillPortfolioV5CodecTest {
  private static final int FILL_COUNT = 20;

  @Test
  void sealedPortfolioRoundTripsExpandedAndCompactV5AndBeatsFullV4() {
    V5Fixture fixture = fixture();
    String expanded =
        RuntimeFillPortfolioSnapshotCodec.encodeSealedReferenced(
            fixture.sealedPortfolio, fixture.transactionIndex);
    String compact =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(
            fixture.sealedPortfolio, fixture.transactionIndex);
    String fullV4Expanded =
        RuntimeFillPortfolioSnapshotCodec.encodeDeltaReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);
    String fullV4Compact =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactDeltaReferenced(
            fixture.fullPortfolio, fixture.transactionIndex);

    assertTrue(expanded.contains("\"canonical_encoding_version\":5"));
    assertTrue(expanded.contains("\"sealed_fills\":{"));
    assertTrue(compact.contains("\"canonical_encoding_version\":5"));
    assertTrue(
        compact.contains("\"payload_codec\":\"" + PersistentTextCompressionV1.CODEC_ID + "\""));
    assertTrue(
        compact.length() < fullV4Compact.length(),
        "v5 compact=" + compact.length() + " v4 compact=" + fullV4Compact.length());
    assertTrue(
        expanded.length() < fullV4Expanded.length(),
        "v5 expanded=" + expanded.length() + " v4 expanded=" + fullV4Expanded.length());
    assertEquals(
        fixture.sealedPortfolio,
        RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
            expanded, fixture.transactionIndex));
    RuntimeFillSealedPortfolioSnapshotV1 decodedCompact =
        RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
            compact, fixture.transactionIndex);
    assertEquals(fixture.sealedPortfolio, decodedCompact);
    assertEquals(
        compact,
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(
            decodedCompact, fixture.transactionIndex));
    assertEquals(
        fixture.fullPortfolio,
        RuntimeFillPortfolioSnapshotCodec.decodeCompactWithLedger(
            fullV4Compact, fixture.transactionIndex));
  }

  @Test
  void sealedPortfolioRejectsTamperingAndMissingLedgerReference() {
    V5Fixture fixture = fixture();
    String expanded =
        RuntimeFillPortfolioSnapshotCodec.encodeSealedReferenced(
            fixture.sealedPortfolio, fixture.transactionIndex);
    String compact =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(
            fixture.sealedPortfolio, fixture.transactionIndex);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                " " + expanded, fixture.transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                expanded.replace("\"sealed_fills\":{", "\"sealed_fills\": {"),
                fixture.transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                expanded.replace("{\"schema_version\":1", "{\"schema_version\":1,\"unknown\":null"),
                fixture.transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                expanded.replace("\"portfolio_hash\":\"", "\"portfolio_hash\":\"0"),
                fixture.transactionIndex));
    String transactionId =
        fixture
            .sealedPortfolio
            .primary()
            .retainedRecords()
            .get(0)
            .ledgerTransaction()
            .transactionId();
    String missingTransaction = expanded.replace(transactionId, "missing-ledger-transaction");
    assertFalse(missingTransaction.equals(expanded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                missingTransaction, fixture.transactionIndex));
    RuntimeLedgerSnapshotCodec.TransactionIndex emptyIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(
            new RuntimeLedgerSnapshotV1(
                Collections.singletonMap("other-account", Collections.emptyList())));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(expanded, emptyIndex));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                compact.replace("\"payload_sha256\":\"sha256:", "\"payload_sha256\":\"sha256:0"),
                fixture.transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                compact.replace("\"expanded_sha256\":\"sha256:", "\"expanded_sha256\":\"sha256:0"),
                fixture.transactionIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
                compact.replace(
                    "\"canonical_encoding_version\":5", "\"canonical_encoding_version\":4"),
                fixture.transactionIndex));
  }

  @Test
  void sealedPortfolioRejectsMissingPrimaryAndWrongLaneKey() {
    V5Fixture fixture = fixture();
    RuntimeFillSealedSnapshotV1 lane = fixture.sealedPortfolio.primary();
    String instrumentId = fixture.sealedPortfolio.primaryInstrumentId();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillSealedPortfolioSnapshotV1(
                "missing-primary", Collections.singletonMap(instrumentId, lane)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillSealedPortfolioSnapshotV1(
                "wrong:instrument", Collections.singletonMap("wrong:instrument", lane)));
  }

  private static V5Fixture fixture() {
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy());
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < FILL_COUNT; index++) {
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY, 10L, String.format(Locale.ROOT, "v5-order-%02d", index), index));
      OrderV2 order = submitted.orderView().orElseThrow(AssertionError::new).order();
      OrderResultV1 filled =
          fixture.application.processTick(
              fixture.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "v5-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    RuntimeFillSnapshotV1 fullLane = fixture.fillRuntime.captureSnapshot();
    String instrumentId = fullLane.marketHistory().get(0).snapshot().instrumentId();
    RuntimeFillPortfolioSnapshotV1 fullPortfolio =
        new RuntimeFillPortfolioSnapshotV1(
            instrumentId, Collections.singletonMap(instrumentId, fullLane));
    RuntimeFillSealedPortfolioSnapshotV1 sealedPortfolio =
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(fullPortfolio, 4);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(fixture.ledger.captureSnapshot());
    return new V5Fixture(fullPortfolio, sealedPortfolio, transactionIndex);
  }

  private static OrderReservationPolicyV1 policy() {
    return new OrderReservationPolicyV1(
        "fill-portfolio-v5-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class V5Fixture {
    private final RuntimeFillPortfolioSnapshotV1 fullPortfolio;
    private final RuntimeFillSealedPortfolioSnapshotV1 sealedPortfolio;
    private final RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex;

    private V5Fixture(
        RuntimeFillPortfolioSnapshotV1 fullPortfolio,
        RuntimeFillSealedPortfolioSnapshotV1 sealedPortfolio,
        RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex) {
      this.fullPortfolio = fullPortfolio;
      this.sealedPortfolio = sealedPortfolio;
      this.transactionIndex = transactionIndex;
    }
  }
}
