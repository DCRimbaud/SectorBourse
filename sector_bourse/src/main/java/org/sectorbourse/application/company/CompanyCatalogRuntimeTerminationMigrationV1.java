/*
 * 职责：将公司目录股票/公司主键迁移应用到终止事件、报价、计划、现金流、批次、队列和结算条目。
 * 边界：只在内存重建不可变值对象，所有派生哈希重算，不修改旧终止快照或账本。
 * 失败语义：任一事件、计划、报价、现金流或批次引用无法闭合时拒绝返回半成品。
 */
package org.sectorbourse.application.company;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRefV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1.SettlementEntryV1;

/** 公司目录迁移的终止事件与结算存储 owner 重写器。 */
final class CompanyCatalogRuntimeTerminationMigrationV1 {
  private static final String ZERO_HASH =
      "0000000000000000000000000000000000000000000000000000000000000000";

  private CompanyCatalogRuntimeTerminationMigrationV1() {}

  static PreparedV1 prepare(
      org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 sourceEvents,
      TerminationStoreSnapshotV1 sourceStore,
      CompanyCatalogLifecycleMigrationV1.ResultV1 lifecycle,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration) {
    Objects.requireNonNull(sourceEvents, "sourceEvents");
    Objects.requireNonNull(sourceStore, "sourceStore");
    Objects.requireNonNull(lifecycle, "lifecycle");
    Objects.requireNonNull(instrumentMigration, "instrumentMigration");

    Map<String, CompanyTerminationEventV1> eventsById =
        new TreeMap<String, CompanyTerminationEventV1>();
    List<CompanyTerminationEventV1> events = new ArrayList<CompanyTerminationEventV1>();
    for (CompanyTerminationEventV1 event : sourceEvents.events()) {
      CompanyTerminationEventV1 migrated = migrateEvent(event, lifecycle, instrumentMigration);
      if (eventsById.put(migrated.eventId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated termination event");
      }
      events.add(migrated);
    }
    org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 migratedEvents =
        new org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1(events);

    Map<String, TerminationPriceRecordV1> recordsById =
        new TreeMap<String, TerminationPriceRecordV1>();
    List<TerminationPriceRecordV1> priceRecords =
        new ArrayList<TerminationPriceRecordV1>(sourceStore.priceRecords().size());
    for (TerminationPriceRecordV1 record : sourceStore.priceRecords()) {
      TerminationPriceRecordV1 migrated = migratePriceRecord(record, instrumentMigration);
      if (recordsById.put(migrated.recordId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated termination price record");
      }
      priceRecords.add(migrated);
    }

    Map<String, TerminationExecutionPlanV1> plansById =
        new TreeMap<String, TerminationExecutionPlanV1>();
    Map<String, TerminationExecutionPlanRefV1> planRefsById =
        new TreeMap<String, TerminationExecutionPlanRefV1>();
    List<TerminationExecutionPlanV1> plans =
        new ArrayList<TerminationExecutionPlanV1>(sourceStore.plans().size());
    for (TerminationExecutionPlanV1 plan : sourceStore.plans()) {
      if (plan.status() != TerminationExecutionPlanStatusV1.ISSUED) {
        throw new IllegalArgumentException("migration only supports issued termination plans");
      }
      TerminationPriceRecordV1 record = recordsById.get(plan.terminationPriceRecordId());
      if (record == null) {
        throw new IllegalArgumentException("termination plan references an unknown price record");
      }
      TerminationFeePolicyV1 feePolicy =
          new TerminationFeePolicyV1(
              plan.feePolicyId(),
              plan.feePolicyVersion(),
              plan.settlementFeeRate(),
              plan.fixedFee(),
              plan.explicitTerminationHaircut());
      TerminationExecutionPlanV1 migrated =
          new TerminationExecutionPlanV1(
              plan.planId(),
              plan.idempotencyKey(),
              plan.planPolicyVersion(),
              record,
              feePolicy,
              plan.settlementBudgetPolicyId(),
              plan.settlementQueuePolicyVersion(),
              plan.settlementBudgetPolicyHash(),
              plan.issuedTick(),
              plan.stateGeneration());
      if (plansById.put(migrated.planId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated termination plan");
      }
      planRefsById.put(migrated.planId(), migrated.reference());
      plans.add(migrated);
    }

    Map<String, TerminationLiquidityQuoteV1> quotesById =
        new TreeMap<String, TerminationLiquidityQuoteV1>();
    Map<String, String> quoteHashRemap = new TreeMap<String, String>();
    List<TerminationLiquidityQuoteV1> quotes =
        new ArrayList<TerminationLiquidityQuoteV1>(sourceStore.quotes().size());
    for (TerminationLiquidityQuoteV1 quote : sourceStore.quotes()) {
      TerminationExecutionPlanV1 plan = requirePlan(plansById, quote.planId());
      TerminationPriceRecordV1 record =
          requireRecord(recordsById, quote.terminationPriceRecordId());
      CompanyTerminationEventV1 event = requireEvent(eventsById, quote.terminationEventId());
      TerminationLiquidityQuoteV1 migrated =
          new TerminationLiquidityQuoteV1(
              quote.quoteId(),
              quote.idempotencyKey(),
              quote.planId(),
              plan.planHash(),
              quote.accountId(),
              plan.instrumentId(),
              quote.terminationEventId(),
              event.eventHash(),
              quote.terminationPriceRecordId(),
              quote.recordSeriesId(),
              quote.recordVersion(),
              record.recordHash(),
              quote.gameDay(),
              quote.collectionEndGameDay(),
              quote.sampleWindowHash(),
              quote.recordStateGeneration(),
              quote.settlementGameDay(),
              quote.stateGeneration(),
              quote.marketEvidenceHash(),
              quote.notionalBudget(),
              quote.remainingDailyNotional(),
              quote.feePolicyHash(),
              quote.feePolicyVersion(),
              quote.settlementFeeRate(),
              quote.fixedFee(),
              quote.explicitTerminationHaircut(),
              quote.settlementMode(),
              quote.budgetPolicyVersion(),
              quote.budgetPolicyHash(),
              quote.liquidityPolicyVersion(),
              quote.liquidityPolicyHash(),
              quote.expiresAtTick(),
              quote.status(),
              quote.reasonCode());
      if (quotesById.put(migrated.quoteId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated termination quote");
      }
      recordMapping(quoteHashRemap, quote.quoteHash(), migrated.quoteHash(), "termination quote");
      quotes.add(migrated);
    }

    Map<String, String> batchIdentityRemap = new TreeMap<String, String>();
    for (SettlementCashflowV1 cashflow : sourceStore.cashflows()) {
      TerminationExecutionPlanRefV1 planRef = requirePlanRef(planRefsById, cashflow.planId());
      TerminationPriceRecordV1 record =
          requireRecord(recordsById, cashflow.terminationPriceRecordId());
      TerminationLiquidityQuoteV1 quote = requireQuote(quotesById, cashflow.quoteId());
      recordBatchIdentity(
          batchIdentityRemap,
          cashflow.terminationBatchIdentityHash(),
          SettlementHashV1.terminationBatchIdentityHash(
              planRef,
              record,
              cashflow.accountId(),
              cashflow.batchSequence(),
              quote.marketEvidenceHash(),
              cashflow.stateGeneration()));
    }
    for (TerminationExecutionBatchV1 batch : sourceStore.batches()) {
      TerminationExecutionPlanRefV1 planRef = requirePlanRef(planRefsById, batch.plan().planId());
      TerminationPriceRecordV1 record =
          requireRecord(
              recordsById,
              requirePlan(plansById, batch.plan().planId()).terminationPriceRecordId());
      recordBatchIdentity(
          batchIdentityRemap,
          batch.terminationBatchIdentityHash(),
          SettlementHashV1.terminationBatchIdentityHash(
              planRef,
              record,
              batch.accountId(),
              batch.batchSequence(),
              batch.marketEvidenceHash(),
              batch.stateGeneration()));
    }
    return new PreparedV1(
        migratedEvents,
        priceRecords,
        plans,
        plansById,
        planRefsById,
        recordsById,
        quotes,
        quotesById,
        quoteHashRemap,
        batchIdentityRemap);
  }

  static ResultV1 migrate(
      TerminationStoreSnapshotV1 sourceStore,
      PreparedV1 prepared,
      CompanyCatalogLifecycleMigrationV1.ResultV1 lifecycle,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration) {
    Objects.requireNonNull(sourceStore, "sourceStore");
    Objects.requireNonNull(prepared, "prepared");
    Objects.requireNonNull(lifecycle, "lifecycle");
    Objects.requireNonNull(instrumentMigration, "instrumentMigration");
    Map<String, TerminationExecutionPlanV1> plansById = prepared.plansById;
    Map<String, TerminationExecutionPlanRefV1> planRefsById = prepared.planRefsById;
    Map<String, TerminationPriceRecordV1> recordsById = prepared.recordsById;
    Map<String, TerminationLiquidityQuoteV1> quotesById = prepared.quotesById;

    Map<String, SettlementCashflowV1> cashflowsBySettlementId =
        new TreeMap<String, SettlementCashflowV1>();
    Map<String, SettlementCashflowV1> cashflowsByOldId =
        new TreeMap<String, SettlementCashflowV1>();
    List<SettlementCashflowV1> cashflows =
        new ArrayList<SettlementCashflowV1>(sourceStore.cashflows().size());
    for (SettlementCashflowV1 cashflow : sourceStore.cashflows()) {
      SettlementCashflowV1 migrated =
          migrateCashflow(
              cashflow, plansById, planRefsById, recordsById, quotesById, instrumentMigration);
      if (cashflowsBySettlementId.put(migrated.cashflowId(), migrated) != null
          || cashflowsByOldId.put(cashflow.cashflowId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated settlement cashflow");
      }
      cashflows.add(migrated);
    }

    Map<String, TerminationExecutionBatchV1> batchesById =
        new TreeMap<String, TerminationExecutionBatchV1>();
    Map<String, TerminationExecutionBatchV1> batchesByOldId =
        new TreeMap<String, TerminationExecutionBatchV1>();
    List<TerminationExecutionBatchV1> batches =
        new ArrayList<TerminationExecutionBatchV1>(sourceStore.batches().size());
    for (TerminationExecutionBatchV1 batch : sourceStore.batches()) {
      TerminationExecutionBatchV1 migrated =
          migrateBatch(
              batch, plansById, planRefsById, recordsById, quotesById, cashflowsBySettlementId);
      if (batchesById.put(migrated.batchId(), migrated) != null
          || batchesByOldId.put(batch.batchId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated execution batch");
      }
      batches.add(migrated);
    }

    Map<String, TerminationExecutionQueueV1> queuesById =
        new TreeMap<String, TerminationExecutionQueueV1>();
    Map<String, TerminationExecutionQueueV1> queuesByOldId =
        new TreeMap<String, TerminationExecutionQueueV1>();
    List<TerminationExecutionQueueV1> queues =
        new ArrayList<TerminationExecutionQueueV1>(sourceStore.queues().size());
    for (TerminationExecutionQueueV1 queue : sourceStore.queues()) {
      TerminationExecutionPlanRefV1 plan = requirePlanRef(planRefsById, queue.plan().planId());
      TerminationPriceRecordV1 record = requireRecord(recordsById, queue.priceRecordId());
      TerminationExecutionQueueV1 migrated =
          new TerminationExecutionQueueV1(
              queue.queueId(),
              plan,
              queue.accountId(),
              record,
              queue.lastQuoteStateGeneration(),
              queue.lastCommittedStateGeneration(),
              queue.preSettlementRemaining(),
              queue.settledQuantity(),
              queue.remainingQuantity(),
              queue.nextBatchSequence(),
              queue.lastCommittedBatchSequence(),
              queue.lastQuoteId().orElse(null),
              queue.status());
      if (queuesById.put(migrated.queueId(), migrated) != null
          || queuesByOldId.put(queue.queueId(), migrated) != null) {
        throw new IllegalArgumentException("duplicate migrated execution queue");
      }
      queues.add(migrated);
    }

    List<SettlementEntryV1> settlementEntries =
        new ArrayList<SettlementEntryV1>(sourceStore.settlementEntries().size());
    for (SettlementEntryV1 entry : sourceStore.settlementEntries()) {
      TerminationSettlementCommandV1 command =
          migrateSettlementCommand(entry.command(), lifecycle, instrumentMigration, quotesById);
      TerminationSettlementResultV1 result =
          migrateSettlementResult(entry.result(), batchesById, cashflowsByOldId, queuesByOldId);
      settlementEntries.add(new SettlementEntryV1(command, result));
    }

    TerminationStoreSnapshotV1 migratedStore =
        new TerminationStoreSnapshotV1(
            prepared.priceRecords,
            prepared.plans,
            settlementEntries,
            queues,
            batches,
            cashflows,
            prepared.quotes);
    return new ResultV1(prepared.events, migratedStore);
  }

  private static void recordBatchIdentity(
      Map<String, String> remap, String legacyIdentity, String migratedIdentity) {
    String previous = remap.put(legacyIdentity, migratedIdentity);
    if (previous != null && !previous.equals(migratedIdentity)) {
      throw new IllegalArgumentException("termination batch identity has conflicting remaps");
    }
  }

  private static void recordMapping(
      Map<String, String> mappings, String legacy, String target, String label) {
    String existing = mappings.putIfAbsent(legacy, target);
    if (existing != null && !existing.equals(target)) {
      throw new IllegalArgumentException(label + " hash maps to multiple migration targets");
    }
  }

  private static CompanyTerminationEventV1 migrateEvent(
      CompanyTerminationEventV1 source,
      CompanyCatalogLifecycleMigrationV1.ResultV1 lifecycle,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration) {
    String companyId =
        lifecycle.companyIdsByLegacyId().getOrDefault(source.companyId(), source.companyId());
    String instrumentId = instrumentMigration.mapInstrumentId(source.instrumentId());
    String companyStateHash =
        lifecycle
            .stateHashesByLegacyHash()
            .getOrDefault(source.companyStateHash(), source.companyStateHash());
    if (companyId.equals(source.companyId())
        && instrumentId.equals(source.instrumentId())
        && companyStateHash.equals(source.companyStateHash())) {
      return source;
    }
    CompanyTerminationEventV1 placeholder =
        new CompanyTerminationEventV1(
            source.eventId(),
            source.idempotencyKey(),
            companyId,
            instrumentId,
            source.kind(),
            source.gameDay(),
            companyStateHash,
            source.sourceEvidenceHash(),
            source.feePolicyHash(),
            source.terminationFee(),
            ZERO_HASH);
    String eventHash = SettlementHashV1.recomputeEventHash(placeholder);
    return new CompanyTerminationEventV1(
        source.eventId(),
        source.idempotencyKey(),
        companyId,
        instrumentId,
        source.kind(),
        source.gameDay(),
        companyStateHash,
        source.sourceEvidenceHash(),
        source.feePolicyHash(),
        source.terminationFee(),
        eventHash);
  }

  private static TerminationPriceRecordV1 migratePriceRecord(
      TerminationPriceRecordV1 source,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration) {
    String instrumentId = instrumentMigration.mapInstrumentId(source.instrumentId());
    if (instrumentId.equals(source.instrumentId())) {
      return source;
    }
    return new TerminationPriceRecordV1(
        source.recordSeriesId(),
        source.recordVersion(),
        source.recordId(),
        source.idempotencyKey(),
        instrumentId,
        source.terminationEventId(),
        source.terminationKind(),
        source.valueKind(),
        source.gameDay(),
        source.collectionEndGameDay(),
        source.targetWindowDays(),
        source.minimumCertifiedDays(),
        source.maxLatestSnapshotAgeDays(),
        source.maxDeferredCollectionDays(),
        source.priceQuantum(),
        source.policyId(),
        source.policyVersion(),
        source.policyHash(),
        source.algorithmVersion(),
        source.medianRule(),
        source.selectedSamples(),
        source.sampleWindowHash(),
        source.certifiedMedian().orElse(null),
        source.referenceBasis().orElse(null),
        source.stateGeneration(),
        source.status(),
        source.reasonCode(),
        source.supersedesRecordId().orElse(null),
        source.createdTick(),
        source.certifiedTick().isPresent() ? source.certifiedTick().getAsLong() : -1L);
  }

  private static SettlementCashflowV1 migrateCashflow(
      SettlementCashflowV1 source,
      Map<String, TerminationExecutionPlanV1> plansById,
      Map<String, TerminationExecutionPlanRefV1> planRefsById,
      Map<String, TerminationPriceRecordV1> recordsById,
      Map<String, TerminationLiquidityQuoteV1> quotesById,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration) {
    TerminationExecutionPlanV1 plan = requirePlan(plansById, source.planId());
    TerminationExecutionPlanRefV1 planRef = requirePlanRef(planRefsById, source.planId());
    TerminationPriceRecordV1 record = requireRecord(recordsById, source.terminationPriceRecordId());
    TerminationLiquidityQuoteV1 quote = requireQuote(quotesById, source.quoteId());
    String terminationBatchIdentityHash =
        SettlementHashV1.terminationBatchIdentityHash(
            planRef,
            record,
            source.accountId(),
            source.batchSequence(),
            quote.marketEvidenceHash(),
            source.stateGeneration());
    LedgerTransaction transaction =
        instrumentMigration.migrateLedgerTransaction(source.ledgerTransaction());
    String beforePositionHash =
        instrumentMigration
            .migratedPositionPayloadHash(source.beforePositionHash())
            .orElse(source.beforePositionHash());
    String afterPositionHash =
        instrumentMigration
            .migratedPositionPayloadHash(source.afterPositionHash())
            .orElse(source.afterPositionHash());
    if (plan.planId().equals(source.planId())
        && record.recordId().equals(source.terminationPriceRecordId())
        && quote.quoteId().equals(source.quoteId())
        && terminationBatchIdentityHash.equals(source.terminationBatchIdentityHash())
        && beforePositionHash.equals(source.beforePositionHash())
        && afterPositionHash.equals(source.afterPositionHash())
        && transaction == source.ledgerTransaction()) {
      return source;
    }
    return new SettlementCashflowV1(
        source.cashflowId(),
        source.idempotencyKey(),
        terminationBatchIdentityHash,
        planRef,
        record,
        quote,
        source.accountId(),
        source.batchSequence(),
        source.cashflowVersion(),
        source.settlementGameDay(),
        source.stateGeneration(),
        source.settledQuantity(),
        source.referencePrice(),
        source.grossNotional(),
        source.explicitHaircut(),
        source.grossCashflow(),
        source.carryingAmount(),
        source.terminationFee(),
        source.cashDecrease(),
        source.debtIncrease(),
        source.beforePositionVersion(),
        beforePositionHash,
        source.afterPositionVersion(),
        afterPositionHash,
        transaction);
  }

  private static TerminationExecutionBatchV1 migrateBatch(
      TerminationExecutionBatchV1 source,
      Map<String, TerminationExecutionPlanV1> plansById,
      Map<String, TerminationExecutionPlanRefV1> planRefsById,
      Map<String, TerminationPriceRecordV1> recordsById,
      Map<String, TerminationLiquidityQuoteV1> quotesById,
      Map<String, SettlementCashflowV1> cashflowsBySettlementId) {
    TerminationExecutionPlanV1 plan = requirePlan(plansById, source.plan().planId());
    TerminationExecutionPlanRefV1 planRef = requirePlanRef(planRefsById, source.plan().planId());
    TerminationLiquidityQuoteV1 quote = requireQuote(quotesById, source.quoteId());
    TerminationPriceRecordV1 record = requireRecord(recordsById, plan.terminationPriceRecordId());
    SettlementCashflowV1 cashflow = cashflowsBySettlementId.get(source.settlementCashflowId());
    if (cashflow == null) {
      throw new IllegalArgumentException("execution batch references an unknown cashflow");
    }
    String terminationBatchIdentityHash =
        SettlementHashV1.terminationBatchIdentityHash(
            planRef,
            record,
            source.accountId(),
            source.batchSequence(),
            source.marketEvidenceHash(),
            source.stateGeneration());
    if (planRef.instrumentId().equals(source.plan().instrumentId())
        && quote.quoteHash().equals(source.quoteHash())
        && cashflow.cashflowPayloadHash().equals(source.cashflowPayloadHash())
        && terminationBatchIdentityHash.equals(source.terminationBatchIdentityHash())) {
      return source;
    }
    return new TerminationExecutionBatchV1(
        source.batchId(),
        planRef,
        quote,
        source.accountId(),
        source.batchSequence(),
        source.settlementGameDay(),
        source.stateGeneration(),
        source.marketEvidenceHash(),
        terminationBatchIdentityHash,
        source.batchQuantity(),
        source.batchNotional(),
        source.referencePrice(),
        source.cashflowVersion(),
        cashflow.cashflowPayloadHash(),
        source.settlementCashflowId(),
        cashflow.ledgerTransactionId(),
        source.idempotencyKey(),
        source.status());
  }

  private static TerminationSettlementCommandV1 migrateSettlementCommand(
      TerminationSettlementCommandV1 source,
      CompanyCatalogLifecycleMigrationV1.ResultV1 lifecycle,
      CompanyCatalogRuntimeInstrumentMigrationV1 instrumentMigration,
      Map<String, TerminationLiquidityQuoteV1> quotesById) {
    TerminationLiquidityQuoteV1 quote = requireQuote(quotesById, source.quoteId());
    String companyId =
        lifecycle.companyIdsByLegacyId().getOrDefault(source.companyId(), source.companyId());
    String instrumentId = instrumentMigration.mapInstrumentId(source.instrumentId());
    String expectedCompanyStateHash =
        lifecycle
            .stateHashesByLegacyHash()
            .getOrDefault(source.expectedCompanyStateHash(), source.expectedCompanyStateHash());
    if (companyId.equals(source.companyId())
        && instrumentId.equals(source.instrumentId())
        && expectedCompanyStateHash.equals(source.expectedCompanyStateHash())
        && quote.quoteHash().equals(source.quoteHash())) {
      return source;
    }
    return new TerminationSettlementCommandV1(
        source.idempotencyKey(),
        source.accountId(),
        companyId,
        instrumentId,
        source.planId(),
        source.quoteId(),
        quote.quoteHash(),
        expectedCompanyStateHash,
        source.expectedMarketEvidenceHash(),
        source.expectedGenerationId(),
        source.settlementGameDay(),
        source.stateGeneration());
  }

  private static TerminationSettlementResultV1 migrateSettlementResult(
      TerminationSettlementResultV1 source,
      Map<String, TerminationExecutionBatchV1> batchesById,
      Map<String, SettlementCashflowV1> cashflowsByOldId,
      Map<String, TerminationExecutionQueueV1> queuesByOldId) {
    if (source.status() == TerminationSettlementStatusV1.APPLIED
        || source.status() == TerminationSettlementStatusV1.REPLAYED) {
      TerminationExecutionBatchV1 batch = source.batch().get();
      TerminationExecutionBatchV1 migratedBatch = batchesById.get(batch.batchId());
      SettlementCashflowV1 migratedCashflow =
          cashflowsByOldId.get(source.cashflow().get().cashflowId());
      TerminationExecutionQueueV1 migratedQueue = queuesByOldId.get(source.queue().get().queueId());
      if (migratedBatch == null || migratedCashflow == null || migratedQueue == null) {
        throw new IllegalArgumentException(
            "settlement result references an unknown migrated payload");
      }
      return source.status() == TerminationSettlementStatusV1.APPLIED
          ? TerminationSettlementResultV1.applied(migratedBatch, migratedCashflow, migratedQueue)
          : TerminationSettlementResultV1.replayed(migratedBatch, migratedCashflow, migratedQueue);
    }
    switch (source.status()) {
      case DEFERRED:
        return TerminationSettlementResultV1.deferred(source.reasonCode().get());
      case REJECTED:
        return TerminationSettlementResultV1.rejected(source.reasonCode().get());
      case CONFLICT:
        return TerminationSettlementResultV1.conflict();
      case RECOVERY_REQUIRED:
        return TerminationSettlementResultV1.recoveryRequired(source.recoveryEvidence().get());
      default:
        throw new IllegalStateException("unhandled termination settlement status");
    }
  }

  private static TerminationExecutionPlanV1 requirePlan(
      Map<String, TerminationExecutionPlanV1> plans, String planId) {
    TerminationExecutionPlanV1 plan = plans.get(planId);
    if (plan == null) {
      throw new IllegalArgumentException("unknown termination plan: " + planId);
    }
    return plan;
  }

  private static TerminationExecutionPlanRefV1 requirePlanRef(
      Map<String, TerminationExecutionPlanRefV1> plans, String planId) {
    TerminationExecutionPlanRefV1 plan = plans.get(planId);
    if (plan == null) {
      throw new IllegalArgumentException("unknown termination plan reference: " + planId);
    }
    return plan;
  }

  private static TerminationPriceRecordV1 requireRecord(
      Map<String, TerminationPriceRecordV1> records, String recordId) {
    TerminationPriceRecordV1 record = records.get(recordId);
    if (record == null) {
      throw new IllegalArgumentException("unknown termination price record: " + recordId);
    }
    return record;
  }

  private static TerminationLiquidityQuoteV1 requireQuote(
      Map<String, TerminationLiquidityQuoteV1> quotes, String quoteId) {
    TerminationLiquidityQuoteV1 quote = quotes.get(quoteId);
    if (quote == null) {
      throw new IllegalArgumentException("unknown termination liquidity quote: " + quoteId);
    }
    return quote;
  }

  private static CompanyTerminationEventV1 requireEvent(
      Map<String, CompanyTerminationEventV1> events, String eventId) {
    CompanyTerminationEventV1 event = events.get(eventId);
    if (event == null) {
      throw new IllegalArgumentException("unknown termination event: " + eventId);
    }
    return event;
  }

  /** 终止迁移准备阶段产出的稳定对象与跨账本批次哈希映射。 */
  static final class PreparedV1 {
    private final org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 events;
    private final List<TerminationPriceRecordV1> priceRecords;
    private final List<TerminationExecutionPlanV1> plans;
    private final Map<String, TerminationExecutionPlanV1> plansById;
    private final Map<String, TerminationExecutionPlanRefV1> planRefsById;
    private final Map<String, TerminationPriceRecordV1> recordsById;
    private final List<TerminationLiquidityQuoteV1> quotes;
    private final Map<String, TerminationLiquidityQuoteV1> quotesById;
    private final Map<String, String> quoteHashRemap;
    private final Map<String, String> terminationBatchIdentityRemap;

    private PreparedV1(
        org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 events,
        List<TerminationPriceRecordV1> priceRecords,
        List<TerminationExecutionPlanV1> plans,
        Map<String, TerminationExecutionPlanV1> plansById,
        Map<String, TerminationExecutionPlanRefV1> planRefsById,
        Map<String, TerminationPriceRecordV1> recordsById,
        List<TerminationLiquidityQuoteV1> quotes,
        Map<String, TerminationLiquidityQuoteV1> quotesById,
        Map<String, String> quoteHashRemap,
        Map<String, String> terminationBatchIdentityRemap) {
      this.events = events;
      this.priceRecords = priceRecords;
      this.plans = plans;
      this.plansById = plansById;
      this.planRefsById = planRefsById;
      this.recordsById = recordsById;
      this.quotes = quotes;
      this.quotesById = quotesById;
      this.quoteHashRemap = quoteHashRemap;
      this.terminationBatchIdentityRemap = terminationBatchIdentityRemap;
    }

    Map<String, String> quoteHashRemap() {
      return quoteHashRemap;
    }

    Map<String, String> terminationBatchIdentityRemap() {
      return terminationBatchIdentityRemap;
    }
  }

  /** 迁移后的终止事件与执行存储快照。 */
  static final class ResultV1 {
    private final org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 events;
    private final TerminationStoreSnapshotV1 store;

    private ResultV1(
        org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 events,
        TerminationStoreSnapshotV1 store) {
      this.events = events;
      this.store = store;
    }

    org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1 events() {
      return events;
    }

    TerminationStoreSnapshotV1 store() {
      return store;
    }
  }
}
