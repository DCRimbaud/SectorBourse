// 不可变的结构化账本失败，由稳定代码 LedgerErrorCode 加可选技术诊断组成。
// 诊断必须非空白，是英文技术文本，不参与业务哈希，也不是本地化用户消息。
// 提供 of 工厂方法，equals/hashCode 基于代码与诊断两个字段。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import java.util.Optional;

/**
 * 不可变的结构化账本失败。
 *
 * <p>代码是稳定的契约。可选的诊断详情是英文技术文本， 绝不是本地化的面向用户的消息，也不是业务哈希的一部分。
 */
public final class LedgerError {
  /** 稳定的机器可读失败类别。 */
  private final LedgerErrorCode code;

  /** 可选的技术诊断详情。 */
  private final String diagnostic;

  /**
   * 创建一个账本失败。
   *
   * @param code 稳定的失败类别
   * @param diagnostic 可选的非空白技术诊断
   * @throws NullPointerException 如果 {@code code} 为 {@code null}
   * @throws IllegalArgumentException 如果提供的诊断是空白的
   */
  public LedgerError(LedgerErrorCode code, String diagnostic) {
    this.code = Objects.requireNonNull(code, "code");
    if (diagnostic != null && diagnostic.trim().isEmpty()) {
      throw new IllegalArgumentException("diagnostic must not be blank");
    }
    this.diagnostic = diagnostic;
  }

  /**
   * 创建一个不带诊断详情的失败。
   *
   * @param code 稳定的失败类别
   * @return 不可变的失败
   * @throws NullPointerException 如果 {@code code} 为 {@code null}
   */
  public static LedgerError of(LedgerErrorCode code) {
    return new LedgerError(code, null);
  }

  /**
   * 创建一个带技术诊断详情的失败。
   *
   * @param code 稳定的失败类别
   * @param diagnostic 非空白技术诊断
   * @return 不可变的失败
   * @throws NullPointerException 如果 {@code code} 为 {@code null}
   * @throws IllegalArgumentException 如果 {@code diagnostic} 是空白的
   */
  public static LedgerError of(LedgerErrorCode code, String diagnostic) {
    return new LedgerError(code, diagnostic);
  }

  /**
   * 返回稳定的机器可读失败类别。
   *
   * @return 失败代码
   */
  public LedgerErrorCode code() {
    return code;
  }

  /**
   * 返回可选的技术诊断文本。
   *
   * @return 可选的诊断详情
   */
  public Optional<String> diagnostic() {
    return Optional.ofNullable(diagnostic);
  }

  /**
   * 比较稳定代码和可选的技术详情。
   *
   * @param other 候选对象
   * @return 当两个失败字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerError)) {
      return false;
    }
    LedgerError that = (LedgerError) other;
    return code == that.code && Objects.equals(diagnostic, that.diagnostic);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(code, diagnostic);
  }

  /**
   * 返回诊断表示。
   *
   * @return 失败摘要
   */
  @Override
  public String toString() {
    return "LedgerError{code=" + code + ", diagnostic=" + diagnostic + '}';
  }
}
