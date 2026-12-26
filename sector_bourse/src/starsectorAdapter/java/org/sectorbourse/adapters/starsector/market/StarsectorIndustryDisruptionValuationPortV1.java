/*
 * 职责：把停产现金流暴露与差分重估请求转发给无状态 Rust ABI106，并映射生成 typed 结果。
 * 边界：只复制生成 DTO 字段、枚举与协议形状；不计算期限损失、覆盖汇总、差分或重估金额。
 * 失败语义：畸形协议、非法枚举或 Rust 拒绝全部 fail closed，不回退到 Java 算法。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1.IndustryDisruptionValuationPortV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1.ReasonV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1.FacilityDeltaV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbIndustryDisruptionValuationClassificationRequestV1T;
import sxb.protocol.SxbIndustryDisruptionValuationCompanyProjectionRequestV1T;
import sxb.protocol.SxbIndustryDisruptionValuationCompanyProjectionViewV1T;
import sxb.protocol.SxbIndustryDisruptionValuationFacilityDeltaViewV1T;
import sxb.protocol.SxbIndustryDisruptionValuationFacilityEvidenceRequestV1T;
import sxb.protocol.SxbIndustryDisruptionValuationFacilityValuationRequestV1T;
import sxb.protocol.SxbIndustryDisruptionValuationFacilityValuationViewV1T;
import sxb.protocol.SxbIndustryDisruptionValuationObservationRequestV1T;
import sxb.protocol.SxbIndustryDisruptionValuationProjectionInputRequestV1T;
import sxb.protocol.SxbIndustryDisruptionValuationProjectionViewV1T;
import sxb.protocol.SxbIndustryDisruptionValuationRequestV1KindV1;
import sxb.protocol.SxbIndustryDisruptionValuationRevaluationViewV1T;
import sxb.protocol.SxbOp106EvaluateIndustryDisruptionValuationRequestV1T;
import sxb.protocol.SxbOp106EvaluateIndustryDisruptionValuationResultV1T;

/** 停产现金流暴露与差分重估的 Starsector Rust ABI106 端口。 */
public final class StarsectorIndustryDisruptionValuationPortV1
    implements IndustryDisruptionValuationPortV1 {
  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request);
  }

  /** 生产单例。 */
  public static final StarsectorIndustryDisruptionValuationPortV1 INSTANCE =
      new StarsectorIndustryDisruptionValuationPortV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.EVALUATE_INDUSTRY_DISRUPTION_VALUATION,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "industry-disruption:" + request.getTag()));

  private final Delivery delivery;

  /** 使用显式 typed 调用函数创建端口，供离线协议测试使用。 */
  StarsectorIndustryDisruptionValuationPortV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  @Override
  public IndustryDisruptionProjectionV1 project(
      List<IndustryDisruptionFacilityEvidenceV1> evidence) {
    Objects.requireNonNull(evidence, "evidence");
    SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request =
        new SxbOp106EvaluateIndustryDisruptionValuationRequestV1T();
    request.setTag(SxbIndustryDisruptionValuationRequestV1KindV1.Project);
    SxbIndustryDisruptionValuationFacilityEvidenceRequestV1T[] encoded =
        new SxbIndustryDisruptionValuationFacilityEvidenceRequestV1T[evidence.size()];
    for (int index = 0; index < encoded.length; index++) {
      encoded[index] = facilityEvidence(evidence.get(index));
    }
    request.setEvidence(encoded);
    return projectResponse(invoke(request));
  }

  @Override
  public IndustryDisruptionProjectionV1 projectFromObservations(
      List<EconomyIndustryObservationV1> observations) {
    Objects.requireNonNull(observations, "observations");
    SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request =
        new SxbOp106EvaluateIndustryDisruptionValuationRequestV1T();
    request.setTag(SxbIndustryDisruptionValuationRequestV1KindV1.ProjectFromObservations);
    request.setObservations(encodeObservations(observations));
    return projectResponse(invoke(request));
  }

  @Override
  public IndustryDisruptionProjectionV1 projectForCompany(
      EconomyCompanyProjectionV1 projection, EconomySectorClassificationBatchV1 classifications) {
    Objects.requireNonNull(projection, "projection");
    Objects.requireNonNull(classifications, "classifications");
    SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request =
        new SxbOp106EvaluateIndustryDisruptionValuationRequestV1T();
    request.setTag(SxbIndustryDisruptionValuationRequestV1KindV1.ProjectForCompany);
    request.setSourceClassificationHashes(stringArray(projection.sourceClassificationHashes()));
    request.setClassifications(encodeClassifications(classifications));
    return projectResponse(invoke(request));
  }

  @Override
  public Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
      EconomyCompanyProjectionBatchV1 projections,
      EconomySectorClassificationBatchV1 classifications) {
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(classifications, "classifications");
    SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request =
        new SxbOp106EvaluateIndustryDisruptionValuationRequestV1T();
    request.setTag(SxbIndustryDisruptionValuationRequestV1KindV1.ProjectForCompanies);
    List<EconomyCompanyProjectionV1> companies = projections.companies();
    SxbIndustryDisruptionValuationCompanyProjectionRequestV1T[] encoded =
        new SxbIndustryDisruptionValuationCompanyProjectionRequestV1T[companies.size()];
    for (int index = 0; index < encoded.length; index++) {
      EconomyCompanyProjectionV1 company =
          Objects.requireNonNull(companies.get(index), "projection");
      SxbIndustryDisruptionValuationCompanyProjectionRequestV1T item =
          new SxbIndustryDisruptionValuationCompanyProjectionRequestV1T();
      item.setInstrumentId(company.instrument().instrumentSpec().instrumentId());
      item.setSourceClassificationHashes(stringArray(company.sourceClassificationHashes()));
      encoded[index] = item;
    }
    request.setProjections(encoded);
    request.setClassifications(encodeClassifications(classifications));
    return companiesResponse(invoke(request));
  }

  @Override
  public IndustryDisruptionRevaluationV1 revalue(
      IndustryDisruptionProjectionV1 previous,
      IndustryDisruptionProjectionV1 current,
      long elapsedDays) {
    Objects.requireNonNull(previous, "previous");
    Objects.requireNonNull(current, "current");
    SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request =
        new SxbOp106EvaluateIndustryDisruptionValuationRequestV1T();
    request.setTag(SxbIndustryDisruptionValuationRequestV1KindV1.Revalue);
    request.setPrevious(encodeProjectionInput(previous));
    request.setCurrent(encodeProjectionInput(current));
    request.setElapsedDays(elapsedDays);
    return revaluationResponse(invoke(request));
  }

  private ResponseEnvelopeV1T invoke(
      SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request) {
    try {
      return Objects.requireNonNull(delivery.invoke(request), "industry disruption response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("industry disruption native call failed", failure);
    }
  }

  static IndustryDisruptionProjectionV1 projectResponse(ResponseEnvelopeV1T response) {
    LiveRuntimeTypedOperationV1.requireStatus(
        Objects.requireNonNull(response, "response"), LiveStatus.PROJECTED);
    SxbOp106EvaluateIndustryDisruptionValuationResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp106(response);
    SxbIndustryDisruptionValuationProjectionViewV1T projection = result.getProjection();
    if (projection == null
        || result.getRevaluation() != null
        || hasVectorEntries(result.getProjections())) {
      throw new IllegalStateException("industry disruption projection payload is not closed");
    }
    return mapProjection(projection);
  }

  static IndustryDisruptionRevaluationV1 revaluationResponse(ResponseEnvelopeV1T response) {
    LiveRuntimeTypedOperationV1.requireStatus(
        Objects.requireNonNull(response, "response"), LiveStatus.REVALUED);
    SxbOp106EvaluateIndustryDisruptionValuationResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp106(response);
    SxbIndustryDisruptionValuationRevaluationViewV1T revaluation = result.getRevaluation();
    if (revaluation == null
        || result.getProjection() != null
        || hasVectorEntries(result.getProjections())) {
      throw new IllegalStateException("industry disruption revaluation payload is not closed");
    }
    return mapRevaluation(revaluation);
  }

  static Map<String, IndustryDisruptionProjectionV1> companiesResponse(
      ResponseEnvelopeV1T response) {
    LiveRuntimeTypedOperationV1.requireStatus(
        Objects.requireNonNull(response, "response"), LiveStatus.PROJECTED);
    SxbOp106EvaluateIndustryDisruptionValuationResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp106(response);
    if (result.getProjection() != null || result.getRevaluation() != null) {
      throw new IllegalStateException("industry disruption company payload is not closed");
    }
    SxbIndustryDisruptionValuationCompanyProjectionViewV1T[] values = result.getProjections();
    if (values == null) {
      throw new IllegalStateException("industry disruption company projections are missing");
    }
    TreeMap<String, IndustryDisruptionProjectionV1> output =
        new TreeMap<String, IndustryDisruptionProjectionV1>();
    String previous = null;
    for (SxbIndustryDisruptionValuationCompanyProjectionViewV1T value : values) {
      if (value == null || value.getProjection() == null) {
        throw new IllegalStateException("industry disruption company entry is incomplete");
      }
      String instrumentId = requireText(value.getInstrumentId(), "instrumentId");
      if (previous != null && previous.compareTo(instrumentId) >= 0) {
        throw new IllegalStateException(
            "industry disruption company projections are not strictly sorted");
      }
      previous = instrumentId;
      output.put(instrumentId, mapProjection(value.getProjection()));
    }
    return Collections.unmodifiableMap(output);
  }

  private static boolean hasVectorEntries(Object[] values) {
    return values != null && values.length > 0;
  }

  private static SxbIndustryDisruptionValuationFacilityEvidenceRequestV1T facilityEvidence(
      IndustryDisruptionFacilityEvidenceV1 source) {
    Objects.requireNonNull(source, "facility");
    SxbIndustryDisruptionValuationFacilityEvidenceRequestV1T target =
        new SxbIndustryDisruptionValuationFacilityEvidenceRequestV1T();
    target.setFacilityId(source.facilityId());
    setNullable(
        target::setHasMonthlyIncomeMinorUnits,
        target::setMonthlyIncomeMinorUnitsIsNull,
        source.monthlyIncomeMinorUnits(),
        target::setMonthlyIncomeMinorUnits);
    setNullable(
        target::setHasRemainingDisruptedDaysMilli,
        target::setRemainingDisruptedDaysMilliIsNull,
        source.remainingDisruptedDaysMilli(),
        target::setRemainingDisruptedDaysMilli);
    setNullable(
        target::setHasPermanentDamageMinorUnits,
        target::setPermanentDamageMinorUnitsIsNull,
        source.permanentDamageMinorUnits(),
        target::setPermanentDamageMinorUnits);
    setNullable(
        target::setHasRestartCostMinorUnits,
        target::setRestartCostMinorUnitsIsNull,
        source.restartCostMinorUnits(),
        target::setRestartCostMinorUnits);
    target.setFunctional(source.functional());
    target.setDisrupted(source.disrupted());
    return target;
  }

  private static SxbIndustryDisruptionValuationObservationRequestV1T[] encodeObservations(
      List<EconomyIndustryObservationV1> observations) {
    SxbIndustryDisruptionValuationObservationRequestV1T[] output =
        new SxbIndustryDisruptionValuationObservationRequestV1T[observations.size()];
    for (int index = 0; index < output.length; index++) {
      output[index] = observation(Objects.requireNonNull(observations.get(index), "observation"));
    }
    return output;
  }

  private static SxbIndustryDisruptionValuationObservationRequestV1T observation(
      EconomyIndustryObservationV1 source) {
    SxbIndustryDisruptionValuationObservationRequestV1T target =
        new SxbIndustryDisruptionValuationObservationRequestV1T();
    target.setMarketId(source.marketId());
    target.setIndustryId(source.industryId());
    setNullable(
        target::setHasMonthlyIncomeMinorUnits,
        target::setMonthlyIncomeMinorUnitsIsNull,
        source.incomeMinorUnits(),
        target::setMonthlyIncomeMinorUnits);
    setNullable(
        target::setHasRemainingDisruptedDaysMilli,
        target::setRemainingDisruptedDaysMilliIsNull,
        source.disruptedDaysMilli(),
        target::setRemainingDisruptedDaysMilli);
    setNullable(
        target::setHasPermanentDamageMinorUnits,
        target::setPermanentDamageMinorUnitsIsNull,
        source.permanentDamageMinorUnits(),
        target::setPermanentDamageMinorUnits);
    setNullable(
        target::setHasRestartCostMinorUnits,
        target::setRestartCostMinorUnitsIsNull,
        source.restartCostMinorUnits(),
        target::setRestartCostMinorUnits);
    target.setFunctional(source.operationalEvidence().functional());
    target.setDisrupted(source.operationalEvidence().disrupted());
    return target;
  }

  private static SxbIndustryDisruptionValuationClassificationRequestV1T[] encodeClassifications(
      EconomySectorClassificationBatchV1 source) {
    List<EconomySectorClassificationV1> results = source.results();
    SxbIndustryDisruptionValuationClassificationRequestV1T[] output =
        new SxbIndustryDisruptionValuationClassificationRequestV1T[results.size()];
    for (int index = 0; index < output.length; index++) {
      EconomySectorClassificationV1 result =
          Objects.requireNonNull(results.get(index), "classification");
      SxbIndustryDisruptionValuationClassificationRequestV1T target =
          new SxbIndustryDisruptionValuationClassificationRequestV1T();
      target.setClassificationHash(result.classificationHash());
      target.setObservation(observation(result.observation()));
      output[index] = target;
    }
    return output;
  }

  private static SxbIndustryDisruptionValuationProjectionInputRequestV1T encodeProjectionInput(
      IndustryDisruptionProjectionV1 source) {
    SxbIndustryDisruptionValuationProjectionInputRequestV1T target =
        new SxbIndustryDisruptionValuationProjectionInputRequestV1T();
    target.setPolicyVersion(source.policyVersion());
    List<FacilityValuationV1> facilities = source.facilities();
    SxbIndustryDisruptionValuationFacilityValuationRequestV1T[] encoded =
        new SxbIndustryDisruptionValuationFacilityValuationRequestV1T[facilities.size()];
    for (int index = 0; index < encoded.length; index++) {
      FacilityValuationV1 facility = Objects.requireNonNull(facilities.get(index), "facility");
      SxbIndustryDisruptionValuationFacilityValuationRequestV1T item =
          new SxbIndustryDisruptionValuationFacilityValuationRequestV1T();
      item.setFacilityId(facility.facilityId());
      setNullable(
          item::setHasMonthlyIncomeMinorUnits,
          item::setMonthlyIncomeMinorUnitsIsNull,
          facility.monthlyIncomeMinorUnits(),
          item::setMonthlyIncomeMinorUnits);
      setNullable(
          item::setHasEffectiveRemainingDisruptedDaysMilli,
          item::setEffectiveRemainingDisruptedDaysMilliIsNull,
          facility.effectiveRemainingDisruptedDaysMilli(),
          item::setEffectiveRemainingDisruptedDaysMilli);
      setNullable(
          item::setHasCurrentRemainingLostIncomeMinorUnits,
          item::setCurrentRemainingLostIncomeMinorUnitsIsNull,
          facility.currentRemainingLostIncomeMinorUnits(),
          item::setCurrentRemainingLostIncomeMinorUnits);
      setNullable(
          item::setHasOneDayIncomeLossMinorUnits,
          item::setOneDayIncomeLossMinorUnitsIsNull,
          facility.oneDayIncomeLossMinorUnits(),
          item::setOneDayIncomeLossMinorUnits);
      setNullable(
          item::setHasSixtyDayIncomeLossMinorUnits,
          item::setSixtyDayIncomeLossMinorUnitsIsNull,
          facility.sixtyDayIncomeLossMinorUnits(),
          item::setSixtyDayIncomeLossMinorUnits);
      setNullable(
          item::setHasOneHundredTwentyDayIncomeLossMinorUnits,
          item::setOneHundredTwentyDayIncomeLossMinorUnitsIsNull,
          facility.oneHundredTwentyDayIncomeLossMinorUnits(),
          item::setOneHundredTwentyDayIncomeLossMinorUnits);
      setNullable(
          item::setHasPermanentDamageMinorUnits,
          item::setPermanentDamageMinorUnitsIsNull,
          facility.permanentDamageMinorUnits(),
          item::setPermanentDamageMinorUnits);
      setNullable(
          item::setHasRestartCostMinorUnits,
          item::setRestartCostMinorUnitsIsNull,
          facility.restartCostMinorUnits(),
          item::setRestartCostMinorUnits);
      List<String> reasons = new ArrayList<String>(facility.reasons().size());
      for (ReasonV1 reason : facility.reasons()) {
        reasons.add(reason.name());
      }
      item.setReasons(reasons.toArray(new String[0]));
      encoded[index] = item;
    }
    target.setFacilities(encoded);
    return target;
  }

  private static IndustryDisruptionProjectionV1 mapProjection(
      SxbIndustryDisruptionValuationProjectionViewV1T source) {
    SxbIndustryDisruptionValuationFacilityValuationViewV1T[] rawFacilities = source.getFacilities();
    if (rawFacilities == null) {
      throw new IllegalStateException("industry disruption facilities are missing");
    }
    List<FacilityValuationV1> facilities = new ArrayList<FacilityValuationV1>(rawFacilities.length);
    for (SxbIndustryDisruptionValuationFacilityValuationViewV1T value : rawFacilities) {
      if (value == null) {
        throw new IllegalStateException("industry disruption facility is missing");
      }
      EnumSet<ReasonV1> reasons = enumSet(ReasonV1.class, value.getReasons(), "reason");
      facilities.add(
          new FacilityValuationV1(
              requireText(value.getFacilityId(), "facilityId"),
              optionalLong(
                  value.getHasMonthlyIncomeMinorUnits(), value.getMonthlyIncomeMinorUnits()),
              optionalLong(
                  value.getHasEffectiveRemainingDisruptedDaysMilli(),
                  value.getEffectiveRemainingDisruptedDaysMilli()),
              optionalLong(
                  value.getHasCurrentRemainingLostIncomeMinorUnits(),
                  value.getCurrentRemainingLostIncomeMinorUnits()),
              optionalLong(
                  value.getHasOneDayIncomeLossMinorUnits(), value.getOneDayIncomeLossMinorUnits()),
              optionalLong(
                  value.getHasSixtyDayIncomeLossMinorUnits(),
                  value.getSixtyDayIncomeLossMinorUnits()),
              optionalLong(
                  value.getHasOneHundredTwentyDayIncomeLossMinorUnits(),
                  value.getOneHundredTwentyDayIncomeLossMinorUnits()),
              optionalLong(
                  value.getHasPermanentDamageMinorUnits(), value.getPermanentDamageMinorUnits()),
              optionalLong(value.getHasRestartCostMinorUnits(), value.getRestartCostMinorUnits()),
              reasons));
    }
    return new IndustryDisruptionProjectionV1(
        requireText(source.getPolicyVersion(), "policyVersion"),
        facilities,
        optionalLong(
            source.getHasKnownCurrentRemainingLossMinorUnits(),
            source.getKnownCurrentRemainingLossMinorUnits()),
        optionalLong(
            source.getHasKnownOneDayIncomeLossMinorUnits(),
            source.getKnownOneDayIncomeLossMinorUnits()),
        optionalLong(
            source.getHasKnownSixtyDayIncomeLossMinorUnits(),
            source.getKnownSixtyDayIncomeLossMinorUnits()),
        optionalLong(
            source.getHasKnownOneHundredTwentyDayIncomeLossMinorUnits(),
            source.getKnownOneHundredTwentyDayIncomeLossMinorUnits()),
        optionalLong(
            source.getHasKnownPermanentDamageMinorUnits(),
            source.getKnownPermanentDamageMinorUnits()),
        optionalLong(
            source.getHasKnownRestartCostMinorUnits(), source.getKnownRestartCostMinorUnits()),
        optionalLong(
            source.getHasKnownTotalExposureMinorUnits(), source.getKnownTotalExposureMinorUnits()),
        checkedInt(source.getCompleteFacilityCount(), "completeFacilityCount"),
        source.getAllCurrentRemainingLossKnown(),
        source.getAllScenariosKnown(),
        source.getAllPermanentDamageKnown(),
        source.getAllRestartCostKnown(),
        source.getFullyComplete());
  }

  private static IndustryDisruptionRevaluationV1 mapRevaluation(
      SxbIndustryDisruptionValuationRevaluationViewV1T source) {
    SxbIndustryDisruptionValuationFacilityDeltaViewV1T[] rawFacilities = source.getFacilities();
    if (rawFacilities == null) {
      throw new IllegalStateException("industry disruption facility deltas are missing");
    }
    List<FacilityDeltaV1> facilities = new ArrayList<FacilityDeltaV1>(rawFacilities.length);
    for (SxbIndustryDisruptionValuationFacilityDeltaViewV1T value : rawFacilities) {
      if (value == null) {
        throw new IllegalStateException("industry disruption facility delta is missing");
      }
      String kind = requireText(value.getKind(), "kind");
      EnumSet<FacilityDeltaV1.ReasonV1> reasons =
          enumSet(FacilityDeltaV1.ReasonV1.class, value.getReasons(), "delta reason");
      facilities.add(
          new FacilityDeltaV1(
              requireText(value.getFacilityId(), "facilityId"),
              FacilityDeltaV1.KindV1.valueOf(kind),
              optionalLong(
                  value.getHasExpectedRemainingDisruptedDaysMilli(),
                  value.getExpectedRemainingDisruptedDaysMilli()),
              optionalLong(
                  value.getHasRemainingDisruptedDaysDeltaMilli(),
                  value.getRemainingDisruptedDaysDeltaMilli()),
              optionalLong(
                  value.getHasExpectedRemainingLossMinorUnits(),
                  value.getExpectedRemainingLossMinorUnits()),
              optionalLong(
                  value.getHasRemainingLossDeltaMinorUnits(),
                  value.getRemainingLossDeltaMinorUnits()),
              optionalLong(
                  value.getHasPermanentDamageDeltaMinorUnits(),
                  value.getPermanentDamageDeltaMinorUnits()),
              optionalLong(
                  value.getHasRestartCostDeltaMinorUnits(), value.getRestartCostDeltaMinorUnits()),
              optionalLong(value.getHasTotalDeltaMinorUnits(), value.getTotalDeltaMinorUnits()),
              value.getIncomeBasisChanged(),
              value.getDuplicateStable(),
              reasons));
    }
    return new IndustryDisruptionRevaluationV1(
        source.getElapsedDays(),
        facilities,
        checkedInt(source.getMatchedFacilityCount(), "matchedFacilityCount"),
        checkedInt(source.getAddedFacilityCount(), "addedFacilityCount"),
        checkedInt(source.getRemovedFacilityCount(), "removedFacilityCount"),
        checkedInt(source.getCompleteFacilityCount(), "completeFacilityCount"),
        optionalLong(
            source.getHasKnownExpectedRemainingLossMinorUnits(),
            source.getKnownExpectedRemainingLossMinorUnits()),
        optionalLong(
            source.getHasKnownRemainingLossDeltaMinorUnits(),
            source.getKnownRemainingLossDeltaMinorUnits()),
        optionalLong(
            source.getHasKnownPermanentDamageDeltaMinorUnits(),
            source.getKnownPermanentDamageDeltaMinorUnits()),
        optionalLong(
            source.getHasKnownRestartCostDeltaMinorUnits(),
            source.getKnownRestartCostDeltaMinorUnits()),
        optionalLong(
            source.getHasKnownTotalDeltaMinorUnits(), source.getKnownTotalDeltaMinorUnits()),
        source.getFullyComplete(),
        source.getDuplicateStable());
  }

  private static void setNullable(
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.Consumer<Boolean> setIsNull,
      OptionalLong value,
      java.util.function.LongConsumer setValue) {
    Objects.requireNonNull(value, "optional value");
    setHas.accept(Boolean.TRUE);
    setIsNull.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      setValue.accept(value.getAsLong());
    }
  }

  private static OptionalLong optionalLong(boolean present, long value) {
    return present ? OptionalLong.of(value) : OptionalLong.empty();
  }

  private static int checkedInt(long value, String label) {
    if (value < 0L || value > Integer.MAX_VALUE) {
      throw new IllegalStateException("industry disruption field is outside int range: " + label);
    }
    return (int) value;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException(label + " must be a non-empty string");
    }
    return value;
  }

  private static String[] stringArray(List<String> values) {
    return Objects.requireNonNull(values, "values").toArray(new String[0]);
  }

  private static <E extends Enum<E>> EnumSet<E> enumSet(
      Class<E> type, String[] values, String label) {
    if (values == null) {
      throw new IllegalStateException("industry disruption " + label + " list is missing");
    }
    EnumSet<E> output = EnumSet.noneOf(type);
    for (String value : values) {
      E parsed;
      try {
        parsed = Enum.valueOf(type, requireText(value, label));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("industry disruption " + label + " is unknown", failure);
      }
      if (!output.add(parsed)) {
        throw new IllegalStateException("industry disruption " + label + " is duplicated");
      }
    }
    return output;
  }
}
