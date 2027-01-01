/*
 * 职责：在宿主经济观察 DTO 与唯一协议生成的强类型 ABI138/ABI102/ABI117 DTO 之间做无动态键映射。
 * 边界：只复制明确字段和枚举，不计算业务哈希、不解释字符串键树、不接受 JSON。
 * 失败语义：生成 wire 值缺失、枚举未知或 Rust 返回哈希与本地 DTO 不一致时 fail closed。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.adapters.starsector.observation.StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import sxb.protocol.SxbCompanyDayShutdownFacilityRequestV1T;
import sxb.protocol.SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T;
import sxb.protocol.SxbCompanyLifecycleCompanyMarketObservationRequestV1T;
import sxb.protocol.SxbCompanyLifecycleCompanyObservationBatchRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionClassificationBatchRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionClassificationRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionObservationRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionPolicyRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyBootstrapFallbackCompanyRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyBootstrapFallbackRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyClassificationBatchViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyClassificationResultViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCommodityObservationViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCommodityRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyDayObservationViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyLifecyclePolicyViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyObservationBatchViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyIndustryObservationViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyIndustryRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyMarketRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationCommodityRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationConditionRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationEventRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1KindV1;
import sxb.protocol.SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationIndustryRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationMarketRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyPolicyRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyProjectedHashViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyProjectedIndustryViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyShutdownEvidenceViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblySourceProjectionViewV1T;
import sxb.protocol.SxbEnumCoreCompanyMarketOwnershipV1;
import sxb.protocol.SxbEnumCoreCompanyMarketVisibilityV1;
import sxb.protocol.SxbEnumCoreCompanyScanStatusV1;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyLifecyclePolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyMarketObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapCompanyObservationBatchDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapShutdownFacilityEvidenceDtoV1T;
import sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T;

/** 经济观察与生成 typed wire DTO 的零动态字段映射器。 */
final class StarsectorEconomyTypedWireV1 {
  private StarsectorEconomyTypedWireV1() {}

  static SxbEconomyObservationAssemblyMarketRequestV1T toClassificationMarket(
      GameMarketObservation market) {
    SxbEconomyObservationAssemblyMarketRequestV1T output =
        new SxbEconomyObservationAssemblyMarketRequestV1T();
    output.setMarketId(market.marketId());
    output.setFactionId(market.factionId());
    output.setPlayerOwned(market.playerOwned());
    setOptionalLong(
        market.industryIncomeMinorUnits(),
        output::setHasIndustryIncomeMinorUnits,
        output::setIndustryIncomeMinorUnits);
    setOptionalLong(
        market.grossIncomeMinorUnits(),
        output::setHasGrossIncomeMinorUnits,
        output::setGrossIncomeMinorUnits);
    setOptionalLong(
        market.netIncomeMinorUnits(),
        output::setHasNetIncomeMinorUnits,
        output::setNetIncomeMinorUnits);
    setOptionalLong(
        market.exportIncomeMinorUnits(),
        output::setHasExportIncomeMinorUnits,
        output::setExportIncomeMinorUnits);
    setOptionalLong(
        market.industryUpkeepMinorUnits(),
        output::setHasIndustryUpkeepMinorUnits,
        output::setIndustryUpkeepMinorUnits);
    SxbEconomyObservationAssemblyIndustryRequestV1T[] industries =
        new SxbEconomyObservationAssemblyIndustryRequestV1T[market.industries().size()];
    for (int index = 0; index < industries.length; index++) {
      industries[index] = toClassificationIndustry(market.industries().get(index));
    }
    output.setIndustries(industries);
    SxbEconomyObservationAssemblyCommodityRequestV1T[] commodities =
        new SxbEconomyObservationAssemblyCommodityRequestV1T[market.commodities().size()];
    for (int index = 0; index < commodities.length; index++) {
      commodities[index] = toClassificationCommodity(market.commodities().get(index));
    }
    output.setCommodities(commodities);
    return output;
  }

  static SxbEconomyObservationAssemblyObservationMarketRequestV1T toProjectionMarket(
      GameMarketObservation market,
      long[] industryRefs,
      long[] commodityRefs,
      long[] conditionRefs) {
    SxbEconomyObservationAssemblyObservationMarketRequestV1T output =
        new SxbEconomyObservationAssemblyObservationMarketRequestV1T();
    output.setMarketId(market.marketId());
    output.setFactionId(market.factionId());
    output.setSize(market.size());
    output.setPlayerOwned(market.playerOwned());
    setNullableLong(
        market.stabilityMilli(),
        output::setHasStabilityMilli,
        output::setStabilityMilliIsNull,
        output::setStabilityMilli);
    setNullableLong(
        market.netIncomeMinorUnits(),
        output::setHasNetIncomeMinorUnits,
        output::setNetIncomeMinorUnitsIsNull,
        output::setNetIncomeMinorUnits);
    setNullableLong(
        market.grossIncomeMinorUnits(),
        output::setHasGrossIncomeMinorUnits,
        output::setGrossIncomeMinorUnitsIsNull,
        output::setGrossIncomeMinorUnits);
    setNullableLong(
        market.exportIncomeMinorUnits(),
        output::setHasExportIncomeMinorUnits,
        output::setExportIncomeMinorUnitsIsNull,
        output::setExportIncomeMinorUnits);
    setNullableLong(
        market.industryIncomeMinorUnits(),
        output::setHasIndustryIncomeMinorUnits,
        output::setIndustryIncomeMinorUnitsIsNull,
        output::setIndustryIncomeMinorUnits);
    setNullableLong(
        market.industryUpkeepMinorUnits(),
        output::setHasIndustryUpkeepMinorUnits,
        output::setIndustryUpkeepMinorUnitsIsNull,
        output::setIndustryUpkeepMinorUnits);
    output.setTags(market.tags().toArray(new String[0]));
    output.setIndustryIds(market.industryIds().toArray(new String[0]));
    output.setIndustryRefs(industryRefs);
    output.setCommodityRefs(commodityRefs);
    output.setConditionRefs(conditionRefs);
    return output;
  }

  static SxbEconomyObservationAssemblyObservationIndustryRequestV1T toProjectionIndustry(
      GameIndustryObservation industry, List<SourceCandidateV1> sources) {
    SxbEconomyObservationAssemblyObservationIndustryRequestV1T output =
        new SxbEconomyObservationAssemblyObservationIndustryRequestV1T();
    output.setId(industry.id());
    output.setSourceModId(industry.sourceModId());
    output.setTags(industry.tags().toArray(new String[0]));
    output.setIndustry(industry.industry());
    output.setStructure(industry.structure());
    output.setOther(industry.other());
    output.setFunctional(industry.functional());
    output.setDisrupted(industry.disrupted());
    output.setBuilding(industry.building());
    output.setUpgrading(industry.upgrading());
    setNullableLong(
        industry.incomeMinorUnits(),
        output::setHasIncomeMinorUnits,
        output::setIncomeMinorUnitsIsNull,
        output::setIncomeMinorUnits);
    setNullableLong(
        industry.upkeepMinorUnits(),
        output::setHasUpkeepMinorUnits,
        output::setUpkeepMinorUnitsIsNull,
        output::setUpkeepMinorUnits);
    setNullableLong(
        industry.disruptedDaysMilli(),
        output::setHasDisruptedDaysMilli,
        output::setDisruptedDaysMilliIsNull,
        output::setDisruptedDaysMilli);
    output.setSupplyCommodityIds(industry.supplyCommodityIds().toArray(new String[0]));
    output.setDemandCommodityIds(industry.demandCommodityIds().toArray(new String[0]));
    SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1T[] evidence =
        new SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1T[sources.size()];
    for (int index = 0; index < sources.size(); index++) {
      SourceCandidateV1 source = Objects.requireNonNull(sources.get(index), "evidence source");
      SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1T encoded =
          new SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1T();
      encoded.setSourceId(source.sourceId());
      if (!source.available()) {
        encoded.setKind(
            SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1KindV1.Unavailable);
      } else {
        encoded.setKind(
            SxbEconomyObservationAssemblyObservationEvidenceSourceRequestV1KindV1.Value);
        setNullableLong(
            source.evidence().permanentDamageMinorUnits(),
            encoded::setHasPermanentDamageMinorUnits,
            encoded::setPermanentDamageMinorUnitsIsNull,
            encoded::setPermanentDamageMinorUnits);
        setNullableLong(
            source.evidence().restartCostMinorUnits(),
            encoded::setHasRestartCostMinorUnits,
            encoded::setRestartCostMinorUnitsIsNull,
            encoded::setRestartCostMinorUnits);
      }
      evidence[index] = encoded;
    }
    output.setEvidenceSources(evidence);
    return output;
  }

  static SxbEconomyObservationAssemblyObservationCommodityRequestV1T toProjectionCommodity(
      GameCommodityObservation commodity) {
    SxbEconomyObservationAssemblyObservationCommodityRequestV1T output =
        new SxbEconomyObservationAssemblyObservationCommodityRequestV1T();
    output.setId(commodity.id());
    output.setSourceModId(commodity.sourceModId());
    output.setTags(commodity.tags().toArray(new String[0]));
    output.setAvailableUnits(commodity.availableUnits());
    output.setMaxSupplyUnits(commodity.maxSupplyUnits());
    output.setMaxDemandUnits(commodity.maxDemandUnits());
    output.setStockpileUnits(commodity.stockpileUnits());
    output.setBasePriceRaw(commodity.basePriceRaw());
    output.setSupplyPriceRaw(commodity.supplyPriceRaw());
    output.setDemandPriceRaw(commodity.demandPriceRaw());
    output.setExportIncome(commodity.exportIncome());
    output.setDemandValue(commodity.demandValue());
    output.setDeficitUnits(commodity.deficitUnits());
    output.setExcessUnits(commodity.excessUnits());
    output.setIllegal(commodity.illegal());
    output.setSupplyLegal(commodity.supplyLegal());
    output.setDemandLegal(commodity.demandLegal());
    setNullableLong(
        commodity.exportMarketSharePpm(),
        output::setHasExportMarketSharePpm,
        output::setExportMarketSharePpmIsNull,
        output::setExportMarketSharePpm);
    setNullableLong(
        commodity.marketValueSharePpm(),
        output::setHasMarketValueSharePpm,
        output::setMarketValueSharePpmIsNull,
        output::setMarketValueSharePpm);
    setNullableLong(
        commodity.maxExportGlobal(),
        output::setHasMaxExportGlobal,
        output::setMaxExportGlobalIsNull,
        output::setMaxExportGlobal);
    setNullableLong(
        commodity.maxExportForFaction(),
        output::setHasMaxExportForFaction,
        output::setMaxExportForFactionIsNull,
        output::setMaxExportForFaction);
    setNullableLong(
        commodity.marketValueRaw(),
        output::setHasMarketValueRaw,
        output::setMarketValueRawIsNull,
        output::setMarketValueRaw);
    setNullableLong(
        commodity.marketValueOutsideFactionRaw(),
        output::setHasMarketValueOutsideFactionRaw,
        output::setMarketValueOutsideFactionRawIsNull,
        output::setMarketValueOutsideFactionRaw);
    return output;
  }

  static SxbEconomyObservationAssemblyObservationConditionRequestV1T toProjectionCondition(
      GameMarketConditionObservation condition) {
    SxbEconomyObservationAssemblyObservationConditionRequestV1T output =
        new SxbEconomyObservationAssemblyObservationConditionRequestV1T();
    output.setConditionId(condition.conditionId());
    output.setInstanceId(condition.instanceId());
    output.setSourceModId(condition.sourceModId());
    output.setRelatedCommodityIds(condition.relatedCommodityIds().toArray(new String[0]));
    output.setTags(condition.tags().toArray(new String[0]));
    return output;
  }

  static SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T toProjectionPriceUpdate(
      GamePriceUpdateObservation update) {
    SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T output =
        new SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T();
    output.setMarketId(update.marketId());
    output.setCommodityId(update.commodityId());
    output.setState(update.state().name());
    setNullableLong(
        update.supplyPriceRaw(),
        output::setHasSupplyPriceRaw,
        output::setSupplyPriceRawIsNull,
        output::setSupplyPriceRaw);
    setNullableLong(
        update.demandPriceRaw(),
        output::setHasDemandPriceRaw,
        output::setDemandPriceRawIsNull,
        output::setDemandPriceRaw);
    setNullableLong(
        update.demandRaw(),
        output::setHasDemandRaw,
        output::setDemandRawIsNull,
        output::setDemandRaw);
    setNullableLong(
        update.availableRaw(),
        output::setHasAvailableRaw,
        output::setAvailableRawIsNull,
        output::setAvailableRaw);
    output.setTimestamp(update.timestamp());
    return output;
  }

  static SxbEconomyObservationAssemblyObservationEventRequestV1T toProjectionEvent(
      GamePublicEventObservation event) {
    SxbEconomyObservationAssemblyObservationEventRequestV1T output =
        new SxbEconomyObservationAssemblyObservationEventRequestV1T();
    output.setEventType(event.eventType());
    output.setEventId(event.eventId());
    output.setStage(event.stage());
    output.setMarketId(event.marketId());
    output.setFactionId(event.factionId());
    output.setRelatedCommodityIds(event.relatedCommodityIds().toArray(new String[0]));
    List<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T> priceUpdates =
        new ArrayList<SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T>(
            event.priceUpdates().size());
    for (GamePriceUpdateObservation update : event.priceUpdates()) {
      priceUpdates.add(toProjectionPriceUpdate(Objects.requireNonNull(update, "priceUpdate")));
    }
    output.setPriceUpdates(
        priceUpdates.toArray(new SxbEconomyObservationAssemblyObservationPriceUpdateRequestV1T[0]));
    return output;
  }

  static SxbEconomyCompanyProjectionClassificationBatchRequestV1T toCompanyClassificationBatch(
      EconomySectorClassificationBatchV1 batch) {
    SxbEconomyCompanyProjectionClassificationBatchRequestV1T output =
        new SxbEconomyCompanyProjectionClassificationBatchRequestV1T();
    output.setClassificationHash(batch.classificationHash());
    SxbEconomyCompanyProjectionClassificationRequestV1T[] results =
        new SxbEconomyCompanyProjectionClassificationRequestV1T[batch.results().size()];
    for (int index = 0; index < batch.results().size(); index++) {
      EconomySectorClassificationV1 source = batch.results().get(index);
      SxbEconomyCompanyProjectionClassificationRequestV1T target =
          new SxbEconomyCompanyProjectionClassificationRequestV1T();
      target.setClassificationHash(source.classificationHash());
      target.setStatus(source.status().name());
      target.setRole(source.role().name());
      sxb.protocol.SxbEconomyCompanyProjectionAggregationKeyRequestV1T aggregationKey =
          new sxb.protocol.SxbEconomyCompanyProjectionAggregationKeyRequestV1T();
      aggregationKey.setKind(source.aggregationKey().kind().name());
      aggregationKey.setFactionId(source.aggregationKey().factionId());
      aggregationKey.setNormalizedFactionId(source.aggregationKey().normalizedFactionId());
      aggregationKey.setAggregationIdentity(source.aggregationKey().aggregationIdentity());
      aggregationKey.setKeyHash(source.aggregationKey().keyHash());
      target.setAggregationKey(aggregationKey);
      EconomyIndustryObservationV1 observation = source.observation();
      SxbEconomyCompanyProjectionObservationRequestV1T encodedObservation =
          new SxbEconomyCompanyProjectionObservationRequestV1T();
      encodedObservation.setMarketId(observation.marketId());
      encodedObservation.setFactionId(observation.factionId());
      encodedObservation.setNormalizedFactionId(observation.normalizedFactionId());
      encodedObservation.setIndustryId(observation.industryId());
      encodedObservation.setNormalizedIndustryId(observation.normalizedIndustryId());
      setOptionalLong(
          observation.sourceQuantity(),
          encodedObservation::setHasSourceQuantity,
          encodedObservation::setSourceQuantity);
      encodedObservation.setKind(observation.kind().name());
      EconomyIndustryOperationalEvidenceV1 evidence = observation.operationalEvidence();
      encodedObservation.setPlayerOwned(evidence.playerOwned());
      encodedObservation.setFunctional(evidence.functional());
      encodedObservation.setDisrupted(evidence.disrupted());
      encodedObservation.setBuilding(evidence.building());
      encodedObservation.setUpgrading(evidence.upgrading());
      setOptionalLong(
          observation.incomeMinorUnits(),
          encodedObservation::setHasIncomeMinorUnits,
          encodedObservation::setIncomeMinorUnits);
      setOptionalLong(
          observation.upkeepMinorUnits(),
          encodedObservation::setHasUpkeepMinorUnits,
          encodedObservation::setUpkeepMinorUnits);
      setOptionalLong(
          observation.disruptedDaysMilli(),
          encodedObservation::setHasDisruptedDaysMilli,
          encodedObservation::setDisruptedDaysMilli);
      setOptionalLong(
          observation.permanentDamageMinorUnits(),
          encodedObservation::setHasPermanentDamageMinorUnits,
          encodedObservation::setPermanentDamageMinorUnits);
      setOptionalLong(
          observation.restartCostMinorUnits(),
          encodedObservation::setHasRestartCostMinorUnits,
          encodedObservation::setRestartCostMinorUnits);
      encodedObservation.setObservationHash(observation.observationHash());
      target.setObservation(encodedObservation);
      results[index] = target;
    }
    output.setResults(results);
    return output;
  }

  static SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] toCompanyCatalog(
      CompanyCatalogV1 catalog) {
    SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] output =
        new SxbEconomyCompanyProjectionCatalogEntryRequestV1T[catalog.entries().size()];
    for (int index = 0; index < output.length; index++) {
      CompanyCatalogEntryV1 entry = catalog.entries().get(index);
      SxbEconomyCompanyProjectionCatalogEntryRequestV1T target =
          new SxbEconomyCompanyProjectionCatalogEntryRequestV1T();
      target.setCompanyId(entry.companyId());
      target.setProfileId(entry.profileId());
      target.setSourceModId(entry.sourceModId());
      target.setFactionId(entry.factionId());
      target.setCategoryId(entry.categoryId());
      target.setChineseName(entry.chineseName());
      target.setEnglishName(entry.englishName());
      target.setTicker(entry.ticker());
      target.setCatalogSource(entry.catalogSource());
      target.setRuntimeState(entry.runtimeState());
      target.setDisplayNameOverride(entry.displayNameOverride().orElse(null));
      output[index] = target;
    }
    return output;
  }

  static SxbEconomyCompanyProjectionPolicyRequestV1T toCompanyPolicy(
      EconomyCompanyProjectionPolicyV1 policy) {
    SxbEconomyCompanyProjectionPolicyRequestV1T output =
        new SxbEconomyCompanyProjectionPolicyRequestV1T();
    output.setPolicyVersion(policy.policyVersion());
    output.setEligibleRoles(enumNames(policy.eligibleRoles()));
    output.setEligibleKinds(enumNames(policy.eligibleKinds()));
    output.setAllowPlayerOwned(policy.allowPlayerOwned());
    output.setAllowNonFunctional(policy.allowNonFunctional());
    output.setAllowBuilding(policy.allowBuilding());
    output.setAllowUpgrading(policy.allowUpgrading());
    return output;
  }

  static SxbEconomyObservationAssemblyCatalogEntryRequestV1T[] toObservationCatalog(
      CompanyCatalogV1 catalog) {
    SxbEconomyObservationAssemblyCatalogEntryRequestV1T[] output =
        new SxbEconomyObservationAssemblyCatalogEntryRequestV1T[catalog.entries().size()];
    for (int index = 0; index < output.length; index++) {
      CompanyCatalogEntryV1 entry = catalog.entries().get(index);
      SxbEconomyObservationAssemblyCatalogEntryRequestV1T target =
          new SxbEconomyObservationAssemblyCatalogEntryRequestV1T();
      target.setCompanyId(entry.companyId());
      target.setProfileId(entry.profileId());
      target.setSourceModId(entry.sourceModId());
      target.setFactionId(entry.factionId());
      target.setCategoryId(entry.categoryId());
      target.setChineseName(entry.chineseName());
      target.setEnglishName(entry.englishName());
      target.setTicker(entry.ticker());
      target.setCatalogSource(entry.catalogSource());
      target.setRuntimeState(entry.runtimeState());
      Optional<String> displayNameOverride = entry.displayNameOverride();
      target.setHasDisplayNameOverride(true);
      target.setDisplayNameOverrideIsNull(!displayNameOverride.isPresent());
      if (displayNameOverride.isPresent()) {
        target.setDisplayNameOverride(displayNameOverride.get());
      }
      output[index] = target;
    }
    return output;
  }

  static SxbEconomyObservationAssemblyPolicyRequestV1T toObservationPolicy(
      EconomyCompanyProjectionPolicyV1 policy) {
    SxbEconomyObservationAssemblyPolicyRequestV1T output =
        new SxbEconomyObservationAssemblyPolicyRequestV1T();
    output.setPolicyVersion(policy.policyVersion());
    output.setEligibleRoles(enumNames(policy.eligibleRoles()));
    output.setEligibleKinds(enumNames(policy.eligibleKinds()));
    output.setAllowPlayerOwned(policy.allowPlayerOwned());
    output.setAllowNonFunctional(policy.allowNonFunctional());
    output.setAllowBuilding(policy.allowBuilding());
    output.setAllowUpgrading(policy.allowUpgrading());
    return output;
  }

  static SxbEconomyObservationAssemblyBootstrapFallbackRequestV1T toBootstrapFallback(
      StarsectorCompanyDayObservationProjectionV1.BootstrapFallbackV1 fallback) {
    SxbEconomyObservationAssemblyBootstrapFallbackCompanyRequestV1T company =
        new SxbEconomyObservationAssemblyBootstrapFallbackCompanyRequestV1T();
    company.setAggregationKind(fallback.company().aggregationKind().name());
    company.setFactionId(fallback.company().factionId());
    company.setNormalizedSector(fallback.company().normalizedSector());
    company.setHasIndependentMarketId(true);
    company.setIndependentMarketIdIsNull(!fallback.company().independentMarketId().isPresent());
    if (fallback.company().independentMarketId().isPresent()) {
      company.setIndependentMarketId(fallback.company().independentMarketId().get());
    }
    SxbEconomyObservationAssemblyBootstrapFallbackRequestV1T output =
        new SxbEconomyObservationAssemblyBootstrapFallbackRequestV1T();
    output.setCompany(company);
    output.setMarketId(fallback.marketId());
    output.setSourceEvidenceHash(fallback.sourceEvidenceHash());
    output.setPlayerOwned(fallback.playerOwned());
    return output;
  }

  static EconomySectorClassificationBatchV1 fromClassificationView(
      SxbEconomyObservationAssemblyClassificationBatchViewV1T source) {
    requireTable(source, "classification");
    SxbEconomyObservationAssemblyClassificationResultViewV1T[] rows = source.getResults();
    requireTable(rows, "classification.results");
    List<EconomySectorClassificationV1> results =
        new ArrayList<EconomySectorClassificationV1>(rows.length);
    for (SxbEconomyObservationAssemblyClassificationResultViewV1T row : rows) {
      results.add(fromClassificationResult(row));
    }
    return EconomySectorClassificationBatchV1.fromAuthoritativeFields(
        results,
        requireHash(source.getObservationSetHash(), "observationSetHash"),
        requireHash(source.getClassificationHash(), "classificationHash"));
  }

  static ObservationSourceProjectionV1 fromSourceProjectionView(
      SxbEconomyObservationAssemblySourceProjectionViewV1T source) {
    requireTable(source, "sourceProjection");
    SxbEconomyObservationAssemblyProjectedIndustryViewV1T[] industries = source.getIndustries();
    requireTable(industries, "sourceProjection.industries");
    List<ObservationSourceProjectionV1.IndustryProjectionV1> industryValues =
        new ArrayList<ObservationSourceProjectionV1.IndustryProjectionV1>(industries.length);
    for (SxbEconomyObservationAssemblyProjectedIndustryViewV1T item : industries) {
      requireTable(item, "industry projection");
      OptionalLong permanentDamage =
          item.getHasPermanentDamageMinorUnits()
              ? OptionalLong.of(item.getPermanentDamageMinorUnits())
              : OptionalLong.empty();
      OptionalLong restartCost =
          item.getHasRestartCostMinorUnits()
              ? OptionalLong.of(item.getRestartCostMinorUnits())
              : OptionalLong.empty();
      industryValues.add(
          new ObservationSourceProjectionV1.IndustryProjectionV1(
              requireHash(item.getSourceHash(), "industry sourceHash"),
              StarsectorIndustryDisruptionEvidenceV1.of(permanentDamage, restartCost)));
    }
    return new ObservationSourceProjectionV1(
        industryValues,
        hashList(source.getCommodities(), "commodities"),
        hashList(source.getConditions(), "conditions"),
        hashList(source.getPriceUpdates(), "priceUpdates"),
        hashList(source.getEvents(), "events"),
        hashList(source.getMarkets(), "markets"));
  }

  static SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T toBootstrapCompanyDay(
      SxbEconomyObservationAssemblyCompanyDayObservationViewV1T source) {
    requireTable(source, "companyDayObservation");
    SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T output =
        new SxbHostRuntimeBootstrapCompanyDayInitializationDtoV1T();
    output.setCatalogSnapshot(requireBytes(source.getCatalogSnapshot(), "catalogSnapshot"));
    output.setBatch(toBootstrapBatch(source.getBatch()));
    output.setPolicy(toBootstrapPolicy(source.getPolicy()));
    output.setGameDay(source.getGameDay());
    SxbEconomyObservationAssemblyShutdownEvidenceViewV1T[] shutdown = source.getShutdownEvidence();
    requireTable(shutdown, "companyDayObservation.shutdownEvidence");
    SxbHostRuntimeBootstrapShutdownFacilityEvidenceDtoV1T[] encodedShutdown =
        new SxbHostRuntimeBootstrapShutdownFacilityEvidenceDtoV1T[shutdown.length];
    for (int index = 0; index < shutdown.length; index++) {
      SxbEconomyObservationAssemblyShutdownEvidenceViewV1T item =
          Objects.requireNonNull(shutdown[index], "shutdown evidence");
      SxbHostRuntimeBootstrapShutdownFacilityEvidenceDtoV1T target =
          new SxbHostRuntimeBootstrapShutdownFacilityEvidenceDtoV1T();
      target.setFacilityId(requireText(item.getFacilityId(), "facilityId"));
      target.setHasMonthlyIncomeMinorUnits(item.getHasMonthlyIncomeMinorUnits());
      if (item.getHasMonthlyIncomeMinorUnits()) {
        target.setMonthlyIncomeMinorUnits(item.getMonthlyIncomeMinorUnits());
      }
      target.setHasRemainingDisruptedDaysMilli(item.getHasRemainingDisruptedDaysMilli());
      if (item.getHasRemainingDisruptedDaysMilli()) {
        target.setRemainingDisruptedDaysMilli(item.getRemainingDisruptedDaysMilli());
      }
      target.setHasPermanentDamageMinorUnits(item.getHasPermanentDamageMinorUnits());
      if (item.getHasPermanentDamageMinorUnits()) {
        target.setPermanentDamageMinorUnits(item.getPermanentDamageMinorUnits());
      }
      target.setHasRestartCostMinorUnits(item.getHasRestartCostMinorUnits());
      if (item.getHasRestartCostMinorUnits()) {
        target.setRestartCostMinorUnits(item.getRestartCostMinorUnits());
      }
      target.setFunctional(item.getFunctional());
      target.setDisrupted(item.getDisrupted());
      encodedShutdown[index] = target;
    }
    output.setShutdownEvidence(encodedShutdown);
    return output;
  }

  static SxbMarketAdvanceCompanyDayObservationDtoV1T toMarketAdvanceCompanyDay(
      SxbEconomyObservationAssemblyCompanyDayObservationViewV1T source) {
    requireTable(source, "companyDayObservation");
    SxbMarketAdvanceCompanyDayObservationDtoV1T output =
        new SxbMarketAdvanceCompanyDayObservationDtoV1T();
    output.setCatalogSnapshot(requireBytes(source.getCatalogSnapshot(), "catalogSnapshot"));
    output.setBatch(toLifecycleBatch(source.getBatch()));
    output.setPolicy(toLifecyclePolicy(source.getPolicy()));
    output.setGameDay(source.getGameDay());
    SxbEconomyObservationAssemblyShutdownEvidenceViewV1T[] shutdown = source.getShutdownEvidence();
    requireTable(shutdown, "companyDayObservation.shutdownEvidence");
    SxbCompanyDayShutdownFacilityRequestV1T[] encodedShutdown =
        new SxbCompanyDayShutdownFacilityRequestV1T[shutdown.length];
    for (int index = 0; index < shutdown.length; index++) {
      SxbEconomyObservationAssemblyShutdownEvidenceViewV1T item =
          Objects.requireNonNull(shutdown[index], "shutdown evidence");
      SxbCompanyDayShutdownFacilityRequestV1T target =
          new SxbCompanyDayShutdownFacilityRequestV1T();
      target.setFacilityId(requireText(item.getFacilityId(), "facilityId"));
      target.setHasMonthlyIncomeMinorUnits(item.getHasMonthlyIncomeMinorUnits());
      if (item.getHasMonthlyIncomeMinorUnits()) {
        target.setMonthlyIncomeMinorUnits(item.getMonthlyIncomeMinorUnits());
      }
      target.setHasRemainingDisruptedDaysMilli(item.getHasRemainingDisruptedDaysMilli());
      if (item.getHasRemainingDisruptedDaysMilli()) {
        target.setRemainingDisruptedDaysMilli(item.getRemainingDisruptedDaysMilli());
      }
      target.setHasPermanentDamageMinorUnits(item.getHasPermanentDamageMinorUnits());
      if (item.getHasPermanentDamageMinorUnits()) {
        target.setPermanentDamageMinorUnits(item.getPermanentDamageMinorUnits());
      }
      target.setHasRestartCostMinorUnits(item.getHasRestartCostMinorUnits());
      if (item.getHasRestartCostMinorUnits()) {
        target.setRestartCostMinorUnits(item.getRestartCostMinorUnits());
      }
      target.setFunctional(item.getFunctional());
      target.setDisrupted(item.getDisrupted());
      encodedShutdown[index] = target;
    }
    output.setShutdownEvidence(encodedShutdown);
    sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T[] mobileSource =
        source.getMobileOperatingObservations();
    if (mobileSource == null) {
      throw new IllegalArgumentException(
          "companyDayObservation.mobileOperatingObservations missing");
    }
    sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T[] mobileEncoded =
        new sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T[mobileSource.length];
    for (int index = 0; index < mobileSource.length; index++) {
      sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T item =
          Objects.requireNonNull(mobileSource[index], "mobile operating observation");
      sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T target =
          new sxb.protocol.SxbCompanyDayMobileOperatingObservationRequestV1T();
      target.setCompanyId(requireText(item.getCompanyId(), "companyId"));
      target.setSourceMarketId(requireText(item.getSourceMarketId(), "sourceMarketId"));
      target.setNormalizedSector(requireText(item.getNormalizedSector(), "normalizedSector"));
      target.setSourceFingerprintHash(
          requireText(item.getSourceFingerprintHash(), "sourceFingerprintHash"));
      target.setEconomicFlowProxy(item.getEconomicFlowProxy());
      target.setAssetProxy(item.getAssetProxy());
      mobileEncoded[index] = target;
    }
    output.setMobileOperatingObservations(mobileEncoded);
    // ABI138 只在季末日返回非空季度财务事实；这里原样透传给 ABI117，非季末日保持空数组，
    // 避免为日常快照增加无意义的序列化与持久化开销。
    sxb.protocol.SxbCompanyDayQuarterlyFinancialObservationRequestV1T[] quarterlySource =
        source.getQuarterlyFinancialObservations();
    if (quarterlySource == null) {
      throw new IllegalArgumentException(
          "companyDayObservation.quarterlyFinancialObservations missing");
    }
    sxb.protocol.SxbCompanyDayQuarterlyFinancialObservationRequestV1T[] quarterlyEncoded =
        new sxb.protocol.SxbCompanyDayQuarterlyFinancialObservationRequestV1T
            [quarterlySource.length];
    for (int index = 0; index < quarterlySource.length; index++) {
      sxb.protocol.SxbCompanyDayQuarterlyFinancialObservationRequestV1T item =
          Objects.requireNonNull(quarterlySource[index], "quarterly financial observation");
      sxb.protocol.SxbCompanyDayQuarterlyFinancialObservationRequestV1T target =
          new sxb.protocol.SxbCompanyDayQuarterlyFinancialObservationRequestV1T();
      target.setCompanyId(requireText(item.getCompanyId(), "companyId"));
      target.setInstrumentId(requireText(item.getInstrumentId(), "instrumentId"));
      target.setIncomeKnownSumMinorUnits(item.getIncomeKnownSumMinorUnits());
      target.setIncomeSourceCount(item.getIncomeSourceCount());
      target.setIncomePresentSourceCount(item.getIncomePresentSourceCount());
      target.setUpkeepKnownSumMinorUnits(item.getUpkeepKnownSumMinorUnits());
      target.setUpkeepSourceCount(item.getUpkeepSourceCount());
      target.setUpkeepPresentSourceCount(item.getUpkeepPresentSourceCount());
      quarterlyEncoded[index] = target;
    }
    output.setQuarterlyFinancialObservations(quarterlyEncoded);
    return output;
  }

  private static SxbEconomyObservationAssemblyIndustryRequestV1T toClassificationIndustry(
      GameIndustryObservation industry) {
    SxbEconomyObservationAssemblyIndustryRequestV1T output =
        new SxbEconomyObservationAssemblyIndustryRequestV1T();
    output.setId(industry.id());
    output.setDisplayName(industry.displayName());
    output.setIndustry(industry.industry());
    output.setStructure(industry.structure());
    output.setOther(industry.other());
    output.setFunctional(industry.functional());
    output.setDisrupted(industry.disrupted());
    output.setBuilding(industry.building());
    output.setUpgrading(industry.upgrading());
    setNullableLong(
        industry.incomeMinorUnits(),
        output::setHasIncomeMinorUnits,
        output::setIncomeMinorUnitsIsNull,
        output::setIncomeMinorUnits);
    setNullableLong(
        industry.upkeepMinorUnits(),
        output::setHasUpkeepMinorUnits,
        output::setUpkeepMinorUnitsIsNull,
        output::setUpkeepMinorUnits);
    setNullableLong(
        industry.disruptedDaysMilli(),
        output::setHasDisruptedDaysMilli,
        output::setDisruptedDaysMilliIsNull,
        output::setDisruptedDaysMilli);
    output.setTags(industry.tags().toArray(new String[0]));
    output.setSupplyCommodityIds(industry.supplyCommodityIds().toArray(new String[0]));
    output.setDemandCommodityIds(industry.demandCommodityIds().toArray(new String[0]));
    setNullableLong(
        industry.permanentDamageMinorUnits(),
        output::setHasPermanentDamageMinorUnits,
        output::setPermanentDamageMinorUnitsIsNull,
        output::setPermanentDamageMinorUnits);
    setNullableLong(
        industry.restartCostMinorUnits(),
        output::setHasRestartCostMinorUnits,
        output::setRestartCostMinorUnitsIsNull,
        output::setRestartCostMinorUnits);
    return output;
  }

  private static SxbEconomyObservationAssemblyCommodityRequestV1T toClassificationCommodity(
      GameCommodityObservation commodity) {
    SxbEconomyObservationAssemblyCommodityRequestV1T output =
        new SxbEconomyObservationAssemblyCommodityRequestV1T();
    output.setId(commodity.id());
    output.setSourceModId(commodity.sourceModId());
    output.setDemandClass(commodity.demandClass());
    output.setDisplayName(commodity.displayName());
    output.setTags(commodity.tags().toArray(new String[0]));
    output.setIllegal(commodity.illegal());
    output.setSupplyLegal(commodity.supplyLegal());
    output.setDemandLegal(commodity.demandLegal());
    output.setAvailableUnits(commodity.availableUnits());
    output.setMaxSupplyUnits(commodity.maxSupplyUnits());
    output.setMaxDemandUnits(commodity.maxDemandUnits());
    output.setBasePriceRaw(commodity.basePriceRaw());
    output.setSupplyPriceRaw(commodity.supplyPriceRaw());
    output.setDemandPriceRaw(commodity.demandPriceRaw());
    output.setExportIncome(commodity.exportIncome());
    output.setDemandValue(commodity.demandValue());
    return output;
  }

  private static EconomySectorClassificationV1 fromClassificationResult(
      SxbEconomyObservationAssemblyClassificationResultViewV1T source) {
    requireTable(source, "classification result");
    SxbEconomyObservationAssemblyIndustryObservationViewV1T observationView =
        source.getObservation();
    requireTable(observationView, "classification result observation");
    List<EconomyCommodityObservationV1> commodities =
        new ArrayList<EconomyCommodityObservationV1>();
    SxbEconomyObservationAssemblyCommodityObservationViewV1T[] commodityViews =
        observationView.getCommodities();
    requireTable(commodityViews, "classification result commodities");
    for (SxbEconomyObservationAssemblyCommodityObservationViewV1T item : commodityViews) {
      requireTable(item, "commodity observation");
      EconomyCommodityObservationV1 commodity =
          EconomyCommodityObservationV1.fromAuthoritativeFields(
              requireText(item.getCommodityId(), "commodityId"),
              requireText(item.getNormalizedCommodityId(), "normalizedCommodityId"),
              Optional.ofNullable(item.getDisplayName()),
              item.getHasSourceQuantity()
                  ? OptionalLong.of(item.getSourceQuantity())
                  : OptionalLong.empty(),
              stringList(item.getTags(), "commodity tags"),
              stringList(item.getCategories(), "commodity categories"),
              requireHash(item.getObservationHash(), "commodity observationHash"));
      commodities.add(commodity);
    }
    EconomyIndustryKindV1 kind;
    try {
      kind = EconomyIndustryKindV1.valueOf(requireText(observationView.getKind(), "kind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy industry kind is unknown", failure);
    }
    EconomyIndustryObservationV1 observation =
        EconomyIndustryObservationV1.fromAuthoritativeFields(
            requireText(observationView.getMarketId(), "marketId"),
            requireText(observationView.getFactionId(), "factionId"),
            requireText(observationView.getNormalizedFactionId(), "normalizedFactionId"),
            requireText(observationView.getIndustryId(), "industryId"),
            requireText(observationView.getNormalizedIndustryId(), "normalizedIndustryId"),
            Optional.ofNullable(observationView.getIndustryName()),
            observationView.getHasSourceQuantity()
                ? OptionalLong.of(observationView.getSourceQuantity())
                : OptionalLong.empty(),
            kind,
            new EconomyIndustryOperationalEvidenceV1(
                observationView.getPlayerOwned(),
                observationView.getFunctional(),
                observationView.getDisrupted(),
                observationView.getBuilding(),
                observationView.getUpgrading()),
            observationView.getHasIncomeMinorUnits()
                ? OptionalLong.of(observationView.getIncomeMinorUnits())
                : OptionalLong.empty(),
            observationView.getHasUpkeepMinorUnits()
                ? OptionalLong.of(observationView.getUpkeepMinorUnits())
                : OptionalLong.empty(),
            observationView.getHasDisruptedDaysMilli()
                ? OptionalLong.of(observationView.getDisruptedDaysMilli())
                : OptionalLong.empty(),
            observationView.getHasPermanentDamageMinorUnits()
                ? OptionalLong.of(observationView.getPermanentDamageMinorUnits())
                : OptionalLong.empty(),
            observationView.getHasRestartCostMinorUnits()
                ? OptionalLong.of(observationView.getRestartCostMinorUnits())
                : OptionalLong.empty(),
            stringList(observationView.getTags(), "industry tags"),
            stringList(observationView.getCategories(), "industry categories"),
            commodities,
            requireHash(observationView.getObservationHash(), "observationHash"));
    sxb.protocol.SxbEconomyObservationAssemblyAggregationKeyViewV1T keyView =
        source.getAggregationKey();
    requireTable(keyView, "classification aggregationKey");
    EconomyAggregationKindV1 aggregationKind;
    try {
      aggregationKind = EconomyAggregationKindV1.valueOf(requireText(keyView.getKind(), "kind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy aggregation kind is unknown", failure);
    }
    EconomyAggregationKeyV1 aggregationKey =
        EconomyAggregationKeyV1.fromCanonicalFields(
            aggregationKind,
            requireText(keyView.getFactionId(), "factionId"),
            requireText(keyView.getNormalizedFactionId(), "normalizedFactionId"),
            requireText(keyView.getAggregationIdentity(), "aggregationIdentity"),
            requireHash(keyView.getKeyHash(), "keyHash"));
    EconomyClassificationStatusV1 status;
    try {
      status = EconomyClassificationStatusV1.valueOf(requireText(source.getStatus(), "status"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("economy classification status is unknown", failure);
    }
    List<String> candidates = stringList(source.getCandidateRuleKeys(), "candidateRuleKeys");
    Optional<EconomySectorDefinitionV1> sector = Optional.empty();
    sxb.protocol.SxbEconomyObservationAssemblySectorViewV1T sectorView = source.getSector();
    if (sectorView != null) {
      EconomySectorRoleV1 role;
      try {
        role =
            EconomySectorRoleV1.valueOf(
                requireText(sectorView.getRole(), "classification sector role"));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("economy sector role is unknown", failure);
      }
      sector =
          Optional.of(
              EconomySectorDefinitionV1.fromAuthoritativeFields(
                  requireText(sectorView.getSectorId(), "sectorId"),
                  role,
                  requireHash(sectorView.getDefinitionHash(), "definitionHash")));
    }
    return EconomySectorClassificationV1.fromAuthoritativeFields(
        observation,
        status,
        sector,
        Optional.ofNullable(source.getSelectedRuleKey()),
        candidates,
        aggregationKey,
        requireHash(source.getClassificationHash(), "classificationHash"));
  }

  private static SxbHostRuntimeBootstrapCompanyLifecyclePolicyDtoV1T toBootstrapPolicy(
      SxbEconomyObservationAssemblyCompanyLifecyclePolicyViewV1T source) {
    requireTable(source, "company lifecycle policy");
    SxbHostRuntimeBootstrapCompanyLifecyclePolicyDtoV1T output =
        new SxbHostRuntimeBootstrapCompanyLifecyclePolicyDtoV1T();
    copyPolicy(source, output);
    return output;
  }

  private static SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T toLifecyclePolicy(
      SxbEconomyObservationAssemblyCompanyLifecyclePolicyViewV1T source) {
    requireTable(source, "company lifecycle policy");
    SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T output =
        new SxbCompanyLifecycleCompanyLifecyclePolicyRequestV1T();
    output.setSchemaVersion(source.getSchemaVersion());
    output.setCanonicalEncodingVersion(source.getCanonicalEncodingVersion());
    output.setPolicyVersion(requireText(source.getPolicyVersion(), "policyVersion"));
    output.setCompanyListingMinCompleteScans(source.getCompanyListingMinCompleteScans());
    output.setCompanyListingMinEconomicFlowProxy(source.getCompanyListingMinEconomicFlowProxy());
    output.setCompanyListingMinAssetProxy(source.getCompanyListingMinAssetProxy());
    output.setCompanyListingMinSectorCoveragePpm(source.getCompanyListingMinSectorCoveragePpm());
    output.setIndependentMarketSplitEnabled(source.getIndependentMarketSplitEnabled());
    output.setIndependentMarketSplitMinMarketCount(
        source.getIndependentMarketSplitMinMarketCount());
    output.setIndependentMarketSplitMinCoveragePpm(
        source.getIndependentMarketSplitMinCoveragePpm());
    output.setIndependentMarketSplitMinEconomicFlowProxy(
        source.getIndependentMarketSplitMinEconomicFlowProxy());
    output.setIndependentMarketSplitMinAssetProxy(source.getIndependentMarketSplitMinAssetProxy());
    output.setTombstoneConsecutiveCompleteMissingScans(
        source.getTombstoneConsecutiveCompleteMissingScans());
    output.setOwnershipResolutionStableScans(source.getOwnershipResolutionStableScans());
    output.setRebirthConsecutiveCompleteScans(source.getRebirthConsecutiveCompleteScans());
    output.setPartialHistoryMinValidScans(source.getPartialHistoryMinValidScans());
    output.setMatureHistoryMinValidScans(source.getMatureHistoryMinValidScans());
    output.setStaleAfterGameDays(source.getStaleAfterGameDays());
    output.setSuspensionCoverageThresholdPpm(source.getSuspensionCoverageThresholdPpm());
    output.setDelistReviewCoverageThresholdPpm(source.getDelistReviewCoverageThresholdPpm());
    output.setDelistReviewConsecutiveCompleteScans(
        source.getDelistReviewConsecutiveCompleteScans());
    return output;
  }

  private static void copyPolicy(
      SxbEconomyObservationAssemblyCompanyLifecyclePolicyViewV1T source,
      SxbHostRuntimeBootstrapCompanyLifecyclePolicyDtoV1T output) {
    output.setSchemaVersion(source.getSchemaVersion());
    output.setCanonicalEncodingVersion(source.getCanonicalEncodingVersion());
    output.setPolicyVersion(requireText(source.getPolicyVersion(), "policyVersion"));
    output.setCompanyListingMinCompleteScans(source.getCompanyListingMinCompleteScans());
    output.setCompanyListingMinEconomicFlowProxy(source.getCompanyListingMinEconomicFlowProxy());
    output.setCompanyListingMinAssetProxy(source.getCompanyListingMinAssetProxy());
    output.setCompanyListingMinSectorCoveragePpm(source.getCompanyListingMinSectorCoveragePpm());
    output.setIndependentMarketSplitEnabled(source.getIndependentMarketSplitEnabled());
    output.setIndependentMarketSplitMinMarketCount(
        source.getIndependentMarketSplitMinMarketCount());
    output.setIndependentMarketSplitMinCoveragePpm(
        source.getIndependentMarketSplitMinCoveragePpm());
    output.setIndependentMarketSplitMinEconomicFlowProxy(
        source.getIndependentMarketSplitMinEconomicFlowProxy());
    output.setIndependentMarketSplitMinAssetProxy(source.getIndependentMarketSplitMinAssetProxy());
    output.setTombstoneConsecutiveCompleteMissingScans(
        source.getTombstoneConsecutiveCompleteMissingScans());
    output.setOwnershipResolutionStableScans(source.getOwnershipResolutionStableScans());
    output.setRebirthConsecutiveCompleteScans(source.getRebirthConsecutiveCompleteScans());
    output.setPartialHistoryMinValidScans(source.getPartialHistoryMinValidScans());
    output.setMatureHistoryMinValidScans(source.getMatureHistoryMinValidScans());
    output.setStaleAfterGameDays(source.getStaleAfterGameDays());
    output.setSuspensionCoverageThresholdPpm(source.getSuspensionCoverageThresholdPpm());
    output.setDelistReviewCoverageThresholdPpm(source.getDelistReviewCoverageThresholdPpm());
    output.setDelistReviewConsecutiveCompleteScans(
        source.getDelistReviewConsecutiveCompleteScans());
  }

  private static SxbHostRuntimeBootstrapCompanyObservationBatchDtoV1T toBootstrapBatch(
      SxbEconomyObservationAssemblyCompanyObservationBatchViewV1T source) {
    requireTable(source, "company observation batch");
    SxbHostRuntimeBootstrapCompanyObservationBatchDtoV1T output =
        new SxbHostRuntimeBootstrapCompanyObservationBatchDtoV1T();
    output.setScanId(requireText(source.getScanId(), "scanId"));
    output.setIdempotencyKey(requireText(source.getIdempotencyKey(), "idempotencyKey"));
    output.setCaptureSequence(source.getCaptureSequence());
    output.setGameDay(source.getGameDay());
    output.setScanStatus(scanStatus(source.getScanStatus()));
    output.setAdapterEnabled(source.getAdapterEnabled());
    output.setBaselineReady(source.getBaselineReady());
    output.setEnvironmentGeneration(source.getEnvironmentGeneration());
    output.setSourceObservationHash(
        requireHash(source.getSourceObservationHash(), "sourceObservationHash"));
    SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T[] rows = source.getObservations();
    requireTable(rows, "company observation batch observations");
    SxbHostRuntimeBootstrapCompanyMarketObservationDtoV1T[] observations =
        new SxbHostRuntimeBootstrapCompanyMarketObservationDtoV1T[rows.length];
    for (int index = 0; index < rows.length; index++) {
      SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T item =
          Objects.requireNonNull(rows[index], "market observation");
      SxbHostRuntimeBootstrapCompanyMarketObservationDtoV1T target =
          new SxbHostRuntimeBootstrapCompanyMarketObservationDtoV1T();
      target.setMarketId(requireText(item.getMarketId(), "marketId"));
      target.setMarketInstanceId(requireText(item.getMarketInstanceId(), "marketInstanceId"));
      target.setMarketFingerprintHash(
          requireHash(item.getMarketFingerprintHash(), "marketFingerprintHash"));
      target.setOwnerFactionId(nullableText(item.getOwnerFactionId()));
      target.setOwnership(ownership(item.getOwnership()));
      target.setVisibility(visibility(item.getVisibility()));
      target.setNormalizedSector(requireText(item.getNormalizedSector(), "normalizedSector"));
      target.setSectorClassified(item.getSectorClassified());
      target.setCoveragePpm(item.getCoveragePpm());
      target.setEconomicFlowProxy(item.getEconomicFlowProxy());
      target.setAssetProxy(item.getAssetProxy());
      target.setReadable(item.getReadable());
      target.setActiveEconomy(item.getActiveEconomy());
      target.setMarketGeneration(item.getMarketGeneration());
      target.setReplacementEvidence(item.getReplacementEvidence());
      observations[index] = target;
    }
    output.setObservations(observations);
    output.setDeletionEvidenceMarketIds(
        stringList(source.getDeletionEvidenceMarketIds(), "deletionEvidenceMarketIds")
            .toArray(new String[0]));
    return output;
  }

  static SxbCompanyLifecycleCompanyObservationBatchRequestV1T toLifecycleBatch(
      SxbEconomyObservationAssemblyCompanyObservationBatchViewV1T source) {
    requireTable(source, "company observation batch");
    SxbCompanyLifecycleCompanyObservationBatchRequestV1T output =
        new SxbCompanyLifecycleCompanyObservationBatchRequestV1T();
    output.setScanId(requireText(source.getScanId(), "scanId"));
    output.setIdempotencyKey(requireText(source.getIdempotencyKey(), "idempotencyKey"));
    output.setCaptureSequence(source.getCaptureSequence());
    output.setGameDay(source.getGameDay());
    output.setScanStatus(scanStatus(source.getScanStatus()));
    output.setAdapterEnabled(source.getAdapterEnabled());
    output.setBaselineReady(source.getBaselineReady());
    output.setEnvironmentGeneration(source.getEnvironmentGeneration());
    output.setSourceObservationHash(
        requireHash(source.getSourceObservationHash(), "sourceObservationHash"));
    SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T[] rows = source.getObservations();
    requireTable(rows, "company observation batch observations");
    SxbCompanyLifecycleCompanyMarketObservationRequestV1T[] observations =
        new SxbCompanyLifecycleCompanyMarketObservationRequestV1T[rows.length];
    for (int index = 0; index < rows.length; index++) {
      SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T item =
          Objects.requireNonNull(rows[index], "market observation");
      SxbCompanyLifecycleCompanyMarketObservationRequestV1T target =
          new SxbCompanyLifecycleCompanyMarketObservationRequestV1T();
      target.setMarketId(requireText(item.getMarketId(), "marketId"));
      target.setMarketInstanceId(requireText(item.getMarketInstanceId(), "marketInstanceId"));
      target.setMarketFingerprintHash(
          requireHash(item.getMarketFingerprintHash(), "marketFingerprintHash"));
      target.setOwnerFactionId(nullableText(item.getOwnerFactionId()));
      target.setOwnership(ownership(item.getOwnership()));
      target.setVisibility(visibility(item.getVisibility()));
      target.setNormalizedSector(requireText(item.getNormalizedSector(), "normalizedSector"));
      target.setSectorClassified(item.getSectorClassified());
      target.setCoveragePpm(item.getCoveragePpm());
      target.setEconomicFlowProxy(item.getEconomicFlowProxy());
      target.setAssetProxy(item.getAssetProxy());
      target.setReadable(item.getReadable());
      target.setActiveEconomy(item.getActiveEconomy());
      target.setMarketGeneration(item.getMarketGeneration());
      target.setReplacementEvidence(item.getReplacementEvidence());
      observations[index] = target;
    }
    output.setObservations(observations);
    output.setDeletionEvidenceMarketIds(
        stringList(source.getDeletionEvidenceMarketIds(), "deletionEvidenceMarketIds")
            .toArray(new String[0]));
    return output;
  }

  private static int ownership(String value) {
    String normalized = requireText(value, "ownership");
    if ("NPC".equals(normalized)) {
      return SxbEnumCoreCompanyMarketOwnershipV1.Npc;
    }
    if ("PLAYER".equals(normalized)) {
      return SxbEnumCoreCompanyMarketOwnershipV1.Player;
    }
    if ("UNKNOWN".equals(normalized)) {
      return SxbEnumCoreCompanyMarketOwnershipV1.Unknown;
    }
    throw new IllegalStateException("company market ownership is unknown");
  }

  private static int visibility(String value) {
    String normalized = requireText(value, "visibility");
    if ("VISIBLE".equals(normalized)) {
      return SxbEnumCoreCompanyMarketVisibilityV1.Visible;
    }
    if ("HIDDEN".equals(normalized)) {
      return SxbEnumCoreCompanyMarketVisibilityV1.Hidden;
    }
    if ("TEMPORARY".equals(normalized)) {
      return SxbEnumCoreCompanyMarketVisibilityV1.Temporary;
    }
    if ("STORY".equals(normalized)) {
      return SxbEnumCoreCompanyMarketVisibilityV1.Story;
    }
    throw new IllegalStateException("company market visibility is unknown");
  }

  private static int scanStatus(String value) {
    String normalized = requireText(value, "scanStatus");
    if ("COMPLETE".equals(normalized)) {
      return SxbEnumCoreCompanyScanStatusV1.Complete;
    }
    if ("PARTIAL".equals(normalized)) {
      return SxbEnumCoreCompanyScanStatusV1.Partial;
    }
    if ("ABORTED".equals(normalized)) {
      return SxbEnumCoreCompanyScanStatusV1.Aborted;
    }
    throw new IllegalStateException("company observation scanStatus is unknown");
  }

  private static List<String> hashList(
      SxbEconomyObservationAssemblyProjectedHashViewV1T[] values, String label) {
    requireTable(values, "sourceProjection." + label);
    List<String> output = new ArrayList<String>(values.length);
    for (SxbEconomyObservationAssemblyProjectedHashViewV1T value : values) {
      requireTable(value, label + " projection");
      output.add(requireHash(value.getSourceHash(), label + " sourceHash"));
    }
    return Collections.unmodifiableList(output);
  }

  private static List<String> stringList(String[] values, String label) {
    if (values == null) {
      throw new IllegalStateException(label + " is missing");
    }
    List<String> output = new ArrayList<String>(values.length);
    for (String value : values) {
      output.add(requireText(value, label + " item"));
    }
    return Collections.unmodifiableList(output);
  }

  private static String[] enumNames(java.util.Collection<? extends Enum<?>> values) {
    String[] output = new String[values.size()];
    int index = 0;
    for (Enum<?> value : values) {
      output[index++] = value.name();
    }
    return output;
  }

  private static int[] requireBytes(int[] source, String label) {
    if (source == null) {
      throw new IllegalStateException(label + " is missing");
    }
    return source.clone();
  }

  private static String requireHash(String value, String label) {
    String checked = requireText(value, label);
    if (!checked.matches("[0-9a-f]{64}")) {
      throw new IllegalStateException(label + " must be a lower-case SHA-256 digest");
    }
    return checked;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException(label + " is missing");
    }
    return value;
  }

  private static String nullableText(String value) {
    return value == null || value.trim().isEmpty() ? null : value;
  }

  private static void requireTable(Object value, String label) {
    if (value == null) {
      throw new IllegalStateException(label + " is missing");
    }
  }

  private static void setOptionalLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.LongConsumer valueSetter) {
    Objects.requireNonNull(value, "optionalLong");
    if (value.isPresent()) {
      hasSetter.accept(Boolean.TRUE);
      valueSetter.accept(value.getAsLong());
    }
  }

  private static void setNullableLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.Consumer<Boolean> nullSetter,
      java.util.function.LongConsumer valueSetter) {
    Objects.requireNonNull(value, "optionalLong");
    hasSetter.accept(Boolean.TRUE);
    nullSetter.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      valueSetter.accept(value.getAsLong());
    }
  }

  /** ABI138 来源投影的不可变结果。 */
  static final class ObservationSourceProjectionV1 {
    private final List<IndustryProjectionV1> industries;
    private final List<String> commodities;
    private final List<String> conditions;
    private final List<String> priceUpdates;
    private final List<String> events;
    private final List<String> markets;

    ObservationSourceProjectionV1(
        List<IndustryProjectionV1> industries,
        List<String> commodities,
        List<String> conditions,
        List<String> priceUpdates,
        List<String> events,
        List<String> markets) {
      this.industries =
          Collections.unmodifiableList(new ArrayList<IndustryProjectionV1>(industries));
      this.commodities = Collections.unmodifiableList(new ArrayList<String>(commodities));
      this.conditions = Collections.unmodifiableList(new ArrayList<String>(conditions));
      this.priceUpdates = Collections.unmodifiableList(new ArrayList<String>(priceUpdates));
      this.events = Collections.unmodifiableList(new ArrayList<String>(events));
      this.markets = Collections.unmodifiableList(new ArrayList<String>(markets));
    }

    List<IndustryProjectionV1> industries() {
      return industries;
    }

    List<String> commodities() {
      return commodities;
    }

    List<String> conditions() {
      return conditions;
    }

    List<String> priceUpdates() {
      return priceUpdates;
    }

    List<String> events() {
      return events;
    }

    List<String> markets() {
      return markets;
    }

    static final class IndustryProjectionV1 {
      private final String sourceHash;
      private final StarsectorIndustryDisruptionEvidenceV1 evidence;

      IndustryProjectionV1(String sourceHash, StarsectorIndustryDisruptionEvidenceV1 evidence) {
        this.sourceHash = requireHash(sourceHash, "sourceHash");
        this.evidence = Objects.requireNonNull(evidence, "evidence");
      }

      String sourceHash() {
        return sourceHash;
      }

      StarsectorIndustryDisruptionEvidenceV1 evidence() {
        return evidence;
      }
    }
  }
}
