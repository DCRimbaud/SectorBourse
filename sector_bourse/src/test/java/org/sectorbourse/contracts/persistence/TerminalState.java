// 不可变终态墓碑值对象，仅存于规范根信封内，记录存档停用证据。
// 持有 State（当前仅 DECOMMISSIONED）、可见 ASCII 卸载标识与根提交标识。
// 构造时校验非空与标识格式，equals/hashCode 基于全部三字段；创建后不可变。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** 不可变的终态墓碑，仅存储在规范根信封内。 */
public final class TerminalState {
  /** 允许的终态生命周期状态。 */
  public enum State {
    /** 存档已完成停用。 */
    DECOMMISSIONED
  }

  /** 终态生命周期状态。 */
  private final State state;

  /** 稳定的卸载操作标识。 */
  private final String uninstallId;

  /** 由停用转换记录的根提交证据。 */
  private final RootCommitId rootCommitId;

  /**
   * 创建一个经过校验的终态。
   *
   * @param state 终态生命周期状态
   * @param uninstallId 可见 ASCII 卸载标识
   * @param rootCommitId 由终态转换记录的根提交证据
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果 {@code uninstallId} 无效
   */
  public TerminalState(State state, String uninstallId, RootCommitId rootCommitId) {
    this.state = Objects.requireNonNull(state, "state");
    this.uninstallId = PersistenceContractText.requireIdentifier(uninstallId, "uninstallId");
    this.rootCommitId = Objects.requireNonNull(rootCommitId, "rootCommitId");
  }

  /**
   * 返回终态生命周期状态。
   *
   * @return 终态
   */
  public State state() {
    return state;
  }

  /**
   * 返回稳定的卸载标识。
   *
   * @return 可见 ASCII 卸载 id
   */
  public String uninstallId() {
    return uninstallId;
  }

  /**
   * 返回由终态转换记录的根提交证据。
   *
   * @return 根提交标识
   */
  public RootCommitId rootCommitId() {
    return rootCommitId;
  }

  /**
   * 比较所有终态字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TerminalState)) {
      return false;
    }
    TerminalState that = (TerminalState) other;
    return state == that.state
        && uninstallId.equals(that.uninstallId)
        && rootCommitId.equals(that.rootCommitId);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(state, uninstallId, rootCommitId);
  }
}
