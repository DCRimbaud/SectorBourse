/*
 * 职责：在主线程抓取原始经济观察，并把已提交公司快照交给 Rust ABI138 装配完整公司日观察。
 * 边界：只读取宿主经济 API 与 Rust 权威只读快照；不计算覆盖集合、目录模式、投影、分类或停产证据。
 * 失败语义：gameDay 非负、市场覆盖完整性和停产门控均由 Rust 校验；任何协议或领域失败向上抛出。
 * 最近修改：2026-12-27。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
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
  private final CompanyCatalogV1 companyCatalog;
  private final EconomyCompanyProjectionPolicyV1 projectionPolicy;
  private final StarsectorCompanyDayObservationProjectionV1 observationProjection;

  /** 创建绑定当前战役会话与公司资格策略的观察器。 */
  public StarsectorCompanyLifecycleObserver(
      SectorAPI sector, EconomyCompanyProjectionPolicyV1 projectionPolicy) {
    this(
        sector,
        new StarsectorEconomyObserver(),
        CompanyCatalogSettings.load(),
        projectionPolicy,
        StarsectorCompanyDayObservationProjectionV1.INSTANCE);
  }

  StarsectorCompanyLifecycleObserver(
      SectorAPI sector,
      StarsectorEconomyObserver economyObserver,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      StarsectorCompanyDayObservationProjectionV1 observationProjection) {
    this.sector = Objects.requireNonNull(sector, "sector");
    this.economyObserver = Objects.requireNonNull(economyObserver, "economyObserver");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
    this.projectionPolicy = Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    this.observationProjection =
        Objects.requireNonNull(observationProjection, "observationProjection");
  }

  /**
   * 为一个已关闭市场日生成 ABI117 公司日观察对象，不提交任何领域状态。
   *
   * <p>分类、分摊、投影、完整市场覆盖与停产证据都由 Rust 同一无状态入口产出。
   *
   * @param authority 正在推进的 Rust 交易权威
   * @param gameDay 已关闭市场日
   * @return 生成 typed ABI117 公司日观察 DTO
   */
  public sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T prepareObservation(
      RustTradingAuthorityV1 authority, long gameDay) {
    Objects.requireNonNull(authority, "authority");
    long startedNanos = System.nanoTime();
    long contextStartedNanos = System.nanoTime();
    CompanyDailyObservationContextV1 context =
        authority.companyLifecycleAuthority().readDailyObservationContext();
    long contextUs = elapsedUs(contextStartedNanos);
    List<CompanyLifecycleStateV1> states = context.states();
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger = context.industryDisruptionLedger();
    long captureStartedNanos = System.nanoTime();
    StarsectorEconomyObserver.CaptureV1 capture = economyObserver.captureForCompanyDay(sector);
    EconomySectorClassificationBatchV1 classification = capture.classification();
    long captureUs = elapsedUs(captureStartedNanos);
    long projectStartedNanos = System.nanoTime();
    sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T result =
        observationProjection.project(
            capture, classification, states, companyCatalog, projectionPolicy, gameDay, ledger);
    long projectUs = elapsedUs(projectStartedNanos);
    SectorBourseDiagnosticLog.developer(
        LOG,
        "SXB-DEV-DAY-SLOW",
        "ctx=company-day day="
            + gameDay
            + " totalUs="
            + elapsedUs(startedNanos)
            + " contextUs="
            + contextUs
            + " captureUs="
            + captureUs
            + " projectUs="
            + projectUs
            + " states="
            + states.size()
            + " markets="
            + capture.visibleMarketCount());
    return result;
  }

  private static long elapsedUs(long startedNanos) {
    return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000L);
  }
}
