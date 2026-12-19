// 针对单个完整终止存储快照的严格图校验器，包私有工具类，validate 依次校验价格记录、计划、报价、队列、批次、现金流与结算条目。
// 校验内容包括标识与幂等键唯一性、各实体哈希重算一致、计划/报价/队列/批次对上游引用字段逐项闭合。
// 价格记录按系列要求版本号从 1 连续递增且 supersedes 链闭合；批次按队列序号唯一；最后校验批次、现金流、队列与报价之间的完整边。
// 任何不闭合情形抛出 IllegalArgumentException，且不得产生部分状态。

package org.sectorbourse.contracts.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** 针对单个完整终止存储快照的严格图校验器。 */
final class TerminationStoreSnapshotValidatorV1 {
  private TerminationStoreSnapshotValidatorV1() {}

  static void validate(
      List<TerminationPriceRecordV1> priceRecords,
      List<TerminationExecutionPlanV1> plans,
      List<TerminationStoreSnapshotV1.SettlementEntryV1> settlementEntries,
      List<TerminationExecutionQueueV1> queues,
      List<TerminationExecutionBatchV1> batches,
      List<SettlementCashflowV1> cashflows,
      List<TerminationLiquidityQuoteV1> quotes) {
    Map<String, TerminationPriceRecordV1> recordsById = validateRecords(priceRecords);
    validateRecordSeries(priceRecords);
    Map<String, TerminationExecutionPlanV1> plansById = validatePlans(plans, recordsById);
    Map<String, TerminationLiquidityQuoteV1> quotesById =
        validateQuotes(quotes, plansById, recordsById);
    Map<String, TerminationExecutionQueueV1> queuesById =
        validateQueues(queues, plansById, recordsById);
    Map<String, TerminationExecutionBatchV1> batchesById =
        validateBatches(batches, plansById, quotesById);
    Map<String, SettlementCashflowV1> cashflowsById =
        validateCashflows(cashflows, plansById, recordsById, quotesById);
    EntryCounts entryCounts =
        validateEntries(
            settlementEntries, plansById, quotesById, queuesById, batchesById, cashflowsById);
    validateCompleteEdges(batches, cashflows, queues, quotesById, cashflowsById, entryCounts);
  }

  private static Map<String, TerminationPriceRecordV1> validateRecords(
      List<TerminationPriceRecordV1> values) {
    Map<String, TerminationPriceRecordV1> result = new TreeMap<String, TerminationPriceRecordV1>();
    Set<String> idempotencyKeys = new TreeSet<String>();
    Set<String> seriesVersions = new TreeSet<String>();
    for (TerminationPriceRecordV1 value : values) {
      String seriesVersion = value.recordSeriesId() + "\u0000" + value.recordVersion();
      if (result.put(value.recordId(), value) != null
          || !idempotencyKeys.add(value.idempotencyKey())
          || !seriesVersions.add(seriesVersion)) {
        throw new IllegalArgumentException("duplicate termination price record identity");
      }
      if (!SettlementHashV1.recomputePriceRecordHash(value).equals(value.recordHash())) {
        throw new IllegalArgumentException("termination price record hash mismatch");
      }
    }
    return result;
  }

  private static void validateRecordSeries(List<TerminationPriceRecordV1> values) {
    Map<String, List<TerminationPriceRecordV1>> bySeries =
        new TreeMap<String, List<TerminationPriceRecordV1>>();
    for (TerminationPriceRecordV1 value : values) {
      List<TerminationPriceRecordV1> series = bySeries.get(value.recordSeriesId());
      if (series == null) {
        series = new ArrayList<TerminationPriceRecordV1>();
        bySeries.put(value.recordSeriesId(), series);
      }
      series.add(value);
    }
    for (List<TerminationPriceRecordV1> series : bySeries.values()) {
      Collections.sort(
          series,
          new Comparator<TerminationPriceRecordV1>() {
            @Override
            public int compare(TerminationPriceRecordV1 left, TerminationPriceRecordV1 right) {
              return Integer.compare(left.recordVersion(), right.recordVersion());
            }
          });
      for (int index = 0; index < series.size(); index++) {
        TerminationPriceRecordV1 record = series.get(index);
        if (record.recordVersion() != index + 1) {
          throw new IllegalArgumentException("price-record series versions are not consecutive");
        }
        String expectedSupersedes = index == 0 ? null : series.get(index - 1).recordId();
        String actualSupersedes = record.supersedesRecordId().orElse(null);
        if (!Objects.equals(expectedSupersedes, actualSupersedes)) {
          throw new IllegalArgumentException("price-record supersedes chain does not close");
        }
      }
    }
  }

  private static Map<String, TerminationExecutionPlanV1> validatePlans(
      List<TerminationExecutionPlanV1> values, Map<String, TerminationPriceRecordV1> records) {
    Map<String, TerminationExecutionPlanV1> result =
        new TreeMap<String, TerminationExecutionPlanV1>();
    Set<String> idempotencyKeys = new TreeSet<String>();
    for (TerminationExecutionPlanV1 value : values) {
      if (result.put(value.planId(), value) != null
          || !idempotencyKeys.add(value.idempotencyKey())) {
        throw new IllegalArgumentException("duplicate termination execution plan identity");
      }
      TerminationPriceRecordV1 record =
          required(records, value.terminationPriceRecordId(), "price record");
      if (!SettlementHashV1.recomputeExecutionPlanHash(value).equals(value.planHash())
          || !value.terminationEventId().equals(record.terminationEventId())
          || !value.recordSeriesId().equals(record.recordSeriesId())
          || value.recordVersion() != record.recordVersion()
          || !value.recordHash().equals(record.recordHash())
          || !value.instrumentId().equals(record.instrumentId())
          || value.terminationKind() != record.terminationKind()
          || value.gameDay() != record.gameDay()) {
        throw new IllegalArgumentException("termination plan and price record do not close");
      }
    }
    return result;
  }

  private static Map<String, TerminationLiquidityQuoteV1> validateQuotes(
      List<TerminationLiquidityQuoteV1> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationPriceRecordV1> records) {
    Map<String, TerminationLiquidityQuoteV1> result =
        new TreeMap<String, TerminationLiquidityQuoteV1>();
    Set<String> idempotencyKeys = new TreeSet<String>();
    Set<String> logicalIdentities = new TreeSet<String>();
    for (TerminationLiquidityQuoteV1 value : values) {
      String logicalIdentity =
          value.planId()
              + "\u0000"
              + value.planHash()
              + "\u0000"
              + value.accountId()
              + "\u0000"
              + value.settlementGameDay()
              + "\u0000"
              + value.stateGeneration();
      if (result.put(value.quoteId(), value) != null
          || !idempotencyKeys.add(value.idempotencyKey())
          || !logicalIdentities.add(logicalIdentity)) {
        throw new IllegalArgumentException("duplicate termination liquidity quote identity");
      }
      TerminationExecutionPlanV1 plan = required(plans, value.planId(), "execution plan");
      TerminationPriceRecordV1 record =
          required(records, value.terminationPriceRecordId(), "price record");
      if (!SettlementHashV1.recomputeLiquidityQuoteHash(value).equals(value.quoteHash())
          || plan.status() != TerminationExecutionPlanStatusV1.ISSUED
          || record.status() != TerminationPriceStatusV1.CERTIFIED
          || !value.planHash().equals(plan.planHash())
          || !value.instrumentId().equals(plan.instrumentId())
          || !value.terminationEventId().equals(plan.terminationEventId())
          || !value.terminationPriceRecordId().equals(plan.terminationPriceRecordId())
          || !value.recordHash().equals(plan.recordHash())
          || !value.recordSeriesId().equals(record.recordSeriesId())
          || value.recordVersion() != record.recordVersion()
          || !value.recordHash().equals(record.recordHash())
          || !value.terminationEventId().equals(record.terminationEventId())
          || !value.instrumentId().equals(record.instrumentId())
          || value.gameDay() != record.gameDay()
          || value.collectionEndGameDay() != record.collectionEndGameDay()
          || !value.sampleWindowHash().equals(record.sampleWindowHash())
          || value.recordStateGeneration() != record.stateGeneration()
          || !value.feePolicyHash().equals(plan.feePolicyHash())
          || value.feePolicyVersion() != plan.feePolicyVersion()
          || value.settlementFeeRate().ppm() != plan.settlementFeeRate().ppm()
          || !value.fixedFee().equals(plan.fixedFee())
          || value.explicitTerminationHaircut().minorUnits()
              != plan.explicitTerminationHaircut().minorUnits()
          || value.settlementMode() != plan.settlementMode()
          || value.budgetPolicyVersion() != plan.settlementQueuePolicyVersion()
          || !value.budgetPolicyHash().equals(plan.settlementBudgetPolicyHash())) {
        throw new IllegalArgumentException("termination quote references do not close");
      }
    }
    return result;
  }

  private static Map<String, TerminationExecutionQueueV1> validateQueues(
      List<TerminationExecutionQueueV1> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationPriceRecordV1> records) {
    Map<String, TerminationExecutionQueueV1> result =
        new TreeMap<String, TerminationExecutionQueueV1>();
    Set<String> planAccounts = new TreeSet<String>();
    for (TerminationExecutionQueueV1 value : values) {
      if (result.put(value.queueId(), value) != null
          || !planAccounts.add(queueKey(value.plan().planId(), value.accountId()))) {
        throw new IllegalArgumentException("duplicate termination execution queue identity");
      }
      TerminationExecutionPlanV1 plan = required(plans, value.plan().planId(), "execution plan");
      TerminationPriceRecordV1 record = required(records, value.priceRecordId(), "price record");
      if (!SettlementHashV1.recomputeExecutionQueueHash(value).equals(value.queueHash())
          || !samePlan(value.plan(), plan)
          || !value.recordSeriesId().equals(record.recordSeriesId())
          || value.recordVersion() != record.recordVersion()
          || !value.recordHash().equals(record.recordHash())
          || value.gameDay() != record.gameDay()
          || value.collectionEndGameDay() != record.collectionEndGameDay()
          || !value.sampleWindowHash().equals(record.sampleWindowHash())
          || value.recordStateGeneration() != record.stateGeneration()) {
        throw new IllegalArgumentException("termination queue references do not close");
      }
    }
    return result;
  }

  private static Map<String, TerminationExecutionBatchV1> validateBatches(
      List<TerminationExecutionBatchV1> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationLiquidityQuoteV1> quotes) {
    Map<String, TerminationExecutionBatchV1> result =
        new TreeMap<String, TerminationExecutionBatchV1>();
    Set<String> idempotencyKeys = new TreeSet<String>();
    Set<String> queueSequences = new TreeSet<String>();
    for (TerminationExecutionBatchV1 value : values) {
      String queueSequence =
          value.plan().planId() + "\u0000" + value.accountId() + "\u0000" + value.batchSequence();
      if (result.put(value.batchId(), value) != null
          || !idempotencyKeys.add(value.idempotencyKey())
          || !queueSequences.add(queueSequence)) {
        throw new IllegalArgumentException("duplicate termination execution batch identity");
      }
      TerminationExecutionPlanV1 plan = required(plans, value.plan().planId(), "execution plan");
      TerminationLiquidityQuoteV1 quote = required(quotes, value.quoteId(), "liquidity quote");
      if (!SettlementHashV1.recomputeExecutionBatchHash(value).equals(value.batchHash())
          || !samePlan(value.plan(), plan)
          || !value.quoteHash().equals(quote.quoteHash())
          || !value.accountId().equals(quote.accountId())
          || value.settlementGameDay() != quote.settlementGameDay()
          || value.stateGeneration() != quote.stateGeneration()
          || !value.marketEvidenceHash().equals(quote.marketEvidenceHash())
          || quote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED
          || value.status() != TerminationExecutionBatchStatusV1.COMMITTED) {
        throw new IllegalArgumentException("termination batch references do not close");
      }
    }
    return result;
  }

  private static Map<String, SettlementCashflowV1> validateCashflows(
      List<SettlementCashflowV1> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationPriceRecordV1> records,
      Map<String, TerminationLiquidityQuoteV1> quotes) {
    Map<String, SettlementCashflowV1> result = new TreeMap<String, SettlementCashflowV1>();
    Set<String> idempotencyKeys = new TreeSet<String>();
    Set<String> queueSequences = new TreeSet<String>();
    for (SettlementCashflowV1 value : values) {
      String queueSequence =
          value.planId() + "\u0000" + value.accountId() + "\u0000" + value.batchSequence();
      if (result.put(value.cashflowId(), value) != null
          || !idempotencyKeys.add(value.idempotencyKey())
          || !queueSequences.add(queueSequence)) {
        throw new IllegalArgumentException("duplicate termination settlement cashflow identity");
      }
      TerminationExecutionPlanV1 plan = required(plans, value.planId(), "execution plan");
      TerminationPriceRecordV1 record =
          required(records, value.terminationPriceRecordId(), "price record");
      TerminationLiquidityQuoteV1 quote = required(quotes, value.quoteId(), "liquidity quote");
      if (!SettlementHashV1.recomputeCashflowPayloadHash(value).equals(value.cashflowPayloadHash())
          || !value.planHash().equals(plan.planHash())
          || !value.quoteHash().equals(quote.quoteHash())
          || !value.accountId().equals(quote.accountId())
          || value.settlementGameDay() != quote.settlementGameDay()
          || value.stateGeneration() != quote.stateGeneration()
          || !value.recordSeriesId().equals(record.recordSeriesId())
          || value.recordVersion() != record.recordVersion()
          || !value.recordHash().equals(record.recordHash())) {
        throw new IllegalArgumentException("termination cashflow references do not close");
      }
    }
    return result;
  }

  private static EntryCounts validateEntries(
      List<TerminationStoreSnapshotV1.SettlementEntryV1> values,
      Map<String, TerminationExecutionPlanV1> plans,
      Map<String, TerminationLiquidityQuoteV1> quotes,
      Map<String, TerminationExecutionQueueV1> queues,
      Map<String, TerminationExecutionBatchV1> batches,
      Map<String, SettlementCashflowV1> cashflows) {
    EntryCounts counts = new EntryCounts();
    Set<String> idempotencyKeys = new TreeSet<String>();
    for (TerminationStoreSnapshotV1.SettlementEntryV1 value : values) {
      TerminationSettlementCommandV1 command = value.command();
      TerminationSettlementResultV1 result = value.result();
      if (!idempotencyKeys.add(command.idempotencyKey())
          || !SettlementHashV1.recomputeSettlementCommandHash(command)
              .equals(command.commandHash())) {
        throw new IllegalArgumentException("duplicate or invalid termination settlement command");
      }
      required(plans, command.planId(), "execution plan");
      TerminationLiquidityQuoteV1 quote = required(quotes, command.quoteId(), "liquidity quote");
      if (!command.quoteHash().equals(quote.quoteHash())
          || !command.planId().equals(quote.planId())
          || !command.accountId().equals(quote.accountId())
          || !command.instrumentId().equals(quote.instrumentId())
          || !command.expectedMarketEvidenceHash().equals(quote.marketEvidenceHash())
          || command.settlementGameDay() != quote.settlementGameDay()
          || command.stateGeneration() != quote.stateGeneration()) {
        throw new IllegalArgumentException("settlement command quote fence does not close");
      }
      if (result.batch().isPresent()
          || result.cashflow().isPresent()
          || result.queue().isPresent()) {
        if (!result.batch().isPresent()
            || !result.cashflow().isPresent()
            || !result.queue().isPresent()) {
          throw new IllegalArgumentException("settlement result references are incomplete");
        }
        TerminationExecutionBatchV1 batch =
            required(batches, result.batch().get().batchId(), "execution batch");
        SettlementCashflowV1 cashflow =
            required(cashflows, result.cashflow().get().cashflowId(), "settlement cashflow");
        TerminationExecutionQueueV1 queue =
            required(queues, result.queue().get().queueId(), "execution queue");
        if (!batch.equals(result.batch().get())
            || !cashflow.equals(result.cashflow().get())
            || !queue.equals(result.queue().get())) {
          throw new IllegalArgumentException(
              "settlement result references another committed payload");
        }
        validateSuccessfulEntry(command, batch, cashflow, queue);
        counts.incrementBatch(batch.batchId());
        counts.incrementCashflow(cashflow.cashflowId());
      }
    }
    return counts;
  }

  private static void validateSuccessfulEntry(
      TerminationSettlementCommandV1 command,
      TerminationExecutionBatchV1 batch,
      SettlementCashflowV1 cashflow,
      TerminationExecutionQueueV1 queue) {
    if (!command.accountId().equals(batch.accountId())
        || !command.planId().equals(batch.plan().planId())
        || !command.quoteId().equals(batch.quoteId())
        || !command.quoteHash().equals(batch.quoteHash())
        || !command.expectedMarketEvidenceHash().equals(batch.marketEvidenceHash())
        || command.settlementGameDay() != batch.settlementGameDay()
        || command.stateGeneration() != batch.stateGeneration()
        || !command.accountId().equals(cashflow.accountId())
        || !command.planId().equals(cashflow.planId())
        || !command.quoteId().equals(cashflow.quoteId())
        || !command.quoteHash().equals(cashflow.quoteHash())
        || command.settlementGameDay() != cashflow.settlementGameDay()
        || command.stateGeneration() != cashflow.stateGeneration()
        || !command.accountId().equals(queue.accountId())
        || !command.planId().equals(queue.plan().planId())
        || !batch.settlementCashflowId().equals(cashflow.cashflowId())
        || !batch.terminationBatchIdentityHash().equals(cashflow.terminationBatchIdentityHash())
        || !batch.ledgerTransactionId().equals(cashflow.ledgerTransactionId())
        || !batch.batchQuantity().equals(cashflow.settledQuantity())
        || !batch.batchNotional().equals(cashflow.grossNotional())
        || !batch.referencePrice().equals(cashflow.referencePrice())
        || !queue.lastQuoteId().isPresent()
        || !command.quoteId().equals(queue.lastQuoteId().get())) {
      throw new IllegalArgumentException("settlement entry references do not close");
    }
  }

  private static void validateCompleteEdges(
      List<TerminationExecutionBatchV1> batches,
      List<SettlementCashflowV1> cashflows,
      List<TerminationExecutionQueueV1> queues,
      Map<String, TerminationLiquidityQuoteV1> quotes,
      Map<String, SettlementCashflowV1> cashflowsById,
      EntryCounts counts) {
    for (TerminationExecutionBatchV1 batch : batches) {
      SettlementCashflowV1 cashflow =
          required(cashflowsById, batch.settlementCashflowId(), "settlement cashflow");
      if (counts.batchCount(batch.batchId()) != 1
          || counts.cashflowCount(cashflow.cashflowId()) != 1) {
        throw new IllegalArgumentException(
            "batch and cashflow must be referenced by exactly one settlement entry");
      }
      validateBatchCashflow(batch, cashflow);
    }
    for (SettlementCashflowV1 cashflow : cashflows) {
      if (counts.cashflowCount(cashflow.cashflowId()) != 1
          || !hasBatchForCashflow(batches, cashflow.cashflowId())) {
        throw new IllegalArgumentException("settlement cashflow has no closed batch edge");
      }
    }

    Map<String, List<TerminationExecutionBatchV1>> batchesByQueue =
        new TreeMap<String, List<TerminationExecutionBatchV1>>();
    for (TerminationExecutionBatchV1 batch : batches) {
      String key = queueKey(batch.plan().planId(), batch.accountId());
      List<TerminationExecutionBatchV1> values = batchesByQueue.get(key);
      if (values == null) {
        values = new ArrayList<TerminationExecutionBatchV1>();
        batchesByQueue.put(key, values);
      }
      values.add(batch);
    }
    for (TerminationExecutionQueueV1 queue : queues) {
      List<TerminationExecutionBatchV1> values =
          batchesByQueue.get(queueKey(queue.plan().planId(), queue.accountId()));
      if (values == null) {
        values = Collections.emptyList();
      }
      Set<Integer> sequences = new TreeSet<Integer>();
      long quantity = 0L;
      for (TerminationExecutionBatchV1 value : values) {
        if (!sequences.add(value.batchSequence())) {
          throw new IllegalArgumentException("queue contains duplicate batch sequences");
        }
        quantity = Math.addExact(quantity, value.batchQuantity().units());
      }
      if (quantity != queue.settledQuantity().units()) {
        throw new IllegalArgumentException(
            "queue settled quantity does not equal batch quantities");
      }
      if (values.isEmpty()) {
        if (queue.lastCommittedBatchSequence() != 0 || queue.settledQuantity().units() != 0L) {
          throw new IllegalArgumentException("empty queue reports committed settlement progress");
        }
        continue;
      }
      List<TerminationExecutionBatchV1> sorted = new ArrayList<TerminationExecutionBatchV1>(values);
      Collections.sort(
          sorted,
          new Comparator<TerminationExecutionBatchV1>() {
            @Override
            public int compare(
                TerminationExecutionBatchV1 left, TerminationExecutionBatchV1 right) {
              return Integer.compare(left.batchSequence(), right.batchSequence());
            }
          });
      for (int index = 0; index < sorted.size(); index++) {
        if (sorted.get(index).batchSequence() != index + 1) {
          throw new IllegalArgumentException(
              "queue batch sequences are not the complete consecutive history");
        }
      }
      TerminationExecutionBatchV1 latest = sorted.get(sorted.size() - 1);
      TerminationLiquidityQuoteV1 quote = required(quotes, latest.quoteId(), "liquidity quote");
      if (queue.lastCommittedBatchSequence() != sorted.size()
          || queue.lastCommittedStateGeneration() != latest.stateGeneration()
          || !queue.lastQuoteId().isPresent()
          || !queue.lastQuoteId().get().equals(latest.quoteId())
          || queue.lastQuoteStateGeneration() != quote.stateGeneration()) {
        throw new IllegalArgumentException("queue latest generation or quote fence does not close");
      }
    }
  }

  private static void validateBatchCashflow(
      TerminationExecutionBatchV1 batch, SettlementCashflowV1 cashflow) {
    if (!batch.accountId().equals(cashflow.accountId())
        || !batch.plan().planId().equals(cashflow.planId())
        || !batch.plan().planHash().equals(cashflow.planHash())
        || !batch.quoteId().equals(cashflow.quoteId())
        || !batch.quoteHash().equals(cashflow.quoteHash())
        || batch.settlementGameDay() != cashflow.settlementGameDay()
        || batch.stateGeneration() != cashflow.stateGeneration()
        || !batch.settlementCashflowId().equals(cashflow.cashflowId())
        || batch.batchSequence() != cashflow.batchSequence()
        || batch.cashflowVersion() != cashflow.cashflowVersion()
        || !batch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
        || !batch.terminationBatchIdentityHash().equals(cashflow.terminationBatchIdentityHash())
        || !batch.ledgerTransactionId().equals(cashflow.ledgerTransactionId())
        || !batch.batchQuantity().equals(cashflow.settledQuantity())
        || !batch.batchNotional().equals(cashflow.grossNotional())
        || !batch.referencePrice().equals(cashflow.referencePrice())) {
      throw new IllegalArgumentException("termination batch and settlement cashflow do not close");
    }
  }

  private static boolean hasBatchForCashflow(
      List<TerminationExecutionBatchV1> batches, String cashflowId) {
    for (TerminationExecutionBatchV1 batch : batches) {
      if (batch.settlementCashflowId().equals(cashflowId)) {
        return true;
      }
    }
    return false;
  }

  private static boolean samePlan(
      TerminationExecutionPlanRefV1 left, TerminationExecutionPlanV1 right) {
    return left.planId().equals(right.planId())
        && left.planHash().equals(right.planHash())
        && left.terminationEventId().equals(right.terminationEventId())
        && left.terminationPriceRecordId().equals(right.terminationPriceRecordId())
        && left.recordHash().equals(right.recordHash())
        && left.instrumentId().equals(right.instrumentId())
        && left.terminationKind() == right.terminationKind()
        && left.gameDay() == right.gameDay()
        && left.stateGeneration() == right.stateGeneration()
        && left.settlementMode() == right.settlementMode()
        && left.feePolicyVersion() == right.feePolicyVersion()
        && left.status() == right.status();
  }

  private static String queueKey(String planId, String accountId) {
    return planId.length() + ":" + planId + accountId;
  }

  private static <T> T required(Map<String, T> values, String key, String label) {
    T value = values.get(key);
    if (value == null) {
      throw new IllegalArgumentException(label + " is unavailable: " + key);
    }
    return value;
  }

  private static final class EntryCounts {
    private final Map<String, Integer> batches = new TreeMap<String, Integer>();
    private final Map<String, Integer> cashflows = new TreeMap<String, Integer>();

    private void incrementBatch(String id) {
      batches.put(id, count(batches.get(id)));
    }

    private void incrementCashflow(String id) {
      cashflows.put(id, count(cashflows.get(id)));
    }

    private int batchCount(String id) {
      Integer value = batches.get(id);
      return value == null ? 0 : value.intValue();
    }

    private int cashflowCount(String id) {
      Integer value = cashflows.get(id);
      return value == null ? 0 : value.intValue();
    }

    private static int count(Integer value) {
      return value == null ? 1 : Math.addExact(value.intValue(), 1);
    }
  }
}
