// 不可变的 NPC 存量多头纯现金结算现金流，模式版本 1，仅覆盖正 NPC 多头，禁止空头、保证金、基金与衍生品路径。
// 构造时闭合校验：计划/价格记录/报价三方身份与哈希一致、批次身份哈希重算匹配、名义金额等于数量乘认证价、显式扣减与现金瀑布守恒。
// 仓位版本必须恰好前进一次（after = before + 1），账本交易须为已提交的终止结算类型且携带匹配的批次身份哈希与现金流版本。
// 派生字段：净现金流 = 毛现金流减终止费，已实现盈亏 = 毛现金流减账面金额；任何不闭合即抛出非法参数异常。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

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
    this.cashflowId = SettlementText.requireIdentifier(cashflowId, "cashflowId", 160);
    this.idempotencyKey = SettlementText.requireIdentifier(idempotencyKey, "idempotencyKey", 256);
    this.terminationBatchIdentityHash =
        SettlementText.requireSha256(terminationBatchIdentityHash, "terminationBatchIdentityHash");
    TerminationExecutionPlanRefV1 checkedPlan = Objects.requireNonNull(plan, "plan");
    TerminationPriceRecordV1 checkedRecord = Objects.requireNonNull(record, "record");
    TerminationLiquidityQuoteV1 checkedQuote = Objects.requireNonNull(quote, "quote");
    if (checkedRecord.status() != TerminationPriceStatusV1.CERTIFIED
        || checkedRecord.terminationEventId() == null
        || !checkedPlan.terminationPriceRecordId().equals(checkedRecord.recordId())
        || !checkedPlan.recordHash().equals(checkedRecord.recordHash())
        || !checkedPlan.terminationEventId().equals(checkedRecord.terminationEventId())
        || !checkedPlan.instrumentId().equals(checkedRecord.instrumentId())
        || checkedPlan.gameDay() != checkedRecord.gameDay()
        || !checkedQuote.planId().equals(checkedPlan.planId())
        || !checkedQuote.planHash().equals(checkedPlan.planHash())
        || !checkedQuote.accountId().equals(accountId)
        || !checkedQuote.instrumentId().equals(checkedPlan.instrumentId())
        || !checkedQuote.terminationEventId().equals(checkedRecord.terminationEventId())
        || !checkedQuote.terminationPriceRecordId().equals(checkedRecord.recordId())
        || !checkedQuote.recordSeriesId().equals(checkedRecord.recordSeriesId())
        || checkedQuote.recordVersion() != checkedRecord.recordVersion()
        || !checkedQuote.recordHash().equals(checkedRecord.recordHash())
        || checkedQuote.gameDay() != checkedRecord.gameDay()
        || checkedQuote.collectionEndGameDay() != checkedRecord.collectionEndGameDay()
        || !checkedQuote.sampleWindowHash().equals(checkedRecord.sampleWindowHash())
        || checkedQuote.recordStateGeneration() != checkedRecord.stateGeneration()
        || checkedQuote.settlementGameDay() != settlementGameDay
        || checkedQuote.stateGeneration() != stateGeneration
        || checkedQuote.status() != TerminationLiquidityQuoteStatusV1.CERTIFIED
        || checkedPlan.status() != TerminationExecutionPlanStatusV1.ISSUED) {
      throw new IllegalArgumentException("cashflow plan, price record, and quote do not close");
    }
    String expectedBatchIdentity =
        SettlementHashV1.terminationBatchIdentityHash(
            checkedPlan,
            checkedRecord,
            accountId,
            batchSequence,
            checkedQuote.marketEvidenceHash(),
            stateGeneration);
    if (!expectedBatchIdentity.equals(terminationBatchIdentityHash)) {
      throw new IllegalArgumentException("cashflow termination-batch identity hash mismatch");
    }
    this.planId = checkedPlan.planId();
    this.planHash = checkedPlan.planHash();
    this.quoteId = checkedQuote.quoteId();
    this.quoteHash = checkedQuote.quoteHash();
    this.accountId = SettlementText.requireIdentifier(accountId, "accountId", 64);
    if (batchSequence <= 0 || cashflowVersion <= 0 || settlementGameDay < 0L) {
      throw new IllegalArgumentException("cashflow batch, version, or settlement day is invalid");
    }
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
    if (stateGeneration < 0L) {
      throw new IllegalArgumentException("stateGeneration must be non-negative");
    }
    this.settlementGameDay = settlementGameDay;
    this.stateGeneration = stateGeneration;
    this.instrumentId = checkedPlan.instrumentId();
    this.settledQuantity = Objects.requireNonNull(settledQuantity, "settledQuantity");
    if (settledQuantity.units() <= 0L) {
      throw new IllegalArgumentException("settledQuantity must be positive");
    }
    this.referencePrice = Objects.requireNonNull(referencePrice, "referencePrice");
    if (!checkedRecord.certifiedMedian().isPresent()
        || !checkedRecord.certifiedMedian().get().equals(referencePrice)) {
      throw new IllegalArgumentException("cashflow price is not the certified reference");
    }
    this.grossNotional = positive(Objects.requireNonNull(grossNotional, "grossNotional"));
    long expectedNotional = Math.multiplyExact(settledQuantity.units(), referencePrice.raw());
    if (expectedNotional != grossNotional.minorUnits()) {
      throw new IllegalArgumentException("cashflow notional does not equal quantity times price");
    }
    this.explicitHaircut = nonNegative(Objects.requireNonNull(explicitHaircut, "explicitHaircut"));
    this.grossCashflow = positive(Objects.requireNonNull(grossCashflow, "grossCashflow"));
    if (!grossNotional.minus(explicitHaircut).equals(grossCashflow)) {
      throw new IllegalArgumentException("cashflow gross does not apply the explicit haircut");
    }
    this.carryingAmount = nonNegative(Objects.requireNonNull(carryingAmount, "carryingAmount"));
    this.terminationFee = nonNegative(Objects.requireNonNull(terminationFee, "terminationFee"));
    this.netCashflow = grossCashflow.minus(terminationFee);
    this.cashIncrease = netCashflow.isPositive() ? netCashflow : Money.zero();
    this.cashDecrease = nonNegative(Objects.requireNonNull(cashDecrease, "cashDecrease"));
    this.debtIncrease = nonNegative(Objects.requireNonNull(debtIncrease, "debtIncrease"));
    Money obligation = netCashflow.isNegative() ? netCashflow.negated() : Money.zero();
    if (!cashDecrease.plus(debtIncrease).equals(obligation)
        || (cashIncrease.isPositive() && (!cashDecrease.isZero() || !debtIncrease.isZero()))) {
      throw new IllegalArgumentException("cashflow cash waterfall does not conserve");
    }
    this.realizedPnl = grossCashflow.minus(carryingAmount);
    if (beforePositionVersion < 0L
        || afterPositionVersion != Math.addExact(beforePositionVersion, 1L)) {
      throw new IllegalArgumentException("cashflow position versions do not advance exactly once");
    }
    this.beforePositionVersion = beforePositionVersion;
    this.beforePositionHash =
        SettlementText.requireSha256(beforePositionHash, "beforePositionHash");
    this.afterPositionVersion = afterPositionVersion;
    this.afterPositionHash = SettlementText.requireSha256(afterPositionHash, "afterPositionHash");
    LedgerTransaction checkedLedger =
        Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
    if (!checkedLedger.accountId().equals(accountId)
        || checkedLedger.kind()
            != org.sectorbourse.contracts.ledger.LedgerTransactionKind.TERMINATION_SETTLEMENT
        || checkedLedger.status() != org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED
        || !checkedLedger.terminationBatchIdentityHash().isPresent()
        || !checkedLedger.terminationBatchIdentityHash().get().equals(terminationBatchIdentityHash)
        || !checkedLedger.settlementCashflowVersion().isPresent()
        || checkedLedger.settlementCashflowVersion().getAsInt() != cashflowVersion) {
      throw new IllegalArgumentException("ledger transaction does not repeat the cashflow fence");
    }
    this.ledgerTransactionId = checkedLedger.transactionId();
    this.ledgerTransaction = checkedLedger.copy();
    validatePostings();
    this.postingsHash = SettlementHashV1.recomputePostingsHash(checkedLedger.postings());
    this.status = SettlementCashflowStatusV1.COMMITTED;
    this.cashflowPayloadHash = SettlementHashV1.recomputeCashflowPayloadHash(this);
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

  private static Money positive(Money value) {
    if (!value.isPositive()) {
      throw new IllegalArgumentException("cashflow amount must be positive");
    }
    return value;
  }

  private static Money nonNegative(Money value) {
    if (value.isNegative()) {
      throw new IllegalArgumentException("cashflow amount must be non-negative");
    }
    return value;
  }

  private void validatePostings() {
    boolean feeSeen = false;
    boolean positionSeen = false;
    boolean cashSeen = false;
    boolean debtSeen = false;
    boolean pnlSeen = false;
    for (LedgerPosting posting : ledgerTransaction.postings()) {
      if (!posting.instrumentId().isPresent()
          || !posting.instrumentId().get().equals(instrumentId)
          || !posting.terminationBatchIdentityHash().isPresent()
          || !posting.terminationBatchIdentityHash().get().equals(terminationBatchIdentityHash)
          || !posting.settlementCashflowVersion().isPresent()
          || posting.settlementCashflowVersion().getAsInt() != cashflowVersion) {
        throw new IllegalArgumentException("cashflow posting evidence does not close");
      }
      switch (posting.accountCode()) {
        case FEE_EXPENSE:
          if (feeSeen
              || !posting.debit().equals(terminationFee)
              || !posting.credit().isZero()
              || posting.quantity().isPresent()) {
            throw new IllegalArgumentException("cashflow fee posting does not close");
          }
          feeSeen = true;
          break;
        case LONG_POSITION:
          if (positionSeen
              || !posting.debit().isZero()
              || !posting.credit().equals(carryingAmount)
              || !posting.quantity().isPresent()
              || posting.quantity().getAsLong() != settledQuantity.units()) {
            throw new IllegalArgumentException("cashflow position posting does not close");
          }
          positionSeen = true;
          break;
        case CASH_FREE:
          if (cashSeen
              || !posting.debit().equals(cashIncrease)
              || !posting.credit().equals(cashDecrease)
              || posting.quantity().isPresent()) {
            throw new IllegalArgumentException("cashflow cash posting does not close");
          }
          cashSeen = true;
          break;
        case DEBT:
          if (debtSeen
              || !posting.debit().isZero()
              || !posting.credit().equals(debtIncrease)
              || posting.quantity().isPresent()) {
            throw new IllegalArgumentException("cashflow debt posting does not close");
          }
          debtSeen = true;
          break;
        case REALIZED_PNL:
          Money expectedDebit = realizedPnl.isNegative() ? realizedPnl.negated() : Money.zero();
          Money expectedCredit = realizedPnl.isPositive() ? realizedPnl : Money.zero();
          if (pnlSeen
              || !posting.debit().equals(expectedDebit)
              || !posting.credit().equals(expectedCredit)
              || posting.quantity().isPresent()) {
            throw new IllegalArgumentException("cashflow realized-pnl posting does not close");
          }
          pnlSeen = true;
          break;
        default:
          throw new IllegalArgumentException("cashflow contains an unsupported posting");
      }
    }
    if (feeSeen != terminationFee.isPositive()
        || !positionSeen
        || cashSeen != (cashIncrease.isPositive() || cashDecrease.isPositive())
        || debtSeen != debtIncrease.isPositive()
        || pnlSeen != !realizedPnl.isZero()) {
      throw new IllegalArgumentException("cashflow posting set is incomplete");
    }
  }
}
