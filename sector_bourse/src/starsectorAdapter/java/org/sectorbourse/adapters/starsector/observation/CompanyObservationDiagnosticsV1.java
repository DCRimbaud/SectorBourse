/*
 * 职责：为日开与公司日观察结果提供不改变业务状态的设计契约后置检查。
 * 数据流：只读取 Rust 已返回的分类、状态和 typed DTO，发现必要事实被静默丢失时写入分级诊断。
 * 边界：不补造公司、不改分类、不参与事务；ERROR 表示可观察结果已错，SEVERE 表示仍能运行但能力或契约已退化。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T;
import sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T;

/** 公司观察链路的只读契约诊断工具。 */
public final class CompanyObservationDiagnosticsV1 {
  private static final String COMMODITY_ANCHOR_CATEGORY = "commodity_anchor";

  private CompanyObservationDiagnosticsV1() {}

  /** 统计带合法供给商品锚的分类结果；该数量大于零说明 Rust 已确认存在可形成公司的产业来源。 */
  public static int anchorClassificationCount(EconomySectorClassificationBatchV1 classification) {
    int count = 0;
    for (EconomySectorClassificationV1 result : classification.results()) {
      if (hasAnchor(result.observation())) {
        count++;
      }
    }
    return count;
  }

  /** 判断指定移动市场集合中是否至少有一条已获得商品锚的产业分类。 */
  static boolean hasMobileAnchor(
      EconomySectorClassificationBatchV1 classification, Set<String> mobileMarketIds) {
    if (mobileMarketIds.isEmpty()) {
      return false;
    }
    for (EconomySectorClassificationV1 result : classification.results()) {
      EconomyIndustryObservationV1 observation = result.observation();
      if (mobileMarketIds.contains(observation.marketId()) && hasAnchor(observation)) {
        return true;
      }
    }
    return false;
  }

  /** 读取首日初始化 DTO 的批次观察数；缺表按零条继续观察，由上层协议闭合检查负责拒绝请求。 */
  static int bootstrapObservationCount(
      SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T initialization) {
    if (initialization == null
        || initialization.getBatch() == null
        || initialization.getBatch().getObservations() == null) {
      return 0;
    }
    return initialization.getBatch().getObservations().length;
  }

  /**
   * 检查一次公司日装配是否静默丢掉公司事实。
   *
   * <p>分类里已有商品锚却输出零条观察，是明确的适配/协议错误；若分类本身没有锚且尚无公司，则只是经济覆盖不足的 严重警告。这样既能让首日漏传字段立即报
   * ERROR，也不会把合法空经济误报为崩溃。
   */
  static void auditAssembly(
      Logger logger,
      String phase,
      long gameDay,
      int visibleMarkets,
      int stateCount,
      int observationCount,
      EconomySectorClassificationBatchV1 classification) {
    auditAssembly(
        logger, phase, gameDay, visibleMarkets, stateCount, observationCount, classification, null);
  }

  static void auditAssembly(
      Logger logger,
      String phase,
      long gameDay,
      int visibleMarkets,
      int stateCount,
      int observationCount,
      EconomySectorClassificationBatchV1 classification,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    // 正常公司日每天都有非零观察；锚点统计要遍历全部行业分类，只在真正疑似丢光观察时计算，
    // 不把纯诊断成本放进每个游戏日的主线程热路径。诊断字段与错误分支保持完全一致。
    if (observationCount == 0) {
      int anchorCount = classification == null ? 0 : anchorClassificationCount(classification);
      String context =
          "phase="
              + phase
              + " day="
              + gameDay
              + " markets="
              + visibleMarkets
              + " states="
              + stateCount
              + " anchors="
              + anchorCount
              + " observations="
              + observationCount;
      if (anchorCount > 0) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-COMPANY-DAY-ANCHOR-DROPPED", context, diagnostics);
        return;
      }
      if (stateCount == 0 && visibleMarkets > 0) {
        SectorBourseDiagnosticLog.severeWarningFor(
            logger, "SXB-COMPANY-DAY-NO-COMPANIES", context, diagnostics);
      }
    }
  }

  /**
   * 检查移动殖民地的经营贡献是否遵守隔离与归属契约。
   *
   * <p>移动来源不得进入未识别来源、不得落到未上市公司或错误行业，也不得产生负代理值。已有合法产业锚却没有任何贡献时
   * 记严重警告，因为此时通常是缺少匹配的上市公司或上游筛选过度，而不是协议致命错误。
   */
  static void auditDailyMobile(
      Logger logger,
      long gameDay,
      StarsectorEconomyObserver.CaptureV1 capture,
      EconomySectorClassificationBatchV1 classification,
      List<CompanyLifecycleStateV1> states,
      SxbMarketAdvanceCompanyDayObservationDtoV1T observation) {
    auditDailyMobile(logger, gameDay, capture, classification, states, observation, null);
  }

  static void auditDailyMobile(
      Logger logger,
      long gameDay,
      StarsectorEconomyObserver.CaptureV1 capture,
      EconomySectorClassificationBatchV1 classification,
      List<CompanyLifecycleStateV1> states,
      SxbMarketAdvanceCompanyDayObservationDtoV1T observation,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    SxbCompanyDayMobileOperatingObservationRequestV1T[] rows =
        observation == null ? null : observation.getMobileOperatingObservations();
    int rowCount = rows == null ? 0 : rows.length;
    Set<String> mobileMarketIds = new HashSet<String>(capture.mobileMarketIds());
    if (rowCount == 0 && mobileMarketIds.isEmpty()) {
      // 没有移动市场也没有贡献行时，所有后续异常分支都不可能成立；提前返回避免每天构造映射和集合。
      return;
    }
    Map<String, CompanyLifecycleStateV1> listedByCompany =
        new HashMap<String, CompanyLifecycleStateV1>();
    for (CompanyLifecycleStateV1 state : states) {
      if (state.listed()) {
        listedByCompany.put(state.identity().companyId(), state);
      }
    }
    Set<String> seenSources = new HashSet<String>();
    for (int index = 0; index < rowCount; index++) {
      SxbCompanyDayMobileOperatingObservationRequestV1T row = rows[index];
      String companyId = row == null ? "" : nonBlank(row.getCompanyId());
      String sourceMarketId = row == null ? "" : nonBlank(row.getSourceMarketId());
      String context =
          "day="
              + gameDay
              + " row="
              + index
              + " company="
              + companyId
              + " source="
              + sourceMarketId
              + " sector="
              + (row == null ? "" : nonBlank(row.getNormalizedSector()));
      if (companyId.isEmpty() || sourceMarketId.isEmpty()) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-MOBILE-ROW-INCOMPLETE", context, diagnostics);
        continue;
      }
      if (!mobileMarketIds.contains(sourceMarketId)) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-MOBILE-UNCLASSIFIED-SOURCE", context, diagnostics);
      }
      if (!seenSources.add(companyId + '\u0000' + sourceMarketId)) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-MOBILE-DUPLICATE-SOURCE", context, diagnostics);
      }
      CompanyLifecycleStateV1 state = listedByCompany.get(companyId);
      if (state == null) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-MOBILE-COMPANY-NOT-LISTED", context, diagnostics);
      } else if (!state
          .identity()
          .normalizedSector()
          .equalsIgnoreCase(nonBlank(row.getNormalizedSector()))) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-MOBILE-SECTOR-MISMATCH", context, diagnostics);
      }
      if (row.getEconomicFlowProxy() < 0L || row.getAssetProxy() < 0L) {
        SectorBourseDiagnosticLog.errorFor(
            logger, "SXB-MOBILE-NEGATIVE-PROXY", context, diagnostics);
      }
    }
    if (rowCount == 0
        && hasMobileAnchor(classification, mobileMarketIds)
        && !listedByCompany.isEmpty()) {
      SectorBourseDiagnosticLog.severeWarningFor(
          logger,
          "SXB-MOBILE-NO-CONTRIBUTION",
          "day="
              + gameDay
              + " mobileMarkets="
              + mobileMarketIds.size()
              + " listedCompanies="
              + listedByCompany.size(),
          diagnostics);
    }
  }

  /**
   * 检查已提交公司状态是否仍满足上市、退市与殖民地易主后的闭合约束。
   *
   * <p>这些条件由 Rust 构造器保证，Java 侧再次检查是为了在序列化、跨语言映射或旧档恢复发生字段错位时尽早暴露， 而不是在 Java
   * 重建生命周期规则。重点抓“已上市却仍有阻塞/已暂停/正处于所有权复核”和“被替换市场没有进入退市审查” 这类会让玩家继续交易已失效公司的问题。
   */
  static void auditCommittedStates(
      Logger logger, long gameDay, List<CompanyLifecycleStateV1> states) {
    auditCommittedStates(logger, gameDay, states, null);
  }

  static void auditCommittedStates(
      Logger logger,
      long gameDay,
      List<CompanyLifecycleStateV1> states,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    Set<String> companyIds = new HashSet<String>();
    for (CompanyLifecycleStateV1 state : states) {
      String companyId = state.identity().companyId();
      if (!companyIds.add(companyId)) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-DUPLICATE-STATE",
            committedStateContext(gameDay, state),
            diagnostics);
      }
      if (state.listed()
          && (state.instrumentLifecycle() != InstrumentLifecycle.ACTIVE
              || state.marketExistence() != MarketExistence.PRESENT
              || state.observationQuality() != ObservationQuality.VALID
              || state.ownershipReview() == OwnershipReview.REVIEW
              || !state.blockers().isEmpty())) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-LISTED-INVALID-DIMENSION",
            committedStateContext(gameDay, state),
            diagnostics);
      }
      if (state.marketExistence() == MarketExistence.REPLACED
          && state.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-REPLACED-NOT-DELISTING",
            committedStateContext(gameDay, state),
            diagnostics);
      }
      if (state.marketExistence() == MarketExistence.TOMBSTONE_CONFIRMED
          && state.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING
          && state.instrumentLifecycle() != InstrumentLifecycle.SETTLED) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-TOMBSTONE-ACTIVE",
            committedStateContext(gameDay, state),
            diagnostics);
      }
      if (!state.coveredMarketIds().containsAll(state.missingMarketIds())) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-MISSING-OUTSIDE-COVERAGE",
            committedStateContext(gameDay, state),
            diagnostics);
      }
      if (state.mobileEconomicFlowProxy() > state.economicFlowProxy()
          || state.mobileAssetProxy() > state.assetProxy()) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-MOBILE-EXCEEDS-TOTAL",
            committedStateContext(gameDay, state)
                + " mobileFlow="
                + state.mobileEconomicFlowProxy()
                + " totalFlow="
                + state.economicFlowProxy()
                + " mobileAssets="
                + state.mobileAssetProxy()
                + " totalAssets="
                + state.assetProxy(),
            diagnostics);
      }
    }
  }

  /** 建立当前公司状态索引；调用方只在同一观察器生命周期内保存它，用于比较下一次已提交状态。 */
  static Map<String, CompanyLifecycleStateV1> indexStates(List<CompanyLifecycleStateV1> states) {
    Map<String, CompanyLifecycleStateV1> indexed = new HashMap<String, CompanyLifecycleStateV1>();
    for (CompanyLifecycleStateV1 state : states) {
      indexed.put(state.identity().companyId(), state);
    }
    return indexed;
  }

  /**
   * 比较相邻两次观察到的已提交状态，专门抓上市/退市和重生中“最终布尔值看似正确、实际跳步”的问题。
   *
   * <p>只有同一 Campaign 的两个已提交快照才允许比较；读档后的第一次观察没有可信前态，由调用方传入空表跳过。
   */
  static void auditStateTransitions(
      Logger logger,
      long gameDay,
      Map<String, CompanyLifecycleStateV1> previous,
      List<CompanyLifecycleStateV1> current) {
    auditStateTransitions(logger, gameDay, previous, current, null);
  }

  static void auditStateTransitions(
      Logger logger,
      long gameDay,
      Map<String, CompanyLifecycleStateV1> previous,
      List<CompanyLifecycleStateV1> current,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    for (CompanyLifecycleStateV1 state : current) {
      String companyId = state.identity().companyId();
      CompanyLifecycleStateV1 before = previous.get(companyId);
      if (before == null) {
        continue;
      }
      if (before.listed() && !state.listed() && state.blockers().isEmpty()) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-UNLISTED-WITHOUT-BLOCKER",
            transitionContext(gameDay, companyId, before, state),
            diagnostics);
      }
      if (before.instrumentLifecycle() != InstrumentLifecycle.SETTLED
          && before.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING
          && state.instrumentLifecycle() == InstrumentLifecycle.SETTLED) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-COMPANY-SETTLED-WITHOUT-REVIEW",
            transitionContext(gameDay, companyId, before, state),
            diagnostics);
      }
      if (before.instrumentLifecycle() == InstrumentLifecycle.SETTLED
          && state.instrumentLifecycle() == InstrumentLifecycle.ACTIVE
          && state.identity().generation() <= before.identity().generation()) {
        SectorBourseDiagnosticLog.errorFor(
            logger,
            "SXB-REBIRTH-GENERATION-NOT-ADVANCED",
            transitionContext(gameDay, companyId, before, state),
            diagnostics);
      }
    }
  }

  /** 仅在确实发现公司状态异常时构造诊断上下文，避免正常日每天为全部公司分配长字符串。 */
  private static String committedStateContext(long gameDay, CompanyLifecycleStateV1 state) {
    return "day="
        + gameDay
        + " company="
        + state.identity().companyId()
        + " lifecycle="
        + state.instrumentLifecycle()
        + " existence="
        + state.marketExistence()
        + " quality="
        + state.observationQuality()
        + " ownership="
        + state.ownershipReview()
        + " blockers="
        + state.blockers().size();
  }

  /** 仅在生命周期跳变真的违反闭合规则时构造前后态摘要。 */
  private static String transitionContext(
      long gameDay,
      String companyId,
      CompanyLifecycleStateV1 before,
      CompanyLifecycleStateV1 after) {
    return "day="
        + gameDay
        + " company="
        + companyId
        + " beforeLifecycle="
        + before.instrumentLifecycle()
        + " afterLifecycle="
        + after.instrumentLifecycle()
        + " beforeGeneration="
        + before.identity().generation()
        + " afterGeneration="
        + after.identity().generation();
  }

  private static boolean hasAnchor(EconomyIndustryObservationV1 observation) {
    for (EconomyCommodityObservationV1 commodity : observation.commodities()) {
      if (commodity.categories().contains(COMMODITY_ANCHOR_CATEGORY)) {
        return true;
      }
    }
    return false;
  }

  private static String nonBlank(String value) {
    return value == null ? "" : value.trim();
  }
}
