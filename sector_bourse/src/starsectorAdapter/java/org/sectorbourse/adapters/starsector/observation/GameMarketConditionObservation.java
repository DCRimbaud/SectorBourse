/*
 * 职责：冻结市场条件实例的稳定身份、来源模组、相关商品和公开标签。
 * 边界：不保存 MarketConditionAPI、plugin 或本地化 Tooltip 文本，不根据显示名称推断经济方向。
 * 失败语义：缺失实例 token、非法稳定 ID 或控制字符直接拒绝，调用方跳过该条件。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.observation;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;

/** 单个市场条件实例的不可变公开观察。 */
public final class GameMarketConditionObservation {
  private final String conditionId;
  private final String instanceId;
  private final String sourceModId;
  private final String displayName;
  private final List<String> relatedCommodityIds;
  private final List<String> tags;
  private final String sourceHash;

  /**
   * 创建一条市场条件观察。
   *
   * @param conditionId 稳定条件规格 ID
   * @param instanceId 条件实例 token
   * @param sourceModId 条件来源模组 ID
   * @param relatedCommodityIds plugin 公开的相关商品
   * @param tags 条件规格公开标签
   */
  public GameMarketConditionObservation(
      String conditionId,
      String instanceId,
      String sourceModId,
      Collection<String> relatedCommodityIds,
      Collection<String> tags) {
    this(conditionId, instanceId, sourceModId, "", relatedCommodityIds, tags);
  }

  /** 创建带游戏本地化显示名的市场条件观察；显示名不参与 source hash。 */
  public GameMarketConditionObservation(
      String conditionId,
      String instanceId,
      String sourceModId,
      String displayName,
      Collection<String> relatedCommodityIds,
      Collection<String> tags) {
    this.conditionId = requireStructuredText(conditionId, "conditionId").toLowerCase(Locale.ROOT);
    this.instanceId = requireStructuredText(instanceId, "instanceId");
    this.sourceModId = requireStructuredText(sourceModId, "sourceModId");
    this.displayName = optionalDisplayName(displayName);
    this.relatedCommodityIds = normalizedIds(relatedCommodityIds, "relatedCommodityIds");
    this.tags = normalizedTags(tags);
    this.sourceHash = null;
  }

  private GameMarketConditionObservation(
      String conditionId,
      String instanceId,
      String sourceModId,
      String displayName,
      List<String> relatedCommodityIds,
      List<String> tags,
      String sourceHash) {
    this.conditionId = conditionId;
    this.instanceId = instanceId;
    this.sourceModId = sourceModId;
    this.displayName = displayName;
    this.relatedCommodityIds = relatedCommodityIds;
    this.tags = tags;
    this.sourceHash = requireProjectedSourceHash(sourceHash);
  }

  /** 返回绑定 Rust 投影来源哈希的新不可变观察。 */
  GameMarketConditionObservation withProjectedSourceHash(String projectedSourceHash) {
    return new GameMarketConditionObservation(
        conditionId,
        instanceId,
        sourceModId,
        displayName,
        relatedCommodityIds,
        tags,
        projectedSourceHash);
  }

  public String conditionId() {
    return conditionId;
  }

  public String instanceId() {
    return instanceId;
  }

  public String sourceModId() {
    return sourceModId;
  }

  public String displayName() {
    return displayName;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<String> relatedCommodityIds() {
    return relatedCommodityIds;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<String> tags() {
    return tags;
  }

  public String sourceHash() {
    if (sourceHash == null) {
      throw new IllegalStateException(
          "market condition observation source hash must be projected by Rust ABI138");
    }
    return sourceHash;
  }

  private static String requireProjectedSourceHash(String value) {
    if (value == null || value.length() != 64) {
      throw new IllegalArgumentException("sourceHash must be 64 lower-case hexadecimal characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(
            "sourceHash must be 64 lower-case hexadecimal characters");
      }
    }
    return value;
  }

  private static String requireStableId(String value, String field) {
    Objects.requireNonNull(value, field);
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    if (normalized.isEmpty() || normalized.length() > 96 || !isStableId(normalized)) {
      throw new IllegalArgumentException(field + " must be a stable lower-case identifier");
    }
    return normalized;
  }

  private static String requireStructuredText(String value, String field) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > 256 || containsControl(trimmed)) {
      throw new IllegalArgumentException(field + " must be non-empty structured text");
    }
    return trimmed;
  }

  private static List<String> normalizedIds(Collection<String> values, String field) {
    Objects.requireNonNull(values, field);
    TreeSet<String> ordered = new TreeSet<String>();
    for (String value : values) {
      ordered.add(requireStableId(value, field + " element"));
    }
    return Collections.unmodifiableList(new ArrayList<String>(ordered));
  }

  private static List<String> normalizedTags(Collection<String> values) {
    Objects.requireNonNull(values, "tags");
    TreeSet<String> ordered = new TreeSet<String>();
    for (String value : values) {
      Objects.requireNonNull(value, "tags element");
      String trimmed = value.trim();
      if (!trimmed.isEmpty()) {
        ordered.add(trimmed);
      }
    }
    return Collections.unmodifiableList(new ArrayList<String>(ordered));
  }

  private static String optionalDisplayName(String value) {
    if (value == null) {
      return "";
    }
    String trimmed = value.trim();
    if (containsControl(trimmed) || trimmed.length() > 256) {
      return "";
    }
    return trimmed;
  }

  private static boolean isStableId(String value) {
    char first = value.charAt(0);
    if (first < 'a' || first > 'z') {
      return false;
    }
    for (int index = 1; index < value.length(); index++) {
      char character = value.charAt(index);
      boolean lowerAlpha = character >= 'a' && character <= 'z';
      boolean digit = character >= '0' && character <= '9';
      boolean punctuation =
          character == '_' || character == '.' || character == ':' || character == '-';
      if (!lowerAlpha && !digit && !punctuation) {
        return false;
      }
    }
    return true;
  }

  private static boolean containsControl(String value) {
    for (int index = 0; index < value.length(); index++) {
      if (Character.isISOControl(value.charAt(index))) {
        return true;
      }
    }
    return false;
  }
}
