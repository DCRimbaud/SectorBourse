/*
 * 测试职责：验证开局配置公开入口经 ABI130 投影、闭合 wire 映射、失败关闭和 Java 不重算权威摘要。
 * 边界：使用假原生调用与严格 JSON，不加载 DLL、不读取 LunaLib、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.settings.StarsectorCampaignStartConfigurationProjectionV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;

class StarsectorCampaignStartSettingsTest {
  private static final String EXISTING_HASH =
      "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325";
  private static final String POLICY_HASH = repeat('1');
  private static final String VALUATION_HASH = repeat('2');
  private static final String EXISTING_CANONICAL_JSON =
      "{\"schemaVersion\":1,\"ticksPerDay\":1,\"boardLotSize\":100,"
          + "\"bootstrapSharesOutstandingUnits\":1000000,"
          + "\"bootstrapFallbackPriceRaw\":10000,"
          + "\"multiInstrumentEnabled\":true,\"maximumInstrumentCount\":16,"
          + "\"companyProjectionPolicy\":{\"policyVersion\":"
          + "\"npc-equity-operating-company-v2\",\"eligibleRoles\":"
          + "[\"PRODUCTIVE\",\"PROCESSING\",\"SERVICES\"],"
          + "\"eligibleKinds\":[\"INDUSTRY\"],\"allowPlayerOwned\":true,"
          + "\"allowNonFunctional\":false,\"allowBuilding\":false,"
          + "\"allowUpgrading\":false,\"policyHash\":\""
          + POLICY_HASH
          + "\"},\"valuationPolicyVersion\":\"valuation-v1\","
          + "\"minimumMarketCapCredits\":100,\"maximumMarketCapCredits\":1000000,"
          + "\"valuationPolicyHash\":\""
          + VALUATION_HASH
          + "\",\"configurationHash\":\""
          + EXISTING_HASH
          + "\"}";

  @Test
  void publicFacadeDelegatesFreezeEncodeDecodeAndResolveThroughNativeAbi() {
    List<String> requests = new ArrayList<String>();
    Map<String, String> responses = new LinkedHashMap<String, String>();
    Map<String, Object> document = existingDocument(EXISTING_HASH);
    String canonical = LiveRuntimeJsonWriteV1.write(document);
    assertEquals(EXISTING_CANONICAL_JSON, canonical);
    Map<String, Object> configuration = configurationView(document, canonical);
    responses.put(
        "FREEZE",
        responseJson("RESOLVED", null, Arrays.asList("SETTINGS_WARNING"), configuration, null));
    responses.put("ENCODE", responseJson("RESOLVED", null, Arrays.asList(), configuration, null));
    responses.put("DECODE", responseJson("RESOLVED", null, Arrays.asList(), configuration, null));
    responses.put(
        "RESOLVE_VALUATION_POLICY",
        responseJson(
            "RESOLVED",
            null,
            Arrays.asList(),
            null,
            valuationPolicy("valuation-v1", 100L, 1_000_000L, VALUATION_HASH)));
    StarsectorCampaignStartConfigurationProjectionV1 projection =
        new StarsectorCampaignStartConfigurationProjectionV1(
            request -> {
              requests.add(request);
              Map<String, Object> root = StrictJson.parseObject(request);
              String operation = (String) root.get("operation");
              return responses.get(operation);
            });

    StarsectorCampaignStartConfigurationProjectionV1.FreezeResultV1 freeze =
        projection.freezeCurrent("{\"market\":{\"ticksPerDay\":0}}");
    assertEquals(Arrays.asList("SETTINGS_WARNING"), freeze.warnings());
    assertEquals(EXISTING_HASH, freeze.configuration().configurationHash());
    assertEquals(100L, freeze.configuration().boardLotSize());
    assertEquals(1, requests.size());
    Map<String, Object> freezeRequest = StrictJson.parseObject(requests.get(0));
    assertEquals("FREEZE", freezeRequest.get("operation"));
    assertEquals(
        StrictJson.parseObject("{\"market\":{\"ticksPerDay\":0}}"), freezeRequest.get("settings"));

    CampaignStartConfigurationV1 decoded =
        StarsectorCampaignStartSettings.decodeFrozen(canonical, projection);
    assertEquals(EXISTING_HASH, decoded.configurationHash());
    assertEquals(canonical, decoded.canonicalJson());
    assertEquals(1, decoded.ticksPerDay());
    assertEquals(100L, decoded.boardLotSize());
    assertEquals(1_000_000L, decoded.bootstrapSharesOutstandingUnits());
    assertEquals(10_000L, decoded.bootstrapFallbackPrice().raw());
    assertEquals(16, decoded.maximumInstrumentCount());
    assertEquals(
        EconomyCompanyProjectionPolicyV1.class, decoded.companyProjectionPolicy().getClass());
    assertEquals(
        Arrays.asList(
            EconomySectorRoleV1.PRODUCTIVE,
            EconomySectorRoleV1.PROCESSING,
            EconomySectorRoleV1.SERVICES),
        new ArrayList<EconomySectorRoleV1>(decoded.companyProjectionPolicy().eligibleRoles()));
    assertEquals(
        Arrays.asList(EconomyIndustryKindV1.INDUSTRY),
        new ArrayList<EconomyIndustryKindV1>(decoded.companyProjectionPolicy().eligibleKinds()));
    assertEquals(
        "npc-equity-operating-company-v2", decoded.companyProjectionPolicy().policyVersion());
    Map<String, Object> decodeRequest = StrictJson.parseObject(requests.get(1));
    assertEquals("DECODE", decodeRequest.get("operation"));
    assertEquals(canonical, decodeRequest.get("configurationJson"));

    String encoded = StarsectorCampaignStartSettings.encodeFrozen(decoded, projection);
    assertEquals(canonical, encoded);
    Map<String, Object> encodeRequest = StrictJson.parseObject(requests.get(2));
    assertEquals("ENCODE", encodeRequest.get("operation"));
    assertEquals(canonical, encodeRequest.get("configurationJson"));

    NpcEquityBootstrapValuationPolicyV1 valuation =
        StarsectorCampaignStartSettings.resolveValuationPolicy(decoded, projection);
    assertEquals("valuation-v1", valuation.policyVersion());
    assertEquals(100L, valuation.minimumMarketCapCredits());
    assertEquals(1_000_000L, valuation.maximumMarketCapCredits());
    assertEquals(VALUATION_HASH, valuation.policyHash());
    Map<String, Object> valuationRequest = StrictJson.parseObject(requests.get(3));
    assertEquals("RESOLVE_VALUATION_POLICY", valuationRequest.get("operation"));
    assertEquals(canonical, valuationRequest.get("configurationJson"));

    CampaignStartConfigurationV1 loaded =
        StarsectorCampaignStartSettings.loadCurrent(
            "{\"market\":{\"boardLotSize\":25}}", projection);
    assertEquals(EXISTING_HASH, loaded.configurationHash());
    assertEquals(5, requests.size());
  }

  @Test
  void rejectsMalformedNonCanonicalAndFailedResponses() {
    Map<String, Object> document = existingDocument(EXISTING_HASH);
    String canonical = LiveRuntimeJsonWriteV1.write(document);
    Map<String, Object> configuration = configurationView(document, canonical);

    Map<String, Object> root = responseMap("RESOLVED", null, Arrays.asList(), configuration, null);
    root.put("unexpected", Boolean.TRUE);
    assertThrows(
        IllegalStateException.class,
        () -> projectionReturning(LiveRuntimeJsonWriteV1.write(root)).decodeFrozen(canonical));

    Map<String, Object> missing = new LinkedHashMap<String, Object>(configuration);
    missing.remove("boardLotSize");
    assertThrows(
        IllegalStateException.class,
        () ->
            projectionReturning(response("RESOLVED", null, Arrays.asList(), missing, null))
                .decodeFrozen(canonical));

    Map<String, Object> reversedDocument = existingDocument(EXISTING_HASH);
    @SuppressWarnings("unchecked")
    Map<String, Object> policy =
        (Map<String, Object>) reversedDocument.get("companyProjectionPolicy");
    policy.put("eligibleRoles", Arrays.asList("SERVICES", "PROCESSING", "PRODUCTIVE"));
    Map<String, Object> reversedResponse =
        response(
            "RESOLVED",
            null,
            Arrays.asList(),
            configurationView(reversedDocument, canonical),
            null);
    assertThrows(
        IllegalStateException.class,
        () -> projectionReturning(reversedResponse).decodeFrozen(canonical));

    Map<String, Object> invalid =
        responseMap("INVALID_INPUT", "SXB-CAMPAIGN-START-HASH", Arrays.asList(), null, null);
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> projectionReturning(invalid).decodeFrozen(canonical));
    assertEquals("SXB-CAMPAIGN-START-HASH", failure.getMessage());

    Map<String, Object> inconsistent =
        responseMap(
            "INVALID_INPUT", "SXB-CAMPAIGN-START-HASH", Arrays.asList(), configuration, null);
    assertThrows(
        IllegalStateException.class,
        () -> projectionReturning(inconsistent).decodeFrozen(canonical));

    StarsectorCampaignStartConfigurationProjectionV1 malformedResponse =
        new StarsectorCampaignStartConfigurationProjectionV1(
            request ->
                responseJson("RESOLVED", null, Arrays.asList(), configuration, null)
                    .replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"extra\":true"));
    assertThrows(IllegalStateException.class, () -> malformedResponse.decodeFrozen(canonical));

    StarsectorCampaignStartConfigurationProjectionV1 missingNative =
        new StarsectorCampaignStartConfigurationProjectionV1(
            request -> {
              throw new LinkageError("missing native");
            });
    assertThrows(IllegalStateException.class, () -> missingNative.decodeFrozen(canonical));
  }

  @Test
  void javaKeepsRustAuthoritativeValuesWithoutRecomputingOrRevalidating() {
    String authoritativeHash = repeat('f');
    Map<String, Object> document = existingDocument(authoritativeHash);
    Map<String, Object> configuration = configurationView(document, "{\"opaque\":\"rust-owned\"}");
    StarsectorCampaignStartConfigurationProjectionV1 projection =
        projectionReturning(response("RESOLVED", null, Arrays.asList(), configuration, null));
    CampaignStartConfigurationV1 decoded = projection.decodeFrozen("ignored by fake Rust");
    assertEquals(authoritativeHash, decoded.configurationHash());
    assertEquals("{\"opaque\":\"rust-owned\"}", decoded.canonicalJson());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CampaignStartConfigurationV1.fromRustValidated(
                1,
                100L,
                1_000_000L,
                Price.ofRaw(10_000L),
                true,
                16,
                EconomyCompanyProjectionPolicyV1.defaultPolicy(),
                "valuation-v1",
                100L,
                1_000_000L,
                VALUATION_HASH,
                "",
                "{}"));
  }

  @Test
  void encodeRejectsResponseThatChangesRustAuthoritativeHash() {
    Map<String, Object> originalDocument = existingDocument(EXISTING_HASH);
    String canonical = LiveRuntimeJsonWriteV1.write(originalDocument);
    Map<String, Object> configuration = configurationView(originalDocument, canonical);
    AtomicInteger operations = new AtomicInteger();
    Map<String, String> responses = new LinkedHashMap<String, String>();
    responses.put("DECODE", responseJson("RESOLVED", null, Arrays.asList(), configuration, null));
    Map<String, Object> changedDocument = existingDocument(repeat('e'));
    responses.put(
        "ENCODE",
        responseJson(
            "RESOLVED",
            null,
            Arrays.asList(),
            configurationView(changedDocument, LiveRuntimeJsonWriteV1.write(changedDocument)),
            null));
    StarsectorCampaignStartConfigurationProjectionV1 projection =
        new StarsectorCampaignStartConfigurationProjectionV1(
            request -> {
              operations.incrementAndGet();
              Map<String, Object> root = StrictJson.parseObject(request);
              return responses.get((String) root.get("operation"));
            });
    CampaignStartConfigurationV1 decoded = projection.decodeFrozen(canonical);
    String changedCanonical = LiveRuntimeJsonWriteV1.write(changedDocument);
    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> projection.encodeFrozen(decoded));
    assertTrue(failure.getMessage().contains("hash changed"));
    assertEquals(2, operations.get());
    assertTrue(changedCanonical.contains(repeat('e')));
  }

  private static StarsectorCampaignStartConfigurationProjectionV1 projectionReturning(
      Map<String, Object> response) {
    return projectionReturning(LiveRuntimeJsonWriteV1.write(response));
  }

  private static StarsectorCampaignStartConfigurationProjectionV1 projectionReturning(
      String response) {
    return new StarsectorCampaignStartConfigurationProjectionV1(request -> response);
  }

  private static Map<String, Object> existingDocument(String configurationHash) {
    Map<String, Object> policy = new LinkedHashMap<String, Object>();
    policy.put("policyVersion", "npc-equity-operating-company-v2");
    policy.put("eligibleRoles", Arrays.asList("PRODUCTIVE", "PROCESSING", "SERVICES"));
    policy.put("eligibleKinds", Arrays.asList("INDUSTRY"));
    policy.put("allowPlayerOwned", Boolean.TRUE);
    policy.put("allowNonFunctional", Boolean.FALSE);
    policy.put("allowBuilding", Boolean.FALSE);
    policy.put("allowUpgrading", Boolean.FALSE);
    policy.put("policyHash", POLICY_HASH);
    Map<String, Object> document = new LinkedHashMap<String, Object>();
    document.put("schemaVersion", Integer.valueOf(1));
    document.put("ticksPerDay", Integer.valueOf(1));
    document.put("boardLotSize", Integer.valueOf(100));
    document.put("bootstrapSharesOutstandingUnits", Integer.valueOf(1_000_000));
    document.put("bootstrapFallbackPriceRaw", Integer.valueOf(10_000));
    document.put("multiInstrumentEnabled", Boolean.TRUE);
    document.put("maximumInstrumentCount", Integer.valueOf(16));
    document.put("companyProjectionPolicy", policy);
    document.put("valuationPolicyVersion", "valuation-v1");
    document.put("minimumMarketCapCredits", Integer.valueOf(100));
    document.put("maximumMarketCapCredits", Integer.valueOf(1_000_000));
    document.put("valuationPolicyHash", VALUATION_HASH);
    document.put("configurationHash", configurationHash);
    return document;
  }

  private static Map<String, Object> configurationView(
      Map<String, Object> document, String canonicalJson) {
    Map<String, Object> view = new LinkedHashMap<String, Object>(document);
    view.put("canonicalJson", canonicalJson);
    return view;
  }

  private static Map<String, Object> valuationPolicy(
      String version, long minimum, long maximum, String hash) {
    Map<String, Object> value = new LinkedHashMap<String, Object>();
    value.put("policyVersion", version);
    value.put("minimumMarketCapCredits", Long.valueOf(minimum));
    value.put("maximumMarketCapCredits", Long.valueOf(maximum));
    value.put("policyHash", hash);
    return value;
  }

  private static Map<String, Object> response(
      String status,
      String diagnostic,
      List<String> warnings,
      Map<String, Object> configuration,
      Map<String, Object> valuationPolicy) {
    return responseMap(status, diagnostic, warnings, configuration, valuationPolicy);
  }

  private static String responseJson(
      String status,
      String diagnostic,
      List<String> warnings,
      Map<String, Object> configuration,
      Map<String, Object> valuationPolicy) {
    return LiveRuntimeJsonWriteV1.write(
        responseMap(status, diagnostic, warnings, configuration, valuationPolicy));
  }

  private static Map<String, Object> responseMap(
      String status,
      String diagnostic,
      List<String> warnings,
      Map<String, Object> configuration,
      Map<String, Object> valuationPolicy) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Integer.valueOf(1));
    root.put("status", status);
    root.put("diagnosticCode", diagnostic);
    root.put("warnings", warnings);
    root.put("configuration", configuration);
    root.put("valuationPolicy", valuationPolicy);
    return root;
  }

  private static String repeat(char value) {
    StringBuilder out = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      out.append(value);
    }
    return out.toString();
  }
}
