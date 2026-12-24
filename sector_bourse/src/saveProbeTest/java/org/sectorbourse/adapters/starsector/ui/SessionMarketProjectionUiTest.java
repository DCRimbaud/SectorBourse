/*
 * 测试职责：验证 ABI148 收益展示回退、涨跌语义色映射与空行业集合的 UI 边界。
 * 边界：只构造只读 DTO，不加载游戏、不访问原生 handle，也不修改正式存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;

/** ABI148 市场视图的 Java 展示边界测试。 */
class SessionMarketProjectionUiTest {
  @Test
  void missingReturnProjectionKeepsActualDisplayPrice() {
    TradingRuntimeSessionV1.SessionMarketProjectionV1 projection =
        new TradingRuntimeSessionV1.SessionMarketProjectionV1();
    StarsectorMarketReturnPresentationProjectionV1.ViewV1 missing =
        TradingTerminalSessionPresenterV1.returnView(projection, "equity:missing", false, 12_345L);
    assertEquals(
        StarsectorMarketReturnPresentationProjectionV1.StatusV1.HISTORY_UNAVAILABLE,
        missing.status());
    assertEquals(12_345L, missing.displayPriceRaw());
  }

  @Test
  void availableReturnUsesRustProjectedChangeAndSemanticTone() {
    TradingRuntimeSessionV1.MarketReturnViewV1 value =
        new TradingRuntimeSessionV1.MarketReturnViewV1();
    value.instrumentId = "equity:alpha";
    value.status = "AVAILABLE";
    value.displayPriceRaw = 10_500L;
    value.hasReferencePriceRaw = true;
    value.referencePriceRaw = 10_000L;
    value.hasChangePpm = true;
    value.changePpm = 50_000L;
    value.tone = "POSITIVE";
    TradingRuntimeSessionV1.SessionMarketProjectionV1 projection =
        new TradingRuntimeSessionV1.SessionMarketProjectionV1();
    projection.marketReturnsById = Collections.singletonMap("equity:alpha", value);
    StarsectorMarketReturnPresentationProjectionV1.ViewV1 summary =
        TradingTerminalSessionPresenterV1.returnView(projection, "equity:alpha", false, 10_500L);
    assertTrue(summary.available());
    assertEquals(50_000L, summary.changePpm());
    assertEquals(
        MarketScreenerContentV1.ToneV1.POSITIVE,
        TradingTerminalSessionStateV1.screenerTone("POSITIVE"));
    assertEquals(
        MarketScreenerContentV1.ToneV1.NEGATIVE,
        TradingTerminalSessionStateV1.screenerTone("NEGATIVE"));
  }

  @Test
  void emptyWorkstationContextFailsClosedAndMapsRustRiskTone() {
    TradingRuntimeSessionV1.SessionMarketProjectionV1 projection =
        new TradingRuntimeSessionV1.SessionMarketProjectionV1();
    assertEquals(0, projection.marketBreadth.advancing);
    assertEquals(0, projection.screenerBreadth.failed);
    assertFalse(projection.hasBestPeriodPerformer);
    assertFalse(projection.hasWorstPeriodPerformer);
    assertEquals(
        ContextHeaderContentV1.ToneV1.WARNING,
        TradingTerminalWorkstationPresenterV1.contextHeaderRiskTone(null));
    TradingRuntimeSessionV1.SessionWorkstationContextV1 context =
        new TradingRuntimeSessionV1.SessionWorkstationContextV1();
    context.riskTone = "CRITICAL";
    assertEquals(
        ContextHeaderContentV1.ToneV1.CRITICAL,
        TradingTerminalWorkstationPresenterV1.contextHeaderRiskTone(context));
  }
}
