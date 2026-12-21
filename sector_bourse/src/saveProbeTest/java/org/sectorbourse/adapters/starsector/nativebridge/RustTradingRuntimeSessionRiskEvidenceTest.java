/*
 * 测试职责：验证 ABI122 闭合快照与 ABI124 价格历史在终端会话中的薄映射、缓存和失败恢复。
 * 边界：使用内存 Transport 驱动真实客户端，不加载 native DLL，不启动游戏或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

class RustTradingRuntimeSessionRiskEvidenceTest {
  private static final String ACCOUNT_A = "acct-a";
  private static final String ACCOUNT_B = "acct-b";
  private static final String INSTRUMENT = "equity:test";
  private static final String RISK_POLICY = "stock-risk-retail-2x-v1";
  private static final String GENERATION = "0000000001";
  private static final String OBS_HASH = repeat('a');
  private static final String MARKET_HASH = repeat('b');

  @Test
  void mapsAbi122RustSummaryAndMarksWithoutRecomputingBusinessValues() {
    Fixture fixture = new Fixture(456L, 333L);

    TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot = fixture.session.readSnapshot(ACCOUNT_A);

    assertEquals(456L, snapshot.positionValueMinorUnits());
    assertEquals(333L, snapshot.availableToWithdrawMinorUnits());
    assertEquals(1_000L, snapshot.account().cashFree().minorUnits());
    assertEquals(9L, snapshot.observation().ledgerTick());
    assertEquals(Price.ofRaw(112L), snapshot.previousCleanMark(INSTRUMENT).orElseThrow());
    assertEquals(3, snapshot.recentCleanMarks(INSTRUMENT).size());
    assertEquals(114L, snapshot.recentCleanMarks(INSTRUMENT).get(2).raw());
    assertEquals("rev:0:" + OBS_HASH, fixture.session.committedRevisionKeyFor(snapshot, ACCOUNT_A));
    assertEquals("rev:0:" + OBS_HASH, fixture.session.committedRevisionKey(ACCOUNT_A));
    assertTrue(snapshot.riskResult().isPresent());
    assertEquals(1, fixture.transport.hostSnapshotCalls);
  }

  @Test
  void cachesOnlyTheSameAccountAndObservation() {
    Fixture fixture = new Fixture(0L, 0L);

    TradingRuntimeSessionV1.CommittedSnapshotV1 first = fixture.session.readSnapshot(ACCOUNT_A);
    TradingRuntimeSessionV1.CommittedSnapshotV1 repeated = fixture.session.readSnapshot(ACCOUNT_A);
    TradingRuntimeSessionV1.CommittedSnapshotV1 second = fixture.session.readSnapshot(ACCOUNT_B);
    TradingRuntimeSessionV1.CommittedSnapshotV1 switchedBack =
        fixture.session.readSnapshot(ACCOUNT_A);

    assertSame(first, repeated);
    assertEquals(ACCOUNT_A, first.account().accountId());
    assertEquals(ACCOUNT_B, second.account().accountId());
    assertNotSame(first, switchedBack);
    assertEquals(3, fixture.transport.hostSnapshotCalls);
  }

  @Test
  void pagesPriceHistoryThroughAbi124AndReadsEarlierSamplesByCursor() {
    Fixture fixture = new Fixture(0L, 0L);

    LiveRuntimeClientV1.HostRuntimePriceHistoryResultV1 latest =
        fixture.session.readPriceHistoryPage(INSTRUMENT, 2, null, null);
    LiveRuntimeClientV1.HostRuntimePriceHistoryResultV1 older =
        fixture.session.readPriceHistoryPage(INSTRUMENT, 2, Long.valueOf(2L), Long.valueOf(1L));
    List<CommittedPriceSampleV1> one = fixture.session.readPriceHistory(INSTRUMENT, 1);

    assertEquals(2, latest.samples().size());
    assertEquals(1L, latest.samples().get(0).dayId());
    assertEquals(6L, latest.samples().get(1).tick());
    assertEquals(118L, latest.samples().get(0).sessionHighRaw());
    assertEquals(104L, latest.samples().get(0).sessionLowRaw());
    assertEquals(0L, latest.samples().get(1).sessionHighRaw());
    assertEquals(1, older.samples().size());
    assertEquals(4L, older.samples().get(0).tick());
    assertEquals(1, one.size());
    assertEquals(6L, one.get(0).tick());
    assertEquals(3, fixture.transport.priceHistoryCalls);
    Map<String, Object> cursorRequest =
        StrictJson.parseObject(fixture.transport.priceHistoryRequests.get(1));
    assertEquals(2L, cursorRequest.get("beforeDayId"));
    assertEquals(1L, cursorRequest.get("beforeTick"));
    assertEquals(GENERATION, cursorRequest.get("expectedGeneration"));
    assertEquals(0L, cursorRequest.get("expectedSequence"));
  }

  @Test
  void unboundCompanyProjectionRemainsAbsentInReadSession() {
    Fixture fixture = new Fixture(0L, 0L);

    assertTrue(fixture.session.companyForInstrument(INSTRUMENT).isEmpty());
    assertTrue(fixture.session.companyNewsArchive().isEmpty());
    assertTrue(fixture.session.industryDisruptionLedger().isEmpty());
    assertEquals(1, fixture.transport.hostSnapshotCalls);
  }

  @Test
  void malformedResponseFailsClosedWithoutPoisoningObservationOrCache() {
    Fixture fixture = new Fixture(0L, 0L);
    fixture.transport.mismatchAccountOnce = true;

    assertThrows(RuntimeException.class, () -> fixture.session.readSnapshot(ACCOUNT_A));
    assertEquals(0L, fixture.client.observation().sequence());

    TradingRuntimeSessionV1.CommittedSnapshotV1 recovered = fixture.session.readSnapshot(ACCOUNT_A);
    assertEquals(ACCOUNT_A, recovered.account().accountId());
    assertEquals(2, fixture.transport.hostSnapshotCalls);
    assertEquals(0L, fixture.client.observation().sequence());
  }

  private static final class Fixture {
    private final FakeTransport transport;
    private final LiveRuntimeClientV1 client;
    private final RustTradingRuntimeSessionV1 session;

    private Fixture(long positionValueMinorUnits, long availableToWithdrawMinorUnits) {
      this.transport = new FakeTransport(positionValueMinorUnits, availableToWithdrawMinorUnits);
      this.client = LiveRuntimeClientV1.initialize("{}", transport.proxy());
      RustAuthoritativeCashSessionV1 cash =
          RustAuthoritativeCashSessionV1.wrapLiveRuntimeClient(client);
      this.session =
          new RustTradingRuntimeSessionV1(
              cash,
              ACCOUNT_A,
              SessionRuntimeIdentityV1.committedHost(GenerationId.of(1L), OBS_HASH),
              RISK_POLICY);
    }
  }

  private static final class FakeTransport implements java.lang.reflect.InvocationHandler {
    private final long positionValueMinorUnits;
    private final long availableToWithdrawMinorUnits;
    private int hostSnapshotCalls;
    private int priceHistoryCalls;
    private final List<String> snapshotRequests = new ArrayList<String>();
    private final List<String> priceHistoryRequests = new ArrayList<String>();
    private boolean mismatchAccountOnce;
    private long sequence;
    private String stateHash = OBS_HASH;

    private FakeTransport(long positionValueMinorUnits, long availableToWithdrawMinorUnits) {
      this.positionValueMinorUnits = positionValueMinorUnits;
      this.availableToWithdrawMinorUnits = availableToWithdrawMinorUnits;
    }

    private LiveRuntimeClientV1.Transport proxy() {
      return (LiveRuntimeClientV1.Transport)
          Proxy.newProxyInstance(
              RustTradingRuntimeSessionRiskEvidenceTest.class.getClassLoader(),
              new Class<?>[] {LiveRuntimeClientV1.Transport.class},
              this);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] arguments) {
      switch (method.getName()) {
        case "initialize":
          return envelope("INITIALIZED", null);
        case "readHostRuntimeSnapshot":
          hostSnapshotCalls++;
          snapshotRequests.add((String) arguments[1]);
          return snapshotResponse((String) arguments[1]);
        case "readHostRuntimePriceHistory":
          priceHistoryCalls++;
          priceHistoryRequests.add((String) arguments[1]);
          return priceHistoryResponse((String) arguments[1]);
        case "close":
          return envelope("CLOSED", null);
        case "toString":
          return "Abi122SessionFixture";
        case "hashCode":
          return Integer.valueOf(System.identityHashCode(proxy));
        case "equals":
          return Boolean.valueOf(proxy == arguments[0]);
        default:
          throw new UnsupportedOperationException(method.getName());
      }
    }

    private String snapshotResponse(String requestJson) {
      Map<String, Object> request = StrictJson.parseObject(requestJson);
      String requestedAccount = (String) request.get("accountId");
      String returnedAccount = mismatchAccountOnce ? ACCOUNT_B : requestedAccount;
      mismatchAccountOnce = false;
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("schemaVersion", Long.valueOf(1L));
      result.put("revisionKey", "rev:" + sequence + ":" + stateHash);
      result.put("campaignStartConfigurationJson", null);
      Map<String, Object> market = new LinkedHashMap<String, Object>();
      market.put("stateHash", MARKET_HASH);
      market.put("primaryInstrumentId", INSTRUMENT);
      market.put("lanes", Collections.singletonList(hostLane(INSTRUMENT)));
      result.put("market", market);
      result.put("previousCleanMarks", Collections.singletonMap(INSTRUMENT, Long.valueOf(112L)));
      result.put(
          "recentCleanMarks",
          Collections.singletonMap(
              INSTRUMENT,
              Arrays.asList(Long.valueOf(112L), Long.valueOf(113L), Long.valueOf(114L))));
      result.put("account", account(returnedAccount));
      result.put("orders", orders(returnedAccount));
      result.put("risk", risk());
      Map<String, Object> summary = new LinkedHashMap<String, Object>();
      summary.put("positionValueMinorUnits", Long.valueOf(positionValueMinorUnits));
      summary.put("availableToWithdrawMinorUnits", Long.valueOf(availableToWithdrawMinorUnits));
      result.put("accountSummary", summary);
      Map<String, Object> companies = new LinkedHashMap<String, Object>();
      companies.put("bound", Boolean.FALSE);
      companies.put("states", Collections.emptyList());
      companies.put("newsEntries", Collections.emptyList());
      companies.put("industryDisruption", null);
      result.put("companies", companies);
      return envelope("HOST_RUNTIME_SNAPSHOT", LiveRuntimeJsonWriteV1.write(result));
    }

    private String priceHistoryResponse(String requestJson) {
      Map<String, Object> request = StrictJson.parseObject(requestJson);
      String instrumentId = (String) request.get("instrumentId");
      int maximum = ((Long) request.get("maximumSamples")).intValue();
      boolean hasCursor = request.containsKey("beforeDayId");
      List<Map<String, Object>> samples = new ArrayList<Map<String, Object>>();
      if (hasCursor) {
        samples.add(sample(1L, 4L, 110L, 4L));
      } else {
        samples.add(sample(1L, 5L, 111L, 5L, 118L, 104L));
        samples.add(sample(1L, 6L, 112L, 6L));
      }
      while (samples.size() > maximum) {
        samples.remove(0);
      }
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("schemaVersion", Long.valueOf(1L));
      result.put("instrumentId", instrumentId);
      result.put("samples", samples);
      return envelope("HOST_RUNTIME_PRICE_HISTORY", LiveRuntimeJsonWriteV1.write(result));
    }

    private String envelope(String status, String resultJson) {
      String diagnosticCode = "REJECTED".equals(status) ? "\"SXB-LIVE-COMMAND-REJECTED\"" : "null";
      return "{\"status\":\""
          + status
          + "\",\"diagnosticCode\":"
          + diagnosticCode
          + ",\"diagnostic\":null,\"handleId\":1,\"sequence\":"
          + sequence
          + ",\"generation\":\""
          + GENERATION
          + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":9,\"stateHash\":\""
          + stateHash
          + "\",\"result\":"
          + (resultJson == null ? "null" : resultJson)
          + ",\"snapshotJson\":null}";
    }
  }

  private static Map<String, Object> hostLane(String instrumentId) {
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            instrumentId,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION,
            1L);
    List<Quantity> cumulative = new ArrayList<Quantity>();
    List<Quantity> budgets = new ArrayList<Quantity>();
    List<Quantity> consumed = new ArrayList<Quantity>();
    for (int index = 1; index <= 10; index++) {
      cumulative.add(Quantity.ofUnits(index * 100L));
      budgets.add(Quantity.ofUnits(100L));
      consumed.add(Quantity.ofUnits(0L));
    }
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            instrumentId,
            1L,
            GENERATION,
            1L,
            MARKET_HASH,
            "open-input",
            repeat('e'),
            Quantity.ofUnits(1_000L),
            10,
            1L,
            MARKET_HASH,
            cumulative,
            budgets,
            MARKET_HASH,
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(1_000L),
            Quantity.ofUnits(0L),
            consumed,
            6L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            instrumentId,
            5L,
            1L,
            GENERATION,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_000L),
            Price.ofRaw(101_000L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(10_000L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(1_000L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1_000L),
            Quantity.ofUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            1L,
            impact.impactStateHash(),
            1L,
            MARKET_HASH,
            MARKET_HASH,
            "open-input",
            repeat('e'),
            "liquidity-input",
            repeat('f'),
            1L);
    FillStagedCommitMarketStateV1 state =
        new FillStagedCommitMarketStateV1(
            snapshot,
            day,
            impact,
            InstrumentStatus.ACTIVE,
            InstrumentAvailability.TRADABLE,
            snapshot.cleanMark());
    Map<String, Object> lane = new LinkedHashMap<String, Object>();
    lane.put("instrumentId", instrumentId);
    lane.put("instrumentStatus", state.instrumentStatus().name());
    lane.put("availability", state.availability().name());
    lane.put("executablePriceRaw", Long.valueOf(state.executablePrice().raw()));
    lane.put("snapshot", liquiditySnapshot(snapshot));
    lane.put("dayState", liquidityDayState(day));
    lane.put("impactState", impactState(impact));
    return lane;
  }

  private static Map<String, Object> liquiditySnapshot(LiquiditySnapshot value) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schemaVersion", Long.valueOf(value.schemaVersion()));
    result.put("canonicalEncodingVersion", Long.valueOf(value.canonicalEncodingVersion()));
    result.put("instrumentId", value.instrumentId());
    result.put("tick", Long.valueOf(value.tick()));
    result.put("dayId", Long.valueOf(value.dayId()));
    result.put("generationId", value.generationId());
    result.put("cleanMarkRaw", Long.valueOf(value.cleanMark().raw()));
    result.put("bidRaw", Long.valueOf(value.bid().raw()));
    result.put("askRaw", Long.valueOf(value.ask().raw()));
    result.put("spreadBps", Long.valueOf(value.spreadBps().minorUnits()));
    result.put("effectiveSpreadBps", Long.valueOf(value.effectiveSpreadBps().minorUnits()));
    result.put("lotSizeUnits", Long.valueOf(value.lotSizeUnits().units()));
    result.put("baseVolumeAtOpenUnits", Long.valueOf(value.baseVolumeAtOpen().units()));
    result.put("tickBudgetUnits", Long.valueOf(value.tickBudget().units()));
    result.put("dailyPlayerBudgetUnits", Long.valueOf(value.dailyPlayerBudget().units()));
    result.put("dailyPlayerConsumedUnits", Long.valueOf(value.dailyPlayerConsumed().units()));
    result.put("permanentImpact", Long.valueOf(value.permanentImpact().minorUnits()));
    result.put("temporaryImpactCapBps", Long.valueOf(value.temporaryImpactCapBps().minorUnits()));
    result.put("permanentImpactCapBps", Long.valueOf(value.permanentImpactCapBps().minorUnits()));
    result.put("inventoryPressureBps", Long.valueOf(value.inventoryPressureBps().minorUnits()));
    result.put(
        "inventoryPressureCapBps", Long.valueOf(value.inventoryPressureCapBps().minorUnits()));
    result.put("impactStateVersion", Long.valueOf(value.impactStateVersion()));
    result.put("impactStateHash", value.impactStateHash());
    result.put("liquidityPolicyVersion", Long.valueOf(value.liquidityPolicyVersion()));
    result.put("liquidityPolicyHash", value.liquidityPolicyHash());
    result.put("marketBaseSnapshotHash", value.marketBaseSnapshotHash());
    result.put("participantOpenInputId", value.participantOpenInputId());
    result.put("participantOpenInputHash", value.participantOpenInputHash());
    result.put("participantLiquidityInputId", value.participantLiquidityInputId());
    result.put("participantLiquidityInputHash", value.participantLiquidityInputHash());
    result.put("stateVersion", Long.valueOf(value.stateVersion()));
    return result;
  }

  private static Map<String, Object> liquidityDayState(LiquidityDayState value) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schemaVersion", Long.valueOf(value.schemaVersion()));
    result.put("canonicalEncodingVersion", Long.valueOf(value.canonicalEncodingVersion()));
    result.put("instrumentId", value.instrumentId());
    result.put("dayId", Long.valueOf(value.dayId()));
    result.put("generationId", value.generationId());
    result.put("liquidityPolicyVersion", Long.valueOf(value.liquidityPolicyVersion()));
    result.put("liquidityPolicyHash", value.liquidityPolicyHash());
    result.put("participantOpenInputId", value.participantOpenInputId());
    result.put("participantOpenInputHash", value.participantOpenInputHash());
    result.put("baseVolumeAtOpenUnits", Long.valueOf(value.baseVolumeAtOpen().units()));
    result.put("ticksPerDay", Long.valueOf(value.ticksPerDay()));
    result.put("tickAllocationPolicyVersion", Long.valueOf(value.tickAllocationPolicyVersion()));
    result.put("tickAllocationPolicyHash", value.tickAllocationPolicyHash());
    result.put("tickCumulativeBudgetUnits", quantities(value.tickCumulativeBudget()));
    result.put("tickBudgetUnits", quantities(value.tickBudget()));
    result.put("tickAllocationCurveHash", value.tickAllocationCurveHash());
    result.put(
        "effectivePlayerParticipationPpm",
        Long.valueOf(value.effectivePlayerParticipationPpm().ppm()));
    result.put("dailyPlayerBudgetUnits", Long.valueOf(value.dailyPlayerBudget().units()));
    result.put("dailyPlayerConsumedUnits", Long.valueOf(value.dailyPlayerConsumed().units()));
    result.put("tickConsumedUnits", quantities(value.tickConsumed()));
    result.put("tickCursor", Long.valueOf(value.tickCursor()));
    result.put("lastCommittedFillSeq", Long.valueOf(value.lastCommittedFillSeq()));
    result.put("stateVersion", Long.valueOf(value.stateVersion()));
    return result;
  }

  private static Map<String, Object> impactState(ImpactState value) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("schemaVersion", Long.valueOf(value.schemaVersion()));
    result.put("canonicalEncodingVersion", Long.valueOf(value.canonicalEncodingVersion()));
    result.put("instrumentId", value.instrumentId());
    result.put("permanentImpact", Long.valueOf(value.permanentImpact().minorUnits()));
    result.put("permanentImpactCapBps", Long.valueOf(value.permanentImpactCapBps().minorUnits()));
    result.put("inventoryPressureBps", Long.valueOf(value.inventoryPressureBps().minorUnits()));
    result.put(
        "inventoryPressureCapBps", Long.valueOf(value.inventoryPressureCapBps().minorUnits()));
    result.put("lastPressureInputHash", value.lastPressureInputHash().orElse(null));
    result.put("lastPressureFillId", value.lastPressureFillId().orElse(null));
    result.put("lastDecayTick", Long.valueOf(value.lastDecayTick()));
    result.put("lastFillSeq", Long.valueOf(value.lastFillSeq()));
    result.put("mathAlgorithmVersion", value.mathAlgorithmVersion());
    result.put("stateVersion", Long.valueOf(value.stateVersion()));
    return result;
  }

  private static List<Long> quantities(List<Quantity> values) {
    List<Long> result = new ArrayList<Long>(values.size());
    for (Quantity value : values) {
      result.add(Long.valueOf(value.units()));
    }
    return result;
  }

  private static Map<String, Object> account(String accountId) {
    Map<String, Object> cash = new LinkedHashMap<String, Object>();
    cash.put("freeMinorUnits", Long.valueOf(1_000L));
    cash.put("reservedOrderMinorUnits", Long.valueOf(0L));
    cash.put("restrictedShortMinorUnits", Long.valueOf(0L));
    cash.put("settlementHoldbackMinorUnits", Long.valueOf(0L));
    cash.put("payableReserveMinorUnits", Long.valueOf(0L));
    cash.put("totalMinorUnits", Long.valueOf(1_000L));
    cash.put("ledgerVersion", Long.valueOf(7L));
    cash.put("ledgerHash", OBS_HASH);
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("accountId", accountId);
    result.put("cash", cash);
    result.put("positions", Collections.emptyList());
    result.put("openReservations", Collections.emptyList());
    result.put("recentFills", Collections.emptyList());
    result.put("recentLedgerEvents", Collections.emptyList());
    Map<String, Object> realized = new LinkedHashMap<String, Object>();
    realized.put("available", Boolean.FALSE);
    realized.put("valueMinorUnits", null);
    realized.put("source", "TEST");
    realized.put("unavailableReason", "UNAVAILABLE");
    result.put("realizedPnl", realized);
    Map<String, Object> unrealized = new LinkedHashMap<String, Object>();
    unrealized.put("positions", Collections.emptyList());
    unrealized.put("totalUnrealizedPnlMinorUnits", null);
    unrealized.put("totalCostBasisMinorUnits", null);
    unrealized.put("direction", "UNAVAILABLE");
    unrealized.put("complete", Boolean.FALSE);
    unrealized.put("returnPercentText", "-");
    result.put("unrealizedPnlSummary", unrealized);
    result.put("lifecycleTerminalStatuses", Collections.emptyList());
    Map<String, Object> evidence = new LinkedHashMap<String, Object>();
    evidence.put("source", "COMMITTED_LIVE_RUNTIME_STATE_HASH");
    evidence.put("snapshotStateHash", OBS_HASH);
    result.put("evidence", evidence);
    return result;
  }

  private static Map<String, Object> orders(String accountId) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("accountId", accountId);
    result.put("instrumentId", null);
    result.put("orderId", null);
    result.put("scope", "ALL");
    result.put("orders", Collections.emptyList());
    return result;
  }

  private static Map<String, Object> risk() {
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    Map<String, Object> borrow = new LinkedHashMap<String, Object>();
    borrow.put("pools", Collections.emptyList());
    borrow.put("contracts", Collections.emptyList());
    borrow.put("recalledContractCount", Long.valueOf(0L));
    borrow.put("buyInRequiredContractCount", Long.valueOf(0L));
    borrow.put("borrowDataUnavailable", Boolean.FALSE);
    Map<String, Object> projection = new LinkedHashMap<String, Object>();
    projection.put("riskPositionOrder", Collections.emptyList());
    projection.put("borrow", borrow);
    projection.put("activeRiskOrderCount", Long.valueOf(0L));
    Map<String, Object> view = new LinkedHashMap<String, Object>();
    view.put("evaluationStatus", "UNAVAILABLE");
    view.put("riskStatus", null);
    view.put("reasonCode", "MISSING_MARK");
    view.put("riskPolicyId", policy.policyId());
    view.put("riskPolicyHash", policy.policyHash());
    view.put("snapshot", null);
    view.put("riskAccountProjection", projection);
    view.put("circuitBreakers", Collections.singletonList(circuitBreaker()));
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("available", Boolean.FALSE);
    result.put("view", view);
    return result;
  }

  private static Map<String, Object> circuitBreaker() {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    value.put("instrumentId", INSTRUMENT);
    value.put("evaluationDay", Long.valueOf(1L));
    value.put("evaluationTick", Long.valueOf(5L));
    value.put("stateSchemaVersion", Long.valueOf(1L));
    value.put("policyId", "circuit-breaker-retail-v1");
    value.put("policySchemaVersion", Long.valueOf(1L));
    value.put("abnormalTickMoveBpsRaw", Long.valueOf(300L));
    value.put("volatilityMultiple", Long.valueOf(3L));
    value.put("volatilityLookbackTicks", Long.valueOf(20L));
    value.put("pauseTicks", Long.valueOf(2L));
    value.put("dailyLimitMoveBpsRaw", Long.valueOf(500L));
    value.put("multiDayLimitMoveBpsRaw", Long.valueOf(1000L));
    value.put("cooldownDays", Long.valueOf(2L));
    value.put("lastTick", null);
    value.put("lastDay", null);
    value.put("lastAcceptedTick", null);
    value.put("lastAcceptedRiskPriceRaw", null);
    value.put("lastAcceptedBidRaw", null);
    value.put("lastAcceptedAskRaw", null);
    value.put("lastObservedPriceRaw", null);
    value.put("currentDayReferencePriceRaw", null);
    value.put("recentMoveSampleCount", Long.valueOf(0L));
    value.put("recentNormalVolatilityBpsRaw", Long.valueOf(0L));
    value.put("latestRecentMoveBpsRaw", null);
    value.put("pausedUntilTick", null);
    value.put("dailyLimitDay", null);
    value.put("cooldownUntilDay", null);
    value.put("currentlyPaused", Boolean.FALSE);
    value.put("currentlyDailyLimited", Boolean.FALSE);
    value.put("currentlyInCooldown", Boolean.FALSE);
    value.put("currentMode", "NORMAL");
    return value;
  }

  private static Map<String, Object> sample(
      long dayId, long tick, long priceRaw, long activityVolume) {
    return sample(dayId, tick, priceRaw, activityVolume, 0L, 0L);
  }

  private static Map<String, Object> sample(
      long dayId,
      long tick,
      long priceRaw,
      long activityVolume,
      long sessionHighRaw,
      long sessionLowRaw) {
    Map<String, Object> sample = new LinkedHashMap<String, Object>();
    sample.put("dayId", Long.valueOf(dayId));
    sample.put("tick", Long.valueOf(tick));
    sample.put("priceRaw", Long.valueOf(priceRaw));
    sample.put("marketActivityVolumeUnits", Long.valueOf(activityVolume));
    sample.put("sessionHighRaw", sessionHighRaw > 0L ? Long.valueOf(sessionHighRaw) : null);
    sample.put("sessionLowRaw", sessionLowRaw > 0L ? Long.valueOf(sessionLowRaw) : null);
    return sample;
  }

  private static String repeat(char value) {
    char[] chars = new char[64];
    Arrays.fill(chars, value);
    return new String(chars);
  }
}
