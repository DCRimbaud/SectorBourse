/*
 * 职责：冻结 CampaignEventManager 公开事件的结构化类型、身份、阶段线索、市场、势力、商品和价格更新。
 * 边界：只接受调用方提供的结构化字段，不解析 Intel、交互对话或任何 UI 文本；显示名称不进入身份。
 * 不变量：事件类型和实例身份必须存在；可选目标为空时保持空值；商品 ID 去空白、去重并排序。
 * 失败语义：非法事件字段直接拒绝；观察器捕获拒绝并跳过单个事件，不发布半条观察。
 * 线程/生命周期：构造后不可变，可跨模块只读传递，不持有游戏 API 对象。
 */

package org.sectorbourse.adapters.starsector.observation;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;

/** 一个来自战役事件管理器的不可变公开事件观察。 */
public final class GamePublicEventObservation {
  private final String eventType;
  private final String eventId;
  private final String stage;
  private final String marketId;
  private final String factionId;
  private final List<String> relatedCommodityIds;
  private final List<GamePriceUpdateObservation> priceUpdates;
  private final String sourceHash;

  /**
   * 创建一条公开事件观察。
   *
   * @param eventType 公开事件类型；不能为空，统一转为小写稳定标记
   * @param eventId 事件实例身份；不能为空
   * @param stage 可选的公开阶段线索；当前事件接口没有当前阶段 getter，缺失时为空
   * @param marketId 可选的目标市场身份
   * @param factionId 可选的目标势力身份
   * @param relatedCommodityIds 公开相关商品 ID 集合
   * @throws IllegalArgumentException 必需字段为空或字段格式非法
   */
  public GamePublicEventObservation(
      String eventType,
      String eventId,
      String stage,
      String marketId,
      String factionId,
      Collection<String> relatedCommodityIds) {
    this(
        eventType,
        eventId,
        stage,
        marketId,
        factionId,
        relatedCommodityIds,
        Collections.<GamePriceUpdateObservation>emptyList());
  }

  /** 创建带实际价格状态证据的公开事件观察。 */
  public GamePublicEventObservation(
      String eventType,
      String eventId,
      String stage,
      String marketId,
      String factionId,
      Collection<String> relatedCommodityIds,
      Collection<GamePriceUpdateObservation> priceUpdates) {
    this.eventType = requireText(eventType, "eventType").toLowerCase(Locale.ROOT);
    this.eventId = requireText(eventId, "eventId");
    this.stage = normalizeOptionalToken(stage);
    this.marketId = normalizeOptionalStableId(marketId, "marketId");
    this.factionId = normalizeOptionalStableId(factionId, "factionId");
    this.relatedCommodityIds = normalizedIds(relatedCommodityIds, "relatedCommodityIds");
    this.priceUpdates = immutablePriceUpdates(priceUpdates);
    this.sourceHash = computeSourceHash();
  }

  /** 返回小写规范化事件类型。 */
  public String eventType() {
    return eventType;
  }

  /** 返回事件实例身份。 */
  public String eventId() {
    return eventId;
  }

  /**
   * 返回结构化阶段线索。
   *
   * <p>当前 `CampaignEventPlugin` 没有当前阶段 getter；观察器只在公开的 likely/possible
   * 阶段字段存在时保留一个稳定线索，缺失时返回空字符串。适配器不得把 该值解释为未经证明的当前阶段。
   */
  public String stage() {
    return stage;
  }

  /** 返回可选目标市场身份；无目标时为空字符串。 */
  public String marketId() {
    return marketId;
  }

  /** 返回可选目标势力身份；无目标时为空字符串。 */
  public String factionId() {
    return factionId;
  }

  /** 按稳定顺序返回相关商品 ID。 */
  public List<String> relatedCommodityIds() {
    return Collections.unmodifiableList(new ArrayList<String>(relatedCommodityIds));
  }

  /** 返回按商品、时间和来源哈希排序的价格更新证据。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<GamePriceUpdateObservation> priceUpdates() {
    return priceUpdates;
  }

  /** 返回只绑定结构化字段的 SHA-256 来源身份。 */
  public String sourceHash() {
    return sourceHash;
  }

  private String computeSourceHash() {
    MessageDigest digest = digest();
    update(digest, "SXB_GAME_PUBLIC_EVENT_V2");
    update(digest, eventType);
    update(digest, eventId);
    update(digest, stage);
    update(digest, marketId);
    update(digest, factionId);
    update(digest, Integer.toString(relatedCommodityIds.size()));
    for (String commodityId : relatedCommodityIds) {
      update(digest, commodityId);
    }
    update(digest, Integer.toString(priceUpdates.size()));
    for (GamePriceUpdateObservation priceUpdate : priceUpdates) {
      update(digest, priceUpdate.sourceHash());
    }
    return finish(digest);
  }

  private static List<GamePriceUpdateObservation> immutablePriceUpdates(
      Collection<GamePriceUpdateObservation> values) {
    Objects.requireNonNull(values, "priceUpdates");
    List<GamePriceUpdateObservation> copied =
        new ArrayList<GamePriceUpdateObservation>(values.size());
    for (GamePriceUpdateObservation value : values) {
      copied.add(Objects.requireNonNull(value, "priceUpdate"));
    }
    copied.sort(
        (left, right) -> {
          int comparison = left.commodityId().compareTo(right.commodityId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = Long.compare(left.timestamp(), right.timestamp());
          if (comparison != 0) {
            return comparison;
          }
          return left.sourceHash().compareTo(right.sourceHash());
        });
    return Collections.unmodifiableList(copied);
  }

  private static String requireText(String value, String field) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > 256 || containsControl(trimmed)) {
      throw new IllegalArgumentException(field + " must be non-empty structured text");
    }
    return trimmed;
  }

  private static String normalizeOptionalToken(String value) {
    if (value == null) {
      return "";
    }
    String trimmed = value.trim();
    return trimmed.isEmpty() ? "" : trimmed.toLowerCase(Locale.ROOT);
  }

  private static String normalizeOptionalStableId(String value, String field) {
    if (value == null) {
      return "";
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    if (normalized.isEmpty()) {
      return "";
    }
    if (normalized.length() > 128 || !isStableId(normalized)) {
      throw new IllegalArgumentException(field + " must be a stable lower-case identifier");
    }
    return normalized;
  }

  private static List<String> normalizedIds(Collection<String> values, String field) {
    Objects.requireNonNull(values, field);
    TreeSet<String> ordered = new TreeSet<String>();
    for (String value : values) {
      Objects.requireNonNull(value, field + " element");
      String normalized = value.trim().toLowerCase(Locale.ROOT);
      if (normalized.isEmpty()) {
        continue;
      }
      if (normalized.length() > 96 || !isStableId(normalized)) {
        throw new IllegalArgumentException(field + " contains an unstable identifier");
      }
      ordered.add(normalized);
    }
    return Collections.unmodifiableList(new ArrayList<String>(ordered));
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

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = Objects.requireNonNull(value, "hash field").getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    final char[] hex = "0123456789abcdef".toCharArray();
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = hex[value >>> 4];
      output[index * 2 + 1] = hex[value & 0x0f];
    }
    return String.valueOf(output);
  }
}
