/*
 * 测试职责：锁定本域 46 个契约的业务规则由 Rust ABI155 单源承载，Java 仅保留 DTO/映射/端口。
 * 边界：只读取源码与生成类型，不加载原生库、不启动游戏。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class CompanyEconomyEquityClosureContractTest {
  private static final String MAIN = "src/main/java/org/sectorbourse/contracts/";

  @Test
  void domainContractsDelegateRulesToAbi155AndKeepNoLocalHashOrValidationEngine() throws Exception {
    String identity = read(MAIN + "company/CompanyIdentityV1.java");
    String lifecyclePolicy = read(MAIN + "company/CompanyLifecyclePolicyV1.java");
    String lifecycleState = read(MAIN + "company/CompanyLifecycleStateV1.java");
    String classification = read(MAIN + "economy/EconomySectorClassificationV1.java");
    String projection = read(MAIN + "equity/EconomyCompanyProjectionV1.java");
    String generation = read(MAIN + "persistence/GenerationId.java");
    String protocol = read(MAIN + "company/CompanyEconomyEquityContractProtocolV1.java");
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");
    String companyProjectionMapping =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyCompanyProjectionAdapterV1.java");
    String hostMapping =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeDomainTypedMappingV1.java");

    assertTrue(identity.contains("CompanyEconomyEquityContractProtocolV1.project("));
    assertTrue(lifecyclePolicy.contains("\"COMPANY_LIFECYCLE_POLICY\""));
    assertTrue(lifecycleState.contains("\"COMPANY_LIFECYCLE_STATE\""));
    assertTrue(classification.contains("\"ECONOMY_SECTOR_CLASSIFICATION\""));
    assertTrue(projection.contains("fromAuthoritativeFields("));
    assertTrue(generation.contains("\"GENERATION_ID\""));
    assertTrue(protocol.contains("requireResultOp155("));
    assertTrue(bridge.contains("CompanyEconomyEquityContractProtocolV1.bind("));
    assertTrue(bridge.contains("PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS"));
    assertTrue(
        companyProjectionMapping.contains("EconomyCompanyProjectionV1.fromAuthoritativeFields("));
    assertTrue(hostMapping.contains("CompanyLifecycleStateV1.fromAuthoritativeFieldsWithMobile("));

    assertFalse(identity.contains("MessageDigest"));
    assertFalse(lifecyclePolicy.contains("CompanyCanonicalHash"));
    assertFalse(lifecycleState.contains("CompanyContractText"));
    assertFalse(classification.contains("EconomyCanonicalHash"));
    assertFalse(projection.contains("Collections.sort("));

    for (String deleted :
        new String[] {
          "company/CompanyCanonicalHash.java",
          "company/CompanyContractText.java",
          "economy/EconomyCanonicalHash.java",
          "economy/EconomyContractText.java",
          "economy/EconomyRuleCriteriaV1.java",
          "economy/EconomySectorRuleV1.java",
          "persistence/PersistenceContractText.java"
        }) {
      assertFalse(Files.exists(Paths.get(MAIN + deleted)), deleted);
    }
  }

  @Test
  void generatedAbi155CarriesStronglyTypedRequestAndResultFields() throws Exception {
    String operation = read("protocol/generated/java/sxb/protocol/LiveOperation.java");
    String bindings =
        read("protocol/generated/java/sxb/protocol/GeneratedLiveOperationBindingsV1.java");
    String request =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T.java");
    String result =
        read(
            "protocol/generated/java/sxb/protocol/"
                + "SxbOp155ProjectCompanyEconomyEquityContractsResultV1T.java");
    String fbs = read("protocol/sxb_protocol.fbs");

    assertTrue(operation.contains("PROJECT_MARKET_ORDER_RISK = 154"));
    assertTrue(operation.contains("PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS = 155"));
    assertTrue(operation.contains("PROJECT_CONTRACT_CLOSURE = 156"));
    assertTrue(operation.contains("NORMALIZE_MERGED_SETTINGS_JSON = 157"));
    assertTrue(bindings.contains("requireResultOp155("));
    assertTrue(request.contains("setCompanyLifecycleSnapshot("));
    assertTrue(request.contains("setEconomyClassificationBatch("));
    assertTrue(request.contains("setIndustryDisruptionLedger("));
    assertTrue(result.contains("getLifecycleSnapshot()"));
    assertTrue(result.contains("getClassificationBatch()"));
    assertTrue(result.contains("getDisruptionLedger()"));
    assertTrue(fbs.contains("SxbOp155ProjectCompanyEconomyEquityContractsRequestV1"));
  }

  private static String read(String relativePath) throws Exception {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
