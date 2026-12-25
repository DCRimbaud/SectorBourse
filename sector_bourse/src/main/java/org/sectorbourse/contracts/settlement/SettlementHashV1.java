/*
 * 职责：为结算合约提供 ABI156 单源规范哈希与稳定标识重算入口。
 * 边界：只把已投影 DTO 交给 Rust，不在 Java 内执行字段编码、排序或 SHA-256。
 */
package org.sectorbourse.contracts.settlement;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerPosting;

/** 为结算合约提供类型化规范哈希与稳定标识 API。 */
public final class SettlementHashV1 {
  private SettlementHashV1() {}

  /** 重新计算终止参考价策略哈希。 */
  public static String recomputeTerminationPricePolicyHash(
      TerminationReferencePricePolicyV1 policy) {
    return SettlementContractProtocolV1.referencePricePolicyHash(
        Objects.requireNonNull(policy, "policy"));
  }

  /** 重新计算已提交收盘价历史哈希。 */
  public static String recomputeClosingPriceHistoryHash(CommittedClosingPriceHistoryV1 history) {
    return SettlementContractProtocolV1.closingPriceHistoryHash(
        Objects.requireNonNull(history, "history"));
  }

  /** 重新计算已选样本窗口哈希。 */
  public static String recomputeSampleWindowHash(
      List<TerminationPriceSampleV1> samples,
      long collectionEndGameDay,
      TerminationReferencePricePolicyV1 policy) {
    return SettlementContractProtocolV1.sampleWindowHash(
        Objects.requireNonNull(samples, "samples"),
        collectionEndGameDay,
        Objects.requireNonNull(policy, "policy"));
  }

  /** 重新计算仅追加价格候选键。 */
  public static String recomputeExactCandidateKey(
      String recordSeriesId,
      long collectionEndGameDay,
      String sampleWindowHash,
      String policyHash,
      int policyVersion,
      String algorithmVersion) {
    return SettlementContractProtocolV1.exactCandidateKey(
        recordSeriesId,
        collectionEndGameDay,
        sampleWindowHash,
        policyHash,
        policyVersion,
        algorithmVersion);
  }

  /** 重新计算终止价格记录哈希。 */
  public static String recomputePriceRecordHash(TerminationPriceRecordV1 record) {
    return Objects.requireNonNull(
        SettlementContractProtocolV1.priceRecord(
                SettlementContractProtocolV1.wirePriceRecord(
                    Objects.requireNonNull(record, "record")))
            .getRecordHash(),
        "recordHash");
  }

  /** 重新计算终止费用策略哈希。 */
  public static String recomputeFeePolicyHash(TerminationFeePolicyV1 policy) {
    return SettlementContractProtocolV1.feePolicyHash(
        SettlementContractProtocolV1.wireFeePolicy(Objects.requireNonNull(policy, "policy")));
  }

  /** 重新计算终止执行计划哈希。 */
  public static String recomputeExecutionPlanHash(TerminationExecutionPlanV1 plan) {
    return SettlementContractProtocolV1.executionPlanHash(Objects.requireNonNull(plan, "plan"));
  }

  /** 重新计算终止执行队列哈希。 */
  public static String recomputeExecutionQueueHash(TerminationExecutionQueueV1 queue) {
    return SettlementContractProtocolV1.executionQueueHash(Objects.requireNonNull(queue, "queue"));
  }

  /** 重新计算终止执行批次哈希。 */
  public static String recomputeExecutionBatchHash(TerminationExecutionBatchV1 batch) {
    return SettlementContractProtocolV1.executionBatchHash(Objects.requireNonNull(batch, "batch"));
  }

  /** 重新计算规范过账集哈希。 */
  public static String recomputePostingsHash(List<LedgerPosting> postings) {
    Objects.requireNonNull(postings, "postings");
    for (LedgerPosting posting : postings) {
      Objects.requireNonNull(posting, "posting");
    }
    return SettlementContractProtocolV1.postingsHash(postings);
  }

  /** 重新计算结算现金流载荷哈希。 */
  public static String recomputeCashflowPayloadHash(SettlementCashflowV1 cashflow) {
    return SettlementContractProtocolV1.cashflowPayloadHash(
        Objects.requireNonNull(cashflow, "cashflow"));
  }

  /** 重新计算终止结算命令哈希。 */
  public static String recomputeSettlementCommandHash(TerminationSettlementCommandV1 command) {
    return SettlementContractProtocolV1.settlementCommandHash(
        Objects.requireNonNull(command, "command"));
  }

  /** 重新计算终止结算结果哈希。 */
  public static String recomputeSettlementResultHash(TerminationSettlementResultV1 result) {
    return SettlementContractProtocolV1.settlementResultHash(
        Objects.requireNonNull(result, "result"));
  }

  /** 重新计算终止流动性报价哈希。 */
  public static String recomputeLiquidityQuoteHash(TerminationLiquidityQuoteV1 quote) {
    return SettlementContractProtocolV1.liquidityQuoteHash(Objects.requireNonNull(quote, "quote"));
  }

  /** 重新计算完整终止批次身份哈希。 */
  public static String terminationBatchIdentityHash(
      TerminationExecutionPlanRefV1 plan,
      TerminationPriceRecordV1 record,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    return SettlementContractProtocolV1.terminationBatchIdentityHash(
        Objects.requireNonNull(plan, "plan"),
        Objects.requireNonNull(record, "record"),
        accountId,
        batchSequence,
        marketEvidenceHash,
        stateGeneration);
  }

  /** 从域与规范输入派生稳定标识。 */
  public static String derivedId(String domain, String canonicalInput) {
    return SettlementContractProtocolV1.derivedId(domain, canonicalInput);
  }

  /** 重新计算终止事件哈希。 */
  public static String recomputeEventHash(CompanyTerminationEventV1 event) {
    return SettlementContractProtocolV1.eventHash(Objects.requireNonNull(event, "event"));
  }
}
