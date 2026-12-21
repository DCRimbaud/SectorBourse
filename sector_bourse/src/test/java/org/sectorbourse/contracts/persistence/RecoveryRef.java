// 指向恢复证据的条件性根引用，键固定为 StateStore.RECOVERY_KEY，schema 版本必须为 1。
// 构造时校验键的规范性与哈希格式（sha256: 加 64 位小写十六进制），版本非 1 或键不匹配即抛出 IllegalArgumentException。
// 引用存在即要求 schema 版本与精确源 String 的 UTF-8 哈希与持久化恢复值完全匹配。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/**
 * 指向精确恢复证据的条件性根引用。
 *
 * <p>键固定为 {@value StateStore#RECOVERY_KEY}。只要此引用存在，schema 版本和精确源 String UTF-8 哈希必须与持久化的恢复值匹配。
 */
public final class RecoveryRef {
  /** 固定的规范恢复键。 */
  private final String key;

  /** 恢复文档 schema 版本。 */
  private final int recoverySchemaVersion;

  /** 精确恢复 String UTF-8 哈希。 */
  private final String sha256Utf8;

  /**
   * 创建一个经过校验的恢复引用。
   *
   * @param key 固定的规范恢复键
   * @param recoverySchemaVersion 正的 schema 版本
   * @param sha256Utf8 精确恢复 String 哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果键、版本或哈希无效
   */
  public RecoveryRef(String key, int recoverySchemaVersion, String sha256Utf8) {
    this.key = Objects.requireNonNull(key, "key");
    if (!StateStore.RECOVERY_KEY.equals(key)) {
      throw new IllegalArgumentException("recovery key must be canonical");
    }
    if (recoverySchemaVersion != 1) {
      throw new IllegalArgumentException("Stage 1B recovery schema version must be one");
    }
    this.recoverySchemaVersion = recoverySchemaVersion;
    this.sha256Utf8 = PersistenceContractText.requireSha256(sha256Utf8, "sha256Utf8");
  }

  /**
   * 使用唯一的规范恢复键创建引用。
   *
   * @param recoverySchemaVersion 正的 schema 版本
   * @param sha256Utf8 精确恢复 String 哈希
   * @return 不可变的恢复引用
   * @throws IllegalArgumentException 如果版本或哈希无效
   */
  public static RecoveryRef create(int recoverySchemaVersion, String sha256Utf8) {
    return new RecoveryRef(StateStore.RECOVERY_KEY, recoverySchemaVersion, sha256Utf8);
  }

  /**
   * 返回固定的规范键。
   *
   * @return 恢复键
   */
  public String key() {
    return key;
  }

  /**
   * 返回恢复 schema 版本。
   *
   * @return 正的 schema 版本
   */
  public int recoverySchemaVersion() {
    return recoverySchemaVersion;
  }

  /**
   * 返回精确恢复 String 哈希。
   *
   * @return 带前缀的 SHA-256 值
   */
  public String sha256Utf8() {
    return sha256Utf8;
  }

  /**
   * 比较所有引用字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RecoveryRef)) {
      return false;
    }
    RecoveryRef that = (RecoveryRef) other;
    return recoverySchemaVersion == that.recoverySchemaVersion
        && key.equals(that.key)
        && sha256Utf8.equals(that.sha256Utf8);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(key, recoverySchemaVersion, sha256Utf8);
  }
}
