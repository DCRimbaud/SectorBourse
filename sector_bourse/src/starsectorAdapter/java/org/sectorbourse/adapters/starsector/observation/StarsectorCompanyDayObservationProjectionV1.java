/*
 * 职责：把原始经济观察、公司状态、目录和策略以生成 typed ABI138 DTO 提交 Rust 并映射强类型公司日结果。
 * 边界：只做明确字段复制；覆盖集合、目录模式、投影、策略、停产门控与证据装配全部由 Rust 持有。
 * 失败语义：传输拒绝、结果缺表、哈希/枚举漂移均 fail closed，不产生半份 wire 请求。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.SxbEconomyObservationAssemblyBootstrapFallbackRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyStateRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompletenessRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyMarketRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyRequestV1KindV1;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T;
import sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

/** 公司日观察装配的 Starsector Rust ABI138 端口。 */
final class StarsectorCompanyDayObservationProjectionV1 {
  private static final Logger LOG =
      Logger.getLogger(StarsectorCompanyDayObservationProjectionV1.class);
  static final StarsectorCompanyDayObservationProjectionV1 INSTANCE =
      new StarsectorCompanyDayObservationProjectionV1(LiveRuntimeTypedCallV1.nativeCall());

  private final LiveRuntimeTypedCallV1 typedCall;

  StarsectorCompanyDayObservationProjectionV1(LiveRuntimeTypedCallV1 typedCall) {
    this.typedCall = Objects.requireNonNull(typedCall, "typedCall");
  }

  SxbMarketAdvanceCompanyDayObservationDtoV1T project(
      StarsectorEconomyObserver.CaptureV1 capture,
      EconomySectorClassificationBatchV1 classification,
      List<CompanyLifecycleStateV1> companyStates,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long gameDay,
      Optional<IndustryDisruptionLedgerSnapshotV1> ledger) {
    return project(
        capture,
        classification,
        companyStates,
        companyCatalog,
        projectionPolicy,
        gameDay,
        ledger,
        null);
  }

  SxbMarketAdvanceCompanyDayObservationDtoV1T project(
      StarsectorEconomyObserver.CaptureV1 capture,
      EconomySectorClassificationBatchV1 classification,
      List<CompanyLifecycleStateV1> companyStates,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long gameDay,
      Optional<IndustryDisruptionLedgerSnapshotV1> ledger,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    Objects.requireNonNull(capture, "capture");
    Objects.requireNonNull(classification, "classification");
    Objects.requireNonNull(companyStates, "companyStates");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(ledger, "ledger");

    SxbEconomyObservationAssemblyObservationRequestV1T observation =
        new SxbEconomyObservationAssemblyObservationRequestV1T();
    setCompleteness(
        observation,
        capture.visibleMarketCount(),
        capture.failedMarketCount(),
        capture.failedIndustryCount(),
        capture.failedCommodityCount());
    // 分类批次已由 Rust 产出并携带完整来源事实，此处只传完整性计数，避免重复编码全市场载荷。
    observation.setMarkets(new SxbEconomyObservationAssemblyMarketRequestV1T[0]);

    SxbOp138AssembleEconomyObservationRequestV1T request =
        new SxbOp138AssembleEconomyObservationRequestV1T();
    request.setTag(SxbEconomyObservationAssemblyRequestV1KindV1.AssembleCompanyDayObservation);
    request.setGameDay(gameDay);
    request.setAssembleCompanyDayObservationObservation(observation);
    request.setClassification(TransitionClassificationWireCacheV1.encode(classification));
    SxbEconomyObservationAssemblyCompanyStateRequestV1T[] states =
        new SxbEconomyObservationAssemblyCompanyStateRequestV1T[companyStates.size()];
    for (int index = 0; index < states.length; index++) {
      CompanyLifecycleStateV1 state =
          Objects.requireNonNull(companyStates.get(index), "companyState");
      CompanyIdentityV1 identity = state.identity();
      SxbEconomyObservationAssemblyCompanyStateRequestV1T target =
          new SxbEconomyObservationAssemblyCompanyStateRequestV1T();
      target.setAggregationKind(identity.aggregationKind().name());
      target.setHasIndependentMarketId(true);
      target.setIndependentMarketIdIsNull(!identity.independentMarketId().isPresent());
      if (identity.independentMarketId().isPresent()) {
        target.setIndependentMarketId(identity.independentMarketId().get());
      }
      target.setCoveredMarketIds(state.coveredMarketIds().toArray(new String[0]));
      target.setMissingMarketIds(state.missingMarketIds().toArray(new String[0]));
      states[index] = target;
    }
    request.setCompanyStates(states);
    request.setAssembleCompanyDayObservationCatalog(
        StarsectorEconomyTypedWireV1.toObservationCatalog(companyCatalog));
    request.setAssembleCompanyDayObservationProjectionPolicy(
        StarsectorEconomyTypedWireV1.toObservationPolicy(projectionPolicy));
    request.setHasShutdownLedgerLastGameDay(true);
    request.setShutdownLedgerLastGameDayIsNull(!ledger.isPresent());
    if (ledger.isPresent()) {
      request.setShutdownLedgerLastGameDay(ledger.get().lastGameDay());
    }
    request.setMobileMarketIds(capture.mobileMarketIds().toArray(new String[0]));
    SxbOp138AssembleEconomyObservationResultV1T result = invoke(request, "abi138-company-day");
    if (result.getCompanyDayObservation() == null
        || result.getClassification() != null
        || result.getSourceProjection() != null) {
      throw new IllegalStateException("company day observation payload is invalid");
    }
    SxbMarketAdvanceCompanyDayObservationDtoV1T observationResult =
        StarsectorEconomyTypedWireV1.toMarketAdvanceCompanyDay(result.getCompanyDayObservation());
    int observationCount =
        observationResult.getBatch() == null
                || observationResult.getBatch().getObservations() == null
            ? 0
            : observationResult.getBatch().getObservations().length;
    CompanyObservationDiagnosticsV1.auditAssembly(
        LOG,
        "daily",
        gameDay,
        capture.visibleMarketCount(),
        companyStates.size(),
        observationCount,
        classification,
        diagnostics);
    CompanyObservationDiagnosticsV1.auditDailyMobile(
        LOG, gameDay, capture, classification, companyStates, observationResult, diagnostics);
    return observationResult;
  }

  SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T assembleInitialization(
      GameEconomySnapshot economy,
      CompanyCatalogV1 companyCatalog,
      EconomyCompanyProjectionPolicyV1 projectionPolicy,
      long gameDay,
      Optional<BootstrapFallbackV1> bootstrapFallback) {
    Objects.requireNonNull(economy, "economy");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    Objects.requireNonNull(projectionPolicy, "projectionPolicy");
    Objects.requireNonNull(bootstrapFallback, "bootstrapFallback");
    SxbEconomyObservationAssemblyCompletenessRequestV1T completeness =
        new SxbEconomyObservationAssemblyCompletenessRequestV1T();
    completeness.setVisibleMarketCount(economy.visibleMarketCount());
    completeness.setFailedMarketCount(economy.failedMarketCount());
    completeness.setFailedIndustryCount(economy.failedIndustryCount());
    completeness.setFailedCommodityCount(economy.failedCommodityCount());
    SxbOp138AssembleEconomyObservationRequestV1T request =
        new SxbOp138AssembleEconomyObservationRequestV1T();
    request.setTag(SxbEconomyObservationAssemblyRequestV1KindV1.AssembleCompanyDayInitialization);
    request.setGameDay(gameDay);
    request.setAssembleCompanyDayInitializationObservation(completeness);
    request.setClassification(
        StarsectorEconomyTypedWireV1.toCompanyClassificationBatch(economy.classification()));
    request.setAssembleCompanyDayInitializationCatalog(
        StarsectorEconomyTypedWireV1.toCompanyCatalog(companyCatalog));
    request.setAssembleCompanyDayInitializationProjectionPolicy(
        StarsectorEconomyTypedWireV1.toCompanyPolicy(projectionPolicy));
    request.setMobileMarketIds(
        StarsectorEconomyCompanyProjectionAdapterV1.encodeMobileMarketIds(
            economy.mobileMarketIds()));
    request.setHasBootstrapFallback(true);
    request.setBootstrapFallbackIsNull(!bootstrapFallback.isPresent());
    if (bootstrapFallback.isPresent()) {
      SxbEconomyObservationAssemblyBootstrapFallbackRequestV1T fallback =
          StarsectorEconomyTypedWireV1.toBootstrapFallback(bootstrapFallback.get());
      request.setBootstrapFallback(fallback);
    }
    SxbOp138AssembleEconomyObservationResultV1T result =
        invoke(request, "abi138-company-day-initialization");
    if (result.getCompanyDayObservation() == null
        || result.getClassification() != null
        || result.getSourceProjection() != null) {
      throw new IllegalStateException("company day initialization payload is invalid");
    }
    SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T initialization =
        StarsectorEconomyTypedWireV1.toBootstrapCompanyDay(result.getCompanyDayObservation());
    CompanyObservationDiagnosticsV1.auditAssembly(
        LOG,
        "initialization",
        gameDay,
        economy.visibleMarketCount(),
        0,
        CompanyObservationDiagnosticsV1.bootstrapObservationCount(initialization),
        economy.classification());
    return initialization;
  }

  private SxbOp138AssembleEconomyObservationResultV1T invoke(
      SxbOp138AssembleEconomyObservationRequestV1T request, String logicalKey) {
    try {
      return GeneratedLiveOperationBindingsV1.requireResultOp138(
          typedCall.invoke(
              LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
              request,
              LiveRuntimeOperationContextV1.Origin.OBSERVER,
              logicalKey));
    } catch (LiveRuntimeClientException failure) {
      throw StarsectorEconomyClassifierAdapter.translate(failure);
    }
  }

  private static void setCompleteness(
      SxbEconomyObservationAssemblyObservationRequestV1T target,
      int visibleMarketCount,
      int failedMarketCount,
      int failedIndustryCount,
      int failedCommodityCount) {
    target.setVisibleMarketCount(visibleMarketCount);
    target.setFailedMarketCount(failedMarketCount);
    target.setFailedIndustryCount(failedIndustryCount);
    target.setFailedCommodityCount(failedCommodityCount);
  }

  static final class BootstrapFallbackV1 {
    private final CompanyIdentityV1 company;
    private final String marketId;
    private final String sourceEvidenceHash;
    private final boolean playerOwned;

    BootstrapFallbackV1(
        CompanyIdentityV1 company,
        String marketId,
        String sourceEvidenceHash,
        boolean playerOwned) {
      this.company = Objects.requireNonNull(company, "company");
      this.marketId = Objects.requireNonNull(marketId, "marketId");
      this.sourceEvidenceHash = Objects.requireNonNull(sourceEvidenceHash, "sourceEvidenceHash");
      this.playerOwned = playerOwned;
    }

    CompanyIdentityV1 company() {
      return company;
    }

    String marketId() {
      return marketId;
    }

    String sourceEvidenceHash() {
      return sourceEvidenceHash;
    }

    boolean playerOwned() {
      return playerOwned;
    }
  }
}
