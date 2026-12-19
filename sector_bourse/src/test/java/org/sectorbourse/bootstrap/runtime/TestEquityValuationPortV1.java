/*
 * 职责：为 planner 单元测试提供确定性估值端口夹具。
 * 边界：只位于测试源码集，不参与生产构建或游戏运行。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationEvaluationV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationEvidenceRequestV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationPortV1;
import org.sectorbourse.bootstrap.runtime.NpcEquityBootstrapPlanner.EquityValuationRequestV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;

final class TestEquityValuationPortV1 implements EquityValuationPortV1 {
  static final TestEquityValuationPortV1 INSTANCE = new TestEquityValuationPortV1();

  private TestEquityValuationPortV1() {}

  @Override
  public EquityValuationEvaluationV1 evaluate(EquityValuationRequestV1 request) {
    Objects.requireNonNull(request, "request");
    EconomyCompanyProjectionV1 projection = request.projection();
    boolean markPriceAvailable =
        projection.income().presentSourceCount() > 0
            && projection.upkeep().presentSourceCount() > 0;
    String status = markPriceAvailable ? "MARK_ONLY" : "INSUFFICIENT_DATA";
    String quality = markPriceAvailable ? "MEDIUM" : "INSUFFICIENT";
    String projectionHash = projection.projectionHash();
    String lifecycleHash =
        SessionRuntimeDigest.sha256(
            "TEST_EQUITY_LIFECYCLE_V1",
            projectionHash,
            Long.toString(request.listingGameDay()),
            Long.toString(request.sharesOutstandingUnits()));
    String inputHash =
        SessionRuntimeDigest.sha256("TEST_EQUITY_INPUT_V1", projectionHash, lifecycleHash);
    String policyHash = SessionRuntimeDigest.sha256("TEST_EQUITY_POLICY_V1", "default");
    String candidateHash =
        SessionRuntimeDigest.sha256(
            "TEST_EQUITY_CANDIDATE_V1",
            inputHash,
            status,
            quality,
            Boolean.toString(markPriceAvailable));
    return new EquityValuationEvaluationV1(
        inputHash,
        projectionHash,
        lifecycleHash,
        policyHash,
        status,
        quality,
        candidateHash,
        markPriceAvailable);
  }

  @Override
  public String valuationEvidenceHash(EquityValuationEvidenceRequestV1 request) {
    Objects.requireNonNull(request, "request");
    EquityValuationEvaluationV1 candidate = request.candidate();
    List<String> fields = new ArrayList<String>();
    fields.add(candidate.projectionHash());
    fields.add(candidate.lifecycleStateHash());
    fields.add(candidate.inputHash());
    fields.add(candidate.status());
    fields.add(candidate.quality());
    fields.add(Long.toString(request.referencePriceRaw()));
    fields.add(
        Long.toString(
            request.marketCapCredits().isPresent() ? request.marketCapCredits().getAsLong() : 0L));
    fields.add(request.bootstrapPolicyHash());
    fields.add(Boolean.toString(request.fundamentalPriceAvailable()));
    if (request.repricingApplied()) {
      fields.add(request.repricingPolicyVersion().orElseThrow(AssertionError::new));
      fields.add(Long.toString(request.repricingDeductionCredits().getAsLong()));
      fields.add(Boolean.toString(request.repricingFlooredAtMinimum()));
      fields.add(disruptionFingerprint(request.disruption().orElse(null)));
    }
    return SessionRuntimeDigest.sha256(
        "TEST_EQUITY_VALUATION_EVIDENCE_V1", fields.toArray(new String[fields.size()]));
  }

  private static String disruptionFingerprint(IndustryDisruptionProjectionV1 projection) {
    if (projection == null) {
      return "none";
    }
    List<String> fields = new ArrayList<String>();
    fields.add(projection.policyVersion());
    fields.add(Integer.toString(projection.facilityCount()));
    for (IndustryDisruptionProjectionV1.FacilityValuationV1 facility : projection.facilities()) {
      fields.add(facility.facilityId());
      fields.add(optionalLongText(facility.monthlyIncomeMinorUnits()));
      fields.add(optionalLongText(facility.effectiveRemainingDisruptedDaysMilli()));
      fields.add(optionalLongText(facility.currentRemainingLostIncomeMinorUnits()));
      fields.add(optionalLongText(facility.sixtyDayIncomeLossMinorUnits()));
      fields.add(optionalLongText(facility.oneHundredTwentyDayIncomeLossMinorUnits()));
      fields.add(optionalLongText(facility.permanentDamageMinorUnits()));
      fields.add(optionalLongText(facility.restartCostMinorUnits()));
      fields.add(Integer.toString(facility.reasons().size()));
    }
    return SessionRuntimeDigest.sha256(
        "TEST_EQUITY_DISRUPTION_V1", fields.toArray(new String[fields.size()]));
  }

  private static String optionalLongText(OptionalLong value) {
    return value.isPresent() ? Long.toString(value.getAsLong()) : "none";
  }
}
