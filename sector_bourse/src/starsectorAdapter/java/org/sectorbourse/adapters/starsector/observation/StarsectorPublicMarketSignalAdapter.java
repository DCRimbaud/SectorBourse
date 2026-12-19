/*
 * 职责：把游戏经济快照、公司投影和结构化战役事件映射为按标的聚合的公开市场信号。
 * 输入输出：输入为不可变经济/公司/事件证据和当前游戏日，输出 instrumentId 到信号批次的只读映射。
 * 不变量：只使用已存在的结构化证据；同一市场的主要停产/事件会压过商品缺口信号，避免重复计价；
 * 角色方向由行业实际供给/需求商品决定，不按公司显示名或行业猜测。
 * 失败语义：缺失市场、缺失分类、缺失商品暴露或无法解析的 ID 只跳过对应候选，不发布伪造信号。
 * 线程/生命周期：纯函数，不读取游戏 API、不持有可变对象、不修改输入；调用方负责主线程读取和持久化。
 */

package org.sectorbourse.adapters.starsector.observation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionSourceV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 将公开游戏观察转换为确定性市场信号的纯适配器。 */
public final class StarsectorPublicMarketSignalAdapter {
  private static final long STABILITY_STRESS_THRESHOLD_MILLI = 5_000L;
  // 这些数值是来源贡献权重，不是统计置信度或发生概率；UI 不得显示为百分比。
  private static final long MARKET_STRESS_ATTENTION_PPM = 200_000L;
  private static final long MARKET_STRESS_LIQUIDITY_PPM = 150_000L;
  private static final long MARKET_STRESS_SOURCE_WEIGHT_PPM = 800_000L;
  private static final long INDUSTRY_ATTENTION_PPM = 300_000L;
  private static final long INDUSTRY_LIQUIDITY_PPM = 180_000L;
  private static final long INDUSTRY_SOURCE_WEIGHT_PPM = 900_000L;
  private static final long COMMODITY_ATTENTION_PPM = 180_000L;
  private static final long COMMODITY_LIQUIDITY_PPM = 80_000L;
  private static final long COMMODITY_SOURCE_WEIGHT_PPM = 780_000L;
  private static final long EVENT_ATTENTION_PPM = 280_000L;
  private static final long EVENT_LIQUIDITY_PPM = 120_000L;
  private static final long EVENT_SOURCE_WEIGHT_PPM = 720_000L;
  private static final long EVENT_ACTIVATION_PPM = 240_000L;
  private static final long CONDITION_ATTENTION_PPM = 320_000L;
  private static final long CONDITION_LIQUIDITY_PPM = 160_000L;
  private static final long CONDITION_SOURCE_WEIGHT_PPM = 850_000L;
  private static final String CONDITION_SOURCE_PREFIX = "sxb.condition.";
  private static final long MARKET_STRESS_PRESSURE_BPS = -20_000L;
  private static final long INDUSTRY_DISRUPTION_PRESSURE_BPS = -45_000L;
  private static final long COMMODITY_PRESSURE_BPS = 25_000L;
  private static final long EVENT_PRESSURE_BPS = -35_000L;
  private static final long CONDITION_MARKET_PRESSURE_BPS = 20_000L;

  /**
   * 映射公司公开信号。
   *
   * @param snapshot 当前主线程经济快照
   * @param projections 当前公司投影批次
   * @param currentDay 当前非负游戏日
   * @param eventObservations 当前结构化公开事件观察
   * @return 仅包含有真实证据的 instrumentId 信号批次，按 instrumentId 排序
   */
  public Map<String, PublicMarketSignalBatchV1> adapt(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Collection<GamePublicEventObservation> eventObservations) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(eventObservations, "eventObservations");
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }

    Map<String, GameMarketObservation> markets = indexMarkets(snapshot.markets());
    Map<String, GameIndustryObservation> industries = indexIndustries(snapshot.markets());
    Map<String, EconomySectorClassificationV1> classifications =
        indexClassifications(snapshot.classification().results());
    List<GamePublicEventObservation> events = sortedEvents(eventObservations);

    Map<String, PublicMarketSignalBatchV1> result =
        new TreeMap<String, PublicMarketSignalBatchV1>();
    for (EconomyCompanyProjectionV1 company : projections.companies()) {
      Map<String, PublicMarketSignalV1> signalsBySource =
          new LinkedHashMap<String, PublicMarketSignalV1>();
      addPerSourceSignals(
          signalsBySource, company, markets, industries, classifications, events, currentDay);
      if (signalsBySource.isEmpty()) {
        addCompanyIncomeSignal(signalsBySource, company, markets, currentDay);
      }
      if (!signalsBySource.isEmpty()) {
        List<PublicMarketSignalV1> signals =
            new ArrayList<PublicMarketSignalV1>(signalsBySource.values());
        result.put(
            company.instrument().instrumentSpec().instrumentId(),
            new PublicMarketSignalBatchV1(
                company.instrument().instrumentSpec().instrumentId(), signals));
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /**
   * 兼容以来源哈希索引事件调用方的重载。
   *
   * @param eventObservations 事件来源哈希到观察的映射
   * @return 与集合重载相同的确定性结果
   */
  public Map<String, PublicMarketSignalBatchV1> adapt(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Map<String, GamePublicEventObservation> eventObservations) {
    Objects.requireNonNull(eventObservations, "eventObservations");
    return adapt(snapshot, projections, currentDay, eventObservations.values());
  }

  private static void addCompanyIncomeSignal(
      Map<String, PublicMarketSignalV1> signals,
      EconomyCompanyProjectionV1 company,
      Map<String, GameMarketObservation> markets,
      long currentDay) {
    OptionalLong income = company.income().completeSumMinorUnits();
    if (!income.isPresent() || income.getAsLong() >= 0L) {
      return;
    }
    CompanyMarket first = firstCompanyMarket(company, markets);
    if (first == null) {
      return;
    }
    String sourceId =
        stableSourceId(
            "company-income",
            company.company().companyId(),
            first.market.marketId(),
            Optional.<String>empty());
    addSignal(
        signals,
        createSignal(
            PublicMarketSignalKindV1.MARKET_STRESS,
            sourceId,
            currentDay,
            first.market.marketId(),
            first.market.factionId(),
            Optional.<String>empty(),
            MARKET_STRESS_PRESSURE_BPS,
            MARKET_STRESS_ATTENTION_PPM,
            0L,
            MARKET_STRESS_LIQUIDITY_PPM,
            MARKET_STRESS_SOURCE_WEIGHT_PPM,
            3,
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty()));
  }

  private static void addPerSourceSignals(
      Map<String, PublicMarketSignalV1> signals,
      EconomyCompanyProjectionV1 company,
      Map<String, GameMarketObservation> markets,
      Map<String, GameIndustryObservation> industries,
      Map<String, EconomySectorClassificationV1> classifications,
      List<GamePublicEventObservation> events,
      long currentDay) {
    Set<String> primaryMarkets = new TreeSet<String>();

    // 第一阶段先确定每个市场是否已有更强的停产或事件证据；之后才允许商品缺口补充。
    for (EconomyCompanyProjectionSourceV1 source : company.sources()) {
      MarketIndustryContext context = context(source, markets, industries, classifications);
      if (context == null) {
        continue;
      }
      ConditionMatch condition = bestMatchingCondition(context, company);
      EventMatch event = bestMatchingEvent(context, company, events);
      boolean primaryEvidence = false;
      if (condition != null && condition.primaryImpact) {
        addConditionSignal(signals, context, condition, currentDay);
        primaryEvidence = true;
      } else if (isIndustryDisrupted(context.industry)) {
        addIndustrySignal(signals, context, currentDay);
        primaryEvidence = true;
      } else if (condition != null && (event == null || !event.primaryImpact)) {
        addConditionSignal(signals, context, condition, currentDay);
      } else if (event != null) {
        addEventSignal(signals, context, event, currentDay);
        primaryEvidence = event.primaryImpact;
      }
      if (primaryEvidence) {
        primaryMarkets.add(context.market.marketId());
      }
    }

    Map<String, CommodityAccumulator> commoditySignals =
        new TreeMap<String, CommodityAccumulator>();
    for (EconomyCompanyProjectionSourceV1 source : company.sources()) {
      MarketIndustryContext context = context(source, markets, industries, classifications);
      if (context == null || primaryMarkets.contains(context.market.marketId())) {
        continue;
      }
      if (isMarketStressed(context.market)) {
        addMarketStressSignal(signals, context.market, currentDay);
        primaryMarkets.add(context.market.marketId());
        continue;
      }
      if (context.industry == null) {
        continue;
      }
      for (GameCommodityObservation commodity : context.market.commodities()) {
        if (commodity.deficitUnits() <= 0 && commodity.excessUnits() <= 0) {
          continue;
        }
        String commodityId = normalizeStableId(commodity.id());
        if (commodityId.isEmpty()) {
          continue;
        }
        boolean deficit = commodity.deficitUnits() > 0;
        int direction = exposureDirection(company.role(), context.industry, commodityId, deficit);
        if (direction == 0) {
          continue;
        }
        String namespacedCommodityId = namespacedCommodityId(commodity);
        String key = marketCommodityKey(context.market.marketId(), namespacedCommodityId);
        CommodityAccumulator accumulator = commoditySignals.get(key);
        if (accumulator == null) {
          accumulator = new CommodityAccumulator(context.market, commodity, namespacedCommodityId);
          commoditySignals.put(key, accumulator);
        }
        accumulator.direction += direction;
      }
    }

    for (CommodityAccumulator accumulator : commoditySignals.values()) {
      if (accumulator.direction == 0) {
        continue;
      }
      PublicMarketSignalKindV1 kind =
          accumulator.commodity.deficitUnits() > 0
              ? PublicMarketSignalKindV1.COMMODITY_DEFICIT
              : PublicMarketSignalKindV1.COMMODITY_EXCESS;
      long pressure = accumulator.direction > 0 ? COMMODITY_PRESSURE_BPS : -COMMODITY_PRESSURE_BPS;
      String sourceId =
          stableSourceId(
              kind.name(),
              accumulator.commodity.sourceModId() + ":" + accumulator.commodity.id(),
              accumulator.market.marketId(),
              Optional.of(accumulator.commodityId));
      addSignal(
          signals,
          createSignal(
              kind,
              sourceId,
              currentDay,
              accumulator.market.marketId(),
              accumulator.market.factionId(),
              Optional.of(accumulator.commodityId),
              pressure,
              COMMODITY_ATTENTION_PPM,
              0L,
              COMMODITY_LIQUIDITY_PPM,
              COMMODITY_SOURCE_WEIGHT_PPM,
              2,
              Optional.<RatePpm>empty(),
              Optional.<RatePpm>empty(),
              Optional.<RateBps>empty()));
    }
  }

  private static ConditionMatch bestMatchingCondition(
      MarketIndustryContext context, EconomyCompanyProjectionV1 company) {
    ConditionMatch best = null;
    for (GameMarketConditionObservation condition : context.market.conditions()) {
      ConditionMatch candidate = matchCondition(context, company, condition);
      if (candidate == null) {
        continue;
      }
      if (best == null
          || candidate.priority > best.priority
          || (candidate.priority == best.priority
              && candidate.condition.sourceHash().compareTo(best.condition.sourceHash()) < 0)) {
        best = candidate;
      }
    }
    return best;
  }

  private static ConditionMatch matchCondition(
      MarketIndustryContext context,
      EconomyCompanyProjectionV1 company,
      GameMarketConditionObservation condition) {
    ConditionSemantic semantic = conditionSemantic(condition.conditionId());
    if (semantic == ConditionSemantic.MARKET_NEGATIVE
        || semantic == ConditionSemantic.MARKET_POSITIVE) {
      int direction = semantic == ConditionSemantic.MARKET_POSITIVE ? 1 : -1;
      PublicMarketSignalKindV1 kind =
          direction > 0
              ? PublicMarketSignalKindV1.MARKET_RECOVERY
              : PublicMarketSignalKindV1.MARKET_STRESS;
      return new ConditionMatch(condition, Optional.<String>empty(), direction, kind, true, 500);
    }

    if (context.industry == null) {
      return semantic == ConditionSemantic.UNKNOWN || semantic == ConditionSemantic.ATTENTION
          ? attentionCondition(condition, Optional.<String>empty())
          : null;
    }

    ConditionMatch attention = null;
    for (String rawCommodity : condition.relatedCommodityIds()) {
      String commodityId = normalizeStableId(rawCommodity);
      if (commodityId.isEmpty()) {
        continue;
      }
      Optional<CommodityMatch> resolvedCommodity = resolveCommodity(context.market, commodityId);
      if (!resolvedCommodity.isPresent()) {
        continue;
      }
      CommodityMatch commodity = resolvedCommodity.get();
      boolean exposed =
          containsNormalized(context.industry.supplyCommodityIds(), commodity.rawId)
              || containsNormalized(context.industry.supplyCommodityIds(), commodity.namespacedId)
              || containsNormalized(context.industry.demandCommodityIds(), commodity.rawId)
              || containsNormalized(context.industry.demandCommodityIds(), commodity.namespacedId);
      if (!exposed) {
        continue;
      }
      if (attention == null) {
        attention = attentionCondition(condition, Optional.of(commodity.namespacedId));
      }
      boolean shortage;
      if (semantic == ConditionSemantic.SHORTAGE || semantic == ConditionSemantic.MARKET_NEGATIVE) {
        shortage = true;
      } else if (semantic == ConditionSemantic.EXCESS) {
        shortage = false;
      } else if (commodity.commodity.deficitUnits() > 0) {
        shortage = true;
      } else if (commodity.commodity.excessUnits() > 0) {
        shortage = false;
      } else {
        continue;
      }
      int direction =
          exposureDirection(company.role(), context.industry, commodity.rawId, shortage);
      if (direction == 0) {
        continue;
      }
      return new ConditionMatch(
          condition,
          Optional.of(commodity.namespacedId),
          direction,
          shortage
              ? PublicMarketSignalKindV1.COMMODITY_DEFICIT
              : PublicMarketSignalKindV1.COMMODITY_EXCESS,
          true,
          450);
    }
    return attention;
  }

  private static ConditionMatch attentionCondition(
      GameMarketConditionObservation condition, Optional<String> commodityId) {
    return new ConditionMatch(
        condition,
        commodityId,
        0,
        PublicMarketSignalKindV1.CAMPAIGN_EVENT,
        false,
        commodityId.isPresent() ? 180 : 120);
  }

  private static EventMatch bestMatchingEvent(
      MarketIndustryContext context,
      EconomyCompanyProjectionV1 company,
      List<GamePublicEventObservation> events) {
    EventMatch best = null;
    for (GamePublicEventObservation event : events) {
      EventMatch candidate = matchEvent(context, company, event);
      if (candidate == null) {
        continue;
      }
      if (best == null
          || candidate.priority > best.priority
          || (candidate.priority == best.priority
              && candidate.event.sourceHash().compareTo(best.event.sourceHash()) < 0)) {
        best = candidate;
      }
    }
    return best;
  }

  private static EventMatch matchEvent(
      MarketIndustryContext context,
      EconomyCompanyProjectionV1 company,
      GamePublicEventObservation event) {
    String eventMarket = normalizeStableId(event.marketId());
    if (!eventMarket.isEmpty() && !eventMarket.equals(context.market.marketId())) {
      return null;
    }
    String eventFaction = normalizeStableId(event.factionId());
    if (!eventFaction.isEmpty()
        && !eventFaction.equals(company.company().factionId())
        && !(eventMarket.isEmpty() && eventFaction.equals(context.market.factionId()))) {
      return null;
    }
    if (eventMarket.isEmpty() && eventFaction.isEmpty() && event.relatedCommodityIds().isEmpty()) {
      return null;
    }
    if (event.relatedCommodityIds().isEmpty()) {
      PublicMarketSignalKindV1 structural = structuralKind(event.eventType());
      EventSemantic semantic =
          structural == null ? marketWideEventSemantic(event.eventType()) : EventSemantic.NEGATIVE;
      int direction =
          structural == null ? eventDirection(semantic) : structuralDirection(structural);
      return new EventMatch(
          event,
          semantic,
          Optional.<String>empty(),
          direction,
          structural != null || semantic != EventSemantic.ATTENTION_ONLY,
          Optional.<GamePriceUpdateObservation>empty());
    }
    for (String rawCommodity : event.relatedCommodityIds()) {
      String commodityId = normalizeStableId(rawCommodity);
      if (commodityId.isEmpty() || context.industry == null) {
        continue;
      }
      EventSemantic semantic = classifyEvent(event.eventType());
      Optional<CommodityMatch> resolvedCommodity = resolveCommodity(context.market, commodityId);
      if (!resolvedCommodity.isPresent()) {
        // 事件只提供原始商品 ID；多个 Mod 重名时无法证明命中了哪一个，必须拒绝计价。
        continue;
      }
      CommodityMatch commodityMatch = resolvedCommodity.get();
      boolean supplies =
          containsNormalized(context.industry.supplyCommodityIds(), commodityMatch.rawId)
              || containsNormalized(
                  context.industry.supplyCommodityIds(), commodityMatch.namespacedId);
      boolean demands =
          containsNormalized(context.industry.demandCommodityIds(), commodityMatch.rawId)
              || containsNormalized(
                  context.industry.demandCommodityIds(), commodityMatch.namespacedId);
      if (!supplies && !demands) {
        continue;
      }
      Optional<GamePriceUpdateObservation> priceUpdate =
          matchingPriceUpdate(event, commodityMatch.rawId, commodityMatch.namespacedId);
      int direction;
      if (priceUpdate.isPresent()
          && priceUpdate.get().state() != GamePriceUpdateObservation.StateV1.UNKNOWN) {
        direction = priceUpdateDirection(company, context, commodityMatch, priceUpdate.get());
      } else {
        direction =
            semantic == EventSemantic.ATTENTION_ONLY
                ? 0
                : exposureDirection(
                    company.role(),
                    context.industry,
                    commodityMatch.rawId,
                    semantic == EventSemantic.NEGATIVE || semantic == EventSemantic.HOSTILITY);
      }
      return new EventMatch(
          event,
          semantic,
          Optional.of(commodityMatch.namespacedId),
          direction,
          direction != 0,
          priceUpdate);
    }
    return null;
  }

  private static void addEventSignal(
      Map<String, PublicMarketSignalV1> signals,
      MarketIndustryContext context,
      EventMatch match,
      long currentDay) {
    PublicMarketSignalKindV1 kind = eventKind(match);
    long pressure = eventPressure(match, kind);
    long attention =
        match.semantic == EventSemantic.ATTENTION_ONLY
            ? COMMODITY_ATTENTION_PPM
            : EVENT_ATTENTION_PPM;
    long liquidity =
        kind == PublicMarketSignalKindV1.FACTION_HOSTILITY
            ? EVENT_LIQUIDITY_PPM
            : match.priceUpdate.isPresent() && match.primaryImpact ? COMMODITY_LIQUIDITY_PPM : 0L;
    long activation =
        kind == PublicMarketSignalKindV1.FACTION_HOSTILITY ? EVENT_ACTIVATION_PPM : 0L;
    int expires = eventExpiry(kind);
    String sourceId =
        stableSourceId(
            "event", match.event.eventId(), context.market.marketId(), match.commodityId);
    Optional<RatePpm> capacityLoss = Optional.<RatePpm>empty();
    addSignal(
        signals,
        createSignal(
            kind,
            sourceId,
            currentDay,
            context.market.marketId(),
            context.market.factionId(),
            match.commodityId,
            pressure,
            attention,
            activation,
            liquidity,
            match.priceUpdate.isPresent() ? COMMODITY_SOURCE_WEIGHT_PPM : EVENT_SOURCE_WEIGHT_PPM,
            expires,
            capacityLoss,
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty()));
  }

  /**
   * 返回当前条件信号使用的稳定来源身份。
   *
   * <p>资讯界面用它把已持久化或活动中的条件信号精确关联到原条件实例；算法必须与信号生产保持一致，不能按市场名或显示文本猜测。
   */
  public static String conditionSignalSourceId(
      String marketId, String conditionInstanceId, Optional<String> commodityId) {
    Objects.requireNonNull(marketId, "marketId");
    Objects.requireNonNull(conditionInstanceId, "conditionInstanceId");
    Objects.requireNonNull(commodityId, "commodityId");
    return CONDITION_SOURCE_PREFIX
        + stableSourceId("market-condition", conditionInstanceId, marketId, commodityId);
  }

  private static void addConditionSignal(
      Map<String, PublicMarketSignalV1> signals,
      MarketIndustryContext context,
      ConditionMatch match,
      long currentDay) {
    long pressure =
        match.direction == 0
            ? 0L
            : match.kind == PublicMarketSignalKindV1.MARKET_STRESS
                    || match.kind == PublicMarketSignalKindV1.MARKET_RECOVERY
                ? match.direction * CONDITION_MARKET_PRESSURE_BPS
                : match.direction * COMMODITY_PRESSURE_BPS;
    String sourceId =
        conditionSignalSourceId(
            context.market.marketId(), match.condition.instanceId(), match.commodityId);
    addSignal(
        signals,
        createSignal(
            match.kind,
            sourceId,
            currentDay,
            context.market.marketId(),
            context.market.factionId(),
            match.commodityId,
            pressure,
            CONDITION_ATTENTION_PPM,
            0L,
            match.primaryImpact ? CONDITION_LIQUIDITY_PPM : 0L,
            CONDITION_SOURCE_WEIGHT_PPM,
            5,
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty()));
  }

  private static void addIndustrySignal(
      Map<String, PublicMarketSignalV1> signals, MarketIndustryContext context, long currentDay) {
    if (context.industry == null) {
      return;
    }
    String sourceId =
        stableSourceId(
            "industry", context.industry.id(), context.market.marketId(), Optional.<String>empty());
    addSignal(
        signals,
        createSignal(
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            sourceId,
            currentDay,
            context.market.marketId(),
            context.market.factionId(),
            Optional.<String>empty(),
            INDUSTRY_DISRUPTION_PRESSURE_BPS,
            INDUSTRY_ATTENTION_PPM,
            0L,
            INDUSTRY_LIQUIDITY_PPM,
            INDUSTRY_SOURCE_WEIGHT_PPM,
            5,
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty()));
  }

  private static void addMarketStressSignal(
      Map<String, PublicMarketSignalV1> signals, GameMarketObservation market, long currentDay) {
    String sourceId =
        stableSourceId(
            "market-stress", market.marketId(), market.marketId(), Optional.<String>empty());
    addSignal(
        signals,
        createSignal(
            PublicMarketSignalKindV1.MARKET_STRESS,
            sourceId,
            currentDay,
            market.marketId(),
            market.factionId(),
            Optional.<String>empty(),
            MARKET_STRESS_PRESSURE_BPS,
            MARKET_STRESS_ATTENTION_PPM,
            0L,
            MARKET_STRESS_LIQUIDITY_PPM,
            MARKET_STRESS_SOURCE_WEIGHT_PPM,
            3,
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty()));
  }

  private static PublicMarketSignalV1 createSignal(
      PublicMarketSignalKindV1 kind,
      String sourceId,
      long currentDay,
      String marketId,
      String factionId,
      Optional<String> commodityId,
      long pressureBps,
      long attentionPpm,
      long activationPpm,
      long liquidityPpm,
      long confidencePpm,
      int expiresAfterDays,
      Optional<RatePpm> capacityLossPpm,
      Optional<RatePpm> outputLossPpm,
      Optional<RateBps> expectedDamageBps) {
    String checkedMarket = normalizeStableId(marketId);
    String checkedFaction = normalizeStableId(factionId);
    if (checkedMarket.isEmpty() || checkedFaction.isEmpty()) {
      return null;
    }
    return PublicMarketSignalV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        kind,
        sourceId,
        currentDay,
        checkedMarket,
        checkedFaction,
        normalizeCommodity(commodityId),
        RatePpm.ofPpm(clampPpm(attentionPpm)),
        RateBps.ofMinorUnits(clampBps(pressureBps)),
        RatePpm.ofUnitInterval(clampUnit(activationPpm)),
        RatePpm.ofUnitInterval(clampUnit(liquidityPpm)),
        RatePpm.ofUnitInterval(clampUnit(confidencePpm)),
        capacityLossPpm,
        outputLossPpm,
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        expectedDamageBps,
        Optional.<RatePpm>empty(),
        expiresAfterDays);
  }

  private static void addSignal(
      Map<String, PublicMarketSignalV1> signals, PublicMarketSignalV1 signal) {
    if (signal != null && !signals.containsKey(signal.sourceId())) {
      signals.put(signal.sourceId(), signal);
    }
  }

  private static int exposureDirection(
      EconomySectorRoleV1 role,
      GameIndustryObservation industry,
      String commodityId,
      boolean shortage) {
    if (industry == null) {
      return 0;
    }
    boolean supplies = containsNormalized(industry.supplyCommodityIds(), commodityId);
    boolean demands = containsNormalized(industry.demandCommodityIds(), commodityId);
    if (supplies == demands) {
      // 同时供给和需求意味着净方向不可证明，宁可只保留注意力而不提交方向压力。
      return 0;
    }
    int direction = supplies ? 1 : -1;
    if (!shortage) {
      direction = -direction;
    }
    return direction;
  }

  private static boolean containsNormalized(List<String> values, String expected) {
    for (String value : values) {
      if (normalizeStableId(value).equals(expected)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isIndustryDisrupted(GameIndustryObservation industry) {
    if (industry == null || industry.building() || industry.upgrading()) {
      return false;
    }
    if (!industry.functional() || industry.disrupted()) {
      return true;
    }
    return industry.disruptedDaysMilli().isPresent()
        && industry.disruptedDaysMilli().getAsLong() > 0L;
  }

  private static boolean isMarketStressed(GameMarketObservation market) {
    if (market.stabilityMilli().isPresent()
        && market.stabilityMilli().getAsLong() < STABILITY_STRESS_THRESHOLD_MILLI) {
      return true;
    }
    return market.netIncomeMinorUnits().isPresent()
        && market.netIncomeMinorUnits().getAsLong() < 0L;
  }

  private static MarketIndustryContext context(
      EconomyCompanyProjectionSourceV1 source,
      Map<String, GameMarketObservation> markets,
      Map<String, GameIndustryObservation> industries,
      Map<String, EconomySectorClassificationV1> classifications) {
    GameMarketObservation market = markets.get(source.marketId());
    if (market == null) {
      return null;
    }
    EconomySectorClassificationV1 classification = classifications.get(source.classificationHash());
    if (classification == null) {
      return new MarketIndustryContext(market, null);
    }
    EconomyIndustryObservationV1 observation = classification.observation();
    GameIndustryObservation industry =
        industries.get(industryKey(observation.marketId(), observation.industryId()));
    return new MarketIndustryContext(market, industry);
  }

  private static CompanyMarket firstCompanyMarket(
      EconomyCompanyProjectionV1 company, Map<String, GameMarketObservation> markets) {
    for (EconomyCompanyProjectionSourceV1 source : company.sources()) {
      GameMarketObservation market = markets.get(source.marketId());
      if (market != null) {
        return new CompanyMarket(market);
      }
    }
    return null;
  }

  private static Map<String, GameMarketObservation> indexMarkets(
      List<GameMarketObservation> values) {
    Map<String, GameMarketObservation> result = new TreeMap<String, GameMarketObservation>();
    for (GameMarketObservation market : values) {
      if (market != null && !result.containsKey(market.marketId())) {
        result.put(market.marketId(), market);
      }
    }
    return result;
  }

  private static Map<String, GameIndustryObservation> indexIndustries(
      List<GameMarketObservation> markets) {
    Map<String, GameIndustryObservation> result = new TreeMap<String, GameIndustryObservation>();
    for (GameMarketObservation market : markets) {
      if (market == null) {
        continue;
      }
      for (GameIndustryObservation industry : market.industries()) {
        if (industry == null) {
          continue;
        }
        String key = industryKey(market.marketId(), industry.id());
        if (!result.containsKey(key)) {
          result.put(key, industry);
        }
      }
    }
    return result;
  }

  private static Map<String, EconomySectorClassificationV1> indexClassifications(
      List<EconomySectorClassificationV1> values) {
    Map<String, EconomySectorClassificationV1> result =
        new TreeMap<String, EconomySectorClassificationV1>();
    for (EconomySectorClassificationV1 value : values) {
      if (value != null && !result.containsKey(value.classificationHash())) {
        result.put(value.classificationHash(), value);
      }
    }
    return result;
  }

  private static List<GamePublicEventObservation> sortedEvents(
      Collection<GamePublicEventObservation> values) {
    List<GamePublicEventObservation> result =
        new ArrayList<GamePublicEventObservation>(values.size());
    for (GamePublicEventObservation value : values) {
      result.add(Objects.requireNonNull(value, "eventObservation"));
    }
    Collections.sort(
        result,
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
            return left.sourceHash().compareTo(right.sourceHash());
          }
        });
    return result;
  }

  private static PublicMarketSignalKindV1 eventKind(EventMatch match) {
    if (match.priceUpdate.isPresent()) {
      if (match.priceUpdate.get().state() == GamePriceUpdateObservation.StateV1.EXPENSIVE) {
        return PublicMarketSignalKindV1.COMMODITY_DEFICIT;
      }
      if (match.priceUpdate.get().state() == GamePriceUpdateObservation.StateV1.CHEAP) {
        return PublicMarketSignalKindV1.COMMODITY_EXCESS;
      }
    }
    PublicMarketSignalKindV1 structural = structuralKind(match.event.eventType());
    if (structural != null) {
      return structural;
    }
    if (match.semantic == EventSemantic.HOSTILITY) {
      return PublicMarketSignalKindV1.FACTION_HOSTILITY;
    }
    return PublicMarketSignalKindV1.CAMPAIGN_EVENT;
  }

  private static long eventPressure(EventMatch match, PublicMarketSignalKindV1 kind) {
    if (match.direction == 0) {
      return 0L;
    }
    if (match.priceUpdate.isPresent()) {
      return match.direction > 0 ? COMMODITY_PRESSURE_BPS : -COMMODITY_PRESSURE_BPS;
    }
    return match.direction > 0 ? EVENT_PRESSURE_BPS : -EVENT_PRESSURE_BPS;
  }

  private static int eventDirection(EventSemantic semantic) {
    if (semantic == EventSemantic.POSITIVE) {
      return 1;
    }
    if (semantic == EventSemantic.NEGATIVE || semantic == EventSemantic.HOSTILITY) {
      return -1;
    }
    return 0;
  }

  private static int structuralDirection(PublicMarketSignalKindV1 kind) {
    if (kind == PublicMarketSignalKindV1.COLONY_ESTABLISHED
        || kind == PublicMarketSignalKindV1.MARKET_UPGRADED
        || kind == PublicMarketSignalKindV1.INDUSTRY_ONLINE
        || kind == PublicMarketSignalKindV1.INDUSTRY_UPGRADED
        || kind == PublicMarketSignalKindV1.STATION_ADDED
        || kind == PublicMarketSignalKindV1.GATEWAY_OPENED
        || kind == PublicMarketSignalKindV1.TERRAFORMING_COMPLETED) {
      return 1;
    }
    if (kind == PublicMarketSignalKindV1.COLONY_LOST
        || kind == PublicMarketSignalKindV1.MARKET_DOWNGRADED
        || kind == PublicMarketSignalKindV1.INDUSTRY_DISRUPTION
        || kind == PublicMarketSignalKindV1.INDUSTRY_OFFLINE
        || kind == PublicMarketSignalKindV1.STATION_REMOVED) {
      return -1;
    }
    return 0;
  }

  private static int eventExpiry(PublicMarketSignalKindV1 kind) {
    if (kind == PublicMarketSignalKindV1.CAMPAIGN_EVENT
        || kind == PublicMarketSignalKindV1.FACTION_HOSTILITY) {
      return 4;
    }
    return 10;
  }

  private static PublicMarketSignalKindV1 structuralKind(String eventType) {
    String value = eventType.toLowerCase(Locale.ROOT);
    if (containsAny(value, "colony_established", "colony_founded", "market_founded")) {
      return PublicMarketSignalKindV1.COLONY_ESTABLISHED;
    }
    if (containsAny(value, "colony_lost", "colony_abandoned", "market_lost")) {
      return PublicMarketSignalKindV1.COLONY_LOST;
    }
    if (containsAny(value, "market_upgraded", "market_upgrade")) {
      return PublicMarketSignalKindV1.MARKET_UPGRADED;
    }
    if (containsAny(value, "market_downgraded", "market_downgrade")) {
      return PublicMarketSignalKindV1.MARKET_DOWNGRADED;
    }
    if (containsAny(value, "industry_online", "industry_started")) {
      return PublicMarketSignalKindV1.INDUSTRY_ONLINE;
    }
    if (containsAny(value, "industry_disruption", "industry_disrupted")) {
      return PublicMarketSignalKindV1.INDUSTRY_DISRUPTION;
    }
    if (containsAny(value, "industry_offline", "industry_removed")) {
      return PublicMarketSignalKindV1.INDUSTRY_OFFLINE;
    }
    if (containsAny(value, "station_added", "station_opened")) {
      return PublicMarketSignalKindV1.STATION_ADDED;
    }
    if (containsAny(value, "station_removed", "station_lost")) {
      return PublicMarketSignalKindV1.STATION_REMOVED;
    }
    if (containsAny(value, "gateway_opened", "gateway_open")) {
      return PublicMarketSignalKindV1.GATEWAY_OPENED;
    }
    if (containsAny(value, "terraforming_completed", "terraform_complete")) {
      return PublicMarketSignalKindV1.TERRAFORMING_COMPLETED;
    }
    return null;
  }

  private static EventSemantic classifyEvent(String eventType) {
    String value = eventType.toLowerCase(Locale.ROOT);
    if (containsAny(
        value,
        "hostility",
        "war",
        "blockade",
        "attack",
        "bombard",
        "raid",
        "interdiction",
        "conflict",
        "invasion")) {
      return EventSemantic.HOSTILITY;
    }
    if (containsAny(
        value,
        "shortage",
        "famine",
        "disrupt",
        "unrest",
        "crisis",
        "collapse",
        "failure",
        "disaster",
        "revolt",
        "emergency",
        "lost",
        "loss",
        "suspend",
        "shutdown",
        "strike")) {
      return EventSemantic.NEGATIVE;
    }
    if (containsAny(
        value,
        "relief",
        "recover",
        "recovery",
        "restore",
        "peace",
        "ceasefire",
        "aid",
        "boom",
        "upgrade",
        "open",
        "established",
        "stabilized",
        "repair")) {
      return EventSemantic.POSITIVE;
    }
    return EventSemantic.ATTENTION_ONLY;
  }

  private static EventSemantic marketWideEventSemantic(String eventType) {
    String value = eventType.toLowerCase(Locale.ROOT);
    if ("faction_hostility".equals(value)) {
      return EventSemantic.HOSTILITY;
    }
    return EventSemantic.ATTENTION_ONLY;
  }

  private static ConditionSemantic conditionSemantic(String conditionId) {
    String value = conditionId.toLowerCase(Locale.ROOT);
    if ("recent_unrest".equals(value)
        || "blockaded".equals(value)
        || "shipping_disruption".equals(value)) {
      return ConditionSemantic.MARKET_NEGATIVE;
    }
    if ("event_trade_disruption".equals(value) || "hostile_activity".equals(value)) {
      return ConditionSemantic.MARKET_NEGATIVE;
    }
    if ("event_food_shortage".equals(value)) {
      return ConditionSemantic.SHORTAGE;
    }
    if ("piracy_respite".equals(value)) {
      return ConditionSemantic.MARKET_POSITIVE;
    }
    if ("event_smuggling".equals(value)
        || "organized_crime".equals(value)
        || "event_bounty".equals(value)) {
      return ConditionSemantic.ATTENTION;
    }
    return ConditionSemantic.UNKNOWN;
  }

  private static Optional<GamePriceUpdateObservation> matchingPriceUpdate(
      GamePublicEventObservation event, String rawCommodityId, String namespacedCommodityId) {
    for (GamePriceUpdateObservation update : event.priceUpdates()) {
      String updateCommodityId = normalizeStableId(update.commodityId());
      if (updateCommodityId.equals(rawCommodityId)
          || updateCommodityId.equals(namespacedCommodityId)) {
        return Optional.of(update);
      }
    }
    return Optional.empty();
  }

  private static int priceUpdateDirection(
      EconomyCompanyProjectionV1 company,
      MarketIndustryContext context,
      CommodityMatch commodity,
      GamePriceUpdateObservation update) {
    if (update.state() == GamePriceUpdateObservation.StateV1.EXPENSIVE) {
      return exposureDirection(company.role(), context.industry, commodity.rawId, true);
    }
    if (update.state() == GamePriceUpdateObservation.StateV1.CHEAP) {
      return exposureDirection(company.role(), context.industry, commodity.rawId, false);
    }
    return 0;
  }

  private static String marketCommodityKey(String marketId, String commodityId) {
    return marketId + '\u0000' + commodityId;
  }

  /** 返回与公开信号关联商品相同的稳定命名空间表示。 */
  public static String namespacedCommodityId(GameCommodityObservation commodity) {
    Objects.requireNonNull(commodity, "commodity");
    String commodityId = normalizeStableId(commodity.id());
    String sourceModId = normalizeStableId(commodity.sourceModId());
    if (commodityId.isEmpty() || sourceModId.isEmpty() || "unknown".equals(sourceModId)) {
      return commodityId;
    }
    String joined = sourceModId + ":" + commodityId;
    if (joined.length() <= 96) {
      return joined;
    }
    return stableSourceId(
        "commodity-namespace", sourceModId, commodityId, Optional.of(commodityId));
  }

  private static Optional<CommodityMatch> resolveCommodity(
      GameMarketObservation market, String normalizedCommodityId) {
    Map<String, CommodityMatch> candidates = new TreeMap<String, CommodityMatch>();
    for (GameCommodityObservation commodity : market.commodities()) {
      String rawCommodityId = normalizeStableId(commodity.id());
      String namespacedCommodityId = namespacedCommodityId(commodity);
      if (rawCommodityId.equals(normalizedCommodityId)
          || namespacedCommodityId.equals(normalizedCommodityId)) {
        candidates.put(
            namespacedCommodityId,
            new CommodityMatch(rawCommodityId, namespacedCommodityId, commodity));
      }
    }
    return candidates.size() == 1
        ? Optional.of(candidates.values().iterator().next())
        : Optional.<CommodityMatch>empty();
  }

  private static String industryKey(String marketId, String industryId) {
    return marketId + '\u0000' + industryId;
  }

  private static Optional<String> normalizeCommodity(Optional<String> value) {
    Objects.requireNonNull(value, "commodityId");
    if (!value.isPresent()) {
      return Optional.empty();
    }
    String normalized = normalizeStableId(value.get());
    return normalized.isEmpty() ? Optional.<String>empty() : Optional.of(normalized);
  }

  private static String normalizeStableId(String value) {
    if (value == null) {
      return "";
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    if (normalized.isEmpty() || normalized.length() > 96) {
      return "";
    }
    char first = normalized.charAt(0);
    if (first < 'a' || first > 'z') {
      return "";
    }
    for (int index = 1; index < normalized.length(); index++) {
      char character = normalized.charAt(index);
      boolean lowerAlpha = character >= 'a' && character <= 'z';
      boolean digit = character >= '0' && character <= '9';
      boolean punctuation =
          character == '_' || character == '.' || character == ':' || character == '-';
      if (!lowerAlpha && !digit && !punctuation) {
        return "";
      }
    }
    return normalized;
  }

  private static boolean containsAny(String value, String... needles) {
    for (String needle : needles) {
      if (value.contains(needle)) {
        return true;
      }
    }
    return false;
  }

  private static long clampBps(long value) {
    return Math.max(RateBps.MIN_MINOR_UNITS, Math.min(value, RateBps.MAX_MINOR_UNITS));
  }

  private static long clampPpm(long value) {
    return Math.max(RatePpm.MIN_PPM, Math.min(value, RatePpm.MAX_PPM));
  }

  private static long clampUnit(long value) {
    return Math.max(0L, Math.min(value, RatePpm.UNIT_INTERVAL_MAX_PPM));
  }

  private static String stableSourceId(
      String domain, String evidenceHash, String marketId, Optional<String> commodityId) {
    MessageDigest digest = digest();
    update(digest, "SXB_PUBLIC_SIGNAL_SOURCE_V1");
    update(digest, domain);
    update(digest, Objects.requireNonNull(evidenceHash, "evidenceHash"));
    update(digest, Objects.requireNonNull(marketId, "marketId"));
    update(digest, commodityId.isPresent() ? commodityId.get() : "");
    String hash = finish(digest);
    // 旧存档可能已保存以 a-f 开头的原始哈希；只给过去会失败的 0-9 开头值补前缀。
    char first = hash.charAt(0);
    return first >= 'a' && first <= 'f' ? hash : "sxb." + hash;
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = Objects.requireNonNull(value, "hash field").getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    final char[] hex = "0123456789abcdef".toCharArray();
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = hex[value >>> 4];
      output[index * 2 + 1] = hex[value & 0x0f];
    }
    return String.valueOf(output);
  }

  private enum EventSemantic {
    NEGATIVE,
    POSITIVE,
    HOSTILITY,
    ATTENTION_ONLY
  }

  private enum ConditionSemantic {
    MARKET_NEGATIVE,
    MARKET_POSITIVE,
    SHORTAGE,
    EXCESS,
    ATTENTION,
    UNKNOWN
  }

  private static final class MarketIndustryContext {
    private final GameMarketObservation market;
    private final GameIndustryObservation industry;

    private MarketIndustryContext(GameMarketObservation market, GameIndustryObservation industry) {
      this.market = market;
      this.industry = industry;
    }
  }

  private static final class CompanyMarket {
    private final GameMarketObservation market;

    private CompanyMarket(GameMarketObservation market) {
      this.market = market;
    }
  }

  private static final class EventMatch {
    private final GamePublicEventObservation event;
    private final EventSemantic semantic;
    private final Optional<String> commodityId;
    private final Optional<GamePriceUpdateObservation> priceUpdate;
    private final int direction;
    private final boolean primaryImpact;
    private final int priority;

    private EventMatch(
        GamePublicEventObservation event,
        EventSemantic semantic,
        Optional<String> commodityId,
        int direction,
        boolean primaryImpact,
        Optional<GamePriceUpdateObservation> priceUpdate) {
      this.event = event;
      this.semantic = semantic;
      this.commodityId = commodityId;
      this.priceUpdate = priceUpdate;
      this.direction = direction;
      this.primaryImpact = primaryImpact;
      this.priority = priority(semantic, commodityId, direction, priceUpdate.isPresent());
    }

    private static int priority(
        EventSemantic semantic,
        Optional<String> commodityId,
        int direction,
        boolean priceEvidence) {
      if (priceEvidence && direction != 0) {
        return 430;
      }
      if (semantic == EventSemantic.HOSTILITY) {
        return 400;
      }
      if (semantic == EventSemantic.NEGATIVE || semantic == EventSemantic.POSITIVE) {
        return commodityId.isPresent() && direction != 0 ? 350 : 250;
      }
      return commodityId.isPresent() ? 100 : 50;
    }
  }

  private static final class ConditionMatch {
    private final GameMarketConditionObservation condition;
    private final Optional<String> commodityId;
    private final int direction;
    private final PublicMarketSignalKindV1 kind;
    private final boolean primaryImpact;
    private final int priority;

    private ConditionMatch(
        GameMarketConditionObservation condition,
        Optional<String> commodityId,
        int direction,
        PublicMarketSignalKindV1 kind,
        boolean primaryImpact,
        int priority) {
      this.condition = condition;
      this.commodityId = commodityId;
      this.direction = direction;
      this.kind = kind;
      this.primaryImpact = primaryImpact;
      this.priority = priority;
    }
  }

  private static final class CommodityAccumulator {
    private final GameMarketObservation market;
    private final GameCommodityObservation commodity;
    private final String commodityId;
    private int direction;

    private CommodityAccumulator(
        GameMarketObservation market, GameCommodityObservation commodity, String commodityId) {
      this.market = market;
      this.commodity = commodity;
      this.commodityId = commodityId;
    }
  }

  private static final class CommodityMatch {
    private final String rawId;
    private final String namespacedId;
    private final GameCommodityObservation commodity;

    private CommodityMatch(String rawId, String namespacedId, GameCommodityObservation commodity) {
      this.rawId = rawId;
      this.namespacedId = namespacedId;
      this.commodity = commodity;
    }
  }
}
