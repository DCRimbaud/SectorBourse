/*
 * 职责：把不可变游戏工业/商品观察投影为不依赖游戏 API 的经济分类契约。
 * 边界：保留市场、工业、运营证据和商品引用，产出确定分类批次；不读取活对象或修改经济状态。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationPortV1;

/** 将不可变游戏观察投影为不依赖游戏 API 的经济分类契约。 */
public final class StarsectorEconomyClassifierAdapter {
  private final EconomySectorClassificationPortV1 classification;
  private final MetricAllocationPortV1 metricAllocation;

  /** 使用保守的原版回退分类器创建适配器。 */
  public StarsectorEconomyClassifierAdapter() {
    this(
        StarsectorEconomyMetricAllocationProjectionV1.INSTANCE,
        StarsectorEconomyClassificationProjectionV1.INSTANCE);
  }

  StarsectorEconomyClassifierAdapter(MetricAllocationPortV1 metricAllocation) {
    this(metricAllocation, StarsectorEconomyClassificationProjectionV1.INSTANCE);
  }

  StarsectorEconomyClassifierAdapter(
      MetricAllocationPortV1 metricAllocation, EconomySectorClassificationPortV1 classification) {
    this.classification = Objects.requireNonNull(classification, "classification");
    this.metricAllocation = Objects.requireNonNull(metricAllocation, "metricAllocation");
  }

  /** 分类输入市场中的全部工业，返回覆盖所有已观察工业的确定性批次。 */
  public EconomySectorClassificationBatchV1 classify(List<GameMarketObservation> markets) {
    List<EconomyIndustryObservationV1> observations = new ArrayList<EconomyIndustryObservationV1>();
    for (GameMarketObservation market : markets) {
      Map<String, GameCommodityObservation> commoditiesById =
          new HashMap<String, GameCommodityObservation>();
      for (GameCommodityObservation commodity : market.commodities()) {
        commoditiesById.put(commodity.id(), commodity);
      }
      List<GameIndustryObservation> industries = market.industries();
      List<OptionalLong> industryIncomeValues = new ArrayList<OptionalLong>();
      List<OptionalLong> industryUpkeepValues = new ArrayList<OptionalLong>();
      for (GameIndustryObservation industry : industries) {
        industryIncomeValues.add(industry.incomeMinorUnits());
        industryUpkeepValues.add(industry.upkeepMinorUnits());
      }
      OptionalLong marketIncome = preferredMarketIncome(market);
      if (!marketIncome.isPresent()) {
        marketIncome = commodityMarketTotal(market.commodities(), true);
      }
      OptionalLong marketUpkeep = market.industryUpkeepMinorUnits();
      if (!marketUpkeep.isPresent() || marketUpkeep.getAsLong() <= 0L) {
        marketUpkeep = commodityMarketTotal(market.commodities(), false);
      }
      List<OptionalLong> allocatedIncome =
          metricAllocation.allocate(marketIncome, industryIncomeValues);
      List<OptionalLong> allocatedUpkeep =
          metricAllocation.allocate(marketUpkeep, industryUpkeepValues);
      for (int index = 0; index < industries.size(); index++) {
        GameIndustryObservation industry = industries.get(index);
        List<EconomyCommodityObservationV1> commodities =
            projectCommodities(industry, commoditiesById);
        OptionalLong income = allocatedIncome.get(index);
        if (!income.isPresent() || income.getAsLong() <= 0L) {
          income = commodityIncome(industry, commoditiesById);
        }
        OptionalLong upkeep = allocatedUpkeep.get(index);
        if (!upkeep.isPresent() || upkeep.getAsLong() <= 0L) {
          upkeep = commodityUpkeep(industry, commoditiesById);
        }
        observations.add(
            new EconomyIndustryObservationV1(
                market.marketId(),
                market.factionId(),
                industry.id(),
                Optional.of(industry.displayName()),
                OptionalLong.empty(),
                industryKind(industry),
                new EconomyIndustryOperationalEvidenceV1(
                    market.playerOwned(),
                    industry.functional(),
                    industry.disrupted(),
                    industry.building(),
                    industry.upgrading()),
                income,
                upkeep,
                industry.disruptedDaysMilli(),
                industry.tags(),
                Collections.<String>emptyList(),
                commodities,
                industry.permanentDamageMinorUnits(),
                industry.restartCostMinorUnits()));
      }
    }
    return classification.classify(observations, Collections.emptyList(), true);
  }

  private static EconomyIndustryKindV1 industryKind(GameIndustryObservation industry) {
    if (industry.structure()) {
      return EconomyIndustryKindV1.STRUCTURE;
    }
    if (industry.industry()) {
      return EconomyIndustryKindV1.INDUSTRY;
    }
    if (industry.other()) {
      return EconomyIndustryKindV1.OTHER;
    }
    return EconomyIndustryKindV1.UNKNOWN;
  }

  private static OptionalLong preferredMarketIncome(GameMarketObservation market) {
    OptionalLong[] candidates = {
      market.industryIncomeMinorUnits(),
      market.grossIncomeMinorUnits(),
      market.netIncomeMinorUnits(),
      market.exportIncomeMinorUnits()
    };
    for (OptionalLong candidate : candidates) {
      if (candidate.isPresent() && candidate.getAsLong() > 0L) {
        return candidate;
      }
    }
    return OptionalLong.empty();
  }

  private static OptionalLong commodityIncome(
      GameIndustryObservation industry, Map<String, GameCommodityObservation> commoditiesById) {
    return commodityValue(industry.supplyCommodityIds(), commoditiesById, true);
  }

  private static OptionalLong commodityUpkeep(
      GameIndustryObservation industry, Map<String, GameCommodityObservation> commoditiesById) {
    return commodityValue(industry.demandCommodityIds(), commoditiesById, false);
  }

  private static OptionalLong commodityMarketTotal(
      List<GameCommodityObservation> commodities, boolean supply) {
    Map<String, GameCommodityObservation> byId = new HashMap<String, GameCommodityObservation>();
    for (GameCommodityObservation commodity : commodities) {
      byId.put(commodity.id(), commodity);
    }
    return commodityValue(new ArrayList<String>(byId.keySet()), byId, supply);
  }

  private static OptionalLong commodityValue(
      List<String> commodityIds,
      Map<String, GameCommodityObservation> commoditiesById,
      boolean supply) {
    long total = 0L;
    boolean seen = false;
    for (String commodityId : commodityIds) {
      GameCommodityObservation commodity = commoditiesById.get(commodityId);
      if (commodity == null) {
        continue;
      }
      long directValue = supply ? commodity.exportIncome() : commodity.demandValue();
      if (directValue > 0L) {
        try {
          total = Math.addExact(total, Math.multiplyExact(directValue, 10_000L));
          seen = true;
        } catch (ArithmeticException overflow) {
          return OptionalLong.empty();
        }
        continue;
      }
      long units =
          supply
              ? Math.max(commodity.maxSupplyUnits(), commodity.availableUnits())
              : commodity.maxDemandUnits();
      long price =
          supply
              ? Math.max(commodity.supplyPriceRaw(), commodity.basePriceRaw())
              : Math.max(commodity.demandPriceRaw(), commodity.basePriceRaw());
      if (units <= 0L || price <= 0L) {
        continue;
      }
      try {
        total = Math.addExact(total, Math.multiplyExact(units, price));
        seen = true;
      } catch (ArithmeticException overflow) {
        return OptionalLong.empty();
      }
    }
    return seen ? OptionalLong.of(total) : OptionalLong.empty();
  }

  private static List<EconomyCommodityObservationV1> projectCommodities(
      GameIndustryObservation industry, Map<String, GameCommodityObservation> commoditiesById) {
    Map<String, EconomyCommodityObservationV1> projected =
        new HashMap<String, EconomyCommodityObservationV1>();
    addCommodities(industry.supplyCommodityIds(), commoditiesById, projected);
    addCommodities(industry.demandCommodityIds(), commoditiesById, projected);
    return new ArrayList<EconomyCommodityObservationV1>(projected.values());
  }

  private static void addCommodities(
      List<String> commodityIds,
      Map<String, GameCommodityObservation> commoditiesById,
      Map<String, EconomyCommodityObservationV1> projected) {
    for (String commodityId : commodityIds) {
      if (projected.containsKey(commodityId)) {
        continue;
      }
      GameCommodityObservation source = commoditiesById.get(commodityId);
      projected.put(
          commodityId,
          new EconomyCommodityObservationV1(
              commodityId,
              source == null ? Optional.<String>empty() : Optional.of(source.displayName()),
              OptionalLong.empty(),
              source == null ? Collections.<String>emptyList() : source.tags(),
              Collections.<String>emptyList()));
    }
  }

  /** 市场级财务总量到行业值的窄只读端口。 */
  interface MetricAllocationPortV1 {
    List<OptionalLong> allocate(OptionalLong marketTotal, List<OptionalLong> industryValues);
  }
}
