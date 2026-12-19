// 不可变的现金订单提交幂等性证据，由订单所有者保留用于重放校验。
// 保存原始提交命令、结果账户与订单标识；账户必须与命令中的账户一致，
// 否则构造抛出 IllegalArgumentException；标识符经可见 ASCII 与长度上限校验。
// equals/hashCode 基于命令、账户、订单三元组，保证相同提交产生相同证据。

package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;

/** 由现金订单所有者保留的不可变提交幂等性证据。 */
public final class RuntimeOrderSubmissionEvidenceV1 {
  private final OrderSubmissionCommandV1 command;
  private final String accountId;
  private final String orderId;

  /**
   * 创建一条提交证据记录。
   *
   * @param command 被接受的原始客户端命令
   * @param accountId 结果订单账户
   * @param orderId 结果订单标识
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果账户与命令不匹配
   */
  public RuntimeOrderSubmissionEvidenceV1(
      OrderSubmissionCommandV1 command, String accountId, String orderId) {
    this.command = Objects.requireNonNull(command, "command");
    this.accountId = RuntimeSnapshotText.requireIdentifier(accountId, "accountId", 64);
    this.orderId = RuntimeSnapshotText.requireIdentifier(orderId, "orderId", 128);
    if (!accountId.equals(command.accountId())) {
      throw new IllegalArgumentException("submission evidence account does not match command");
    }
  }

  /**
   * 返回确切的原始提交命令。
   *
   * @return 不可变命令
   */
  public OrderSubmissionCommandV1 command() {
    return command;
  }

  /**
   * 返回结果订单账户标识。
   *
   * @return 可见 ASCII 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回结果订单标识。
   *
   * @return 可见 ASCII 订单标识
   */
  public String orderId() {
    return orderId;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeOrderSubmissionEvidenceV1)) {
      return false;
    }
    RuntimeOrderSubmissionEvidenceV1 that = (RuntimeOrderSubmissionEvidenceV1) other;
    return command.equals(that.command)
        && accountId.equals(that.accountId)
        && orderId.equals(that.orderId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(command, accountId, orderId);
  }
}
