// 停止后终止现金结算的不可变已提交许可，是结算预算、费率、执行代次与到期 tick 的唯一权威。
// 构造时校验标识长度、SHA-256 哈希格式、版本为正、日期与代次非负、collectionEndGameDay 不早于 gameDay、金额非负。
// quoteHash 在构造时由 SettlementHashV1 重算，任何字段被篡改都会导致哈希不一致。
// 调用方不得从原始预算值自行构造结算命令，必须以本对象为准。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/**
 * 用于停止后终止现金结算的不可变已提交许可。
 *
 * <p>该报价由流动性/执行方持有，是 结算预算、费用预测、执行代次和到期 tick 的唯一权威。调用方不得 从原始预算值构造结算命令。
 */
public final class TerminationLiquidityQuoteV1 {
  /** 当前报价 schema 版本。 */
  public static final int QUOTE_SCHEMA_VERSION = 1;

  private final int quoteSchemaVersion;
  private final String quoteId;
  private final String idempotencyKey;
  private final String planId;
  private final String planHash;
  private final String accountId;
  private final String instrumentId;
  private final String terminationEventId;
  private final String terminationEventHash;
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
  private final String marketEvidenceHash;
  private final Money notionalBudget;
  private final Money remainingDailyNotional;
  private final String feePolicyHash;
  private final int feePolicyVersion;
  private final RatePpm settlementFeeRate;
  private final Money fixedFee;
  private final RateBps explicitTerminationHaircut;
  private final TerminationSettlementModeV1 settlementMode;
  private final int budgetPolicyVersion;
  private final String budgetPolicyHash;
  private final int liquidityPolicyVersion;
  private final String liquidityPolicyHash;
  private final long expiresAtTick;
  private final TerminationLiquidityQuoteStatusV1 status;
  private final String reasonCode;
  private final String quoteHash;

  /**
   * 创建一个不可变的已提交终止流动性报价。
   *
   * @param quoteId 稳定的报价标识
   * @param idempotencyKey 稳定的报价幂等键
   * @param planId 绑定的执行计划标识
   * @param planHash 绑定的执行计划哈希
   * @param accountId 持有账户标识
   * @param instrumentId 股票标的标识
   * @param terminationEventId 绑定的终止事件标识
   * @param terminationEventHash 绑定的终止事件哈希
   * @param terminationPriceRecordId 绑定的已认证价格记录标识
   * @param recordSeriesId 绑定的价格记录序列标识
   * @param recordVersion 绑定的价格记录版本
   * @param recordHash 绑定的价格记录哈希
   * @param gameDay 已认证价格截止日
   * @param collectionEndGameDay 最终样本采集日
   * @param sampleWindowHash 绑定的样本窗口哈希
   * @param recordStateGeneration 历史价格记录代次
   * @param settlementGameDay 当前结算日
   * @param stateGeneration 当前执行代次
   * @param marketEvidenceHash 已提交的市场时钟证据哈希
   * @param notionalBudget 非负的每批次名义本金预算
   * @param remainingDailyNotional 非负的剩余每日名义本金预算
   * @param feePolicyHash 绑定的费用策略哈希
   * @param feePolicyVersion 绑定的费用策略版本
   * @param settlementFeeRate 绑定的比例费率
   * @param fixedFee 绑定的每批次固定费用
   * @param explicitTerminationHaircut 绑定的显性折减
   * @param settlementMode 绑定的结算模式
   * @param budgetPolicyVersion 正的预算策略版本
   * @param budgetPolicyHash 规范化的预算策略哈希
   * @param liquidityPolicyVersion 正的流动性策略版本
   * @param liquidityPolicyHash 规范化的流动性策略哈希
   * @param expiresAtTick 含端点的执行到期 tick
   * @param status 结构化报价状态
   * @param reasonCode 可见 ASCII 原因或 {@code NONE}
   * @throws NullPointerException 当必需参数为 {@code null} 时
   * @throws IllegalArgumentException 当某个值或哈希无效时
   */
  public TerminationLiquidityQuoteV1(
      String quoteId,
      String idempotencyKey,
      String planId,
      String planHash,
      String accountId,
      String instrumentId,
      String terminationEventId,
      String terminationEventHash,
      String terminationPriceRecordId,
      String recordSeriesId,
      int recordVersion,
      String recordHash,
      long gameDay,
      long collectionEndGameDay,
      String sampleWindowHash,
      long recordStateGeneration,
      long settlementGameDay,
      long stateGeneration,
      String marketEvidenceHash,
      Money notionalBudget,
      Money remainingDailyNotional,
      String feePolicyHash,
      int feePolicyVersion,
      RatePpm settlementFeeRate,
      Money fixedFee,
      RateBps explicitTerminationHaircut,
      TerminationSettlementModeV1 settlementMode,
      int budgetPolicyVersion,
      String budgetPolicyHash,
      int liquidityPolicyVersion,
      String liquidityPolicyHash,
      long expiresAtTick,
      TerminationLiquidityQuoteStatusV1 status,
      String reasonCode) {
    this.quoteSchemaVersion = QUOTE_SCHEMA_VERSION;
    this.quoteId = SettlementText.requireIdentifier(quoteId, "quoteId", 160);
    this.idempotencyKey = SettlementText.requireIdentifier(idempotencyKey, "idempotencyKey", 256);
    this.planId = SettlementText.requireIdentifier(planId, "planId", 160);
    this.planHash = SettlementText.requireSha256(planHash, "planHash");
    this.accountId = SettlementText.requireIdentifier(accountId, "accountId", 64);
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.terminationEventId =
        SettlementText.requireIdentifier(terminationEventId, "terminationEventId", 160);
    this.terminationEventHash =
        SettlementText.requireSha256(terminationEventHash, "terminationEventHash");
    this.terminationPriceRecordId =
        SettlementText.requireIdentifier(terminationPriceRecordId, "terminationPriceRecordId", 160);
    this.recordSeriesId = SettlementText.requireIdentifier(recordSeriesId, "recordSeriesId", 160);
    if (recordVersion <= 0
        || gameDay < 0L
        || collectionEndGameDay < gameDay
        || recordStateGeneration < 0L
        || settlementGameDay < 0L
        || stateGeneration < 0L
        || expiresAtTick < 0L
        || feePolicyVersion <= 0
        || budgetPolicyVersion <= 0
        || liquidityPolicyVersion <= 0) {
      throw new IllegalArgumentException(
          "termination quote versions, days, or boundaries are invalid");
    }
    this.recordVersion = recordVersion;
    this.recordHash = SettlementText.requireSha256(recordHash, "recordHash");
    this.gameDay = gameDay;
    this.collectionEndGameDay = collectionEndGameDay;
    this.sampleWindowHash = SettlementText.requireSha256(sampleWindowHash, "sampleWindowHash");
    this.recordStateGeneration = recordStateGeneration;
    this.settlementGameDay = settlementGameDay;
    this.stateGeneration = stateGeneration;
    this.marketEvidenceHash =
        SettlementText.requireSha256(marketEvidenceHash, "marketEvidenceHash");
    this.notionalBudget = nonNegative(notionalBudget, "notionalBudget");
    this.remainingDailyNotional = nonNegative(remainingDailyNotional, "remainingDailyNotional");
    this.feePolicyHash = SettlementText.requireSha256(feePolicyHash, "feePolicyHash");
    this.feePolicyVersion = feePolicyVersion;
    this.settlementFeeRate = Objects.requireNonNull(settlementFeeRate, "settlementFeeRate");
    this.fixedFee = nonNegative(fixedFee, "fixedFee");
    this.explicitTerminationHaircut =
        Objects.requireNonNull(explicitTerminationHaircut, "explicitTerminationHaircut");
    this.settlementMode = Objects.requireNonNull(settlementMode, "settlementMode");
    this.budgetPolicyVersion = budgetPolicyVersion;
    this.budgetPolicyHash = SettlementText.requireSha256(budgetPolicyHash, "budgetPolicyHash");
    this.liquidityPolicyVersion = liquidityPolicyVersion;
    this.liquidityPolicyHash =
        SettlementText.requireSha256(liquidityPolicyHash, "liquidityPolicyHash");
    this.expiresAtTick = expiresAtTick;
    this.status = Objects.requireNonNull(status, "status");
    this.reasonCode = SettlementText.requireIdentifier(reasonCode, "reasonCode", 64);
    this.quoteHash = SettlementHashV1.recomputeLiquidityQuoteHash(this);
  }

  /**
   * 返回报价 schema 版本。
   *
   * @return 报价 schema 版本
   */
  public int quoteSchemaVersion() {
    return quoteSchemaVersion;
  }

  /**
   * 返回稳定的报价标识。
   *
   * @return 稳定的报价标识
   */
  public String quoteId() {
    return quoteId;
  }

  /**
   * 返回稳定的报价幂等键。
   *
   * @return 稳定的报价幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回绑定的计划标识。
   *
   * @return 绑定的计划标识
   */
  public String planId() {
    return planId;
  }

  /**
   * 返回绑定的计划哈希。
   *
   * @return 绑定的计划哈希
   */
  public String planHash() {
    return planHash;
  }

  /**
   * 返回持有账户标识。
   *
   * @return 持有账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回股票标的标识。
   *
   * @return 股票标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回绑定的终止事件标识。
   *
   * @return 终止事件标识
   */
  public String terminationEventId() {
    return terminationEventId;
  }

  /**
   * 返回绑定的终止事件哈希。
   *
   * @return 终止事件哈希
   */
  public String terminationEventHash() {
    return terminationEventHash;
  }

  /**
   * 返回绑定的价格记录标识。
   *
   * @return 终止价格记录标识
   */
  public String terminationPriceRecordId() {
    return terminationPriceRecordId;
  }

  /**
   * 返回绑定的价格记录序列标识。
   *
   * @return 价格记录序列标识
   */
  public String recordSeriesId() {
    return recordSeriesId;
  }

  /**
   * 返回绑定的价格记录版本。
   *
   * @return 价格记录版本
   */
  public int recordVersion() {
    return recordVersion;
  }

  /**
   * 返回绑定的价格记录哈希。
   *
   * @return 价格记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  /**
   * 返回价格截止日。
   *
   * @return 价格截止游戏日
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
   * 返回绑定的样本窗口哈希。
   *
   * @return 样本窗口哈希
   */
  public String sampleWindowHash() {
    return sampleWindowHash;
  }

  /**
   * 返回历史价格记录代次。
   *
   * @return 价格记录状态代次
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
   * 返回当前执行代次。
   *
   * @return 执行状态代次
   */
  public long stateGeneration() {
    return stateGeneration;
  }

  /**
   * 返回已提交的市场时钟证据哈希。
   *
   * @return 市场证据哈希
   */
  public String marketEvidenceHash() {
    return marketEvidenceHash;
  }

  /**
   * 返回每批次名义本金预算。
   *
   * @return 每批次名义本金预算
   */
  public Money notionalBudget() {
    return notionalBudget;
  }

  /**
   * 返回剩余每日名义本金预算。
   *
   * @return 剩余每日名义本金预算
   */
  public Money remainingDailyNotional() {
    return remainingDailyNotional;
  }

  /**
   * 返回费用策略哈希。
   *
   * @return 费用策略哈希
   */
  public String feePolicyHash() {
    return feePolicyHash;
  }

  /**
   * 返回费用策略版本。
   *
   * @return 费用策略版本
   */
  public int feePolicyVersion() {
    return feePolicyVersion;
  }

  /**
   * 返回比例费率。
   *
   * @return 比例结算费率
   */
  public RatePpm settlementFeeRate() {
    return settlementFeeRate;
  }

  /**
   * 返回每批次固定费用。
   *
   * @return 每批次固定费用
   */
  public Money fixedFee() {
    return fixedFee;
  }

  /**
   * 返回显性终止折减。
   *
   * @return 显性终止折减
   */
  public RateBps explicitTerminationHaircut() {
    return explicitTerminationHaircut;
  }

  /**
   * 返回结算模式。
   *
   * @return 结算模式
   */
  public TerminationSettlementModeV1 settlementMode() {
    return settlementMode;
  }

  /**
   * 返回预算策略版本。
   *
   * @return 预算策略版本
   */
  public int budgetPolicyVersion() {
    return budgetPolicyVersion;
  }

  /**
   * 返回预算策略哈希。
   *
   * @return 预算策略哈希
   */
  public String budgetPolicyHash() {
    return budgetPolicyHash;
  }

  /**
   * 返回流动性策略版本。
   *
   * @return 流动性策略版本
   */
  public int liquidityPolicyVersion() {
    return liquidityPolicyVersion;
  }

  /**
   * 返回流动性策略哈希。
   *
   * @return 流动性策略哈希
   */
  public String liquidityPolicyHash() {
    return liquidityPolicyHash;
  }

  /**
   * 返回含端点的执行到期 tick。
   *
   * @return 含端点的执行到期 tick
   */
  public long expiresAtTick() {
    return expiresAtTick;
  }

  /**
   * 返回结构化报价状态。
   *
   * @return 结构化报价状态
   */
  public TerminationLiquidityQuoteStatusV1 status() {
    return status;
  }

  /**
   * 返回稳定的原因码。
   *
   * @return 稳定的原因码
   */
  public String reasonCode() {
    return reasonCode;
  }

  /**
   * 返回规范化的报价哈希。
   *
   * @return 规范化的报价哈希
   */
  public String quoteHash() {
    return quoteHash;
  }

  /**
   * 返回该报价能否在给定 tick 授权执行。
   *
   * @param tick 当前已提交的市场 tick
   * @return 当报价已认证且未过期时为 {@code true}
   */
  public boolean usableAt(long tick) {
    return status == TerminationLiquidityQuoteStatusV1.CERTIFIED && tick <= expiresAtTick;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationLiquidityQuoteV1
            && quoteHash.equals(((TerminationLiquidityQuoteV1) other).quoteHash));
  }

  @Override
  public int hashCode() {
    return quoteHash.hashCode();
  }

  private static Money nonNegative(Money value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isNegative()) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
