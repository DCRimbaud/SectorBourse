/*
 * 职责：在战役主线程观察势力元数据与实际运营行业，调用 Rust ABI155 生成/追加运行时公司目录。
 * 边界：只读取宿主 FactionAPI/Description 与既有 Rust 分类结果；准入、搭配、唯一性和身份由 Rust 负责。
 * 失败语义：宿主观察缺失按 Rust 诊断拒绝该势力；协议或生成失败向上抛出，不发布半份目录。
 * 生命周期：仅在启动与读档一次性调用，禁止在日推进、tick、渲染或 UI 回调中调用。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.loading.Description;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogGenerationRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogGenerationResultV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractFactionCompanyPolicyEntryV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractFactionIndustryEvidenceV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractFactionNamingDiagnosticV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 运行时公司目录生成的 Starsector 宿主观察适配器。 */
public final class StarsectorCompanyCatalogNamingV1 {
  private static final Logger LOG = Global.getLogger(StarsectorCompanyCatalogNamingV1.class);
  private static final Set<String> VANILLA_FACTION_IDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "hegemony",
                  "tritachyon",
                  "persean_league",
                  "sindrian_diktat",
                  "luddic_church",
                  "independent",
                  "pirates",
                  "luddic_path",
                  "remnant",
                  "remnants")));

  private StarsectorCompanyCatalogNamingV1() {}

  /** 生成合并目录；existing 为已提交目录（新档传空），manual 为当前静态/显式目录输入。 */
  public static CompanyCatalogV1 generate(
      SectorAPI sector,
      GameEconomySnapshot economy,
      CompanyCatalogV1 existing,
      CompanyCatalogV1 manual) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(economy, "economy");
    Objects.requireNonNull(existing, "existing");
    Objects.requireNonNull(manual, "manual");

    Map<String, FactionObservation> observations = collectObservations(sector, economy);
    SxbCompanyEconomyEquityClosureContractCompanyCatalogGenerationRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyCatalogGenerationRequestV1T();
    payload.setExistingEntries(encodeEntries(existing));
    payload.setManualEntries(encodeEntries(manual));
    payload.setPolicies(encodePolicies(CompanyFactionPolicySettings.load()));
    List<SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T> factions =
        new ArrayList<SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T>(
            observations.size());
    for (FactionObservation observation : observations.values()) {
      factions.add(encodeFaction(observation));
    }
    payload.setFactions(
        factions.toArray(new SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T[0]));
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_CATALOG_GENERATION");
    request.setCompanyCatalogGeneration(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T response =
        CompanyEconomyEquityContractProtocolV1.project(request);
    SxbCompanyEconomyEquityClosureContractCompanyCatalogGenerationResultV1T result =
        response.getCompanyCatalogGeneration();
    if (result == null) {
      throw new IllegalStateException("company catalog generation projection is missing");
    }
    CompanyCatalogV1 merged = CompanyCatalogV1.fromWireEntries(result.getCatalogEntries());
    logResult(observations, result);
    return merged;
  }

  private static Map<String, FactionObservation> collectObservations(
      SectorAPI sector, GameEconomySnapshot economy) {
    Map<String, FactionObservation> observations = new TreeMap<String, FactionObservation>();
    for (GameMarketObservation market : economy.markets()) {
      String factionId = market.factionId();
      if (factionId == null || factionId.trim().isEmpty()) {
        continue;
      }
      FactionObservation observation = observation(observations, factionId);
      for (GameIndustryObservation industry : market.industries()) {
        String sourceModId = industry.sourceModId();
        if (sourceModId != null
            && !sourceModId.trim().isEmpty()
            && !"vanilla".equals(sourceModId)
            && !"unknown".equals(sourceModId)) {
          observation.sourceModCandidates.add(sourceModId);
        }
      }
    }
    EconomySectorClassificationBatchV1 batch = economy.classification();
    for (EconomySectorClassificationV1 classification : batch.results()) {
      EconomyIndustryObservationV1 industry = classification.observation();
      String factionId = industry.factionId();
      if (factionId == null || factionId.trim().isEmpty()) {
        continue;
      }
      FactionObservation observation = observation(observations, factionId);
      observation.industries.add(classification);
    }
    for (FactionObservation observation : observations.values()) {
      populateFactionMetadata(sector, observation);
    }
    return observations;
  }

  private static FactionObservation observation(
      Map<String, FactionObservation> observations, String factionId) {
    FactionObservation observation = observations.get(factionId);
    if (observation == null) {
      observation = new FactionObservation(factionId);
      observations.put(factionId, observation);
    }
    return observation;
  }

  private static void populateFactionMetadata(SectorAPI sector, FactionObservation observation) {
    FactionAPI faction = null;
    try {
      faction = sector.getFaction(observation.factionId);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][CATALOG] Could not read faction " + observation.factionId, failure);
    }
    if (faction != null) {
      try {
        observation.displayName = safe(faction.getDisplayName(), observation.factionId);
      } catch (RuntimeException | LinkageError failure) {
        observation.displayName = observation.factionId;
      }
      try {
        observation.showInIntelTab = Boolean.valueOf(faction.isShowInIntelTab());
      } catch (RuntimeException | LinkageError failure) {
        observation.showInIntelTab = null;
      }
    } else {
      observation.displayName = observation.factionId;
    }
    Description description = null;
    try {
      description =
          Global.getSettings().getDescription(observation.factionId, Description.Type.FACTION);
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn(
          "[SXB][CATALOG] Could not read faction description " + observation.factionId, failure);
    }
    if (description != null) {
      try {
        observation.description = descriptionText(description);
        ModSpecAPI sourceMod = description.getSourceMod();
        if (sourceMod != null && sourceMod.getId() != null && !sourceMod.getId().trim().isEmpty()) {
          observation.sourceModId = sourceMod.getId().trim();
        }
      } catch (RuntimeException | LinkageError failure) {
        LOG.warn(
            "[SXB][CATALOG] Could not read faction description metadata " + observation.factionId,
            failure);
      }
    }
    if (observation.sourceModId.isEmpty()) {
      if ("player".equals(observation.factionId)) {
        observation.sourceModId = "sector_bourse";
      } else if (VANILLA_FACTION_IDS.contains(observation.factionId)) {
        observation.sourceModId = "vanilla";
      } else if (observation.sourceModCandidates.size() == 1) {
        observation.sourceModId = observation.sourceModCandidates.iterator().next();
      }
    }
  }

  private static String descriptionText(Description description) {
    StringBuilder text = new StringBuilder();
    String[] values = {
      safeText(description.getText1()),
      safeText(description.getText2()),
      safeText(description.getText3()),
      safeText(description.getText4()),
      safeText(description.getText5())
    };
    for (String value : values) {
      if (!value.isEmpty()) {
        if (text.length() > 0) {
          text.append(' ');
        }
        text.append(value);
      }
    }
    return text.toString();
  }

  private static String safeText(String value) {
    return value == null ? "" : value.trim();
  }

  private static String safe(String value, String fallback) {
    if (value == null) {
      return fallback;
    }
    String trimmed = value.trim();
    return trimmed.isEmpty() ? fallback : trimmed;
  }

  private static sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[]
      encodeEntries(CompanyCatalogV1 catalog) {
    return encodeEntryList(catalog.entries());
  }

  private static sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[]
      encodeEntryList(List<CompanyCatalogEntryV1> entries) {
    sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] encoded =
        new sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T
            [entries.size()];
    for (int index = 0; index < entries.size(); index++) {
      encoded[index] = CompanyCatalogV1.encodeEntry(entries.get(index));
    }
    return encoded;
  }

  private static SxbCompanyEconomyEquityClosureContractFactionCompanyPolicyEntryV1T[]
      encodePolicies(List<CompanyFactionPolicySettings.PolicyEntryV1> policies) {
    SxbCompanyEconomyEquityClosureContractFactionCompanyPolicyEntryV1T[] encoded =
        new SxbCompanyEconomyEquityClosureContractFactionCompanyPolicyEntryV1T[policies.size()];
    for (int index = 0; index < policies.size(); index++) {
      CompanyFactionPolicySettings.PolicyEntryV1 policy = policies.get(index);
      SxbCompanyEconomyEquityClosureContractFactionCompanyPolicyEntryV1T target =
          new SxbCompanyEconomyEquityClosureContractFactionCompanyPolicyEntryV1T();
      target.setSourceModId(policy.sourceModId());
      target.setFactionId(policy.factionId());
      target.setPolicy(policy.policy());
      encoded[index] = target;
    }
    return encoded;
  }

  private static SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T encodeFaction(
      FactionObservation observation) {
    SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T target =
        new SxbCompanyEconomyEquityClosureContractFactionNamingObservationV1T();
    target.setSourceModId(observation.sourceModId);
    target.setFactionId(observation.factionId);
    target.setDisplayName(observation.displayName);
    target.setDescription(observation.description);
    target.setHasShowInIntelTab(observation.showInIntelTab != null);
    target.setShowInIntelTab(
        observation.showInIntelTab != null && observation.showInIntelTab.booleanValue());
    List<SxbCompanyEconomyEquityClosureContractFactionIndustryEvidenceV1T> industries =
        new ArrayList<SxbCompanyEconomyEquityClosureContractFactionIndustryEvidenceV1T>(
            observation.industries.size());
    for (EconomySectorClassificationV1 classification : observation.industries) {
      EconomyIndustryObservationV1 industry = classification.observation();
      if (!classification.sectorId().isPresent() || !hasCommodityAnchor(industry)) {
        continue;
      }
      SxbCompanyEconomyEquityClosureContractFactionIndustryEvidenceV1T evidence =
          new SxbCompanyEconomyEquityClosureContractFactionIndustryEvidenceV1T();
      evidence.setKind(industry.kind().name());
      evidence.setRole(classification.role().name());
      evidence.setSectorId(classification.sectorId().get());
      evidence.setPlayerOwned(industry.operationalEvidence().playerOwned());
      evidence.setFunctional(industry.operationalEvidence().functional());
      evidence.setBuilding(industry.operationalEvidence().building());
      evidence.setUpgrading(industry.operationalEvidence().upgrading());
      evidence.setTags(industry.tags().toArray(new String[0]));
      LinkedHashSet<String> commodityTags = new LinkedHashSet<String>();
      for (EconomyCommodityObservationV1 commodity : industry.commodities()) {
        commodityTags.addAll(commodity.tags());
        for (String category : commodity.categories()) {
          if (!"commodity_anchor".equals(category) && !category.startsWith("commodity_sector_")) {
            commodityTags.add(category);
          }
        }
      }
      evidence.setCommodityTags(commodityTags.toArray(new String[0]));
      industries.add(evidence);
    }
    target.setIndustries(
        industries.toArray(
            new SxbCompanyEconomyEquityClosureContractFactionIndustryEvidenceV1T[0]));
    return target;
  }

  private static boolean hasCommodityAnchor(EconomyIndustryObservationV1 industry) {
    for (EconomyCommodityObservationV1 commodity : industry.commodities()) {
      if (commodity.categories().contains("commodity_anchor")) {
        return true;
      }
    }
    return false;
  }

  private static void logResult(
      Map<String, FactionObservation> observations,
      SxbCompanyEconomyEquityClosureContractCompanyCatalogGenerationResultV1T result) {
    SxbCompanyEconomyEquityClosureContractFactionNamingDiagnosticV1T[] diagnostics =
        result.getDiagnostics() == null
            ? new SxbCompanyEconomyEquityClosureContractFactionNamingDiagnosticV1T[0]
            : result.getDiagnostics();
    int rejected = 0;
    for (SxbCompanyEconomyEquityClosureContractFactionNamingDiagnosticV1T diagnostic :
        diagnostics) {
      if ("REJECTED".equals(diagnostic.getOutcome())) {
        rejected++;
        LOG.info(
            "[SXB][CATALOG] rejected sourceModId="
                + diagnostic.getSourceModId()
                + " factionId="
                + diagnostic.getFactionId()
                + " reason="
                + diagnostic.getReasonCode()
                + " missingCategories="
                + Arrays.toString(diagnostic.getMissingCategoryIds()));
      } else if (diagnostic.getMissingCategoryIds() != null
          && diagnostic.getMissingCategoryIds().length > 0) {
        LOG.warn(
            "[SXB][CATALOG] partial catalog sourceModId="
                + diagnostic.getSourceModId()
                + " factionId="
                + diagnostic.getFactionId()
                + " missingCategories="
                + Arrays.toString(diagnostic.getMissingCategoryIds()));
      }
    }
    LOG.info(
        "[SXB][CATALOG] runtime naming policy="
            + result.getPolicyVersion()
            + " observedFactions="
            + observations.size()
            + " generated="
            + result.getGeneratedCount()
            + " manualAdded="
            + result.getManualAddedCount()
            + " rejected="
            + rejected);
  }

  private static final class FactionObservation {
    private final String factionId;
    private final Set<String> sourceModCandidates = new LinkedHashSet<String>();
    private final List<EconomySectorClassificationV1> industries =
        new ArrayList<EconomySectorClassificationV1>();
    private String sourceModId = "";
    private String displayName = "";
    private String description = "";
    private Boolean showInIntelTab;

    private FactionObservation(String factionId) {
      this.factionId = factionId;
    }
  }
}
