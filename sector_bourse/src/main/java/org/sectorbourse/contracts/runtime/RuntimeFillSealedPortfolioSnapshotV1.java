/*
 * 职责：按工具字典序组合 sealed fill 分区，并校验跨 lane 政策、代际与初始/当前时钟一致。
 * 边界：只持有分区；不恢复完整旧市场状态，不切换生产持久化，也不启用裁剪。
 * 失败语义：空组合、主工具缺失、lane 身份不符或共享政策/时钟不一致时拒绝。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** 多工具有界 fill 分区的不可变确定性组合。 */
public final class RuntimeFillSealedPortfolioSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_FILL_SEALED_PORTFOLIO_V1";

  private final String primaryInstrumentId;
  private final Map<String, RuntimeFillSealedSnapshotV1> markets;
  private final List<String> instrumentIds;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final String stateHash;

  /**
   * 创建多工具有界 fill 分区组合。
   *
   * @param primaryInstrumentId 旧版单市场读取所使用的主工具
   * @param fillsByInstrument 唯一的工具到 sealed 分区映射
   */
  public RuntimeFillSealedPortfolioSnapshotV1(
      String primaryInstrumentId, Map<String, RuntimeFillSealedSnapshotV1> fillsByInstrument) {
    this.primaryInstrumentId =
        RuntimeSnapshotText.requireIdentifier(primaryInstrumentId, "primaryInstrumentId", 128);
    Objects.requireNonNull(fillsByInstrument, "fillsByInstrument");
    if (fillsByInstrument.isEmpty()) {
      throw new IllegalArgumentException("fillsByInstrument must not be empty");
    }
    TreeMap<String, RuntimeFillSealedSnapshotV1> copied =
        new TreeMap<String, RuntimeFillSealedSnapshotV1>();
    FillImpactTransitionPolicyV1 policy = null;
    String generationId = null;
    long initialDay = -1L;
    long initialTick = -1L;
    long currentDay = -1L;
    long currentTick = -1L;
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : fillsByInstrument.entrySet()) {
      String instrumentId =
          RuntimeSnapshotText.requireIdentifier(entry.getKey(), "instrumentId", 128);
      RuntimeFillSealedSnapshotV1 fills =
          Objects.requireNonNull(entry.getValue(), "fillSealedSnapshot");
      FillStagedCommitMarketStateV1 initial = fills.initialMarketState();
      FillStagedCommitMarketStateV1 current = fills.currentMarketState();
      if (!instrumentId.equals(initial.snapshot().instrumentId())
          || !instrumentId.equals(current.snapshot().instrumentId())) {
        throw new IllegalArgumentException("sealed fill lane key differs from the lane instrument");
      }
      if (policy == null) {
        policy = fills.impactTransitionPolicy();
        generationId = initial.snapshot().generationId();
        initialDay = initial.snapshot().dayId();
        initialTick = initial.snapshot().tick();
        currentDay = current.snapshot().dayId();
        currentTick = current.snapshot().tick();
      } else {
        requireSharedClockAndPolicy(
            instrumentId,
            fills,
            generationId,
            initialDay,
            initialTick,
            currentDay,
            currentTick,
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

  /** 按每个 lane 相同的近期状态预算组合完整 portfolio。 */
  public static RuntimeFillSealedPortfolioSnapshotV1 fromFull(
      RuntimeFillPortfolioSnapshotV1 snapshot, int retainedStatesPerLane) {
    Objects.requireNonNull(snapshot, "snapshot");
    TreeMap<String, RuntimeFillSealedSnapshotV1> sealed =
        new TreeMap<String, RuntimeFillSealedSnapshotV1>();
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : snapshot.markets().entrySet()) {
      sealed.put(
          entry.getKey(),
          RuntimeFillSealedSnapshotV1.fromFull(entry.getValue(), retainedStatesPerLane));
    }
    return new RuntimeFillSealedPortfolioSnapshotV1(snapshot.primaryInstrumentId(), sealed);
  }

  /** 将每个 lane 的近期完整窗口滚动压缩到同一状态预算，保留展示历史与既有归档。 */
  public RuntimeFillSealedPortfolioSnapshotV1 recompact(int retainedStatesPerLane) {
    if (retainedStatesPerLane < 1) {
      throw new IllegalArgumentException("retainedStatesPerLane must be positive");
    }
    TreeMap<String, RuntimeFillSealedSnapshotV1> compacted =
        new TreeMap<String, RuntimeFillSealedSnapshotV1>();
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : markets.entrySet()) {
      compacted.put(entry.getKey(), entry.getValue().recompact(retainedStatesPerLane));
    }
    return new RuntimeFillSealedPortfolioSnapshotV1(primaryInstrumentId, compacted);
  }

  public String primaryInstrumentId() {
    return primaryInstrumentId;
  }

  public RuntimeFillSealedSnapshotV1 primary() {
    return markets.get(primaryInstrumentId);
  }

  public List<String> instrumentIds() {
    return instrumentIds;
  }

  public Map<String, RuntimeFillSealedSnapshotV1> markets() {
    return markets;
  }

  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeFillSealedPortfolioSnapshotV1)) {
      return false;
    }
    RuntimeFillSealedPortfolioSnapshotV1 that = (RuntimeFillSealedPortfolioSnapshotV1) other;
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

  private static void requireSharedClockAndPolicy(
      String instrumentId,
      RuntimeFillSealedSnapshotV1 fills,
      String expectedGenerationId,
      long expectedInitialDay,
      long expectedInitialTick,
      long expectedCurrentDay,
      long expectedCurrentTick,
      FillImpactTransitionPolicyV1 expectedPolicy) {
    FillStagedCommitMarketStateV1 initial = fills.initialMarketState();
    FillStagedCommitMarketStateV1 current = fills.currentMarketState();
    if (!expectedGenerationId.equals(initial.snapshot().generationId())
        || initial.snapshot().dayId() != expectedInitialDay
        || initial.snapshot().tick() != expectedInitialTick
        || current.snapshot().dayId() != expectedCurrentDay
        || current.snapshot().tick() != expectedCurrentTick
        || !expectedPolicy.equals(fills.impactTransitionPolicy())) {
      throw new IllegalArgumentException(
          "sealed fill lane clock, generation, or policy differs from the portfolio baseline: "
              + instrumentId);
    }
  }

  private static String computeHash(RuntimeFillSealedPortfolioSnapshotV1 snapshot) {
    List<String> fields = new ArrayList<String>();
    fields.add(snapshot.primaryInstrumentId);
    fields.add(snapshot.impactTransitionPolicy.policyHash());
    fields.add(Integer.toString(snapshot.markets.size()));
    for (Map.Entry<String, RuntimeFillSealedSnapshotV1> entry : snapshot.markets.entrySet()) {
      fields.add(entry.getKey());
      fields.add(entry.getValue().stateHash());
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }
}
