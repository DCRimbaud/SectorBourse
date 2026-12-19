// 规范根提交标识的不可变值对象，唯一合法形式为 "sha256:" 前缀加 64 位小写十六进制。
// parse() 委托 PersistenceContractText 校验格式，非法输入抛出 IllegalArgumentException。
// hex() 返回去前缀摘要；equals/hashCode/toString 均基于规范值，序列号与代数编号不得替代此标识。

package org.sectorbourse.contracts.persistence;

/**
 * 规范根载荷的带前缀 SHA-256 标识。
 *
 * <p>唯一有效的表示形式是 {@code sha256:} 后跟 64 个小写十六进制数字。 序列号和代数编号绝不能替代此标识。
 */
public final class RootCommitId {
  /** 规范持久化值。 */
  private final String value;

  private RootCommitId(String value) {
    this.value = value;
  }

  /**
   * 解析规范的根提交标识。
   *
   * @param value 带前缀的小写 SHA-256 值
   * @return 不可变标识
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果该值不是规范的
   */
  public static RootCommitId parse(String value) {
    return new RootCommitId(PersistenceContractText.requireSha256(value, "rootCommitId"));
  }

  /**
   * 返回完整的带前缀标识。
   *
   * @return 规范持久化值
   */
  public String value() {
    return value;
  }

  /**
   * 返回不带前缀的十六进制摘要。
   *
   * @return 64 个小写十六进制字符
   */
  public String hex() {
    return value.substring(PersistenceContractText.SHA256_PREFIX.length());
  }

  /**
   * 比较规范标识。
   *
   * @param other 候选对象
   * @return 当两个值相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RootCommitId)) {
      return false;
    }
    RootCommitId that = (RootCommitId) other;
    return value.equals(that.value);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 规范值哈希
   */
  @Override
  public int hashCode() {
    return value.hashCode();
  }

  /**
   * 返回规范的带前缀标识。
   *
   * @return 持久化的根提交 ID
   */
  @Override
  public String toString() {
    return value;
  }
}
