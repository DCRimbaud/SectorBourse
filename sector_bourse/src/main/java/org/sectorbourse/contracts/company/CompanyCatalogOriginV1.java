/*
 * 职责：保存目录可移植公司身份的最小派生来源，不存显示名、Ticker 或运行时状态。
 * 边界：只参与公司身份、状态哈希与严格持久化，不读取目录文件或游戏对象。
 * 边界：字段规范化与合法性校验由 Rust ABI155/目录投影完成，本类只保存不可变值。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;

/** 目录公司编号的不可变来源身份。 */
public final class CompanyCatalogOriginV1 {
  private final String sourceModId;
  private final String factionId;
  private final String categoryId;
  private final String profileId;

  /** 创建不可变目录来源 DTO；业务校验交由 Rust 消费端完成。 */
  public CompanyCatalogOriginV1(
      String sourceModId, String factionId, String categoryId, String profileId) {
    this(
        Objects.requireNonNull(sourceModId, "sourceModId"),
        Objects.requireNonNull(factionId, "factionId"),
        Objects.requireNonNull(categoryId, "categoryId"),
        Objects.requireNonNull(profileId, "profileId"),
        true);
  }

  private CompanyCatalogOriginV1(
      String sourceModId,
      String factionId,
      String categoryId,
      String profileId,
      boolean authoritative) {
    this.sourceModId = sourceModId;
    this.factionId = factionId;
    this.categoryId = categoryId;
    this.profileId = profileId;
  }

  /** 原样映射 Rust 已校验的目录来源字段。 */
  public static CompanyCatalogOriginV1 fromAuthoritativeFields(
      String sourceModId, String factionId, String categoryId, String profileId) {
    return new CompanyCatalogOriginV1(sourceModId, factionId, categoryId, profileId, true);
  }

  public String sourceModId() {
    return sourceModId;
  }

  public String factionId() {
    return factionId;
  }

  public String categoryId() {
    return categoryId;
  }

  public String profileId() {
    return profileId;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyCatalogOriginV1)) {
      return false;
    }
    CompanyCatalogOriginV1 that = (CompanyCatalogOriginV1) other;
    return sourceModId.equals(that.sourceModId)
        && factionId.equals(that.factionId)
        && categoryId.equals(that.categoryId)
        && profileId.equals(that.profileId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(sourceModId, factionId, categoryId, profileId);
  }
}
