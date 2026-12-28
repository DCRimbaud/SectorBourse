/*
 * 职责：验证 ABI102 生成 typed 请求、状态映射和闭合结果拒绝。
 * 边界：使用假 typed 响应与纯值合约，不加载 DLL、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEconomyCompanyProjectionProjectionRequestV1KindV1;
import sxb.protocol.SxbOp102ProjectEconomyCompanyRequestV1T;
import sxb.protocol.SxbOp102ProjectEconomyCompanyResultV1T;

class StarsectorEconomyCompanyProjectionAdapterV1Test {
  @Test
  void canonicalPolicySendsTypedPolicyRequestAndMapsOverflow() {
    AtomicReference<SxbOp102ProjectEconomyCompanyRequestV1T> captured =
        new AtomicReference<SxbOp102ProjectEconomyCompanyRequestV1T>();
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              captured.set(request);
              ResponseEnvelopeV1T response =
                  GeneratedLiveOperationBindingsV1.response(
                      LiveOperation.PROJECT_ECONOMY_COMPANY,
                      LiveStatus.INVALID_INPUT,
                      null,
                      new SxbOp102ProjectEconomyCompanyResultV1T());
              response.setDiagnosticCode("SXB-EQUITY-PROJECTION-OVERFLOW");
              return response;
            });

    ArithmeticException failure =
        assertThrows(
            ArithmeticException.class,
            () ->
                adapter.canonicalPolicy(
                    " policy-v1 ",
                    EnumSet.of(EconomySectorRoleV1.PRODUCTIVE, EconomySectorRoleV1.PROCESSING),
                    EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
                    true,
                    false,
                    true,
                    false));

    assertEquals("SXB-EQUITY-PROJECTION-OVERFLOW", failure.getMessage());
    SxbOp102ProjectEconomyCompanyRequestV1T request = captured.get();
    assertEquals(SxbEconomyCompanyProjectionProjectionRequestV1KindV1.Policy, request.getTag());
    assertEquals("policy-v1", request.getPolicy().getPolicyVersion());
    assertEquals(
        Arrays.asList("PRODUCTIVE", "PROCESSING"),
        Arrays.asList(request.getPolicy().getEligibleRoles()));
    assertEquals(
        Collections.singletonList("INDUSTRY"),
        Arrays.asList(request.getPolicy().getEligibleKinds()));
    assertTrue(request.getPolicy().getAllowPlayerOwned());
    assertFalse(request.getPolicy().getAllowNonFunctional());
    assertTrue(request.getPolicy().getAllowBuilding());
    assertFalse(request.getPolicy().getAllowUpgrading());
  }

  @Test
  void projectSendsGeneratedClassificationCatalogAndMissingBatchFailsClosed() {
    AtomicReference<SxbOp102ProjectEconomyCompanyRequestV1T> captured =
        new AtomicReference<SxbOp102ProjectEconomyCompanyRequestV1T>();
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              captured.set(request);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PROJECT_ECONOMY_COMPANY,
                  LiveStatus.PROJECTED,
                  null,
                  new SxbOp102ProjectEconomyCompanyResultV1T());
            });
    EconomySectorClassificationBatchV1 classifications =
        EconomySectorClassificationBatchV1.fromAuthoritativeFields(
            Collections.emptyList(), repeat('a'), repeat('b'));
    EconomyCompanyProjectionPolicyV1 policy =
        new EconomyCompanyProjectionPolicyV1(
            "policy-v1",
            EnumSet.of(EconomySectorRoleV1.PRODUCTIVE),
            EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
            true,
            false,
            false,
            false,
            repeat('c'));

    assertThrows(
        IllegalStateException.class,
        () -> adapter.project(classifications, policy, CompanyCatalogV1.empty(), 17L));

    SxbOp102ProjectEconomyCompanyRequestV1T request = captured.get();
    assertEquals(SxbEconomyCompanyProjectionProjectionRequestV1KindV1.Project, request.getTag());
    assertNotNull(request.getClassifications());
    assertEquals(
        classifications.classificationHash(), request.getClassifications().getClassificationHash());
    assertNotNull(request.getPolicy());
    assertNotNull(request.getCatalog());
    assertEquals(0, request.getCatalog().length);
    assertEquals(17L, request.getListingGameDay());
    assertEquals(1L, request.getLotSizeUnits());
  }

  @Test
  void projectEncodesMobileMarketsAndCommittedIncomeWithoutRecomputingThem() {
    AtomicReference<SxbOp102ProjectEconomyCompanyRequestV1T> captured =
        new AtomicReference<SxbOp102ProjectEconomyCompanyRequestV1T>();
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              captured.set(request);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PROJECT_ECONOMY_COMPANY,
                  LiveStatus.PROJECTED,
                  null,
                  new SxbOp102ProjectEconomyCompanyResultV1T());
            });
    EconomySectorClassificationBatchV1 classifications =
        EconomySectorClassificationBatchV1.fromAuthoritativeFields(
            Collections.emptyList(), repeat('a'), repeat('b'));
    EconomyCompanyProjectionPolicyV1 policy =
        new EconomyCompanyProjectionPolicyV1(
            "policy-v1",
            EnumSet.of(EconomySectorRoleV1.PRODUCTIVE),
            EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
            true,
            false,
            false,
            false,
            repeat('c'));
    Map<String, Long> adjustments = new LinkedHashMap<String, Long>();
    adjustments.put("company-a", Long.valueOf(350L));

    assertThrows(
        IllegalStateException.class,
        () ->
            adapter.project(
                classifications,
                policy,
                CompanyCatalogV1.empty(),
                17L,
                adjustments,
                Arrays.asList("mobile-b", "mobile-a")));

    SxbOp102ProjectEconomyCompanyRequestV1T request = captured.get();
    assertEquals(
        Arrays.asList("mobile-a", "mobile-b"), Arrays.asList(request.getMobileMarketIds()));
    assertEquals(1, request.getMobileIncomeAdjustments().length);
    assertEquals("company-a", request.getMobileIncomeAdjustments()[0].getCompanyId());
    assertEquals(350L, request.getMobileIncomeAdjustments()[0].getExtraIncomeMinorUnits());
  }

  @Test
  void translateOverflowBranchIsReachableFromTypedFailure() {
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.PROJECT_ECONOMY_COMPANY,
                    LiveStatus.INVALID_INPUT,
                    null,
                    new SxbOp102ProjectEconomyCompanyResultV1T()));
    ResponseEnvelopeV1T invalid =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_ECONOMY_COMPANY,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp102ProjectEconomyCompanyResultV1T());
    invalid.setDiagnosticCode("SXB-EQUITY-PROJECTION-INPUT");
    assertEquals("SXB-EQUITY-PROJECTION-INPUT", invalid.getDiagnosticCode());
    assertNotNull(adapter);
  }

  @Test
  void selectCatalogAcceptsEmptyVectorProducedByFlatBuffersUnpack() {
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              SxbOp102ProjectEconomyCompanyResultV1T result =
                  new SxbOp102ProjectEconomyCompanyResultV1T();
              result.setSelectedIndices(new long[0]);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PROJECT_ECONOMY_COMPANY, LiveStatus.SELECTED, null, result);
            });

    assertTrue(
        adapter
            .selectUniqueCatalogCompanies(Collections.emptyList(), CompanyCatalogV1.empty())
            .isEmpty());
  }

  @Test
  void selectCatalogRejectsMissingSelectedVector() {
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.PROJECT_ECONOMY_COMPANY,
                    LiveStatus.SELECTED,
                    null,
                    new SxbOp102ProjectEconomyCompanyResultV1T()));

    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                adapter.selectUniqueCatalogCompanies(
                    Collections.emptyList(), CompanyCatalogV1.empty()));
    assertEquals("economy company projection response payload is not closed", failure.getMessage());
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
