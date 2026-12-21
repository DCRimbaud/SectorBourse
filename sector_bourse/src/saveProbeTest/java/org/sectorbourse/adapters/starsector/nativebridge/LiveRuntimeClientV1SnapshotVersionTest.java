/*
 * 测试职责：验证 live snapshot v9/v10/v11 字段集合、官方收盘历史和 ABI40 握手常量。
 * 边界：只检查 Java 协议白名单和注入 JSON，不加载 DLL 或执行真实交易。
 * 最近修改：2026-12-09 05:31:00 +08:00。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class LiveRuntimeClientV1SnapshotVersionTest {
  private static final String GENERATION = "0000000001";
  private static final String STATE_HASH = repeat('a');
  private static final String POLICY_HASH = repeat('b');
  private static final String MARGIN_POLICY_HASH = repeat('c');
  private static final String BOOK_HASH = repeat('d');

  @Test
  void v9AddsLiquidationPlansWithoutChangingV8Shape() {
    Set<String> v8 = LiveRuntimeClientV1.snapshotFieldsV8(true, true, true, true, true);
    Set<String> v9 = LiveRuntimeClientV1.snapshotFieldsV9(true, true, true, true, true);

    assertFalse(v8.contains("liquidation_plans"));
    assertTrue(v9.contains("liquidation_plans"));
    assertTrue(v9.contains("circuit_breaker_states"));
    assertTrue(v9.contains("risk_confirmation_states"));
  }

  @Test
  void bridgeExpectsAbi37() {
    assertEquals(40, SectorBourseNativeBridge.EXPECTED_ABI_VERSION);
    assertEquals(56, SectorBourseNativeBridge.LIVE_OPERATION_REKEY_COMPANY_CATALOG_HISTORY);
  }

  @Test
  void v10AddsCommodityOwnerWithoutRequiringOptionalRiskDomains() {
    Set<String> v9 = LiveRuntimeClientV1.snapshotFieldsV9(false, false, false, false, false);
    Set<String> v10 =
        LiveRuntimeClientV1.snapshotFieldsV10(false, false, false, false, false, false, false);

    assertFalse(v9.contains("commodity_contract_policy"));
    assertTrue(v10.contains("commodity_contract_policy"));
    assertTrue(v10.contains("commodity_margin_policy"));
    assertTrue(v10.contains("commodity_contract_book"));
    assertTrue(v10.contains("commodity_contract_book_state_hash"));
    assertFalse(v10.contains("circuit_breaker_states"));
    assertFalse(v10.contains("liquidation_plans"));
  }

  @Test
  void v11AddsOfficialCloseHistoryAndKeepsCommodityPayloadOptional() {
    Set<String> withoutCommodity =
        LiveRuntimeClientV1.snapshotFieldsV11(
            false, false, false, false, false, true, false, false);
    Set<String> withCommodity =
        LiveRuntimeClientV1.snapshotFieldsV11(false, false, false, false, false, true, false, true);

    assertTrue(withoutCommodity.contains("official_close_history"));
    assertFalse(withoutCommodity.contains("commodity_contract_policy"));
    assertTrue(withCommodity.contains("commodity_contract_policy"));

    String snapshot = v11Snapshot();
    LiveRuntimeClientV1.validateSnapshotDocumentForTest(snapshot, GENERATION, 1L, 0L, STATE_HASH);
    String missingHistory =
        snapshot.replace(
            ",\"official_close_history\":{\"schemaVersion\":1,"
                + "\"policyId\":\"sxb-official-close-tick-median-v1\","
                + "\"policyVersion\":1,\"observations\":[],\"snapshots\":[],"
                + "\"stateHash\":\""
                + repeat('e')
                + "\"}",
            "");
    assertThrows(
        RuntimeException.class,
        () ->
            LiveRuntimeClientV1.validateSnapshotDocumentForTest(
                missingHistory, GENERATION, 1L, 0L, STATE_HASH));
  }

  @Test
  void legacyV1ToV6FullSnapshotsAreRejectedForTheRustIsolatedImporter() {
    for (int version = 1; version <= 6; version++) {
      String legacy =
          v11Snapshot()
              .replace(
                  "\"canonical_encoding_version\":11", "\"canonical_encoding_version\":" + version);
      assertThrows(
          LiveRuntimeClientException.class,
          () ->
              LiveRuntimeClientV1.validateSnapshotDocumentForTest(
                  legacy, GENERATION, 1L, 0L, STATE_HASH));
    }
  }

  @Test
  void v11RejectsFutureOfficialCloseObservationAndOversizedTickDomain() {
    String futureObservation =
        v11Snapshot()
            .replace("\"quotes\":[]", "\"quotes\":[{\"instrument_id\":\"equity:a\"}]")
            .replace(
                "\"observations\":[]",
                "\"observations\":[{\"instrumentId\":\"equity:a\",\"gameDay\":1,"
                    + "\"tick\":1,\"cleanMarkRaw\":100000,\"quoteStateVersion\":1,"
                    + "\"quoteSnapshotHash\":\""
                    + repeat('a')
                    + "\"}]");
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeClientV1.validateSnapshotDocumentForTest(
                futureObservation, GENERATION, 1L, 0L, STATE_HASH));

    String oversizedTicks = v11Snapshot().replace("\"ticks_per_day\":2", "\"ticks_per_day\":4097");
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeClientV1.validateSnapshotDocumentForTest(
                oversizedTicks, GENERATION, 1L, 0L, STATE_HASH));
  }

  @Test
  void v11AcceptsMoreThanLegacySixtyFourOfficialCloseDays() {
    StringBuilder snapshots = new StringBuilder();
    for (int day = 0; day < 66; day++) {
      if (day > 0) {
        snapshots.append(',');
      }
      snapshots
          .append("{\"snapshotId\":\"official-close-")
          .append(day)
          .append("\",\"instrumentId\":\"equity:a\",\"gameDay\":")
          .append(day)
          .append(",\"closePhase\":\"DAY_CLOSE\",\"rawObservationCount\":2,")
          .append("\"eligibleObservationCount\":2,\"weightRule\":\"EQUAL_COMMITTED_TICK\",")
          .append("\"medianRule\":\"LOWER_CENTER\",\"officialCloseRaw\":100000,")
          .append("\"policyId\":\"sxb-official-close-tick-median-v1\",")
          .append("\"policyVersion\":1,\"sourceHash\":\"")
          .append(repeat('c'))
          .append("\",\"sourceStateVersion\":1,\"capturedTick\":1,\"selectedTicks\":[")
          .append("{\"tick\":0,\"cleanMarkRaw\":100000,\"quoteStateVersion\":1,")
          .append("\"quoteSnapshotHash\":\"")
          .append(repeat('d'))
          .append("\"},{\"tick\":1,\"cleanMarkRaw\":100000,\"quoteStateVersion\":1,")
          .append("\"quoteSnapshotHash\":\"")
          .append(repeat('d'))
          .append("\"}]}");
    }
    String snapshot =
        v11Snapshot()
            .replace("\"day_id\":1,", "\"day_id\":100,")
            .replace("\"quotes\":[]", "\"quotes\":[{\"instrument_id\":\"equity:a\"}]")
            .replace(
                "\"observations\":[],\"snapshots\":[]",
                "\"observations\":[],\"snapshots\":[" + snapshots + "]");
    LiveRuntimeClientV1.validateSnapshotDocumentForTest(snapshot, GENERATION, 100L, 0L, STATE_HASH);
  }

  @Test
  void v10SnapshotParserAcceptsCommodityOwnerAndRejectsBookHashDrift() {
    String snapshot = v10Snapshot();
    LiveRuntimeClientV1.validateSnapshotDocumentForTest(snapshot, GENERATION, 1L, 0L, STATE_HASH);

    String drifted =
        snapshot.replace(
            "\"commodity_contract_book_state_hash\":\"" + BOOK_HASH + "\"",
            "\"commodity_contract_book_state_hash\":\"" + repeat('e') + "\"");
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            LiveRuntimeClientV1.validateSnapshotDocumentForTest(
                drifted, GENERATION, 1L, 0L, STATE_HASH));
  }

  private static String v10Snapshot() {
    return "{"
        + "\"schema_version\":1,"
        + "\"canonical_encoding_version\":10,"
        + "\"generation_id\":\""
        + GENERATION
        + "\","
        + "\"day_id\":1,"
        + "\"tick\":0,"
        + "\"ticks_per_day\":2,"
        + "\"max_active_orders\":16,"
        + "\"reservation_policy\":{"
        + "\"policy_id\":\"cash-standard\","
        + "\"price_buffer_bps\":0,"
        + "\"impact_buffer_bps\":0,"
        + "\"fee_rate_bps\":0,"
        + "\"minimum_fee\":0,"
        + "\"policy_hash\":\""
        + POLICY_HASH
        + "\"},"
        + "\"quotes\":[],"
        + "\"account_ids\":[\"acct-v10\"],"
        + "\"ledger\":{},"
        + "\"positions\":{},"
        + "\"orders\":{},"
        + "\"commodity_contract_policy\":{"
        + "\"policy_id\":\"commodity-contract-v1\","
        + "\"cycle_game_days\":30,"
        + "\"settlement_window_game_days\":2,"
        + "\"multiplier_units\":100,"
        + "\"margin_policy_id\":\"commodity-margin-v1\","
        + "\"policy_hash\":\""
        + POLICY_HASH
        + "\"},"
        + "\"commodity_margin_policy\":{"
        + "\"policy_id\":\"commodity-margin-v1\","
        + "\"initial_margin_ppm\":1000000,"
        + "\"maintenance_margin_ppm\":1000000,"
        + "\"policy_hash\":\""
        + MARGIN_POLICY_HASH
        + "\"},"
        + "\"commodity_contract_book\":{"
        + "\"schema_version\":1,"
        + "\"canonical_encoding_version\":1,"
        + "\"positions\":[],"
        + "\"intents\":[],"
        + "\"receipts\":[],"
        + "\"marks\":[],"
        + "\"expiries\":[],"
        + "\"next_open_sequence\":1,"
        + "\"current_game_day\":1,"
        + "\"state_hash\":\""
        + BOOK_HASH
        + "\"},"
        + "\"commodity_contract_book_state_hash\":\""
        + BOOK_HASH
        + "\","
        + "\"tick_consumed\":[],"
        + "\"day_consumed\":[],"
        + "\"tick_receipts\":[],"
        + "\"state_hash\":\""
        + STATE_HASH
        + "\"}";
  }

  private static String v11Snapshot() {
    return v10Snapshot()
        .replace("\"canonical_encoding_version\":10", "\"canonical_encoding_version\":11")
        .replace(
            "\"tick_consumed\"",
            "\"official_close_history\":{\"schemaVersion\":1,"
                + "\"policyId\":\"sxb-official-close-tick-median-v1\","
                + "\"policyVersion\":1,\"observations\":[],\"snapshots\":[],"
                + "\"stateHash\":\""
                + repeat('e')
                + "\"},\"tick_consumed\"");
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
