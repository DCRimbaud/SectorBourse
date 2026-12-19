/*
 * 文件职责：测试专用冲突适应独立 oracle，用于核对 ABI96 冻结兼容向量。
 * 边界：只存在于测试源码，不进入生产 JAR，不读取游戏 API、账户、订单或存档。
 */
package org.sectorbourse.testfixtures;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationEnginePortV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 测试专用冲突适应独立实现。 */
public final class TestConflictAdaptationEngineV1 implements ConflictAdaptationEnginePortV1 {
  private static final long PPM_SCALE = RatePpm.RATIO_DENOMINATOR;

  /** 无状态测试单例。 */
  public static final TestConflictAdaptationEngineV1 INSTANCE =
      new TestConflictAdaptationEngineV1();

  private TestConflictAdaptationEngineV1() {}

  /** 从指定日期的公开信号建立首个冲突适应状态。 */
  @Override
  public ConflictAdaptationStateV1 initialize(
      ConflictAdaptationPolicyV1 policy,
      String instrumentId,
      long dayId,
      List<PublicMarketSignalV1> signals) {
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(signals, "signals");
    if (dayId < 0L) {
      throw new IllegalArgumentException("dayId must be non-negative");
    }
    long warIntensity = 0L;
    long damageBps = 0L;
    long recoveryBps = 0L;
    TreeSet<String> applied = new TreeSet<String>();
    for (PublicMarketSignalV1 signal : signals) {
      if (!signal.activeOn(dayId)) {
        continue;
      }
      if (signal.warIntensityPpm().isPresent()) {
        warIntensity = Math.max(warIntensity, signal.warIntensityPpm().get().ppm());
      }
      long damage = materialDamageBps(signal);
      if (damage > 0L) {
        if (applied.size() >= policy.maximumAppliedDamageSources()) {
          throw new IllegalStateException("active damage-source capacity is exhausted");
        }
        applied.add(sourceKey(signal));
        damageBps = Math.addExact(damageBps, damage);
      }
      if (signal.kind()
          == org.sectorbourse.contracts.participant.PublicMarketSignalKindV1.MARKET_RECOVERY) {
        recoveryBps =
            Math.addExact(
                recoveryBps,
                Math.min(
                    Math.abs(signal.pressureDeltaBps().minorUnits()), RateBps.MAX_MINOR_UNITS));
      }
    }
    RatePpm adaptation =
        warIntensity > 0L ? policy.adaptationGainPpm() : RatePpm.ofUnitInterval(0L);
    RatePpm fatigue = warIntensity > 0L ? policy.fatigueGainPpm() : RatePpm.ofUnitInterval(0L);
    long weightedDamage =
        mulDiv(
            Math.min(RateBps.MAX_MINOR_UNITS, damageBps),
            policy.materialDamageWeightBps().minorUnits(),
            RateBps.MAX_MINOR_UNITS);
    long expectedRisk =
        riskAfter(policy, warIntensity, adaptation, fatigue, weightedDamage, recoveryBps);
    return ConflictAdaptationStateV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        org.sectorbourse.contracts.participant.ParticipantContractTextAccess.requireInstrumentId(
            instrumentId, "instrumentId"),
        dayId,
        1L,
        policy.policyHash(),
        RatePpm.ofUnitInterval(warIntensity),
        RateBps.ofMinorUnits(expectedRisk),
        adaptation,
        fatigue,
        RateBps.ofMinorUnits(Math.min(RateBps.MAX_MINOR_UNITS, weightedDamage)),
        new ArrayList<String>(applied));
  }

  @Override
  public ConflictAdaptationStateV1 advance(
      ConflictAdaptationStateV1 previous,
      ConflictAdaptationPolicyV1 policy,
      long dayId,
      List<PublicMarketSignalV1> signals) {
    Objects.requireNonNull(previous, "previous");
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(signals, "signals");
    if (!policy.policyHash().equals(previous.policyHash())) {
      throw new IllegalArgumentException("conflict policy differs from previous state");
    }
    if (dayId <= previous.dayId()) {
      throw new IllegalArgumentException("conflict state must advance forward in time");
    }
    long gapDays = Math.subtractExact(dayId, previous.dayId());
    long gapStart = Math.addExact(previous.dayId(), 1L);

    TreeSet<String> applied = new TreeSet<String>(previous.appliedDamageSourceHashes());
    long warIntensity = 0L;
    long recoveryBps = 0L;
    long newDamageBps = 0L;
    for (PublicMarketSignalV1 signal : signals) {
      if (!signal.activeOn(dayId)) {
        continue;
      }
      if (signal.warIntensityPpm().isPresent()) {
        warIntensity = Math.max(warIntensity, signal.warIntensityPpm().get().ppm());
      }
      if (applied.contains(sourceKey(signal))) {
        continue;
      }
      long damage = materialDamageBps(signal);
      if (damage > 0L) {
        if (applied.size() >= policy.maximumAppliedDamageSources()) {
          throw new IllegalStateException("active damage-source capacity is exhausted");
        }
        applied.add(sourceKey(signal));
        newDamageBps = Math.addExact(newDamageBps, damage);
      }
      if (signal.kind()
          == org.sectorbourse.contracts.participant.PublicMarketSignalKindV1.MARKET_RECOVERY) {
        recoveryBps =
            Math.addExact(
                recoveryBps,
                Math.min(
                    Math.abs(signal.pressureDeltaBps().minorUnits()), RateBps.MAX_MINOR_UNITS));
      }
    }
    if (applied.size() > policy.maximumAppliedDamageSources()) {
      throw new IllegalStateException("applied damage-source capacity is exhausted");
    }

    long[] rates = advanceRates(previous, policy, warIntervals(signals, gapStart, dayId), dayId);
    RatePpm adaptation = RatePpm.ofUnitInterval(rates[0]);
    RatePpm fatigue = RatePpm.ofUnitInterval(rates[1]);
    long weightedNewDamage =
        mulDiv(
            Math.min(RateBps.MAX_MINOR_UNITS, newDamageBps),
            policy.materialDamageWeightBps().minorUnits(),
            RateBps.MAX_MINOR_UNITS);
    long expectedRisk =
        riskAfter(policy, warIntensity, adaptation, fatigue, weightedNewDamage, recoveryBps);

    return ConflictAdaptationStateV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        previous.instrumentId(),
        dayId,
        Math.addExact(previous.stateVersion(), gapDays),
        policy.policyHash(),
        RatePpm.ofUnitInterval(warIntensity),
        RateBps.ofMinorUnits(expectedRisk),
        adaptation,
        fatigue,
        RateBps.ofMinorUnits(Math.min(RateBps.MAX_MINOR_UNITS, weightedNewDamage)),
        new ArrayList<String>(applied));
  }

  private static final long POLICY_UNIT = RatePpm.UNIT_INTERVAL_MAX_PPM;

  private static long riskAfter(
      ConflictAdaptationPolicyV1 policy,
      long warIntensity,
      RatePpm adaptation,
      RatePpm fatigue,
      long weightedDamage,
      long recoveryBps) {
    long adaptedWar =
        warIntensity * Math.max(0L, POLICY_UNIT - adaptation.ppm() - fatigue.ppm()) / POLICY_UNIT;
    long backgroundRisk =
        mulDiv(
            Math.min(RateBps.MAX_MINOR_UNITS, adaptedWar * RateBps.RAW_PER_BPS / PPM_SCALE),
            policy.backgroundRiskWeightBps().minorUnits(),
            RateBps.RATIO_DENOMINATOR);
    return Math.max(
        0L,
        Math.min(
            policy.maximumExpectedWarRiskBps().minorUnits(),
            backgroundRisk + weightedDamage - recoveryBps));
  }

  private static long[] advanceRates(
      ConflictAdaptationStateV1 previous,
      ConflictAdaptationPolicyV1 policy,
      List<long[]> activeWarIntervals,
      long targetDay) {
    long adaptation = previous.warAdaptationPpm().ppm();
    long fatigue = previous.warFatiguePpm().ppm();
    long cursor = Math.addExact(previous.dayId(), 1L);
    long coveredThrough = previous.dayId();
    for (long[] interval : activeWarIntervals) {
      long inactiveDays = Math.max(0L, Math.subtractExact(interval[0], cursor));
      adaptation = repeatedMove(adaptation, -policy.adaptationDecayPpm().ppm(), inactiveDays);
      fatigue = repeatedMove(fatigue, -policy.fatigueDecayPpm().ppm(), inactiveDays);
      long activeDays = Math.addExact(Math.subtractExact(interval[1], interval[0]), 1L);
      adaptation = repeatedMove(adaptation, policy.adaptationGainPpm().ppm(), activeDays);
      fatigue = repeatedMove(fatigue, policy.fatigueGainPpm().ppm(), activeDays);
      cursor = interval[1] == Long.MAX_VALUE ? Long.MAX_VALUE : interval[1] + 1L;
      coveredThrough = interval[1];
    }
    long trailingDays = Math.max(0L, Math.subtractExact(targetDay, coveredThrough));
    adaptation = repeatedMove(adaptation, -policy.adaptationDecayPpm().ppm(), trailingDays);
    fatigue = repeatedMove(fatigue, -policy.fatigueDecayPpm().ppm(), trailingDays);
    return new long[] {adaptation, fatigue};
  }

  private static long repeatedMove(long current, long dailyDelta, long days) {
    if (days <= 0L || dailyDelta == 0L) {
      return current;
    }
    if (dailyDelta > 0L) {
      long remaining = POLICY_UNIT - current;
      if (remaining <= 0L) {
        return POLICY_UNIT;
      }
      long maximumDays = remaining / dailyDelta;
      if (days > maximumDays) {
        return POLICY_UNIT;
      }
      return current + dailyDelta * days;
    }
    long magnitude = Math.negateExact(dailyDelta);
    long maximumDays = current / magnitude;
    if (days > maximumDays) {
      return 0L;
    }
    return current - magnitude * days;
  }

  private static List<long[]> warIntervals(
      List<PublicMarketSignalV1> signals, long gapStart, long targetDay) {
    List<long[]> intervals = new ArrayList<long[]>();
    for (PublicMarketSignalV1 signal : signals) {
      if (!signal.warIntensityPpm().isPresent() || signal.warIntensityPpm().get().ppm() <= 0L) {
        continue;
      }
      long start = Math.max(gapStart, signal.sourceDay());
      long end = signalEndDay(signal);
      if (end < start || start > targetDay) {
        continue;
      }
      intervals.add(new long[] {start, Math.min(end, targetDay)});
    }
    Collections.sort(
        intervals,
        new Comparator<long[]>() {
          @Override
          public int compare(long[] left, long[] right) {
            int start = Long.compare(left[0], right[0]);
            return start != 0 ? start : Long.compare(left[1], right[1]);
          }
        });
    List<long[]> merged = new ArrayList<long[]>();
    for (long[] interval : intervals) {
      if (merged.isEmpty()) {
        merged.add(new long[] {interval[0], interval[1]});
        continue;
      }
      long[] last = merged.get(merged.size() - 1);
      if (last[1] == Long.MAX_VALUE || interval[0] <= last[1] + 1L) {
        last[1] = Math.max(last[1], interval[1]);
      } else {
        merged.add(new long[] {interval[0], interval[1]});
      }
    }
    return merged;
  }

  private static long signalEndDay(PublicMarketSignalV1 signal) {
    long expiry = signal.expiresAfterDays();
    if (signal.sourceDay() > Long.MAX_VALUE - expiry) {
      return Long.MAX_VALUE;
    }
    return signal.sourceDay() + expiry;
  }

  private static long materialDamageBps(PublicMarketSignalV1 signal) {
    long loss =
        scaledLoss(signal.capacityLossPpm())
            + scaledLoss(signal.outputLossPpm())
            + scaledLoss(signal.routeDisruptionPpm())
            + scaledLoss(signal.marketAccessLossPpm())
            + (signal.expectedDamageBps().isPresent()
                ? signal.expectedDamageBps().get().minorUnits()
                : 0L);
    return mulDiv(
        Math.min(RateBps.MAX_MINOR_UNITS, loss), signal.sourceWeightPpm().ppm(), PPM_SCALE);
  }

  private static long scaledLoss(java.util.Optional<RatePpm> value) {
    return value.isPresent()
        ? Math.min(RateBps.MAX_MINOR_UNITS, value.get().ppm() * RateBps.RAW_PER_BPS / PPM_SCALE)
        : 0L;
  }

  private static long mulDiv(long value, long multiplier, long denominator) {
    long product = Math.multiplyExact(value, multiplier);
    return (product + denominator / 2L) / denominator;
  }

  private static String sourceKey(PublicMarketSignalV1 signal) {
    String sourceId = signal.sourceId();
    if (sourceId.matches("[0-9a-f]{64}")) {
      return sourceId;
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(("SXB_CONFLICT_SOURCE_V1|" + sourceId).getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder(64);
      for (byte value : digest) {
        int unsigned = value & 0xff;
        result.append(Character.forDigit(unsigned >>> 4, 16));
        result.append(Character.forDigit(unsigned & 0x0f, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }
}
