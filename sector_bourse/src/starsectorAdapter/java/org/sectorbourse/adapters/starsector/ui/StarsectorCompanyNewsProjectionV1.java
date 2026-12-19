/*
 * 职责：把公司条件资讯与公开资讯流的最小输入转发给 Rust ABI78/79，并回映原始信号与档案 DTO。
 * 边界：只序列化观察/信号/档案字段、严格解析和按哈希或 ID 映射，不筛选、排序或计算来源 ID。
 * 失败语义：Rust 拒绝、畸形协议或未知映射引用 fail-closed，禁止回退到 Java 资讯算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketConditionObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 公司条件资讯和公开资讯流的 Starsector Rust 端口。 */
final class StarsectorCompanyNewsProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "rows", "diagnosticCode")));
  private static final Set<String> CONDITION_ROW_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(Arrays.asList("eventText", "marketName", "signalSourceHash")));
  private static final Set<String> FEED_ROW_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "kind", "day", "eventText", "marketName", "signalSourceHash", "archiveEntryId")));

  static final StarsectorCompanyNewsProjectionV1 INSTANCE =
      new StarsectorCompanyNewsProjectionV1(
          SectorBourseNativeBridge::projectCompanyConditionNewsRows,
          SectorBourseNativeBridge::projectCompanyNewsFeed);

  private final UnaryOperator<String> conditionCall;
  private final UnaryOperator<String> feedCall;

  StarsectorCompanyNewsProjectionV1(
      UnaryOperator<String> conditionCall, UnaryOperator<String> feedCall) {
    this.conditionCall = Objects.requireNonNull(conditionCall, "conditionCall");
    this.feedCall = Objects.requireNonNull(feedCall, "feedCall");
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
    String response;
    try {
      response =
          conditionCall.apply(
              conditionRequestJson(markets, signals, gameDay, limit, filterByGameDay));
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
        archive == null ? Collections.emptyMap() : archiveEntriesById(archive, companyId);
    String response;
    try {
      response = feedCall.apply(feedRequestJson(markets, signals, gameDay, archive, companyId));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("company news feed native call failed", failure);
    }
    return parseFeed(response, gameDay, signalsByHash, archiveById);
  }

  static String conditionRequestJson(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      int limit,
      boolean filterByGameDay) {
    StringBuilder request = new StringBuilder(512).append("{\"markets\":");
    appendMarkets(request, markets);
    request.append(",\"signals\":");
    appendSignals(request, signals);
    return request
        .append(",\"gameDay\":")
        .append(gameDay)
        .append(",\"filterByGameDay\":")
        .append(filterByGameDay)
        .append(",\"limit\":")
        .append(limit)
        .append('}')
        .toString();
  }

  static String feedRequestJson(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      CompanyNewsArchiveSnapshotV1 archive,
      String companyId) {
    StringBuilder request = new StringBuilder(768).append("{\"markets\":");
    appendMarkets(request, markets);
    request.append(",\"signals\":");
    appendSignals(request, signals);
    request
        .append(",\"gameDay\":")
        .append(gameDay)
        .append(",\"companyId\":")
        .append(companyId == null ? "null" : quoted(companyId))
        .append(",\"archiveEntries\":[");
    if (archive != null) {
      int index = 0;
      for (CompanyNewsArchiveEntryV1 entry : archive.entriesForCompany(companyId)) {
        if (index++ > 0) {
          request.append(',');
        }
        request
            .append("{\"entryId\":")
            .append(quoted(entry.entryId()))
            .append(",\"companyId\":")
            .append(quoted(entry.companyId()))
            .append(",\"gameDay\":")
            .append(entry.gameDay())
            .append(",\"kind\":")
            .append(quoted(entry.kind().name()))
            .append(",\"sourceHash\":")
            .append(quoted(entry.sourceHash()))
            .append(",\"signalKind\":")
            .append(
                entry.signalKind().isPresent() ? quoted(entry.signalKind().get().name()) : "null")
            .append(",\"marketId\":")
            .append(entry.marketId().isPresent() ? quoted(entry.marketId().get()) : "null")
            .append(",\"lifecycleReason\":")
            .append(
                entry.lifecycleReason().isPresent()
                    ? quoted(entry.lifecycleReason().get().name())
                    : "null")
            .append('}');
      }
    }
    return request.append("]}").toString();
  }

  static List<CompanyConditionNewsRowsV1.RowV1> parseConditionRows(
      String response, Map<String, PublicMarketSignalV1> signalsByHash) {
    Map<String, Object> root = strictRoot(response, "company condition news");
    List<?> rows = projectedRows(root, "company condition news");
    List<CompanyConditionNewsRowsV1.RowV1> result =
        new ArrayList<CompanyConditionNewsRowsV1.RowV1>(rows.size());
    for (Object value : rows) {
      Map<?, ?> row = strictObject(value, CONDITION_ROW_FIELDS, "condition news row");
      String eventText = requiredString(row.get("eventText"), "eventText");
      String marketName = nonNullString(row.get("marketName"), "marketName");
      String signalHash = optionalString(row.get("signalSourceHash"), "signalSourceHash");
      Optional<PublicMarketSignalV1> signal =
          signalHash == null ? Optional.empty() : mappedSignal(signalsByHash, signalHash);
      result.add(new CompanyConditionNewsRowsV1.RowV1(eventText, marketName, signal));
    }
    return Collections.unmodifiableList(result);
  }

  static CompanyNewsFeedV1.FeedV1 parseFeed(
      String response,
      long gameDay,
      Map<String, PublicMarketSignalV1> signalsByHash,
      Map<String, CompanyNewsArchiveEntryV1> archiveById) {
    Map<String, Object> root = strictRoot(response, "company news feed");
    List<?> rows = projectedRows(root, "company news feed");
    List<CompanyNewsFeedV1.RowV1> result = new ArrayList<CompanyNewsFeedV1.RowV1>(rows.size());
    for (Object value : rows) {
      Map<?, ?> row = strictObject(value, FEED_ROW_FIELDS, "news feed row");
      CompanyNewsFeedV1.RowV1.KindV1 kind;
      try {
        kind = CompanyNewsFeedV1.RowV1.KindV1.valueOf(requiredString(row.get("kind"), "kind"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("company news feed row kind is invalid", failure);
      }
      Object dayValue = row.get("day");
      if (!(dayValue instanceof Long) || ((Long) dayValue).longValue() < 0L) {
        throw new IllegalStateException("company news feed row day is invalid");
      }
      String eventText = requiredString(row.get("eventText"), "eventText");
      String marketName = nonNullString(row.get("marketName"), "marketName");
      String signalHash = optionalString(row.get("signalSourceHash"), "signalSourceHash");
      String archiveEntryId = optionalString(row.get("archiveEntryId"), "archiveEntryId");
      Optional<PublicMarketSignalV1> signal =
          signalHash == null ? Optional.empty() : mappedSignal(signalsByHash, signalHash);
      Optional<CompanyNewsArchiveEntryV1> archiveEntry =
          archiveEntryId == null ? Optional.empty() : mappedArchive(archiveById, archiveEntryId);
      requireRowReferences(kind, signal.isPresent(), archiveEntry.isPresent());
      result.add(
          new CompanyNewsFeedV1.RowV1(
              kind, ((Long) dayValue).longValue(), eventText, marketName, signal, archiveEntry));
    }
    return new CompanyNewsFeedV1.FeedV1(result, gameDay);
  }

  private static void appendMarkets(StringBuilder request, List<GameMarketObservation> markets) {
    request.append('[');
    int index = 0;
    for (GameMarketObservation market : markets) {
      if (market == null) {
        continue;
      }
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"marketId\":")
          .append(quoted(market.marketId()))
          .append(",\"name\":")
          .append(quoted(market.name()))
          .append(",\"conditions\":[");
      int conditionIndex = 0;
      for (GameMarketConditionObservation condition : market.conditions()) {
        if (conditionIndex++ > 0) {
          request.append(',');
        }
        request
            .append("{\"conditionId\":")
            .append(quoted(condition.conditionId()))
            .append(",\"instanceId\":")
            .append(quoted(condition.instanceId()))
            .append(",\"displayName\":")
            .append(quoted(condition.displayName()))
            .append(",\"relatedCommodityIds\":[");
        int relatedIndex = 0;
        for (String related : condition.relatedCommodityIds()) {
          if (relatedIndex++ > 0) {
            request.append(',');
          }
          request.append(quoted(related));
        }
        request.append("]}");
      }
      request.append("],\"commodities\":[");
      int commodityIndex = 0;
      for (GameCommodityObservation commodity : market.commodities()) {
        if (commodityIndex++ > 0) {
          request.append(',');
        }
        request
            .append("{\"id\":")
            .append(quoted(commodity.id()))
            .append(",\"displayName\":")
            .append(quoted(commodity.displayName()))
            .append(",\"sourceModId\":")
            .append(quoted(commodity.sourceModId()))
            .append('}');
      }
      request.append("]}");
    }
    request.append(']');
  }

  private static void appendSignals(StringBuilder request, List<PublicMarketSignalV1> signals) {
    request.append('[');
    int index = 0;
    for (PublicMarketSignalV1 signal : signals) {
      PublicMarketSignalV1 checked = Objects.requireNonNull(signal, "signal");
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"sourceId\":")
          .append(quoted(checked.sourceId()))
          .append(",\"sourceHash\":")
          .append(quoted(checked.sourceHash()))
          .append(",\"marketId\":")
          .append(quoted(checked.marketId()))
          .append(",\"sourceDay\":")
          .append(checked.sourceDay())
          .append(",\"expiresAfterDays\":")
          .append(checked.expiresAfterDays())
          .append('}');
    }
    request.append(']');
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
      CompanyNewsArchiveSnapshotV1 archive, String companyId) {
    Map<String, CompanyNewsArchiveEntryV1> result =
        new LinkedHashMap<String, CompanyNewsArchiveEntryV1>();
    for (CompanyNewsArchiveEntryV1 entry : archive.entriesForCompany(companyId)) {
      result.put(entry.entryId(), entry);
    }
    return result;
  }

  private static Map<String, Object> strictRoot(String response, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException(label + " response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException(label + " response schema is unsupported");
    }
    return root;
  }

  private static List<?> projectedRows(Map<String, Object> root, String label) {
    Object status = root.get("status");
    Object rows = root.get("rows");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || !(rows instanceof List)
          || !((List<?>) rows).isEmpty()) {
        throw new IllegalStateException(label + " failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(rows instanceof List)) {
      throw new IllegalStateException(label + " success payload is inconsistent");
    }
    return (List<?>) rows;
  }

  private static Map<?, ?> strictObject(Object value, Set<String> fields, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " is not an object");
    }
    Map<?, ?> object = (Map<?, ?>) value;
    if (!object.keySet().equals(fields)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
    return object;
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

  private static String optionalString(Object value, String label) {
    if (value == null) {
      return null;
    }
    return requiredString(value, label);
  }

  private static String requiredString(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("company news " + label + " is invalid");
    }
    return (String) value;
  }

  private static String nonNullString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalStateException("company news " + label + " is invalid");
    }
    return (String) value;
  }

  private static String quoted(String value) {
    StringBuilder output = new StringBuilder(value.length() + 2).append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (character < 0x20) {
            output.append(
                String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(character)));
          } else {
            output.append(character);
          }
      }
    }
    return output.append('"').toString();
  }
}
