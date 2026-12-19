/*
 * 职责：持有旧 v1-v4 完整 fill portfolio 到 sealed v5 的不可变迁移预览、计数与规范摘要。
 * 边界：只保存已验证目标文本和证据，不写 StateStore、不切换 mapper、不修改旧根或活动运行时。
 * 失败语义：版本、计数守恒、字符长度、哈希或目标文本摘要非法时拒绝构造。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;

/** 完整旧 fill portfolio 向有界 sealed v5 迁移的只读预览。 */
public final class RuntimeFillPortfolioSealedMigrationV1 {
  /** 迁移预览合同版本。 */
  public static final int SCHEMA_VERSION = 1;

  private static final String TARGET_TEXT_HASH_DOMAIN =
      "SECTOR_BOURSE_FILL_PORTFOLIO_SEALED_MIGRATION_TARGET_TEXT_V1";
  private static final String PREVIEW_HASH_DOMAIN =
      "SECTOR_BOURSE_FILL_PORTFOLIO_SEALED_MIGRATION_PREVIEW_V1";

  private final int sourceEncodingVersion;
  private final boolean sourceCompressed;
  private final String sourceStateHash;
  private final String targetStateHash;
  private final int retainedStatesPerLane;
  private final int laneCount;
  private final int sourceStateCount;
  private final int retainedStateCount;
  private final int sourceRecordCount;
  private final int retainedRecordCount;
  private final int archivedRecordCount;
  private final long sourceChars;
  private final long expandedTargetChars;
  private final long encodedTargetChars;
  private final boolean targetCompressed;
  private final String targetMarketText;
  private final String targetMarketTextHash;
  private final String previewHash;

  /**
   * 创建一份经过计数守恒和摘要绑定的迁移预览。
   *
   * @param sourceEncodingVersion 源完整 portfolio 的 canonical encoding version
   * @param sourceCompressed 源 MARKET 是否使用紧凑载荷封装
   * @param sourceStateHash 源完整 portfolio 的规范摘要
   * @param targetStateHash 目标 sealed portfolio 的规范摘要
   * @param retainedStatesPerLane 每 lane 保留的近期完整市场状态数
   * @param laneCount lane 数
   * @param sourceStateCount 源完整市场状态总数
   * @param retainedStateCount 目标保留完整市场状态数
   * @param sourceRecordCount 源已提交 fill 记录总数
   * @param retainedRecordCount 目标近期完整记录数
   * @param archivedRecordCount 目标旧前缀封条数
   * @param sourceChars 源 MARKET 文本字符数
   * @param expandedTargetChars v5 展开文本字符数
   * @param encodedTargetChars 实际选用的 v5 最终文本字符数
   * @param targetCompressed 最终 v5 文本是否使用压缩封装
   * @param targetMarketText 已通过解码闭包校验的 v5 MARKET 文本
   */
  public RuntimeFillPortfolioSealedMigrationV1(
      int sourceEncodingVersion,
      boolean sourceCompressed,
      String sourceStateHash,
      String targetStateHash,
      int retainedStatesPerLane,
      int laneCount,
      int sourceStateCount,
      int retainedStateCount,
      int sourceRecordCount,
      int retainedRecordCount,
      int archivedRecordCount,
      long sourceChars,
      long expandedTargetChars,
      long encodedTargetChars,
      boolean targetCompressed,
      String targetMarketText) {
    if (sourceEncodingVersion < 1 || sourceEncodingVersion > 4) {
      throw new IllegalArgumentException("sourceEncodingVersion must be in [1, 4]");
    }
    if (retainedStatesPerLane < 1) {
      throw new IllegalArgumentException("retainedStatesPerLane must be positive");
    }
    if (laneCount < 1
        || sourceStateCount < retainedStateCount
        || retainedStateCount < laneCount
        || sourceRecordCount < 0
        || retainedRecordCount < 0
        || archivedRecordCount < 0
        || sourceRecordCount != retainedRecordCount + archivedRecordCount) {
      throw new IllegalArgumentException("migration counts are inconsistent");
    }
    if (sourceChars <= 0L
        || expandedTargetChars <= 0L
        || encodedTargetChars <= 0L
        || encodedTargetChars > expandedTargetChars) {
      throw new IllegalArgumentException("migration character counts are inconsistent");
    }
    this.sourceEncodingVersion = sourceEncodingVersion;
    this.sourceCompressed = sourceCompressed;
    this.sourceStateHash = RuntimeSnapshotText.requireSha256(sourceStateHash, "sourceStateHash");
    this.targetStateHash = RuntimeSnapshotText.requireSha256(targetStateHash, "targetStateHash");
    this.retainedStatesPerLane = retainedStatesPerLane;
    this.laneCount = laneCount;
    this.sourceStateCount = sourceStateCount;
    this.retainedStateCount = retainedStateCount;
    this.sourceRecordCount = sourceRecordCount;
    this.retainedRecordCount = retainedRecordCount;
    this.archivedRecordCount = archivedRecordCount;
    this.sourceChars = sourceChars;
    this.expandedTargetChars = expandedTargetChars;
    this.encodedTargetChars = encodedTargetChars;
    this.targetCompressed = targetCompressed;
    if (targetCompressed != (encodedTargetChars < expandedTargetChars)) {
      throw new IllegalArgumentException("targetCompressed disagrees with encoded text size");
    }
    this.targetMarketText = Objects.requireNonNull(targetMarketText, "targetMarketText");
    if (targetMarketText.length() != encodedTargetChars) {
      throw new IllegalArgumentException("targetMarketText length differs from encodedTargetChars");
    }
    this.targetMarketTextHash =
        RuntimeSnapshotDigest.sha256(TARGET_TEXT_HASH_DOMAIN, targetMarketText);
    this.previewHash = computePreviewHash(this);
  }

  /** 返回源完整 portfolio 的 canonical encoding version。 */
  public int sourceEncodingVersion() {
    return sourceEncodingVersion;
  }

  /** 返回源 MARKET 是否使用紧凑载荷封装。 */
  public boolean sourceCompressed() {
    return sourceCompressed;
  }

  /** 返回源完整 portfolio 的规范摘要。 */
  public String sourceStateHash() {
    return sourceStateHash;
  }

  /** 返回目标 sealed portfolio 的规范摘要。 */
  public String targetStateHash() {
    return targetStateHash;
  }

  /** 返回每 lane 保留的近期完整市场状态数。 */
  public int retainedStatesPerLane() {
    return retainedStatesPerLane;
  }

  /** 返回 lane 数。 */
  public int laneCount() {
    return laneCount;
  }

  /** 返回源完整市场状态总数。 */
  public int sourceStateCount() {
    return sourceStateCount;
  }

  /** 返回目标保留完整市场状态数。 */
  public int retainedStateCount() {
    return retainedStateCount;
  }

  /** 返回从完整市场历史移除的状态数。 */
  public int removedStateCount() {
    return sourceStateCount - retainedStateCount;
  }

  /** 返回源已提交 fill 记录总数。 */
  public int sourceRecordCount() {
    return sourceRecordCount;
  }

  /** 返回目标近期完整记录数。 */
  public int retainedRecordCount() {
    return retainedRecordCount;
  }

  /** 返回目标旧前缀封条数。 */
  public int archivedRecordCount() {
    return archivedRecordCount;
  }

  /** 返回源 MARKET 文本字符数。 */
  public long sourceChars() {
    return sourceChars;
  }

  /** 返回目标 v5 展开文本字符数。 */
  public long expandedTargetChars() {
    return expandedTargetChars;
  }

  /** 返回实际选用的目标 v5 文本字符数。 */
  public long encodedTargetChars() {
    return encodedTargetChars;
  }

  /** 返回源字符数减目标最终字符数；负数表示目标更大。 */
  public long charsSaved() {
    return sourceChars - encodedTargetChars;
  }

  /** 返回最终目标文本是否严格小于源文本。 */
  public boolean strictlySmallerThanSource() {
    return encodedTargetChars < sourceChars;
  }

  /** 返回最终目标文本是否使用压缩封装。 */
  public boolean targetCompressed() {
    return targetCompressed;
  }

  /** 返回已校验的 v5 MARKET 目标文本；调用方仍不得在预览阶段写 StateStore。 */
  public String targetMarketText() {
    return targetMarketText;
  }

  /** 返回目标文本的域分离摘要。 */
  public String targetMarketTextHash() {
    return targetMarketTextHash;
  }

  /** 返回绑定全部预览计数、哈希与目标文本摘要的规范摘要。 */
  public String previewHash() {
    return previewHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof RuntimeFillPortfolioSealedMigrationV1
            && previewHash.equals(((RuntimeFillPortfolioSealedMigrationV1) other).previewHash);
  }

  @Override
  public int hashCode() {
    return previewHash.hashCode();
  }

  private static String computePreviewHash(RuntimeFillPortfolioSealedMigrationV1 preview) {
    return RuntimeSnapshotDigest.sha256(
        PREVIEW_HASH_DOMAIN,
        Integer.toString(SCHEMA_VERSION),
        Integer.toString(preview.sourceEncodingVersion),
        Boolean.toString(preview.sourceCompressed),
        preview.sourceStateHash,
        preview.targetStateHash,
        Integer.toString(preview.retainedStatesPerLane),
        Integer.toString(preview.laneCount),
        Integer.toString(preview.sourceStateCount),
        Integer.toString(preview.retainedStateCount),
        Integer.toString(preview.sourceRecordCount),
        Integer.toString(preview.retainedRecordCount),
        Integer.toString(preview.archivedRecordCount),
        Long.toString(preview.sourceChars),
        Long.toString(preview.expandedTargetChars),
        Long.toString(preview.encodedTargetChars),
        Boolean.toString(preview.targetCompressed),
        preview.targetMarketTextHash);
  }
}
