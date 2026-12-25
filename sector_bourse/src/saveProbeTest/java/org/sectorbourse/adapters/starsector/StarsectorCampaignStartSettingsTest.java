/*
 * 测试职责：验证开局设置 ABI130 typed 请求、二进制快照往返、政策映射与失败关闭。
 * 边界：使用假 typed 调用，不加载 DLL、不读取 LunaLib、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StarsectorCampaignStartConfigurationProjectionV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCampaignStartConfigurationConfigurationViewV1T;
import sxb.protocol.SxbCampaignStartConfigurationProjectionPolicyViewV1T;
import sxb.protocol.SxbCampaignStartConfigurationValuationPolicyViewV1T;
import sxb.protocol.SxbCompanySettingsInputV1T;
import sxb.protocol.SxbMarketSettingsInputV1T;
import sxb.protocol.SxbMergedPlayerSettingsInputV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp130CampaignStartConfigurationRequestV1T;
import sxb.protocol.SxbOp130CampaignStartConfigurationResultV1T;
import sxb.protocol.SxbOp157NormalizeMergedSettingsJsonResultV1T;

class StarsectorCampaignStartSettingsTest {
  private static final String CONFIG_HASH =
      "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325";
  private static final String POLICY_HASH = repeat('1');
  private static final String VALUATION_HASH = repeat('2');
  private static final int[] SNAPSHOT = {1, 2, 3, 255};

  @Test
  void freezeCurrentEncodesTypedSettingsAndMapsRustConfiguration() {
    List<SxbOp130CampaignStartConfigurationRequestV1T> requests =
        new ArrayList<SxbOp130CampaignStartConfigurationRequestV1T>();
    StarsectorCampaignStartConfigurationProjectionV1 projection =
        new StarsectorCampaignStartConfigurationProjectionV1(
            (operation, body, origin, key) -> {
              SxbOp130CampaignStartConfigurationRequestV1T request =
                  (SxbOp130CampaignStartConfigurationRequestV1T) body;
              requests.add(request);
              return configurationResponse(
                  request.getOperation(), configurationView(), Arrays.asList("SETTINGS_WARNING"));
            },
            campaignNormalizer());

    StarsectorCampaignStartConfigurationProjectionV1.FreezeResultV1 freeze =
        projection.freezeCurrent(
            "{\"market\":{\"ticksPerDay\":0,\"boardLotSize\":25},"
                + "\"company\":{\"includePlayerOwned\":true}}");

    assertEquals(Collections.singletonList("SETTINGS_WARNING"), freeze.warnings());
    assertEquals(CONFIG_HASH, freeze.configuration().configurationHash());
    assertEquals(100L, freeze.configuration().boardLotSize());
    assertEquals(1_000_000L, freeze.configuration().bootstrapSharesOutstandingUnits());
    assertEquals(10_000L, freeze.configuration().bootstrapFallbackPrice().raw());
    assertArrayEquals(new byte[] {1, 2, 3, -1}, freeze.configuration().canonicalSnapshot());

    SxbOp130CampaignStartConfigurationRequestV1T request = requests.get(0);
    assertEquals(130, LiveOperation.CAMPAIGN_START_CONFIGURATION);
    assertEquals("FREEZE", request.getOperation());
    assertTrue(request.getSettings().getMarket().getHasTicksPerDay());
    assertEquals(0L, request.getSettings().getMarket().getTicksPerDay());
    assertTrue(request.getSettings().getMarket().getHasBoardLotSize());
    assertEquals(25L, request.getSettings().getMarket().getBoardLotSize());
    assertTrue(request.getSettings().getCompany().getHasIncludePlayerOwned());
    assertTrue(request.getSettings().getCompany().getIncludePlayerOwned());
  }

  @Test
  void binarySnapshotEncodeDecodeAndValuationPolicyUseTypedOperations() {
    List<SxbOp130CampaignStartConfigurationRequestV1T> requests =
        new ArrayList<SxbOp130CampaignStartConfigurationRequestV1T>();
    StarsectorCampaignStartConfigurationProjectionV1 projection =
        new StarsectorCampaignStartConfigurationProjectionV1(
            (operation, body, origin, key) -> {
              SxbOp130CampaignStartConfigurationRequestV1T request =
                  (SxbOp130CampaignStartConfigurationRequestV1T) body;
              requests.add(request);
              if ("RESOLVE_VALUATION_POLICY".equals(request.getOperation())) {
                return valuationResponse();
              }
              return configurationResponse(request.getOperation(), configurationView(), null);
            });

    CampaignStartConfigurationV1 decoded = projection.decodeFrozen(new byte[] {9, 8, 7});
    assertArrayEquals(new byte[] {1, 2, 3, -1}, decoded.canonicalSnapshot());
    assertArrayEquals(new byte[] {1, 2, 3, -1}, projection.encodeFrozen(decoded));

    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuation =
        projection.resolveValuationPolicy(decoded);
    assertEquals("valuation-v1", valuation.getPolicyVersion());
    assertEquals(100L, valuation.getMinimumMarketCapCredits());
    assertEquals(1_000_000L, valuation.getMaximumMarketCapCredits());
    assertEquals(VALUATION_HASH, valuation.getPolicyHash());

    assertEquals(
        Arrays.asList("DECODE", "ENCODE", "RESOLVE_VALUATION_POLICY"), operations(requests));
    assertArrayEquals(new int[] {9, 8, 7}, requests.get(0).getConfigurationSnapshot());
    assertArrayEquals(SNAPSHOT, requests.get(1).getConfigurationSnapshot());
  }

  @Test
  void missingResultFieldsAndNativeFailureFailClosed() {
    StarsectorCampaignStartConfigurationProjectionV1 incomplete =
        new StarsectorCampaignStartConfigurationProjectionV1(
            (operation, body, origin, key) ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.CAMPAIGN_START_CONFIGURATION,
                    LiveStatus.RESOLVED,
                    null,
                    new SxbOp130CampaignStartConfigurationResultV1T()));
    assertThrows(IllegalStateException.class, () -> incomplete.decodeFrozen(new byte[] {1}));

    StarsectorCampaignStartConfigurationProjectionV1 missingNative =
        new StarsectorCampaignStartConfigurationProjectionV1(
            (operation, body, origin, key) -> {
              throw new LinkageError("missing native");
            });
    assertThrows(IllegalStateException.class, () -> missingNative.decodeFrozen(new byte[] {1}));
  }

  private static List<String> operations(
      List<SxbOp130CampaignStartConfigurationRequestV1T> requests) {
    List<String> output = new ArrayList<String>(requests.size());
    for (SxbOp130CampaignStartConfigurationRequestV1T request : requests) {
      output.add(request.getOperation());
    }
    return output;
  }

  private static ResponseEnvelopeV1T configurationResponse(
      String operation,
      SxbCampaignStartConfigurationConfigurationViewV1T configuration,
      List<String> warnings) {
    SxbOp130CampaignStartConfigurationResultV1T result =
        new SxbOp130CampaignStartConfigurationResultV1T();
    result.setConfiguration(configuration);
    result.setWarnings(
        warnings == null ? new String[0] : warnings.toArray(new String[warnings.size()]));
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.CAMPAIGN_START_CONFIGURATION, LiveStatus.RESOLVED, null, result);
  }

  private static ResponseEnvelopeV1T valuationResponse() {
    SxbCampaignStartConfigurationValuationPolicyViewV1T policy =
        new SxbCampaignStartConfigurationValuationPolicyViewV1T();
    policy.setPolicyVersion("valuation-v1");
    policy.setMinimumMarketCapCredits(100L);
    policy.setMaximumMarketCapCredits(1_000_000L);
    policy.setPolicyHash(VALUATION_HASH);
    SxbOp130CampaignStartConfigurationResultV1T result =
        new SxbOp130CampaignStartConfigurationResultV1T();
    result.setValuationPolicy(policy);
    result.setWarnings(new String[0]);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.CAMPAIGN_START_CONFIGURATION, LiveStatus.RESOLVED, null, result);
  }

  private static SxbCampaignStartConfigurationConfigurationViewV1T configurationView() {
    SxbCampaignStartConfigurationProjectionPolicyViewV1T companyPolicy =
        new SxbCampaignStartConfigurationProjectionPolicyViewV1T();
    companyPolicy.setPolicyVersion("npc-equity-operating-company-v2");
    companyPolicy.setEligibleRoles(new String[] {"PRODUCTIVE", "PROCESSING", "SERVICES"});
    companyPolicy.setEligibleKinds(new String[] {"INDUSTRY"});
    companyPolicy.setAllowPlayerOwned(true);
    companyPolicy.setAllowNonFunctional(false);
    companyPolicy.setAllowBuilding(false);
    companyPolicy.setAllowUpgrading(false);
    companyPolicy.setPolicyHash(POLICY_HASH);
    SxbCampaignStartConfigurationConfigurationViewV1T view =
        new SxbCampaignStartConfigurationConfigurationViewV1T();
    view.setSchemaVersion(1L);
    view.setTicksPerDay(1L);
    view.setBoardLotSize(100L);
    view.setBootstrapSharesOutstandingUnits(1_000_000L);
    view.setBootstrapFallbackPriceRaw(10_000L);
    view.setMultiInstrumentEnabled(true);
    view.setMaximumInstrumentCount(16L);
    view.setCompanyProjectionPolicy(companyPolicy);
    view.setValuationPolicyVersion("valuation-v1");
    view.setMinimumMarketCapCredits(100L);
    view.setMaximumMarketCapCredits(1_000_000L);
    view.setValuationPolicyHash(VALUATION_HASH);
    view.setConfigurationHash(CONFIG_HASH);
    view.setCanonicalSnapshot(SNAPSHOT);
    return view;
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private static LunaSettingsBridge.MergedSettingsNormalizerV1 campaignNormalizer() {
    SxbMarketSettingsInputV1T market = new SxbMarketSettingsInputV1T();
    market.setHasTicksPerDay(true);
    market.setTicksPerDay(0L);
    market.setHasBoardLotSize(true);
    market.setBoardLotSize(25L);
    SxbCompanySettingsInputV1T company = new SxbCompanySettingsInputV1T();
    company.setHasIncludePlayerOwned(true);
    company.setIncludePlayerOwned(true);
    SxbMergedPlayerSettingsInputV1T settings = new SxbMergedPlayerSettingsInputV1T();
    settings.setMarket(market);
    settings.setCompany(company);
    SxbOp157NormalizeMergedSettingsJsonResultV1T result =
        new SxbOp157NormalizeMergedSettingsJsonResultV1T();
    result.setSchemaVersion(1L);
    result.setStatus("NORMALIZED");
    result.setSettings(settings);
    result.setCampaignStartValid(true);
    return mergedSettings -> result;
  }
}
