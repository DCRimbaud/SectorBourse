// 不可变的已提交NPC公司终止事件，携带幂等键、终止类型、比赛日与终止费。
// 校验各标识长度、哈希为小写SHA-256、比赛日非负且终止费非负。
// equals/hashCode仅基于规范事件哈希eventHash。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/** 不可变的已提交 NPC 公司终止事件。 */
public final class CompanyTerminationEventV1 {
  private final String eventId;
  private final String idempotencyKey;
  private final String companyId;
  private final String instrumentId;
  private final TerminationKindV1 kind;
  private final long gameDay;
  private final String companyStateHash;
  private final String sourceEvidenceHash;
  private final String feePolicyHash;
  private final Money terminationFee;
  private final String eventHash;

  /**
   * 根据已提交的生命周期证据创建一个不可变的终止事件。
   *
   * @param eventId 稳定的事件标识
   * @param idempotencyKey 稳定的事件幂等键
   * @param companyId 受影响的 NPC 公司
   * @param instrumentId 受影响的股票工具
   * @param kind 终止类型
   * @param gameDay 终止游戏日
   * @param companyStateHash 已提交的生命周期状态哈希
   * @param sourceEvidenceHash 已提交的源证据哈希
   * @param feePolicyHash 已提交的费用策略哈希
   * @param terminationFee 非负终止费
   * @param eventHash 存储的规范事件哈希
   * @throws IllegalArgumentException 如果标识、哈希、日期或费用无效
   */
  public CompanyTerminationEventV1(
      String eventId,
      String idempotencyKey,
      String companyId,
      String instrumentId,
      TerminationKindV1 kind,
      long gameDay,
      String companyStateHash,
      String sourceEvidenceHash,
      String feePolicyHash,
      Money terminationFee,
      String eventHash) {
    this.eventId = SettlementText.requireIdentifier(eventId, "eventId", 160);
    this.idempotencyKey = SettlementText.requireIdentifier(idempotencyKey, "idempotencyKey", 160);
    this.companyId = SettlementText.requireIdentifier(companyId, "companyId", 128);
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.kind = Objects.requireNonNull(kind, "kind");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("termination gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.companyStateHash = SettlementText.requireSha256(companyStateHash, "companyStateHash");
    this.sourceEvidenceHash =
        SettlementText.requireSha256(sourceEvidenceHash, "sourceEvidenceHash");
    this.feePolicyHash = SettlementText.requireSha256(feePolicyHash, "feePolicyHash");
    this.terminationFee = Objects.requireNonNull(terminationFee, "terminationFee");
    if (terminationFee.isNegative()) {
      throw new IllegalArgumentException("termination fee must be non-negative");
    }
    this.eventHash = SettlementText.requireSha256(eventHash, "eventHash");
  }

  /**
   * 返回稳定的事件标识。
   *
   * @return 稳定的事件标识
   */
  public String eventId() {
    return eventId;
  }

  /**
   * 返回稳定的事件幂等键。
   *
   * @return 稳定的事件幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回受影响的公司标识。
   *
   * @return 受影响的公司标识
   */
  public String companyId() {
    return companyId;
  }

  /**
   * 返回受影响的工具标识。
   *
   * @return 受影响的工具标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回终止类型。
   *
   * @return 终止类型
   */
  public TerminationKindV1 kind() {
    return kind;
  }

  /**
   * 返回终止游戏日。
   *
   * @return 终止游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回已提交的生命周期状态哈希。
   *
   * @return 已提交的生命周期状态哈希
   */
  public String companyStateHash() {
    return companyStateHash;
  }

  /**
   * 返回已提交的源证据哈希。
   *
   * @return 已提交的源证据哈希
   */
  public String sourceEvidenceHash() {
    return sourceEvidenceHash;
  }

  /**
   * 返回已提交的费用策略哈希。
   *
   * @return 已提交的费用策略哈希
   */
  public String feePolicyHash() {
    return feePolicyHash;
  }

  /**
   * 返回已提交的终止费。
   *
   * @return 已提交的终止费
   */
  public Money terminationFee() {
    return terminationFee;
  }

  /**
   * 返回存储的规范事件哈希。
   *
   * @return 存储的规范事件哈希
   */
  public String eventHash() {
    return eventHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof CompanyTerminationEventV1
            && eventHash.equals(((CompanyTerminationEventV1) other).eventHash));
  }

  @Override
  public int hashCode() {
    return eventHash.hashCode();
  }
}
