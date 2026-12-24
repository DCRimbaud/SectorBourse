/*
 * 职责：把 ABI122 单一 committed 宿主快照与 ABI124 分页价格历史映射成终端只读会话。
 * 边界：Java 只接收 Rust 已验证的闭合 DTO，不计算持仓市值、可提现金额、历史窗口或业务闭包。
 * 线程/生命周期：全部读取由 Rust live handle 的 owner 线程执行；关闭只关闭底层句柄。
 * 失败语义：缺失账户、代际围栏或协议字段不闭合时 fail closed，不构造部分读取模型。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeRevisionPortV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.diagnostics.RuntimeJniStageV1;

/** Rust ABI122/124 驱动的终端只读会话。 */
public final class RustTradingRuntimeSessionV1
    implements TradingRuntimeSessionV1, TradingRuntimeRevisionPortV1, AutoCloseable {
  private static final Logger LOG = Logger.getLogger(RustTradingRuntimeSessionV1.class);

  private final RustAuthoritativeCashSessionV1 cashSession;
  private final LiveRuntimeDomainAdapterV1 client;
  private final String accountId;
  private final GenerationId generationId;
  private final String riskPolicyId;

  private LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 cachedHostSnapshot;
  private String cachedHostSnapshotAccountId;
  private TradingRuntimeSessionV1.CommittedSnapshotV1 cachedSnapshot;
  private String cachedSnapshotAccountId;

  /**
   * 创建绑定单一 Rust 权威现金会话和账户的终端只读会话。
   *
   * @param cashSession Rust 权威现金会话
   * @param accountId 终端账户身份
   * @param generationId Rust committed observation 的 generation 围栏
   * @param riskPolicyId Rust 风险策略身份
   */
  public RustTradingRuntimeSessionV1(
      RustAuthoritativeCashSessionV1 cashSession,
      String accountId,
      GenerationId generationId,
      String riskPolicyId) {
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.client = cashSession.liveRuntimeClient();
    this.accountId = requireText(accountId, "accountId");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.riskPolicyId = requireText(riskPolicyId, "riskPolicyId");
  }

  /** 返回底层 Rust 现金会话，供交易命令组合根复用。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The composition root owns this live handle and must use the same owner thread.")
  public RustCashTradingReadPortV1 cashSession() {
    return cashSession;
  }

  @Override
  public String committedRevisionKey(String requestedAccountId) {
    return readHostSnapshot(requireText(requestedAccountId, "accountId")).revisionKey();
  }

  @Override
  public TradingRuntimeSessionV1.CommittedSnapshotV1 readSnapshot(String requestedAccountId) {
    String requiredAccountId = requireText(requestedAccountId, "accountId");
    LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 host =
        readHostSnapshot(requiredAccountId);
    if (cachedSnapshot != null
        && requiredAccountId.equals(cachedSnapshotAccountId)
        && cachedSnapshot.observation().equals(host.account().observation())
        && cachedSnapshot.revisionKey().equals(host.revisionKey())) {
      return cachedSnapshot;
    }
    RustCashTradingReadPortV1.RiskWithCircuitBreakersV1 risk =
        cashSession.mapHostRuntimeRisk(requiredAccountId, riskPolicyId, host);
    TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot =
        new TradingRuntimeSessionV1.CommittedSnapshotV1(
            host.account().observation(),
            host.revisionKey(),
            host.account(),
            host.orders(),
            host.markets(),
            host.primary(),
            host.previousCleanMarks(),
            host.recentCleanMarks(),
            Optional.ofNullable(risk.riskResult()),
            risk.circuitBreakers(),
            host.positionValueMinorUnits(),
            host.availableToWithdrawMinorUnits(),
            host.observation().operationId().orElse(null),
            host.observation().attemptId().orElse(null));
    cachedSnapshot = snapshot;
    cachedSnapshotAccountId = requiredAccountId;
    return snapshot;
  }

  @Override
  public Optional<MonthlyReportDividendClaimV1> claimMonthlyReportDividendIncome(
      long gameDay,
      boolean monthBoundaryObserved,
      String accountId,
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument) {
    return Optional.of(
        cashSession.claimMonthlyReportDividendIncome(
            gameDay,
            monthBoundaryObserved,
            accountId,
            signedUnitsByInstrument,
            cleanMarksByInstrument));
  }

  /**
   * 分页读取 Rust 持久价格历史；排序、游标定位和完整性均由 Rust 负责。
   *
   * @param instrumentId 标的身份
   * @param maximumSamples 本页最大样本数
   * @param beforeDayId 可选排他游标日
   * @param beforeTick 可选排他游标 tick
   * @return 单页历史结果及其 observation
   */
  public LiveRuntimeDomainAdapterV1.HostRuntimePriceHistoryResultV1 readPriceHistoryPage(
      String instrumentId, int maximumSamples, Long beforeDayId, Long beforeTick) {
    return readStage(
        "MKT",
        () ->
            client.readHostRuntimePriceHistory(
                instrumentId, maximumSamples, beforeDayId, beforeTick));
  }

  @Override
  public List<CommittedPriceSampleV1> readPriceHistory(String instrumentId, int maximumSamples) {
    return readPriceHistoryPage(instrumentId, maximumSamples, null, null).samples();
  }

  @Override
  public OptionalLong ledgerTick() {
    return OptionalLong.of(cashSession.observation().ledgerTick());
  }

  @Override
  public List<StockBorrowPoolViewV1> readBorrowPools(
      String requestedAccountId, String instrumentId) {
    return cashSession.readBorrowPools(requestedAccountId, instrumentId);
  }

  @Override
  public StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    return cashSession.previewOpenShort(command);
  }

  /** 读取指定账户的商品 book；非 Rust 权威会话直接 fail closed。 */
  public LiveRuntimeDomainAdapterV1.CommodityBookViewV1 commodityBook(
      String requestedAccountId, String contractInstrumentId) {
    return cashSession.commodityBook(requestedAccountId, contractInstrumentId);
  }

  @Override
  public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
    return readHostSnapshot(accountId).companyForInstrument(instrumentId);
  }

  @Override
  public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return readHostSnapshot(accountId).companyNewsArchive();
  }

  @Override
  public Optional<CompanyValuationReadViewV1> companyValuation(CompanyValuationQueryV1 query) {
    return Optional.of(cashSession.readCompanyValuation(query));
  }

  @Override
  public Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(
      String requestedAccountId, String borrowInstrumentId) {
    return cashSession.readRiskAccountProjection(
        requestedAccountId, riskPolicyId, borrowInstrumentId);
  }

  @Override
  public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
    return readHostSnapshot(accountId).industryDisruptionLedger();
  }

  /** 返回当前已提交市场 owner 的每交易日 tick 数。 */
  int ticksPerDay() {
    return readSnapshot(accountId)
        .primaryMarket()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "committed market snapshot does not contain a primary lane"))
        .dayState()
        .ticksPerDay();
  }

  @Override
  public boolean isClosed() {
    return cashSession.isClosed();
  }

  @Override
  public void close() {
    cashSession.close();
  }

  private LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 readHostSnapshot(
      String requestedAccountId) {
    LiveRuntimeDomainAdapterV1.ObservationV1 current = client.observation();
    if (cachedHostSnapshot != null
        && requestedAccountId.equals(cachedHostSnapshotAccountId)
        && current.equals(cachedHostSnapshot.observation())) {
      return cachedHostSnapshot;
    }
    LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 host =
        readStage("OBS", () -> client.readHostRuntimeSnapshot(requestedAccountId, riskPolicyId));
    if (!generationId.equals(host.observation().generation())) {
      throw new IllegalStateException(
          "committed host generation differs from the session generation");
    }
    cachedHostSnapshot = host;
    cachedHostSnapshotAccountId = requestedAccountId;
    return host;
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return value;
  }

  private static <T> T readStage(String stageCode, Supplier<T> read) {
    RuntimeJniStageV1 stage = RuntimeJniStageV1.fromCode(stageCode);
    long startedNanos = System.nanoTime();
    boolean developerMode = SectorBourseDiagnosticLog.developerMode();
    try {
      T result = read.get();
      if (developerMode) {
        long elapsedNanos = System.nanoTime() - startedNanos;
        if (elapsedNanos >= 2_000_000L) {
          SectorBourseDiagnosticLog.developer(
              LOG,
              "SXB-DEV-STAGE-SLOW",
              stageCode + " elapsedUs=" + (elapsedNanos / 1_000L) + contextFields());
        }
      }
      return result;
    } catch (RuntimeException failure) {
      SectorBourseDiagnosticLog.developerWithReason(LOG, "SXB-DEV-STAGE-FAIL", stageCode, failure);
      throw new IllegalStateException(
          stageCode
              + ":"
              + (failure.getMessage() == null
                  ? failure.getClass().getSimpleName()
                  : failure.getMessage()),
          failure);
    } finally {
      recordJniStage(stage, System.nanoTime() - startedNanos);
    }
  }

  private static String contextFields() {
    LiveRuntimeOperationContextV1 context = LiveRuntimeOperationContextV1.current();
    if (context == null) {
      return "";
    }
    return " operationId="
        + context.operationId()
        + " attemptId="
        + context.attemptId()
        + " attempt="
        + context.attemptNumber()
        + context.incidentId().map(value -> " incidentId=" + value).orElse("");
  }

  private static void recordJniStage(RuntimeJniStageV1 stage, long elapsedNanos) {
    try {
      RuntimePerformanceTelemetryV1.recordJniStage(stage, Math.max(0L, elapsedNanos));
    } catch (RuntimeException | LinkageError failure) {
      LOG.debug("[SXB][PERF] jni stage telemetry failed.", failure);
    }
  }
}
