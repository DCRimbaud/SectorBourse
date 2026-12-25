// 停止后终止现金结算的只读许可 DTO；字段校验、quoteHash 与可用时点判断由 Rust ABI156 单源负责。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbContractClosureLiquidityQuoteRequestV1T;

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
    SxbContractClosureLiquidityQuoteRequestV1T request =
        new SxbContractClosureLiquidityQuoteRequestV1T();
    request.setQuoteId(Objects.requireNonNull(quoteId, "quoteId"));
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setPlanId(Objects.requireNonNull(planId, "planId"));
    request.setPlanHash(Objects.requireNonNull(planHash, "planHash"));
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    request.setTerminationEventId(Objects.requireNonNull(terminationEventId, "terminationEventId"));
    request.setTerminationEventHash(
        Objects.requireNonNull(terminationEventHash, "terminationEventHash"));
    request.setTerminationPriceRecordId(
        Objects.requireNonNull(terminationPriceRecordId, "terminationPriceRecordId"));
    request.setRecordSeriesId(Objects.requireNonNull(recordSeriesId, "recordSeriesId"));
    request.setRecordVersion(recordVersion);
    request.setRecordHash(Objects.requireNonNull(recordHash, "recordHash"));
    request.setGameDay(gameDay);
    request.setCollectionEndGameDay(collectionEndGameDay);
    request.setSampleWindowHash(Objects.requireNonNull(sampleWindowHash, "sampleWindowHash"));
    request.setRecordStateGeneration(recordStateGeneration);
    request.setSettlementGameDay(settlementGameDay);
    request.setStateGeneration(stateGeneration);
    request.setMarketEvidenceHash(Objects.requireNonNull(marketEvidenceHash, "marketEvidenceHash"));
    request.setNotionalBudgetMinorUnits(
        Objects.requireNonNull(notionalBudget, "notionalBudget").minorUnits());
    request.setRemainingDailyNotionalMinorUnits(
        Objects.requireNonNull(remainingDailyNotional, "remainingDailyNotional").minorUnits());
    request.setFeePolicyHash(Objects.requireNonNull(feePolicyHash, "feePolicyHash"));
    request.setFeePolicyVersion(feePolicyVersion);
    request.setSettlementFeeRatePpm(
        Objects.requireNonNull(settlementFeeRate, "settlementFeeRate").ppm());
    request.setFixedFeeMinorUnits(Objects.requireNonNull(fixedFee, "fixedFee").minorUnits());
    request.setExplicitTerminationHaircutMinorUnits(
        Objects.requireNonNull(explicitTerminationHaircut, "explicitTerminationHaircut")
            .minorUnits());
    request.setSettlementMode(Objects.requireNonNull(settlementMode, "settlementMode").name());
    request.setBudgetPolicyVersion(budgetPolicyVersion);
    request.setBudgetPolicyHash(Objects.requireNonNull(budgetPolicyHash, "budgetPolicyHash"));
    request.setLiquidityPolicyVersion(liquidityPolicyVersion);
    request.setLiquidityPolicyHash(
        Objects.requireNonNull(liquidityPolicyHash, "liquidityPolicyHash"));
    request.setExpiresAtTick(expiresAtTick);
    request.setStatus(Objects.requireNonNull(status, "status").name());
    request.setReasonCode(Objects.requireNonNull(reasonCode, "reasonCode"));
    String projectedHash = SettlementContractProtocolV1.liquidityQuoteHash(request);

    this.quoteId = quoteId;
    this.idempotencyKey = idempotencyKey;
    this.planId = planId;
    this.planHash = planHash;
    this.accountId = accountId;
    this.instrumentId = instrumentId;
    this.terminationEventId = terminationEventId;
    this.terminationEventHash = terminationEventHash;
    this.terminationPriceRecordId = terminationPriceRecordId;
    this.recordSeriesId = recordSeriesId;
    this.recordVersion = recordVersion;
    this.recordHash = recordHash;
    this.gameDay = gameDay;
    this.collectionEndGameDay = collectionEndGameDay;
    this.sampleWindowHash = sampleWindowHash;
    this.recordStateGeneration = recordStateGeneration;
    this.settlementGameDay = settlementGameDay;
    this.stateGeneration = stateGeneration;
    this.marketEvidenceHash = marketEvidenceHash;
    this.notionalBudget = notionalBudget;
    this.remainingDailyNotional = remainingDailyNotional;
    this.feePolicyHash = feePolicyHash;
    this.feePolicyVersion = feePolicyVersion;
    this.settlementFeeRate = settlementFeeRate;
    this.fixedFee = fixedFee;
    this.explicitTerminationHaircut = explicitTerminationHaircut;
    this.settlementMode = settlementMode;
    this.budgetPolicyVersion = budgetPolicyVersion;
    this.budgetPolicyHash = budgetPolicyHash;
    this.liquidityPolicyVersion = liquidityPolicyVersion;
    this.liquidityPolicyHash = liquidityPolicyHash;
    this.expiresAtTick = expiresAtTick;
    this.status = status;
    this.reasonCode = reasonCode;
    this.quoteHash = Objects.requireNonNull(projectedHash, "quoteHash");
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
    return SettlementContractProtocolV1.quoteUsable(status, expiresAtTick, tick);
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
}
