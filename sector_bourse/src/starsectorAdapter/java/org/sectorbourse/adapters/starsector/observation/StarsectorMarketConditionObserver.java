/*
 * 职责：在主线程读取 MarketAPI 条件实例，并冻结稳定 token、来源模组、相关商品和公开标签。
 * 边界：只使用 MarketConditionAPI、MarketConditionPlugin 与 MarketConditionSpecAPI 的公开 getter。
 * 失败语义：单个损坏条件跳过，不阻断市场、工业、商品或其他条件；condition 实例 token 缺失时 fail closed。
 * 线程/生命周期：仅供 Campaign 主线程调用，返回对象不持有 MarketAPI 或 plugin 引用。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionPlugin;
import com.fs.starfarer.api.characters.MarketConditionSpecAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.apache.log4j.Logger;

/** 把基础或 Mod 市场条件转换为不可变公开观察。 */
public final class StarsectorMarketConditionObserver {
  private static final Logger LOG = Logger.getLogger(StarsectorMarketConditionObserver.class);
  private final GameObservationSourceProjectionV1 sourceProjection;

  /** 使用默认 ABI138 批量来源投影创建观察器。 */
  public StarsectorMarketConditionObserver() {
    this(new GameObservationSourceProjectionV1());
  }

  StarsectorMarketConditionObserver(GameObservationSourceProjectionV1 sourceProjection) {
    this.sourceProjection = Objects.requireNonNull(sourceProjection, "sourceProjection");
  }

  /**
   * 读取一个市场的条件实例。
   *
   * @param market 当前主线程中的市场
   * @return 按条件 ID 和实例 token 排序的不可变列表
   */
  public List<GameMarketConditionObservation> observe(MarketAPI market) {
    List<GameMarketConditionObservation> captured = capture(market);
    if (captured.isEmpty()) {
      return captured;
    }
    List<String> sourceHashes = sourceProjection.projectConditions(captured);
    if (sourceHashes.size() != captured.size()) {
      throw new IllegalStateException("condition source projection count differs");
    }
    List<GameMarketConditionObservation> result =
        new ArrayList<GameMarketConditionObservation>(captured.size());
    for (int index = 0; index < captured.size(); index++) {
      result.add(captured.get(index).withProjectedSourceHash(sourceHashes.get(index)));
    }
    return Collections.unmodifiableList(result);
  }

  /** 在主线程读取未投影条件观察，供经济快照与其他来源一次批量投影。 */
  List<GameMarketConditionObservation> capture(MarketAPI market) {
    Objects.requireNonNull(market, "market");
    List<MarketConditionAPI> source = market.getConditions();
    if (source == null || source.isEmpty()) {
      return Collections.emptyList();
    }
    List<GameMarketConditionObservation> result =
        new ArrayList<GameMarketConditionObservation>(source.size());
    for (MarketConditionAPI condition : source) {
      if (condition == null) {
        continue;
      }
      try {
        result.add(observeOne(condition));
      } catch (RuntimeException | LinkageError failure) {
        // 一个第三方条件破坏公开字段时只跳过自身，其他市场证据继续发布。
        LOG.warn("SXB-OBS-CONDITION skipped unreadable market condition.", failure);
      }
    }
    result.sort(
        (left, right) -> {
          int comparison = left.conditionId().compareTo(right.conditionId());
          if (comparison != 0) {
            return comparison;
          }
          return left.instanceId().compareTo(right.instanceId());
        });
    return Collections.unmodifiableList(result);
  }

  private static GameMarketConditionObservation observeOne(MarketConditionAPI condition) {
    String conditionId = required(condition.getId(), "conditionId");
    String instanceId = required(condition.getIdForPluginModifications(), "instanceId");
    MarketConditionSpecAPI spec = condition.getSpec();
    String displayName =
        spec != null && spec.getName() != null && !spec.getName().trim().isEmpty()
            ? spec.getName()
            : condition.getName();
    ModSpecAPI sourceMod = spec == null ? null : spec.getSourceMod();
    String sourceModId =
        sourceMod == null
            ? StarsectorStableIdentityV1.CORE_SOURCE_MOD_ID
            : stableSourceMod(sourceMod.getId());
    List<String> tags =
        spec == null || spec.getTags() == null
            ? Collections.<String>emptyList()
            : new ArrayList<String>(spec.getTags());
    List<String> relatedCommodities = Collections.emptyList();
    MarketConditionPlugin plugin = condition.getPlugin();
    if (plugin != null) {
      List<String> sourceCommodities = plugin.getRelatedCommodities();
      if (sourceCommodities != null) {
        relatedCommodities = new ArrayList<String>(sourceCommodities);
      }
    }
    return new GameMarketConditionObservation(
        conditionId, instanceId, sourceModId, displayName, relatedCommodities, tags);
  }

  private static String stableSourceMod(String raw) {
    String stable = StarsectorStableIdentityV1.sourceModId(raw);
    return stable == null ? "unknown" : stable;
  }

  private static String required(String value, String field) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be blank");
    }
    return trimmed;
  }
}
