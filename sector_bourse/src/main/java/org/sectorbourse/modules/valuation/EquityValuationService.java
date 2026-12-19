/*
 * 职责：确定性的独立于博弈的基本估值服务。 缺失的收入、维护、资产负债表、中断或相关证据被保留为 明确的理由。该服务永远不会用零代替缺乏的证据，也不会写市场， 订单、帐户或分类账状态。
 * 边界：保持契约内依赖、确定性输出和不可变边界，不访问 UI、游戏 API 或外部持久化。
 * 输入输出：只使用已提交持仓、mark 和公司状态生成估值；缺失或过期证据必须显式降级。
 */
package org.sectorbourse.modules.valuation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EconomyMetricAggregateV1;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.valuation.EquityValuationBatchV1;
import org.sectorbourse.contracts.valuation.EquityValuationCandidateV1;
import org.sectorbourse.contracts.valuation.EquityValuationInputV1;
import org.sectorbourse.contracts.valuation.EquityValuationPolicyV1;
import org.sectorbourse.contracts.valuation.EquityValuationPort;
import org.sectorbourse.contracts.valuation.FairValueRangeV1;
import org.sectorbourse.contracts.valuation.RelativeValuationInputV1;
import org.sectorbourse.contracts.valuation.ValuationCandidateStatusV1;
import org.sectorbourse.contracts.valuation.ValuationComponentV1;
import org.sectorbourse.contracts.valuation.ValuationMethodKindV1;
import org.sectorbourse.contracts.valuation.ValuationQualityV1;
import org.sectorbourse.contracts.valuation.ValuationReasonCodeV1;

/**
 * 确定性的独立于博弈的基本估值服务。
 *
 * <p>缺失的收入、维护、资产负债表、中断或相关证据被保留为 明确的理由。该服务永远不会用零代替缺乏的证据，也不会写市场， 订单、帐户或分类账状态。
 */
public final class EquityValuationService implements EquityValuationPort {
  private final EquityValuationPolicyV1 policy;

  /** 使用标准风险资本政策创建服务。 */
  public EquityValuationService() {
    this(EquityValuationPolicyV1.defaultPolicy());
  }

  /**
   * 使用显式策略创建服务。
   *
   * @param policy 制定估值政策
   */
  public EquityValuationService(EquityValuationPolicyV1 policy) {
    this.policy = Objects.requireNonNull(policy, "policy");
  }

  /**
   * 返回此服务应用的不可变策略。
   *
   * @return 应用估值政策
   */
  public EquityValuationPolicyV1 policy() {
    return policy;
  }

  @Override
  public EquityValuationCandidateV1 evaluate(EquityValuationInputV1 input) {
    Objects.requireNonNull(input, "input");
    EconomyCompanyProjectionV1 projection = input.projection();
    EnumSet<ValuationReasonCodeV1> reasons = EnumSet.noneOf(ValuationReasonCodeV1.class);
    List<ValuationArithmetic.ComponentValue> components =
        new ArrayList<ValuationArithmetic.ComponentValue>();

    addCashFlowAndRevenue(projection, input, reasons, components);
    addBookValue(input, reasons, components);
    boolean disruptionPositive = inspectDisruption(projection, reasons);
    LifecycleAssessment lifecycle = inspectLifecycle(input, reasons);

    if (components.isEmpty()) {
      reasons.add(ValuationReasonCodeV1.NO_USABLE_VALUATION_METHOD);
      RatePpm confidence = confidence(input, components, lifecycle, disruptionPositive, reasons);
      return new EquityValuationCandidateV1(
          input,
          policy,
          ValuationCandidateStatusV1.INSUFFICIENT_DATA,
          ValuationQualityV1.INSUFFICIENT,
          confidence,
          Optional.<FairValueRangeV1>empty(),
          Optional.<Price>empty(),
          new ArrayList<ValuationComponentV1>(),
          new ArrayList<ValuationReasonCodeV1>(reasons));
    }

    long[] normalizedWeights = ValuationArithmetic.normalizeWeights(components);
    Optional<FairValueRangeV1> aggregate =
        ValuationArithmetic.weightedRange(
            components, normalizedWeights, projection.instrument().instrumentSpec().tickSize());
    if (!aggregate.isPresent()) {
      reasons.add(ValuationReasonCodeV1.PRICE_OUT_OF_RANGE);
      reasons.add(ValuationReasonCodeV1.NO_USABLE_VALUATION_METHOD);
      RatePpm confidence = confidence(input, components, lifecycle, disruptionPositive, reasons);
      return new EquityValuationCandidateV1(
          input,
          policy,
          ValuationCandidateStatusV1.INSUFFICIENT_DATA,
          ValuationQualityV1.INSUFFICIENT,
          confidence,
          Optional.<FairValueRangeV1>empty(),
          Optional.<Price>empty(),
          new ArrayList<ValuationComponentV1>(),
          new ArrayList<ValuationReasonCodeV1>(reasons));
    }

    List<ValuationComponentV1> componentResults =
        materializeComponents(components, normalizedWeights);
    RatePpm confidence = confidence(input, components, lifecycle, disruptionPositive, reasons);
    ValuationQualityV1 quality = quality(confidence);
    ValuationCandidateStatusV1 status =
        lifecycle.eligible && confidence.ppm() >= policy.confidence().minimumQuoteConfidence().ppm()
            ? ValuationCandidateStatusV1.QUOTE_CANDIDATE
            : ValuationCandidateStatusV1.MARK_ONLY;
    FairValueRangeV1 valueRange = aggregate.get();
    return new EquityValuationCandidateV1(
        input,
        policy,
        status,
        quality,
        confidence,
        Optional.of(valueRange),
        Optional.of(valueRange.base()),
        componentResults,
        new ArrayList<ValuationReasonCodeV1>(reasons));
  }

  @Override
  public EquityValuationBatchV1 evaluateBatch(List<EquityValuationInputV1> inputs) {
    Objects.requireNonNull(inputs, "inputs");
    List<EquityValuationCandidateV1> candidates =
        new ArrayList<EquityValuationCandidateV1>(inputs.size());
    for (EquityValuationInputV1 input : inputs) {
      candidates.add(evaluate(Objects.requireNonNull(input, "input")));
    }
    return new EquityValuationBatchV1(policy.policyHash(), candidates);
  }

  private void addCashFlowAndRevenue(
      EconomyCompanyProjectionV1 projection,
      EquityValuationInputV1 input,
      EnumSet<ValuationReasonCodeV1> reasons,
      List<ValuationArithmetic.ComponentValue> components) {
    EconomyMetricAggregateV1 income = projection.income();
    EconomyMetricAggregateV1 upkeep = projection.upkeep();
    boolean incomeComplete = income.complete() && income.sourceCount() > 0;
    boolean upkeepComplete = upkeep.complete() && upkeep.sourceCount() > 0;
    OptionalLong estimatedIncome = ValuationArithmetic.coverageAdjustedSum(income);
    OptionalLong estimatedUpkeep = ValuationArithmetic.coverageAdjustedSum(upkeep);
    if (!incomeComplete) {
      reasons.add(ValuationReasonCodeV1.INCOME_COVERAGE_PARTIAL);
    }
    if (!upkeepComplete) {
      reasons.add(ValuationReasonCodeV1.UPKEEP_COVERAGE_PARTIAL);
    }

    if (policy.earnings().isPresent()) {
      if (estimatedIncome.isPresent() && estimatedUpkeep.isPresent()) {
        OptionalLong monthlyCashFlow =
            ValuationArithmetic.checkedDifference(
                estimatedIncome.getAsLong(), estimatedUpkeep.getAsLong());
        if (!monthlyCashFlow.isPresent()) {
          reasons.add(ValuationReasonCodeV1.FIXED_POINT_OVERFLOW);
        } else if (monthlyCashFlow.getAsLong() > 0L) {
          EquityValuationPolicyV1.EarningsPolicy earnings = policy.earnings().get();
          RatePpm adjustedMultiple = adjustedEarningsMultiple(input, earnings, reasons);
          Optional<ValuationArithmetic.ComponentValue> component =
              ValuationArithmetic.capitalize(
                  monthlyCashFlow.getAsLong(),
                  earnings.annualizationMonths(),
                  adjustedMultiple,
                  earnings.rangeHalfWidth(),
                  input.sharesOutstandingUnits(),
                  projection.instrument().instrumentSpec().tickSize(),
                  ValuationMethodKindV1.OPERATING_CASH_FLOW,
                  earnings.weight());
          if (component.isPresent()) {
            components.add(component.get());
            reasons.add(ValuationReasonCodeV1.OPERATING_CASH_FLOW_AVAILABLE);
          } else {
            reasons.add(ValuationReasonCodeV1.PRICE_OUT_OF_RANGE);
          }
        } else {
          reasons.add(ValuationReasonCodeV1.OPERATING_CASH_FLOW_NON_POSITIVE);
        }
      }
    }

    if (policy.revenue().isPresent()) {
      if (!estimatedIncome.isPresent()) {
        reasons.add(ValuationReasonCodeV1.REVENUE_UNAVAILABLE);
      } else if (estimatedIncome.getAsLong() <= 0L) {
        reasons.add(ValuationReasonCodeV1.REVENUE_NON_POSITIVE);
      } else {
        EquityValuationPolicyV1.RevenuePolicy revenue = policy.revenue().get();
        Optional<ValuationArithmetic.ComponentValue> component =
            ValuationArithmetic.capitalize(
                estimatedIncome.getAsLong(),
                12,
                revenue.baseMultiple(),
                revenue.rangeHalfWidth(),
                input.sharesOutstandingUnits(),
                projection.instrument().instrumentSpec().tickSize(),
                ValuationMethodKindV1.REVENUE,
                revenue.weight());
        if (component.isPresent()) {
          components.add(component.get());
          reasons.add(ValuationReasonCodeV1.REVENUE_AVAILABLE);
        } else {
          reasons.add(ValuationReasonCodeV1.PRICE_OUT_OF_RANGE);
        }
      }
    }
  }

  private void addBookValue(
      EquityValuationInputV1 input,
      EnumSet<ValuationReasonCodeV1> reasons,
      List<ValuationArithmetic.ComponentValue> components) {
    if (!policy.bookValue().isPresent()) {
      return;
    }
    if (!input.totalAssetsMinorUnits().isPresent()) {
      reasons.add(ValuationReasonCodeV1.BALANCE_SHEET_UNAVAILABLE);
      return;
    }
    OptionalLong netAssets =
        ValuationArithmetic.checkedDifference(
            input.totalAssetsMinorUnits().getAsLong(),
            input.totalLiabilitiesMinorUnits().getAsLong());
    if (!netAssets.isPresent()) {
      reasons.add(ValuationReasonCodeV1.FIXED_POINT_OVERFLOW);
      return;
    }
    if (netAssets.getAsLong() <= 0L) {
      reasons.add(ValuationReasonCodeV1.BOOK_VALUE_NON_POSITIVE);
      return;
    }
    EquityValuationPolicyV1.BookValuePolicy book = policy.bookValue().get();
    Optional<ValuationArithmetic.ComponentValue> component =
        ValuationArithmetic.capitalize(
            netAssets.getAsLong(),
            1,
            book.baseMultiple(),
            book.rangeHalfWidth(),
            input.sharesOutstandingUnits(),
            input.projection().instrument().instrumentSpec().tickSize(),
            ValuationMethodKindV1.BOOK_VALUE,
            book.weight());
    if (component.isPresent()) {
      components.add(component.get());
      reasons.add(ValuationReasonCodeV1.BOOK_VALUE_AVAILABLE);
    } else {
      reasons.add(ValuationReasonCodeV1.PRICE_OUT_OF_RANGE);
    }
  }

  private static boolean inspectDisruption(
      EconomyCompanyProjectionV1 projection, EnumSet<ValuationReasonCodeV1> reasons) {
    EconomyMetricAggregateV1 disruption = projection.disruption();
    if (!disruption.complete()) {
      reasons.add(ValuationReasonCodeV1.DISRUPTION_COVERAGE_PARTIAL);
      return false;
    }
    if (disruption.knownSumMinorUnits() > 0L) {
      reasons.add(ValuationReasonCodeV1.DISRUPTION_PRESENT);
      return true;
    }
    return false;
  }

  private LifecycleAssessment inspectLifecycle(
      EquityValuationInputV1 input, EnumSet<ValuationReasonCodeV1> reasons) {
    EquityValuationPolicyV1.LifecycleGate gate = policy.lifecycle();
    boolean eligible = true;
    if (gate.requireListed() && !input.lifecycle().listed()) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_NOT_LISTED);
    }
    if (gate.requireActiveInstrument()
        && input.lifecycle().instrumentLifecycle() != InstrumentLifecycle.ACTIVE) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_INSTRUMENT_NOT_ACTIVE);
    }
    if (input.projection().instrument().instrumentSpec().status() != InstrumentStatus.ACTIVE) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.INSTRUMENT_SPEC_NOT_ACTIVE);
    }
    if (gate.requirePresentMarket()
        && input.lifecycle().marketExistence() != MarketExistence.PRESENT) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_MARKET_NOT_PRESENT);
    }
    if (gate.requireValidObservation()
        && input.lifecycle().observationQuality() != ObservationQuality.VALID) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_OBSERVATION_NOT_VALID);
    }
    if (gate.requireMatureHistory()
        && input.lifecycle().historyMaturity() != HistoryMaturity.MATURE) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_HISTORY_NOT_MATURE);
    }
    if (gate.rejectOwnershipReview()
        && input.lifecycle().ownershipReview() == OwnershipReview.REVIEW) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_OWNERSHIP_REVIEW);
    }
    if (gate.requireNoBlockers() && !input.lifecycle().blockers().isEmpty()) {
      eligible = false;
      reasons.add(ValuationReasonCodeV1.LIFECYCLE_BLOCKERS_PRESENT);
    }
    return new LifecycleAssessment(eligible);
  }

  private RatePpm adjustedEarningsMultiple(
      EquityValuationInputV1 input,
      EquityValuationPolicyV1.EarningsPolicy earnings,
      EnumSet<ValuationReasonCodeV1> reasons) {
    if (!input.relativeContext().isPresent()) {
      return earnings.baseMultiple();
    }
    RelativeValuationInputV1 relativeInput = input.relativeContext().get();
    EquityValuationPolicyV1.RelativePolicy relativePolicy = policy.relative();
    BigInteger blended =
        BigInteger.valueOf(earnings.baseMultiple().ppm())
            .multiply(BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR));
    boolean insufficientSample = false;

    if (relativeInput.sectorTrailingPe().isPresent()) {
      if (relativeInput.sectorSampleCount() < relativePolicy.minimumSectorSamples()) {
        insufficientSample = true;
      } else {
        long weight = relativePolicy.sectorWeight().ppm();
        blended =
            blended.add(
                BigInteger.valueOf(relativeInput.sectorTrailingPe().get().ppm())
                    .subtract(BigInteger.valueOf(earnings.baseMultiple().ppm()))
                    .multiply(BigInteger.valueOf(weight)));
        reasons.add(ValuationReasonCodeV1.RELATIVE_SECTOR_APPLIED);
      }
    }
    if (relativeInput.indexTrailingPe().isPresent()) {
      if (relativeInput.indexSampleCount() < relativePolicy.minimumIndexSamples()) {
        insufficientSample = true;
      } else {
        long weight = relativePolicy.indexWeight().ppm();
        blended =
            blended.add(
                BigInteger.valueOf(relativeInput.indexTrailingPe().get().ppm())
                    .subtract(BigInteger.valueOf(earnings.baseMultiple().ppm()))
                    .multiply(BigInteger.valueOf(weight)));
        reasons.add(ValuationReasonCodeV1.RELATIVE_INDEX_APPLIED);
      }
    }
    if (insufficientSample) {
      reasons.add(ValuationReasonCodeV1.RELATIVE_SAMPLE_INSUFFICIENT);
    }
    long adjusted = blended.divide(BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR)).longValueExact();
    long bounded =
        Math.max(
            earnings.minimumMultiple().ppm(), Math.min(earnings.maximumMultiple().ppm(), adjusted));
    if (bounded != adjusted) {
      reasons.add(ValuationReasonCodeV1.RELATIVE_MULTIPLE_CLAMPED);
    }
    return RatePpm.ofPpm(bounded);
  }

  private RatePpm confidence(
      EquityValuationInputV1 input,
      List<ValuationArithmetic.ComponentValue> components,
      LifecycleAssessment lifecycle,
      boolean disruptionPositive,
      EnumSet<ValuationReasonCodeV1> reasons) {
    long availableWeight = 0L;
    for (ValuationArithmetic.ComponentValue component : components) {
      availableWeight += component.configuredWeight().ppm();
    }
    long value =
        ValuationArithmetic.scaledConfidence(
            policy.confidence().baseConfidence(),
            availableWeight,
            policy.totalConfiguredWeightPpm());
    boolean degradedFinancials =
        reasons.contains(ValuationReasonCodeV1.INCOME_COVERAGE_PARTIAL)
            || reasons.contains(ValuationReasonCodeV1.UPKEEP_COVERAGE_PARTIAL)
            || reasons.contains(ValuationReasonCodeV1.DISRUPTION_COVERAGE_PARTIAL)
            || reasons.contains(ValuationReasonCodeV1.RELATIVE_SAMPLE_INSUFFICIENT)
            || reasons.contains(ValuationReasonCodeV1.PRICE_OUT_OF_RANGE)
            || reasons.contains(ValuationReasonCodeV1.FIXED_POINT_OVERFLOW);
    boolean degradedLifecycle =
        input.lifecycle().observationQuality() != ObservationQuality.VALID
            || input.lifecycle().historyMaturity() != HistoryMaturity.MATURE
            || input.lifecycle().ownershipReview() == OwnershipReview.REVIEW;
    value =
        ValuationArithmetic.subtractPenalties(
            value,
            degradedFinancials ? policy.confidence().degradedDataPenalty().ppm() : 0L,
            degradedLifecycle ? policy.confidence().degradedDataPenalty().ppm() : 0L,
            lifecycle.eligible ? 0L : policy.confidence().lifecyclePenalty().ppm(),
            disruptionPositive ? policy.confidence().disruptionPenalty().ppm() : 0L);
    return RatePpm.ofUnitInterval(value);
  }

  private ValuationQualityV1 quality(RatePpm confidence) {
    if (confidence.ppm() >= policy.confidence().highQualityThreshold().ppm()) {
      return ValuationQualityV1.HIGH;
    }
    if (confidence.ppm() >= policy.confidence().mediumQualityThreshold().ppm()) {
      return ValuationQualityV1.MEDIUM;
    }
    return ValuationQualityV1.LOW;
  }

  private static List<ValuationComponentV1> materializeComponents(
      List<ValuationArithmetic.ComponentValue> components, long[] normalizedWeights) {
    List<ValuationComponentV1> values = new ArrayList<ValuationComponentV1>(components.size());
    for (int index = 0; index < components.size(); index++) {
      ValuationArithmetic.ComponentValue component = components.get(index);
      values.add(
          new ValuationComponentV1(
              component.kind(),
              component.configuredWeight(),
              RatePpm.ofUnitInterval(normalizedWeights[index]),
              component.appliedMultiple(),
              component.valueRange()));
    }
    return values;
  }

  private static final class LifecycleAssessment {
    private final boolean eligible;

    private LifecycleAssessment(boolean eligible) {
      this.eligible = eligible;
    }
  }
}
