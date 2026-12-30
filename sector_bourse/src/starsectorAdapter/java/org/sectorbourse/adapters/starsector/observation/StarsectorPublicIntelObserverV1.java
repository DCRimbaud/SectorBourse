/*
 * 职责：从原版 Intel 管理器中提取带明确目标市场的远征、封锁和占领行动为公开事件观察。
 * 输入/输出：SectorAPI 的 Intel 列表输出未投影来源哈希的 GamePublicEventObservation。
 * 边界：只读取公开 getter 与已知结构化 Intel 类型，不解析新闻标题、UI 文案或图标，不修改 Intel。
 * 失败语义：管理器或单个 Intel 字段读取失败时跳过该项，不阻断其他公开信号来源。
 * 线程/生命周期：只允许战役主线程调用；输出不持有游戏对象，可安全交给 Rust 投影。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.group.FGAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FGBlockadeAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.util.CountingMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.log4j.Logger;

/** 原版 Intel 的结构化公开信号观察器。 */
class StarsectorPublicIntelObserverV1 {
  private static final Logger LOG = Logger.getLogger(StarsectorPublicIntelObserverV1.class);

  /** 读取当前仍然活动的目标市场行动；已完成、已失败或仅处于返航阶段的条目跳过。 */
  List<GamePublicEventObservation> observe(SectorAPI sector) {
    IntelManagerAPI manager = sector.getIntelManager();
    if (manager == null) {
      return Collections.emptyList();
    }
    List<GamePublicEventObservation> output = new ArrayList<GamePublicEventObservation>();
    // IntelManager 的 ObjectRepository 按实际类及父类/接口建立索引；分别查询两个目标基类即可，
    // 不扫描包含大量历史任务、勘测和事件报告的完整 Intel 列表，避免长局随历史条目增长而变慢。
    collect(manager, FleetGroupIntel.class, output);
    collect(manager, PunitiveExpeditionIntel.class, output);
    return Collections.unmodifiableList(output);
  }

  private static void collect(
      IntelManagerAPI manager,
      Class<? extends IntelInfoPlugin> type,
      List<GamePublicEventObservation> output) {
    List<IntelInfoPlugin> intel;
    try {
      intel = manager.getIntel(type);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("Sector Bourse skipped an unreadable Intel class index: " + type.getName(), failure);
      return;
    }
    if (intel == null || intel.isEmpty()) {
      return;
    }
    for (IntelInfoPlugin entry : intel) {
      if (entry == null || entry.isEnded() || entry.isHidden()) {
        continue;
      }
      try {
        if (entry instanceof PunitiveExpeditionIntel) {
          addPunitiveObservation(output, (PunitiveExpeditionIntel) entry);
        } else if (entry instanceof FleetGroupIntel) {
          addFleetGroupObservation(output, (FleetGroupIntel) entry);
        }
      } catch (RuntimeException | LinkageError failure) {
        LOG.warn("Sector Bourse skipped an unreadable fleet Intel entry.", failure);
      }
    }
  }

  private static void addPunitiveObservation(
      List<GamePublicEventObservation> output, PunitiveExpeditionIntel intel) {
    if (intel.getOutcome() != null || intel.getTarget() == null) {
      return;
    }
    String marketId = optional(intel.getTarget().getId());
    if (marketId.isEmpty()) {
      return;
    }
    String identity = optional(intel.getRouteSourceId());
    if (identity.isEmpty()) {
      identity =
          intel.getClass().getSimpleName()
              + ":"
              + optional(intel.getGoal() == null ? "" : intel.getGoal().name())
              + ":"
              + visibleTimestamp(intel);
    }
    String stage = "stage_" + Math.max(0, intel.getCurrentStage());
    output.add(
        new GamePublicEventObservation(
            "intel_invasion_punitive",
            "intel_punitive:" + identity + ":" + marketId,
            stage,
            marketId,
            "",
            Collections.<String>emptyList()));
  }

  private static void addFleetGroupObservation(
      List<GamePublicEventObservation> output, FleetGroupIntel intel) {
    if (intel.isAborted() || intel.isFailed() || intel.isSucceeded()) {
      return;
    }
    if (intel.isCurrent(GenericRaidFGI.RETURN_ACTION)) {
      return;
    }
    Set<String> marketIds = new LinkedHashSet<String>();
    boolean takeover =
        intel.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("takeover");
    boolean blockade = false;
    boolean raid = false;
    List<FGAction> actions = intel.getActions();
    if (actions != null) {
      for (FGAction action : actions) {
        if (action == null) {
          continue;
        }
        if (action instanceof FGBlockadeAction) {
          blockade = true;
          FGBlockadeAction blockadeAction = (FGBlockadeAction) action;
          FGBlockadeAction.FGBlockadeParams params = blockadeAction.getParams();
          if (params != null && params.specificMarket != null) {
            addMarketId(marketIds, params.specificMarket);
          }
          SectorEntityToken primary = blockadeAction.getPrimary();
          if (primary != null) {
            addMarketId(marketIds, primary.getMarket());
          }
        } else if (action instanceof FGRaidAction) {
          raid = true;
          FGRaidAction raidAction = (FGRaidAction) action;
          FGRaidAction.FGRaidParams params = raidAction.getParams();
          if (params != null && params.allowedTargets != null) {
            for (MarketAPI market : params.allowedTargets) {
              addMarketId(marketIds, market);
            }
          }
          if (marketIds.isEmpty()) {
            CountingMap<MarketAPI> raidCount = raidAction.getRaidCount();
            if (raidCount != null) {
              for (MarketAPI market : raidCount.keySet()) {
                addMarketId(marketIds, market);
              }
            }
          }
        }
      }
    }
    if (marketIds.isEmpty()) {
      return;
    }
    String eventType = fleetGroupEventType(takeover, blockade, raid);
    String identity = "";
    if (intel instanceof GenericRaidFGI) {
      GenericRaidFGI.GenericRaidParams params = ((GenericRaidFGI) intel).getParams();
      if (params != null) {
        identity = optional(params.memoryKey);
      }
    }
    if (identity.isEmpty()) {
      String factionId = intel.getFaction() == null ? "" : optional(intel.getFaction().getId());
      identity = intel.getClass().getSimpleName() + ":" + factionId + ":" + visibleTimestamp(intel);
    }
    FGAction current = intel.getCurrentAction();
    String stage =
        current != null && current.getId() != null
            ? optional(current.getId()).toLowerCase(Locale.ROOT)
            : intel.isSpawning() ? "spawning" : "active";
    for (String marketId : marketIds) {
      output.add(
          new GamePublicEventObservation(
              eventType,
              "intel_fleet_group:" + identity + ":" + marketId,
              stage,
              marketId,
              "",
              Collections.<String>emptyList()));
    }
  }

  private static void addMarketId(Set<String> output, MarketAPI market) {
    if (market == null) {
      return;
    }
    String id = optional(market.getId());
    if (!id.isEmpty()) {
      output.add(id);
    }
  }

  private static long visibleTimestamp(IntelInfoPlugin intel) {
    Long timestamp = intel.getPlayerVisibleTimestamp();
    return timestamp == null ? 0L : timestamp.longValue();
  }

  private static String optional(String value) {
    return value == null ? "" : value.trim();
  }

  /** 将结构化的行动类型映射为 Rust 已识别的入侵类事件名，供纯逻辑测试固定语义。 */
  static String fleetGroupEventType(boolean takeover, boolean blockade, boolean raid) {
    if (takeover) {
      return "intel_invasion_takeover";
    }
    if (blockade) {
      return "intel_invasion_blockade";
    }
    return raid ? "intel_invasion_raid" : "intel_invasion_expedition";
  }
}
