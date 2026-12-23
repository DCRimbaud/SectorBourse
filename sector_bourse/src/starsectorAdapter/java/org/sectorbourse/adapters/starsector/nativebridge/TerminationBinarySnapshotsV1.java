/*
 * 职责：解码 Rust `sxb-settlement` 版本化二进制终止快照并重建不可变领域 DTO。
 * 边界：只读固定字段 bincode 载荷并交由领域构造器重算哈希，不接受 JSON 或动态键树。
 * 失败语义：封装、字段、枚举、引用或规范哈希任一不闭合都立即失败。
 * 线程与生命周期：全部为静态无状态函数。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.List;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementModeV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;

final class TerminationBinarySnapshotsV1 {
  private static final int KIND_LEDGER = 11;
  private static final int KIND_PRICE_RECORD = 22;
  private static final int KIND_EXECUTION_PLAN = 23;
  private static final int KIND_LIQUIDITY_QUOTE = 24;
  private static final int KIND_SETTLEMENT_CASHFLOW = 27;
  private static final int KIND_EXECUTION_QUEUE = 28;
  private static final int KIND_EXECUTION_BATCH = 29;

  private TerminationBinarySnapshotsV1() {}

  static TerminationPriceRecordV1 decodePriceRecord(int[] source) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(source, KIND_PRICE_RECORD, "termination price record");
    String recordSeriesId = reader.readString("recordSeriesId");
    int recordVersion = Math.toIntExact(reader.readU32("recordVersion"));
    String recordId = reader.readString("recordId");
    String idempotencyKey = reader.readString("idempotencyKey");
    String instrumentId = reader.readString("instrumentId");
    String terminationEventId = reader.readString("terminationEventId");
    TerminationKindV1 terminationKind =
        TerminationKindV1.valueOf(reader.readString("terminationKind"));
    TerminationValueKindV1 valueKind =
        TerminationValueKindV1.valueOf(reader.readString("valueKind"));
    long gameDay = reader.readU64("gameDay");
    long collectionEndGameDay = reader.readU64("collectionEndGameDay");
    int targetWindowDays = Math.toIntExact(reader.readU32("targetWindowDays"));
    int minimumCertifiedDays = Math.toIntExact(reader.readU32("minimumCertifiedDays"));
    int maxLatestSnapshotAgeDays = Math.toIntExact(reader.readU32("maxLatestSnapshotAgeDays"));
    int maxDeferredCollectionDays = Math.toIntExact(reader.readU32("maxDeferredCollectionDays"));
    Price priceQuantum = Price.ofRaw(reader.readI64("priceQuantumRaw"));
    String policyId = reader.readString("policyId");
    int policyVersion = Math.toIntExact(reader.readU32("policyVersion"));
    String policyHash = reader.readString("policyHash");
    String algorithmVersion = reader.readString("algorithmVersion");
    TerminationMedianRuleV1 medianRule =
        TerminationMedianRuleV1.valueOf(reader.readString("medianRule"));
    int sampleCount = reader.readCount(80, "samples");
    List<TerminationPriceSampleV1> samples = new ArrayList<TerminationPriceSampleV1>(sampleCount);
    for (int index = 0; index < sampleCount; index++) {
      samples.add(
          new TerminationPriceSampleV1(
              reader.readString("sample.snapshotId"),
              reader.readU64("sample.gameDay"),
              Price.ofRaw(reader.readI64("sample.rawValue")),
              Price.ofRaw(reader.readI64("sample.adjustedValue")),
              RatePpm.ofUnitInterval(reader.readI64("sample.effectiveWeightPpm")),
              reader.readString("sample.sourceHash"),
              TerminationPriceSampleStatusV1.valueOf(
                  reader.readString("sample.certificationStatus"))));
    }
    String sampleWindowHash = reader.readString("sampleWindowHash");
    Long certifiedMedianRaw = reader.readOptionI64("certifiedMedianRaw");
    Price certifiedMedian =
        certifiedMedianRaw == null ? null : Price.ofRaw(certifiedMedianRaw.longValue());
    String referenceBasisName = reader.readOptionString("referenceBasis");
    TerminationReferenceBasisV1 referenceBasis =
        referenceBasisName == null ? null : TerminationReferenceBasisV1.valueOf(referenceBasisName);
    long stateGeneration = reader.readU64("stateGeneration");
    TerminationPriceStatusV1 status = TerminationPriceStatusV1.valueOf(reader.readString("status"));
    TerminationPriceReasonCodeV1 reasonCode =
        TerminationPriceReasonCodeV1.valueOf(reader.readString("reasonCode"));
    String supersedesRecordId = reader.readOptionString("supersedesRecordId");
    long createdTick = reader.readU64("createdTick");
    Long certifiedTickValue = reader.readOptionU64("certifiedTick");
    long certifiedTick = certifiedTickValue == null ? -1L : certifiedTickValue.longValue();
    String expectedHash = reader.readString("recordHash");
    reader.requireFinished("termination price record");
    TerminationPriceRecordV1 record =
        new TerminationPriceRecordV1(
            recordSeriesId,
            recordVersion,
            recordId,
            idempotencyKey,
            instrumentId,
            terminationEventId,
            terminationKind,
            valueKind,
            gameDay,
            collectionEndGameDay,
            targetWindowDays,
            minimumCertifiedDays,
            maxLatestSnapshotAgeDays,
            maxDeferredCollectionDays,
            priceQuantum,
            policyId,
            policyVersion,
            policyHash,
            algorithmVersion,
            medianRule,
            samples,
            sampleWindowHash,
            certifiedMedian,
            referenceBasis,
            stateGeneration,
            status,
            reasonCode,
            supersedesRecordId,
            createdTick,
            certifiedTick);
    if (!record.recordHash().equals(expectedHash)) {
      throw new IllegalArgumentException("termination price record hash mismatch");
    }
    return record;
  }

  static TerminationExecutionPlanV1 decodeExecutionPlan(
      int[] source, TerminationPriceRecordV1 record) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(source, KIND_EXECUTION_PLAN, "termination execution plan");
    String planId = reader.readString("planId");
    String idempotencyKey = reader.readString("idempotencyKey");
    int planPolicyVersion = Math.toIntExact(reader.readU32("planPolicyVersion"));
    String priceRecordId = reader.readString("terminationPriceRecordId");
    String feePolicyId = reader.readString("feePolicyId");
    int feePolicyVersion = Math.toIntExact(reader.readU32("feePolicyVersion"));
    String feePolicyHash = reader.readString("feePolicyHash");
    long feeRatePpm = reader.readI64("settlementFeeRatePpm");
    long fixedFeeMinorUnits = reader.readI64("fixedFeeMinorUnits");
    long explicitHaircutMinorUnits = reader.readI64("explicitHaircutMinorUnits");
    String budgetPolicyId = reader.readString("settlementBudgetPolicyId");
    int queuePolicyVersion = Math.toIntExact(reader.readU32("settlementQueuePolicyVersion"));
    String budgetPolicyHash = reader.readString("settlementBudgetPolicyHash");
    long issuedTick = reader.readU64("issuedTick");
    long stateGeneration = reader.readU64("stateGeneration");
    String expectedHash = reader.readString("planHash");
    reader.requireFinished("termination execution plan");
    if (!record.recordId().equals(priceRecordId)) {
      throw new IllegalArgumentException("execution plan references another price record");
    }
    TerminationFeePolicyV1 feePolicy =
        new TerminationFeePolicyV1(
            feePolicyId,
            feePolicyVersion,
            RatePpm.ofUnitInterval(feeRatePpm),
            Money.ofMinorUnits(fixedFeeMinorUnits),
            RateBps.ofMinorUnits(explicitHaircutMinorUnits));
    if (!feePolicy.feePolicyHash().equals(feePolicyHash)) {
      throw new IllegalArgumentException("termination fee policy hash mismatch");
    }
    TerminationExecutionPlanV1 plan =
        new TerminationExecutionPlanV1(
            planId,
            idempotencyKey,
            planPolicyVersion,
            record,
            feePolicy,
            budgetPolicyId,
            queuePolicyVersion,
            budgetPolicyHash,
            issuedTick,
            stateGeneration);
    if (!plan.planHash().equals(expectedHash)) {
      throw new IllegalArgumentException("termination execution plan hash mismatch");
    }
    return plan;
  }

  static TerminationLiquidityQuoteV1 decodeLiquidityQuote(int[] source) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(source, KIND_LIQUIDITY_QUOTE, "termination liquidity quote");
    String quoteId = reader.readString("quoteId");
    String idempotencyKey = reader.readString("idempotencyKey");
    String planId = reader.readString("planId");
    String planHash = reader.readString("planHash");
    String accountId = reader.readString("accountId");
    String instrumentId = reader.readString("instrumentId");
    String terminationEventId = reader.readString("terminationEventId");
    String terminationEventHash = reader.readString("terminationEventHash");
    String priceRecordId = reader.readString("terminationPriceRecordId");
    String recordSeriesId = reader.readString("recordSeriesId");
    int recordVersion = reader.readI32("recordVersion");
    String recordHash = reader.readString("recordHash");
    long gameDay = reader.readI64("gameDay");
    long collectionEndGameDay = reader.readI64("collectionEndGameDay");
    String sampleWindowHash = reader.readString("sampleWindowHash");
    long recordStateGeneration = reader.readI64("recordStateGeneration");
    long settlementGameDay = reader.readI64("settlementGameDay");
    long stateGeneration = reader.readI64("stateGeneration");
    String marketEvidenceHash = reader.readString("marketEvidenceHash");
    long notionalBudgetMinorUnits = reader.readI64("notionalBudgetMinorUnits");
    long remainingDailyNotionalMinorUnits = reader.readI64("remainingDailyNotionalMinorUnits");
    String feePolicyHash = reader.readString("feePolicyHash");
    int feePolicyVersion = reader.readI32("feePolicyVersion");
    long feeRatePpm = reader.readI64("settlementFeeRatePpm");
    long fixedFeeMinorUnits = reader.readI64("fixedFeeMinorUnits");
    long explicitHaircutMinorUnits = reader.readI64("explicitHaircutMinorUnits");
    TerminationSettlementModeV1 settlementMode =
        TerminationSettlementModeV1.valueOf(reader.readString("settlementMode"));
    int budgetPolicyVersion = reader.readI32("budgetPolicyVersion");
    String budgetPolicyHash = reader.readString("budgetPolicyHash");
    int liquidityPolicyVersion = reader.readI32("liquidityPolicyVersion");
    String liquidityPolicyHash = reader.readString("liquidityPolicyHash");
    long expiresAtTick = reader.readI64("expiresAtTick");
    TerminationLiquidityQuoteStatusV1 status =
        TerminationLiquidityQuoteStatusV1.valueOf(reader.readString("status"));
    String reasonCode = reader.readString("reasonCode");
    String expectedHash = reader.readString("quoteHash");
    reader.requireFinished("termination liquidity quote");
    TerminationLiquidityQuoteV1 quote =
        new TerminationLiquidityQuoteV1(
            quoteId,
            idempotencyKey,
            planId,
            planHash,
            accountId,
            instrumentId,
            terminationEventId,
            terminationEventHash,
            priceRecordId,
            recordSeriesId,
            recordVersion,
            recordHash,
            gameDay,
            collectionEndGameDay,
            sampleWindowHash,
            recordStateGeneration,
            settlementGameDay,
            stateGeneration,
            marketEvidenceHash,
            Money.ofMinorUnits(notionalBudgetMinorUnits),
            Money.ofMinorUnits(remainingDailyNotionalMinorUnits),
            feePolicyHash,
            feePolicyVersion,
            RatePpm.ofUnitInterval(feeRatePpm),
            Money.ofMinorUnits(fixedFeeMinorUnits),
            RateBps.ofMinorUnits(explicitHaircutMinorUnits),
            settlementMode,
            budgetPolicyVersion,
            budgetPolicyHash,
            liquidityPolicyVersion,
            liquidityPolicyHash,
            expiresAtTick,
            status,
            reasonCode);
    if (!quote.quoteHash().equals(expectedHash)) {
      throw new IllegalArgumentException("termination liquidity quote hash mismatch");
    }
    return quote;
  }

  static TerminationExecutionBatchV1 decodeExecutionBatch(
      int[] source, TerminationExecutionPlanV1 plan, TerminationLiquidityQuoteV1 quote) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(source, KIND_EXECUTION_BATCH, "termination execution batch");
    String batchId = reader.readString("batchId");
    String planId = reader.readString("planId");
    String quoteId = reader.readString("quoteId");
    String quoteHash = reader.readString("quoteHash");
    String accountId = reader.readString("accountId");
    int batchSequence = Math.toIntExact(reader.readU32("batchSequence"));
    long settlementGameDay = reader.readU64("settlementGameDay");
    long stateGeneration = reader.readU64("stateGeneration");
    String marketEvidenceHash = reader.readString("marketEvidenceHash");
    String terminationBatchIdentityHash = reader.readString("terminationBatchIdentityHash");
    long batchQuantityUnits = reader.readI64("batchQuantityUnits");
    long batchNotionalMinorUnits = reader.readI64("batchNotionalMinorUnits");
    long referencePriceRaw = reader.readI64("referencePriceRaw");
    int cashflowVersion = Math.toIntExact(reader.readU32("cashflowVersion"));
    String cashflowPayloadHash = reader.readString("cashflowPayloadHash");
    String settlementCashflowId = reader.readString("settlementCashflowId");
    String ledgerTransactionId = reader.readString("ledgerTransactionId");
    String idempotencyKey = reader.readString("idempotencyKey");
    TerminationExecutionBatchStatusV1 status =
        TerminationExecutionBatchStatusV1.valueOf(reader.readString("status"));
    String expectedHash = reader.readString("batchHash");
    reader.requireFinished("termination execution batch");
    if (!plan.planId().equals(planId)
        || !quote.quoteId().equals(quoteId)
        || !quote.quoteHash().equals(quoteHash)) {
      throw new IllegalArgumentException("termination execution batch references do not close");
    }
    TerminationExecutionBatchV1 batch =
        new TerminationExecutionBatchV1(
            batchId,
            plan.reference(),
            quote,
            accountId,
            batchSequence,
            settlementGameDay,
            stateGeneration,
            marketEvidenceHash,
            terminationBatchIdentityHash,
            Quantity.ofUnits(batchQuantityUnits),
            Money.ofMinorUnits(batchNotionalMinorUnits),
            Price.ofRaw(referencePriceRaw),
            cashflowVersion,
            cashflowPayloadHash,
            settlementCashflowId,
            ledgerTransactionId,
            idempotencyKey,
            status);
    if (!batch.batchHash().equals(expectedHash)) {
      throw new IllegalArgumentException("termination execution batch hash mismatch");
    }
    return batch;
  }

  static SettlementCashflowV1 decodeSettlementCashflow(
      int[] source,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record,
      TerminationLiquidityQuoteV1 quote) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(
            source, KIND_SETTLEMENT_CASHFLOW, "termination settlement cashflow");
    String cashflowId = reader.readString("cashflowId");
    String idempotencyKey = reader.readString("idempotencyKey");
    String planId = reader.readString("planId");
    String quoteId = reader.readString("quoteId");
    String accountId = reader.readString("accountId");
    String priceRecordId = reader.readString("terminationPriceRecordId");
    String planHash = reader.readString("planHash");
    String quoteHash = reader.readString("quoteHash");
    String terminationBatchIdentityHash = reader.readString("terminationBatchIdentityHash");
    int batchSequence = Math.toIntExact(reader.readU32("batchSequence"));
    int cashflowVersion = Math.toIntExact(reader.readU32("cashflowVersion"));
    long settlementGameDay = reader.readI64("settlementGameDay");
    long stateGeneration = reader.readI64("stateGeneration");
    long settledQuantityUnits = reader.readI64("settledQuantityUnits");
    long referencePriceRaw = reader.readI64("referencePriceRaw");
    long grossNotionalMinorUnits = reader.readI64("grossNotionalMinorUnits");
    long explicitHaircutMinorUnits = reader.readI64("explicitHaircutMinorUnits");
    long grossCashflowMinorUnits = reader.readI64("grossCashflowMinorUnits");
    long carryingAmountMinorUnits = reader.readI64("carryingAmountMinorUnits");
    long terminationFeeMinorUnits = reader.readI64("terminationFeeMinorUnits");
    long cashDecreaseMinorUnits = reader.readI64("cashDecreaseMinorUnits");
    long debtIncreaseMinorUnits = reader.readI64("debtIncreaseMinorUnits");
    long beforePositionVersion = reader.readI64("beforePositionVersion");
    String beforePositionHash = reader.readString("beforePositionHash");
    long afterPositionVersion = reader.readI64("afterPositionVersion");
    String afterPositionHash = reader.readString("afterPositionHash");
    byte[] ledgerSnapshot = reader.readBytes("ledgerTransaction");
    String expectedHash = reader.readString("cashflowPayloadHash");
    reader.requireFinished("termination settlement cashflow");
    if (!plan.planId().equals(planId)
        || !plan.planHash().equals(planHash)
        || !quote.quoteId().equals(quoteId)
        || !quote.quoteHash().equals(quoteHash)
        || !record.recordId().equals(priceRecordId)) {
      throw new IllegalArgumentException("termination settlement cashflow references do not close");
    }
    LedgerTransaction ledgerTransaction = decodeLedgerTransaction(ledgerSnapshot);
    SettlementCashflowV1 cashflow =
        new SettlementCashflowV1(
            cashflowId,
            idempotencyKey,
            terminationBatchIdentityHash,
            plan.reference(),
            record,
            quote,
            accountId,
            batchSequence,
            cashflowVersion,
            settlementGameDay,
            stateGeneration,
            Quantity.ofUnits(settledQuantityUnits),
            Price.ofRaw(referencePriceRaw),
            Money.ofMinorUnits(grossNotionalMinorUnits),
            Money.ofMinorUnits(explicitHaircutMinorUnits),
            Money.ofMinorUnits(grossCashflowMinorUnits),
            Money.ofMinorUnits(carryingAmountMinorUnits),
            Money.ofMinorUnits(terminationFeeMinorUnits),
            Money.ofMinorUnits(cashDecreaseMinorUnits),
            Money.ofMinorUnits(debtIncreaseMinorUnits),
            beforePositionVersion,
            beforePositionHash,
            afterPositionVersion,
            afterPositionHash,
            ledgerTransaction);
    if (!cashflow.cashflowPayloadHash().equals(expectedHash)) {
      throw new IllegalArgumentException("termination settlement cashflow hash mismatch");
    }
    return cashflow;
  }

  static TerminationExecutionQueueV1 decodeExecutionQueue(
      int[] source, TerminationExecutionPlanV1 plan, TerminationPriceRecordV1 record) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(source, KIND_EXECUTION_QUEUE, "termination execution queue");
    String queueId = reader.readString("queueId");
    String planId = reader.readString("planId");
    String accountId = reader.readString("accountId");
    String priceRecordId = reader.readString("priceRecordId");
    long lastQuoteStateGeneration = reader.readU64("lastQuoteStateGeneration");
    long lastCommittedStateGeneration = reader.readU64("lastCommittedStateGeneration");
    long preSettlementRemainingUnits = reader.readI64("preSettlementRemainingUnits");
    long settledQuantityUnits = reader.readI64("settledQuantityUnits");
    long remainingQuantityUnits = reader.readI64("remainingQuantityUnits");
    int nextBatchSequence = Math.toIntExact(reader.readU32("nextBatchSequence"));
    int lastCommittedBatchSequence = Math.toIntExact(reader.readU32("lastCommittedBatchSequence"));
    String lastQuoteId = reader.readOptionString("lastQuoteId");
    TerminationQueueStatusV1 status = TerminationQueueStatusV1.valueOf(reader.readString("status"));
    String expectedHash = reader.readString("queueHash");
    reader.requireFinished("termination execution queue");
    if (!plan.planId().equals(planId) || !record.recordId().equals(priceRecordId)) {
      throw new IllegalArgumentException("termination execution queue references do not close");
    }
    TerminationExecutionQueueV1 queue =
        new TerminationExecutionQueueV1(
            queueId,
            plan.reference(),
            accountId,
            record,
            lastQuoteStateGeneration,
            lastCommittedStateGeneration,
            Quantity.ofUnits(preSettlementRemainingUnits),
            Quantity.ofUnits(settledQuantityUnits),
            Quantity.ofUnits(remainingQuantityUnits),
            nextBatchSequence,
            lastCommittedBatchSequence,
            lastQuoteId,
            status);
    if (!queue.queueHash().equals(expectedHash)) {
      throw new IllegalArgumentException("termination execution queue hash mismatch");
    }
    return queue;
  }

  static LedgerTransaction decodeLedgerTransaction(byte[] source) {
    BinarySnapshotReaderV1 reader =
        BinarySnapshotReaderV1.open(source, KIND_LEDGER, "termination ledger transaction");
    String transactionId = reader.readString("transactionId");
    String accountId = reader.readString("accountId");
    String idempotencyKey = reader.readString("idempotencyKey");
    long tick = reader.readI64("tick");
    LedgerTransactionKind kind = LedgerTransactionKind.valueOf(reader.readString("kind"));
    LedgerStatus status = LedgerStatus.valueOf(reader.readString("status"));
    String sourceEventId = reader.readOptionString("sourceEventId");
    String sourceBusinessKey = reader.readOptionString("sourceBusinessKey");
    String terminationBatchIdentityHash = reader.readOptionString("terminationBatchIdentityHash");
    Long settlementCashflowVersion = reader.readOptionI64("settlementCashflowVersion");
    int postingCount = reader.readCount(56, "postings");
    List<LedgerPosting> postings = new ArrayList<LedgerPosting>(postingCount);
    for (int index = 0; index < postingCount; index++) {
      AccountCode accountCode = AccountCode.valueOf(reader.readString("posting.accountCode"));
      long debitMinorUnits = reader.readI64("posting.debitMinorUnits");
      long creditMinorUnits = reader.readI64("posting.creditMinorUnits");
      String instrumentId = reader.readOptionString("posting.instrumentId");
      Long quantityUnits = reader.readOptionI64("posting.quantityUnits");
      String postingTerminationHash =
          reader.readOptionString("posting.terminationBatchIdentityHash");
      Long postingVersion = reader.readOptionI64("posting.settlementCashflowVersion");
      String memoKey = reader.readOptionString("posting.memoKey");
      postings.add(
          new LedgerPosting(
              accountCode,
              Money.ofMinorUnits(debitMinorUnits),
              Money.ofMinorUnits(creditMinorUnits),
              instrumentId,
              quantityUnits == null ? 0L : quantityUnits.longValue(),
              postingTerminationHash,
              postingVersion == null ? 0 : Math.toIntExact(postingVersion.longValue()),
              memoKey));
    }
    reader.requireFinished("termination ledger transaction");
    return new LedgerTransaction(
        transactionId,
        accountId,
        idempotencyKey,
        tick,
        kind,
        status,
        sourceEventId,
        sourceBusinessKey,
        terminationBatchIdentityHash,
        settlementCashflowVersion == null
            ? 0
            : Math.toIntExact(settlementCashflowVersion.longValue()),
        postings);
  }
}
