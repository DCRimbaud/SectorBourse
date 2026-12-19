// root 所引用经济样本的不可变封印值对象，封装样本标识、游戏日与带前缀 SHA-256 哈希。
// 构造时经 PersistenceContractText 校验：标识须为可见 ASCII，游戏日非负，哈希须为规范格式。
// equals/hashCode 基于全部三字段，可安全用作持久化证据比对。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** root 所引用经济样本的不可变规范封印。 */
public final class EconomySampleSeal {
  /** 稳定的样本标识。 */
  private final String sampleId;

  /** 样本覆盖的游戏日。 */
  private final long gameDay;

  /** 精确样本证据的哈希。 */
  private final String sha256;

  /**
   * 创建一个经过校验的经济样本封印。
   *
   * @param sampleId 可见 ASCII 样本标识
   * @param gameDay 非负游戏日
   * @param sha256 带前缀的 SHA-256 样本哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、日期或哈希无效
   */
  public EconomySampleSeal(String sampleId, long gameDay, String sha256) {
    this.sampleId = PersistenceContractText.requireIdentifier(sampleId, "sampleId");
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.sha256 = PersistenceContractText.requireSha256(sha256, "sha256");
  }

  /**
   * 返回稳定的样本标识。
   *
   * @return 可见 ASCII 样本 id
   */
  public String sampleId() {
    return sampleId;
  }

  /**
   * 返回覆盖的游戏日。
   *
   * @return 非负游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回样本哈希。
   *
   * @return 带前缀的 SHA-256
   */
  public String sha256() {
    return sha256;
  }

  /**
   * 比较所有样本字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomySampleSeal)) {
      return false;
    }
    EconomySampleSeal that = (EconomySampleSeal) other;
    return gameDay == that.gameDay && sampleId.equals(that.sampleId) && sha256.equals(that.sha256);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(sampleId, gameDay, sha256);
  }
}
