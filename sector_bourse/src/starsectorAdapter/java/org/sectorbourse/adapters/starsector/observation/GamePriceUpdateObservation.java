/*
 * 职责：冻结 CampaignEventPlugin.PriceUpdatePlugin 的市场、商品、价格状态和可选数量证据。
 * 边界：只保存公开价格快照，不把 CHEAP/EXPENSIVE 直接解释为公司利好或利空；缺失值保持 OptionalLong。
 * 失败语义：非法市场/商品 ID、负时间戳或负价格数量直接拒绝，观察器跳过该价格更新。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.Locale;
import java.util.Objects;
import java.util.OptionalLong;

/** 事件对单市场商品价格状态的不可变公开观察。 */
public final class GamePriceUpdateObservation {
  /** 公开价格状态；UNKNOWN 表示接口缺失或不可读。 */
  public enum StateV1 {
    CHEAP,
    EXPENSIVE,
    NORMAL,
    UNKNOWN
  }

  private final String marketId;
  private final String commodityId;
  private final StateV1 state;
  private final OptionalLong supplyPriceRaw;
  private final OptionalLong demandPriceRaw;
  private final OptionalLong demandRaw;
  private final OptionalLong availableRaw;
  private final long timestamp;
  private final String sourceHash;

  /** 所有原始数量按调用方给定的万分之一单位保存。 */
  public GamePriceUpdateObservation(
      String marketId,
      String commodityId,
      StateV1 state,
      OptionalLong supplyPriceRaw,
      OptionalLong demandPriceRaw,
      OptionalLong demandRaw,
      OptionalLong availableRaw,
      long timestamp) {
    this.marketId = requireMarketId(marketId);
    this.commodityId = requireStableId(commodityId, "commodityId");
    this.state = Objects.requireNonNull(state, "state");
    this.supplyPriceRaw = requireNonNegative(supplyPriceRaw, "supplyPriceRaw");
    this.demandPriceRaw = requireNonNegative(demandPriceRaw, "demandPriceRaw");
    this.demandRaw = requireNonNegative(demandRaw, "demandRaw");
    this.availableRaw = requireNonNegative(availableRaw, "availableRaw");
    if (timestamp < 0L) {
      throw new IllegalArgumentException("timestamp must be non-negative");
    }
    this.timestamp = timestamp;
    this.sourceHash = null;
  }

  private GamePriceUpdateObservation(
      String marketId,
      String commodityId,
      StateV1 state,
      OptionalLong supplyPriceRaw,
      OptionalLong demandPriceRaw,
      OptionalLong demandRaw,
      OptionalLong availableRaw,
      long timestamp,
      String sourceHash) {
    this.marketId = marketId;
    this.commodityId = commodityId;
    this.state = state;
    this.supplyPriceRaw = supplyPriceRaw;
    this.demandPriceRaw = demandPriceRaw;
    this.demandRaw = demandRaw;
    this.availableRaw = availableRaw;
    this.timestamp = timestamp;
    this.sourceHash = requireProjectedSourceHash(sourceHash);
  }

  /** 返回绑定 Rust 投影来源哈希的新不可变观察。 */
  GamePriceUpdateObservation withProjectedSourceHash(String projectedSourceHash) {
    return new GamePriceUpdateObservation(
        marketId,
        commodityId,
        state,
        supplyPriceRaw,
        demandPriceRaw,
        demandRaw,
        availableRaw,
        timestamp,
        projectedSourceHash);
  }

  public String marketId() {
    return marketId;
  }

  public String commodityId() {
    return commodityId;
  }

  public StateV1 state() {
    return state;
  }

  public OptionalLong supplyPriceRaw() {
    return supplyPriceRaw;
  }

  public OptionalLong demandPriceRaw() {
    return demandPriceRaw;
  }

  public OptionalLong demandRaw() {
    return demandRaw;
  }

  public OptionalLong availableRaw() {
    return availableRaw;
  }

  public long timestamp() {
    return timestamp;
  }

  public String sourceHash() {
    if (sourceHash == null) {
      throw new IllegalStateException(
          "price update observation source hash must be projected by Rust ABI138");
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
    if (normalized.isEmpty() || normalized.length() > 128 || !isStableId(normalized)) {
      throw new IllegalArgumentException(field + " must be a stable lower-case identifier");
    }
    return normalized;
  }

  private static String requireMarketId(String value) {
    Objects.requireNonNull(value, "marketId");
    String normalized = StarsectorStableIdentityV1.marketId(value);
    if (normalized == null) {
      throw new IllegalArgumentException("marketId must be a stable lower-case identifier");
    }
    return normalized;
  }

  private static OptionalLong requireNonNegative(OptionalLong value, String field) {
    Objects.requireNonNull(value, field);
    if (value.isPresent() && value.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative when present");
    }
    return value;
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
}
