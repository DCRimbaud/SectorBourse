// 一次完整离线市场 DAG 校验的不可变结果，仅用于描述，不修改候选对象或授权发布。
// 不变式：VALID 结果不得携带任何诊断字段；INVALID 结果必须携带 reasonCode。
// 失败时可附带 failingKind、expectedHash 与 observedHash，用于定位哈希不匹配的对象。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 一次完整离线市场 DAG 校验的不可变结果。
 *
 * <p>有效结果不携带任何诊断信息。无效结果必须携带稳定的原因码，并且 可以标识失败对象的种类以及期望哈希和观测哈希。该结果仅用于描述， 绝不会修改候选对象、修复图或授权发布。
 */
public final class OfflineMarketDagVerificationResultV1 {
  private final OfflineMarketDagStatusV1 status;
  private final Optional<OfflineMarketReasonCodeV1> reasonCode;
  private final Optional<OfflineMarketObjectKindV1> failingKind;
  private final Optional<NonGenesisHashRefV1> expectedHash;
  private final Optional<NonGenesisHashRefV1> observedHash;

  /**
   * 创建不可变的 DAG 校验结果。
   *
   * @param status 校验状态
   * @param reasonCode 可选的稳定失败原因
   * @param failingKind 可选的失败对象种类
   * @param expectedHash 可选的期望非创世哈希
   * @param observedHash 可选的观测非创世哈希
   * @throws NullPointerException 如果任一参数或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果有效结果携带诊断信息，或无效结果 省略了其原因码
   */
  public OfflineMarketDagVerificationResultV1(
      OfflineMarketDagStatusV1 status,
      Optional<OfflineMarketReasonCodeV1> reasonCode,
      Optional<OfflineMarketObjectKindV1> failingKind,
      Optional<NonGenesisHashRefV1> expectedHash,
      Optional<NonGenesisHashRefV1> observedHash) {
    this.status = Objects.requireNonNull(status, "status");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    this.failingKind = Objects.requireNonNull(failingKind, "failingKind");
    this.expectedHash = Objects.requireNonNull(expectedHash, "expectedHash");
    this.observedHash = Objects.requireNonNull(observedHash, "observedHash");
    requirePresentOptionalValue(reasonCode, "reasonCode");
    requirePresentOptionalValue(failingKind, "failingKind");
    requirePresentOptionalValue(expectedHash, "expectedHash");
    requirePresentOptionalValue(observedHash, "observedHash");
    if (status == OfflineMarketDagStatusV1.VALID
        && (reasonCode.isPresent()
            || failingKind.isPresent()
            || expectedHash.isPresent()
            || observedHash.isPresent())) {
      throw new IllegalArgumentException("valid DAG result must not carry diagnostics");
    }
    if (status == OfflineMarketDagStatusV1.INVALID && !reasonCode.isPresent()) {
      throw new IllegalArgumentException("invalid DAG result requires a reasonCode");
    }
  }

  /**
   * 返回 DAG 校验状态。
   *
   * @return 校验状态
   */
  public OfflineMarketDagStatusV1 status() {
    return status;
  }

  /**
   * 返回可选的稳定失败原因。
   *
   * @return 有效结果为空，否则为失败原因
   */
  public Optional<OfflineMarketReasonCodeV1> reasonCode() {
    return reasonCode;
  }

  /**
   * 返回可选的失败对象种类。
   *
   * @return 与失败关联的可选对象种类
   */
  public Optional<OfflineMarketObjectKindV1> failingKind() {
    return failingKind;
  }

  /**
   * 返回可选的期望哈希。
   *
   * @return 可选的期望非创世哈希
   */
  public Optional<NonGenesisHashRefV1> expectedHash() {
    return expectedHash;
  }

  /**
   * 返回可选的观测哈希。
   *
   * @return 可选的观测非创世哈希
   */
  public Optional<NonGenesisHashRefV1> observedHash() {
    return observedHash;
  }

  private static void requirePresentOptionalValue(Optional<?> value, String label) {
    if (value.isPresent()) {
      Objects.requireNonNull(value.get(), label + " value");
    }
  }
}
