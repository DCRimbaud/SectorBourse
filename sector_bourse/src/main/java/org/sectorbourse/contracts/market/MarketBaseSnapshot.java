/*
 * 职责：承载 Rust ABI154 已校验并派生哈希的市场基础快照 DTO。
 * 边界：Java 只保存不可变字段；字段模式、事件标签排序与哈希均由 Rust 单源负责。
 */

package org.sectorbourse.contracts.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import sxb.protocol.SxbMarketOrderRiskMarketBaseSnapshotProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 不可变的市场基础快照，位于参与者流动性处理之前。 */
public final class MarketBaseSnapshot {
  private final String instrumentId;
  private final String instrumentSpecHash;
  private final long dayId;
  private final long tick;
  private final String generationId;
  private final Price cleanMark;
  private final VolatilityState volatilityState;
  private final List<String> eventTags;
  private final InstrumentAvailability instrumentAvailability;
  private final String previousMarketBaseSnapshotHash;
  private final String marketBaseSnapshotHash;

  private MarketBaseSnapshot(
      String instrumentId,
      String instrumentSpecHash,
      long dayId,
      long tick,
      String generationId,
      Price cleanMark,
      VolatilityState volatilityState,
      List<String> eventTags,
      InstrumentAvailability instrumentAvailability,
      String previousMarketBaseSnapshotHash,
      String marketBaseSnapshotHash) {
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.instrumentSpecHash = Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash");
    this.dayId = dayId;
    this.tick = tick;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.cleanMark = Objects.requireNonNull(cleanMark, "cleanMark");
    this.volatilityState = Objects.requireNonNull(volatilityState, "volatilityState");
    Objects.requireNonNull(eventTags, "eventTags");
    this.eventTags = Collections.unmodifiableList(new ArrayList<String>(eventTags));
    this.instrumentAvailability =
        Objects.requireNonNull(instrumentAvailability, "instrumentAvailability");
    this.previousMarketBaseSnapshotHash =
        Objects.requireNonNull(previousMarketBaseSnapshotHash, "previousMarketBaseSnapshotHash");
    this.marketBaseSnapshotHash =
        Objects.requireNonNull(marketBaseSnapshotHash, "marketBaseSnapshotHash");
  }

  /**
   * 创建一个经过校验的市场基础快照。
   *
   * @param instrumentId 规范化的合约标识
   * @param instrumentSpecHash 非创世规范哈希
   * @param dayId 非负的交易日标识
   * @param tick 非负的 tick
   * @param generationId 十位数的代次标识
   * @param cleanMark 正的干净标记价
   * @param volatilityState 已发布的波动率状态
   * @param eventTags 严格按 ASCII 升序排列的事件标签
   * @param instrumentAvailability 当前执行可用性
   * @param previousMarketBaseSnapshotHash 前一个基础哈希或作用域内的创世哨兵值
   * @return 带有派生哈希的不可变快照
   * @throws NullPointerException 如果必需的参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段违反了模式
   */
  public static MarketBaseSnapshot create(
      String instrumentId,
      String instrumentSpecHash,
      long dayId,
      long tick,
      String generationId,
      Price cleanMark,
      VolatilityState volatilityState,
      List<String> eventTags,
      InstrumentAvailability instrumentAvailability,
      String previousMarketBaseSnapshotHash) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_MARKET_BASE_SNAPSHOT");
    SxbMarketOrderRiskMarketBaseSnapshotProjectionV1T input =
        new SxbMarketOrderRiskMarketBaseSnapshotProjectionV1T();
    input.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    input.setInstrumentSpecHash(Objects.requireNonNull(instrumentSpecHash, "instrumentSpecHash"));
    input.setDayId(dayId);
    input.setTick(tick);
    input.setGenerationId(Objects.requireNonNull(generationId, "generationId"));
    input.setCleanMark(Objects.requireNonNull(cleanMark, "cleanMark").raw());
    input.setVolatilityState(Objects.requireNonNull(volatilityState, "volatilityState").name());
    Objects.requireNonNull(eventTags, "eventTags");
    input.setEventTags(eventTags.toArray(new String[0]));
    input.setInstrumentAvailability(
        Objects.requireNonNull(instrumentAvailability, "instrumentAvailability").name());
    input.setPreviousMarketBaseSnapshotHash(
        Objects.requireNonNull(previousMarketBaseSnapshotHash, "previousMarketBaseSnapshotHash"));
    request.setMarketBaseSnapshot(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    return new MarketBaseSnapshot(
        instrumentId,
        instrumentSpecHash,
        dayId,
        tick,
        generationId,
        cleanMark,
        volatilityState,
        eventTags,
        instrumentAvailability,
        previousMarketBaseSnapshotHash,
        Objects.requireNonNull(result.getProjectedHash(), "marketBaseSnapshotHash"));
  }

  /** 映射 Rust 已校验并携带规范哈希的快照字段。 */
  public static MarketBaseSnapshot fromAuthoritativeFields(
      String instrumentId,
      String instrumentSpecHash,
      long dayId,
      long tick,
      String generationId,
      Price cleanMark,
      VolatilityState volatilityState,
      List<String> eventTags,
      InstrumentAvailability instrumentAvailability,
      String previousMarketBaseSnapshotHash,
      String marketBaseSnapshotHash) {
    return new MarketBaseSnapshot(
        instrumentId,
        instrumentSpecHash,
        dayId,
        tick,
        generationId,
        cleanMark,
        volatilityState,
        eventTags,
        instrumentAvailability,
        previousMarketBaseSnapshotHash,
        marketBaseSnapshotHash);
  }

  /**
   * 返回规范化的合约标识。
   *
   * @return 合约标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回源规范哈希。
   *
   * @return 非创世规范哈希
   */
  public String instrumentSpecHash() {
    return instrumentSpecHash;
  }

  /**
   * 返回市场日标识。
   *
   * @return 非负的交易日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回市场 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回代次标识。
   *
   * @return 十位数的代次 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回干净标记价。
   *
   * @return 正的不可变标记价
   */
  public Price cleanMark() {
    return cleanMark;
  }

  /**
   * 返回波动率状态。
   *
   * @return 已发布的波动率状态
   */
  public VolatilityState volatilityState() {
    return volatilityState;
  }

  /**
   * 返回不可变的严格有序事件标签。
   *
   * @return 不可修改的事件标签列表
   */
  public List<String> eventTags() {
    return Collections.unmodifiableList(new ArrayList<String>(eventTags));
  }

  /**
   * 返回当前执行可用性。
   *
   * @return 当前可用性
   */
  public InstrumentAvailability instrumentAvailability() {
    return instrumentAvailability;
  }

  /**
   * 返回前一个基础快照哈希。
   *
   * @return 前一个哈希或作用域内的创世哨兵值
   */
  public String previousMarketBaseSnapshotHash() {
    return previousMarketBaseSnapshotHash;
  }

  /**
   * 返回派生的基础快照哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 比较每一个规范化字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarketBaseSnapshot)) {
      return false;
    }
    MarketBaseSnapshot that = (MarketBaseSnapshot) other;
    return dayId == that.dayId
        && tick == that.tick
        && instrumentId.equals(that.instrumentId)
        && instrumentSpecHash.equals(that.instrumentSpecHash)
        && generationId.equals(that.generationId)
        && cleanMark.equals(that.cleanMark)
        && volatilityState == that.volatilityState
        && eventTags.equals(that.eventTags)
        && instrumentAvailability == that.instrumentAvailability
        && previousMarketBaseSnapshotHash.equals(that.previousMarketBaseSnapshotHash);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        instrumentId,
        instrumentSpecHash,
        dayId,
        tick,
        generationId,
        cleanMark,
        volatilityState,
        eventTags,
        instrumentAvailability,
        previousMarketBaseSnapshotHash);
  }
}
