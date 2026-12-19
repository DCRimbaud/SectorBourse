// 记录一次不明确的最终 FillStagedCommit 发布的不可变恢复证据。
// 字段包括 fillId、账本事务 id、保守的账本可见性分类、组件是否可能已可见、以及最终边界处观察到的原始失败原因码。
// 标识经 requireIdentifier 校验（上限 128 字符），必需字段为 null 时抛出 NullPointerException。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/** 针对一次不明确的最终 FillStagedCommit 发布的不可变证据。 */
public final class FillStagedRecoveryEvidenceV1 {
  private final String fillId;
  private final String ledgerTransactionId;
  private final FillStagedCommitVisibilityV1 ledgerVisibility;
  private final boolean componentsVisible;
  private final FillStagedCommitReasonCodeV1 originalReasonCode;

  /**
   * 创建一条完整的恢复证据记录。
   *
   * @param fillId fill 标识
   * @param ledgerTransactionId 账本事务标识
   * @param ledgerVisibility 保守的账本可见性分类
   * @param componentsVisible 一个或多个 fill 组件是否可能已经可见
   * @param originalReasonCode 在最终边界处观察到的失败
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识格式不正确
   */
  public FillStagedRecoveryEvidenceV1(
      String fillId,
      String ledgerTransactionId,
      FillStagedCommitVisibilityV1 ledgerVisibility,
      boolean componentsVisible,
      FillStagedCommitReasonCodeV1 originalReasonCode) {
    this.fillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    this.ledgerTransactionId =
        FillContractText.requireIdentifier(ledgerTransactionId, "ledgerTransactionId", 128);
    this.ledgerVisibility = Objects.requireNonNull(ledgerVisibility, "ledgerVisibility");
    this.componentsVisible = componentsVisible;
    this.originalReasonCode = Objects.requireNonNull(originalReasonCode, "originalReasonCode");
  }

  /**
   * 返回 fill 标识。
   *
   * @return fill 标识
   */
  public String fillId() {
    return fillId;
  }

  /**
   * 返回账本事务标识。
   *
   * @return 账本事务标识
   */
  public String ledgerTransactionId() {
    return ledgerTransactionId;
  }

  /**
   * 返回保守的账本可见性分类。
   *
   * @return 已知可见、已知不存在或未知的账本可见性
   */
  public FillStagedCommitVisibilityV1 ledgerVisibility() {
    return ledgerVisibility;
  }

  /**
   * 返回一个或多个 fill 组件是否可能已经可见。
   *
   * @return 当组件可见性可能时为 {@code true}
   */
  public boolean componentsVisible() {
    return componentsVisible;
  }

  /**
   * 返回在需要恢复的结果之前观察到的原因。
   *
   * @return 原始失败原因
   */
  public FillStagedCommitReasonCodeV1 originalReasonCode() {
    return originalReasonCode;
  }

  /**
   * 比较每一个证据字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillStagedRecoveryEvidenceV1)) {
      return false;
    }
    FillStagedRecoveryEvidenceV1 that = (FillStagedRecoveryEvidenceV1) other;
    return ledgerVisibility == that.ledgerVisibility
        && componentsVisible == that.componentsVisible
        && fillId.equals(that.fillId)
        && ledgerTransactionId.equals(that.ledgerTransactionId)
        && originalReasonCode == that.originalReasonCode;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希值
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        fillId, ledgerTransactionId, ledgerVisibility, componentsVisible, originalReasonCode);
  }
}
