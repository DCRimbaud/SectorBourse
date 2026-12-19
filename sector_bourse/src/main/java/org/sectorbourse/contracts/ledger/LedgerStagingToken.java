// 单个私有暂存账本候选的不透明标识，仅暴露一个内存查找键。
// 值必须为 1 到 128 个可见 ASCII 字符（0x21-0x7e，无空白），否则构造抛出 IllegalArgumentException。
// 不携带事务或可变账本状态，禁止作为持久化命令标识持久化。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;

/**
 * 单个私有暂存账本候选的不透明标识。
 *
 * <p>该令牌仅暴露一个内存查找键。它不携带事务、投影或 可变账本状态，且不得作为持久化命令标识进行持久化。
 */
public final class LedgerStagingToken {
  /** 可见 ASCII 令牌的最大长度。 */
  public static final int MAX_LENGTH = 128;

  /** 规范的可见 ASCII 令牌值。 */
  private final String value;

  /**
   * 创建符合契约的暂存令牌。
   *
   * @param value 不含空白字符的可见 ASCII 标识符
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果值为空、过长或格式错误
   */
  public LedgerStagingToken(String value) {
    Objects.requireNonNull(value, "value");
    if (value.isEmpty() || value.length() > MAX_LENGTH) {
      throw new IllegalArgumentException(
          "staging token must contain 1 to " + MAX_LENGTH + " chars");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(
            "staging token must contain visible ASCII without spaces");
      }
    }
    this.value = value;
  }

  /**
   * 返回不透明查找值。
   *
   * @return 可见 ASCII 暂存令牌
   */
  public String value() {
    return value;
  }

  /**
   * 比较令牌值。
   *
   * @param other 候选对象
   * @return 当两个令牌包含相同值时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerStagingToken)) {
      return false;
    }
    LedgerStagingToken that = (LedgerStagingToken) other;
    return value.equals(that.value);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 令牌值哈希
   */
  @Override
  public int hashCode() {
    return value.hashCode();
  }

  /**
   * 返回不透明令牌值。
   *
   * @return 可见 ASCII 暂存令牌
   */
  @Override
  public String toString() {
    return value;
  }
}
