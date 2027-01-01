/*
 * 职责：从原版 Intel 管理器中提取带明确目标市场的远征、封锁和占领行动为公开事件观察。
 * 输入/输出：SectorAPI 的 Intel 列表输出未投影来源哈希的 GamePublicEventObservation。
 * 边界：只读取公开 getter 与已知结构化 Intel 类型，不解析新闻标题、UI 文案或图标，不修改 Intel。
 * 失败语义：管理器或单个 Intel 字段读取失败时跳过该项，不阻断其他公开信号来源。
 * 线程/生命周期：只允许战役主线程调用；输出不持有游戏对象，可安全交给 Rust 投影。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.FactionHostilityIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCellsIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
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
    collect(manager, FactionHostilityIntel.class, output);
    collect(manager, PirateBaseIntel.class, output);
    collect(manager, LuddicPathBaseIntel.class, output);
    collect(manager, LuddicPathCellsIntel.class, output);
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
        } else if (entry instanceof FactionHostilityIntel) {
          addFactionHostilityObservations(output, (FactionHostilityIntel) entry);
        } else if (entry instanceof PirateBaseIntel) {
          addPirateBaseObservations(output, (PirateBaseIntel) entry);
        } else if (entry instanceof LuddicPathCellsIntel) {
          addLuddicPathCellsObservation(output, (LuddicPathCellsIntel) entry);
        } else if (entry instanceof LuddicPathBaseIntel) {
          addLuddicPathBaseObservation(output, (LuddicPathBaseIntel) entry);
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
    String factionId = factionId(intel.getFaction());
    output.add(
        new GamePublicEventObservation(
            "intel_invasion_punitive",
            "intel_punitive:" + identity + ":" + marketId,
            stage,
            marketId,
            factionId,
            Collections.<String>emptyList()));
  }

  /** 原版势力敌对 Intel 同时给两个当事势力各发一条市场范围敌对观察。 */
  private static void addFactionHostilityObservations(
      List<GamePublicEventObservation> output, FactionHostilityIntel intel) {
    String first = factionId(intel.getOne());
    String second = factionId(intel.getTwo());
    if (first.isEmpty() && second.isEmpty()) {
      return;
    }
    String baseId =
        "intel_faction_hostility:" + first + ":" + second + ":" + visibleTimestamp(intel);
    addFactionHostilitySide(output, baseId, first);
    if (!second.equals(first)) {
      addFactionHostilitySide(output, baseId, second);
    }
  }

  private static void addFactionHostilitySide(
      List<GamePublicEventObservation> output, String baseId, String faction) {
    if (faction.isEmpty()) {
      return;
    }
    output.add(
        new GamePublicEventObservation(
            "intel_faction_hostility",
            baseId + ":" + faction,
            "active",
            "",
            faction,
            Collections.<String>emptyList()));
  }

  /** 原版海盗基地 Intel 的直接经济影响面是其所在星系的可交易市场。 */
  private static void addPirateBaseObservations(
      List<GamePublicEventObservation> output, PirateBaseIntel intel) {
    StarSystemAPI system = intel.getSystem();
    if (system == null) {
      return;
    }
    String baseId = optional(system.getId());
    if (intel.getEntity() != null && !optional(intel.getEntity().getId()).isEmpty()) {
      baseId = optional(intel.getEntity().getId());
    }
    if (baseId.isEmpty()) {
      return;
    }
    String faction = factionId(intel.getFactionForUIColors());
    String stage =
        intel.getTier() == null ? "active" : intel.getTier().name().toLowerCase(Locale.ROOT);
    Set<String> marketIds = new LinkedHashSet<String>();
    List<MarketAPI> affected = intel.getAffectedMarkets(system);
    if (affected != null) {
      for (MarketAPI market : affected) {
        addMarketId(marketIds, market);
      }
    }
    for (String marketId : marketIds) {
      output.add(
          new GamePublicEventObservation(
              "intel_pirate_activity",
              "intel_pirate:" + baseId + ":" + marketId,
              stage,
              marketId,
              faction,
              Collections.<String>emptyList()));
    }
  }

  /** 原版卢德细胞 Intel 直接附着于被渗透市场；潜伏与爆发阶段分开成两条稳定事实。 */
  private static void addLuddicPathCellsObservation(
      List<GamePublicEventObservation> output, LuddicPathCellsIntel intel) {
    MarketAPI market = intel.getMarket();
    if (market == null) {
      return;
    }
    String marketId = optional(market.getId());
    if (marketId.isEmpty()) {
      return;
    }
    String identity = optional(intel.getRouteSourceId());
    if (identity.isEmpty()) {
      identity = marketId;
    }
    String stage = intel.isSleeper() ? "sleeper" : "active";
    output.add(
        new GamePublicEventObservation(
            "intel_luddic_path_cells",
            "intel_luddic_cells:" + identity + ":" + marketId + ":" + stage,
            stage,
            marketId,
            factionId(intel.getFactionForUIColors()),
            Collections.<String>emptyList()));
  }

  /** 原版卢德基地 Intel 映射到基地所在或直接关联的市场；隐藏基地已由 collect 过滤。 */
  private static void addLuddicPathBaseObservation(
      List<GamePublicEventObservation> output, LuddicPathBaseIntel intel) {
    MarketAPI market = intel.getMarket();
    if (market == null) {
      return;
    }
    String marketId = optional(market.getId());
    if (marketId.isEmpty()) {
      return;
    }
    String stage = intel.isLarge() ? "large" : "active";
    output.add(
        new GamePublicEventObservation(
            "intel_luddic_path_activity",
            "intel_luddic_base:" + marketId + ":" + visibleTimestamp(intel) + ":" + stage,
            stage,
            marketId,
            factionId(intel.getFactionForUIColors()),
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
    String factionId = factionId(intel.getFaction());
    String identity = "";
    if (intel instanceof GenericRaidFGI) {
      GenericRaidFGI.GenericRaidParams params = ((GenericRaidFGI) intel).getParams();
      if (params != null) {
        identity = optional(params.memoryKey);
      }
    }
    if (identity.isEmpty()) {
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
              factionId,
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

  private static String factionId(FactionAPI faction) {
    return faction == null ? "" : optional(faction.getId()).toLowerCase(Locale.ROOT);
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
