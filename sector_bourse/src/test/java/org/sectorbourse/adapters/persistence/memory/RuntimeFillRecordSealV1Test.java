/*
 * 测试职责：验证已提交 fill 封条绑定完整记录与前后市场状态。
 * 边界：只构造进程内真实 committed fill，不读写游戏或正式存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** fill 记录封条的稳定摘要与绑定校验。 */
class RuntimeFillRecordSealV1Test {
  @Test
  void sealIsStableAndRejectsAnotherFill() {
    CashOrderTestFixture fixture = new CashOrderTestFixture(sealPolicy());
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < 2; index++) {
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY, 10L, String.format(Locale.ROOT, "seal-order-%02d", index), index));
      assertTrue(submitted.orderView().isPresent());
      OrderV2 order = submitted.orderView().get().order();
      OrderResultV1 filled =
          fixture.application.processTick(
              fixture.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "seal-fill-%02d", index)));
      assertEquals(OrderStatus.COMPLETED, filled.orderView().get().order().status());
    }

    RuntimeFillSnapshotV1 original = fixture.fillRuntime.captureSnapshot();
    assertEquals(2, original.records().size());
    FillStagedCommitRecordV1 first = original.records().get(0);
    FillStagedCommitRecordV1 second = original.records().get(1);
    RuntimeFillRecordSealV1 firstSeal = RuntimeFillRecordSealV1.from(first);
    RuntimeFillRecordSealV1 repeated = RuntimeFillRecordSealV1.from(first);

    assertEquals(RuntimeFillRecordSealV1.SCHEMA_VERSION, firstSeal.schemaVersion());
    assertEquals(firstSeal, repeated);
    assertEquals(firstSeal.hashCode(), repeated.hashCode());
    assertEquals(first.fillId(), firstSeal.fillId());
    assertEquals(first.accountId(), firstSeal.accountId());
    assertEquals(first.generationId().value(), firstSeal.generationId());
    assertEquals(first.journalEntry().journalIdempotencyKey(), firstSeal.journalIdempotencyKey());
    assertEquals(first.ledgerTransaction().transactionId(), firstSeal.ledgerTransactionId());
    assertEquals(first.ledgerStagingTokenId(), firstSeal.ledgerStagingTokenId());
    assertEquals(first.intent().instrumentId(), firstSeal.instrumentId());
    assertEquals(first.attributionRecord().dayId(), firstSeal.dayId());
    assertEquals(first.attributionRecord().tick(), firstSeal.tick());
    assertEquals(first.impactTransitionPolicyHash(), firstSeal.impactTransitionPolicyHash());
    assertTrue(firstSeal.matches(first));
    assertFalse(firstSeal.matches(second));
    assertFalse(firstSeal.matches(null));
    assertThrows(NullPointerException.class, () -> RuntimeFillRecordSealV1.from(null));
    assertNotEquals(firstSeal.beforeMarketStateDigest(), firstSeal.afterMarketStateDigest());
    assertNotEquals(firstSeal.recordDigest(), RuntimeFillRecordSealV1.from(second).recordDigest());
    assertTrue(firstSeal.recordDigest().matches("[0-9a-f]{64}"));
    assertTrue(firstSeal.beforeMarketStateDigest().matches("[0-9a-f]{64}"));
    assertTrue(firstSeal.afterMarketStateDigest().matches("[0-9a-f]{64}"));
  }

  private static OrderReservationPolicyV1 sealPolicy() {
    return new OrderReservationPolicyV1(
        "fill-record-seal-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }
}
