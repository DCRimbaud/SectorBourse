/*
 * 职责：把六类原始观察字段批量编码为 ABI138 生成 typed 请求并映射 Rust 返回的强类型投影。
 * 边界：不计算哈希、不合并停产证据、不访问游戏 API，也不构造动态字段树。
 * 失败语义：传输拒绝、响应缺失、条目数量不符或哈希格式非法均 fail closed，不返回半成品。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.SxbEconomyObservationAssemblyObservationCommodityRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationConditionRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationEventRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationIndustryRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationMarketRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyRequestV1KindV1;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

/** ABI138 批量来源投影适配器。 */
final class GameObservationSourceProjectionV1 {
  private final LiveRuntimeTypedCallV1 typedCall;

  GameObservationSourceProjectionV1() {
    this(LiveRuntimeTypedCallV1.nativeCall());
  }

  GameObservationSourceProjectionV1(LiveRuntimeTypedCallV1 typedCall) {
    this.typedCall = Objects.requireNonNull(typedCall, "typedCall");
  }

  List<MarketProjectionV1> projectMarkets(
      List<GameMarketObservation> markets,
      Map<
              GameIndustryObservation,
              List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          evidenceSources) {
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(evidenceSources, "evidenceSources");
    List<SxbEconomyObservationAssemblyObservationIndustryRequestV1T> industries =
        new ArrayList<SxbEconomyObservationAssemblyObservationIndustryRequestV1T>();
    List<SxbEconomyObservationAssemblyObservationCommodityRequestV1T> commodities =
        new ArrayList<SxbEconomyObservationAssemblyObservationCommodityRequestV1T>();
    List<SxbEconomyObservationAssemblyObservationConditionRequestV1T> conditions =
        new ArrayList<SxbEconomyObservationAssemblyObservationConditionRequestV1T>();
    List<SxbEconomyObservationAssemblyObservationMarketRequestV1T> marketRequests =
        new ArrayList<SxbEconomyObservationAssemblyObservationMarketRequestV1T>(markets.size());
    int[] industryCounts = new int[markets.size()];
    int[] commodityCounts = new int[markets.size()];
    int[] conditionCounts = new int[markets.size()];

    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      GameMarketObservation market = Objects.requireNonNull(markets.get(marketIndex), "market");
      int industryStart = industries.size();
      for (GameIndustryObservation industry : market.industries()) {
        GameIndustryObservation checked = Objects.requireNonNull(industry, "industry");
        List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> sources =
            evidenceSources.get(checked);
        industries.add(
            StarsectorEconomyTypedWireV1.toProjectionIndustry(
                checked,
                sources == null
                    ? Collections
                        .<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
                            emptyList()
                    : sources));
      }
      int commodityStart = commodities.size();
      for (GameCommodityObservation commodity : market.commodities()) {
        commodities.add(
            StarsectorEconomyTypedWireV1.toProjectionCommodity(
                Objects.requireNonNull(commodity, "commodity")));
      }
      int conditionStart = conditions.size();
      for (GameMarketConditionObservation condition : market.conditions()) {
        conditions.add(
            StarsectorEconomyTypedWireV1.toProjectionCondition(
                Objects.requireNonNull(condition, "condition")));
      }
      industryCounts[marketIndex] = industries.size() - industryStart;
      commodityCounts[marketIndex] = commodities.size() - commodityStart;
      conditionCounts[marketIndex] = conditions.size() - conditionStart;
      marketRequests.add(
          StarsectorEconomyTypedWireV1.toProjectionMarket(
              market,
              refs(industryStart, industryCounts[marketIndex]),
              refs(commodityStart, commodityCounts[marketIndex]),
              refs(conditionStart, conditionCounts[marketIndex])));
    }

    StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 response =
        invoke(
            industries,
            commodities,
            conditions,
            Collections.<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationEventRequestV1T>emptyList(),
            marketRequests);
    requireSize(response.industries(), industries.size(), "industries");
    requireSize(response.commodities(), commodities.size(), "commodities");
    requireSize(response.conditions(), conditions.size(), "conditions");
    requireSize(response.priceUpdates(), 0, "priceUpdates");
    requireSize(response.events(), 0, "events");
    requireSize(response.markets(), markets.size(), "markets");

    List<MarketProjectionV1> result = new ArrayList<MarketProjectionV1>(markets.size());
    int industryCursor = 0;
    int commodityCursor = 0;
    int conditionCursor = 0;
    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      List<IndustryProjectionV1> marketIndustries =
          new ArrayList<IndustryProjectionV1>(industryCounts[marketIndex]);
      for (int index = 0; index < industryCounts[marketIndex]; index++) {
        StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1.IndustryProjectionV1 source =
            response.industries().get(industryCursor++);
        marketIndustries.add(new IndustryProjectionV1(source.sourceHash(), source.evidence()));
      }
      List<String> marketCommodities = new ArrayList<String>(commodityCounts[marketIndex]);
      for (int index = 0; index < commodityCounts[marketIndex]; index++) {
        marketCommodities.add(response.commodities().get(commodityCursor++));
      }
      List<String> marketConditions = new ArrayList<String>(conditionCounts[marketIndex]);
      for (int index = 0; index < conditionCounts[marketIndex]; index++) {
        marketConditions.add(response.conditions().get(conditionCursor++));
      }
      result.add(
          new MarketProjectionV1(
              response.markets().get(marketIndex),
              marketIndustries,
              marketCommodities,
              marketConditions));
    }
    return Collections.unmodifiableList(result);
  }

  /**
   * 只投影市场与工业的组合，供每日公司观察合并停产证据。
   *
   * <p>该路径不发送商品、条件、价格更新与事件，也不把市场或工业来源哈希写回 Java；只保留 Rust 合并后的永久损伤与重启成本，避免与随后 ABI138 公司日装配重复投影全部来源。
   */
  List<IndustryProjectionV1> projectIndustryEvidence(
      List<GameMarketObservation> markets,
      Map<
              GameIndustryObservation,
              List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
          evidenceSources) {
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(evidenceSources, "evidenceSources");
    List<SxbEconomyObservationAssemblyObservationIndustryRequestV1T> industries =
        new ArrayList<SxbEconomyObservationAssemblyObservationIndustryRequestV1T>();
    List<SxbEconomyObservationAssemblyObservationMarketRequestV1T> marketRequests =
        new ArrayList<SxbEconomyObservationAssemblyObservationMarketRequestV1T>(markets.size());
    int[] industryCounts = new int[markets.size()];
    for (int marketIndex = 0; marketIndex < markets.size(); marketIndex++) {
      GameMarketObservation market = Objects.requireNonNull(markets.get(marketIndex), "market");
      int industryStart = industries.size();
      for (GameIndustryObservation industry : market.industries()) {
        GameIndustryObservation checked = Objects.requireNonNull(industry, "industry");
        List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> sources =
            evidenceSources.get(checked);
        industries.add(
            StarsectorEconomyTypedWireV1.toProjectionIndustry(
                checked,
                sources == null
                    ? Collections
                        .<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
                            emptyList()
                    : sources));
      }
      industryCounts[marketIndex] = industries.size() - industryStart;
      marketRequests.add(
          StarsectorEconomyTypedWireV1.toProjectionMarket(
              market, refs(industryStart, industryCounts[marketIndex]), new long[0], new long[0]));
    }
    StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 response =
        invoke(
            industries,
            Collections.<SxbEconomyObservationAssemblyObservationCommodityRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationConditionRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationEventRequestV1T>emptyList(),
            marketRequests);
    requireSize(response.industries(), industries.size(), "industries");
    requireSize(response.commodities(), 0, "commodities");
    requireSize(response.conditions(), 0, "conditions");
    requireSize(response.priceUpdates(), 0, "priceUpdates");
    requireSize(response.events(), 0, "events");
    requireSize(response.markets(), markets.size(), "markets");
    List<IndustryProjectionV1> result = new ArrayList<IndustryProjectionV1>(industries.size());
    for (StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1.IndustryProjectionV1 source :
        response.industries()) {
      result.add(new IndustryProjectionV1(source.sourceHash(), source.evidence()));
    }
    return Collections.unmodifiableList(result);
  }

  List<String> projectConditions(List<GameMarketConditionObservation> conditions) {
    Objects.requireNonNull(conditions, "conditions");
    List<SxbEconomyObservationAssemblyObservationConditionRequestV1T> encoded =
        new ArrayList<SxbEconomyObservationAssemblyObservationConditionRequestV1T>(
            conditions.size());
    for (GameMarketConditionObservation condition : conditions) {
      encoded.add(
          StarsectorEconomyTypedWireV1.toProjectionCondition(
              Objects.requireNonNull(condition, "condition")));
    }
    StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 response =
        invoke(
            Collections.<SxbEconomyObservationAssemblyObservationIndustryRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationCommodityRequestV1T>emptyList(),
            encoded,
            Collections.<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationEventRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationMarketRequestV1T>emptyList());
    requireSize(response.conditions(), encoded.size(), "conditions");
    requireSize(response.industries(), 0, "industries");
    requireSize(response.commodities(), 0, "commodities");
    requireSize(response.priceUpdates(), 0, "priceUpdates");
    requireSize(response.events(), 0, "events");
    requireSize(response.markets(), 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.conditions()));
  }

  List<String> projectCommodities(List<GameCommodityObservation> commodities) {
    Objects.requireNonNull(commodities, "commodities");
    List<SxbEconomyObservationAssemblyObservationCommodityRequestV1T> encoded =
        new ArrayList<SxbEconomyObservationAssemblyObservationCommodityRequestV1T>(
            commodities.size());
    for (GameCommodityObservation commodity : commodities) {
      encoded.add(
          StarsectorEconomyTypedWireV1.toProjectionCommodity(
              Objects.requireNonNull(commodity, "commodity")));
    }
    StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 response =
        invoke(
            Collections.<SxbEconomyObservationAssemblyObservationIndustryRequestV1T>emptyList(),
            encoded,
            Collections.<SxbEconomyObservationAssemblyObservationConditionRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationEventRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationMarketRequestV1T>emptyList());
    requireSize(response.commodities(), encoded.size(), "commodities");
    requireSize(response.industries(), 0, "industries");
    requireSize(response.conditions(), 0, "conditions");
    requireSize(response.priceUpdates(), 0, "priceUpdates");
    requireSize(response.events(), 0, "events");
    requireSize(response.markets(), 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.commodities()));
  }

  List<String> projectPriceUpdates(List<GamePriceUpdateObservation> updates) {
    Objects.requireNonNull(updates, "updates");
    List<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T> encoded =
        new ArrayList<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>(
            updates.size());
    for (GamePriceUpdateObservation update : updates) {
      encoded.add(
          StarsectorEconomyTypedWireV1.toProjectionPriceUpdate(
              Objects.requireNonNull(update, "update")));
    }
    StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 response =
        invoke(
            Collections.<SxbEconomyObservationAssemblyObservationIndustryRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationCommodityRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationConditionRequestV1T>emptyList(),
            encoded,
            Collections.<SxbEconomyObservationAssemblyObservationEventRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationMarketRequestV1T>emptyList());
    requireSize(response.priceUpdates(), encoded.size(), "priceUpdates");
    requireSize(response.industries(), 0, "industries");
    requireSize(response.commodities(), 0, "commodities");
    requireSize(response.conditions(), 0, "conditions");
    requireSize(response.events(), 0, "events");
    requireSize(response.markets(), 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.priceUpdates()));
  }

  List<String> projectEvents(List<GamePublicEventObservation> events) {
    Objects.requireNonNull(events, "events");
    List<SxbEconomyObservationAssemblyObservationEventRequestV1T> encoded =
        new ArrayList<SxbEconomyObservationAssemblyObservationEventRequestV1T>(events.size());
    for (GamePublicEventObservation event : events) {
      encoded.add(
          StarsectorEconomyTypedWireV1.toProjectionEvent(Objects.requireNonNull(event, "event")));
    }
    StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 response =
        invoke(
            Collections.<SxbEconomyObservationAssemblyObservationIndustryRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationCommodityRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationConditionRequestV1T>emptyList(),
            Collections.<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>emptyList(),
            encoded,
            Collections.<SxbEconomyObservationAssemblyObservationMarketRequestV1T>emptyList());
    requireSize(response.events(), encoded.size(), "events");
    requireSize(response.industries(), 0, "industries");
    requireSize(response.commodities(), 0, "commodities");
    requireSize(response.conditions(), 0, "conditions");
    requireSize(response.priceUpdates(), 0, "priceUpdates");
    requireSize(response.markets(), 0, "markets");
    return Collections.unmodifiableList(new ArrayList<String>(response.events()));
  }

  private StarsectorEconomyTypedWireV1.ObservationSourceProjectionV1 invoke(
      List<SxbEconomyObservationAssemblyObservationIndustryRequestV1T> industries,
      List<SxbEconomyObservationAssemblyObservationCommodityRequestV1T> commodities,
      List<SxbEconomyObservationAssemblyObservationConditionRequestV1T> conditions,
      List<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T> priceUpdates,
      List<SxbEconomyObservationAssemblyObservationEventRequestV1T> events,
      List<SxbEconomyObservationAssemblyObservationMarketRequestV1T> markets) {
    SxbOp138AssembleEconomyObservationRequestV1T request =
        new SxbOp138AssembleEconomyObservationRequestV1T();
    request.setTag(SxbEconomyObservationAssemblyRequestV1KindV1.ProjectObservationSources);
    request.setIndustries(
        industries.toArray(new SxbEconomyObservationAssemblyObservationIndustryRequestV1T[0]));
    request.setCommodities(
        commodities.toArray(new SxbEconomyObservationAssemblyObservationCommodityRequestV1T[0]));
    request.setConditions(
        conditions.toArray(new SxbEconomyObservationAssemblyObservationConditionRequestV1T[0]));
    request.setPriceUpdates(
        priceUpdates.toArray(new SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T[0]));
    request.setEvents(
        events.toArray(new SxbEconomyObservationAssemblyObservationEventRequestV1T[0]));
    request.setProjectObservationSourcesMarkets(
        markets.toArray(new SxbEconomyObservationAssemblyObservationMarketRequestV1T[0]));
    try {
      SxbOp138AssembleEconomyObservationResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp138(
              typedCall.invoke(
                  LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "abi138-project-sources"));
      if (result.getSourceProjection() == null
          || result.getClassification() != null
          || result.getCompanyDayObservation() != null) {
        throw new IllegalStateException("observation source projection payload is invalid");
      }
      return StarsectorEconomyTypedWireV1.fromSourceProjectionView(result.getSourceProjection());
    } catch (LiveRuntimeClientException failure) {
      throw StarsectorEconomyClassifierAdapter.translate(failure);
    }
  }

  private static long[] refs(int start, int count) {
    long[] result = new long[count];
    for (int index = 0; index < count; index++) {
      result[index] = start + index;
    }
    return result;
  }

  private static void requireSize(List<?> values, int expected, String label) {
    if (values.size() != expected) {
      throw new IllegalStateException(
          "observation source projection " + label + " count differs from request");
    }
  }

  static final class MarketProjectionV1 {
    private final String sourceHash;
    private final List<IndustryProjectionV1> industries;
    private final List<String> commodities;
    private final List<String> conditions;

    private MarketProjectionV1(
        String sourceHash,
        List<IndustryProjectionV1> industries,
        List<String> commodities,
        List<String> conditions) {
      this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
      this.industries =
          Collections.unmodifiableList(
              new ArrayList<IndustryProjectionV1>(
                  Objects.requireNonNull(industries, "industries")));
      this.commodities =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(commodities, "commodities")));
      this.conditions =
          Collections.unmodifiableList(
              new ArrayList<String>(Objects.requireNonNull(conditions, "conditions")));
    }

    String sourceHash() {
      return sourceHash;
    }

    List<IndustryProjectionV1> industries() {
      return industries;
    }

    List<String> commodities() {
      return commodities;
    }

    List<String> conditions() {
      return conditions;
    }
  }

  static final class IndustryProjectionV1 {
    private final String sourceHash;
    private final StarsectorIndustryDisruptionEvidenceV1 evidence;

    private IndustryProjectionV1(
        String sourceHash, StarsectorIndustryDisruptionEvidenceV1 evidence) {
      this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
      this.evidence = Objects.requireNonNull(evidence, "evidence");
    }

    String sourceHash() {
      return sourceHash;
    }

    StarsectorIndustryDisruptionEvidenceV1 evidence() {
      return evidence;
    }
  }
}
