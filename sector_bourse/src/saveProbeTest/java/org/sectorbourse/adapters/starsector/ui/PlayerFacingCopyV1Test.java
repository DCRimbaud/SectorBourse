/*
 * 测试职责：穷举普通界面的玩家文案映射，锁定所有枚举值都有安全名称且不泄漏内部代码。
 * 边界：只测试纯文案映射，不启动游戏、不加载真实字体、不访问运行时或正式存档。
 * 失败诊断：报告未覆盖的枚举值、空文案、内部代码回显或中英文回退长度异常。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;

class PlayerFacingCopyV1Test {
  @Test
  void everyMappedEnumHasPlayerTextWithoutRawIdentifier() {
    assertAll(OrderSide.values(), PlayerFacingCopyV1::orderSide);
    assertAll(OrderType.values(), PlayerFacingCopyV1::orderType);
    assertAll(TimeInForce.values(), PlayerFacingCopyV1::timeInForce);
    assertAll(InstrumentStatus.values(), PlayerFacingCopyV1::instrumentStatus);
    assertAll(InstrumentAvailability.values(), PlayerFacingCopyV1::availability);
    assertAll(StockRiskStatusV1.values(), PlayerFacingCopyV1::riskStatus);
    assertAll(StockRiskReasonCodeV1.values(), PlayerFacingCopyV1::riskUnavailableReason);
    assertAll(OrderCommandStatusV1.values(), PlayerFacingCopyV1::orderCommandStatus);
    assertAll(OrderStatus.values(), PlayerFacingCopyV1::orderStatus);
    assertAll(OrderReasonCode.values(), PlayerFacingCopyV1::orderReason);
    assertAll(WalletSagaOutcome.values(), PlayerFacingCopyV1::walletOutcome);
    assertAll(TerminationSettlementStatusV1.values(), PlayerFacingCopyV1::settlementStatus);
    assertAll(TerminationSettlementReasonCodeV1.values(), PlayerFacingCopyV1::settlementReason);
    assertAll(PersistenceSaveEventV1.values(), PlayerFacingCopyV1::persistenceSaveEvent);
  }

  @Test
  void riskTimelineSummariesHideCodesDetailsAndUnknownValues() {
    PlayerFacingCopyV1.Localizer chinese = chineseLocalizer();

    String healthy =
        PlayerFacingCopyV1.riskEventSummary(
            RiskEventTimelineViewV1.EventKindV1.RISK,
            "HEALTHY",
            "marginEquity=123 buffer=456 liquidation=required",
            chinese);
    String stale =
        PlayerFacingCopyV1.riskEventSummary(
            RiskEventTimelineViewV1.EventKindV1.RISK, "RISK_UNAVAILABLE", "STALE_MARK", chinese);
    String market =
        PlayerFacingCopyV1.riskEventSummary(
            RiskEventTimelineViewV1.EventKindV1.MARKET, "SUSPENDED_HALTED", "market-id", chinese);
    String order =
        PlayerFacingCopyV1.riskEventSummary(
            RiskEventTimelineViewV1.EventKindV1.ORDER, "INSUFFICIENT_CASH", "order-id", chinese);
    String unknown =
        PlayerFacingCopyV1.riskEventSummary(
            RiskEventTimelineViewV1.EventKindV1.ORDER, "FUTURE_CODE", "order-id", chinese);

    assertSafe(healthy, "HEALTHY", "marginEquity");
    assertSafe(stale, "STALE_MARK", "RISK_UNAVAILABLE");
    assertSafe(market, "SUSPENDED_HALTED", "market-id");
    assertSafe(order, "INSUFFICIENT_CASH", "order-id");
    assertSafe(unknown, "FUTURE_CODE", "order-id");
    assertTrue(market.contains("已暂停"));
    assertTrue(order.contains("可用现金不足"));
    assertTrue(unknown.contains("订单状态已更新"));
  }

  private static <E extends Enum<E>> void assertAll(
      E[] values, BiFunction<E, PlayerFacingCopyV1.Localizer, String> mapper) {
    PlayerFacingCopyV1.Localizer chinese = chineseLocalizer();
    PlayerFacingCopyV1.Localizer english = englishLocalizer();
    for (E value : values) {
      String zh = mapper.apply(value, chinese);
      String en = mapper.apply(value, english);
      assertSafe(zh, value.name());
      assertSafe(en, value.name());
      assertTrue(zh.length() <= 160, value + " zh fallback is too long: " + zh);
      assertTrue(en.length() <= 160, value + " en fallback is too long: " + en);
    }
  }

  private static void assertSafe(String rendered, String... forbidden) {
    assertTrue(rendered != null && !rendered.trim().isEmpty(), "player copy must not be blank");
    assertFalse(rendered.contains("SXB-"), "diagnostic code leaked: " + rendered);
    assertFalse(rendered.contains("_"), "raw identifier leaked: " + rendered);
    for (String token : forbidden) {
      assertFalse(
          rendered.contains(token),
          "internal token '" + token + "' leaked into player copy: " + rendered);
    }
  }

  private static PlayerFacingCopyV1.Localizer chineseLocalizer() {
    List<String> keys = new ArrayList<String>();
    return (key, englishFallback, chineseFallback) -> {
      keys.add(key);
      assertTrue(key.startsWith("sxb.ui."), "non-player key: " + key);
      return chineseFallback;
    };
  }

  private static PlayerFacingCopyV1.Localizer englishLocalizer() {
    return (key, englishFallback, chineseFallback) -> {
      assertTrue(key.startsWith("sxb.ui."), "non-player key: " + key);
      return englishFallback;
    };
  }
}
