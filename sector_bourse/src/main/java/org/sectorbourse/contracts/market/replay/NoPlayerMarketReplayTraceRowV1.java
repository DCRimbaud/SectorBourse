/*
 * 职责：冻结无人市场回放的单品种单日训练特征快照。
 * 边界：只承载已计算参与者观察和日末价格；不改变回放结果、状态哈希或正式存档。
 */
package org.sectorbourse.contracts.market.replay;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;

/** 无人回放训练探针使用的不可变日频特征行。 */
public final class NoPlayerMarketReplayTraceRowV1 {
  private final String generationId;
  private final long seed;
  private final long dayId;
  private final String instrumentId;
  private final Price openingCleanMark;
  private final Price closingCleanMark;
  private final Price finalBid;
  private final Price finalAsk;
  private final Quantity dailyActivityVolume;
  private final Quantity remainingSyntheticLiquidity;
  private final long retailFlowPpm;
  private final long institutionFlowPpm;
  private final long factionFlowPpm;
  private final long flowPressureBps;
  private final long attentionPpm;
  private final long liquidityStressPpm;
  private final int eventCount;
  private final long eventPressureBps;

  private NoPlayerMarketReplayTraceRowV1(
      String generationId,
      long seed,
      long dayId,
      String instrumentId,
      Price openingCleanMark,
      Price closingCleanMark,
      Price finalBid,
      Price finalAsk,
      Quantity dailyActivityVolume,
      Quantity remainingSyntheticLiquidity,
      long retailFlowPpm,
      long institutionFlowPpm,
      long factionFlowPpm,
      long flowPressureBps,
      long attentionPpm,
      long liquidityStressPpm,
      int eventCount,
      long eventPressureBps) {
    this.generationId = requireStableId(generationId, "generationId");
    if (seed < 0L || dayId < 0L || eventCount < 0) {
      throw new IllegalArgumentException("trace identity must be non-negative");
    }
    this.seed = seed;
    this.dayId = dayId;
    this.instrumentId = requireStableId(instrumentId, "instrumentId");
    this.openingCleanMark = Objects.requireNonNull(openingCleanMark, "openingCleanMark");
    this.closingCleanMark = Objects.requireNonNull(closingCleanMark, "closingCleanMark");
    this.finalBid = Objects.requireNonNull(finalBid, "finalBid");
    this.finalAsk = Objects.requireNonNull(finalAsk, "finalAsk");
    this.dailyActivityVolume = Objects.requireNonNull(dailyActivityVolume, "dailyActivityVolume");
    this.remainingSyntheticLiquidity =
        Objects.requireNonNull(remainingSyntheticLiquidity, "remainingSyntheticLiquidity");
    this.retailFlowPpm = retailFlowPpm;
    this.institutionFlowPpm = institutionFlowPpm;
    this.factionFlowPpm = factionFlowPpm;
    this.flowPressureBps = flowPressureBps;
    this.attentionPpm = attentionPpm;
    this.liquidityStressPpm = liquidityStressPpm;
    this.eventCount = eventCount;
    this.eventPressureBps = eventPressureBps;
  }

  /**
   * 创建一个已校验的训练特征行。
   *
   * @return 不可变日频特征行
   */
  public static NoPlayerMarketReplayTraceRowV1 create(
      String generationId,
      long seed,
      long dayId,
      String instrumentId,
      Price openingCleanMark,
      Price closingCleanMark,
      Price finalBid,
      Price finalAsk,
      Quantity dailyActivityVolume,
      Quantity remainingSyntheticLiquidity,
      long retailFlowPpm,
      long institutionFlowPpm,
      long factionFlowPpm,
      long flowPressureBps,
      long attentionPpm,
      long liquidityStressPpm,
      int eventCount,
      long eventPressureBps) {
    return new NoPlayerMarketReplayTraceRowV1(
        generationId,
        seed,
        dayId,
        instrumentId,
        openingCleanMark,
        closingCleanMark,
        finalBid,
        finalAsk,
        dailyActivityVolume,
        remainingSyntheticLiquidity,
        retailFlowPpm,
        institutionFlowPpm,
        factionFlowPpm,
        flowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        eventCount,
        eventPressureBps);
  }

  public String generationId() {
    return generationId;
  }

  public long seed() {
    return seed;
  }

  public long dayId() {
    return dayId;
  }

  public String instrumentId() {
    return instrumentId;
  }

  public Price openingCleanMark() {
    return openingCleanMark;
  }

  public Price closingCleanMark() {
    return closingCleanMark;
  }

  public Price finalBid() {
    return finalBid;
  }

  public Price finalAsk() {
    return finalAsk;
  }

  public Quantity dailyActivityVolume() {
    return dailyActivityVolume;
  }

  public Quantity remainingSyntheticLiquidity() {
    return remainingSyntheticLiquidity;
  }

  public long retailFlowPpm() {
    return retailFlowPpm;
  }

  public long institutionFlowPpm() {
    return institutionFlowPpm;
  }

  public long factionFlowPpm() {
    return factionFlowPpm;
  }

  public long flowPressureBps() {
    return flowPressureBps;
  }

  public long attentionPpm() {
    return attentionPpm;
  }

  public long liquidityStressPpm() {
    return liquidityStressPpm;
  }

  public int eventCount() {
    return eventCount;
  }

  public long eventPressureBps() {
    return eventPressureBps;
  }

  private static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    String checked = value.trim();
    if (!checked.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,95}")) {
      throw new IllegalArgumentException(label + " is not a stable identifier");
    }
    return checked;
  }
}
