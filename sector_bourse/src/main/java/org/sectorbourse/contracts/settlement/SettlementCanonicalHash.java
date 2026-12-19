// 包私有的长度限定规范哈希编码器，为终止定价策略、收盘价历史、样本窗口、价格记录、费用策略、执行计划/队列/批次及现金流载荷计算SHA-256。
// 每个哈希以固定域分隔字符串开头并逐字段写入，字段缺失时写入"none"，保证跨版本可复现。
// 编码版本号（如termination-sample-window/v2、price-record/v2）参与哈希，升级编码必须同步更换前缀。

package org.sectorbourse.contracts.settlement;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.sectorbourse.contracts.ledger.LedgerPosting;

/** 包私有的长度限定的规范哈希编码器。 */
final class SettlementCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private SettlementCanonicalHash() {}

  static String terminationPricePolicy(TerminationReferencePricePolicyV1 policy) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-pricing-policy/v1");
    update(digest, Integer.toString(policy.schemaVersion()));
    update(digest, Integer.toString(policy.canonicalEncodingVersion()));
    update(digest, policy.policyId());
    update(digest, Integer.toString(policy.policyVersion()));
    update(digest, policy.terminationKind().name());
    update(digest, policy.valueKind().name());
    update(digest, Integer.toString(policy.targetWindowDays()));
    update(digest, Integer.toString(policy.minimumCertifiedDays()));
    update(digest, Integer.toString(policy.maxLatestSnapshotAgeDays()));
    update(digest, Integer.toString(policy.maxDeferredCollectionDays()));
    update(digest, policy.medianRule().name());
    update(digest, Long.toString(policy.priceQuantum().raw()));
    update(digest, policy.fallback().name());
    update(digest, policy.algorithmVersion());
    return finish(digest);
  }

  static String closingPriceHistory(CommittedClosingPriceHistoryV1 history) {
    MessageDigest digest = digest();
    update(digest, "COMMITTED_CLOSING_PRICE_HISTORY_V1");
    update(digest, history.instrumentId());
    update(digest, Long.toString(history.throughGameDay()));
    update(digest, history.status().name());
    update(digest, Integer.toString(history.samples().size()));
    for (CommittedClosingPriceSnapshotV1 sample : history.samples()) {
      update(digest, sample.snapshotId());
      update(digest, sample.instrumentId());
      update(digest, Long.toString(sample.gameDay()));
      update(digest, Long.toString(sample.officialClose().raw()));
      update(digest, Long.toString(sample.committedTick()));
      update(digest, Long.toString(sample.stateVersion()));
      update(digest, sample.sourceHash());
      update(digest, Boolean.toString(sample.certified()));
    }
    return finish(digest);
  }

  static String sampleWindow(
      List<TerminationPriceSampleV1> samples,
      long collectionEndGameDay,
      TerminationReferencePricePolicyV1 policy) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-sample-window/v2");
    update(digest, Integer.toString(samples.size()));
    for (TerminationPriceSampleV1 sample : samples) {
      update(digest, sample.snapshotId());
      update(digest, Long.toString(sample.gameDay()));
      update(digest, Long.toString(sample.rawValue().raw()));
      update(digest, Long.toString(sample.adjustedValue().raw()));
      update(digest, Long.toString(sample.effectiveWeight().ppm()));
      update(digest, sample.sourceHash());
      update(digest, sample.certificationStatus().name());
    }
    update(digest, Long.toString(collectionEndGameDay));
    update(digest, policy.policyHash());
    update(digest, Integer.toString(policy.policyVersion()));
    update(digest, policy.algorithmVersion());
    update(digest, "NONE");
    update(digest, Integer.toString(policy.targetWindowDays()));
    update(digest, Integer.toString(policy.minimumCertifiedDays()));
    update(digest, Integer.toString(TerminationPriceRecordV1.CANONICAL_ENCODING_VERSION));
    return finish(digest);
  }

  static String exactCandidate(
      String recordSeriesId,
      long collectionEndGameDay,
      String sampleWindowHash,
      String policyHash,
      int policyVersion,
      String algorithmVersion) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_PRICE_EXACT_CANDIDATE_V1");
    update(digest, recordSeriesId);
    update(digest, Long.toString(collectionEndGameDay));
    update(digest, sampleWindowHash);
    update(digest, policyHash);
    update(digest, Integer.toString(policyVersion));
    update(digest, algorithmVersion);
    return finish(digest);
  }

  static String priceRecord(TerminationPriceRecordV1 record) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-price-record/v2");
    update(digest, Integer.toString(record.recordSchemaVersion()));
    update(digest, Integer.toString(record.canonicalEncodingVersion()));
    update(digest, record.recordSeriesId());
    update(digest, Integer.toString(record.recordVersion()));
    update(digest, record.recordId());
    update(digest, record.idempotencyKey());
    update(digest, record.instrumentId());
    update(digest, record.terminationEventId());
    update(digest, record.terminationKind().name());
    update(digest, record.valueKind().name());
    update(digest, Long.toString(record.gameDay()));
    update(digest, Long.toString(record.collectionEndGameDay()));
    update(digest, Integer.toString(record.targetWindowDays()));
    update(digest, Integer.toString(record.minimumCertifiedDays()));
    update(digest, Integer.toString(record.maxLatestSnapshotAgeDays()));
    update(digest, Integer.toString(record.maxDeferredCollectionDays()));
    update(digest, Long.toString(record.priceQuantum().raw()));
    update(digest, record.policyId());
    update(digest, Integer.toString(record.policyVersion()));
    update(digest, record.policyHash());
    update(digest, record.algorithmVersion());
    update(digest, record.medianRule().name());
    update(digest, Integer.toString(record.selectedSamples().size()));
    for (TerminationPriceSampleV1 sample : record.selectedSamples()) {
      update(digest, sample.snapshotId());
      update(digest, Long.toString(sample.gameDay()));
      update(digest, Long.toString(sample.rawValue().raw()));
      update(digest, Long.toString(sample.adjustedValue().raw()));
      update(digest, Long.toString(sample.effectiveWeight().ppm()));
      update(digest, sample.sourceHash());
      update(digest, sample.certificationStatus().name());
    }
    update(digest, record.sampleWindowHash());
    update(
        digest,
        record.certifiedMedian().isPresent()
            ? Long.toString(record.certifiedMedian().get().raw())
            : "none");
    update(
        digest,
        record.referenceBasis().isPresent() ? record.referenceBasis().get().name() : "none");
    update(digest, Long.toString(record.stateGeneration()));
    update(digest, record.status().name());
    update(digest, record.reasonCode().name());
    update(
        digest,
        record.supersedesRecordId().isPresent() ? record.supersedesRecordId().get() : "none");
    update(digest, Long.toString(record.createdTick()));
    update(
        digest,
        record.certifiedTick().isPresent()
            ? Long.toString(record.certifiedTick().getAsLong())
            : "none");
    return finish(digest);
  }

  static String feePolicy(TerminationFeePolicyV1 policy) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_FEE_POLICY_V1");
    update(digest, policy.feePolicyId());
    update(digest, Integer.toString(policy.feePolicyVersion()));
    update(digest, Long.toString(policy.settlementFeeRate().ppm()));
    update(digest, Long.toString(policy.fixedFee().minorUnits()));
    update(digest, Long.toString(policy.explicitTerminationHaircut().minorUnits()));
    return finish(digest);
  }

  static String executionPlan(TerminationExecutionPlanV1 plan) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-execution-plan/v1");
    update(digest, Integer.toString(plan.planSchemaVersion()));
    update(digest, Integer.toString(plan.canonicalEncodingVersion()));
    update(digest, plan.planId());
    update(digest, plan.idempotencyKey());
    update(digest, Integer.toString(plan.planPolicyVersion()));
    update(digest, plan.terminationEventId());
    update(digest, plan.terminationPriceRecordId());
    update(digest, plan.recordSeriesId());
    update(digest, Integer.toString(plan.recordVersion()));
    update(digest, plan.recordHash());
    update(digest, plan.instrumentId());
    update(digest, plan.scopeKind().name());
    update(digest, plan.scopeId());
    update(digest, plan.terminationKind().name());
    update(digest, Long.toString(plan.gameDay()));
    update(digest, plan.settlementMode().name());
    update(digest, plan.feePolicyId());
    update(digest, Integer.toString(plan.feePolicyVersion()));
    update(digest, plan.feePolicyHash());
    update(digest, Long.toString(plan.settlementFeeRate().ppm()));
    update(digest, Long.toString(plan.fixedFee().minorUnits()));
    update(digest, Long.toString(plan.explicitTerminationHaircut().minorUnits()));
    update(digest, plan.settlementBudgetPolicyId());
    update(digest, Integer.toString(plan.settlementQueuePolicyVersion()));
    update(digest, plan.settlementBudgetPolicyHash());
    update(digest, Long.toString(plan.issuedTick()));
    update(digest, Long.toString(plan.stateGeneration()));
    return finish(digest);
  }

  static String executionQueue(TerminationExecutionQueueV1 queue) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_EXECUTION_QUEUE_V1");
    update(digest, queue.queueId());
    update(digest, queue.plan().planId());
    update(digest, queue.plan().planHash());
    update(digest, queue.accountId());
    update(digest, queue.priceRecordId());
    update(digest, queue.recordSeriesId());
    update(digest, Integer.toString(queue.recordVersion()));
    update(digest, queue.recordHash());
    update(digest, Long.toString(queue.gameDay()));
    update(digest, Long.toString(queue.collectionEndGameDay()));
    update(digest, queue.sampleWindowHash());
    update(digest, Long.toString(queue.recordStateGeneration()));
    update(digest, Long.toString(queue.lastQuoteStateGeneration()));
    update(digest, Long.toString(queue.lastCommittedStateGeneration()));
    update(digest, Long.toString(queue.preSettlementRemaining().units()));
    update(digest, Long.toString(queue.settledQuantity().units()));
    update(digest, Long.toString(queue.remainingQuantity().units()));
    update(digest, Integer.toString(queue.nextBatchSequence()));
    update(digest, Integer.toString(queue.lastCommittedBatchSequence()));
    update(digest, queue.lastQuoteId().isPresent() ? queue.lastQuoteId().get() : "none");
    update(digest, queue.status().name());
    return finish(digest);
  }

  static String executionBatch(TerminationExecutionBatchV1 batch) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_EXECUTION_BATCH_V1");
    update(digest, batch.batchId());
    update(digest, batch.plan().planId());
    update(digest, batch.plan().planHash());
    update(digest, batch.quoteId());
    update(digest, batch.quoteHash());
    update(digest, batch.accountId());
    update(digest, Integer.toString(batch.batchSequence()));
    update(digest, Long.toString(batch.settlementGameDay()));
    update(digest, Long.toString(batch.stateGeneration()));
    update(digest, batch.marketEvidenceHash());
    update(digest, batch.terminationBatchIdentityHash());
    update(digest, Long.toString(batch.batchQuantity().units()));
    update(digest, Long.toString(batch.batchNotional().minorUnits()));
    update(digest, Long.toString(batch.referencePrice().raw()));
    update(digest, Integer.toString(batch.cashflowVersion()));
    update(digest, batch.cashflowPayloadHash());
    update(digest, batch.settlementCashflowId());
    update(digest, batch.ledgerTransactionId());
    update(digest, batch.idempotencyKey());
    update(digest, batch.status().name());
    return finish(digest);
  }

  static String cashflowPayload(SettlementCashflowV1 cashflow) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-cashflow-payload/v1");
    update(digest, Integer.toString(cashflow.cashflowSchemaVersion()));
    update(digest, Integer.toString(cashflow.identitySchemaVersion()));
    update(digest, cashflow.cashflowId());
    update(digest, cashflow.idempotencyKey());
    update(digest, cashflow.terminationBatchIdentityHash());
    update(digest, cashflow.planId());
    update(digest, cashflow.planHash());
    update(digest, cashflow.quoteId());
    update(digest, cashflow.quoteHash());
    update(digest, cashflow.accountId());
    update(digest, Integer.toString(cashflow.batchSequence()));
    update(digest, Integer.toString(cashflow.cashflowVersion()));
    update(digest, cashflow.terminationPriceRecordId());
    update(digest, cashflow.recordSeriesId());
    update(digest, Integer.toString(cashflow.recordVersion()));
    update(digest, cashflow.recordHash());
    update(digest, Long.toString(cashflow.gameDay()));
    update(digest, Long.toString(cashflow.collectionEndGameDay()));
    update(digest, cashflow.sampleWindowHash());
    update(digest, Long.toString(cashflow.recordStateGeneration()));
    update(digest, Long.toString(cashflow.settlementGameDay()));
    update(digest, Long.toString(cashflow.stateGeneration()));
    update(digest, cashflow.instrumentId());
    update(digest, Long.toString(cashflow.settledQuantity().units()));
    update(digest, Long.toString(cashflow.referencePrice().raw()));
    update(digest, Long.toString(cashflow.grossNotional().minorUnits()));
    update(digest, Long.toString(cashflow.explicitHaircut().minorUnits()));
    update(digest, Long.toString(cashflow.grossCashflow().minorUnits()));
    update(digest, Long.toString(cashflow.carryingAmount().minorUnits()));
    update(digest, Long.toString(cashflow.terminationFee().minorUnits()));
    update(digest, Long.toString(cashflow.netCashflow().minorUnits()));
    update(digest, Long.toString(cashflow.cashIncrease().minorUnits()));
    update(digest, Long.toString(cashflow.cashDecrease().minorUnits()));
    update(digest, Long.toString(cashflow.debtIncrease().minorUnits()));
    update(digest, Long.toString(cashflow.realizedPnl().minorUnits()));
    update(digest, Long.toString(cashflow.beforePositionVersion()));
    update(digest, cashflow.beforePositionHash());
    update(digest, Long.toString(cashflow.afterPositionVersion()));
    update(digest, cashflow.afterPositionHash());
    update(digest, cashflow.ledgerTransactionId());
    update(digest, cashflow.postingsHash());
    update(digest, cashflow.status().name());
    return finish(digest);
  }

  static String postings(List<LedgerPosting> postings) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_POSTINGS_V1");
    update(digest, Integer.toString(postings.size()));
    for (LedgerPosting posting : postings) {
      update(digest, posting.accountCode().name());
      update(digest, Long.toString(posting.debit().minorUnits()));
      update(digest, Long.toString(posting.credit().minorUnits()));
      update(digest, posting.instrumentId().isPresent() ? posting.instrumentId().get() : "none");
      update(
          digest,
          posting.quantity().isPresent() ? Long.toString(posting.quantity().getAsLong()) : "none");
      update(
          digest,
          posting.terminationBatchIdentityHash().isPresent()
              ? posting.terminationBatchIdentityHash().get()
              : "none");
      update(
          digest,
          posting.settlementCashflowVersion().isPresent()
              ? Integer.toString(posting.settlementCashflowVersion().getAsInt())
              : "none");
      update(digest, posting.memoKey().isPresent() ? posting.memoKey().get() : "none");
    }
    return finish(digest);
  }

  static String settlementCommand(TerminationSettlementCommandV1 command) {
    MessageDigest digest = digest();
    update(digest, "NPC_TERMINATION_SETTLEMENT_COMMAND_V2");
    update(digest, command.idempotencyKey());
    update(digest, command.accountId());
    update(digest, command.companyId());
    update(digest, command.instrumentId());
    update(digest, command.planId());
    update(digest, command.quoteId());
    update(digest, command.quoteHash());
    update(digest, command.expectedCompanyStateHash());
    update(digest, command.expectedMarketEvidenceHash());
    update(digest, command.expectedGenerationId().value());
    update(digest, Long.toString(command.settlementGameDay()));
    update(digest, Long.toString(command.stateGeneration()));
    return finish(digest);
  }

  static String settlementResult(TerminationSettlementResultV1 result) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_SETTLEMENT_RESULT_V1");
    update(digest, result.status().name());
    update(digest, result.batch().isPresent() ? result.batch().get().batchId() : "none");
    update(digest, result.cashflow().isPresent() ? result.cashflow().get().cashflowId() : "none");
    update(digest, result.queue().isPresent() ? result.queue().get().queueId() : "none");
    update(digest, result.reasonCode().isPresent() ? result.reasonCode().get().name() : "none");
    update(
        digest, result.recoveryEvidence().isPresent() ? result.recoveryEvidence().get() : "none");
    return finish(digest);
  }

  static String liquidityQuote(TerminationLiquidityQuoteV1 quote) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-liquidity-quote/v1");
    update(digest, Integer.toString(quote.quoteSchemaVersion()));
    update(digest, quote.quoteId());
    update(digest, quote.idempotencyKey());
    update(digest, quote.planId());
    update(digest, quote.planHash());
    update(digest, quote.accountId());
    update(digest, quote.instrumentId());
    update(digest, quote.terminationEventId());
    update(digest, quote.terminationEventHash());
    update(digest, quote.terminationPriceRecordId());
    update(digest, quote.recordSeriesId());
    update(digest, Integer.toString(quote.recordVersion()));
    update(digest, quote.recordHash());
    update(digest, Long.toString(quote.gameDay()));
    update(digest, Long.toString(quote.collectionEndGameDay()));
    update(digest, quote.sampleWindowHash());
    update(digest, Long.toString(quote.recordStateGeneration()));
    update(digest, Long.toString(quote.settlementGameDay()));
    update(digest, Long.toString(quote.stateGeneration()));
    update(digest, quote.marketEvidenceHash());
    update(digest, Long.toString(quote.notionalBudget().minorUnits()));
    update(digest, Long.toString(quote.remainingDailyNotional().minorUnits()));
    update(digest, quote.feePolicyHash());
    update(digest, Integer.toString(quote.feePolicyVersion()));
    update(digest, Long.toString(quote.settlementFeeRate().ppm()));
    update(digest, Long.toString(quote.fixedFee().minorUnits()));
    update(digest, Long.toString(quote.explicitTerminationHaircut().minorUnits()));
    update(digest, quote.settlementMode().name());
    update(digest, Integer.toString(quote.budgetPolicyVersion()));
    update(digest, quote.budgetPolicyHash());
    update(digest, Integer.toString(quote.liquidityPolicyVersion()));
    update(digest, quote.liquidityPolicyHash());
    update(digest, Long.toString(quote.expiresAtTick()));
    update(digest, quote.status().name());
    update(digest, quote.reasonCode());
    return finish(digest);
  }

  static String batchIdentity(
      TerminationExecutionPlanRefV1 plan,
      TerminationPriceRecordV1 record,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    return batchIdentity(
        plan,
        record.recordId(),
        record.recordSeriesId(),
        record.recordVersion(),
        record.recordHash(),
        record.gameDay(),
        record.collectionEndGameDay(),
        record.sampleWindowHash(),
        record.stateGeneration(),
        accountId,
        batchSequence,
        marketEvidenceHash,
        stateGeneration);
  }

  static String batchIdentity(
      TerminationExecutionPlanRefV1 plan,
      TerminationLiquidityQuoteV1 quote,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    return batchIdentity(
        plan,
        quote.terminationPriceRecordId(),
        quote.recordSeriesId(),
        quote.recordVersion(),
        quote.recordHash(),
        quote.gameDay(),
        quote.collectionEndGameDay(),
        quote.sampleWindowHash(),
        quote.recordStateGeneration(),
        accountId,
        batchSequence,
        marketEvidenceHash,
        stateGeneration);
  }

  private static String batchIdentity(
      TerminationExecutionPlanRefV1 plan,
      String recordId,
      String recordSeriesId,
      int recordVersion,
      String recordHash,
      long gameDay,
      long collectionEndGameDay,
      String sampleWindowHash,
      long recordStateGeneration,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    MessageDigest digest = digest();
    update(digest, "sector_bourse.termination-batch-identity/v1");
    update(digest, Integer.toString(SettlementCashflowV1.IDENTITY_SCHEMA_VERSION));
    update(digest, plan.planId());
    update(digest, plan.planHash());
    update(digest, accountId);
    update(digest, Integer.toString(batchSequence));
    update(digest, recordId);
    update(digest, recordSeriesId);
    update(digest, Integer.toString(recordVersion));
    update(digest, recordHash);
    update(digest, Long.toString(gameDay));
    update(digest, Long.toString(collectionEndGameDay));
    update(digest, sampleWindowHash);
    update(digest, Long.toString(recordStateGeneration));
    update(digest, Long.toString(stateGeneration));
    update(digest, marketEvidenceHash);
    return finish(digest);
  }

  static String event(CompanyTerminationEventV1 event) {
    MessageDigest digest = digest();
    update(digest, "NPC_TERMINATION_EVENT_V1");
    update(digest, event.eventId());
    update(digest, event.idempotencyKey());
    update(digest, event.companyId());
    update(digest, event.instrumentId());
    update(digest, event.kind().name());
    update(digest, Long.toString(event.gameDay()));
    update(digest, event.companyStateHash());
    update(digest, event.sourceEvidenceHash());
    update(digest, event.feePolicyHash());
    update(digest, Long.toString(event.terminationFee().minorUnits()));
    return finish(digest);
  }

  static String terminationStoreSnapshot(List<String> values) {
    MessageDigest digest = digest();
    update(digest, "TERMINATION_STORE_SNAPSHOT_V1");
    update(digest, Integer.toString(values.size()));
    for (String value : values) {
      update(digest, value);
    }
    return finish(digest);
  }

  static String derived(String domain, String canonicalInput) {
    MessageDigest digest = digest();
    update(digest, "NPC_TERMINATION_DERIVED_ID_V1");
    update(digest, domain);
    update(digest, canonicalInput);
    return finish(digest);
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
