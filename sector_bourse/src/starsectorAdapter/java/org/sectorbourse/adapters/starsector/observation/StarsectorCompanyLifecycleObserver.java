/*
 * 职责：在主线程抓取原始经济观察，并把已提交公司快照交给 Rust ABI138 装配完整公司日观察；
 * 日切异步路径下，主线程只冻结目录与前态，worker 复用预采经济原始值完成同一装配。
 * 边界：只读取宿主经济 API 与 Rust 权威只读快照；不计算覆盖集合、目录模式、投影、分类或停产证据。
 * 失败语义：gameDay 非负、市场覆盖完整性和停产门控均由 Rust 校验；任何协议或领域失败向上抛出。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyDailyObservationContextV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;

/** 将当前战役经济和已提交公司状态交给 Rust 单入口完成公司日观察装配。 */
public final class StarsectorCompanyLifecycleObserver {
  private static final Logger LOG = Logger.getLogger(StarsectorCompanyLifecycleObserver.class);
  private final SectorAPI sector;
  private final StarsectorEconomyObserver economyObserver;
  // 新档延迟初始化时，时钟脚本可能先于 ABI155 运行时目录安装而创建；这里必须保存当前会话
  // canonical 目录的惰性读取器，逐次观察再取最新已提交目录，不能在构造时固化静态目录。
  private final Supplier<CompanyCatalogV1> companyCatalogLoader;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final StarsectorCompanyDayObservationProjectionV1 observationProjection;

  /** 所属战役诊断状态；异步 worker 直接使用该引用，禁止回查插件类锁。 */
  private final StarsectorCampaignDiagnosticsV1 diagnostics;

  private Map<String, CompanyLifecycleStateV1> previousCommittedStates = Collections.emptyMap();

  /**
   * 主线程冻结的公司日只读输入。
   *
   * <p>目录与前态映射都不可变，不持有 SectorAPI、MarketAPI、Industry 或 Commodity 对象； worker 可以读取它们生成 ABI138
   * 请求，但成功后的前态推进仍由主线程独占。
   */
  public static final class CapturedInputV1 {
    private final CompanyCatalogV1 companyCatalog;
    private final Map<String, CompanyLifecycleStateV1> previousStates;

    private CapturedInputV1(
        CompanyCatalogV1 capturedCatalog, Map<String, CompanyLifecycleStateV1> previousStates) {
      this.companyCatalog = Objects.requireNonNull(capturedCatalog, "capturedCatalog");
      this.previousStates =
          Collections.unmodifiableMap(
              new java.util.LinkedHashMap<String, CompanyLifecycleStateV1>(
                  Objects.requireNonNull(previousStates, "previousStates")));
    }

    private CompanyCatalogV1 companyCatalog() {
      return companyCatalog;
    }

    private Map<String, CompanyLifecycleStateV1> previousStates() {
      return previousStates;
    }
  }

  /** 创建绑定当前战役会话与公司资格策略的观察器。 */
  public StarsectorCompanyLifecycleObserver(
      SectorAPI sector, EconomyCompanyProjectionPolicyV1 projectionPolicy) {
    this(sector, projectionPolicy, null);
  }

  /** 创建绑定当前战役会话、诊断状态与公司资格策略的观察器。 */
  public StarsectorCompanyLifecycleObserver(
      SectorAPI sector,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    // 目录会进入 ABI138 身份闭包并参与日切快照比较，这里只能带 canonical 条目；玩家设置的
    // 显示名覆盖由 UI 缓存单独投影，不能改变权威公司身份。
    this(
        sector,
        new StarsectorEconomyObserver(),
        CompanyCatalogSettings::loadCanonical,
        projectionPolicy,
        StarsectorCompanyDayObservationProjectionV1.INSTANCE,
        diagnostics);
  }

  StarsectorCompanyLifecycleObserver(
      SectorAPI sector,
      StarsectorEconomyObserver economyObserver,
      Supplier<CompanyCatalogV1> companyCatalogLoader,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      StarsectorCompanyDayObservationProjectionV1 observationProjection) {
    this(
        sector,
        economyObserver,
        companyCatalogLoader,
        projectionPolicy,
        observationProjection,
        null);
  }

  StarsectorCompanyLifecycleObserver(
      SectorAPI sector,
      StarsectorEconomyObserver economyObserver,
      Supplier<CompanyCatalogV1> companyCatalogLoader,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      StarsectorCompanyDayObservationProjectionV1 observationProjection,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.economyObserver = Objects.requireNonNull(economyObserver, "economyObserver");
    this.companyCatalogLoader =
        Objects.requireNonNull(companyCatalogLoader, "companyCatalogLoader");
    this.projectionPolicy = Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    this.observationProjection =
        Objects.requireNonNull(observationProjection, "observationProjection");
    this.diagnostics = diagnostics;
  }

  /**
   * 为一个已关闭市场日生成 ABI117 公司日观察对象，不提交任何领域状态。
   *
   * <p>分类、分摊、投影、完整市场覆盖与停产证据都由 Rust 同一无状态入口产出。
   *
   * @param gameDay 已关闭市场日
   * @param context 同一次推进已经读取的 Rust committed 公司日上下文
   * @return 生成 typed ABI117 公司日观察 DTO
   */
  public sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T prepareObservation(
      long gameDay, CompanyDailyObservationContextV1 context) {
    Objects.requireNonNull(context, "context");
    // 延迟 bootstrap 完成后，当前会话缓存已由 Rust 目录替换；此处读取最新对象才能与
    // 已提交 company day domain 的目录闭包逐字段一致，避免过日被 ABI 校验拒绝。
    CompanyCatalogV1 companyCatalog =
        Objects.requireNonNull(companyCatalogLoader.get(), "companyCatalog");
    long startedNanos = System.nanoTime();
    List<CompanyLifecycleStateV1> states = context.states();
    long auditStartedNanos = System.nanoTime();
    CompanyObservationDiagnosticsV1.auditCommittedStates(LOG, gameDay, states, diagnostics);
    CompanyObservationDiagnosticsV1.auditStateTransitions(
        LOG, gameDay, previousCommittedStates, states, diagnostics);
    long auditUs = elapsedUs(auditStartedNanos);
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger = context.industryDisruptionLedger();
    long captureStartedNanos = System.nanoTime();
    StarsectorEconomyObserver.CaptureV1 capture = economyObserver.captureForCompanyDay(sector);
    EconomySectorClassificationBatchV1 classification = capture.classification();
    long captureUs = elapsedUs(captureStartedNanos);
    long projectStartedNanos = System.nanoTime();
    sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T result =
        observationProjection.project(
            capture,
            classification,
            states,
            companyCatalog,
            projectionPolicy,
            gameDay,
            ledger,
            diagnostics);
    long projectUs = elapsedUs(projectStartedNanos);
    SectorBourseDiagnosticLog.developerFor(
        LOG,
        "SXB-DEV-DAY-SLOW",
        "ctx=company-day day="
            + gameDay
            + " totalUs="
            + elapsedUs(startedNanos)
            + " captureUs="
            + captureUs
            + " auditUs="
            + auditUs
            + " projectUs="
            + projectUs
            + " states="
            + states.size()
            + " markets="
            + capture.visibleMarketCount(),
        diagnostics);
    // 只有 ABI138 完整返回后才推进前态；异常重试仍与上一次成功观察比较，不能吞掉真正跳过的生命周期阶段。
    previousCommittedStates =
        Collections.unmodifiableMap(CompanyObservationDiagnosticsV1.indexStates(states));
    return result;
  }

  /**
   * 在战役主线程冻结同一日切使用的 canonical 目录与前态快照。
   *
   * @param companyCatalog 主线程已经捕获并同时提供给日开计划的同一不可变目录
   * @return 可交给 worker 的只读输入
   */
  public CapturedInputV1 captureForWorkerOnMain(CompanyCatalogV1 companyCatalog) {
    return new CapturedInputV1(companyCatalog, previousCommittedStates);
  }

  /**
   * 在 worker 上复用日切预采原始经济并执行 ABI138 公司日投影。
   *
   * <p>本方法不读取游戏、不调用 catalog loader、不修改 {@link #previousCommittedStates}； 审计仅读取冻结前态并记录日志。成功后由主线程调用
   * {@link #acceptPreparedOnOwnerThread}。
   */
  public sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T
      prepareObservationFromCaptureOnWorker(
          long gameDay,
          CompanyDailyObservationContextV1 context,
          CapturedInputV1 captured,
          StarsectorEconomyObserver.RawMarketDayCaptureV1 rawCapture,
          GameEconomySnapshot economy) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(captured, "captured");
    Objects.requireNonNull(rawCapture, "rawCapture");
    Objects.requireNonNull(economy, "economy");
    long startedNanos = System.nanoTime();
    List<CompanyLifecycleStateV1> states = context.states();
    long auditStartedNanos = System.nanoTime();
    CompanyObservationDiagnosticsV1.auditCommittedStates(LOG, gameDay, states, diagnostics);
    CompanyObservationDiagnosticsV1.auditStateTransitions(
        LOG, gameDay, captured.previousStates(), states, diagnostics);
    long auditUs = elapsedUs(auditStartedNanos);
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger = context.industryDisruptionLedger();
    long captureStartedNanos = System.nanoTime();
    StarsectorEconomyObserver.CaptureV1 capture = rawCapture.captureForCompanyDayOnWorker(economy);
    EconomySectorClassificationBatchV1 classification = capture.classification();
    long captureUs = elapsedUs(captureStartedNanos);
    long projectStartedNanos = System.nanoTime();
    sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T result =
        observationProjection.project(
            capture,
            classification,
            states,
            captured.companyCatalog(),
            projectionPolicy,
            gameDay,
            ledger,
            diagnostics);
    long projectUs = elapsedUs(projectStartedNanos);
    SectorBourseDiagnosticLog.developerFor(
        LOG,
        "SXB-DEV-DAY-SLOW",
        "ctx=company-day-worker day="
            + gameDay
            + " totalUs="
            + elapsedUs(startedNanos)
            + " captureUs="
            + captureUs
            + " auditUs="
            + auditUs
            + " projectUs="
            + projectUs
            + " states="
            + states.size()
            + " markets="
            + capture.visibleMarketCount(),
        diagnostics);
    return result;
  }

  /**
   * 在 owner 主线程确认 ABI138 已成功返回后推进诊断前态。
   *
   * <p>只在 worker 投影成功时调用，异常重试仍与上一次成功观察比较；该方法不写 Rust 或游戏状态。
   */
  public void acceptPreparedOnOwnerThread(
      long gameDay, CompanyDailyObservationContextV1 context, CapturedInputV1 captured) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(captured, "captured");
    previousCommittedStates =
        Collections.unmodifiableMap(CompanyObservationDiagnosticsV1.indexStates(context.states()));
  }

  private static long elapsedUs(long startedNanos) {
    return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000L);
  }
}
