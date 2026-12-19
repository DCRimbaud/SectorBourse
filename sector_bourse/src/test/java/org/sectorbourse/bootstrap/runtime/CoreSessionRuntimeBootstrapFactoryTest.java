/*
 * 测试职责：验证 fresh runtime bootstrap factory 的确定性装配。
 * 边界：只执行内存组装；无外部 I/O，非法规格必须 fail closed。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 确定性 fresh-runtime bootstrap factory 测试。 */
class CoreSessionRuntimeBootstrapFactoryTest {
  @Test
  void createsFreshRuntimeWithTradableMarketAndOpeningCash() {
    GenerationId generation = GenerationId.of(1L);
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "bootstrap-runtime",
            generation,
            "commodity:ore",
            100L,
            8,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_990L),
            Price.ofRaw(100_010L),
            800L,
            100L,
            400L,
            impactPolicy(),
            reservationPolicy(),
            Arrays.asList(openingTransaction(generation)));
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec,
            TestMarketPriceTransitionPortV1.INSTANCE,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals("commodity:ore", runtime.currentMarketState().get().snapshot().instrumentId());
      assertEquals(0L, runtime.currentMarketState().get().snapshot().tick());
      assertEquals(100L, runtime.currentMarketState().get().snapshot().dayId());
      LiquidityDayState day = runtime.currentMarketState().get().dayState();
      long allocatedPlayerBudget =
          day.tickBudget().stream().mapToLong(quantity -> quantity.units()).sum();
      assertEquals(day.dailyPlayerBudget().units(), allocatedPlayerBudget);
      assertEquals(
          day.tickBudget().get(0), runtime.currentMarketState().get().snapshot().tickBudget());
      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              "player",
              "commodity:ore",
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              generation,
              "bootstrap-first-order",
              0L);
      OrderResultV1 submitted = runtime.submit(command);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submitted.status());
      OrderResultV1 filled =
          runtime.executeCurrentTick(
              "player", submitted.orderView().get().order().orderId(), "bootstrap-first-fill");
      assertEquals(OrderCommandStatusV1.UPDATED, filled.status());
      assertEquals(OrderStatus.COMPLETED, filled.orderView().get().order().status());
      assertEquals(1, runtime.accountReads().positions("player").size());

      OrderSubmissionCommandV1 sell =
          new OrderSubmissionCommandV1(
              "player",
              "commodity:ore",
              OrderType.MARKET,
              OrderSide.SELL,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              generation,
              "bootstrap-first-sell",
              0L);
      OrderResultV1 sellSubmitted = runtime.submit(sell);
      assertEquals(OrderCommandStatusV1.ACCEPTED, sellSubmitted.status());
      OrderResultV1 sold =
          runtime.executeCurrentTick(
              "player",
              sellSubmitted.orderView().get().order().orderId(),
              "bootstrap-first-sell-fill");
      assertEquals(OrderCommandStatusV1.UPDATED, sold.status());
      assertEquals(OrderStatus.COMPLETED, sold.orderView().get().order().status());
      assertEquals(0, runtime.accountReads().positions("player").size());
    }
  }

  @Test
  void bindsProvidedParticipantInputsToTheCommittedMarketState() {
    GenerationId generation = GenerationId.of(2L);
    ParticipantOpenInput open = participantOpen(generation);
    ParticipantLiquidityInput liquidity = participantLiquidity(generation, open);
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "bootstrap-production-participant",
            generation,
            "equity:signal",
            20L,
            2,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_000L),
            Price.ofRaw(101_000L),
            2_000L,
            1_000L,
            200L,
            impactPolicy(),
            reservationPolicy(),
            Arrays.asList(openingTransaction(generation)),
            1L,
            Optional.of(open),
            Optional.of(liquidity));

    assertEquals(
        open.inputHash(),
        CoreSessionRuntimeBootstrapFactory.createMarketState(spec)
            .snapshot()
            .participantOpenInputHash());
    assertEquals(
        liquidity.inputHash(),
        CoreSessionRuntimeBootstrapFactory.createMarketState(spec)
            .snapshot()
            .participantLiquidityInputHash());
  }

  private static LedgerTransaction openingTransaction(GenerationId generation) {
    Money amount = Money.ofCredits(10_000L);
    return new LedgerTransaction(
        "bootstrap-opening",
        "player",
        "bootstrap-opening-idem",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "bootstrap/opening",
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(1_000_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "bootstrap-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static ParticipantOpenInput participantOpen(GenerationId generation) {
    return ParticipantOpenInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "participant-open-production",
        "equity:signal",
        repeat('a'),
        20L,
        generation.value(),
        42L,
        repeat('b'),
        1L,
        1L,
        repeat('c'),
        Optional.<String>empty(),
        repeat('d'),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(25_000L),
        RatePpm.ofPpm(10_000L),
        RatePpm.ofPpm(5_000L),
        RatePpm.ofUnitInterval(300_000L),
        RatePpm.ofUnitInterval(400_000L),
        RatePpm.ofUnitInterval(100_000L),
        RateBps.ofMinorUnits(1_000_000L),
        RatePpm.ofUnitInterval(600_000L),
        RatePpm.ofUnitInterval(120_000L),
        Quantity.ofUnits(200L),
        DataQuality.VALID);
  }

  private static ParticipantLiquidityInput participantLiquidity(
      GenerationId generation, ParticipantOpenInput open) {
    return ParticipantLiquidityInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "participant-liquidity-production",
        open.inputId(),
        open.inputHash(),
        open.instrumentId(),
        open.dayId(),
        0L,
        generation.value(),
        open.seed(),
        open.configHash(),
        open.participantPolicyVersion(),
        open.instrumentStateVersion(),
        open.participantStateHash(),
        repeat('d'),
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        repeat('e'),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(10_000L),
        RatePpm.ofPpm(-5_000L),
        RatePpm.ofPpm(2_000L),
        RatePpm.ofUnitInterval(320_000L),
        RatePpm.ofUnitInterval(390_000L),
        RatePpm.ofUnitInterval(110_000L),
        Quantity.ofUnits(200L),
        RateBps.ofMinorUnits(500_000L),
        RatePpm.ofUnitInterval(550_000L),
        RatePpm.ofUnitInterval(80_000L),
        DataQuality.VALID);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
