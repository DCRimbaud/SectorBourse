/*
 * 职责：保存一家公司候选的稳定身份、双语名称、势力、商品类别和预留 Ticker。
 * 输入/输出：规范化字符串输出不可变目录条目；displayName 按语言选择中文或英文名称。
 * 边界：目录条目只描述配置，不证明公司已在当前存档成立、上市或拥有市场。
 * 失败语义：空字段、非法 Ticker 或缺失稳定编号直接拒绝构造。
 * 最近修改：2026-12-13。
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

  /** 创建并校验一条公司目录记录。 */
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
    this.companyId = required(companyId, "companyId", 192);
    this.profileId = required(profileId, "profileId", 192);
    this.sourceModId = required(sourceModId, "sourceModId", 128);
    this.factionId = required(factionId, "factionId", 128);
    this.categoryId = required(categoryId, "categoryId", 64);
    this.chineseName = requiredName(chineseName, "chineseName", MAX_CHINESE_NAME_CODE_POINTS);
    this.englishName = requiredName(englishName, "englishName", MAX_ENGLISH_NAME_CODE_POINTS);
    this.ticker = required(ticker, "ticker", 5);
    if (!ticker.matches("[A-Z0-9]{2,5}")) {
      throw new IllegalArgumentException(
          "ticker must contain 2 to 5 uppercase ASCII letters or digits");
    }
    this.catalogSource = required(catalogSource, "catalogSource", 64);
    this.runtimeState = required(runtimeState, "runtimeState", 64);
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

  /** 返回仅覆盖玩家可见名称、不改写稳定公司身份的配置值。 */
  public Optional<String> displayNameOverride() {
    return Optional.ofNullable(displayNameOverride);
  }

  /** 返回带玩家显示名覆盖的副本；空白输入恢复目录默认名。 */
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
    String checked = requiredName(value, "displayNameOverride", MAX_ENGLISH_NAME_CODE_POINTS);
    if (checked.equals(displayNameOverride)) {
      return this;
    }
    return new CompanyCatalogEntryV1(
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
        checked);
  }

  /** 返回当前语言的目录默认名称。 */
  public String displayName(String locale) {
    if (displayNameOverride != null) {
      return displayNameOverride;
    }
    return locale != null && locale.toLowerCase(Locale.ROOT).startsWith("zh")
        ? chineseName
        : englishName;
  }

  private static String required(String value, String field, int maximumLength) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain 1 to " + maximumLength + " characters");
    }
    for (int index = 0; index < checked.length(); index++) {
      if (Character.isISOControl(checked.charAt(index))) {
        throw new IllegalArgumentException(field + " contains a control character");
      }
    }
    return checked;
  }

  private static String requiredName(String value, String field, int maximumCodePoints) {
    String checked = Objects.requireNonNull(value, field).trim();
    int codePoints = checked.codePointCount(0, checked.length());
    if (codePoints < 1 || codePoints > maximumCodePoints) {
      throw new IllegalArgumentException(
          field + " must contain 1 to " + maximumCodePoints + " code points");
    }
    for (int index = 0; index < checked.length(); index++) {
      if (Character.isISOControl(checked.charAt(index))) {
        throw new IllegalArgumentException(field + " contains a control character");
      }
    }
    return checked;
  }
}
