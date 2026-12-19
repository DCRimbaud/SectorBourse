/*
 * 测试职责：锁定 Java 到 Rust live-runtime 的配置字段、时钟 fence 和活动订单阻断。
 * 关键不变量：映射器输出必须包含 Rust ABI6 严格字段，且不能把未提交订单静默迁移。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护 Java 市场投影到 Rust 配置值的生产接线契约。 */
class RustLiveRuntimeConfigMapperV1Test {
  private static final String ACCOUNT_ID = "player";
  private static final String INSTRUMENT_ID = "equity:test";
  private static final GenerationId GENERATION = GenerationId.of(1L);

  @Test
  void emitsCompleteRustConfigAndQuoteArrayForOneCommittedTick() {
    try (CoreSessionRuntime runtime = freshRuntime()) {
      String config = RustLiveRuntimeConfigMapperV1.encodeInitializeConfig(runtime, ACCOUNT_ID);
      assertTrue(config.contains("\"generation\":\"0000000001\""));
      assertTrue(config.contains("\"dayId\":1"));
      assertTrue(config.contains("\"tick\":0"));
      assertTrue(config.contains("\"ticksPerDay\":2"));
      assertTrue(config.contains("\"maxActiveOrders\":20"));
      assertTrue(config.contains("\"accountId\":\"player\""));
      assertTrue(config.contains("\"cashMinorUnits\":100000000"));
      assertTrue(config.contains("\"instrumentId\":\"equity:test\""));
      assertTrue(config.contains("\"snapshotHash\":"));
      assertTrue(config.contains("\"participantLiquidityInputHash\":"));

      String quotes =
          RustLiveRuntimeConfigMapperV1.encodeQuotes(runtime.readCommittedMarketQuotes());
      assertTrue(quotes.startsWith("[{"));
      assertEquals(1, count(quotes, "\"instrumentId\""));
      assertEquals(1, count(quotes, "\"snapshotHash\""));

      String externalQuotes =
          RustLiveRuntimeConfigMapperV1.encodeExternalQuotes(runtime.readCommittedMarketQuotes());
      assertTrue(externalQuotes.startsWith("[{"));
      assertEquals(1, count(externalQuotes, "\"instrumentId\""));
      assertEquals(0, count(externalQuotes, "\"dailyPlayerConsumed\""));
      assertEquals(0, count(externalQuotes, "\"snapshotHash\""));
    }
  }

  @Test
  void rejectsMigrationWhenAnActiveOrderAlreadyExists() {
    try (CoreSessionRuntime runtime = freshRuntime()) {
      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              INSTRUMENT_ID,
              OrderType.LIMIT,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              Price.ofRaw(100_000L),
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "mapper-active-order",
              0L);
      runtime.submit(command);
      assertThrows(
          IllegalStateException.class,
          () -> RustLiveRuntimeConfigMapperV1.encodeInitializeConfig(runtime, ACCOUNT_ID));
    }
  }

  private static CoreSessionRuntime freshRuntime() {
    return CoreSessionRuntimeBootstrapFactory.create(
        new CoreSessionBootstrapSpecV1(
            "mapper-runtime",
            GENERATION,
            INSTRUMENT_ID,
            1L,
            2,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_000L),
            Price.ofRaw(101_000L),
            200L,
            100L,
            200L,
            impactPolicy(),
            reservationPolicy(),
            Arrays.asList(openingTransaction())),
        TestStockRiskEvaluationPorts.closedOracle(),
        null,
        FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static LedgerTransaction openingTransaction() {
    Money amount = Money.ofCredits(10_000L);
    return new LedgerTransaction(
        "mapper-opening",
        ACCOUNT_ID,
        "mapper-opening-idem",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "mapper/opening",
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
        "mapper-market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "mapper-cash-policy",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static int count(String source, String needle) {
    int result = 0;
    int offset = 0;
    while ((offset = source.indexOf(needle, offset)) >= 0) {
      result++;
      offset += needle.length();
    }
    return result;
  }
}
