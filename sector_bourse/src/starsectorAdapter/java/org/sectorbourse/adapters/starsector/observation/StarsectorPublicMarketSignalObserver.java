/*
 * 职责：在战役主线程读取 CampaignEventManager 的 ongoing 事件，并冻结可公开验证的结构化字段和价格更新。
 * 输入输出：输入为 SectorAPI；输出为按事件类型、实例、阶段、目标市场和商品稳定排序的不可变观察。
 * 边界：只使用 CampaignEventPlugin 的公开 getter；不依赖第三方私有类型，不读取 Intel 或 UI 文本。
 * 失败语义：事件管理器、单个事件或其可选字段读取失败时跳过该事件；经济快照和其他事件继续可用。
 * 线程/生命周期：调用方必须在游戏主线程执行；返回对象不持有 MarketAPI、FactionAPI 或事件插件引用。
 */

package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.events.CampaignEventManagerAPI;
import com.fs.starfarer.api.campaign.events.CampaignEventPlugin;
import com.fs.starfarer.api.campaign.events.CampaignEventTarget;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import org.apache.log4j.Logger;

/** 从公共战役事件 API 捕获结构化公开信号的只读观察器。 */
public final class StarsectorPublicMarketSignalObserver {
  private static final Logger LOG = Global.getLogger(StarsectorPublicMarketSignalObserver.class);
  private final GameObservationSourceProjectionV1 sourceProjection;
  private final StarsectorPublicIntelObserverV1 intelObserver;

  /** 使用默认 ABI138 批量来源投影创建观察器。 */
  public StarsectorPublicMarketSignalObserver() {
    this(new GameObservationSourceProjectionV1(), new StarsectorPublicIntelObserverV1());
  }

  StarsectorPublicMarketSignalObserver(GameObservationSourceProjectionV1 sourceProjection) {
    this(sourceProjection, new StarsectorPublicIntelObserverV1());
  }

  StarsectorPublicMarketSignalObserver(
      GameObservationSourceProjectionV1 sourceProjection,
      StarsectorPublicIntelObserverV1 intelObserver) {
    this.sourceProjection = Objects.requireNonNull(sourceProjection, "sourceProjection");
    this.intelObserver = Objects.requireNonNull(intelObserver, "intelObserver");
  }

  private static final Comparator<GamePublicEventObservation> EVENT_ORDER =
      new Comparator<GamePublicEventObservation>() {
        @Override
        public int compare(GamePublicEventObservation left, GamePublicEventObservation right) {
          int comparison = left.eventType().compareTo(right.eventType());
          if (comparison != 0) {
            return comparison;
          }
          comparison = left.eventId().compareTo(right.eventId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = left.stage().compareTo(right.stage());
          if (comparison != 0) {
            return comparison;
          }
          comparison = left.marketId().compareTo(right.marketId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = left.factionId().compareTo(right.factionId());
          if (comparison != 0) {
            return comparison;
          }
          comparison = compareTextLists(left.relatedCommodityIds(), right.relatedCommodityIds());
          if (comparison != 0) {
            return comparison;
          }
          return comparePriceUpdates(left.priceUpdates(), right.priceUpdates());
        }
      };

  /**
   * 读取当前 ongoing 事件。
   *
   * <p>事件管理器不可用、返回空集合或单个事件字段损坏时都返回可用部分，不向调用方抛出运行时事件异常。
   *
   * @param sector 当前战役 SectorAPI
   * @return 稳定排序的不可变事件观察列表
   */
  public List<GamePublicEventObservation> observe(SectorAPI sector) {
    Objects.requireNonNull(sector, "sector");
    CampaignEventManagerAPI manager;
    try {
      manager = sector.getEventManager();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "Sector Bourse skipped campaign events because the manager is unavailable.", failure);
      return Collections.emptyList();
    }
    if (manager == null) {
      return Collections.emptyList();
    }
    List<CampaignEventPlugin> source;
    try {
      source = manager.getOngoingEvents();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "Sector Bourse skipped campaign events because ongoing events are unreadable.", failure);
      return Collections.emptyList();
    }
    if (source == null || source.isEmpty()) {
      return Collections.emptyList();
    }

    List<PendingEventV1> pending = new ArrayList<PendingEventV1>(source.size());
    for (CampaignEventPlugin event : source) {
      if (event == null) {
        continue;
      }
      try {
        pending.addAll(observeEvent(event));
      } catch (RuntimeException | LinkageError failure) {
        // 单个第三方事件插件损坏不应阻断经济快照和本模组自己的事件处理。
        LOG.warn("Sector Bourse skipped an unreadable public campaign event.", failure);
      }
    }
    List<GamePublicEventObservation> intelObservations;
    try {
      intelObservations = intelObserver.observe(sector);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "Sector Bourse skipped Intel observations because the manager is unreadable.", failure);
      intelObservations = Collections.emptyList();
    }
    // 原版战役事件与 Intel 可能描述同一场远征；已有战役事件的同一目标市场不再重复发新闻，
    // 但不抑制其他市场或没有战役事件的独立 Intel 行动，避免双来源把同一事件叠加两次。
    Set<String> managedEventMarkets = new HashSet<String>();
    for (PendingEventV1 event : pending) {
      if (event.marketId.isEmpty() || !isMarketMovingEvent(event.eventType)) {
        continue;
      }
      String normalized = normalizedMarketId(event.marketId);
      if (!normalized.isEmpty()) {
        managedEventMarkets.add(normalized);
      }
    }
    List<GamePublicEventObservation> additional = new ArrayList<GamePublicEventObservation>();
    for (GamePublicEventObservation observation : intelObservations) {
      if (observation == null) {
        continue;
      }
      if (!observation.marketId().isEmpty()
          && managedEventMarkets.contains(observation.marketId())) {
        continue;
      }
      additional.add(observation);
    }
    return materialize(pending, additional);
  }

  private List<GamePublicEventObservation> materialize(
      List<PendingEventV1> pending, List<GamePublicEventObservation> additional) {
    List<GamePriceUpdateObservation> unresolved = new ArrayList<GamePriceUpdateObservation>();
    for (PendingEventV1 event : pending) {
      unresolved.addAll(event.priceUpdates);
    }
    List<GamePriceUpdateObservation> resolved =
        new ArrayList<GamePriceUpdateObservation>(unresolved.size());
    if (!unresolved.isEmpty()) {
      List<String> sourceHashes = sourceProjection.projectPriceUpdates(unresolved);
      if (sourceHashes.size() != unresolved.size()) {
        throw new IllegalStateException("price update source projection count differs");
      }
      for (int index = 0; index < unresolved.size(); index++) {
        resolved.add(unresolved.get(index).withProjectedSourceHash(sourceHashes.get(index)));
      }
    }
    List<GamePublicEventObservation> unprojected =
        new ArrayList<GamePublicEventObservation>(pending.size() + additional.size());
    int cursor = 0;
    for (PendingEventV1 event : pending) {
      List<GamePriceUpdateObservation> eventUpdates =
          new ArrayList<GamePriceUpdateObservation>(event.priceUpdates.size());
      for (int index = 0; index < event.priceUpdates.size(); index++) {
        eventUpdates.add(resolved.get(cursor++));
      }
      unprojected.add(
          new GamePublicEventObservation(
              event.eventType,
              event.eventId,
              event.stage,
              event.marketId,
              event.factionId,
              event.relatedCommodityIds,
              eventUpdates));
    }
    unprojected.addAll(additional);
    if (unprojected.isEmpty()) {
      return Collections.emptyList();
    }
    List<String> sourceHashes = sourceProjection.projectEvents(unprojected);
    if (sourceHashes.size() != unprojected.size()) {
      throw new IllegalStateException("public event source projection count differs");
    }
    List<GamePublicEventObservation> result =
        new ArrayList<GamePublicEventObservation>(unprojected.size());
    for (int index = 0; index < unprojected.size(); index++) {
      result.add(unprojected.get(index).withProjectedSourceHash(sourceHashes.get(index)));
    }
    Collections.sort(result, EVENT_ORDER);
    return Collections.unmodifiableList(result);
  }

  private static boolean isMarketMovingEvent(String eventType) {
    String value = eventType == null ? "" : eventType.toLowerCase(java.util.Locale.ROOT);
    for (String token :
        new String[] {
          "hostility",
          "war",
          "blockade",
          "attack",
          "bombard",
          "raid",
          "interdiction",
          "conflict",
          "invasion",
          "colony_lost",
          "colony_established"
        }) {
      if (value.contains(token)) {
        return true;
      }
    }
    return false;
  }

  private static String normalizedMarketId(String marketId) {
    String normalized = StarsectorStableIdentityV1.marketId(marketId);
    return normalized == null ? "" : normalized;
  }

  /**
   * 读取并按来源哈希建立稳定且去重的索引。
   *
   * @param sector 当前战役 SectorAPI
   * @return 以 sourceHash 为键的不可变有序映射
   */
  public Map<String, GamePublicEventObservation> observeBySourceHash(SectorAPI sector) {
    List<GamePublicEventObservation> observations = observe(sector);
    Map<String, GamePublicEventObservation> result =
        new LinkedHashMap<String, GamePublicEventObservation>();
    for (GamePublicEventObservation observation : observations) {
      if (!result.containsKey(observation.sourceHash())) {
        result.put(observation.sourceHash(), observation);
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static List<PendingEventV1> observeEvent(CampaignEventPlugin event) {
    String eventType = requiredText(event.getEventType(), "eventType");
    String eventId = requiredText(event.getId(), "eventId");
    String stage = stageHint(event);
    String targetMarketId = "";
    String targetFactionId = "";
    CampaignEventTarget target = event.getEventTarget();
    if (target != null) {
      MarketAPI market = target.getMarket();
      if (market != null) {
        targetMarketId = optionalText(market.getId());
        targetFactionId = optionalText(market.getFactionId());
      }
      if (targetFactionId.isEmpty()) {
        FactionAPI faction = target.getFaction();
        if (faction != null) {
          targetFactionId = optionalText(faction.getId());
        }
      }
    }

    Set<String> eventCommodityIds = new LinkedHashSet<String>();
    List<String> relatedCommodities = event.getRelatedCommodities();
    if (relatedCommodities != null) {
      eventCommodityIds.addAll(relatedCommodities);
    }
    Map<String, MarketUpdate> marketUpdates = new TreeMap<String, MarketUpdate>();
    Set<String> unaddressedCommodityIds = new LinkedHashSet<String>(eventCommodityIds);
    List<CampaignEventPlugin.PriceUpdatePlugin> priceUpdates = event.getPriceUpdates();
    if (priceUpdates != null) {
      for (CampaignEventPlugin.PriceUpdatePlugin update : priceUpdates) {
        if (update == null) {
          continue;
        }
        MarketAPI updateMarket = update.getMarket();
        String updateMarketId = updateMarket == null ? "" : optionalText(updateMarket.getId());
        if (!targetMarketId.isEmpty()
            && !updateMarketId.isEmpty()
            && !targetMarketId.equals(updateMarketId)) {
          continue;
        }
        String effectiveMarketId = targetMarketId.isEmpty() ? updateMarketId : targetMarketId;
        String effectiveFactionId =
            targetFactionId.isEmpty() && updateMarket != null
                ? optionalText(updateMarket.getFactionId())
                : targetFactionId;
        CommodityOnMarketAPI commodity = update.getCommodity();
        String updateCommodityId = commodity == null ? "" : optionalText(commodity.getId());
        if (effectiveMarketId.isEmpty()) {
          if (!updateCommodityId.isEmpty()) {
            unaddressedCommodityIds.add(updateCommodityId);
          }
          continue;
        }
        MarketUpdate marketUpdate = marketUpdates.get(effectiveMarketId);
        if (marketUpdate == null) {
          marketUpdate = new MarketUpdate(effectiveFactionId);
          marketUpdates.put(effectiveMarketId, marketUpdate);
        } else if (marketUpdate.factionId.isEmpty() && !effectiveFactionId.isEmpty()) {
          marketUpdate.factionId = effectiveFactionId;
        }
        if (!updateCommodityId.isEmpty()) {
          marketUpdate.commodityIds.add(updateCommodityId);
        }
        GamePriceUpdateObservation priceUpdate =
            observePriceUpdate(update, effectiveMarketId, updateCommodityId);
        if (priceUpdate != null) {
          marketUpdate.priceUpdates.add(priceUpdate);
        }
      }
    }

    if (!targetMarketId.isEmpty()) {
      MarketUpdate targetUpdate = marketUpdates.get(targetMarketId);
      Set<String> commodityIds = new LinkedHashSet<String>(eventCommodityIds);
      String resolvedFactionId = targetFactionId;
      if (targetUpdate != null) {
        commodityIds.addAll(targetUpdate.commodityIds);
        if (resolvedFactionId.isEmpty()) {
          resolvedFactionId = targetUpdate.factionId;
        }
      }
      return Collections.singletonList(
          new PendingEventV1(
              eventType,
              eventId,
              stage,
              targetMarketId,
              resolvedFactionId,
              commodityIds,
              targetUpdate == null
                  ? Collections.<GamePriceUpdateObservation>emptyList()
                  : targetUpdate.priceUpdates));
    }

    if (!marketUpdates.isEmpty()) {
      List<PendingEventV1> result = new ArrayList<PendingEventV1>(marketUpdates.size());
      for (Map.Entry<String, MarketUpdate> entry : marketUpdates.entrySet()) {
        Set<String> commodityIds = new LinkedHashSet<String>(eventCommodityIds);
        commodityIds.addAll(entry.getValue().commodityIds);
        result.add(
            new PendingEventV1(
                eventType,
                eventId,
                stage,
                entry.getKey(),
                entry.getValue().factionId,
                commodityIds,
                entry.getValue().priceUpdates));
      }
      return result;
    }

    return Collections.singletonList(
        new PendingEventV1(
            eventType,
            eventId,
            stage,
            "",
            targetFactionId,
            unaddressedCommodityIds,
            Collections.<GamePriceUpdateObservation>emptyList()));
  }

  private static String stageHint(CampaignEventPlugin event) {
    // 公开 CampaignEventPlugin 没有当前阶段 getter；只保留 API 提供的结构化阶段线索。
    String likely = optionalText(event.getStageIdForLikely());
    if (!likely.isEmpty()) {
      return likely;
    }
    return optionalText(event.getStageIdForPossible());
  }

  private static String requiredText(String value, String label) {
    Objects.requireNonNull(value, label);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return trimmed;
  }

  private static String optionalText(String value) {
    return value == null ? "" : value.trim();
  }

  private static int compareTextLists(List<String> left, List<String> right) {
    int size = Math.min(left.size(), right.size());
    for (int index = 0; index < size; index++) {
      int comparison = left.get(index).compareTo(right.get(index));
      if (comparison != 0) {
        return comparison;
      }
    }
    return Integer.compare(left.size(), right.size());
  }

  private static int comparePriceUpdates(
      List<GamePriceUpdateObservation> left, List<GamePriceUpdateObservation> right) {
    int size = Math.min(left.size(), right.size());
    for (int index = 0; index < size; index++) {
      GamePriceUpdateObservation leftUpdate = left.get(index);
      GamePriceUpdateObservation rightUpdate = right.get(index);
      int comparison = leftUpdate.commodityId().compareTo(rightUpdate.commodityId());
      if (comparison != 0) {
        return comparison;
      }
      comparison = Long.compare(leftUpdate.timestamp(), rightUpdate.timestamp());
      if (comparison != 0) {
        return comparison;
      }
      comparison = leftUpdate.sourceHash().compareTo(rightUpdate.sourceHash());
      if (comparison != 0) {
        return comparison;
      }
    }
    return Integer.compare(left.size(), right.size());
  }

  private static GamePriceUpdateObservation observePriceUpdate(
      CampaignEventPlugin.PriceUpdatePlugin update, String marketId, String commodityId) {
    if (marketId.isEmpty() || commodityId.isEmpty()) {
      return null;
    }
    try {
      return new GamePriceUpdateObservation(
          marketId,
          commodityId,
          priceState(update.getType()),
          optionalFixed4(update.getSupplyPrice()),
          optionalFixed4(update.getDemandPrice()),
          optionalFixed4(update.getDemand()),
          optionalFixed4(update.getAvailable()),
          Math.max(0L, update.getTimestamp()));
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static GamePriceUpdateObservation.StateV1 priceState(
      CampaignEventPlugin.PriceUpdatePlugin.PriceType type) {
    if (type == null) {
      return GamePriceUpdateObservation.StateV1.UNKNOWN;
    }
    switch (type) {
      case CHEAP:
        return GamePriceUpdateObservation.StateV1.CHEAP;
      case EXPENSIVE:
        return GamePriceUpdateObservation.StateV1.EXPENSIVE;
      case NORMAL:
        return GamePriceUpdateObservation.StateV1.NORMAL;
      default:
        return GamePriceUpdateObservation.StateV1.UNKNOWN;
    }
  }

  private static OptionalLong optionalFixed4(float value) {
    if (!Float.isFinite(value) || value < 0f) {
      return OptionalLong.empty();
    }
    double scaled = (double) value * 10_000.0d;
    if (scaled > (double) Long.MAX_VALUE) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(Math.round(scaled));
  }

  private static final class PendingEventV1 {
    private final String eventType;
    private final String eventId;
    private final String stage;
    private final String marketId;
    private final String factionId;
    private final Set<String> relatedCommodityIds;
    private final List<GamePriceUpdateObservation> priceUpdates;

    private PendingEventV1(
        String eventType,
        String eventId,
        String stage,
        String marketId,
        String factionId,
        Set<String> relatedCommodityIds,
        List<GamePriceUpdateObservation> priceUpdates) {
      this.eventType = eventType;
      this.eventId = eventId;
      this.stage = stage;
      this.marketId = marketId;
      this.factionId = factionId;
      this.relatedCommodityIds =
          Collections.unmodifiableSet(
              new LinkedHashSet<String>(
                  Objects.requireNonNull(relatedCommodityIds, "relatedCommodityIds")));
      this.priceUpdates =
          Collections.unmodifiableList(
              new ArrayList<GamePriceUpdateObservation>(
                  Objects.requireNonNull(priceUpdates, "priceUpdates")));
    }
  }

  private static final class MarketUpdate {
    private String factionId;
    private final Set<String> commodityIds = new LinkedHashSet<String>();
    private final List<GamePriceUpdateObservation> priceUpdates =
        new ArrayList<GamePriceUpdateObservation>();

    private MarketUpdate(String factionId) {
      this.factionId = factionId;
    }
  }
}
