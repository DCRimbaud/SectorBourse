// 不可变类 CompatibilitySeal 封装嵌入规范根信封的兼容性证据（扩展版本、判定、宿主版本及环境/mod顺序/设置哈希）。
// 不变量：extensionVersion 必须为正，标识符须为可见 ASCII，哈希须为带前缀的 SHA-256，否则构造失败。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** 嵌入在规范根信封中的不可变兼容性证据。 */
public final class CompatibilitySeal {
  /** 兼容性扩展 schema 版本。 */
  private final int extensionVersion;

  /** 稳定的兼容性判定代码。 */
  private final String decision;

  /** 观察到的 Starsector 宿主版本。 */
  private final String hostVersion;

  /** 环境证据的哈希。 */
  private final String environmentHash;

  /** 观察到的 mod 顺序的哈希。 */
  private final String modOrderHash;

  /** 与兼容性相关的设置的哈希。 */
  private final String settingsHash;

  /**
   * 创建一个经过校验的兼容性封印。
   *
   * @param extensionVersion 正的扩展版本
   * @param decision 可见 ASCII 判定代码
   * @param hostVersion 可见 ASCII 宿主版本
   * @param environmentHash 带前缀的 SHA-256 环境哈希
   * @param modOrderHash 带前缀的 SHA-256 mod 顺序哈希
   * @param settingsHash 带前缀的 SHA-256 设置哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本或标识符无效
   */
  public CompatibilitySeal(
      int extensionVersion,
      String decision,
      String hostVersion,
      String environmentHash,
      String modOrderHash,
      String settingsHash) {
    if (extensionVersion < 1) {
      throw new IllegalArgumentException("extensionVersion must be positive");
    }
    this.extensionVersion = extensionVersion;
    this.decision = PersistenceContractText.requireIdentifier(decision, "decision");
    this.hostVersion = PersistenceContractText.requireIdentifier(hostVersion, "hostVersion");
    this.environmentHash =
        PersistenceContractText.requireSha256(environmentHash, "environmentHash");
    this.modOrderHash = PersistenceContractText.requireSha256(modOrderHash, "modOrderHash");
    this.settingsHash = PersistenceContractText.requireSha256(settingsHash, "settingsHash");
  }

  /**
   * 返回兼容性扩展版本。
   *
   * @return 正的版本
   */
  public int extensionVersion() {
    return extensionVersion;
  }

  /**
   * 返回兼容性判定。
   *
   * @return 判定代码
   */
  public String decision() {
    return decision;
  }

  /**
   * 返回观察到的宿主版本。
   *
   * @return 宿主版本
   */
  public String hostVersion() {
    return hostVersion;
  }

  /**
   * 返回环境哈希。
   *
   * @return 带前缀的 SHA-256
   */
  public String environmentHash() {
    return environmentHash;
  }

  /**
   * 返回 mod 顺序哈希。
   *
   * @return 带前缀的 SHA-256
   */
  public String modOrderHash() {
    return modOrderHash;
  }

  /**
   * 返回设置哈希。
   *
   * @return 带前缀的 SHA-256
   */
  public String settingsHash() {
    return settingsHash;
  }

  /**
   * 比较所有封印字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompatibilitySeal)) {
      return false;
    }
    CompatibilitySeal that = (CompatibilitySeal) other;
    return extensionVersion == that.extensionVersion
        && decision.equals(that.decision)
        && hostVersion.equals(that.hostVersion)
        && environmentHash.equals(that.environmentHash)
        && modOrderHash.equals(that.modOrderHash)
        && settingsHash.equals(that.settingsHash);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        extensionVersion, decision, hostVersion, environmentHash, modOrderHash, settingsHash);
  }
}
