/*
 * 测试职责：锁定基金 UI 命令结果的订单、状态、键盘输入和结算 fail-closed 契约。
 * 边界：纯值型测试，不加载 native DLL、不访问游戏或账本。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.ui.localization.UiLocale;
import org.sectorbourse.ui.localization.UiLocalizationLoader;

/** 基金 UI 与 narrow command adapter 的契约测试。 */
class FundUiCommandContractTest {
  @Test
  void orderUiCarriesTheCommandIdentityButKeepsDisplayFieldsLocalized() {
    FundUiProvider.FundOrderUiV1 order =
        new FundUiProvider.FundOrderUiV1(
            "order-a",
            "fund-a",
            FundUiProvider.FundOrderSideUiV1.SUBSCRIBE,
            FundUiProvider.FundOrderStatusUiV1.WINDOW_ACCEPTED,
            1L,
            2L,
            3L,
            java.util.OptionalLong.of(50_000L),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.of(50_000L),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            java.util.OptionalLong.empty(),
            "");

    assertEquals("order-a", order.orderId());
    assertEquals(FundUiProvider.FundOrderStatusUiV1.WINDOW_ACCEPTED, order.status());
    assertTrue(order.status().inFlight());
    assertTrue(FundUiProvider.FundOrderStatusUiV1.NAV_PENDING.inFlight());
    assertTrue(FundUiProvider.FundOrderStatusUiV1.CONFIRMED.inFlight());
    assertTrue(FundUiProvider.FundOrderStatusUiV1.SETTLEMENT_PENDING.inFlight());
    assertFalse(FundUiProvider.FundOrderStatusUiV1.SETTLED.inFlight());
    assertFalse(FundUiProvider.FundOrderStatusUiV1.CANCELLED.inFlight());
  }

  @Test
  void settlementIntentRemainsUnsettledAndOmitsHashes() {
    String json =
        "{"
            + "\"intentId\":\"intent-a\","
            + "\"intentHash\":\"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\","
            + "\"orderId\":\"order-a\","
            + "\"accountId\":\"player\","
            + "\"fundId\":\"fund-a\","
            + "\"navSnapshotId\":\"nav-a\","
            + "\"cashDeltaMinorUnits\":-50000,"
            + "\"unitDelta\":5,"
            + "\"mutationOutcome\":\"APPLIED\""
            + "}";

    FundCommandResultUiV1 result =
        StarsectorFundCommandAdapter.mapResult(
            json, 7L, LiveRuntimeClientV1.MutationStatusV1.APPLIED);

    assertEquals(FundCommandResultUiV1.Status.APPLIED, result.status());
    assertTrue(result.settlementIntent().isPresent());
    assertEquals(-50_000L, result.settlementIntent().get().cashDeltaMinorUnits());
    assertEquals(5L, result.settlementIntent().get().unitDelta());
    assertFalse(result.order().isPresent());
    assertFalse(result.settlementIntent().get().toString().contains("0123456789abcdef"));
  }

  @Test
  void commandResultMapsOrderWithoutExposingNativePayloadOrHash() {
    String order =
        "{"
            + "\"orderId\":\"order-a\","
            + "\"fundId\":\"fund-a\","
            + "\"side\":\"REDEEM\","
            + "\"status\":\"QUEUED\","
            + "\"submissionSequence\":4,"
            + "\"submittedTick\":9,"
            + "\"quotaDay\":2,"
            + "\"requestedUnits\":20,"
            + "\"queuePosition\":1,"
            + "\"reasonCode\":\"QUOTA_EXCEEDED\""
            + "}";
    FundCommandResultUiV1 result =
        StarsectorFundCommandAdapter.mapResult(
            "{\"order\":" + order + ",\"mutationOutcome\":\"APPLIED\"}",
            9L,
            LiveRuntimeClientV1.MutationStatusV1.APPLIED);

    assertTrue(result.order().isPresent());
    assertEquals("order-a", result.order().get().orderId());
    assertEquals(FundUiProvider.FundOrderStatusUiV1.QUEUED, result.order().get().status());
    assertEquals("QUOTA_EXCEEDED", result.reasonCode());
    assertFalse(result.settlementIntent().isPresent());
  }

  @Test
  void unavailableResultCannotCarryOptimisticData() {
    FundCommandResultUiV1 result =
        FundCommandResultUiV1.unavailable(3L, "SXB-UI-FUND-RESULT-INVALID");
    assertEquals(FundCommandResultUiV1.Status.UNAVAILABLE, result.status());
    assertFalse(result.order().isPresent());
    assertFalse(result.settlementIntent().isPresent());
  }

  @Test
  void replayedCommandRemainsIdempotentInUi() {
    FundCommandResultUiV1 result =
        StarsectorFundCommandAdapter.mapResult(
            "{}", 4L, LiveRuntimeClientV1.MutationStatusV1.REPLAYED);
    assertEquals(FundCommandResultUiV1.Status.UNCHANGED, result.status());
    assertFalse(result.order().isPresent());
  }

  @Test
  void fundActionKeysAreTranslatedInBothLocales() {
    assertEquals(
        "SUBSCRIBE",
        UiLocalizationLoader.loadDefault()
            .resolve(UiLocale.CANONICAL, "sxb.ui.fund.action.subscribe")
            .text());
    assertEquals(
        "申购",
        UiLocalizationLoader.loadDefault()
            .resolve(UiLocale.SIMPLIFIED_CHINESE, "sxb.ui.fund.action.subscribe")
            .text());
  }
}
