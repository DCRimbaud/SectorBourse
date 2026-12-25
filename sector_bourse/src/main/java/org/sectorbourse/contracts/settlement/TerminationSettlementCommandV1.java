// 单个 NPC 多头股票纯现金终止结算批次的不可变命令 DTO；围栏校验与 commandHash 由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationId;
import sxb.protocol.SxbContractClosureSettlementCommandRequestV1T;

/** 针对单个 NPC 长股票纯现金终止批次的不可变命令。 */
public final class TerminationSettlementCommandV1 {
  private final String idempotencyKey;
  private final String accountId;
  private final String companyId;
  private final String instrumentId;
  private final String planId;
  private final String quoteId;
  private final String quoteHash;
  private final String expectedCompanyStateHash;
  private final String expectedMarketEvidenceHash;
  private final GenerationId expectedGenerationId;
  private final long settlementGameDay;
  private final long stateGeneration;
  private final String commandHash;

  /**
   * 创建一个完全围栏的结算命令。
   *
   * @param idempotencyKey 稳定的客户端幂等键
   * @param accountId 持有账户身份
   * @param companyId NPC 公司身份
   * @param instrumentId 股票工具身份
   * @param planId 已签发的终止计划身份
   * @param quoteId 已提交的终止流动性报价身份
   * @param quoteHash 已提交的终止流动性报价哈希
   * @param expectedCompanyStateHash 预期的已提交公司状态哈希
   * @param expectedMarketEvidenceHash 预期的已提交市场证据哈希
   * @param expectedGenerationId 预期的保存代
   * @param settlementGameDay 非负的结算游戏日
   * @param stateGeneration 非负的执行代
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果日或代为负数
   */
  public TerminationSettlementCommandV1(
      String idempotencyKey,
      String accountId,
      String companyId,
      String instrumentId,
      String planId,
      String quoteId,
      String quoteHash,
      String expectedCompanyStateHash,
      String expectedMarketEvidenceHash,
      GenerationId expectedGenerationId,
      long settlementGameDay,
      long stateGeneration) {
    SxbContractClosureSettlementCommandRequestV1T request =
        new SxbContractClosureSettlementCommandRequestV1T();
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setCompanyId(Objects.requireNonNull(companyId, "companyId"));
    request.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    request.setPlanId(Objects.requireNonNull(planId, "planId"));
    request.setQuoteId(Objects.requireNonNull(quoteId, "quoteId"));
    request.setQuoteHash(Objects.requireNonNull(quoteHash, "quoteHash"));
    request.setExpectedCompanyStateHash(
        Objects.requireNonNull(expectedCompanyStateHash, "expectedCompanyStateHash"));
    request.setExpectedMarketEvidenceHash(
        Objects.requireNonNull(expectedMarketEvidenceHash, "expectedMarketEvidenceHash"));
    request.setExpectedGenerationId(
        Objects.requireNonNull(expectedGenerationId, "expectedGenerationId").value());
    request.setSettlementGameDay(settlementGameDay);
    request.setStateGeneration(stateGeneration);
    String projectedHash = SettlementContractProtocolV1.settlementCommandHash(request);

    this.idempotencyKey = idempotencyKey;
    this.accountId = accountId;
    this.companyId = companyId;
    this.instrumentId = instrumentId;
    this.planId = planId;
    this.quoteId = quoteId;
    this.quoteHash = quoteHash;
    this.expectedCompanyStateHash = expectedCompanyStateHash;
    this.expectedMarketEvidenceHash = expectedMarketEvidenceHash;
    this.expectedGenerationId = expectedGenerationId;
    this.settlementGameDay = settlementGameDay;
    this.stateGeneration = stateGeneration;
    this.commandHash = Objects.requireNonNull(projectedHash, "commandHash");
  }

  /**
   * 返回稳定的客户端幂等键。
   *
   * @return 稳定的客户端幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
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
   * 返回 NPC 公司身份。
   *
   * @return NPC 公司身份
   */
  public String companyId() {
    return companyId;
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
   * 返回已签发的终止计划身份。
   *
   * @return 已签发的终止计划身份
   */
  public String planId() {
    return planId;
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
   * 返回预期的规范报价哈希。
   *
   * @return 报价哈希
   */
  public String quoteHash() {
    return quoteHash;
  }

  /**
   * 返回预期的已提交公司状态哈希。
   *
   * @return 预期的已提交公司状态哈希
   */
  public String expectedCompanyStateHash() {
    return expectedCompanyStateHash;
  }

  /**
   * 返回预期的已提交市场证据哈希。
   *
   * @return 预期的已提交市场证据哈希
   */
  public String expectedMarketEvidenceHash() {
    return expectedMarketEvidenceHash;
  }

  /**
   * 返回预期的保存代。
   *
   * @return 预期的保存代身份
   */
  public GenerationId expectedGenerationId() {
    return expectedGenerationId;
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
   * 返回执行代。
   *
   * @return 执行状态代
   */
  public long stateGeneration() {
    return stateGeneration;
  }

  /**
   * 返回规范命令哈希。
   *
   * @return 规范命令哈希
   */
  public String commandHash() {
    return commandHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TerminationSettlementCommandV1)) {
      return false;
    }
    TerminationSettlementCommandV1 that = (TerminationSettlementCommandV1) other;
    return settlementGameDay == that.settlementGameDay
        && stateGeneration == that.stateGeneration
        && idempotencyKey.equals(that.idempotencyKey)
        && accountId.equals(that.accountId)
        && companyId.equals(that.companyId)
        && instrumentId.equals(that.instrumentId)
        && planId.equals(that.planId)
        && quoteId.equals(that.quoteId)
        && quoteHash.equals(that.quoteHash)
        && expectedCompanyStateHash.equals(that.expectedCompanyStateHash)
        && expectedMarketEvidenceHash.equals(that.expectedMarketEvidenceHash)
        && expectedGenerationId.equals(that.expectedGenerationId);
  }

  @Override
  public int hashCode() {
    return commandHash.hashCode();
  }
}
