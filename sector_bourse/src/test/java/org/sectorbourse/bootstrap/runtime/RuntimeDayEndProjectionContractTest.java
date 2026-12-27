/*
 * 测试职责：锁定 ABI151 基金日终与商品日终计划的 Rust 单源接线和 Java 旧公式删除闭包。
 * 边界：只读取源码与生成 DTO，不加载原生库、不启动游戏，也不修改运行时状态。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/** ABI151 运行时日终投影的离线契约测试。 */
class RuntimeDayEndProjectionContractTest {
  @Test
  void authorityUsesAbi151AndDropsLegacyFundAndCommodityCalculations() throws Exception {
    String authority =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingAuthorityV1.java");

    assertTrue(authority.contains("PROJECT_RUNTIME_DAY_END"));
    assertTrue(authority.contains("requireResultOp151("));
    assertTrue(authority.contains("SxbOp151ProjectRuntimeDayEndRequestV1T"));
    assertTrue(authority.contains("\"STAGE5_FUND_IDENTITIES\""));
    assertTrue(authority.contains("\"STAGE5_FUND_NAV\""));
    assertTrue(authority.contains("\"COMMODITY_DAY_END\""));
    assertFalse(authority.contains("BigInteger"));
    assertFalse(authority.contains("TreeSet"));
    assertFalse(authority.contains("moneyMarketNavRaw("));
    assertFalse(authority.contains("isFundNavCutoffTick("));
    assertFalse(authority.contains("selectCompositeNavSource("));
    assertFalse(authority.contains("FundNavSchedulerV1"));
    assertFalse(authority.contains("ProductionFundNavPortV1"));
    assertFalse(authority.contains("\"sxb-composite\""));
    assertFalse(authority.contains("\"money-market-v1\""));
    assertFalse(authority.contains("\"fund-composite-index-v1\""));
    assertFalse(authority.contains("\"fund-money-market-v1\""));
    assertFalse(authority.contains("\"COMPOSITE_INDEX_CLOSE\""));
    assertFalse(authority.contains("\"MONEY_MARKET_VALUATION\""));
    assertFalse(authority.contains("\"sxb-ce-\""));
    assertFalse(authority.contains("MONEY_MARKET_ANNUAL_YIELD_PPM"));
    assertFalse(authority.contains("MONEY_MARKET_DAY_COUNT"));
  }

  @Test
  void generatedAbi151ResultCarriesFundIdentityAndPublicationFields() throws Exception {
    String result =
        read("protocol/generated/java/sxb/protocol/SxbOp151ProjectRuntimeDayEndResultV1T.java");
    String composite =
        read("protocol/generated/java/sxb/protocol/SxbDayEndCompositePublicationV1T.java");
    String moneyMarket =
        read("protocol/generated/java/sxb/protocol/SxbDayEndMoneyMarketPublicationV1T.java");

    assertTrue(result.contains("getCompositeIndexId()"));
    assertTrue(result.contains("getMoneyMarketPolicyId()"));
    assertTrue(result.contains("getCompositeFundId()"));
    assertTrue(result.contains("getMoneyMarketFundId()"));
    assertTrue(composite.contains("getFundId()"));
    assertTrue(composite.contains("getSourceKind()"));
    assertTrue(composite.contains("getCutoffTick()"));
    assertTrue(composite.contains("getPublishedTick()"));
    assertTrue(moneyMarket.contains("getFundId()"));
    assertTrue(moneyMarket.contains("getValuationId()"));
    assertTrue(moneyMarket.contains("getSourceKind()"));
    assertTrue(moneyMarket.contains("getCutoffTick()"));
    assertTrue(moneyMarket.contains("getPublishedTick()"));
  }

  @Test
  void dayTransitionReusesOneHostEconomyCaptureAndClassificationWithoutPerMarketCopies()
      throws Exception {
    String authority =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingAuthorityV1.java");
    String observer =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyObserver.java");

    assertTrue(authority.contains("StarsectorEconomyObserver.beginDayTransitionCaptureScope()"));
    assertTrue(authority.contains("StarsectorEconomyObserver.endDayTransitionCaptureScope()"));
    assertTrue(observer.contains("raw.canProject(mode)"));
    assertTrue(observer.contains("classificationReusableForCompanyDay"));
    assertTrue(observer.contains("!raw.hasAnyIndustryEvidenceSources()"));
    assertFalse(observer.contains("market.withoutConditions()"));
    assertTrue(observer.contains("EconomySourceModIdsV1.of(rawSourceModIds)"));
    assertTrue(observer.contains("EconomySourceModIdsV1.of(rawSourceModIdsWithoutConditions)"));
    assertFalse(observer.contains("EconomySourceModIdsV1.of(economicSourceModIds)"));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
