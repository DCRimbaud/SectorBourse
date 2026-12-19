/*
 * 测试职责：用真实 committed fill 链测量 ACCOUNTS 与 MARKET 的展开/紧凑容量及完整编解码耗时。
 * 边界：只在测试进程构造确定性现金成交，不读取游戏、正式存档或生产行情。
 * 失败语义：任一订单未成交、快照闭包失败或 round-trip 不一致时立即失败，不发布伪基准。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeCashOrderSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;

/** 多笔真实成交历史的保存容量夹具。 */
public final class SaveCapacityFillHistoryFixture {
  private static final String RUNTIME_ID = "save-capacity-fill-runtime";
  private static final int WARMUP_ITERATIONS = 2;
  private static final int MEASURED_ITERATIONS = 5;

  private SaveCapacityFillHistoryFixture() {}

  /** 构造指定成交笔数的闭合 runtime 并测量六域编码、紧凑 MARKET/ACCOUNTS 与 round-trip。 */
  public static Result measure(int fillCount) {
    if (fillCount <= 0) {
      throw new IllegalArgumentException("fillCount must be positive");
    }
    Materialized materialized = materialize(fillCount);
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encode(materialized.runtime, materialized.journal);
    CoreSessionRuntimeSnapshotV1 decoded = CoreSessionRuntimeStateStoreMapper.decode(parts);
    if (!materialized.runtime.equals(decoded)) {
      throw new IllegalStateException("multi-fill capacity fixture did not round trip");
    }
    String accounts = parts.get(GenerationDomain.ACCOUNTS);
    String market = parts.get(GenerationDomain.MARKET);
    String expandedAccounts = expandCompactPayload(accounts);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(materialized.runtime.ledger());
    RuntimeFillPortfolioSnapshotV1 portfolio = materialized.runtime.fillPortfolio();
    String expandedMarketV2 =
        RuntimeFillPortfolioSnapshotCodec.encodeReferenced(portfolio, transactionIndex);
    String compactMarketV3 =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactReferenced(portfolio, transactionIndex);
    String expandedMarketV4 =
        RuntimeFillPortfolioSnapshotCodec.encodeDeltaReferenced(portfolio, transactionIndex);
    String compactMarketV4 =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactDeltaReferenced(portfolio, transactionIndex);
    if (!market.equals(compactMarketV4) || !expandedMarketV4.equals(expandCompactPayload(market))) {
      throw new IllegalStateException("production MARKET part did not use the measured v4 carrier");
    }
    long encodeNanos = measureEncodeNanos(materialized.runtime, materialized.journal);
    long decodeNanos = measureDecodeNanos(parts);
    long partsTotalJavaChars = 0L;
    for (String part : parts.values()) {
      partsTotalJavaChars = Math.addExact(partsTotalJavaChars, part.length());
    }
    return new Result(
        fillCount,
        expandedAccounts.length(),
        accounts.length(),
        expandedMarketV2.length(),
        compactMarketV3.length(),
        expandedMarketV4.length(),
        market.length(),
        partsTotalJavaChars,
        encodeNanos,
        decodeNanos);
  }

  /** 测量生产 sealed v5 载体在无裁剪和指定近期预算下的严格往返、体积与耗时。 */
  public static SealedResult measureSealed(int fillCount, int retainedStatesPerLane) {
    Materialized materialized = materialize(fillCount);
    CoreSessionRuntimeSealedSnapshotV1 sealed =
        CoreSessionRuntimeSealedSnapshotV1.fromFull(materialized.runtime, retainedStatesPerLane);
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encodeSealed(sealed, materialized.journal);
    CoreSessionRuntimeStateStoreMapper.DecodedStoredRuntimeParts decoded =
        CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(parts);
    if (decoded.marketEncodingVersion() != 5 || !sealed.equals(decoded.snapshot())) {
      throw new IllegalStateException("sealed v5 production fixture did not round trip");
    }
    long encodeNanos = measureSealedEncodeNanos(sealed, materialized.journal);
    long decodeNanos = measureStoredDecodeNanos(parts);
    long partsTotalJavaChars = 0L;
    for (String part : parts.values()) {
      partsTotalJavaChars = Math.addExact(partsTotalJavaChars, part.length());
    }
    return new SealedResult(
        fillCount,
        retainedStatesPerLane,
        sealed.fillPortfolio().primary().retainedHistory().size(),
        sealed.fillPortfolio().primary().retainedRecords().size(),
        sealed.fillPortfolio().primary().archivedRecords().size(),
        sealed.fillPortfolio().primary().displayHistory().size(),
        parts.get(GenerationDomain.MARKET).length(),
        partsTotalJavaChars,
        encodeNanos,
        decodeNanos);
  }

  private static Materialized materialize(int fillCount) {
    OrderReservationPolicyV1 policy = capacityPolicy();
    CashOrderTestFixture fixture = new CashOrderTestFixture(policy);
    fixture.seedCash(10_000_000L);
    for (int index = 0; index < fillCount; index++) {
      long createdMoment = index;
      OrderResultV1 submitted =
          fixture.application.submit(
              fixture.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "capacity-order-%04d", index),
                  createdMoment));
      if (!submitted.orderView().isPresent()) {
        throw new IllegalStateException("capacity fixture order was not accepted at " + index);
      }
      OrderV2 order = submitted.orderView().get().order();
      OrderResultV1 filled =
          fixture.application.processTick(
              fixture.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "capacity-fill-%04d", index)));
      if (!filled.orderView().isPresent()
          || filled.orderView().get().order().status() != OrderStatus.COMPLETED) {
        throw new IllegalStateException(
            "capacity fixture fill did not complete at "
                + index
                + " status="
                + filled.status()
                + " reason="
                + filled.reasonCode().orElse(null));
      }
    }
    RuntimeFillSnapshotV1 fills = fixture.fillRuntime.captureSnapshot();
    if (fills.records().size() != fillCount || fills.marketHistory().size() != fillCount * 2 + 1) {
      throw new IllegalStateException("capacity fixture fill history is incomplete");
    }
    RuntimeFillPortfolioSnapshotV1 portfolio =
        new RuntimeFillPortfolioSnapshotV1(
            CashOrderTestFixture.INSTRUMENT_ID,
            Collections.singletonMap(CashOrderTestFixture.INSTRUMENT_ID, fills));
    RuntimeCashOrderSnapshotV1 orders = fixture.orders.captureSnapshot();
    CoreSessionRuntimeSnapshotV1 runtime =
        new CoreSessionRuntimeSnapshotV1(
            RUNTIME_ID,
            CashOrderTestFixture.GENERATION_ID,
            Arrays.asList("ledger", "positions", "orders", "fills"),
            repeat('a'),
            fixture.fillRuntime.impactTransitionPolicy().get(),
            policy,
            fixture.ledger.captureSnapshot(),
            fixture.lotStore.captureSnapshot(),
            orders,
            portfolio);
    String journal =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "save-capacity-fill-opening", Collections.emptyList())));
    return new Materialized(runtime, journal);
  }

  private static String expandCompactPayload(String part) {
    Map<String, Object> root = StrictJson.parseObject(part);
    Object payload = root.get("payload");
    if (payload == null) {
      return part;
    }
    if (!(payload instanceof String)) {
      throw new IllegalStateException("compact payload is not a string");
    }
    return PersistentTextCompressionV1.decode((String) payload);
  }

  private static long measureEncodeNanos(CoreSessionRuntimeSnapshotV1 runtime, String journal) {
    for (int index = 0; index < WARMUP_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.encode(runtime, journal);
    }
    long started = System.nanoTime();
    for (int index = 0; index < MEASURED_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.encode(runtime, journal);
    }
    return (System.nanoTime() - started) / MEASURED_ITERATIONS;
  }

  private static long measureDecodeNanos(Map<GenerationDomain, String> parts) {
    for (int index = 0; index < WARMUP_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.decode(parts);
    }
    long started = System.nanoTime();
    for (int index = 0; index < MEASURED_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.decode(parts);
    }
    return (System.nanoTime() - started) / MEASURED_ITERATIONS;
  }

  private static long measureSealedEncodeNanos(
      CoreSessionRuntimeSealedSnapshotV1 sealed, String journal) {
    for (int index = 0; index < WARMUP_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.encodeSealed(sealed, journal);
    }
    long started = System.nanoTime();
    for (int index = 0; index < MEASURED_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.encodeSealed(sealed, journal);
    }
    return (System.nanoTime() - started) / MEASURED_ITERATIONS;
  }

  private static long measureStoredDecodeNanos(Map<GenerationDomain, String> parts) {
    for (int index = 0; index < WARMUP_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(parts);
    }
    long started = System.nanoTime();
    for (int index = 0; index < MEASURED_ITERATIONS; index++) {
      CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(parts);
    }
    return (System.nanoTime() - started) / MEASURED_ITERATIONS;
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static OrderReservationPolicyV1 capacityPolicy() {
    return new OrderReservationPolicyV1(
        "save-capacity-fill-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class Materialized {
    private final CoreSessionRuntimeSnapshotV1 runtime;
    private final String journal;

    private Materialized(CoreSessionRuntimeSnapshotV1 runtime, String journal) {
      this.runtime = runtime;
      this.journal = journal;
    }
  }

  /** 一轮多 fill 容量测量结果。 */
  public static final class Result {
    private final int fillCount;
    private final int accountsExpandedJavaChars;
    private final int accountsCompactJavaChars;
    private final int marketExpandedJavaChars;
    private final int marketLegacyCompactJavaChars;
    private final int marketDeltaExpandedJavaChars;
    private final int marketCompactJavaChars;
    private final long partsTotalJavaChars;
    private final long encodeNanos;
    private final long decodeNanos;

    private Result(
        int fillCount,
        int accountsExpandedJavaChars,
        int accountsCompactJavaChars,
        int marketExpandedJavaChars,
        int marketLegacyCompactJavaChars,
        int marketDeltaExpandedJavaChars,
        int marketCompactJavaChars,
        long partsTotalJavaChars,
        long encodeNanos,
        long decodeNanos) {
      this.fillCount = fillCount;
      this.accountsExpandedJavaChars = accountsExpandedJavaChars;
      this.accountsCompactJavaChars = accountsCompactJavaChars;
      this.marketExpandedJavaChars = marketExpandedJavaChars;
      this.marketLegacyCompactJavaChars = marketLegacyCompactJavaChars;
      this.marketDeltaExpandedJavaChars = marketDeltaExpandedJavaChars;
      this.marketCompactJavaChars = marketCompactJavaChars;
      this.partsTotalJavaChars = partsTotalJavaChars;
      this.encodeNanos = encodeNanos;
      this.decodeNanos = decodeNanos;
    }

    public int fillCount() {
      return fillCount;
    }

    public int accountsExpandedJavaChars() {
      return accountsExpandedJavaChars;
    }

    public int accountsCompactJavaChars() {
      return accountsCompactJavaChars;
    }

    public int marketExpandedJavaChars() {
      return marketExpandedJavaChars;
    }

    public int marketLegacyCompactJavaChars() {
      return marketLegacyCompactJavaChars;
    }

    public int marketDeltaExpandedJavaChars() {
      return marketDeltaExpandedJavaChars;
    }

    public int marketCompactJavaChars() {
      return marketCompactJavaChars;
    }

    public long partsTotalJavaChars() {
      return partsTotalJavaChars;
    }

    public long encodeNanos() {
      return encodeNanos;
    }

    public long decodeNanos() {
      return decodeNanos;
    }
  }

  /** 一轮生产 sealed v5 容量测量结果。 */
  public static final class SealedResult {
    private final int fillCount;
    private final int retainedStatesPerLaneBudget;
    private final int retainedHistoryStates;
    private final int retainedRecords;
    private final int archivedRecords;
    private final int displayHistorySamples;
    private final int marketJavaChars;
    private final long partsTotalJavaChars;
    private final long encodeNanos;
    private final long decodeNanos;

    private SealedResult(
        int fillCount,
        int retainedStatesPerLaneBudget,
        int retainedHistoryStates,
        int retainedRecords,
        int archivedRecords,
        int displayHistorySamples,
        int marketJavaChars,
        long partsTotalJavaChars,
        long encodeNanos,
        long decodeNanos) {
      this.fillCount = fillCount;
      this.retainedStatesPerLaneBudget = retainedStatesPerLaneBudget;
      this.retainedHistoryStates = retainedHistoryStates;
      this.retainedRecords = retainedRecords;
      this.archivedRecords = archivedRecords;
      this.displayHistorySamples = displayHistorySamples;
      this.marketJavaChars = marketJavaChars;
      this.partsTotalJavaChars = partsTotalJavaChars;
      this.encodeNanos = encodeNanos;
      this.decodeNanos = decodeNanos;
    }

    /** 返回真实 committed fill 数。 */
    public int fillCount() {
      return fillCount;
    }

    /** 返回每 lane 近期状态预算。 */
    public int retainedStatesPerLaneBudget() {
      return retainedStatesPerLaneBudget;
    }

    /** 返回保留的近期完整市场状态数。 */
    public int retainedHistoryStates() {
      return retainedHistoryStates;
    }

    /** 返回保留的近期完整成交记录数。 */
    public int retainedRecords() {
      return retainedRecords;
    }

    /** 返回旧前缀归档封条数。 */
    public int archivedRecords() {
      return archivedRecords;
    }

    /** 返回独立保存的展示价格样本数。 */
    public int displayHistorySamples() {
      return displayHistorySamples;
    }

    /** 返回 MARKET 域最终字符数。 */
    public int marketJavaChars() {
      return marketJavaChars;
    }

    /** 返回六域总字符数。 */
    public long partsTotalJavaChars() {
      return partsTotalJavaChars;
    }

    /** 返回六域编码平均耗时。 */
    public long encodeNanos() {
      return encodeNanos;
    }

    /** 返回统一读路径平均解码耗时。 */
    public long decodeNanos() {
      return decodeNanos;
    }
  }
}
