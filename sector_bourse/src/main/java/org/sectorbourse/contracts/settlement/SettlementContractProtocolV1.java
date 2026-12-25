/*
 * 职责：把结算契约对象映射为 ABI156 生成请求并取回 Rust 校验、排序与规范哈希结果。
 * 边界：只搬运字段和枚举名称，不实现哈希公式、排序、经济派生或状态校验。
 */
package org.sectorbourse.contracts.settlement;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.sectorbourse.contracts.ledger.ContractClosureProtocolV1;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import sxb.protocol.SxbContractClosureBatchIdentityHashRequestV1T;
import sxb.protocol.SxbContractClosureCashflowHashRequestV1T;
import sxb.protocol.SxbContractClosureCashflowRequestV1T;
import sxb.protocol.SxbContractClosureCashflowResponseV1T;
import sxb.protocol.SxbContractClosureClosingPriceHistoryRequestV1T;
import sxb.protocol.SxbContractClosureClosingPriceHistoryResponseV1T;
import sxb.protocol.SxbContractClosureClosingPriceSampleDataV1T;
import sxb.protocol.SxbContractClosureDerivedIdRequestV1T;
import sxb.protocol.SxbContractClosureExactCandidateKeyRequestV1T;
import sxb.protocol.SxbContractClosureExecutionBatchHashRequestV1T;
import sxb.protocol.SxbContractClosureExecutionBatchRequestV1T;
import sxb.protocol.SxbContractClosureExecutionPlanHashRequestV1T;
import sxb.protocol.SxbContractClosureExecutionPlanRequestV1T;
import sxb.protocol.SxbContractClosureExecutionQueueHashRequestV1T;
import sxb.protocol.SxbContractClosureExecutionQueueRequestV1T;
import sxb.protocol.SxbContractClosureFeePolicyRequestV1T;
import sxb.protocol.SxbContractClosureLiquidityQuoteRequestV1T;
import sxb.protocol.SxbContractClosurePlanRefRequestV1T;
import sxb.protocol.SxbContractClosurePostingsHashRequestV1T;
import sxb.protocol.SxbContractClosurePriceRecordRequestV1T;
import sxb.protocol.SxbContractClosurePriceRecordResponseV1T;
import sxb.protocol.SxbContractClosurePriceSampleDataV1T;
import sxb.protocol.SxbContractClosureQuoteUsableRequestV1T;
import sxb.protocol.SxbContractClosureReferencePricePolicyRequestV1T;
import sxb.protocol.SxbContractClosureRequestBodyV1KindV1;
import sxb.protocol.SxbContractClosureRequestBodyV1T;
import sxb.protocol.SxbContractClosureResponseBodyV1KindV1;
import sxb.protocol.SxbContractClosureResponseBodyV1T;
import sxb.protocol.SxbContractClosureSampleWindowHashRequestV1T;
import sxb.protocol.SxbContractClosureScalarResponseV1T;
import sxb.protocol.SxbContractClosureSettlementCommandRequestV1T;
import sxb.protocol.SxbContractClosureSettlementResultHashRequestV1T;
import sxb.protocol.SxbContractClosureTerminationEventRequestV1T;

/** 结算 ABI156 的包内生成式映射。 */
final class SettlementContractProtocolV1 {
  private SettlementContractProtocolV1() {}

  static SxbContractClosureClosingPriceHistoryResponseV1T closingPriceHistory(
      SxbContractClosureClosingPriceHistoryRequestV1T request) {
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.ClosingPriceHistory,
            action -> action.setClosingPriceHistoryRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.ClosingPriceHistory)
        .getClosingPriceHistoryResponse();
  }

  static SxbContractClosurePriceRecordResponseV1T priceRecord(
      SxbContractClosurePriceRecordRequestV1T request) {
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.PriceRecord,
            action -> action.setPriceRecordRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.PriceRecord)
        .getPriceRecordResponse();
  }

  static SxbContractClosurePriceSampleDataV1T priceSample(
      SxbContractClosurePriceSampleDataV1T request) {
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.PriceSample,
            action -> action.setPriceSampleRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.PriceSample)
        .getPriceSampleResponse();
  }

  static SxbContractClosureCashflowResponseV1T cashflow(
      SxbContractClosureCashflowRequestV1T request) {
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.Cashflow,
            action -> action.setCashflowRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.Cashflow).getCashflowResponse();
  }

  static String referencePricePolicyHash(
      String policyId,
      int policyVersion,
      TerminationKindV1 terminationKind,
      TerminationValueKindV1 valueKind,
      int targetWindowDays,
      int minimumCertifiedDays,
      int maxLatestSnapshotAgeDays,
      int maxDeferredCollectionDays,
      TerminationMedianRuleV1 medianRule,
      long priceQuantumRaw,
      TerminationPriceFallbackV1 fallback,
      String algorithmVersion) {
    SxbContractClosureReferencePricePolicyRequestV1T request =
        new SxbContractClosureReferencePricePolicyRequestV1T();
    request.setPolicyId(Objects.requireNonNull(policyId, "policyId"));
    request.setPolicyVersion(policyVersion);
    request.setTerminationKind(Objects.requireNonNull(terminationKind, "terminationKind").name());
    request.setValueKind(Objects.requireNonNull(valueKind, "valueKind").name());
    request.setTargetWindowDays(targetWindowDays);
    request.setMinimumCertifiedDays(minimumCertifiedDays);
    request.setMaxLatestSnapshotAgeDays(maxLatestSnapshotAgeDays);
    request.setMaxDeferredCollectionDays(maxDeferredCollectionDays);
    request.setMedianRule(Objects.requireNonNull(medianRule, "medianRule").name());
    request.setPriceQuantumRaw(priceQuantumRaw);
    request.setFallback(Objects.requireNonNull(fallback, "fallback").name());
    request.setAlgorithmVersion(Objects.requireNonNull(algorithmVersion, "algorithmVersion"));
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ReferencePricePolicy,
        action -> action.setReferencePricePolicyRequest(request));
  }

  static String referencePricePolicyHash(TerminationReferencePricePolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    return referencePricePolicyHash(
        policy.policyId(),
        policy.policyVersion(),
        policy.terminationKind(),
        policy.valueKind(),
        policy.targetWindowDays(),
        policy.minimumCertifiedDays(),
        policy.maxLatestSnapshotAgeDays(),
        policy.maxDeferredCollectionDays(),
        policy.medianRule(),
        policy.priceQuantum().raw(),
        policy.fallback(),
        policy.algorithmVersion());
  }

  static String closingPriceHistoryHash(CommittedClosingPriceHistoryV1 history) {
    Objects.requireNonNull(history, "history");
    SxbContractClosureClosingPriceHistoryRequestV1T request =
        new SxbContractClosureClosingPriceHistoryRequestV1T();
    request.setInstrumentId(history.instrumentId());
    request.setThroughGameDay(history.throughGameDay());
    request.setStatus(history.status().name());
    List<CommittedClosingPriceSnapshotV1> samples = history.samples();
    SxbContractClosureClosingPriceSampleDataV1T[] encoded =
        new SxbContractClosureClosingPriceSampleDataV1T[samples.size()];
    for (int index = 0; index < samples.size(); index++) {
      encoded[index] = wireClosingPriceSample(samples.get(index));
    }
    request.setSamples(encoded);
    return Objects.requireNonNull(closingPriceHistory(request).getHistoryHash(), "historyHash");
  }

  static String sampleWindowHash(
      List<TerminationPriceSampleV1> samples,
      long collectionEndGameDay,
      TerminationReferencePricePolicyV1 policy) {
    Objects.requireNonNull(samples, "samples");
    Objects.requireNonNull(policy, "policy");
    SxbContractClosurePriceSampleDataV1T[] encoded =
        new SxbContractClosurePriceSampleDataV1T[samples.size()];
    for (int index = 0; index < samples.size(); index++) {
      encoded[index] = wirePriceSample(samples.get(index));
    }
    SxbContractClosureSampleWindowHashRequestV1T request =
        new SxbContractClosureSampleWindowHashRequestV1T();
    request.setSamples(encoded);
    request.setCollectionEndGameDay(collectionEndGameDay);
    request.setPolicy(wirePolicy(policy));
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.SampleWindowHash,
        action -> action.setSampleWindowHashRequest(request));
  }

  static String exactCandidateKey(
      String recordSeriesId,
      long collectionEndGameDay,
      String sampleWindowHash,
      String policyHash,
      int policyVersion,
      String algorithmVersion) {
    SxbContractClosureExactCandidateKeyRequestV1T request =
        new SxbContractClosureExactCandidateKeyRequestV1T();
    request.setRecordSeriesId(Objects.requireNonNull(recordSeriesId, "recordSeriesId"));
    request.setCollectionEndGameDay(collectionEndGameDay);
    request.setSampleWindowHash(Objects.requireNonNull(sampleWindowHash, "sampleWindowHash"));
    request.setPolicyHash(Objects.requireNonNull(policyHash, "policyHash"));
    request.setPolicyVersion(policyVersion);
    request.setAlgorithmVersion(Objects.requireNonNull(algorithmVersion, "algorithmVersion"));
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExactCandidateKey,
        action -> action.setExactCandidateKeyRequest(request));
  }

  static String feePolicyHash(SxbContractClosureFeePolicyRequestV1T request) {
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.FeePolicy,
        action -> action.setFeePolicyRequest(request));
  }

  static String executionPlanHash(SxbContractClosureExecutionPlanRequestV1T request) {
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExecutionPlan,
        action -> action.setExecutionPlanRequest(request));
  }

  static String executionPlanHash(TerminationExecutionPlanV1 plan) {
    SxbContractClosureExecutionPlanHashRequestV1T request =
        new SxbContractClosureExecutionPlanHashRequestV1T();
    request.setPlanSchemaVersion(plan.planSchemaVersion());
    request.setCanonicalEncodingVersion(plan.canonicalEncodingVersion());
    request.setPlanId(plan.planId());
    request.setIdempotencyKey(plan.idempotencyKey());
    request.setPlanPolicyVersion(plan.planPolicyVersion());
    request.setTerminationEventId(plan.terminationEventId());
    request.setTerminationPriceRecordId(plan.terminationPriceRecordId());
    request.setRecordSeriesId(plan.recordSeriesId());
    request.setRecordVersion(plan.recordVersion());
    request.setRecordHash(plan.recordHash());
    request.setInstrumentId(plan.instrumentId());
    request.setScopeKind(plan.scopeKind().name());
    request.setScopeId(plan.scopeId());
    request.setTerminationKind(plan.terminationKind().name());
    request.setGameDay(plan.gameDay());
    request.setSettlementMode(plan.settlementMode().name());
    request.setFeePolicyId(plan.feePolicyId());
    request.setFeePolicyVersion(plan.feePolicyVersion());
    request.setFeePolicyHash(plan.feePolicyHash());
    request.setSettlementFeeRatePpm(plan.settlementFeeRate().ppm());
    request.setFixedFeeMinorUnits(plan.fixedFee().minorUnits());
    request.setExplicitTerminationHaircutMinorUnits(plan.explicitTerminationHaircut().minorUnits());
    request.setSettlementBudgetPolicyId(plan.settlementBudgetPolicyId());
    request.setSettlementQueuePolicyVersion(plan.settlementQueuePolicyVersion());
    request.setSettlementBudgetPolicyHash(plan.settlementBudgetPolicyHash());
    request.setIssuedTick(plan.issuedTick());
    request.setStateGeneration(plan.stateGeneration());
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExecutionPlanHash,
        action -> action.setExecutionPlanHashRequest(request));
  }

  static String executionQueueHash(SxbContractClosureExecutionQueueRequestV1T request) {
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExecutionQueue,
        action -> action.setExecutionQueueRequest(request));
  }

  static String executionQueueHash(TerminationExecutionQueueV1 queue) {
    SxbContractClosureExecutionQueueHashRequestV1T request =
        new SxbContractClosureExecutionQueueHashRequestV1T();
    request.setQueueId(queue.queueId());
    request.setPlanId(queue.plan().planId());
    request.setPlanHash(queue.plan().planHash());
    request.setAccountId(queue.accountId());
    request.setPriceRecordId(queue.priceRecordId());
    request.setRecordSeriesId(queue.recordSeriesId());
    request.setRecordVersion(queue.recordVersion());
    request.setRecordHash(queue.recordHash());
    request.setGameDay(queue.gameDay());
    request.setCollectionEndGameDay(queue.collectionEndGameDay());
    request.setSampleWindowHash(queue.sampleWindowHash());
    request.setRecordStateGeneration(queue.recordStateGeneration());
    request.setLastQuoteStateGeneration(queue.lastQuoteStateGeneration());
    request.setLastCommittedStateGeneration(queue.lastCommittedStateGeneration());
    request.setPreSettlementRemainingUnits(queue.preSettlementRemaining().units());
    request.setSettledQuantityUnits(queue.settledQuantity().units());
    request.setRemainingQuantityUnits(queue.remainingQuantity().units());
    request.setNextBatchSequence(queue.nextBatchSequence());
    request.setLastCommittedBatchSequence(queue.lastCommittedBatchSequence());
    request.setLastQuoteId(queue.lastQuoteId().orElse(null));
    request.setStatus(queue.status().name());
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExecutionQueueHash,
        action -> action.setExecutionQueueHashRequest(request));
  }

  static String executionBatchHash(SxbContractClosureExecutionBatchRequestV1T request) {
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExecutionBatch,
        action -> action.setExecutionBatchRequest(request));
  }

  static String executionBatchHash(TerminationExecutionBatchV1 batch) {
    SxbContractClosureExecutionBatchHashRequestV1T request =
        new SxbContractClosureExecutionBatchHashRequestV1T();
    request.setBatchId(batch.batchId());
    request.setPlanId(batch.plan().planId());
    request.setPlanHash(batch.plan().planHash());
    request.setQuoteId(batch.quoteId());
    request.setQuoteHash(batch.quoteHash());
    request.setAccountId(batch.accountId());
    request.setBatchSequence(batch.batchSequence());
    request.setSettlementGameDay(batch.settlementGameDay());
    request.setStateGeneration(batch.stateGeneration());
    request.setMarketEvidenceHash(batch.marketEvidenceHash());
    request.setTerminationBatchIdentityHash(batch.terminationBatchIdentityHash());
    request.setBatchQuantityUnits(batch.batchQuantity().units());
    request.setBatchNotionalMinorUnits(batch.batchNotional().minorUnits());
    request.setReferencePriceRaw(batch.referencePrice().raw());
    request.setCashflowVersion(batch.cashflowVersion());
    request.setCashflowPayloadHash(batch.cashflowPayloadHash());
    request.setSettlementCashflowId(batch.settlementCashflowId());
    request.setLedgerTransactionId(batch.ledgerTransactionId());
    request.setIdempotencyKey(batch.idempotencyKey());
    request.setStatus(batch.status().name());
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.ExecutionBatchHash,
        action -> action.setExecutionBatchHashRequest(request));
  }

  static String postingsHash(List<LedgerPosting> postings) {
    Objects.requireNonNull(postings, "postings");
    sxb.protocol.SxbContractClosureLedgerPostingRequestV1T[] encoded =
        new sxb.protocol.SxbContractClosureLedgerPostingRequestV1T[postings.size()];
    for (int index = 0; index < postings.size(); index++) {
      encoded[index] = ContractClosureProtocolV1.encodeLedgerPosting(postings.get(index));
    }
    SxbContractClosurePostingsHashRequestV1T request =
        new SxbContractClosurePostingsHashRequestV1T();
    request.setPostings(encoded);
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.PostingsHash,
        action -> action.setPostingsHashRequest(request));
  }

  static SxbContractClosureCashflowResponseV1T cashflow(
      String cashflowId,
      String idempotencyKey,
      String terminationBatchIdentityHash,
      SxbContractClosurePlanRefRequestV1T plan,
      SxbContractClosurePriceRecordRequestV1T record,
      SxbContractClosureLiquidityQuoteRequestV1T quote,
      String accountId,
      int batchSequence,
      int cashflowVersion,
      long settlementGameDay,
      long stateGeneration,
      long settledQuantityUnits,
      long referencePriceRaw,
      long grossNotionalMinorUnits,
      long explicitHaircutMinorUnits,
      long grossCashflowMinorUnits,
      long carryingAmountMinorUnits,
      long terminationFeeMinorUnits,
      long cashDecreaseMinorUnits,
      long debtIncreaseMinorUnits,
      long beforePositionVersion,
      String beforePositionHash,
      long afterPositionVersion,
      String afterPositionHash,
      sxb.protocol.SxbContractClosureLedgerTransactionRequestV1T ledgerTransaction) {
    SxbContractClosureCashflowRequestV1T request = new SxbContractClosureCashflowRequestV1T();
    request.setCashflowId(Objects.requireNonNull(cashflowId, "cashflowId"));
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setTerminationBatchIdentityHash(
        Objects.requireNonNull(terminationBatchIdentityHash, "terminationBatchIdentityHash"));
    request.setPlan(Objects.requireNonNull(plan, "plan"));
    request.setRecord(Objects.requireNonNull(record, "record"));
    request.setQuote(Objects.requireNonNull(quote, "quote"));
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setBatchSequence(batchSequence);
    request.setCashflowVersion(cashflowVersion);
    request.setSettlementGameDay(settlementGameDay);
    request.setStateGeneration(stateGeneration);
    request.setSettledQuantityUnits(settledQuantityUnits);
    request.setReferencePriceRaw(referencePriceRaw);
    request.setGrossNotionalMinorUnits(grossNotionalMinorUnits);
    request.setExplicitHaircutMinorUnits(explicitHaircutMinorUnits);
    request.setGrossCashflowMinorUnits(grossCashflowMinorUnits);
    request.setCarryingAmountMinorUnits(carryingAmountMinorUnits);
    request.setTerminationFeeMinorUnits(terminationFeeMinorUnits);
    request.setCashDecreaseMinorUnits(cashDecreaseMinorUnits);
    request.setDebtIncreaseMinorUnits(debtIncreaseMinorUnits);
    request.setBeforePositionVersion(beforePositionVersion);
    request.setBeforePositionHash(Objects.requireNonNull(beforePositionHash, "beforePositionHash"));
    request.setAfterPositionVersion(afterPositionVersion);
    request.setAfterPositionHash(Objects.requireNonNull(afterPositionHash, "afterPositionHash"));
    request.setLedgerTransaction(Objects.requireNonNull(ledgerTransaction, "ledgerTransaction"));
    return cashflow(request);
  }

  static String cashflowPayloadHash(SettlementCashflowV1 cashflow) {
    SxbContractClosureCashflowHashRequestV1T request =
        new SxbContractClosureCashflowHashRequestV1T();
    request.setCashflowSchemaVersion(cashflow.cashflowSchemaVersion());
    request.setIdentitySchemaVersion(cashflow.identitySchemaVersion());
    request.setCashflowId(cashflow.cashflowId());
    request.setIdempotencyKey(cashflow.idempotencyKey());
    request.setTerminationBatchIdentityHash(cashflow.terminationBatchIdentityHash());
    request.setPlanId(cashflow.planId());
    request.setPlanHash(cashflow.planHash());
    request.setQuoteId(cashflow.quoteId());
    request.setQuoteHash(cashflow.quoteHash());
    request.setAccountId(cashflow.accountId());
    request.setBatchSequence(cashflow.batchSequence());
    request.setCashflowVersion(cashflow.cashflowVersion());
    request.setTerminationPriceRecordId(cashflow.terminationPriceRecordId());
    request.setRecordSeriesId(cashflow.recordSeriesId());
    request.setRecordVersion(cashflow.recordVersion());
    request.setRecordHash(cashflow.recordHash());
    request.setGameDay(cashflow.gameDay());
    request.setCollectionEndGameDay(cashflow.collectionEndGameDay());
    request.setSampleWindowHash(cashflow.sampleWindowHash());
    request.setRecordStateGeneration(cashflow.recordStateGeneration());
    request.setSettlementGameDay(cashflow.settlementGameDay());
    request.setStateGeneration(cashflow.stateGeneration());
    request.setInstrumentId(cashflow.instrumentId());
    request.setSettledQuantityUnits(cashflow.settledQuantity().units());
    request.setReferencePriceRaw(cashflow.referencePrice().raw());
    request.setGrossNotionalMinorUnits(cashflow.grossNotional().minorUnits());
    request.setExplicitHaircutMinorUnits(cashflow.explicitHaircut().minorUnits());
    request.setGrossCashflowMinorUnits(cashflow.grossCashflow().minorUnits());
    request.setCarryingAmountMinorUnits(cashflow.carryingAmount().minorUnits());
    request.setTerminationFeeMinorUnits(cashflow.terminationFee().minorUnits());
    request.setNetCashflowMinorUnits(cashflow.netCashflow().minorUnits());
    request.setCashIncreaseMinorUnits(cashflow.cashIncrease().minorUnits());
    request.setCashDecreaseMinorUnits(cashflow.cashDecrease().minorUnits());
    request.setDebtIncreaseMinorUnits(cashflow.debtIncrease().minorUnits());
    request.setRealizedPnlMinorUnits(cashflow.realizedPnl().minorUnits());
    request.setBeforePositionVersion(cashflow.beforePositionVersion());
    request.setBeforePositionHash(cashflow.beforePositionHash());
    request.setAfterPositionVersion(cashflow.afterPositionVersion());
    request.setAfterPositionHash(cashflow.afterPositionHash());
    request.setLedgerTransactionId(cashflow.ledgerTransactionId());
    request.setPostingsHash(cashflow.postingsHash());
    request.setStatus(cashflow.status().name());
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.CashflowHash,
        action -> action.setCashflowHashRequest(request));
  }

  static String settlementCommandHash(SxbContractClosureSettlementCommandRequestV1T request) {
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.SettlementCommand,
        action -> action.setSettlementCommandRequest(request));
  }

  static String settlementCommandHash(TerminationSettlementCommandV1 command) {
    SxbContractClosureSettlementCommandRequestV1T request =
        new SxbContractClosureSettlementCommandRequestV1T();
    request.setIdempotencyKey(command.idempotencyKey());
    request.setAccountId(command.accountId());
    request.setCompanyId(command.companyId());
    request.setInstrumentId(command.instrumentId());
    request.setPlanId(command.planId());
    request.setQuoteId(command.quoteId());
    request.setQuoteHash(command.quoteHash());
    request.setExpectedCompanyStateHash(command.expectedCompanyStateHash());
    request.setExpectedMarketEvidenceHash(command.expectedMarketEvidenceHash());
    request.setExpectedGenerationId(command.expectedGenerationId().value());
    request.setSettlementGameDay(command.settlementGameDay());
    request.setStateGeneration(command.stateGeneration());
    return settlementCommandHash(request);
  }

  static String settlementResultHash(TerminationSettlementResultV1 result) {
    SxbContractClosureSettlementResultHashRequestV1T request =
        new SxbContractClosureSettlementResultHashRequestV1T();
    request.setStatus(result.status().name());
    request.setBatchId(result.batch().map(TerminationExecutionBatchV1::batchId).orElse(null));
    request.setCashflowId(result.cashflow().map(SettlementCashflowV1::cashflowId).orElse(null));
    request.setQueueId(result.queue().map(TerminationExecutionQueueV1::queueId).orElse(null));
    request.setReasonCode(result.reasonCode().map(Enum::name).orElse(null));
    request.setRecoveryEvidence(result.recoveryEvidence().orElse(null));
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.SettlementResultHash,
        action -> action.setSettlementResultHashRequest(request));
  }

  static String liquidityQuoteHash(SxbContractClosureLiquidityQuoteRequestV1T request) {
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.LiquidityQuote,
        action -> action.setLiquidityQuoteRequest(request));
  }

  static String liquidityQuoteHash(TerminationLiquidityQuoteV1 quote) {
    return liquidityQuoteHash(wireLiquidityQuote(quote));
  }

  static boolean quoteUsable(
      TerminationLiquidityQuoteStatusV1 status, long expiresAtTick, long tick) {
    SxbContractClosureQuoteUsableRequestV1T request = new SxbContractClosureQuoteUsableRequestV1T();
    request.setStatus(Objects.requireNonNull(status, "status").name());
    request.setExpiresAtTick(expiresAtTick);
    request.setTick(tick);
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.QuoteUsable,
            action -> action.setQuoteUsableRequest(request));
    SxbContractClosureScalarResponseV1T response =
        requireKind(body, SxbContractClosureResponseBodyV1KindV1.Scalar).getScalarResponse();
    return response.getValue() != 0L;
  }

  static String terminationBatchIdentityHash(
      TerminationExecutionPlanRefV1 plan,
      TerminationPriceRecordV1 record,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    SxbContractClosureBatchIdentityHashRequestV1T request =
        new SxbContractClosureBatchIdentityHashRequestV1T();
    request.setPlan(wirePlanRef(plan));
    request.setRecordId(record.recordId());
    request.setRecordSeriesId(record.recordSeriesId());
    request.setRecordVersion(record.recordVersion());
    request.setRecordHash(record.recordHash());
    request.setGameDay(record.gameDay());
    request.setCollectionEndGameDay(record.collectionEndGameDay());
    request.setSampleWindowHash(record.sampleWindowHash());
    request.setRecordStateGeneration(record.stateGeneration());
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setBatchSequence(batchSequence);
    request.setMarketEvidenceHash(Objects.requireNonNull(marketEvidenceHash, "marketEvidenceHash"));
    request.setStateGeneration(stateGeneration);
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.BatchIdentityHash,
        action -> action.setBatchIdentityHashRequest(request));
  }

  static String terminationBatchIdentityHash(
      TerminationExecutionPlanRefV1 plan,
      TerminationLiquidityQuoteV1 quote,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    SxbContractClosureBatchIdentityHashRequestV1T request =
        new SxbContractClosureBatchIdentityHashRequestV1T();
    request.setPlan(wirePlanRef(plan));
    request.setRecordId(quote.terminationPriceRecordId());
    request.setRecordSeriesId(quote.recordSeriesId());
    request.setRecordVersion(quote.recordVersion());
    request.setRecordHash(quote.recordHash());
    request.setGameDay(quote.gameDay());
    request.setCollectionEndGameDay(quote.collectionEndGameDay());
    request.setSampleWindowHash(quote.sampleWindowHash());
    request.setRecordStateGeneration(quote.recordStateGeneration());
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setBatchSequence(batchSequence);
    request.setMarketEvidenceHash(Objects.requireNonNull(marketEvidenceHash, "marketEvidenceHash"));
    request.setStateGeneration(stateGeneration);
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.BatchIdentityHash,
        action -> action.setBatchIdentityHashRequest(request));
  }

  static String derivedId(String domain, String canonicalInput) {
    SxbContractClosureDerivedIdRequestV1T request = new SxbContractClosureDerivedIdRequestV1T();
    request.setDomain(Objects.requireNonNull(domain, "domain"));
    request.setCanonicalInput(Objects.requireNonNull(canonicalInput, "canonicalInput"));
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.DerivedId,
        action -> action.setDerivedIdRequest(request));
  }

  static String eventHash(CompanyTerminationEventV1 event) {
    SxbContractClosureTerminationEventRequestV1T request =
        new SxbContractClosureTerminationEventRequestV1T();
    request.setEventId(event.eventId());
    request.setIdempotencyKey(event.idempotencyKey());
    request.setCompanyId(event.companyId());
    request.setInstrumentId(event.instrumentId());
    request.setKind(event.kind().name());
    request.setGameDay(event.gameDay());
    request.setCompanyStateHash(event.companyStateHash());
    request.setSourceEvidenceHash(event.sourceEvidenceHash());
    request.setFeePolicyHash(event.feePolicyHash());
    request.setTerminationFeeMinorUnits(event.terminationFee().minorUnits());
    request.setEventHash(event.eventHash());
    return invokeHash(
        SxbContractClosureRequestBodyV1KindV1.TerminationEvent,
        action -> action.setTerminationEventRequest(request));
  }

  static SxbContractClosureClosingPriceSampleDataV1T wireClosingPriceSample(
      CommittedClosingPriceSnapshotV1 sample) {
    SxbContractClosureClosingPriceSampleDataV1T wire =
        new SxbContractClosureClosingPriceSampleDataV1T();
    wire.setSnapshotId(sample.snapshotId());
    wire.setInstrumentId(sample.instrumentId());
    wire.setGameDay(sample.gameDay());
    wire.setOfficialCloseRaw(sample.officialClose().raw());
    wire.setCommittedTick(sample.committedTick());
    wire.setStateVersion(sample.stateVersion());
    wire.setSourceHash(sample.sourceHash());
    wire.setCertified(sample.certified());
    return wire;
  }

  static CommittedClosingPriceSnapshotV1 mapClosingPriceSample(
      SxbContractClosureClosingPriceSampleDataV1T sample) {
    return new CommittedClosingPriceSnapshotV1(
        Objects.requireNonNull(sample.getSnapshotId(), "snapshotId"),
        Objects.requireNonNull(sample.getInstrumentId(), "instrumentId"),
        sample.getGameDay(),
        org.sectorbourse.contracts.market.Price.ofRaw(sample.getOfficialCloseRaw()),
        sample.getCommittedTick(),
        sample.getStateVersion(),
        Objects.requireNonNull(sample.getSourceHash(), "sourceHash"),
        sample.getCertified());
  }

  static SxbContractClosurePriceSampleDataV1T wirePriceSample(TerminationPriceSampleV1 sample) {
    SxbContractClosurePriceSampleDataV1T wire = new SxbContractClosurePriceSampleDataV1T();
    wire.setSnapshotId(sample.snapshotId());
    wire.setGameDay(sample.gameDay());
    wire.setRawValueRaw(sample.rawValue().raw());
    wire.setAdjustedValueRaw(sample.adjustedValue().raw());
    wire.setEffectiveWeightPpm(sample.effectiveWeight().ppm());
    wire.setSourceHash(sample.sourceHash());
    wire.setCertificationStatus(sample.certificationStatus().name());
    return wire;
  }

  static TerminationPriceSampleV1 mapPriceSample(SxbContractClosurePriceSampleDataV1T sample) {
    return TerminationPriceSampleV1.fromRustProjected(sample);
  }

  static SxbContractClosureReferencePricePolicyRequestV1T wirePolicy(
      TerminationReferencePricePolicyV1 policy) {
    SxbContractClosureReferencePricePolicyRequestV1T wire =
        new SxbContractClosureReferencePricePolicyRequestV1T();
    wire.setPolicyId(policy.policyId());
    wire.setPolicyVersion(policy.policyVersion());
    wire.setTerminationKind(policy.terminationKind().name());
    wire.setValueKind(policy.valueKind().name());
    wire.setTargetWindowDays(policy.targetWindowDays());
    wire.setMinimumCertifiedDays(policy.minimumCertifiedDays());
    wire.setMaxLatestSnapshotAgeDays(policy.maxLatestSnapshotAgeDays());
    wire.setMaxDeferredCollectionDays(policy.maxDeferredCollectionDays());
    wire.setMedianRule(policy.medianRule().name());
    wire.setPriceQuantumRaw(policy.priceQuantum().raw());
    wire.setFallback(policy.fallback().name());
    wire.setAlgorithmVersion(policy.algorithmVersion());
    return wire;
  }

  static SxbContractClosurePriceRecordRequestV1T wirePriceRecord(TerminationPriceRecordV1 record) {
    SxbContractClosurePriceRecordRequestV1T wire = new SxbContractClosurePriceRecordRequestV1T();
    wire.setRecordSeriesId(record.recordSeriesId());
    wire.setRecordVersion(record.recordVersion());
    wire.setRecordId(record.recordId());
    wire.setIdempotencyKey(record.idempotencyKey());
    wire.setInstrumentId(record.instrumentId());
    wire.setTerminationEventId(record.terminationEventId());
    wire.setTerminationKind(record.terminationKind().name());
    wire.setValueKind(record.valueKind().name());
    wire.setGameDay(record.gameDay());
    wire.setCollectionEndGameDay(record.collectionEndGameDay());
    wire.setTargetWindowDays(record.targetWindowDays());
    wire.setMinimumCertifiedDays(record.minimumCertifiedDays());
    wire.setMaxLatestSnapshotAgeDays(record.maxLatestSnapshotAgeDays());
    wire.setMaxDeferredCollectionDays(record.maxDeferredCollectionDays());
    wire.setPriceQuantumRaw(record.priceQuantum().raw());
    wire.setPolicyId(record.policyId());
    wire.setPolicyVersion(record.policyVersion());
    wire.setPolicyHash(record.policyHash());
    wire.setAlgorithmVersion(record.algorithmVersion());
    wire.setMedianRule(record.medianRule().name());
    List<TerminationPriceSampleV1> samples = record.selectedSamples();
    SxbContractClosurePriceSampleDataV1T[] encoded =
        new SxbContractClosurePriceSampleDataV1T[samples.size()];
    for (int index = 0; index < samples.size(); index++) {
      encoded[index] = wirePriceSample(samples.get(index));
    }
    wire.setSelectedSamples(encoded);
    wire.setSampleWindowHash(record.sampleWindowHash());
    boolean hasMedian = record.certifiedMedian().isPresent();
    wire.setHasCertifiedMedianRaw(hasMedian);
    wire.setCertifiedMedianRaw(hasMedian ? record.certifiedMedian().get().raw() : 0L);
    wire.setReferenceBasis(record.referenceBasis().map(Enum::name).orElse(null));
    wire.setStateGeneration(record.stateGeneration());
    wire.setStatus(record.status().name());
    wire.setReasonCode(record.reasonCode().name());
    wire.setSupersedesRecordId(record.supersedesRecordId().orElse(null));
    wire.setCreatedTick(record.createdTick());
    boolean hasCertifiedTick = record.certifiedTick().isPresent();
    wire.setHasCertifiedTick(hasCertifiedTick);
    wire.setCertifiedTick(hasCertifiedTick ? record.certifiedTick().getAsLong() : 0L);
    return wire;
  }

  static SxbContractClosureFeePolicyRequestV1T wireFeePolicy(TerminationFeePolicyV1 policy) {
    SxbContractClosureFeePolicyRequestV1T wire = new SxbContractClosureFeePolicyRequestV1T();
    wire.setFeePolicyId(policy.feePolicyId());
    wire.setFeePolicyVersion(policy.feePolicyVersion());
    wire.setSettlementFeeRatePpm(policy.settlementFeeRate().ppm());
    wire.setFixedFeeMinorUnits(policy.fixedFee().minorUnits());
    wire.setExplicitTerminationHaircutMinorUnits(policy.explicitTerminationHaircut().minorUnits());
    return wire;
  }

  static SxbContractClosurePlanRefRequestV1T wirePlanRef(TerminationExecutionPlanRefV1 plan) {
    SxbContractClosurePlanRefRequestV1T wire = new SxbContractClosurePlanRefRequestV1T();
    wire.setPlanId(plan.planId());
    wire.setPlanHash(plan.planHash());
    wire.setTerminationEventId(plan.terminationEventId());
    wire.setTerminationPriceRecordId(plan.terminationPriceRecordId());
    wire.setRecordHash(plan.recordHash());
    wire.setInstrumentId(plan.instrumentId());
    wire.setTerminationKind(plan.terminationKind().name());
    wire.setGameDay(plan.gameDay());
    wire.setStateGeneration(plan.stateGeneration());
    wire.setSettlementMode(plan.settlementMode().name());
    wire.setFeePolicyVersion(plan.feePolicyVersion());
    wire.setStatus(plan.status().name());
    return wire;
  }

  static SxbContractClosureLiquidityQuoteRequestV1T wireLiquidityQuote(
      TerminationLiquidityQuoteV1 quote) {
    SxbContractClosureLiquidityQuoteRequestV1T wire =
        new SxbContractClosureLiquidityQuoteRequestV1T();
    wire.setQuoteId(quote.quoteId());
    wire.setIdempotencyKey(quote.idempotencyKey());
    wire.setPlanId(quote.planId());
    wire.setPlanHash(quote.planHash());
    wire.setAccountId(quote.accountId());
    wire.setInstrumentId(quote.instrumentId());
    wire.setTerminationEventId(quote.terminationEventId());
    wire.setTerminationEventHash(quote.terminationEventHash());
    wire.setTerminationPriceRecordId(quote.terminationPriceRecordId());
    wire.setRecordSeriesId(quote.recordSeriesId());
    wire.setRecordVersion(quote.recordVersion());
    wire.setRecordHash(quote.recordHash());
    wire.setGameDay(quote.gameDay());
    wire.setCollectionEndGameDay(quote.collectionEndGameDay());
    wire.setSampleWindowHash(quote.sampleWindowHash());
    wire.setRecordStateGeneration(quote.recordStateGeneration());
    wire.setSettlementGameDay(quote.settlementGameDay());
    wire.setStateGeneration(quote.stateGeneration());
    wire.setMarketEvidenceHash(quote.marketEvidenceHash());
    wire.setNotionalBudgetMinorUnits(quote.notionalBudget().minorUnits());
    wire.setRemainingDailyNotionalMinorUnits(quote.remainingDailyNotional().minorUnits());
    wire.setFeePolicyHash(quote.feePolicyHash());
    wire.setFeePolicyVersion(quote.feePolicyVersion());
    wire.setSettlementFeeRatePpm(quote.settlementFeeRate().ppm());
    wire.setFixedFeeMinorUnits(quote.fixedFee().minorUnits());
    wire.setExplicitTerminationHaircutMinorUnits(quote.explicitTerminationHaircut().minorUnits());
    wire.setSettlementMode(quote.settlementMode().name());
    wire.setBudgetPolicyVersion(quote.budgetPolicyVersion());
    wire.setBudgetPolicyHash(quote.budgetPolicyHash());
    wire.setLiquidityPolicyVersion(quote.liquidityPolicyVersion());
    wire.setLiquidityPolicyHash(quote.liquidityPolicyHash());
    wire.setExpiresAtTick(quote.expiresAtTick());
    wire.setStatus(quote.status().name());
    wire.setReasonCode(quote.reasonCode());
    return wire;
  }

  private static String invokeHash(int kind, Consumer<SxbContractClosureRequestBodyV1T> setter) {
    SxbContractClosureResponseBodyV1T body = invoke(kind, setter);
    return Objects.requireNonNull(
        requireKind(body, SxbContractClosureResponseBodyV1KindV1.Hash).getHashResponse().getValue(),
        "hash");
  }

  private static SxbContractClosureResponseBodyV1T invoke(
      int kind, Consumer<SxbContractClosureRequestBodyV1T> setter) {
    SxbContractClosureRequestBodyV1T action = new SxbContractClosureRequestBodyV1T();
    action.setKind(kind);
    setter.accept(action);
    return ContractClosureProtocolV1.invoke(action);
  }

  private static SxbContractClosureResponseBodyV1T requireKind(
      SxbContractClosureResponseBodyV1T body, int expectedKind) {
    if (body.getKind() != expectedKind) {
      throw new IllegalStateException(
          "contract closure returned unexpected body kind " + body.getKind());
    }
    return body;
  }
}
