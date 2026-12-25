// 单个终止队列的不可变已提交执行批次 DTO；闭合校验、名义金额与 batchHash 由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.settlement;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import sxb.protocol.SxbContractClosureExecutionBatchRequestV1T;

/** 单个终止队列的不可变已提交执行批次。 */
public final class TerminationExecutionBatchV1 {
  private final String batchId;
  private final TerminationExecutionPlanRefV1 plan;
  private final String quoteId;
  private final String quoteHash;
  private final String accountId;
  private final int batchSequence;
  private final long settlementGameDay;
  private final long stateGeneration;
  private final String marketEvidenceHash;
  private final String terminationBatchIdentityHash;
  private final Quantity batchQuantity;
  private final Money batchNotional;
  private final Price referencePrice;
  private final int cashflowVersion;
  private final String cashflowPayloadHash;
  private final String settlementCashflowId;
  private final String ledgerTransactionId;
  private final String idempotencyKey;
  private final TerminationExecutionBatchStatusV1 status;
  private final String batchHash;

  /**
   * 创建一个已提交的终止执行批次。
   *
   * @param batchId 稳定的批次标识
   * @param plan 精确的已签发计划引用
   * @param quote 已提交的终止流动性报价
   * @param accountId 所属账户标识
   * @param batchSequence 正的队列本地序列号
   * @param settlementGameDay 非负的结算日
   * @param stateGeneration 非负的执行代次
   * @param marketEvidenceHash 已提交的市场证据哈希
   * @param terminationBatchIdentityHash 规范化的完整批次标识哈希
   * @param batchQuantity 正的已结算数量
   * @param batchNotional 正的总名义金额
   * @param referencePrice 经认证的固定价格
   * @param cashflowVersion 正的现金流版本
   * @param cashflowPayloadHash 规范化的现金流载荷哈希
   * @param settlementCashflowId 稳定的现金流标识
   * @param ledgerTransactionId 已提交的账本事务标识
   * @param idempotencyKey 稳定的批次幂等键
   * @param status 已提交的批次状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果序列号、日、代次、数量、金额或哈希 无效
   */
  public TerminationExecutionBatchV1(
      String batchId,
      TerminationExecutionPlanRefV1 plan,
      TerminationLiquidityQuoteV1 quote,
      String accountId,
      int batchSequence,
      long settlementGameDay,
      long stateGeneration,
      String marketEvidenceHash,
      String terminationBatchIdentityHash,
      Quantity batchQuantity,
      Money batchNotional,
      Price referencePrice,
      int cashflowVersion,
      String cashflowPayloadHash,
      String settlementCashflowId,
      String ledgerTransactionId,
      String idempotencyKey,
      TerminationExecutionBatchStatusV1 status) {
    TerminationExecutionPlanRefV1 checkedPlan = Objects.requireNonNull(plan, "plan");
    TerminationLiquidityQuoteV1 checkedQuote = Objects.requireNonNull(quote, "quote");
    SxbContractClosureExecutionBatchRequestV1T request =
        new SxbContractClosureExecutionBatchRequestV1T();
    request.setBatchId(Objects.requireNonNull(batchId, "batchId"));
    request.setPlan(SettlementContractProtocolV1.wirePlanRef(checkedPlan));
    request.setQuote(SettlementContractProtocolV1.wireLiquidityQuote(checkedQuote));
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setBatchSequence(batchSequence);
    request.setSettlementGameDay(settlementGameDay);
    request.setStateGeneration(stateGeneration);
    request.setMarketEvidenceHash(Objects.requireNonNull(marketEvidenceHash, "marketEvidenceHash"));
    request.setTerminationBatchIdentityHash(
        Objects.requireNonNull(terminationBatchIdentityHash, "terminationBatchIdentityHash"));
    request.setBatchQuantityUnits(Objects.requireNonNull(batchQuantity, "batchQuantity").units());
    request.setBatchNotionalMinorUnits(
        Objects.requireNonNull(batchNotional, "batchNotional").minorUnits());
    request.setReferencePriceRaw(Objects.requireNonNull(referencePrice, "referencePrice").raw());
    request.setCashflowVersion(cashflowVersion);
    request.setCashflowPayloadHash(
        Objects.requireNonNull(cashflowPayloadHash, "cashflowPayloadHash"));
    request.setSettlementCashflowId(
        Objects.requireNonNull(settlementCashflowId, "settlementCashflowId"));
    request.setLedgerTransactionId(
        Objects.requireNonNull(ledgerTransactionId, "ledgerTransactionId"));
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setStatus(Objects.requireNonNull(status, "status").name());
    String projectedHash = SettlementContractProtocolV1.executionBatchHash(request);

    this.batchId = batchId;
    this.plan = checkedPlan;
    this.quoteId = checkedQuote.quoteId();
    this.quoteHash = checkedQuote.quoteHash();
    this.accountId = accountId;
    this.batchSequence = batchSequence;
    this.settlementGameDay = settlementGameDay;
    this.stateGeneration = stateGeneration;
    this.marketEvidenceHash = marketEvidenceHash;
    this.terminationBatchIdentityHash = terminationBatchIdentityHash;
    this.batchQuantity = batchQuantity;
    this.batchNotional = batchNotional;
    this.referencePrice = referencePrice;
    this.cashflowVersion = cashflowVersion;
    this.cashflowPayloadHash = cashflowPayloadHash;
    this.settlementCashflowId = settlementCashflowId;
    this.ledgerTransactionId = ledgerTransactionId;
    this.idempotencyKey = idempotencyKey;
    this.status = status;
    this.batchHash = Objects.requireNonNull(projectedHash, "batchHash");
  }

  /**
   * 返回稳定的批次标识。
   *
   * @return 稳定的批次标识
   */
  public String batchId() {
    return batchId;
  }

  /**
   * 返回精确的已签发计划引用。
   *
   * @return 精确的已签发计划引用
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationExecutionPlanRefV1 is an immutable value object.")
  public TerminationExecutionPlanRefV1 plan() {
    return plan;
  }

  /**
   * 返回已提交的终止流动性报价标识。
   *
   * @return 报价标识
   */
  public String quoteId() {
    return quoteId;
  }

  /**
   * 返回已提交的终止流动性报价哈希。
   *
   * @return 报价哈希
   */
  public String quoteHash() {
    return quoteHash;
  }

  /**
   * 返回所属账户标识。
   *
   * @return 所属账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回队列本地的批次序列号。
   *
   * @return 队列本地的批次序列号
   */
  public int batchSequence() {
    return batchSequence;
  }

  /**
   * 返回结算游戏日。
   *
   * @return 结算游戏日
   */
  public long settlementGameDay() {
    return settlementGameDay;
  }

  /**
   * 返回执行代次。
   *
   * @return 执行状态代次
   */
  public long stateGeneration() {
    return stateGeneration;
  }

  /**
   * 返回已提交的市场证据哈希。
   *
   * @return 已提交的市场证据哈希
   */
  public String marketEvidenceHash() {
    return marketEvidenceHash;
  }

  /**
   * 返回规范化的完整批次标识哈希。
   *
   * @return 规范化的完整批次标识哈希
   */
  public String terminationBatchIdentityHash() {
    return terminationBatchIdentityHash;
  }

  /**
   * 返回已结算数量。
   *
   * @return 已结算的批次数量
   */
  public Quantity batchQuantity() {
    return batchQuantity;
  }

  /**
   * 返回总名义金额。
   *
   * @return 批次总名义金额
   */
  public Money batchNotional() {
    return batchNotional;
  }

  /**
   * 返回经认证的固定价格。
   *
   * @return 经认证的固定价格
   */
  public Price referencePrice() {
    return referencePrice;
  }

  /**
   * 返回现金流版本。
   *
   * @return 已提交的现金流版本
   */
  public int cashflowVersion() {
    return cashflowVersion;
  }

  /**
   * 返回规范化的现金流载荷哈希。
   *
   * @return 规范化的现金流载荷哈希
   */
  public String cashflowPayloadHash() {
    return cashflowPayloadHash;
  }

  /**
   * 返回结算现金流标识。
   *
   * @return 结算现金流标识
   */
  public String settlementCashflowId() {
    return settlementCashflowId;
  }

  /**
   * 返回账本事务标识。
   *
   * @return 已提交的账本事务标识
   */
  public String ledgerTransactionId() {
    return ledgerTransactionId;
  }

  /**
   * 返回稳定的批次幂等键。
   *
   * @return 稳定的批次幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回已提交的批次状态。
   *
   * @return 已提交的批次状态
   */
  public TerminationExecutionBatchStatusV1 status() {
    return status;
  }

  /**
   * 返回规范化的批次哈希。
   *
   * @return 规范化的批次哈希
   */
  public String batchHash() {
    return batchHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationExecutionBatchV1
            && batchHash.equals(((TerminationExecutionBatchV1) other).batchHash));
  }

  @Override
  public int hashCode() {
    return batchHash.hashCode();
  }
}
