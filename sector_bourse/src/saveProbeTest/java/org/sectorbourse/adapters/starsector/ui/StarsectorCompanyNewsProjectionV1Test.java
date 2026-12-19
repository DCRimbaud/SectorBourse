/*
 * 测试职责：验证公司条件资讯和公开资讯流端口的 ABI78/79 请求、回映和严格解析。
 * 边界：使用不可变观察/信号夹具和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketConditionObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

class StarsectorCompanyNewsProjectionV1Test {
  private static final String COMPANY_ID = "company-a";
  private static final long DAY = 40L;
  private static final String LIFECYCLE_HASH = repeat('b');

  @Test
  void forwardsConditionRowsAndMapsReturnedSignalByHash() {
    PublicMarketSignalV1 signal = signal("sxb.condition.food", DAY, 5);
    String response =
        "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"rows\":["
            + "{\"eventText\":\"Food shortage [Food]\",\"marketName\":\"Market A\","
            + "\"signalSourceHash\":\""
            + signal.sourceHash()
            + "\"}],\"diagnosticCode\":null}";
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyNewsProjectionV1 projection =
        new StarsectorCompanyNewsProjectionV1(
            request -> {
              captured.set(request);
              return response;
            },
            request -> {
              throw new AssertionError("feed operation must not run");
            });

    List<CompanyConditionNewsRowsV1.RowV1> rows =
        projection.projectConditions(
            Collections.singletonList(market()), Collections.singletonList(signal), DAY, 4, true);

    assertEquals(1, rows.size());
    assertEquals("Food shortage [Food]", rows.get(0).eventText());
    assertEquals(Optional.of(signal), rows.get(0).signal());
    assertTrue(captured.get().contains("\"filterByGameDay\":true"));
    assertTrue(captured.get().contains("\"limit\":4"));
    assertTrue(captured.get().contains("\"sourceHash\":\"" + signal.sourceHash() + "\""));
    assertEquals(78, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS);
  }

  @Test
  void forwardsHistoryAndMapsActiveAndArchivedRows() {
    PublicMarketSignalV1 signal = signal("sxb.condition.food", DAY, 5);
    String response =
        "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"rows\":["
            + "{\"kind\":\"CURRENT_CONDITION\",\"day\":40,"
            + "\"eventText\":\"Food shortage\",\"marketName\":\"Market A\","
            + "\"signalSourceHash\":\""
            + signal.sourceHash()
            + "\",\"archiveEntryId\":null},"
            + "{\"kind\":\"LIFECYCLE_EVENT\",\"day\":40,"
            + "\"eventText\":\"COMPANY_LISTED\",\"marketName\":\"\","
            + "\"signalSourceHash\":null,\"archiveEntryId\":\""
            + COMPANY_ID
            + ":LIFECYCLE_EVENT:"
            + LIFECYCLE_HASH
            + "\"}],\"diagnosticCode\":null}";
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyNewsProjectionV1 projection =
        new StarsectorCompanyNewsProjectionV1(
            request -> {
              throw new AssertionError("condition operation must not run");
            },
            request -> {
              captured.set(request);
              return response;
            });
    CompanyNewsArchiveEntryV1 lifecycle =
        CompanyNewsArchiveEntryV1.restore(
            COMPANY_ID,
            Optional.<String>empty(),
            DAY,
            0L,
            CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT,
            "company-listed",
            LIFECYCLE_HASH,
            Optional.<PublicMarketSignalKindV1>empty(),
            OptionalLong.empty(),
            Optional.of(CompanyLifecycleReasonCodeV1.COMPANY_LISTED));
    CompanyNewsArchiveSnapshotV1 archive =
        new CompanyNewsArchiveSnapshotV1(Collections.singletonList(lifecycle));

    CompanyNewsFeedV1.FeedV1 feed =
        projection.projectWithHistory(
            Collections.singletonList(market()),
            Collections.singletonList(signal),
            DAY,
            archive,
            COMPANY_ID);

    assertEquals(DAY, feed.gameDay());
    assertEquals(2, feed.rows().size());
    assertEquals(CompanyNewsFeedV1.RowV1.KindV1.CURRENT_CONDITION, feed.rows().get(0).kind());
    assertEquals(Optional.of(signal), feed.rows().get(0).signal());
    assertEquals(CompanyNewsFeedV1.RowV1.KindV1.LIFECYCLE_EVENT, feed.rows().get(1).kind());
    assertEquals(Optional.of(lifecycle), feed.rows().get(1).archiveEntry());
    assertTrue(captured.get().contains("\"companyId\":\"company-a\""));
    assertTrue(captured.get().contains("\"kind\":\"LIFECYCLE_EVENT\""));
    assertEquals(79, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_COMPANY_NEWS_FEED);
  }

  @Test
  void rejectsUnknownReferencesAndMalformedResponses() {
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyNewsProjectionV1.parseConditionRows(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"rows\":["
                    + "{\"eventText\":\"Event\",\"marketName\":\"Market\","
                    + "\"signalSourceHash\":\""
                    + repeat('c')
                    + "\"}],\"diagnosticCode\":null}",
                Collections.<String, PublicMarketSignalV1>emptyMap()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorCompanyNewsProjectionV1.parseConditionRows(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"rows\":[],"
                    + "\"diagnosticCode\":\"SXB-COMPANY-CONDITIONS-REQUEST\"}",
                Collections.<String, PublicMarketSignalV1>emptyMap()));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyNewsProjectionV1.parseFeed(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"rows\":["
                    + "{\"kind\":\"PUBLIC_SIGNAL\",\"day\":40,\"eventText\":\"event\","
                    + "\"marketName\":\"Market\",\"signalSourceHash\":null,"
                    + "\"archiveEntryId\":null}],\"diagnosticCode\":null}",
                DAY,
                Collections.<String, PublicMarketSignalV1>emptyMap(),
                Collections.<String, CompanyNewsArchiveEntryV1>emptyMap()));
    StarsectorCompanyNewsProjectionV1 emptyProjection =
        new StarsectorCompanyNewsProjectionV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"rows\":[],"
                    + "\"diagnosticCode\":null}",
            request -> {
              throw new AssertionError("feed operation must not run");
            });
    assertFalse(
        emptyProjection
            .projectConditions(
                Collections.<GameMarketObservation>emptyList(),
                Collections.<PublicMarketSignalV1>emptyList(),
                DAY,
                4,
                true)
            .iterator()
            .hasNext());
  }

  private static GameMarketConditionObservation condition() {
    return new GameMarketConditionObservation(
        "event_food_shortage",
        "instance-food",
        "vanilla",
        "Food shortage",
        Collections.singletonList("food"),
        Collections.<String>emptyList());
  }

  private static GameCommodityObservation commodity() {
    return new GameCommodityObservation(
        "food",
        "Food",
        "vanilla",
        Collections.<String>emptyList(),
        1,
        1,
        0,
        0L,
        1_000L,
        1_000L,
        1_000L,
        0,
        0,
        0,
        0,
        false,
        true,
        true);
  }

  private static GameMarketObservation market() {
    return new GameMarketObservation(
        "market-a",
        "Market A",
        "faction-a",
        "Faction A",
        3,
        false,
        OptionalLong.of(5_000L),
        OptionalLong.of(1_000L),
        OptionalLong.of(2_000L),
        OptionalLong.of(1_000L),
        OptionalLong.of(500L),
        OptionalLong.of(250L),
        Collections.<String>emptyList(),
        Collections.<String>emptyList(),
        Collections.<String>emptyList(),
        1,
        Collections
            .<org.sectorbourse.adapters.starsector.observation.GameIndustryObservation>emptyList(),
        Collections.singletonList(commodity()),
        Arrays.asList(condition(), condition()));
  }

  private static PublicMarketSignalV1 signal(
      String sourceId, long sourceDay, int expiresAfterDays) {
    return PublicMarketSignalV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        PublicMarketSignalKindV1.MARKET_STRESS,
        sourceId,
        sourceDay,
        "market-a",
        "faction-a",
        Optional.<String>empty(),
        RatePpm.ofPpm(100_000L),
        RateBps.ofMinorUnits(-100L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(100_000L),
        RatePpm.ofUnitInterval(800_000L),
        expiresAfterDays);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
