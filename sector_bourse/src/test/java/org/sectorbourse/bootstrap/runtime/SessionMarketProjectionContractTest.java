/*
 * 测试职责：锁定 ABI148 市场/公司批量视图的请求默认值、失败关闭入口和旧适配器删除闭包。
 * 边界：只读取 DTO 与源码契约，不启动游戏、不加载原生库，也不修改正式存档。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/** ABI148 会话市场投影的离线契约测试。 */
class SessionMarketProjectionContractTest {
  @Test
  void requestDefaultsKeepWatchlistAndMetadataEmpty() {
    TradingRuntimeSessionV1.SessionMarketRequestV1 request =
        new TradingRuntimeSessionV1.SessionMarketRequestV1();
    assertTrue(request.watchlistInstrumentIds.isEmpty());
    assertTrue(request.instrumentMetadata.isEmpty());
    assertTrue(request.catalogMetadata.isEmpty());
    TradingRuntimeSessionV1.SessionMarketProjectionV1 projection =
        new TradingRuntimeSessionV1.SessionMarketProjectionV1();
    assertTrue(projection.sortedMarketIds.isEmpty());
    assertTrue(projection.marketReturnsById.isEmpty());
    assertTrue(projection.screenerRowsById.isEmpty());
  }

  @Test
  void rustSessionUsesSingleAbi148CallAndOldAdaptersAreDeleted() throws Exception {
    String nativeSession =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingRuntimeSessionV1.java");
    assertTrue(nativeSession.contains("PROJECT_SESSION_MARKET_VIEW"));
    assertTrue(nativeSession.contains("invokeWithHandle("));
    assertTrue(nativeSession.contains("requireResultOp148("));

    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionPresenterV1.java");
    assertTrue(presenter.contains("sessionMarketProjection(snapshot)"));
    assertTrue(presenter.contains("returnView("));
    assertTrue(presenter.contains("ids == null || ids.isEmpty()"));
    assertTrue(presenter.contains("marketScreenerFilteredIds("));
    assertFalse(presenter.contains("periodReturnProjection"));
    assertFalse(presenter.contains("marketComparator("));
    assertFalse(presenter.contains("collapseCatalogDuplicateInstruments("));

    Path oldAdapters =
        Paths.get("src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui");
    assertFalse(
        Files.exists(oldAdapters.resolve("StarsectorCompanyCatalogCandidateProjectionV1.java")));
    assertFalse(
        Files.exists(oldAdapters.resolve("StarsectorCompanyCatalogInstrumentEligibilityV1.java")));
    assertFalse(
        Files.exists(oldAdapters.resolve("StarsectorMarketPerformancePeriodProjectionV1.java")));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
