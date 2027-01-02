/*
 * 职责：保存 Rust 已校验的公司目录条目不可变 DTO，并提供不依赖界面层的本地中英文回退显示。
 * 边界：目录字段校验、规范化、重复检测和策略约束由 Rust ABI155/目录投影完成。
 */
package org.sectorbourse.contracts.company;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** 不可变的运行时公司目录条目。 */
public final class CompanyCatalogEntryV1 {
  public static final int MAX_CHINESE_NAME_CODE_POINTS = 10;
  public static final int MAX_ENGLISH_NAME_CODE_POINTS = 64;

  private final String companyId;
  private final String profileId;
  private final String sourceModId;
  private final String factionId;
  private final String categoryId;
  private final String chineseName;
  private final String englishName;
  private final String ticker;
  private final String catalogSource;
  private final String runtimeState;
  private final String displayNameOverride;

  /** 创建目录条目 DTO；原始输入在 Rust ABI155 中校验与规范化。 */
  public CompanyCatalogEntryV1(
      String companyId,
      String profileId,
      String sourceModId,
      String factionId,
      String categoryId,
      String chineseName,
      String englishName,
      String ticker,
      String catalogSource,
      String runtimeState) {
    this(
        companyId,
        profileId,
        sourceModId,
        factionId,
        categoryId,
        chineseName,
        englishName,
        ticker,
        catalogSource,
        runtimeState,
        null);
  }

  private CompanyCatalogEntryV1(
      String companyId,
      String profileId,
      String sourceModId,
      String factionId,
      String categoryId,
      String chineseName,
      String englishName,
      String ticker,
      String catalogSource,
      String runtimeState,
      String displayNameOverride) {
    this.companyId = Objects.requireNonNull(companyId, "companyId");
    this.profileId = Objects.requireNonNull(profileId, "profileId");
    this.sourceModId = Objects.requireNonNull(sourceModId, "sourceModId");
    this.factionId = Objects.requireNonNull(factionId, "factionId");
    this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
    this.chineseName = Objects.requireNonNull(chineseName, "chineseName");
    this.englishName = Objects.requireNonNull(englishName, "englishName");
    this.ticker = Objects.requireNonNull(ticker, "ticker");
    this.catalogSource = Objects.requireNonNull(catalogSource, "catalogSource");
    this.runtimeState = Objects.requireNonNull(runtimeState, "runtimeState");
    this.displayNameOverride = displayNameOverride;
  }

  public String companyId() {
    return companyId;
  }

  public String profileId() {
    return profileId;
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

  public String chineseName() {
    return chineseName;
  }

  public String englishName() {
    return englishName;
  }

  public String ticker() {
    return ticker;
  }

  public String catalogSource() {
    return catalogSource;
  }

  public String runtimeState() {
    return runtimeState;
  }

  public Optional<String> displayNameOverride() {
    return Optional.ofNullable(displayNameOverride);
  }

  /** 返回带显示名覆盖的 DTO；规范化由后续 ABI155 目录投影完成。 */
  public CompanyCatalogEntryV1 withDisplayNameOverride(String value) {
    if (value == null || value.trim().isEmpty()) {
      return displayNameOverride == null
          ? this
          : new CompanyCatalogEntryV1(
              companyId,
              profileId,
              sourceModId,
              factionId,
              categoryId,
              chineseName,
              englishName,
              ticker,
              catalogSource,
              runtimeState,
              null);
    }
    return value.equals(displayNameOverride)
        ? this
        : new CompanyCatalogEntryV1(
            companyId,
            profileId,
            sourceModId,
            factionId,
            categoryId,
            chineseName,
            englishName,
            ticker,
            catalogSource,
            runtimeState,
            value);
  }

  /** 返回当前语言的本地回退名称；界面适配层可在此之前叠加公司名语言包与玩家覆盖。 */
  public String displayName(String locale) {
    if (displayNameOverride != null) {
      return displayNameOverride;
    }
    return locale != null && locale.toLowerCase(Locale.ROOT).startsWith("zh")
        ? chineseName
        : englishName;
  }
}
