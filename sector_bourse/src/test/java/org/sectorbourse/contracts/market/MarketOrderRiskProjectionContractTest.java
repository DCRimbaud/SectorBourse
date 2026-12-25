/*
 * 测试职责：锁定市场、订单与风险契约的业务计算、哈希和状态规则位于 Rust ABI154。
 * 边界：只读取源码与生成 DTO，不加载原生库、不启动游戏或访问存档。
 */
package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class MarketOrderRiskProjectionContractTest {
  @Test
  void contractsDelegateCalculationsAndHashesToAbi154() throws Exception {
    String transport =
        read("src/main/java/org/sectorbourse/contracts/market/MarketOrderRiskTransportV1.java");
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");
    String instrument = read("src/main/java/org/sectorbourse/contracts/market/InstrumentSpec.java");
    String snapshot =
        read("src/main/java/org/sectorbourse/contracts/market/LiquiditySnapshot.java");
    String dayState =
        read("src/main/java/org/sectorbourse/contracts/market/LiquidityDayState.java");
    String orderPolicy =
        read("src/main/java/org/sectorbourse/contracts/order/OrderReservationPolicyV1.java");
    String reservation = read("src/main/java/org/sectorbourse/contracts/order/ReservationV1.java");
    String riskPolicy =
        read("src/main/java/org/sectorbourse/contracts/risk/StockRiskPolicyV1.java");
    String riskSnapshot =
        read("src/main/java/org/sectorbourse/contracts/risk/StockRiskSnapshotV1.java");
    String reservationView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeDomainTypedMappingV1.java");

    assertTrue(transport.contains("requireResultOp154("));
    assertTrue(bridge.contains("PROJECT_MARKET_ORDER_RISK"));
    assertTrue(bridge.contains("MarketOrderRiskTransportV1.bind("));
    assertTrue(instrument.contains("\"PROJECT_INSTRUMENT_SPEC\""));
    assertTrue(snapshot.contains("\"PROJECT_LIQUIDITY_SNAPSHOT\""));
    assertTrue(dayState.contains("\"PROJECT_LIQUIDITY_DAY_STATE\""));
    assertTrue(orderPolicy.contains("\"PROJECT_ORDER_RESERVATION_POLICY\""));
    assertTrue(reservation.contains("\"PROJECT_RESERVATION\""));
    assertTrue(riskPolicy.contains("\"STOCK_RISK_POLICY_DEFAULT\""));
    assertTrue(reservationView.contains("ReservationV1.fromAuthoritativeFields("));
    assertTrue(reservationView.contains("LiquiditySnapshot.fromAuthoritativeFields("));
    assertTrue(reservationView.contains("LiquidityDayState.fromAuthoritativeFields("));
    assertTrue(reservationView.contains("ImpactState.fromAuthoritativeFields("));

    assertFalse(snapshot.contains("MessageDigest"));
    assertFalse(dayState.contains("validateAlgebra"));
    assertFalse(dayState.contains("withProgress("));
    assertFalse(orderPolicy.contains("MessageDigest"));
    assertFalse(orderPolicy.contains("feeFor("));
    assertFalse(reservation.contains("withState("));
    assertFalse(reservation.contains("principal.plus("));
    assertFalse(riskPolicy.contains("MessageDigest"));
    assertFalse(riskPolicy.contains("StockRiskPolicyHash"));
    assertFalse(riskSnapshot.contains("validateStatus"));
    assertFalse(riskSnapshot.contains("Collections.sort"));

    String[] removed = {
      "src/main/java/org/sectorbourse/contracts/market/CanonicalMarketHash.java",
      "src/main/java/org/sectorbourse/contracts/market/CashMath.java",
      "src/main/java/org/sectorbourse/contracts/market/FixedPointMath.java",
      "src/main/java/org/sectorbourse/contracts/market/MarketContractText.java",
      "src/main/java/org/sectorbourse/contracts/order/OrderContractText.java",
      "src/main/java/org/sectorbourse/contracts/order/OrderPolicyHash.java",
      "src/main/java/org/sectorbourse/contracts/risk/StockRiskContractText.java",
      "src/main/java/org/sectorbourse/contracts/risk/StockRiskPolicyHash.java"
    };
    for (String path : removed) {
      assertFalse(Files.exists(Paths.get(path)), path);
    }
  }

  @Test
  void generatedAbi154AndHostSnapshotsCarryRustDerivedFields() throws Exception {
    String result =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbOp154ProjectMarketOrderRiskResultV1T.java");
    String hostSnapshot =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbHostSnapshotHostLiquiditySnapshotViewV1T.java");
    String hostDay =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbHostSnapshotHostLiquidityDayStateViewV1T.java");
    String hostImpact =
        read(
            "protocol/generated/java/sxb/protocol/" + "SxbHostSnapshotHostImpactStateViewV1T.java");
    String reservation =
        read("protocol/generated/java/sxb/protocol/" + "SxbHandleReservationViewV1T.java");

    assertTrue(result.contains("getProjectedHash()"));
    assertTrue(result.contains("getPolicyResult()"));
    assertTrue(result.contains("getReservationSummary()"));
    assertTrue(result.contains("getHasRateBpsMinorUnits()"));
    assertTrue(hostSnapshot.contains("getSnapshotHash()"));
    assertTrue(hostDay.contains("getLiquidityDayStateHash()"));
    assertTrue(hostImpact.contains("getImpactStateHash()"));
    assertTrue(reservation.contains("getMarginCapacityAmountMinorUnits()"));
    assertTrue(reservation.contains("getTotalCashReservationMinorUnits()"));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
