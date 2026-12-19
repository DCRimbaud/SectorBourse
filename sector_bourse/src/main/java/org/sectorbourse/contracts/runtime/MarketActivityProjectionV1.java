/*
 * 职责：把已提交市场状态投影为确定性的单 tick 图表活动量样本。
 * 边界：只消费不可变合同对象，不读取游戏、账户或 UI；结果不是可成交预算或真实 NPC 成交量。
 * 不变量：同一版本与输入输出相同；非负、不超过冻结当日基础活动量；旧样本活动量可为零。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;

/** 图表市场活动量的纯合同投影。 */
public final class MarketActivityProjectionV1 {
  /** 当前模型版本；变化时必须重新生成并审查全部图表黄金向量。 */
  public static final long SOURCE_VERSION = 2L;

  private static final long PPM = RatePpm.UNIT_INTERVAL_MAX_PPM;
  private static final long NEUTRAL_ACTIVITY_MULTIPLIER_PPM = 750_000L;
  private static final long MIN_ACTIVITY_MULTIPLIER_PPM = 250_000L;
  private static final long MAX_ACTIVITY_MULTIPLIER_PPM = 2_500_000L;
  private static final long MAX_PULSE_PPM = 350_000L;
  private static final long NEUTRAL_PPM = 500_000L;

  private MarketActivityProjectionV1() {}

  /**
   * 从同一已提交市场状态估算当前 tick 的市场活动量。
   *
   * @param market 包含冻结活动量和可选参与者上下文的市场状态
   * @return 非负 tick 活动量
   */
  public static long estimateTick(FillStagedCommitMarketStateV1 market) {
    Objects.requireNonNull(market, "market");
    return estimateTick(
        market.snapshot().baseVolumeAtOpen(),
        market.dayState().ticksPerDay(),
        market.participantContext().orElse(null),
        market.snapshot().instrumentId(),
        market.snapshot().dayId(),
        market.snapshot().tick());
  }

  /**
   * 纯值投影入口，便于边界测试和确定性回放。
   *
   * @param baseVolumeAtOpen 当日冻结基础活动量
   * @param ticksPerDay 当日 tick 数
   * @param context 可选参与者上下文
   * @param instrumentId 标的身份
   * @param dayId 游戏日
   * @param tick 日内 tick
   * @return 非负活动量
   */
  public static long estimateTick(
      Quantity baseVolumeAtOpen,
      int ticksPerDay,
      ParticipantMarketContextV1 context,
      String instrumentId,
      long dayId,
      long tick) {
    Objects.requireNonNull(baseVolumeAtOpen, "baseVolumeAtOpen");
    Objects.requireNonNull(instrumentId, "instrumentId");
    if (ticksPerDay <= 0) {
      throw new IllegalArgumentException("ticksPerDay must be positive");
    }
    if (dayId < 0L || tick < 0L) {
      throw new IllegalArgumentException("dayId and tick must be non-negative");
    }
    long base = baseVolumeAtOpen.units();
    if (base <= 0L) {
      return 0L;
    }
    long attentionPpm = context == null ? 0L : clampPpm(context.openInput().attentionPpm().ppm());
    long stressPpm =
        context == null ? 0L : clampPpm(context.openInput().liquidityStressPpm().ppm());
    long contextBoostPpm = contextActivityBoostPpm(context);
    long seed = context == null ? stableSeed(instrumentId) : context.openInput().seed();
    long perTickBase = Math.max(1L, base / ((long) ticksPerDay + 1L));
    long activityMultiplier =
        clamp(
            NEUTRAL_ACTIVITY_MULTIPLIER_PPM + attentionPpm / 10L + contextBoostPpm - stressPpm / 4L,
            MIN_ACTIVITY_MULTIPLIER_PPM,
            MAX_ACTIVITY_MULTIPLIER_PPM);
    long pulsedMultiplier =
        clamp(
            activityMultiplier + deterministicPulsePpm(seed, instrumentId, dayId, tick),
            MIN_ACTIVITY_MULTIPLIER_PPM,
            MAX_ACTIVITY_MULTIPLIER_PPM);
    long activity = FixedPointMath.mulDivFloor(perTickBase, pulsedMultiplier, PPM);
    if (activity <= 0L) {
      activity = 1L;
    }
    return Math.min(base, activity);
  }

  /** 返回用于图表来源说明的稳定版本文本。 */
  public static String sourceVersionText() {
    return "model-activity-v" + SOURCE_VERSION;
  }

  private static long deterministicPulsePpm(long seed, String instrumentId, long dayId, long tick) {
    long mixed = seed;
    mixed ^= dayId * 0x9E3779B97F4A7C15L;
    mixed ^= tick * 0xC2B2AE3D27D4EB4FL;
    mixed ^= ((long) instrumentId.hashCode()) << 32;
    mixed ^= mixed >>> 33;
    mixed *= 0xFF51AFD7ED558CCDL;
    mixed ^= mixed >>> 33;
    mixed *= 0xC4CEB9FE1A85EC53L;
    mixed ^= mixed >>> 33;
    long range = Math.floorMod(mixed, MAX_PULSE_PPM * 2L + 1L);
    return range - MAX_PULSE_PPM;
  }

  private static long contextActivityBoostPpm(ParticipantMarketContextV1 context) {
    if (context == null) {
      return 0L;
    }
    ParticipantFlowStateV1 flow = context.flowState();
    long retailAttention = clampPpm(flow.retailAttentionPpm().ppm()) / 16L;
    long retailSentimentDeviation =
        Math.abs(clampPpm(flow.retailSentimentPpm().ppm()) - NEUTRAL_PPM) / 32L;
    long institutionGapDeviation =
        Math.abs(clampPpm(flow.institutionValuationGapPpm().ppm()) - NEUTRAL_PPM) / 40L;
    long rebalance = clampPpm(flow.institutionRebalanceRatePpm().ppm()) / 12L;
    long factionPressure =
        clampPpm(Math.abs(flow.factionStrategicPressureBps().minorUnits()) / 100L) / 20L;
    long externalFlows =
        clampPpm(flow.externalSavingsRatePpm().ppm() + flow.externalWithdrawalRatePpm().ppm())
            / 32L;
    long signalBoost = Math.min(6, context.sourceSignals().size()) * 12_000L;
    return Math.min(
        800_000L,
        retailAttention
            + retailSentimentDeviation
            + institutionGapDeviation
            + rebalance
            + factionPressure
            + externalFlows
            + signalBoost);
  }

  private static long stableSeed(String instrumentId) {
    return instrumentId.hashCode();
  }

  private static long clampPpm(long value) {
    return clamp(value, 0L, PPM);
  }

  private static long clamp(long value, long minimum, long maximum) {
    return Math.max(minimum, Math.min(value, maximum));
  }
}
