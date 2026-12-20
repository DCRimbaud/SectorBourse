/*
 * 职责：封装 Rust 钱包短事务状态读取结果与诊断。
 * 边界：仅投影 Rust 状态；不读取 journal、启动重试或修改账本和钱包。
 * 失败语义：读取状态不可证明时返回 unavailable，所有正常钱包操作均 fail closed。
 */
package org.sectorbourse.contracts.wallet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 一次钱包恢复状态读取的不可变结果。 */
public final class WalletRecoverySnapshotV1 {
  private final boolean available;
  private final List<WalletRecoveryStatusV1> statuses;
  private final String diagnosticCode;

  private WalletRecoverySnapshotV1(
      boolean available, List<WalletRecoveryStatusV1> statuses, String diagnosticCode) {
    this.available = available;
    this.statuses = statuses;
    this.diagnosticCode = diagnosticCode;
  }

  /** 创建可用的恢复读取结果。 */
  public static WalletRecoverySnapshotV1 available(List<WalletRecoveryStatusV1> statuses) {
    Objects.requireNonNull(statuses, "statuses");
    List<WalletRecoveryStatusV1> copied = new ArrayList<WalletRecoveryStatusV1>(statuses.size());
    for (WalletRecoveryStatusV1 status : statuses) {
      copied.add(Objects.requireNonNull(status, "status"));
    }
    return new WalletRecoverySnapshotV1(true, Collections.unmodifiableList(copied), null);
  }

  /** 创建不可用但稳定可诊断的结果。 */
  public static WalletRecoverySnapshotV1 unavailable(String diagnosticCode) {
    return new WalletRecoverySnapshotV1(
        false,
        Collections.<WalletRecoveryStatusV1>emptyList(),
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"));
  }

  /** 返回状态读取是否可用。 */
  public boolean available() {
    return available;
  }

  /** 返回 Rust 当前唯一阻断状态列表；正常时为空。 */
  public List<WalletRecoveryStatusV1> statuses() {
    return statuses;
  }

  /** 返回可选读取失败诊断码。 */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /** 仅在状态可读且没有 pending/recovery 时允许正常钱包操作。 */
  public boolean normalWalletOperationsAllowed() {
    return available && statuses.isEmpty();
  }
}
