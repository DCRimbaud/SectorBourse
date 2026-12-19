// 不可变的股票终止执行计划签发请求，绑定终止事件、价格记录、费用策略与预算策略。
// 构造时校验：planPolicyVersion 与 budgetPolicyVersion 必须为正，issuedTick 与 stateGeneration
// 必须非负，budgetPolicyHash 须为 SHA-256。
// feePolicy 为不可变值对象，将被完整复制进签发的计划，保证计划条款与请求一致。

package org.sectorbourse.contracts.settlement;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;

/** 不可变的请求，用于签发一个股票终止执行计划。 */
public final class TerminationExecutionPlanRequestV1 {
  private final String terminationEventId;
  private final String priceRecordId;
  private final int planPolicyVersion;
  private final TerminationFeePolicyV1 feePolicy;
  private final String budgetPolicyId;
  private final int budgetPolicyVersion;
  private final String budgetPolicyHash;
  private final long issuedTick;
  private final long stateGeneration;

  /**
   * 创建一个完全标识化的终止计划请求。
   *
   * @param terminationEventId 绑定的终止事件标识
   * @param priceRecordId 绑定的经认证价格记录标识
   * @param planPolicyVersion 正的计划策略版本
   * @param feePolicy 复制进不可变计划的费用条款
   * @param budgetPolicyId 稳定的结算预算策略标识
   * @param budgetPolicyVersion 正的结算预算策略版本
   * @param budgetPolicyHash 规范的结算预算策略哈希
   * @param issuedTick 非负的签发 tick
   * @param stateGeneration 非负的源生成号
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、版本、tick、生成号或哈希无效
   */
  public TerminationExecutionPlanRequestV1(
      String terminationEventId,
      String priceRecordId,
      int planPolicyVersion,
      TerminationFeePolicyV1 feePolicy,
      String budgetPolicyId,
      int budgetPolicyVersion,
      String budgetPolicyHash,
      long issuedTick,
      long stateGeneration) {
    this.terminationEventId =
        SettlementText.requireIdentifier(terminationEventId, "terminationEventId", 160);
    this.priceRecordId = SettlementText.requireIdentifier(priceRecordId, "priceRecordId", 160);
    if (planPolicyVersion <= 0 || budgetPolicyVersion <= 0) {
      throw new IllegalArgumentException("plan and budget policy versions must be positive");
    }
    this.planPolicyVersion = planPolicyVersion;
    this.feePolicy = Objects.requireNonNull(feePolicy, "feePolicy");
    this.budgetPolicyId = SettlementText.requireIdentifier(budgetPolicyId, "budgetPolicyId", 128);
    this.budgetPolicyVersion = budgetPolicyVersion;
    this.budgetPolicyHash = SettlementText.requireSha256(budgetPolicyHash, "budgetPolicyHash");
    if (issuedTick < 0L || stateGeneration < 0L) {
      throw new IllegalArgumentException("plan tick and generation must be non-negative");
    }
    this.issuedTick = issuedTick;
    this.stateGeneration = stateGeneration;
  }

  /**
   * 返回绑定的终止事件标识。
   *
   * @return 绑定的终止事件标识
   */
  public String terminationEventId() {
    return terminationEventId;
  }

  /**
   * 返回绑定的价格记录标识。
   *
   * @return 绑定的价格记录标识
   */
  public String priceRecordId() {
    return priceRecordId;
  }

  /**
   * 返回正的计划策略版本。
   *
   * @return 计划策略版本
   */
  public int planPolicyVersion() {
    return planPolicyVersion;
  }

  /**
   * 返回复制进计划的费用策略。
   *
   * @return 费用策略
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationFeePolicyV1 is an immutable value object.")
  public TerminationFeePolicyV1 feePolicy() {
    return feePolicy;
  }

  /**
   * 返回结算预算策略标识。
   *
   * @return 结算预算策略标识
   */
  public String budgetPolicyId() {
    return budgetPolicyId;
  }

  /**
   * 返回结算预算策略版本。
   *
   * @return 结算预算策略版本
   */
  public int budgetPolicyVersion() {
    return budgetPolicyVersion;
  }

  /**
   * 返回规范的结算预算策略哈希。
   *
   * @return 规范的结算预算策略哈希
   */
  public String budgetPolicyHash() {
    return budgetPolicyHash;
  }

  /**
   * 返回非负的签发 tick。
   *
   * @return 签发 tick
   */
  public long issuedTick() {
    return issuedTick;
  }

  /**
   * 返回非负的源生成号。
   *
   * @return 源状态生成号
   */
  public long stateGeneration() {
    return stateGeneration;
  }
}
