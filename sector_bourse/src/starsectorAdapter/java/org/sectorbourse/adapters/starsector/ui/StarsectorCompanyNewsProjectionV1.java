/*
 * 职责：把公司条件资讯与公开资讯流输入映射为 Rust ABI78/79 typed DTO，并回映原始 DTO。
 * 边界：只复制观察/信号/档案字段并按哈希或 ID 映射，不筛选、排序或计算来源 ID。
 * 失败语义：Rust 拒绝、未知映射引用或畸形结构 fail-closed。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketConditionObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCompanyNewsProjectionArchiveRequestV1T;
import sxb.protocol.SxbCompanyNewsProjectionCommodityRequestV1T;
import sxb.protocol.SxbCompanyNewsProjectionConditionRequestV1T;
import sxb.protocol.SxbCompanyNewsProjectionConditionRowResultV1T;
import sxb.protocol.SxbCompanyNewsProjectionFeedRowResultV1T;
import sxb.protocol.SxbCompanyNewsProjectionMarketRequestV1T;
import sxb.protocol.SxbCompanyNewsProjectionSignalRequestV1T;
import sxb.protocol.SxbOp078ProjectCompanyConditionNewsRowsRequestV1T;
import sxb.protocol.SxbOp078ProjectCompanyConditionNewsRowsResultV1T;
import sxb.protocol.SxbOp079ProjectCompanyNewsFeedRequestV1T;
import sxb.protocol.SxbOp079ProjectCompanyNewsFeedResultV1T;

/** 公司条件资讯和公开资讯流的 Starsector Rust 端口。 */
final class StarsectorCompanyNewsProjectionV1 {
  @FunctionalInterface
  interface ConditionDelivery {
    ResponseEnvelopeV1T invoke(SxbOp078ProjectCompanyConditionNewsRowsRequestV1T request);
  }

  @FunctionalInterface
  interface FeedDelivery {
    ResponseEnvelopeV1T invoke(SxbOp079ProjectCompanyNewsFeedRequestV1T request);
  }

  static final StarsectorCompanyNewsProjectionV1 INSTANCE =
      new StarsectorCompanyNewsProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_COMPANY_CONDITION_NEWS_ROWS,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "company-condition-news"),
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_COMPANY_NEWS_FEED,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "company-news-feed:" + request.getGameDay()));

  private final ConditionDelivery conditionDelivery;
  private final FeedDelivery feedDelivery;

  StarsectorCompanyNewsProjectionV1(
      ConditionDelivery conditionDelivery, FeedDelivery feedDelivery) {
    this.conditionDelivery = Objects.requireNonNull(conditionDelivery, "conditionDelivery");
    this.feedDelivery = Objects.requireNonNull(feedDelivery, "feedDelivery");
  }

  List<CompanyConditionNewsRowsV1.RowV1> projectConditions(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      int limit,
      boolean filterByGameDay) {
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(signals, "signals");
    Map<String, PublicMarketSignalV1> byHash = signalsByHash(signals);
    SxbOp078ProjectCompanyConditionNewsRowsRequestV1T request =
        encodeConditionRequest(markets, signals, gameDay, limit, filterByGameDay);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              conditionDelivery.invoke(request), "company condition news response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company condition news native call failed", failure);
    }
    return parseConditionRows(response, byHash);
  }

  CompanyNewsFeedV1.FeedV1 project(
      List<GameMarketObservation> markets, List<PublicMarketSignalV1> signals, long gameDay) {
    return projectFeed(markets, signals, gameDay, null, null);
  }

  CompanyNewsFeedV1.FeedV1 projectWithHistory(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      CompanyNewsArchiveSnapshotV1 archive,
      String companyId) {
    Objects.requireNonNull(archive, "archive");
    Objects.requireNonNull(companyId, "companyId");
    return projectFeed(markets, signals, gameDay, archive, companyId);
  }

  private CompanyNewsFeedV1.FeedV1 projectFeed(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      CompanyNewsArchiveSnapshotV1 archive,
      String companyId) {
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(signals, "signals");
    Map<String, PublicMarketSignalV1> signalsByHash = signalsByHash(signals);
    Map<String, CompanyNewsArchiveEntryV1> archiveById =
        archive == null ? Collections.emptyMap() : archiveEntriesById(archive);
    SxbOp079ProjectCompanyNewsFeedRequestV1T request =
        encodeFeedRequest(markets, signals, gameDay, archive, companyId);
    final ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(feedDelivery.invoke(request), "company news feed response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company news feed native call failed", failure);
    }
    return parseFeed(response, gameDay, signalsByHash, archiveById);
  }

  static SxbOp078ProjectCompanyConditionNewsRowsRequestV1T encodeConditionRequest(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      int limit,
      boolean filterByGameDay) {
    SxbOp078ProjectCompanyConditionNewsRowsRequestV1T request =
        new SxbOp078ProjectCompanyConditionNewsRowsRequestV1T();
    request.setMarkets(encodeMarkets(markets));
    request.setSignals(encodeSignals(signals));
    request.setGameDay(gameDay);
    request.setFilterByGameDay(filterByGameDay);
    request.setLimit(limit);
    return request;
  }

  static SxbOp079ProjectCompanyNewsFeedRequestV1T encodeFeedRequest(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      CompanyNewsArchiveSnapshotV1 archive,
      String companyId) {
    SxbOp079ProjectCompanyNewsFeedRequestV1T request =
        new SxbOp079ProjectCompanyNewsFeedRequestV1T();
    request.setMarkets(encodeMarkets(markets));
    request.setSignals(encodeSignals(signals));
    request.setGameDay(gameDay);
    request.setCompanyId(companyId);
    List<CompanyNewsArchiveEntryV1> entries =
        archive == null ? Collections.emptyList() : archive.entries();
    SxbCompanyNewsProjectionArchiveRequestV1T[] encoded =
        new SxbCompanyNewsProjectionArchiveRequestV1T[entries.size()];
    for (int index = 0; index < encoded.length; index++) {
      CompanyNewsArchiveEntryV1 source =
          Objects.requireNonNull(entries.get(index), "archive entry");
      SxbCompanyNewsProjectionArchiveRequestV1T item =
          new SxbCompanyNewsProjectionArchiveRequestV1T();
      item.setEntryId(source.entryId());
      item.setSourceId(source.sourceId());
      item.setCompanyId(source.companyId());
      item.setGameDay(source.gameDay());
      item.setKind(source.kind().name());
      item.setSourceHash(source.sourceHash());
      item.setSignalKind(source.signalKind().map(Enum::name).orElse(null));
      item.setMarketId(source.marketId().orElse(null));
      item.setLifecycleReason(source.lifecycleReason().map(Enum::name).orElse(null));
      encoded[index] = item;
    }
    request.setArchiveEntries(encoded);
    return request;
  }

  private static SxbCompanyNewsProjectionMarketRequestV1T[] encodeMarkets(
      List<GameMarketObservation> markets) {
    List<SxbCompanyNewsProjectionMarketRequestV1T> output =
        new ArrayList<SxbCompanyNewsProjectionMarketRequestV1T>(markets.size());
    for (GameMarketObservation market : markets) {
      if (market == null) {
        continue;
      }
      SxbCompanyNewsProjectionMarketRequestV1T item =
          new SxbCompanyNewsProjectionMarketRequestV1T();
      item.setMarketId(market.marketId());
      item.setName(market.name());
      List<GameMarketConditionObservation> conditions = market.conditions();
      SxbCompanyNewsProjectionConditionRequestV1T[] encodedConditions =
          new SxbCompanyNewsProjectionConditionRequestV1T[conditions.size()];
      for (int index = 0; index < encodedConditions.length; index++) {
        GameMarketConditionObservation condition =
            Objects.requireNonNull(conditions.get(index), "condition");
        SxbCompanyNewsProjectionConditionRequestV1T conditionWire =
            new SxbCompanyNewsProjectionConditionRequestV1T();
        conditionWire.setConditionId(condition.conditionId());
        conditionWire.setInstanceId(condition.instanceId());
        conditionWire.setDisplayName(condition.displayName());
        conditionWire.setRelatedCommodityIds(
            condition.relatedCommodityIds().toArray(new String[0]));
        encodedConditions[index] = conditionWire;
      }
      item.setConditions(encodedConditions);

      List<GameCommodityObservation> commodities = market.commodities();
      SxbCompanyNewsProjectionCommodityRequestV1T[] encodedCommodities =
          new SxbCompanyNewsProjectionCommodityRequestV1T[commodities.size()];
      for (int index = 0; index < encodedCommodities.length; index++) {
        GameCommodityObservation commodity =
            Objects.requireNonNull(commodities.get(index), "commodity");
        SxbCompanyNewsProjectionCommodityRequestV1T commodityWire =
            new SxbCompanyNewsProjectionCommodityRequestV1T();
        commodityWire.setId(commodity.id());
        commodityWire.setDisplayName(commodity.displayName());
        commodityWire.setSourceModId(commodity.sourceModId());
        encodedCommodities[index] = commodityWire;
      }
      item.setCommodities(encodedCommodities);
      output.add(item);
    }
    return output.toArray(new SxbCompanyNewsProjectionMarketRequestV1T[0]);
  }

  private static SxbCompanyNewsProjectionSignalRequestV1T[] encodeSignals(
      List<PublicMarketSignalV1> signals) {
    SxbCompanyNewsProjectionSignalRequestV1T[] output =
        new SxbCompanyNewsProjectionSignalRequestV1T[signals.size()];
    for (int index = 0; index < output.length; index++) {
      PublicMarketSignalV1 source = Objects.requireNonNull(signals.get(index), "signal");
      SxbCompanyNewsProjectionSignalRequestV1T target =
          new SxbCompanyNewsProjectionSignalRequestV1T();
      target.setSourceId(source.sourceId());
      target.setSourceHash(source.sourceHash());
      target.setMarketId(source.marketId());
      target.setSourceDay(source.sourceDay());
      target.setExpiresAfterDays(source.expiresAfterDays());
      output[index] = target;
    }
    return output;
  }

  static List<CompanyConditionNewsRowsV1.RowV1> parseConditionRows(
      ResponseEnvelopeV1T response, Map<String, PublicMarketSignalV1> signalsByHash) {
    requireProjected(response, "company condition news");
    SxbOp078ProjectCompanyConditionNewsRowsResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp078(response);
    SxbCompanyNewsProjectionConditionRowResultV1T[] rows = result.getRows();
    if (rows == null) {
      throw new IllegalStateException("company condition news rows are missing");
    }
    List<CompanyConditionNewsRowsV1.RowV1> output =
        new ArrayList<CompanyConditionNewsRowsV1.RowV1>(rows.length);
    for (SxbCompanyNewsProjectionConditionRowResultV1T row : rows) {
      if (row == null) {
        throw new IllegalStateException("company condition news row is missing");
      }
      String eventText = requiredString(row.getEventText(), "eventText");
      String marketName = nonNullString(row.getMarketName(), "marketName");
      String signalHash = optionalString(row.getSignalSourceHash(), "signalSourceHash");
      Optional<PublicMarketSignalV1> signal =
          signalHash == null ? Optional.empty() : mappedSignal(signalsByHash, signalHash);
      output.add(new CompanyConditionNewsRowsV1.RowV1(eventText, marketName, signal));
    }
    return Collections.unmodifiableList(output);
  }

  static CompanyNewsFeedV1.FeedV1 parseFeed(
      ResponseEnvelopeV1T response,
      long gameDay,
      Map<String, PublicMarketSignalV1> signalsByHash,
      Map<String, CompanyNewsArchiveEntryV1> archiveById) {
    requireProjected(response, "company news feed");
    SxbOp079ProjectCompanyNewsFeedResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp079(response);
    SxbCompanyNewsProjectionFeedRowResultV1T[] rows = result.getRows();
    if (rows == null) {
      throw new IllegalStateException("company news feed rows are missing");
    }
    List<CompanyNewsFeedV1.RowV1> output = new ArrayList<CompanyNewsFeedV1.RowV1>(rows.length);
    for (SxbCompanyNewsProjectionFeedRowResultV1T row : rows) {
      if (row == null) {
        throw new IllegalStateException("company news feed row is missing");
      }
      CompanyNewsFeedV1.RowV1.KindV1 kind;
      try {
        kind = CompanyNewsFeedV1.RowV1.KindV1.valueOf(requiredString(row.getKind(), "kind"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("company news feed row kind is invalid", failure);
      }
      if (row.getDay() < 0L) {
        throw new IllegalStateException("company news feed row day is invalid");
      }
      String eventText = requiredString(row.getEventText(), "eventText");
      String marketName = nonNullString(row.getMarketName(), "marketName");
      String signalHash = optionalString(row.getSignalSourceHash(), "signalSourceHash");
      String archiveEntryId = optionalString(row.getArchiveEntryId(), "archiveEntryId");
      Optional<PublicMarketSignalV1> signal =
          signalHash == null ? Optional.empty() : mappedSignal(signalsByHash, signalHash);
      Optional<CompanyNewsArchiveEntryV1> archiveEntry =
          archiveEntryId == null ? Optional.empty() : mappedArchive(archiveById, archiveEntryId);
      requireRowReferences(kind, signal.isPresent(), archiveEntry.isPresent());
      output.add(
          new CompanyNewsFeedV1.RowV1(
              kind, row.getDay(), eventText, marketName, signal, archiveEntry));
    }
    return new CompanyNewsFeedV1.FeedV1(output, gameDay);
  }

  private static void requireProjected(ResponseEnvelopeV1T response, String label) {
    Objects.requireNonNull(response, label + " response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.isEmpty()) {
        throw new IllegalStateException(label + " failure payload is inconsistent");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.PROJECTED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException(label + " success payload is inconsistent");
    }
  }

  private static Map<String, PublicMarketSignalV1> signalsByHash(
      List<PublicMarketSignalV1> signals) {
    Map<String, PublicMarketSignalV1> result = new LinkedHashMap<String, PublicMarketSignalV1>();
    for (PublicMarketSignalV1 signal : signals) {
      PublicMarketSignalV1 checked = Objects.requireNonNull(signal, "signal");
      result.putIfAbsent(checked.sourceHash(), checked);
    }
    return result;
  }

  private static Map<String, CompanyNewsArchiveEntryV1> archiveEntriesById(
      CompanyNewsArchiveSnapshotV1 archive) {
    Map<String, CompanyNewsArchiveEntryV1> result =
        new LinkedHashMap<String, CompanyNewsArchiveEntryV1>();
    for (CompanyNewsArchiveEntryV1 entry : archive.entries()) {
      result.put(entry.entryId(), entry);
    }
    return result;
  }

  private static Optional<PublicMarketSignalV1> mappedSignal(
      Map<String, PublicMarketSignalV1> signalsByHash, String hash) {
    PublicMarketSignalV1 signal = signalsByHash.get(hash);
    if (signal == null) {
      throw new IllegalStateException("company news returned unknown signal hash " + hash);
    }
    return Optional.of(signal);
  }

  private static Optional<CompanyNewsArchiveEntryV1> mappedArchive(
      Map<String, CompanyNewsArchiveEntryV1> archiveById, String entryId) {
    CompanyNewsArchiveEntryV1 entry = archiveById.get(entryId);
    if (entry == null) {
      throw new IllegalStateException("company news returned unknown archive entry " + entryId);
    }
    return Optional.of(entry);
  }

  private static void requireRowReferences(
      CompanyNewsFeedV1.RowV1.KindV1 kind, boolean hasSignal, boolean hasArchive) {
    switch (kind) {
      case CURRENT_CONDITION:
      case PUBLIC_SIGNAL:
        if (hasArchive || (kind == CompanyNewsFeedV1.RowV1.KindV1.PUBLIC_SIGNAL && !hasSignal)) {
          throw new IllegalStateException("company news active row references are inconsistent");
        }
        break;
      case ARCHIVED_SIGNAL:
      case LIFECYCLE_EVENT:
        if (!hasArchive || hasSignal) {
          throw new IllegalStateException("company news archive row references are inconsistent");
        }
        break;
      default:
        throw new IllegalStateException("company news row kind is unsupported");
    }
  }

  private static String optionalString(String value, String label) {
    return value == null ? null : requiredString(value, label);
  }

  private static String requiredString(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("company news " + label + " is invalid");
    }
    return value;
  }

  private static String nonNullString(String value, String label) {
    if (value == null) {
      throw new IllegalStateException("company news " + label + " is invalid");
    }
    return value;
  }
}
