// 一次离线市场根发布尝试的不可变结果，恰好含一个状态、可选原始回执和可选稳定拒绝原因。
// 不变量：REJECTED 时回执为空且原因必须存在；COMMITTED/REPLAYED 时回执必须存在且原因为空。
// 有意不包含观察到的根序列或哈希，需要权威根的调用方必须在发布后从仓库加载。
// 构造时校验可选值非 null 及状态组合，非法组合抛出 IllegalArgumentException。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;

/**
 * 一次离线市场根发布尝试的不可变外层结果。
 *
 * <p>该结果恰好包含一个状态、一个可选的原始回执和一个可选的稳定拒绝原因。它有意不包含观察到的根序列或哈希。需要权威根的调用方必须在发布后从仓库加载。
 * 该结果恰好包含一个状态、一个可选的原始回执和一个可选的稳定拒绝原因。它有意不包含观察到的根序列或哈希。需要权威根的调用方必须在发布后从仓库加载。
 * 该结果恰好包含一个状态、一个可选的原始回执和一个可选的稳定拒绝原因。它有意不包含观察到的根序列或哈希。需要权威根的调用方必须在发布后从仓库加载。
 */
public final class OfflineMarketRootPublishResultV1 {
  private final OfflineMarketRootPublishStatusV1 status;
  private final Optional<OfflineMarketCommandReceiptV1> receipt;
  private final Optional<OfflineMarketReasonCodeV1> reasonCode;

  /**
   * 创建一个经过校验的不可变发布结果。
   *
   * @param status 外层发布状态
   * @param receipt 提交或重放时的原始回执，拒绝时为空
   * @param reasonCode 稳定的拒绝原因，提交或重放时为空
   * @throws NullPointerException 如果参数或存在的可选值为 {@code null}
   * @throws IllegalArgumentException 如果状态、回执和原因的组合无效
   */
  public OfflineMarketRootPublishResultV1(
      OfflineMarketRootPublishStatusV1 status,
      Optional<OfflineMarketCommandReceiptV1> receipt,
      Optional<OfflineMarketReasonCodeV1> reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.receipt = Objects.requireNonNull(receipt, "receipt");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    requirePresentOptionalValue(receipt, "receipt");
    requirePresentOptionalValue(reasonCode, "reasonCode");
    validateCombination();
  }

  /**
   * 返回外层发布状态。
   *
   * @return 发布状态
   */
  public OfflineMarketRootPublishStatusV1 status() {
    return status;
  }

  /**
   * 返回提交或重放的原始回执。
   *
   * @return {@code COMMITTED} 或 {@code REPLAYED} 时存在回执，否则为空
   */
  public Optional<OfflineMarketCommandReceiptV1> receipt() {
    return receipt;
  }

  /**
   * 返回稳定的拒绝原因。
   *
   * @return {@code REJECTED} 时存在原因，否则为空
   */
  public Optional<OfflineMarketReasonCodeV1> reasonCode() {
    return reasonCode;
  }

  private void validateCombination() {
    if (status == OfflineMarketRootPublishStatusV1.REJECTED) {
      if (receipt.isPresent() || !reasonCode.isPresent()) {
        throw new IllegalArgumentException(
            "rejected publication requires an empty receipt and present reasonCode");
      }
      return;
    }
    if (!receipt.isPresent() || reasonCode.isPresent()) {
      throw new IllegalArgumentException(
          "committed or replayed publication requires a receipt and empty reasonCode");
    }
  }

  private static void requirePresentOptionalValue(Optional<?> value, String label) {
    if (value.isPresent()) {
      Objects.requireNonNull(value.get(), label + " value");
    }
  }
}
