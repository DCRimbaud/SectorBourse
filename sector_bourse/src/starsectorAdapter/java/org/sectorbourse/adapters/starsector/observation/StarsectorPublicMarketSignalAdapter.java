/*
 * 文件职责：捕获公开事件来源并映射为无状态 ABI131/ABI139 typed 请求，读取生成结果批次。
 * 边界与不变量：Java 只复制宿主观察与已持久化事件原始事实；来源合并、筛选、匹配、优先级、权重、
 * 有效期、规范哈希和稳定排序全部由 Rust 持有。
 * 失败语义：已持久化事件读取失败时标记缺失来源；协议或领域错误全部 fail closed。
 * 线程与生命周期：宿主读取、持久事件读写与去重缓存只能在战役主线程完成；预采为不可变值快照后，
 * 编码和 ABI139 生产信号装配可在 worker 上无状态执行。实例不保存业务权威状态或游戏对象。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongFunction;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionSourceV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp131AdaptPublicMarketSignalSourcesRequestV1T;
import sxb.protocol.SxbOp131AdaptPublicMarketSignalSourcesResultV1T;
import sxb.protocol.SxbOp139AssembleProductionPublicMarketSignalsRequestV1T;
import sxb.protocol.SxbOp139AssembleProductionPublicMarketSignalsResultV1T;
import sxb.protocol.SxbOptionalPublicMarketSignalSourcesClassificationRequestV1T;
import sxb.protocol.SxbOptionalPublicMarketSignalSourcesIndustryRequestV1T;
import sxb.protocol.SxbOptionalPublicMarketSignalSourcesMarketRequestV1T;
import sxb.protocol.SxbProductionPublicSignalAssemblyEventRequestV1T;
import sxb.protocol.SxbProductionPublicSignalAssemblyPriceUpdateRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesBatchViewV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesClassificationRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesCommodityRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesCompanyRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesCompanySourceRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesConditionRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesEventRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesIndustryRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesMarketRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesPriceUpdateRequestV1T;
import sxb.protocol.SxbPublicMarketSignalSourcesSignalViewV1T;

/** 公开市场信号来源与生产组合的无状态 Rust 投影适配器。 */
public final class StarsectorPublicMarketSignalAdapter {
  private static final Logger LOG = Logger.getLogger(StarsectorPublicMarketSignalAdapter.class);
  private static final String PERSISTED_EVENTS_UNAVAILABLE_DIAGNOSTIC =
      "SXB-PUBLIC-SIGNAL-SOURCE-PERSISTED-EVENTS-UNAVAILABLE";

  @FunctionalInterface
  interface SourceDelivery {
    ResponseEnvelopeV1T invoke(SxbOp131AdaptPublicMarketSignalSourcesRequestV1T request);
  }

  @FunctionalInterface
  interface ProductionDelivery {
    ResponseEnvelopeV1T invoke(SxbOp139AssembleProductionPublicMarketSignalsRequestV1T request);
  }

  private final StarsectorPublicMarketSignalObserver eventObserver;
  private final StarsectorCampaignEventJournalV1 campaignEventJournal;
  private final SourceDelivery sourceDelivery;
  private final ProductionDelivery productionDelivery;
  // 只缓存当前仍活动的管理事件来源哈希，避免每个游戏日对同一持续事件重复做 ABI132 幂等写入；
  // 每轮 observe 用当前管理事件集合裁剪，规模受同时存在的战役事件与 Intel 数量约束。
  private final Set<String> recordedManagedEventHashes = new LinkedHashSet<String>();
  private final Set<String> activeManagedEventHashes = new LinkedHashSet<String>();

  /**
   * 主线程已捕获、可供后台纯计算读取的公开事件值快照。
   *
   * <p>管理事件列表和持久事件列表都复制为不可变集合；读取失败用显式的 available=false 表达， 不得伪装成空列表。该对象不持有 Campaign、Intel 或任何可增长缓存。
   */
  public static final class CapturedEventsV1 {
    private final List<GamePublicEventObservation> managedEvents;
    private final List<GamePublicEventObservation> persistedEvents;
    private final boolean persistedAvailable;

    private CapturedEventsV1(
        List<GamePublicEventObservation> managedEvents,
        List<GamePublicEventObservation> persistedEvents,
        boolean persistedAvailable) {
      this.managedEvents =
          Collections.unmodifiableList(
              new ArrayList<GamePublicEventObservation>(
                  Objects.requireNonNull(managedEvents, "managedEvents")));
      this.persistedEvents =
          persistedEvents == null
              ? null
              : Collections.unmodifiableList(
                  new ArrayList<GamePublicEventObservation>(persistedEvents));
      this.persistedAvailable = persistedAvailable;
      if (persistedAvailable && this.persistedEvents == null) {
        throw new IllegalArgumentException("available persisted events must carry a list");
      }
    }

    private List<GamePublicEventObservation> managedEvents() {
      return managedEvents;
    }

    private List<GamePublicEventObservation> persistedEvents() {
      return persistedEvents;
    }

    private boolean persistedAvailable() {
      return persistedAvailable;
    }
  }

  /** 生产无参构造，固定经 handle 0 调用无状态 ABI131/ABI139。 */
  public StarsectorPublicMarketSignalAdapter() {
    this(
        new StarsectorPublicMarketSignalObserver(),
        new StarsectorCampaignEventJournalV1(),
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                LiveOperation.ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "public-signal-sources:" + request.getCurrentDay()),
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                LiveOperation.ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "public-signal-production:" + request.getCurrentDay()));
  }

  /** 使用当前战役事件 journal 创建生产公开信号适配器。 */
  public StarsectorPublicMarketSignalAdapter(
      StarsectorCampaignEventJournalV1 campaignEventJournal) {
    this(
        new StarsectorPublicMarketSignalObserver(),
        Objects.requireNonNull(campaignEventJournal, "campaignEventJournal"),
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                LiveOperation.ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "public-signal-sources:" + request.getCurrentDay()),
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                LiveOperation.ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "public-signal-production:" + request.getCurrentDay()));
  }

  /** 使用显式 typed 调用函数创建协议测试适配器。 */
  StarsectorPublicMarketSignalAdapter(SourceDelivery sourceDelivery) {
    this(
        sourceDelivery,
        request -> {
          throw new UnsupportedOperationException("ABI139 delivery is not configured");
        });
  }

  /** 使用显式 ABI131/ABI139 typed 调用函数创建协议测试适配器。 */
  StarsectorPublicMarketSignalAdapter(
      SourceDelivery sourceDelivery, ProductionDelivery productionDelivery) {
    this(
        new StarsectorPublicMarketSignalObserver(),
        new StarsectorCampaignEventJournalV1(),
        sourceDelivery,
        productionDelivery);
  }

  private StarsectorPublicMarketSignalAdapter(
      StarsectorPublicMarketSignalObserver eventObserver,
      StarsectorCampaignEventJournalV1 campaignEventJournal,
      SourceDelivery sourceDelivery,
      ProductionDelivery productionDelivery) {
    this.eventObserver = Objects.requireNonNull(eventObserver, "eventObserver");
    this.campaignEventJournal =
        Objects.requireNonNull(campaignEventJournal, "campaignEventJournal");
    this.sourceDelivery = Objects.requireNonNull(sourceDelivery, "sourceDelivery");
    this.productionDelivery = Objects.requireNonNull(productionDelivery, "productionDelivery");
  }

  public Map<String, PublicMarketSignalBatchV1> adapt(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Collection<GamePublicEventObservation> eventObservations) {
    SxbOp131AdaptPublicMarketSignalSourcesRequestV1T request =
        encodeSourceRequest(snapshot, projections, currentDay, eventObservations);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(sourceDelivery.invoke(request), "public market signal response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("public market signal source native call failed", failure);
    }
    return parseSourceResponse(response);
  }

  public Map<String, PublicMarketSignalBatchV1> adapt(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Map<String, GamePublicEventObservation> eventObservations) {
    Objects.requireNonNull(eventObservations, "eventObservations");
    return adapt(snapshot, projections, currentDay, eventObservations.values());
  }

  public Map<String, PublicMarketSignalBatchV1> observe(
      SectorAPI sector,
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay) {
    return assembleCapturedEvents(
        snapshot, projections, currentDay, captureEventsOnMain(sector, currentDay));
  }

  /**
   * 在主线程读取当前活动事件并写入持久信号档案，返回脱离游戏对象的不可变快照。
   *
   * <p>该步骤可能通过同一 Rust live handle 写入 ABI132，因此必须在日切 worker 租约签发前完成。 后续 {@link
   * #assembleCapturedEvents} 不再触碰事件源或去重集合，可安全在 worker 执行。
   */
  public CapturedEventsV1 captureEventsOnMain(SectorAPI sector, long currentDay) {
    Objects.requireNonNull(sector, "sector");
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    List<GamePublicEventObservation> managedEvents = eventObserver.observe(sector);
    recordManagedEvents(currentDay, managedEvents);
    LongFunction<List<GamePublicEventObservation>> persistedEventReader =
        gameDay -> campaignEventJournal.observationsForSignal(gameDay);
    List<GamePublicEventObservation> persistedEvents = null;
    boolean persistedAvailable = false;
    try {
      List<GamePublicEventObservation> loadedPersistedEvents =
          Objects.requireNonNull(persistedEventReader.apply(currentDay), "persistedEvents");
      rememberPersistedManagedEvents(loadedPersistedEvents);
      persistedEvents = loadedPersistedEvents;
      persistedAvailable = true;
    } catch (RuntimeException | LinkageError failure) {
      // 这里只捕获 Rust 读窗口故障并显式降级；上面管理事件写入失败仍按原语义向上抛出。
      LOG.warn("Sector Bourse skipped persisted public events because the read failed.", failure);
    }
    return new CapturedEventsV1(managedEvents, persistedEvents, persistedAvailable);
  }

  /** 使用主线程已捕获值快照执行 ABI139 纯装配；不读取游戏 API、不修改去重缓存，可在 worker 调用。 */
  public Map<String, PublicMarketSignalBatchV1> assembleCapturedEvents(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      CapturedEventsV1 captured) {
    Objects.requireNonNull(captured, "captured");
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    return assembleProduction(
        snapshot,
        projections,
        currentDay,
        captured.managedEvents(),
        captured.persistedEvents(),
        captured.persistedAvailable());
  }

  Map<String, PublicMarketSignalBatchV1> observeCaptured(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      List<GamePublicEventObservation> managedEvents,
      LongFunction<List<GamePublicEventObservation>> persistedEventReader) {
    Objects.requireNonNull(persistedEventReader, "persistedEventReader");
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    List<GamePublicEventObservation> persistedEvents = null;
    boolean persistedAvailable = false;
    try {
      List<GamePublicEventObservation> loadedPersistedEvents =
          Objects.requireNonNull(persistedEventReader.apply(currentDay), "persistedEvents");
      rememberPersistedManagedEvents(loadedPersistedEvents);
      persistedEvents = loadedPersistedEvents;
      persistedAvailable = true;
    } catch (RuntimeException | LinkageError failure) {
      // 回填缓存也可能抛出；此时整组持久来源按不可用降级，不能一边声明可用一边继续使用半校验列表。
      persistedEvents = null;
      persistedAvailable = false;
      LOG.warn("Sector Bourse skipped persisted public events because the read failed.", failure);
    }
    return assembleProduction(
        snapshot, projections, currentDay, managedEvents, persistedEvents, persistedAvailable);
  }

  private Map<String, PublicMarketSignalBatchV1> assembleProduction(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      List<GamePublicEventObservation> managedEvents,
      List<GamePublicEventObservation> persistedEvents,
      boolean persistedAvailable) {
    SxbOp139AssembleProductionPublicMarketSignalsRequestV1T request =
        encodeProductionRequest(
            snapshot,
            projections,
            currentDay,
            managedEvents,
            persistedAvailable ? persistedEvents : null);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              productionDelivery.invoke(request), "production public signal response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException(
          "production public signal assembly native call failed", failure);
    }
    return parseProductionResponse(response, persistedAvailable);
  }

  /**
   * 把当前仍活动的 Campaign/Intel 观察写入 Rust 持久事件存储，避免原版事件只停留在瞬时信号层。
   *
   * <p>只有完整来源哈希已进入缓存的管理事件才跳过写入；`record` 返回 true 表示 Rust 首次记录或 前移观察日，此时缓存命中。读档后缓存为空，首轮可能幂等重发一次，随后
   * `observationsForSignal` 返回的已持久事件会回填缓存。写入失败不加入缓存，下一游戏日仍会重试，不能因为一次异常永久丢新闻。
   */
  private void recordManagedEvents(
      long currentDay, List<GamePublicEventObservation> managedEvents) {
    Set<String> liveHashes = new LinkedHashSet<String>();
    for (GamePublicEventObservation event : managedEvents) {
      if (event == null) {
        continue;
      }
      // sourceHash() 只对已由 Rust ABI138/ABI133 投影的事件返回 64 位身份；
      // 未投影观察会直接失败，不能用空哈希绕过持久化或重复写新闻。
      String hash = event.sourceHash();
      liveHashes.add(hash);
    }
    recordedManagedEventHashes.retainAll(liveHashes);
    activeManagedEventHashes.clear();
    activeManagedEventHashes.addAll(liveHashes);
    for (GamePublicEventObservation event : managedEvents) {
      if (event == null) {
        continue;
      }
      String hash = event.sourceHash();
      if (recordedManagedEventHashes.contains(hash)) {
        continue;
      }
      if (campaignEventJournal.recordHandled(currentDay, true, event)) {
        recordedManagedEventHashes.add(hash);
      }
    }
  }

  /** 用 Rust 已返回的持久事实回填当前活动集合的写入缓存，避免读档后每轮重复发送同一事件。 */
  private void rememberPersistedManagedEvents(List<GamePublicEventObservation> persistedEvents) {
    if (persistedEvents == null || activeManagedEventHashes.isEmpty()) {
      return;
    }
    for (GamePublicEventObservation event : persistedEvents) {
      if (event == null) {
        continue;
      }
      // 持久事件也必须带有 Rust 投影身份；缺失来源应暴露异常，而不是静默跳过缓存回填。
      String hash = event.sourceHash();
      if (activeManagedEventHashes.contains(hash)) {
        recordedManagedEventHashes.add(hash);
      }
    }
  }

  static SxbOp131AdaptPublicMarketSignalSourcesRequestV1T encodeSourceRequest(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      Collection<GamePublicEventObservation> eventObservations) {
    Objects.requireNonNull(eventObservations, "eventObservations");
    SxbOp131AdaptPublicMarketSignalSourcesRequestV1T request =
        new SxbOp131AdaptPublicMarketSignalSourcesRequestV1T();
    fillBaseRequest(
        request::setCurrentDay,
        request::setMarkets,
        request::setClassifications,
        request::setCompanies,
        snapshot,
        projections,
        currentDay);
    SxbPublicMarketSignalSourcesEventRequestV1T[] events =
        new SxbPublicMarketSignalSourcesEventRequestV1T[eventObservations.size()];
    int index = 0;
    for (GamePublicEventObservation event : eventObservations) {
      events[index++] = eventRequest(Objects.requireNonNull(event, "eventObservation"));
    }
    request.setEvents(events);
    return request;
  }

  static SxbOp139AssembleProductionPublicMarketSignalsRequestV1T encodeProductionRequest(
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay,
      List<GamePublicEventObservation> managedEvents,
      List<GamePublicEventObservation> persistedEvents) {
    Objects.requireNonNull(managedEvents, "managedEvents");
    SxbOp139AssembleProductionPublicMarketSignalsRequestV1T request =
        new SxbOp139AssembleProductionPublicMarketSignalsRequestV1T();
    fillBaseRequest(
        request::setCurrentDay,
        request::setMarkets,
        request::setClassifications,
        request::setCompanies,
        snapshot,
        projections,
        currentDay);
    SxbProductionPublicSignalAssemblyEventRequestV1T[] managed =
        new SxbProductionPublicSignalAssemblyEventRequestV1T[managedEvents.size()];
    for (int index = 0; index < managed.length; index++) {
      managed[index] =
          productionEventRequest(Objects.requireNonNull(managedEvents.get(index), "managedEvent"));
    }
    request.setManagedEvents(managed);
    request.setHasPersistedEvents(true);
    request.setPersistedEventsIsNull(persistedEvents == null);
    if (persistedEvents != null) {
      SxbProductionPublicSignalAssemblyEventRequestV1T[] persisted =
          new SxbProductionPublicSignalAssemblyEventRequestV1T[persistedEvents.size()];
      for (int index = 0; index < persisted.length; index++) {
        persisted[index] =
            productionEventRequest(
                Objects.requireNonNull(persistedEvents.get(index), "persistedEvent"));
      }
      request.setPersistedEvents(persisted);
    }
    return request;
  }

  private static void fillBaseRequest(
      java.util.function.LongConsumer setCurrentDay,
      java.util.function.Consumer<SxbOptionalPublicMarketSignalSourcesMarketRequestV1T[]>
          setMarkets,
      java.util.function.Consumer<SxbOptionalPublicMarketSignalSourcesClassificationRequestV1T[]>
          setClassifications,
      java.util.function.Consumer<SxbPublicMarketSignalSourcesCompanyRequestV1T[]> setCompanies,
      GameEconomySnapshot snapshot,
      EconomyCompanyProjectionBatchV1 projections,
      long currentDay) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(projections, "projections");
    if (currentDay < 0L) {
      throw new IllegalArgumentException("currentDay must be non-negative");
    }
    setCurrentDay.accept(currentDay);

    List<GameMarketObservation> markets = snapshot.markets();
    SxbOptionalPublicMarketSignalSourcesMarketRequestV1T[] encodedMarkets =
        new SxbOptionalPublicMarketSignalSourcesMarketRequestV1T[markets.size()];
    for (int index = 0; index < encodedMarkets.length; index++) {
      GameMarketObservation market = markets.get(index);
      SxbOptionalPublicMarketSignalSourcesMarketRequestV1T wrapper =
          new SxbOptionalPublicMarketSignalSourcesMarketRequestV1T();
      if (market != null) {
        wrapper.setHasValue(true);
        wrapper.setValue(marketRequest(market));
      } else {
        wrapper.setHasValue(false);
      }
      encodedMarkets[index] = wrapper;
    }
    setMarkets.accept(encodedMarkets);

    List<EconomySectorClassificationV1> classifications = snapshot.classification().results();
    SxbOptionalPublicMarketSignalSourcesClassificationRequestV1T[] encodedClassifications =
        new SxbOptionalPublicMarketSignalSourcesClassificationRequestV1T[classifications.size()];
    for (int index = 0; index < encodedClassifications.length; index++) {
      EconomySectorClassificationV1 classification = classifications.get(index);
      SxbOptionalPublicMarketSignalSourcesClassificationRequestV1T wrapper =
          new SxbOptionalPublicMarketSignalSourcesClassificationRequestV1T();
      if (classification != null) {
        wrapper.setHasValue(true);
        SxbPublicMarketSignalSourcesClassificationRequestV1T target =
            new SxbPublicMarketSignalSourcesClassificationRequestV1T();
        target.setClassificationHash(classification.classificationHash());
        target.setMarketId(classification.observation().marketId());
        target.setIndustryId(classification.observation().industryId());
        wrapper.setValue(target);
      } else {
        wrapper.setHasValue(false);
      }
      encodedClassifications[index] = wrapper;
    }
    setClassifications.accept(encodedClassifications);

    List<EconomyCompanyProjectionV1> companies = projections.companies();
    SxbPublicMarketSignalSourcesCompanyRequestV1T[] encodedCompanies =
        new SxbPublicMarketSignalSourcesCompanyRequestV1T[companies.size()];
    for (int index = 0; index < encodedCompanies.length; index++) {
      encodedCompanies[index] =
          companyRequest(Objects.requireNonNull(companies.get(index), "company"));
    }
    setCompanies.accept(encodedCompanies);
  }

  private static SxbPublicMarketSignalSourcesMarketRequestV1T marketRequest(
      GameMarketObservation market) {
    SxbPublicMarketSignalSourcesMarketRequestV1T target =
        new SxbPublicMarketSignalSourcesMarketRequestV1T();
    target.setMarketId(market.marketId());
    target.setFactionId(market.factionId());
    setNullable(
        target::setHasStabilityMilli,
        target::setStabilityMilliIsNull,
        market.stabilityMilli(),
        target::setStabilityMilli);
    setNullable(
        target::setHasNetIncomeMinorUnits,
        target::setNetIncomeMinorUnitsIsNull,
        market.netIncomeMinorUnits(),
        target::setNetIncomeMinorUnits);

    List<GameIndustryObservation> industries = market.industries();
    SxbOptionalPublicMarketSignalSourcesIndustryRequestV1T[] encodedIndustries =
        new SxbOptionalPublicMarketSignalSourcesIndustryRequestV1T[industries.size()];
    for (int index = 0; index < encodedIndustries.length; index++) {
      GameIndustryObservation industry = industries.get(index);
      SxbOptionalPublicMarketSignalSourcesIndustryRequestV1T wrapper =
          new SxbOptionalPublicMarketSignalSourcesIndustryRequestV1T();
      if (industry != null) {
        wrapper.setHasValue(true);
        SxbPublicMarketSignalSourcesIndustryRequestV1T value =
            new SxbPublicMarketSignalSourcesIndustryRequestV1T();
        value.setId(industry.id());
        value.setFunctional(industry.functional());
        value.setDisrupted(industry.disrupted());
        value.setBuilding(industry.building());
        value.setUpgrading(industry.upgrading());
        setNullable(
            value::setHasDisruptedDaysMilli,
            value::setDisruptedDaysMilliIsNull,
            industry.disruptedDaysMilli(),
            value::setDisruptedDaysMilli);
        value.setSupplyCommodityIds(industry.supplyCommodityIds().toArray(new String[0]));
        value.setDemandCommodityIds(industry.demandCommodityIds().toArray(new String[0]));
        wrapper.setValue(value);
      } else {
        wrapper.setHasValue(false);
      }
      encodedIndustries[index] = wrapper;
    }
    target.setIndustries(encodedIndustries);

    List<GameCommodityObservation> commodities = market.commodities();
    SxbPublicMarketSignalSourcesCommodityRequestV1T[] encodedCommodities =
        new SxbPublicMarketSignalSourcesCommodityRequestV1T[commodities.size()];
    for (int index = 0; index < encodedCommodities.length; index++) {
      GameCommodityObservation commodity =
          Objects.requireNonNull(commodities.get(index), "commodity");
      SxbPublicMarketSignalSourcesCommodityRequestV1T value =
          new SxbPublicMarketSignalSourcesCommodityRequestV1T();
      value.setId(commodity.id());
      value.setSourceModId(commodity.sourceModId());
      value.setDeficitUnits(commodity.deficitUnits());
      value.setExcessUnits(commodity.excessUnits());
      encodedCommodities[index] = value;
    }
    target.setCommodities(encodedCommodities);

    List<GameMarketConditionObservation> conditions = market.conditions();
    SxbPublicMarketSignalSourcesConditionRequestV1T[] encodedConditions =
        new SxbPublicMarketSignalSourcesConditionRequestV1T[conditions.size()];
    for (int index = 0; index < encodedConditions.length; index++) {
      GameMarketConditionObservation condition =
          Objects.requireNonNull(conditions.get(index), "condition");
      SxbPublicMarketSignalSourcesConditionRequestV1T value =
          new SxbPublicMarketSignalSourcesConditionRequestV1T();
      value.setConditionId(condition.conditionId());
      value.setInstanceId(condition.instanceId());
      value.setSourceHash(condition.sourceHash());
      value.setRelatedCommodityIds(condition.relatedCommodityIds().toArray(new String[0]));
      encodedConditions[index] = value;
    }
    target.setConditions(encodedConditions);
    return target;
  }

  private static SxbPublicMarketSignalSourcesCompanyRequestV1T companyRequest(
      EconomyCompanyProjectionV1 company) {
    SxbPublicMarketSignalSourcesCompanyRequestV1T target =
        new SxbPublicMarketSignalSourcesCompanyRequestV1T();
    target.setCompanyId(company.company().companyId());
    target.setFactionId(company.company().factionId());
    target.setInstrumentId(company.instrument().instrumentSpec().instrumentId());
    target.setRole(company.role().name());
    target.setIncomeKnownSumMinorUnits(company.income().knownSumMinorUnits());
    target.setIncomeSourceCount(company.income().sourceCount());
    target.setIncomePresentSourceCount(company.income().presentSourceCount());
    List<EconomyCompanyProjectionSourceV1> sources = company.sources();
    SxbPublicMarketSignalSourcesCompanySourceRequestV1T[] encoded =
        new SxbPublicMarketSignalSourcesCompanySourceRequestV1T[sources.size()];
    for (int index = 0; index < encoded.length; index++) {
      EconomyCompanyProjectionSourceV1 source =
          Objects.requireNonNull(sources.get(index), "company source");
      SxbPublicMarketSignalSourcesCompanySourceRequestV1T value =
          new SxbPublicMarketSignalSourcesCompanySourceRequestV1T();
      value.setMarketId(source.marketId());
      value.setClassificationHash(source.classificationHash());
      encoded[index] = value;
    }
    target.setSources(encoded);
    return target;
  }

  private static SxbPublicMarketSignalSourcesEventRequestV1T eventRequest(
      GamePublicEventObservation event) {
    SxbPublicMarketSignalSourcesEventRequestV1T target =
        new SxbPublicMarketSignalSourcesEventRequestV1T();
    target.setEventType(event.eventType());
    target.setEventId(event.eventId());
    target.setSourceHash(event.sourceHash());
    target.setMarketId(event.marketId());
    target.setFactionId(event.factionId());
    target.setRelatedCommodityIds(event.relatedCommodityIds().toArray(new String[0]));
    List<GamePriceUpdateObservation> updates = event.priceUpdates();
    SxbPublicMarketSignalSourcesPriceUpdateRequestV1T[] encoded =
        new SxbPublicMarketSignalSourcesPriceUpdateRequestV1T[updates.size()];
    for (int index = 0; index < encoded.length; index++) {
      GamePriceUpdateObservation update = Objects.requireNonNull(updates.get(index), "priceUpdate");
      SxbPublicMarketSignalSourcesPriceUpdateRequestV1T value =
          new SxbPublicMarketSignalSourcesPriceUpdateRequestV1T();
      value.setCommodityId(update.commodityId());
      value.setState(update.state().name());
      encoded[index] = value;
    }
    target.setPriceUpdates(encoded);
    return target;
  }

  private static SxbProductionPublicSignalAssemblyEventRequestV1T productionEventRequest(
      GamePublicEventObservation event) {
    SxbProductionPublicSignalAssemblyEventRequestV1T target =
        new SxbProductionPublicSignalAssemblyEventRequestV1T();
    target.setEventType(event.eventType());
    target.setEventId(event.eventId());
    target.setStage(event.stage());
    target.setMarketId(event.marketId());
    target.setFactionId(event.factionId());
    target.setSourceHash(event.sourceHash());
    target.setRelatedCommodityIds(event.relatedCommodityIds().toArray(new String[0]));
    List<GamePriceUpdateObservation> updates = event.priceUpdates();
    SxbProductionPublicSignalAssemblyPriceUpdateRequestV1T[] encoded =
        new SxbProductionPublicSignalAssemblyPriceUpdateRequestV1T[updates.size()];
    for (int index = 0; index < encoded.length; index++) {
      GamePriceUpdateObservation update = Objects.requireNonNull(updates.get(index), "priceUpdate");
      SxbProductionPublicSignalAssemblyPriceUpdateRequestV1T value =
          new SxbProductionPublicSignalAssemblyPriceUpdateRequestV1T();
      value.setSourceHash(update.sourceHash());
      value.setMarketId(update.marketId());
      value.setCommodityId(update.commodityId());
      value.setState(update.state().name());
      setNullable(
          value::setHasSupplyPriceRaw,
          value::setSupplyPriceRawIsNull,
          update.supplyPriceRaw(),
          value::setSupplyPriceRaw);
      setNullable(
          value::setHasDemandPriceRaw,
          value::setDemandPriceRawIsNull,
          update.demandPriceRaw(),
          value::setDemandPriceRaw);
      setNullable(
          value::setHasDemandRaw,
          value::setDemandRawIsNull,
          update.demandRaw(),
          value::setDemandRaw);
      setNullable(
          value::setHasAvailableRaw,
          value::setAvailableRawIsNull,
          update.availableRaw(),
          value::setAvailableRaw);
      value.setTimestamp(update.timestamp());
      encoded[index] = value;
    }
    target.setPriceUpdates(encoded);
    return target;
  }

  static Map<String, PublicMarketSignalBatchV1> parseSourceResponse(ResponseEnvelopeV1T response) {
    requireSuccessStatus(response, LiveStatus.ADAPTED, null);
    SxbOp131AdaptPublicMarketSignalSourcesResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp131(response);
    return mapBatches(result.getBatches());
  }

  static Map<String, PublicMarketSignalBatchV1> parseProductionResponse(
      ResponseEnvelopeV1T response, boolean persistedEventsAvailable) {
    if (persistedEventsAvailable) {
      requireSuccessStatus(response, LiveStatus.ADAPTED, null);
    } else {
      requireSuccessStatus(
          response, LiveStatus.ADAPTED_DEGRADED, PERSISTED_EVENTS_UNAVAILABLE_DIAGNOSTIC);
    }
    SxbOp139AssembleProductionPublicMarketSignalsResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp139(response);
    return mapBatches(result.getBatches());
  }

  private static void requireSuccessStatus(
      ResponseEnvelopeV1T response, int expectedStatus, String expectedDiagnostic) {
    Objects.requireNonNull(response, "public market signal response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = diagnostic(response);
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != expectedStatus
        || !Objects.equals(expectedDiagnostic, response.getDiagnosticCode())) {
      throw new IllegalStateException("public market signal source success payload is invalid");
    }
  }

  private static Map<String, PublicMarketSignalBatchV1> mapBatches(
      SxbPublicMarketSignalSourcesBatchViewV1T[] batches) {
    if (batches == null) {
      throw new IllegalStateException("public market signal source batches are missing");
    }
    TreeMap<String, PublicMarketSignalBatchV1> result =
        new TreeMap<String, PublicMarketSignalBatchV1>();
    for (SxbPublicMarketSignalSourcesBatchViewV1T batch : batches) {
      if (batch == null) {
        throw new IllegalStateException("public market signal source batch is missing");
      }
      PublicMarketSignalBatchV1 mapped = mapBatch(batch);
      if (result.put(mapped.instrumentId(), mapped) != null) {
        throw new IllegalStateException(
            "public market signal source response contains duplicate instruments");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  private static PublicMarketSignalBatchV1 mapBatch(
      SxbPublicMarketSignalSourcesBatchViewV1T source) {
    String instrumentId = requireText(source.getInstrumentId(), "instrumentId");
    String batchHash = requireSha256(source.getBatchHash(), "batchHash");
    SxbPublicMarketSignalSourcesSignalViewV1T[] rawSignals = source.getSignals();
    if (rawSignals == null || rawSignals.length == 0) {
      throw new IllegalStateException("public market signal source batch signals are invalid");
    }
    List<PublicMarketSignalV1> signals = new ArrayList<PublicMarketSignalV1>(rawSignals.length);
    for (SxbPublicMarketSignalSourcesSignalViewV1T signal : rawSignals) {
      if (signal == null) {
        throw new IllegalStateException("public market signal source signal is missing");
      }
      signals.add(mapSignal(signal));
    }
    return PublicMarketSignalBatchV1.fromRustProjection(instrumentId, signals, batchHash);
  }

  private static PublicMarketSignalV1 mapSignal(SxbPublicMarketSignalSourcesSignalViewV1T source) {
    if (source.getSchemaVersion() != 1L || source.getCanonicalEncodingVersion() != 1L) {
      throw new IllegalStateException("public market signal source signal schema is unsupported");
    }
    if (source.getHasCapacityLossPpm()
        || source.getHasOutputLossPpm()
        || source.getHasRouteDisruptionPpm()
        || source.getHasMarketAccessLossPpm()
        || source.getHasExpectedDamageBps()
        || source.getHasWarIntensityPpm()) {
      throw new IllegalStateException("public market signal source optional fields must be absent");
    }
    PublicMarketSignalKindV1 kind;
    try {
      kind = PublicMarketSignalKindV1.valueOf(requireText(source.getKind(), "kind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("public market signal source kind is unsupported", failure);
    }
    String sourceHash = requireSha256(source.getSourceHash(), "sourceHash");
    try {
      return PublicMarketSignalV1.fromRustProjection(
          MarketSchemaVersions.SCHEMA_VERSION,
          MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
          kind,
          requireText(source.getSourceId(), "sourceId"),
          source.getSourceDay(),
          requireText(source.getMarketId(), "marketId"),
          requireText(source.getFactionId(), "factionId"),
          Optional.ofNullable(source.getRelatedCommodityId())
              .map(value -> requireText(value, "relatedCommodityId")),
          RatePpm.ofPpm(source.getAttentionDeltaPpm()),
          RateBps.ofMinorUnits(source.getPressureDeltaBps()),
          RatePpm.ofUnitInterval(source.getFactionActivationPpm()),
          RatePpm.ofUnitInterval(source.getLiquidityReductionPpm()),
          RatePpm.ofUnitInterval(source.getSourceWeightPpm()),
          Optional.<RatePpm>empty(),
          Optional.<RatePpm>empty(),
          Optional.<RatePpm>empty(),
          Optional.<RatePpm>empty(),
          Optional.<RateBps>empty(),
          Optional.<RatePpm>empty(),
          source.getExpiresAfterDays(),
          RateBps.ofMinorUnits(source.getEffectivePressureDeltaBps()),
          sourceHash);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "public market signal source signal violates DTO contract", failure);
    }
  }

  private static void setNullable(
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.Consumer<Boolean> setIsNull,
      OptionalLong value,
      java.util.function.LongConsumer setValue) {
    Objects.requireNonNull(value, "optional value");
    setHas.accept(Boolean.TRUE);
    setIsNull.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      setValue.accept(value.getAsLong());
    }
  }

  private static String diagnostic(ResponseEnvelopeV1T response) {
    String code = response.getDiagnosticCode();
    if (code == null || code.trim().isEmpty()) {
      code = response.getDiagnostic();
    }
    return code == null || code.trim().isEmpty() ? "SXB-PUBLIC-SIGNAL-SOURCE" : code;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException(
          "public market signal source " + label + " must be a non-empty string");
    }
    return value;
  }

  private static String requireSha256(String value, String label) {
    String parsed = requireText(value, label);
    if (!parsed.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(
          "public market signal source " + label + " must be a lower-case SHA-256 digest");
    }
    return parsed;
  }
}
