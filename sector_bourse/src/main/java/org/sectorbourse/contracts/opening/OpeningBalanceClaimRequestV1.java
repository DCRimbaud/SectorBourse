// 开盘余额领取请求：冻结来源证据、账户、金额、游戏日和确定性身份。
// 请求哈希覆盖全部持久字段；重放必须复用同一交易与幂等键，不允许重新计算不同载荷。
package org.sectorbourse.contracts.opening;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 针对单次明确期初余额认领的不可变请求。
 *
 * <p>谱系、持久化的期初基础以及账户身份共同定义认领键。金额、 来源证据、策略版本和游戏日定义载荷。运行时钱包意图、 存档尝试身份、墙钟日期、玩家名称和种子身份被有意排除在外。
 */
public final class OpeningBalanceClaimRequestV1 {
  private final String lineageId;
  private final String openingBasisId;
  private final String accountId;
  private final Money amount;
  private final String sourceKind;
  private final String sourceVersion;
  private final String sourceEvidenceHash;
  private final String policyVersion;
  private final long gameDay;
  private final String claimKey;
  private final String payloadHash;
  private final String transactionId;
  private final String idempotencyKey;
  private final String sourceBusinessKey;

  /**
   * 创建一个经过校验的期初余额请求及其确定性身份。
   *
   * @param lineageId 稳定的旧版或活动谱系身份
   * @param openingBasisId 随存档复制的稳定期初基础身份
   * @param accountId 稳定的交易账户身份
   * @param amount 非负的明确期初金额
   * @param sourceKind 稳定的来源分类
   * @param sourceVersion 稳定的来源模式或策略版本
   * @param sourceEvidenceHash 小写 SHA-256 来源证据哈希
   * @param policyVersion 稳定的期初策略版本
   * @param gameDay 支持该证据的非负模拟日
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识符格式错误、金额为负、游戏日为 负数，或来源证据不是小写 SHA-256 值
   */
  public OpeningBalanceClaimRequestV1(
      String lineageId,
      String openingBasisId,
      String accountId,
      Money amount,
      String sourceKind,
      String sourceVersion,
      String sourceEvidenceHash,
      String policyVersion,
      long gameDay) {
    this.lineageId = OpeningBalanceContractText.requireIdentifier(lineageId, "lineageId", 128);
    this.openingBasisId =
        OpeningBalanceContractText.requireIdentifier(openingBasisId, "openingBasisId", 128);
    this.accountId = OpeningBalanceContractText.requireIdentifier(accountId, "accountId", 64);
    this.amount = Objects.requireNonNull(amount, "amount");
    if (amount.isNegative()) {
      throw new IllegalArgumentException("amount must be non-negative");
    }
    this.sourceKind = OpeningBalanceContractText.requireIdentifier(sourceKind, "sourceKind", 128);
    this.sourceVersion =
        OpeningBalanceContractText.requireIdentifier(sourceVersion, "sourceVersion", 64);
    this.sourceEvidenceHash =
        OpeningBalanceContractText.requireSha256(sourceEvidenceHash, "sourceEvidenceHash");
    this.policyVersion =
        OpeningBalanceContractText.requireIdentifier(policyVersion, "policyVersion", 64);
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.claimKey =
        OpeningBalanceCanonicalHash.claimKey(this.lineageId, this.openingBasisId, this.accountId);
    this.payloadHash = OpeningBalanceCanonicalHash.payloadHash(this);
    this.transactionId = "opening-" + claimKey;
    this.idempotencyKey = "opening-balance:" + claimKey;
    this.sourceBusinessKey = "sector_bourse.opening-balance/" + claimKey;
  }

  /**
   * 返回稳定的谱系身份。
   *
   * @return 谱系身份
   */
  public String lineageId() {
    return lineageId;
  }

  /**
   * 返回持久化的期初基础身份。
   *
   * @return 期初基础身份
   */
  public String openingBasisId() {
    return openingBasisId;
  }

  /**
   * 返回稳定的交易账户身份。
   *
   * @return 账户身份
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回明确的期初金额。
   *
   * @return 非负金额
   */
  public Money amount() {
    return amount;
  }

  /**
   * 返回稳定的来源分类。
   *
   * @return 来源类型
   */
  public String sourceKind() {
    return sourceKind;
  }

  /**
   * 返回稳定的来源版本。
   *
   * @return 来源版本
   */
  public String sourceVersion() {
    return sourceVersion;
  }

  /**
   * 返回来源证据哈希。
   *
   * @return 小写 SHA-256 证据哈希
   */
  public String sourceEvidenceHash() {
    return sourceEvidenceHash;
  }

  /**
   * 返回期初策略版本。
   *
   * @return 策略版本
   */
  public String policyVersion() {
    return policyVersion;
  }

  /**
   * 返回支持来源证据的模拟日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回由谱系、期初基础和账户派生的稳定认领键。
   *
   * @return 小写 SHA-256 认领键
   */
  public String claimKey() {
    return claimKey;
  }

  /**
   * 返回规范载荷哈希。
   *
   * @return 小写 SHA-256 载荷哈希
   */
  public String payloadHash() {
    return payloadHash;
  }

  /**
   * 返回确定性账本交易身份。
   *
   * @return 仅由认领键派生的稳定交易身份
   */
  public String transactionId() {
    return transactionId;
  }

  /**
   * 返回确定性账本幂等键。
   *
   * @return 仅由认领键派生的稳定幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回确定性账本来源业务键。
   *
   * @return 仅由认领键派生的稳定来源业务键
   */
  public String sourceBusinessKey() {
    return sourceBusinessKey;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OpeningBalanceClaimRequestV1)) {
      return false;
    }
    OpeningBalanceClaimRequestV1 that = (OpeningBalanceClaimRequestV1) other;
    return gameDay == that.gameDay
        && lineageId.equals(that.lineageId)
        && openingBasisId.equals(that.openingBasisId)
        && accountId.equals(that.accountId)
        && amount.equals(that.amount)
        && sourceKind.equals(that.sourceKind)
        && sourceVersion.equals(that.sourceVersion)
        && sourceEvidenceHash.equals(that.sourceEvidenceHash)
        && policyVersion.equals(that.policyVersion);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        lineageId,
        openingBasisId,
        accountId,
        amount,
        sourceKind,
        sourceVersion,
        sourceEvidenceHash,
        policyVersion,
        gameDay);
  }
}
