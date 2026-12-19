// 多品种成交快照的不可变确定性组合，按品种字典序持有各通道 RuntimeFillSnapshotV1。
// 构造时校验通道键与快照内品种一致、主品种必须存在，且所有通道的代际、日、初始/当前 tick 与影响策略完全一致。
// stateHash 由主品种、策略哈希与各通道 stateHash 组合计算 SHA-256，用于跨品种快照比对。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** 面向多品种成交快照的不可变确定性组合。 */
public final class RuntimeFillPortfolioSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_FILL_PORTFOLIO_SNAPSHOT_V1";

  private final String primaryInstrumentId;
  private final Map<String, RuntimeFillSnapshotV1> markets;
  private final List<String> instrumentIds;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final String stateHash;

  /**
   * 创建一个完整的多品种成交快照。
   *
   * @param primaryInstrumentId 旧版单市场读取所使用的品种
   * @param fillsByInstrument 唯一的品种到成交快照映射
   * @throws NullPointerException 如果必需参数或映射元素为 {@code null}
   * @throws IllegalArgumentException 如果映射为空、主通道缺失、某个通道标识 与其键不一致，或各通道之间的代际/日/tick/策略不一致
   */
  public RuntimeFillPortfolioSnapshotV1(
      String primaryInstrumentId, Map<String, RuntimeFillSnapshotV1> fillsByInstrument) {
    this.primaryInstrumentId =
        RuntimeSnapshotText.requireIdentifier(primaryInstrumentId, "primaryInstrumentId", 128);
    Objects.requireNonNull(fillsByInstrument, "fillsByInstrument");
    if (fillsByInstrument.isEmpty()) {
      throw new IllegalArgumentException("fillsByInstrument must not be empty");
    }
    TreeMap<String, RuntimeFillSnapshotV1> copied = new TreeMap<String, RuntimeFillSnapshotV1>();
    FillImpactTransitionPolicyV1 policy = null;
    String generationId = null;
    long dayId = -1L;
    long initialTick = -1L;
    long tick = -1L;
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : fillsByInstrument.entrySet()) {
      String instrumentId =
          RuntimeSnapshotText.requireIdentifier(entry.getKey(), "instrumentId", 128);
      RuntimeFillSnapshotV1 fills = Objects.requireNonNull(entry.getValue(), "fillSnapshot");
      FillStagedCommitMarketStateV1 initial = fills.marketHistory().get(0);
      FillStagedCommitMarketStateV1 current =
          fills.marketHistory().get(fills.marketHistory().size() - 1);
      validateLaneInstrument(instrumentId, initial, current);
      if (policy == null) {
        generationId = initial.snapshot().generationId();
        dayId = initial.snapshot().dayId();
        initialTick = initial.snapshot().tick();
        tick = current.snapshot().tick();
        policy = fills.impactTransitionPolicy();
      } else {
        requireSameClockAndPolicy(
            instrumentId,
            fills,
            generationId,
            dayId,
            initialTick,
            current.snapshot().dayId(),
            tick,
            policy);
      }
      if (copied.put(instrumentId, fills) != null) {
        throw new IllegalArgumentException("fillsByInstrument contains a duplicate key");
      }
    }
    if (!copied.containsKey(this.primaryInstrumentId)) {
      throw new IllegalArgumentException("primaryInstrumentId is not present in fillsByInstrument");
    }
    this.markets = Collections.unmodifiableMap(copied);
    this.instrumentIds = Collections.unmodifiableList(new ArrayList<String>(copied.keySet()));
    this.impactTransitionPolicy = policy;
    this.stateHash = computeHash(this);
  }

  /**
   * 返回旧版读取所使用的主品种。
   *
   * @return 主可见 ASCII 品种标识
   */
  public String primaryInstrumentId() {
    return primaryInstrumentId;
  }

  /**
   * 返回主成交快照。
   *
   * @return 不可变的主成交快照
   */
  public RuntimeFillSnapshotV1 primary() {
    return markets.get(primaryInstrumentId);
  }

  /**
   * 按字典序返回所有通道标识。
   *
   * @return 不可变的品种标识列表
   */
  public List<String> instrumentIds() {
    return instrumentIds;
  }

  /**
   * 按品种字典序返回所有通道快照。
   *
   * @return 包含不可变快照的不可修改有序映射
   */
  public Map<String, RuntimeFillSnapshotV1> markets() {
    return markets;
  }

  /**
   * 返回确切的共享影响转换策略。
   *
   * @return 不可变的共享策略
   */
  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  /**
   * 返回规范组合摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeFillPortfolioSnapshotV1)) {
      return false;
    }
    RuntimeFillPortfolioSnapshotV1 that = (RuntimeFillPortfolioSnapshotV1) other;
    return primaryInstrumentId.equals(that.primaryInstrumentId)
        && markets.equals(that.markets)
        && instrumentIds.equals(that.instrumentIds)
        && impactTransitionPolicy.equals(that.impactTransitionPolicy)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        primaryInstrumentId, markets, instrumentIds, impactTransitionPolicy, stateHash);
  }

  private static void validateLaneInstrument(
      String key, FillStagedCommitMarketStateV1 initial, FillStagedCommitMarketStateV1 current) {
    if (!key.equals(initial.snapshot().instrumentId())
        || !key.equals(current.snapshot().instrumentId())) {
      throw new IllegalArgumentException("fill lane key differs from initial/current instrument");
    }
  }

  private static void requireSameClockAndPolicy(
      String instrumentId,
      RuntimeFillSnapshotV1 fills,
      String expectedGenerationId,
      long expectedInitialDayId,
      long expectedInitialTick,
      long expectedCurrentDayId,
      long expectedCurrentTick,
      FillImpactTransitionPolicyV1 expectedPolicy) {
    FillStagedCommitMarketStateV1 initial = fills.marketHistory().get(0);
    FillStagedCommitMarketStateV1 current =
        fills.marketHistory().get(fills.marketHistory().size() - 1);
    if (!expectedGenerationId.equals(initial.snapshot().generationId())
        || initial.snapshot().dayId() != expectedInitialDayId
        || initial.snapshot().tick() != expectedInitialTick
        || current.snapshot().dayId() != expectedCurrentDayId
        || current.snapshot().tick() != expectedCurrentTick
        || !expectedPolicy.equals(fills.impactTransitionPolicy())) {
      throw new IllegalArgumentException(
          "fill lane clock, generation, or policy differs from the portfolio baseline: "
              + instrumentId);
    }
  }

  private static String computeHash(RuntimeFillPortfolioSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    fields.add(snapshot.primaryInstrumentId);
    fields.add(snapshot.impactTransitionPolicy.policyHash());
    fields.add(Integer.toString(snapshot.markets.size()));
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : snapshot.markets.entrySet()) {
      fields.add(entry.getKey());
      fields.add(entry.getValue().stateHash());
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }
}
