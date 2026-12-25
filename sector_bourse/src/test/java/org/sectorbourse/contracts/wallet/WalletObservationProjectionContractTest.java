/*
 * 测试职责：锁定钱包 binary32 转换、状态投影与规范哈希位于 Rust ABI152，且 Java 旧公式已删除。
 * 边界：只读取源码与生成 DTO，不加载原生库、不启动游戏。
 */
package org.sectorbourse.contracts.wallet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class WalletObservationProjectionContractTest {
  @Test
  void walletPackageDelegatesConversionAndHashToAbi152() throws Exception {
    String converter =
        read("src/main/java/org/sectorbourse/contracts/wallet/WalletFloatConverter.java");
    String conversion =
        read("src/main/java/org/sectorbourse/contracts/wallet/WalletFloatConversion.java");
    String observation =
        read("src/main/java/org/sectorbourse/contracts/wallet/GameWalletObservation.java");
    String protocol =
        read("src/main/java/org/sectorbourse/contracts/wallet/WalletObservationProtocolV1.java");
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");

    assertTrue(converter.contains("\"CONVERT_FLOAT\""));
    assertTrue(observation.contains("\"PROJECT_OBSERVATION_FLOAT\""));
    assertTrue(observation.contains("\"PROJECT_OBSERVATION_UNAVAILABLE\""));
    assertTrue(observation.contains("\"VALIDATE_WALLET_QUANTUM\""));
    assertTrue(protocol.contains("requireResultOp152("));
    assertTrue(bridge.contains("PROJECT_WALLET_OBSERVATION"));
    assertTrue(bridge.contains("WalletObservationTransportV1.bind("));
    assertTrue(conversion.contains("source.getRawFloatRoundTripsExactly()"));
    assertFalse(converter.contains("BigDecimal"));
    assertFalse(converter.contains("RoundingMode"));
    assertFalse(converter.contains("Float.toString("));
    assertFalse(conversion.contains("Float.parseFloat"));
    assertFalse(observation.contains("GameWalletObservationHash"));
    assertFalse(observation.contains("validateState()"));
    assertFalse(observation.contains("MessageDigest"));
    assertFalse(
        Files.exists(
            Paths.get(
                "src/main/java/org/sectorbourse/contracts/wallet/GameWalletObservationHash.java")));
  }

  @Test
  void generatedAbi152CarriesOptionalFlagsAndHash() throws Exception {
    String result =
        read("protocol/generated/java/sxb/protocol/SxbOp152ProjectWalletObservationResultV1T.java");
    assertTrue(result.contains("getConversionStatus()"));
    assertTrue(result.contains("getRawBits()"));
    assertTrue(result.contains("getHasMinorUnits()"));
    assertTrue(result.contains("getRawFloatRoundTripsExactly()"));
    assertTrue(result.contains("getObservationRawText()"));
    assertTrue(result.contains("getObservationRawBits()"));
    assertTrue(result.contains("getObservationMinorUnits()"));
    assertTrue(result.contains("getSourceHash()"));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
