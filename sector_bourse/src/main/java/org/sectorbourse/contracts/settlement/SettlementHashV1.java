// 结算合约的类型化规范哈希与稳定标识 API，全部返回小写 SHA-256。
// 覆盖定价策略、收盘价历史、样本窗口、价格记录、费用策略、执行计划/队列/批次、报价、现金流、命令与结果等重算入口。
// 批次身份哈希由计划、价格记录、账户、批次序号、市场证据哈希与执行代次派生；派生标识由域标签加规范输入文本生成。
// 入参校验：序号与代次非负、标识符与哈希格式合法，非法即抛出非法参数异常。

package org.sectorbourse.contracts.settlement;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerPosting;

/** 为结算合约提供类型化规范哈希与稳定标识 API。 */
public final class SettlementHashV1 {
  private SettlementHashV1() {}

  /**
   * 重新计算一个终止参考价策略哈希。
   *
   * @param policy 定价策略
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeTerminationPricePolicyHash(
      TerminationReferencePricePolicyV1 policy) {
    return SettlementCanonicalHash.terminationPricePolicy(Objects.requireNonNull(policy, "policy"));
  }

  /**
   * 重新计算一个已提交收盘价历史哈希。
   *
   * @param history 已提交历史
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeClosingPriceHistoryHash(CommittedClosingPriceHistoryV1 history) {
    return SettlementCanonicalHash.closingPriceHistory(Objects.requireNonNull(history, "history"));
  }

  /**
   * 重新计算一个已选样本窗口哈希。
   *
   * @param samples 有序的已认证样本
   * @param collectionEndGameDay 最终采集日
   * @param policy 定价策略
   * @return 小写 SHA-256 哈希
   * @throws IllegalArgumentException 如果采集日为负数
   */
  public static String recomputeSampleWindowHash(
      List<TerminationPriceSampleV1> samples,
      long collectionEndGameDay,
      TerminationReferencePricePolicyV1 policy) {
    Objects.requireNonNull(samples, "samples");
    if (collectionEndGameDay < 0L) {
      throw new IllegalArgumentException("collectionEndGameDay must be non-negative");
    }
    return SettlementCanonicalHash.sampleWindow(
        samples, collectionEndGameDay, Objects.requireNonNull(policy, "policy"));
  }

  /**
   * 重新计算一个精确的仅追加价格候选键。
   *
   * @param recordSeriesId 稳定序列标识
   * @param collectionEndGameDay 最终采集日
   * @param sampleWindowHash 已选样本窗口哈希
   * @param policyHash 定价策略哈希
   * @param policyVersion 正的策略版本
   * @param algorithmVersion 稳定的算法版本
   * @return 小写 SHA-256 候选键
   * @throws IllegalArgumentException 如果日期、版本、标识符或哈希无效
   */
  public static String recomputeExactCandidateKey(
      String recordSeriesId,
      long collectionEndGameDay,
      String sampleWindowHash,
      String policyHash,
      int policyVersion,
      String algorithmVersion) {
    if (collectionEndGameDay < 0L || policyVersion <= 0) {
      throw new IllegalArgumentException("candidate day and policy version are invalid");
    }
    return SettlementCanonicalHash.exactCandidate(
        SettlementText.requireIdentifier(recordSeriesId, "recordSeriesId", 160),
        collectionEndGameDay,
        SettlementText.requireSha256(sampleWindowHash, "sampleWindowHash"),
        SettlementText.requireSha256(policyHash, "policyHash"),
        policyVersion,
        SettlementText.requireIdentifier(algorithmVersion, "algorithmVersion", 64));
  }

  /**
   * 重新计算一个仅追加终止价格记录哈希。
   *
   * @param record 价格记录
   * @return 小写 SHA-256 哈希
   */
  public static String recomputePriceRecordHash(TerminationPriceRecordV1 record) {
    return SettlementCanonicalHash.priceRecord(Objects.requireNonNull(record, "record"));
  }

  /**
   * 重新计算一个终止费用策略哈希。
   *
   * @param policy 费用策略
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeFeePolicyHash(TerminationFeePolicyV1 policy) {
    return SettlementCanonicalHash.feePolicy(Objects.requireNonNull(policy, "policy"));
  }

  /**
   * 重新计算一个终止执行计划哈希。
   *
   * @param plan 执行计划
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeExecutionPlanHash(TerminationExecutionPlanV1 plan) {
    return SettlementCanonicalHash.executionPlan(Objects.requireNonNull(plan, "plan"));
  }

  /**
   * 重新计算一个终止执行队列哈希。
   *
   * @param queue 执行队列
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeExecutionQueueHash(TerminationExecutionQueueV1 queue) {
    return SettlementCanonicalHash.executionQueue(Objects.requireNonNull(queue, "queue"));
  }

  /**
   * 重新计算一个终止执行批次哈希。
   *
   * @param batch 执行批次
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeExecutionBatchHash(TerminationExecutionBatchV1 batch) {
    return SettlementCanonicalHash.executionBatch(Objects.requireNonNull(batch, "batch"));
  }

  /**
   * 重新计算一个规范过账集哈希。
   *
   * @param postings 完整的账本过账
   * @return 小写 SHA-256 哈希
   */
  public static String recomputePostingsHash(List<LedgerPosting> postings) {
    Objects.requireNonNull(postings, "postings");
    for (LedgerPosting posting : postings) {
      Objects.requireNonNull(posting, "posting");
    }
    return SettlementCanonicalHash.postings(postings);
  }

  /**
   * 重新计算一个结算现金流载荷哈希。
   *
   * @param cashflow 结算现金流
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeCashflowPayloadHash(SettlementCashflowV1 cashflow) {
    return SettlementCanonicalHash.cashflowPayload(Objects.requireNonNull(cashflow, "cashflow"));
  }

  /**
   * 重新计算一个结算命令哈希。
   *
   * @param command 结算命令
   * @return 小写 SHA-256 哈希
   */
  public static String recomputeSettlementCommandHash(TerminationSettlementCommandV1 command) {
    return SettlementCanonicalHash.settlementCommand(Objects.requireNonNull(command, "command"));
  }

  /**
   * 重新计算一个完整的结算结果载荷哈希。
   *
   * @param result 结算结果
   * @return 小写 SHA-256 结果哈希
   */
  public static String recomputeSettlementResultHash(TerminationSettlementResultV1 result) {
    return SettlementCanonicalHash.settlementResult(Objects.requireNonNull(result, "result"));
  }

  /**
   * 重新计算一个已提交终止流动性报价哈希。
   *
   * @param quote 流动性报价
   * @return 小写 SHA-256 报价哈希
   */
  public static String recomputeLiquidityQuoteHash(TerminationLiquidityQuoteV1 quote) {
    return SettlementCanonicalHash.liquidityQuote(Objects.requireNonNull(quote, "quote"));
  }

  /**
   * 重新计算完整的终止批次标识哈希。
   *
   * @param plan 已签发的计划引用
   * @param record 已认证价格记录
   * @param accountId 所属账户标识
   * @param batchSequence 正的批次序号
   * @param marketEvidenceHash 已提交市场证据哈希
   * @param stateGeneration 非负执行代次
   * @return 小写 SHA-256 标识哈希
   * @throws IllegalArgumentException 如果序号、代次、标识符或哈希无效
   */
  public static String terminationBatchIdentityHash(
      TerminationExecutionPlanRefV1 plan,
      TerminationPriceRecordV1 record,
      String accountId,
      int batchSequence,
      String marketEvidenceHash,
      long stateGeneration) {
    if (batchSequence <= 0 || stateGeneration < 0L) {
      throw new IllegalArgumentException("batch sequence and generation are invalid");
    }
    return SettlementCanonicalHash.batchIdentity(
        Objects.requireNonNull(plan, "plan"),
        Objects.requireNonNull(record, "record"),
        SettlementText.requireIdentifier(accountId, "accountId", 64),
        batchSequence,
        SettlementText.requireSha256(marketEvidenceHash, "marketEvidenceHash"),
        stateGeneration);
  }

  /**
   * 从域与规范输入派生稳定标识。
   *
   * @param domain 稳定域标签
   * @param canonicalInput 规范输入文本
   * @return 小写 SHA-256 标识
   */
  public static String derivedId(String domain, String canonicalInput) {
    return SettlementCanonicalHash.derived(
        SettlementText.requireIdentifier(domain, "domain", 64),
        SettlementText.requireIdentifier(canonicalInput, "canonicalInput", 512));
  }

  /**
   * 重新计算终止事件哈希。
   *
   * @param event 终止事件
   * @return 小写 SHA-256 事件哈希
   */
  public static String recomputeEventHash(CompanyTerminationEventV1 event) {
    return SettlementCanonicalHash.event(Objects.requireNonNull(event, "event"));
  }
}
