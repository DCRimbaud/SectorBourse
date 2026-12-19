// 钱包、日志、义务、账本适配器抛出的受检失败，必须保留底层原因链。
// 失败语义：适配器不得将不确定的外部可见副作用转译为确定性拒绝；
// Saga 服务依据直接观察与持久化意图状态判定恢复是否安全。

package org.sectorbourse.contracts.wallet;

/**
 * 由钱包、日志、义务或账本适配器抛出的受检失败。
 *
 * <p>适配器必须保留其原因，且不得将不确定的外部可见副作用转译为确定的拒绝。saga 服务使用直接观察和持久化意图状态来决定恢复是否安全。
 * 适配器必须保留其原因，且不得将不确定的外部可见副作用转译为确定的拒绝。saga 服务使用直接观察和持久化意图状态来决定恢复是否安全。 状态来决定恢复是否安全。
 */
public final class WalletSagaPortException extends Exception {
  /** 受检适配器失败的稳定序列化标识。 */
  private static final long serialVersionUID = 1L;

  /**
   * 创建一个没有底层原因的适配器失败。
   *
   * @param message 诊断性适配器消息
   */
  public WalletSagaPortException(String message) {
    super(message);
  }

  /**
   * 创建一个带有底层原因的适配器失败。
   *
   * @param message 诊断性适配器消息
   * @param cause 原始适配器或基础设施失败
   */
  public WalletSagaPortException(String message, Throwable cause) {
    super(message, cause);
  }
}
