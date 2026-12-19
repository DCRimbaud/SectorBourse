/*
 * 职责：验证 Rust 终端会话只在同一 observation/account 上组合账户、订单、风险和修订键。
 * 边界：使用动态代理夹具，不加载 native DLL，不启动游戏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CommittedMarketQuoteReadPortV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketQuoteSnapshotV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketTestFixtureV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketViewReadPortV1;
import org.sectorbourse.bootstrap.runtime.CommittedMarketViewSnapshotV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeReadSnapshotV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;

class RustTradingRuntimeSessionRiskEvidenceTest {
  private static final String ACCOUNT_A = "acct-a";
  private static final String ACCOUNT_B = "acct-b";
  private static final String INSTRUMENT = "equity:test";
  private static final String RISK_POLICY = "stock-risk-retail-2x-v1";
  private static final String HASH = CommittedMarketTestFixtureV1.HASH;
  private static final GenerationId GENERATION = GenerationId.of(1L);

  @Test
  void bindsRiskLedgerTickAndExactRevisionToTheCapturedSnapshot() {
    Fixture fixture = new Fixture();
    RustTradingRuntimeSessionV1 session = fixture.session();
    CoreSessionRuntimeReadSnapshotV1 snapshot = session.readSnapshot(ACCOUNT_A);

    assertEquals(1, fixture.cash.riskReads.get());
    assertEquals(OptionalLong.of(9L), snapshot.cashTradingLedgerTick());
    assertEquals(1, fixture.cash.observationReads.get());
    assertEquals(1, fixture.cash.accountReads.get());
    assertEquals(1, fixture.cash.orderReads.get());
    assertEquals(1, fixture.market.marketViewReads.get());

    String boundKey = session.committedRevisionKeyFor(snapshot, ACCOUNT_A);
    assertEquals(1, fixture.cash.observationReads.get());
    assertEquals(1, fixture.cash.accountReads.get());
    assertEquals(0, fixture.market.marketQuoteReads.get());
    assertTrue(boundKey.contains(":9:"));

    String detectedKey = session.committedRevisionKey(ACCOUNT_A);
    assertEquals(boundKey, detectedKey);
    assertEquals(2, fixture.cash.observationReads.get());
    assertEquals(0, fixture.market.marketQuoteReads.get());
  }

  @Test
  void rejectsRiskEvidenceFromAnotherObservationAndRecoversWithoutPoisoningCache() {
    Fixture fixture = new Fixture();
    fixture.cash.riskRead = risk(observation(2L, 9L));

    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> fixture.session().readSnapshot(ACCOUNT_A));
    assertTrue(failure.getMessage().contains("risk read"));

    fixture.cash.riskRead = risk(fixture.observation);
    CoreSessionRuntimeReadSnapshotV1 recovered = fixture.session().readSnapshot(ACCOUNT_A);
    assertEquals(2, fixture.cash.riskReads.get());
    assertEquals(2, fixture.cash.accountReads.get());
    assertEquals(OptionalLong.of(9L), recovered.cashTradingLedgerTick());
  }

  @Test
  void rejectsAccountOrOrdersFromAnotherObservationOrOwner() {
    Fixture wrongAccountObservation = new Fixture();
    wrongAccountObservation.cash.accounts.put(ACCOUNT_A, account(observation(2L, 9L), ACCOUNT_A));
    IllegalStateException accountFailure =
        assertThrows(
            IllegalStateException.class,
            () -> wrongAccountObservation.session().readSnapshot(ACCOUNT_A));
    assertTrue(accountFailure.getMessage().contains("observation/account"));

    Fixture wrongOrderObservation = new Fixture();
    wrongOrderObservation.cash.orders.put(ACCOUNT_A, orders(observation(2L, 9L), ACCOUNT_A));
    IllegalStateException orderFailure =
        assertThrows(
            IllegalStateException.class,
            () -> wrongOrderObservation.session().readSnapshot(ACCOUNT_A));
    assertTrue(orderFailure.getMessage().contains("observation/account"));

    Fixture wrongOwner = new Fixture();
    wrongOwner.cash.accounts.put(ACCOUNT_A, account(observation(1L, 9L), ACCOUNT_B));
    assertThrows(IllegalStateException.class, () -> wrongOwner.session().readSnapshot(ACCOUNT_A));
  }

  @Test
  void committedSnapshotCacheIsScopedByAccountAndReusedOnlyForTheSameAccount() {
    Fixture fixture = new Fixture();
    fixture.cash.accounts.put(ACCOUNT_B, account(fixture.observation, ACCOUNT_B));
    fixture.cash.orders.put(ACCOUNT_B, orders(fixture.observation, ACCOUNT_B));
    RustTradingRuntimeSessionV1 session = fixture.session();

    CoreSessionRuntimeReadSnapshotV1 first = session.readSnapshot(ACCOUNT_A);
    CoreSessionRuntimeReadSnapshotV1 repeatedSameAccount = session.readSnapshot(ACCOUNT_A);
    CoreSessionRuntimeReadSnapshotV1 secondAccount = session.readSnapshot(ACCOUNT_B);
    CoreSessionRuntimeReadSnapshotV1 afterSwitchBack = session.readSnapshot(ACCOUNT_A);

    assertEquals(ACCOUNT_A, first.account().accountId());
    assertEquals(ACCOUNT_B, secondAccount.account().accountId());
    assertSame(first, repeatedSameAccount);
    assertEquals(ACCOUNT_A, afterSwitchBack.account().accountId());
    assertNotSame(first, afterSwitchBack);
    assertEquals(3, fixture.cash.accountReads.get());
    assertEquals(3, fixture.cash.orderReads.get());
    assertEquals(3, fixture.cash.riskReads.get());
  }

  @Test
  void withdrawableCashNeverExceedsAvailableMargin() {
    Fixture fixture = new Fixture();
    CashTradingObservationV1 observation = fixture.observation;
    fixture.cash.riskRead = risk(observation);
    assertEquals(
        Money.zero(), fixture.session().readSnapshot(ACCOUNT_A).account().availableToWithdraw());

    StockRiskResultV1 collateralizedRisk =
        TestStockRiskFixtures.noExposureWithLoan(ACCOUNT_A, 2L, 1_000L, 400L);
    fixture.cash.riskRead =
        new RustCashTradingReadPortV1.RiskWithCircuitBreakersV1(
            observation, collateralizedRisk, Collections.singletonList(evidence()));
    CoreSessionRuntimeReadSnapshotV1 snapshot = fixture.session().readSnapshot(ACCOUNT_A);

    assertEquals(Money.ofMinorUnits(1_000L), snapshot.account().cashFree());
    assertEquals(Money.ofMinorUnits(600L), snapshot.account().availableToWithdraw());
  }

  @Test
  void passesLifecycleContextsAndExposesTheirCommittedProjection() {
    Fixture fixture = new Fixture();
    RustTradingRuntimeSessionV1 session = fixture.session();

    CoreSessionRuntimeReadSnapshotV1 snapshot = session.readSnapshot(ACCOUNT_A);

    assertEquals(1, fixture.cash.lastAccountContexts.size());
    CashTradingAccountReadViewV1.LifecycleMarketContextV1 context =
        fixture.cash.lastAccountContexts.get(0);
    assertEquals(INSTRUMENT, context.instrumentId());
    assertEquals(InstrumentStatus.ACTIVE, context.marketStatus());
    assertEquals(InstrumentAvailability.TRADABLE, context.marketAvailability());
    assertFalse(context.companyPresent());
    CompanyLifecycleTerminalStatusReadViewV1 lifecycle =
        snapshot.lifecycleTerminalStatus(INSTRUMENT).orElseThrow();
    assertEquals(InstrumentStatus.ACTIVE, lifecycle.instrumentStatus());
    assertTrue(lifecycle.normallyTradable());
    assertEquals(0L, lifecycle.positionUnits().getAsLong());
  }

  @Test
  void forwardsRiskAccountProjectionThroughTheRustReadPort() {
    Fixture fixture = new Fixture();
    RiskAccountProjectionReadViewV1 expected =
        new RiskAccountProjectionReadViewV1(
            StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            false,
            1L,
            0L,
            0L);
    fixture.cash.riskAccountProjection = java.util.Optional.of(expected);

    java.util.Optional<RiskAccountProjectionReadViewV1> projected =
        fixture.session().riskAccountProjection(ACCOUNT_A, INSTRUMENT);

    assertEquals(ACCOUNT_A, fixture.cash.lastRiskProjectionAccount);
    assertEquals(RISK_POLICY, fixture.cash.lastRiskProjectionPolicy);
    assertEquals(INSTRUMENT, fixture.cash.lastRiskProjectionInstrument);
    assertSame(expected, projected.orElseThrow());
  }

  private static final class Fixture {
    private final CashPortFixture cash = new CashPortFixture();
    private final MarketProjectionFixture market = new MarketProjectionFixture();
    private final CashTradingObservationV1 observation;

    private Fixture() {
      observation = observation(1L, 9L);
      cash.observation = observation;
      cash.accounts.put(ACCOUNT_A, account(observation, ACCOUNT_A));
      cash.orders.put(ACCOUNT_A, orders(observation, ACCOUNT_A));
      cash.riskRead = risk(observation);
    }

    private RustTradingRuntimeSessionV1 session() {
      return new RustTradingRuntimeSessionV1(cash.proxy(), market.proxy(), RISK_POLICY);
    }
  }

  private static final class CashPortFixture {
    private CashTradingObservationV1 observation;
    private final Map<String, CashTradingAccountReadViewV1> accounts =
        new HashMap<String, CashTradingAccountReadViewV1>();
    private final Map<String, CashTradingOrderReadViewV1> orders =
        new HashMap<String, CashTradingOrderReadViewV1>();
    private RustCashTradingReadPortV1.RiskWithCircuitBreakersV1 riskRead;
    private final AtomicInteger observationReads = new AtomicInteger();
    private final AtomicInteger accountReads = new AtomicInteger();
    private final AtomicInteger orderReads = new AtomicInteger();
    private final AtomicInteger riskReads = new AtomicInteger();
    private java.util.Optional<RiskAccountProjectionReadViewV1> riskAccountProjection =
        java.util.Optional.empty();
    private String lastRiskProjectionAccount;
    private String lastRiskProjectionPolicy;
    private String lastRiskProjectionInstrument;
    private List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> lastAccountContexts =
        Collections.emptyList();

    private RustCashTradingReadPortV1 proxy() {
      return (RustCashTradingReadPortV1)
          Proxy.newProxyInstance(
              RustTradingRuntimeSessionRiskEvidenceTest.class.getClassLoader(),
              new Class<?>[] {RustCashTradingReadPortV1.class},
              (proxy, method, arguments) -> {
                switch (method.getName()) {
                  case "observation":
                    observationReads.incrementAndGet();
                    return observation;
                  case "readAccount":
                    accountReads.incrementAndGet();
                    if (arguments.length == 2) {
                      @SuppressWarnings("unchecked")
                      List<CashTradingAccountReadViewV1.LifecycleMarketContextV1> contexts =
                          (List<CashTradingAccountReadViewV1.LifecycleMarketContextV1>)
                              arguments[1];
                      lastAccountContexts =
                          Collections.unmodifiableList(
                              new ArrayList<CashTradingAccountReadViewV1.LifecycleMarketContextV1>(
                                  contexts));
                    }
                    return accounts.get((String) arguments[0]);
                  case "readOrders":
                    orderReads.incrementAndGet();
                    return orders.get((String) arguments[0]);
                  case "readRiskWithCircuitBreakers":
                    riskReads.incrementAndGet();
                    return riskRead;
                  case "readRiskAccountProjection":
                    lastRiskProjectionAccount = (String) arguments[0];
                    lastRiskProjectionPolicy = (String) arguments[1];
                    lastRiskProjectionInstrument = (String) arguments[2];
                    return riskAccountProjection;
                  case "isClosed":
                    return Boolean.FALSE;
                  case "toString":
                    return "CashObservationFixture";
                  case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                  case "equals":
                    return Boolean.valueOf(proxy == arguments[0]);
                  default:
                    throw new UnsupportedOperationException(method.getName());
                }
              });
    }
  }

  private static final class MarketProjectionFixture {
    private final CommittedMarketViewSnapshotV1 view =
        CommittedMarketTestFixtureV1.view(INSTRUMENT, GENERATION, 7L, 2L, 100_000L);
    private final CommittedMarketQuoteSnapshotV1 quotes = view.quotes();
    private final AtomicInteger marketViewReads = new AtomicInteger();
    private final AtomicInteger marketQuoteReads = new AtomicInteger();

    private TradingRuntimeSessionV1 proxy() {
      return (TradingRuntimeSessionV1)
          Proxy.newProxyInstance(
              RustTradingRuntimeSessionRiskEvidenceTest.class.getClassLoader(),
              new Class<?>[] {
                TradingRuntimeSessionV1.class,
                CommittedMarketViewReadPortV1.class,
                CommittedMarketQuoteReadPortV1.class
              },
              (proxy, method, arguments) -> {
                switch (method.getName()) {
                  case "readCommittedMarketView":
                    marketViewReads.incrementAndGet();
                    return view;
                  case "readCommittedMarketQuotes":
                    marketQuoteReads.incrementAndGet();
                    return quotes;
                  case "readPriceHistory":
                    return Collections.emptyList();
                  case "companyForInstrument":
                    return java.util.Optional.empty();
                  case "isClosed":
                    return Boolean.FALSE;
                  case "toString":
                    return "MarketObservationFixture";
                  case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                  case "equals":
                    return Boolean.valueOf(proxy == arguments[0]);
                  default:
                    throw new UnsupportedOperationException(method.getName());
                }
              });
    }
  }

  private static CashTradingObservationV1 observation(long sequence, long ledgerTick) {
    return new CashTradingObservationV1(GENERATION, sequence, 7L, 2L, ledgerTick, HASH);
  }

  private static CashTradingAccountReadViewV1 account(
      CashTradingObservationV1 observation, String accountId) {
    return new CashTradingAccountReadViewV1(
        observation,
        accountId,
        Money.ofMinorUnits(1_000L),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.ofMinorUnits(1_000L),
        Collections.<CashTradingAccountReadViewV1.PositionV1>emptyList(),
        Collections.<org.sectorbourse.contracts.order.ReservationV1>emptyList(),
        Collections.<CashTradingAccountReadViewV1.FillV1>emptyList(),
        CashTradingAccountReadViewV1.RealizedPnlV1.unavailable("TEST", "UNAVAILABLE"),
        null,
        Long.valueOf(1L),
        HASH,
        Collections.<AccountLedgerEventV1>emptyList(),
        AccountUnrealizedPnlReadViewV1.unavailable(),
        Collections.singletonList(
            new CompanyLifecycleTerminalStatusReadViewV1(
                INSTRUMENT,
                InstrumentStatus.ACTIVE,
                InstrumentAvailability.TRADABLE,
                Long.valueOf(0L),
                0L,
                true,
                false,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.FALSE,
                false)));
  }

  private static CashTradingOrderReadViewV1 orders(
      CashTradingObservationV1 observation, String accountId) {
    return new CashTradingOrderReadViewV1(
        observation,
        accountId,
        null,
        null,
        Collections.<CashTradingOrderReadViewV1.SummaryV1>emptyList(),
        Collections.<CashTradingOrderReadViewV1.SummaryV1>emptyList());
  }

  private static RustCashTradingReadPortV1.RiskWithCircuitBreakersV1 risk(
      CashTradingObservationV1 observation) {
    return new RustCashTradingReadPortV1.RiskWithCircuitBreakersV1(
        observation,
        StockRiskResultV1.unavailable(StockRiskReasonCodeV1.MISSING_MARK),
        Collections.singletonList(evidence()));
  }

  private static CircuitBreakerEvidenceV1 evidence() {
    return new CircuitBreakerEvidenceV1(
        INSTRUMENT,
        7L,
        2L,
        1,
        CircuitBreakerEvidenceV1.RETAIL_POLICY_ID,
        1,
        6_000_000L,
        3,
        20,
        3L,
        12_000_000L,
        25_000_000L,
        3L,
        0L,
        1L,
        0L,
        100_000L,
        99_000L,
        101_000L,
        100_000L,
        100_000L,
        0,
        0L,
        -1L,
        -1L,
        -1L,
        -1L,
        false,
        false,
        false,
        CircuitBreakerModeV1.NORMAL);
  }
}
