// 钱包恢复快照：组合待恢复意图、观察余额和恢复判定证据。
// 快照必须绑定游戏日、账户、账本状态和哈希；缺少可证明状态时不得自动清零或重试。
package org.sectorbourse.contracts.wallet;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 一次钱包恢复状态读取的不可变结果。 */
public final class WalletRecoverySnapshotV1 {
  /** 恢复证据是否读取成功。 */
  private final boolean available;

  /** 按持久化意图顺序排列的账户封锁恢复状态。 */
  private final List<WalletRecoveryStatusV1> statuses;

  /** 可选的稳定读取失败诊断信息。 */
  private final String diagnosticCode;

  private WalletRecoverySnapshotV1(
      boolean available, List<WalletRecoveryStatusV1> statuses, String diagnosticCode) {
    this.available = available;
    this.statuses = statuses;
    this.diagnosticCode =
        WalletContractText.optionalIdentifier(diagnosticCode, "diagnosticCode", 96);
  }

  /**
   * 创建一个成功的恢复读取结果。
   *
   * @param statuses 账户封锁恢复状态
   * @return 不可变的可用快照
   */
  public static WalletRecoverySnapshotV1 available(List<WalletRecoveryStatusV1> statuses) {
    Objects.requireNonNull(statuses, "statuses");
    List<WalletRecoveryStatusV1> copied = new ArrayList<WalletRecoveryStatusV1>(statuses.size());
    for (WalletRecoveryStatusV1 status : statuses) {
      copied.add(Objects.requireNonNull(status, "status"));
    }
    return new WalletRecoverySnapshotV1(true, Collections.unmodifiableList(copied), null);
  }

  /**
   * 当恢复证据无法读取时，创建一个失败即关闭的快照。
   *
   * @param diagnosticCode 稳定的机器可读读取失败
   * @return 不可变的不可用快照
   */
  public static WalletRecoverySnapshotV1 unavailable(String diagnosticCode) {
    return new WalletRecoverySnapshotV1(
        false,
        Collections.<WalletRecoveryStatusV1>emptyList(),
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"));
  }

  /**
   * 测试恢复证据是否读取成功。
   *
   * @return 当状态对本次读取具有权威性时为 {@code true}
   */
  public boolean available() {
    return available;
  }

  /**
   * 返回账户封锁恢复状态。
   *
   * @return 不可变的状态列表；不可用时为空
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The list is copied and wrapped with Collections.unmodifiableList.")
  public List<WalletRecoveryStatusV1> statuses() {
    return statuses;
  }

  /**
   * 返回可选的读取失败诊断信息。
   *
   * @return 不可用时的稳定诊断信息
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 测试是否可以显示正常的存款和取款控制。
   *
   * @return 仅当证据可读取且没有恢复状态封锁账户时为 {@code true}
   */
  public boolean normalWalletOperationsAllowed() {
    return available && statuses.isEmpty();
  }
}
