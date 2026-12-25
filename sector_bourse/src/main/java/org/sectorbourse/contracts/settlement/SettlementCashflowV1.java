// 不可变的 NPC 多头纯现金结算现金流 DTO；引用闭合、经济派生、过账证据与规范哈希由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import sxb.protocol.SxbContractClosureCashflowResponseV1T;

/**
 * 不可变的、由 04 持有的纯现金结算现金流。
 *
 * <p>MVP 档案仅限于正 NPC 存量多头。该现金流携带精确的 认证价格、账面金额、费用、已实现结果、现金或债务增量，以及平衡的 终止账本交易。它绝不包含空头、保证金、基金或衍生品路径。
 */
public final class SettlementCashflowV1 {
  /** 当前现金流模式版本。 */
  public static final int CASHFLOW_SCHEMA_VERSION = 1;

  /** 当前终止身份模式版本。 */
  public static final int IDENTITY_SCHEMA_VERSION = 1;

  private final int cashflowSchemaVersion;
  private final int identitySchemaVersion;
  private final String cashflowId;
  private final String idempotencyKey;
  private final String terminationBatchIdentityHash;
  private final String planId;
  private final String planHash;
  private final String quoteId;
  private final String quoteHash;
  private final String accountId;
  private final int batchSequence;
  private final int cashflowVersion;
  private final String terminationPriceRecordId;
  private final String recordSeriesId;
  private final int recordVersion;
  private final String recordHash;
  private final long gameDay;
  private final long collectionEndGameDay;
  private final String sampleWindowHash;
  private final long recordStateGeneration;
  private final long settlementGameDay;
  private final long stateGeneration;
  private final String instrumentId;
  private final Quantity settledQuantity;
  private final Price referencePrice;
  private final Money grossNotional;
  private final Money explicitHaircut;
  private final Money grossCashflow;
  private final Money carryingAmount;
  private final Money terminationFee;
  private final Money netCashflow;
  private final Money cashIncrease;
  private final Money cashDecrease;
  private final Money debtIncrease;
  private final Money realizedPnl;
  private final long beforePositionVersion;
  private final String beforePositionHash;
  private final long afterPositionVersion;
  private final String afterPositionHash;
  private final String ledgerTransactionId;
  private final LedgerTransaction ledgerTransaction;
  private final String postingsHash;
  private final String cashflowPayloadHash;
  private final SettlementCashflowStatusV1 status;

  /**
   * 创建一个完全闭合的 NPC 多头股票纯现金结算现金流。
   *
   * @param cashflowId 稳定的现金流身份
   * @param idempotencyKey 稳定的现金流幂等键
   * @param terminationBatchIdentityHash 完整的批次身份哈希
   * @param plan 已签发的计划引用
   * @param record 认证价格记录
   * @param quote 已提交的终止流动性报价
   * @param accountId 持有账户身份
   * @param batchSequence 正的批次序号
   * @param cashflowVersion 正的现金流版本
   * @param settlementGameDay 非负的结算日
   * @param stateGeneration 非负的执行代次
   * @param settledQuantity 正的已结算数量
   * @param referencePrice 认证的固定价格
   * @param grossNotional 正的扣减前总名义金额
   * @param explicitHaircut 非负的显式终止扣减
   * @param grossCashflow 显式扣减后的正现金流
   * @param carryingAmount 非负的移除账面金额
   * @param terminationFee 非负的终止费用
   * @param cashDecrease 非负的自由现金支付
   * @param debtIncrease 现金瀑布之后产生的非负债务
   * @param beforePositionVersion 先前已提交的批次版本
   * @param beforePositionHash 先前已提交的批次载荷哈希
   * @param afterPositionVersion 结果已提交的批次版本
   * @param afterPositionHash 结果已提交的批次载荷哈希
   * @param ledgerTransaction 精确的已提交终止交易
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果身份、金额、记账或账本交易 不能闭合
   */
  public SettlementCashflowV1(
      String cashflowId,
      String idempotencyKey,
      String terminationBatchIdentityHash,
      TerminationExecutionPlanRefV1 plan,
      TerminationPriceRecordV1 record,
      TerminationLiquidityQuoteV1 quote,
      String accountId,
      int batchSequence,
      int cashflowVersion,
      long settlementGameDay,
      long stateGeneration,
      Quantity settledQuantity,
      Price referencePrice,
      Money grossNotional,
      Money explicitHaircut,
      Money grossCashflow,
      Money carryingAmount,
      Money terminationFee,
      Money cashDecrease,
      Money debtIncrease,
      long beforePositionVersion,
      String beforePositionHash,
      long afterPositionVersion,
      String afterPositionHash,
      LedgerTransaction ledgerTransaction) {
    this.cashflowSchemaVersion = CASHFLOW_SCHEMA_VERSION;
    this.identitySchemaVersion = IDENTITY_SCHEMA_VERSION;
    TerminationExecutionPlanRefV1 checkedPlan = Objects.requireNonNull(plan, "plan");
    TerminationPriceRecordV1 checkedRecord = Objects.requireNonNull(record, "record");
    TerminationLiquidityQuoteV1 checkedQuote = Objects.requireNonNull(quote, "quote");
    LedgerTransaction checkedLedger =
        Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
    SxbContractClosureCashflowResponseV1T projected =
        SettlementContractProtocolV1.cashflow(
            Objects.requireNonNull(cashflowId, "cashflowId"),
            Objects.requireNonNull(idempotencyKey, "idempotencyKey"),
            Objects.requireNonNull(terminationBatchIdentityHash, "terminationBatchIdentityHash"),
            SettlementContractProtocolV1.wirePlanRef(checkedPlan),
            SettlementContractProtocolV1.wirePriceRecord(checkedRecord),
            SettlementContractProtocolV1.wireLiquidityQuote(checkedQuote),
            Objects.requireNonNull(accountId, "accountId"),
            batchSequence,
            cashflowVersion,
            settlementGameDay,
            stateGeneration,
            Objects.requireNonNull(settledQuantity, "settledQuantity").units(),
            Objects.requireNonNull(referencePrice, "referencePrice").raw(),
            Objects.requireNonNull(grossNotional, "grossNotional").minorUnits(),
            Objects.requireNonNull(explicitHaircut, "explicitHaircut").minorUnits(),
            Objects.requireNonNull(grossCashflow, "grossCashflow").minorUnits(),
            Objects.requireNonNull(carryingAmount, "carryingAmount").minorUnits(),
            Objects.requireNonNull(terminationFee, "terminationFee").minorUnits(),
            Objects.requireNonNull(cashDecrease, "cashDecrease").minorUnits(),
            Objects.requireNonNull(debtIncrease, "debtIncrease").minorUnits(),
            beforePositionVersion,
            Objects.requireNonNull(beforePositionHash, "beforePositionHash"),
            afterPositionVersion,
            Objects.requireNonNull(afterPositionHash, "afterPositionHash"),
            org.sectorbourse.contracts.ledger.ContractClosureProtocolV1.encodeLedgerTransaction(
                checkedLedger));

    this.cashflowId = cashflowId;
    this.idempotencyKey = idempotencyKey;
    this.terminationBatchIdentityHash = terminationBatchIdentityHash;
    this.planId = checkedPlan.planId();
    this.planHash = checkedPlan.planHash();
    this.quoteId = checkedQuote.quoteId();
    this.quoteHash = checkedQuote.quoteHash();
    this.accountId = accountId;
    this.batchSequence = batchSequence;
    this.cashflowVersion = cashflowVersion;
    this.terminationPriceRecordId = checkedRecord.recordId();
    this.recordSeriesId = checkedRecord.recordSeriesId();
    this.recordVersion = checkedRecord.recordVersion();
    this.recordHash = checkedRecord.recordHash();
    this.gameDay = checkedRecord.gameDay();
    this.collectionEndGameDay = checkedRecord.collectionEndGameDay();
    this.sampleWindowHash = checkedRecord.sampleWindowHash();
    this.recordStateGeneration = checkedRecord.stateGeneration();
    this.settlementGameDay = settlementGameDay;
    this.stateGeneration = stateGeneration;
    this.instrumentId = checkedPlan.instrumentId();
    this.settledQuantity = settledQuantity;
    this.referencePrice = referencePrice;
    this.grossNotional = grossNotional;
    this.explicitHaircut = explicitHaircut;
    this.grossCashflow = grossCashflow;
    this.carryingAmount = carryingAmount;
    this.terminationFee = terminationFee;
    this.netCashflow = Money.ofMinorUnits(projected.getNetCashflowMinorUnits());
    this.cashIncrease = Money.ofMinorUnits(projected.getCashIncreaseMinorUnits());
    this.cashDecrease = cashDecrease;
    this.debtIncrease = debtIncrease;
    this.realizedPnl = Money.ofMinorUnits(projected.getRealizedPnlMinorUnits());
    this.beforePositionVersion = beforePositionVersion;
    this.beforePositionHash = beforePositionHash;
    this.afterPositionVersion = afterPositionVersion;
    this.afterPositionHash = afterPositionHash;
    this.ledgerTransactionId = checkedLedger.transactionId();
    this.ledgerTransaction = checkedLedger;
    this.postingsHash = Objects.requireNonNull(projected.getPostingsHash(), "postingsHash");
    this.status = SettlementCashflowStatusV1.COMMITTED;
    this.cashflowPayloadHash =
        Objects.requireNonNull(projected.getCashflowPayloadHash(), "cashflowPayloadHash");
  }

  /**
   * 返回现金流模式版本。
   *
   * @return 现金流模式版本
   */
  public int cashflowSchemaVersion() {
    return cashflowSchemaVersion;
  }

  /**
   * 返回终止身份模式版本。
   *
   * @return 终止身份模式版本
   */
  public int identitySchemaVersion() {
    return identitySchemaVersion;
  }

  /**
   * 返回稳定的现金流身份。
   *
   * @return 稳定的现金流身份
   */
  public String cashflowId() {
    return cashflowId;
  }

  /**
   * 返回稳定的现金流幂等键。
   *
   * @return 稳定的现金流幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回完整的终止批次身份哈希。
   *
   * @return 完整的终止批次身份哈希
   */
  public String terminationBatchIdentityHash() {
    return terminationBatchIdentityHash;
  }

  /**
   * 返回已签发的计划身份。
   *
   * @return 已签发的计划身份
   */
  public String planId() {
    return planId;
  }

  /**
   * 返回已签发的计划哈希。
   *
   * @return 已签发的计划哈希
   */
  public String planHash() {
    return planHash;
  }

  /**
   * 返回已提交的终止流动性报价身份。
   *
   * @return 报价身份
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
   * 返回持有账户身份。
   *
   * @return 持有账户身份
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回批次序号。
   *
   * @return 批次序号
   */
  public int batchSequence() {
    return batchSequence;
  }

  /**
   * 返回现金流版本。
   *
   * @return 现金流版本
   */
  public int cashflowVersion() {
    return cashflowVersion;
  }

  /**
   * 返回价格记录身份。
   *
   * @return 价格记录身份
   */
  public String terminationPriceRecordId() {
    return terminationPriceRecordId;
  }

  /**
   * 返回价格记录序列身份。
   *
   * @return 价格记录序列身份
   */
  public String recordSeriesId() {
    return recordSeriesId;
  }

  /**
   * 返回价格记录版本。
   *
   * @return 价格记录版本
   */
  public int recordVersion() {
    return recordVersion;
  }

  /**
   * 返回价格记录哈希。
   *
   * @return 价格记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  /**
   * 返回定价截止日。
   *
   * @return 定价截止游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回最终样本采集日。
   *
   * @return 最终样本采集游戏日
   */
  public long collectionEndGameDay() {
    return collectionEndGameDay;
  }

  /**
   * 返回样本窗口哈希。
   *
   * @return 样本窗口哈希
   */
  public String sampleWindowHash() {
    return sampleWindowHash;
  }

  /**
   * 返回历史价格记录代次。
   *
   * @return 历史价格记录代次
   */
  public long recordStateGeneration() {
    return recordStateGeneration;
  }

  /**
   * 返回结算日。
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
   * 返回股票工具身份。
   *
   * @return 股票工具身份
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回已结算数量。
   *
   * @return 已结算数量
   */
  public Quantity settledQuantity() {
    return settledQuantity;
  }

  /**
   * 返回认证的固定价格。
   *
   * @return 认证的固定价格
   */
  public Price referencePrice() {
    return referencePrice;
  }

  /**
   * 返回扣减前总名义金额。
   *
   * @return 扣减前总名义金额
   */
  public Money grossNotional() {
    return grossNotional;
  }

  /**
   * 返回显式终止扣减。
   *
   * @return 显式终止扣减
   */
  public Money explicitHaircut() {
    return explicitHaircut;
  }

  /**
   * 返回总现金流。
   *
   * @return 总现金流
   */
  public Money grossCashflow() {
    return grossCashflow;
  }

  /**
   * 返回移除的账面金额。
   *
   * @return 移除的账面金额
   */
  public Money carryingAmount() {
    return carryingAmount;
  }

  /**
   * 返回终止费用。
   *
   * @return 终止费用
   */
  public Money terminationFee() {
    return terminationFee;
  }

  /**
   * 返回净现金流。
   *
   * @return 净现金流
   */
  public Money netCashflow() {
    return netCashflow;
  }

  /**
   * 返回正的现金增加。
   *
   * @return 正的现金增加，非正净现金流时为零
   */
  public Money cashIncrease() {
    return cashIncrease;
  }

  /**
   * 返回负结算现金流所消耗的自由现金金额。
   *
   * @return 非负的自由现金减少
   */
  public Money cashDecrease() {
    return cashDecrease;
  }

  /**
   * 返回正的债务增加。
   *
   * @return 正的债务增加，非负净现金流时为零
   */
  public Money debtIncrease() {
    return debtIncrease;
  }

  /**
   * 返回已实现的盈亏。
   *
   * @return 已实现的盈亏
   */
  public Money realizedPnl() {
    return realizedPnl;
  }

  /**
   * 返回先前已提交的批次版本。
   *
   * @return 先前已提交的批次版本
   */
  public long beforePositionVersion() {
    return beforePositionVersion;
  }

  /**
   * 返回先前已提交的批次载荷哈希。
   *
   * @return 先前已提交的批次载荷哈希
   */
  public String beforePositionHash() {
    return beforePositionHash;
  }

  /**
   * 返回结果已提交的批次版本。
   *
   * @return 结果已提交的批次版本
   */
  public long afterPositionVersion() {
    return afterPositionVersion;
  }

  /**
   * 返回结果已提交的批次载荷哈希。
   *
   * @return 结果已提交的批次载荷哈希
   */
  public String afterPositionHash() {
    return afterPositionHash;
  }

  /**
   * 返回已提交的账本交易身份。
   *
   * @return 已提交的账本交易身份
   */
  public String ledgerTransactionId() {
    return ledgerTransactionId;
  }

  /**
   * 返回精确的已提交账本交易。
   *
   * @return 已提交账本交易的防御性副本
   */
  public LedgerTransaction ledgerTransaction() {
    return ledgerTransaction.copy();
  }

  /**
   * 返回规范记账集哈希。
   *
   * @return 规范记账集哈希
   */
  public String postingsHash() {
    return postingsHash;
  }

  /**
   * 返回规范现金流载荷哈希。
   *
   * @return 规范现金流载荷哈希
   */
  public String cashflowPayloadHash() {
    return cashflowPayloadHash;
  }

  /**
   * 返回已提交的现金流状态。
   *
   * @return 已提交的现金流状态
   */
  public SettlementCashflowStatusV1 status() {
    return status;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof SettlementCashflowV1
            && cashflowPayloadHash.equals(((SettlementCashflowV1) other).cashflowPayloadHash));
  }

  @Override
  public int hashCode() {
    return cashflowPayloadHash.hashCode();
  }
}
