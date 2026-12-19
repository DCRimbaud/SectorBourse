/*
 * 职责：按固定域字符串和 field order 为商品、工业、市场观察计算 SHA-256。
 * 边界：文本使用 UTF-8 字节长度前缀，可选值区分缺失与数值，列表先写数量；输入必须已稳定排序。
 * 失败语义：不接受 null 字段或可变游戏对象；输出固定为 64 位小写十六进制。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

/**
 * Starsector 不可变观察值的规范 SHA-256 编码器。
 *
 * <p>工业、商品和市场各使用固定域字符串与前缀编码 field order；文本先写 UTF-8 字节长度再写小写十六进制， 可选数字区分缺失和值，列表先写数量。任何字段顺序或编码变化都会改变
 * source hash，输出固定为 64 位小写十六进制。 输入值由观察 DTO 在构造时排序并防御性复制，因此该编码器不接受未排序集合或可变游戏对象。
 */
final class GameObservationHash {
  private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();

  private GameObservationHash() {}

  static String industry(GameIndustryObservation value) {
    Objects.requireNonNull(value, "value");
    Writer writer = new Writer("SXB_GAME_INDUSTRY_V1");
    writer.text(value.id());
    writer.text(value.sourceModId());
    writer.textList(value.tags());
    writer.bool(value.industry());
    writer.bool(value.structure());
    writer.bool(value.other());
    writer.bool(value.functional());
    writer.bool(value.disrupted());
    writer.bool(value.building());
    writer.bool(value.upgrading());
    writer.optionalNumber(value.incomeMinorUnits());
    writer.optionalNumber(value.upkeepMinorUnits());
    writer.optionalNumber(value.disruptedDaysMilli());
    if (value.permanentDamageMinorUnits().isPresent()
        || value.restartCostMinorUnits().isPresent()) {
      writer.text("structured-disruption-cost-v1");
      writer.optionalNumber(value.permanentDamageMinorUnits());
      writer.optionalNumber(value.restartCostMinorUnits());
    }
    writer.textList(value.supplyCommodityIds());
    writer.textList(value.demandCommodityIds());
    return writer.finish();
  }

  static String commodity(GameCommodityObservation value) {
    Objects.requireNonNull(value, "value");
    Writer writer = new Writer("SXB_GAME_COMMODITY_V1");
    writer.text(value.id());
    writer.text(value.sourceModId());
    writer.textList(value.tags());
    writer.number(value.availableUnits());
    writer.number(value.maxSupplyUnits());
    writer.number(value.maxDemandUnits());
    writer.number(value.stockpileUnits());
    writer.number(value.basePriceRaw());
    writer.number(value.supplyPriceRaw());
    writer.number(value.demandPriceRaw());
    writer.number(value.exportIncome());
    writer.number(value.demandValue());
    writer.number(value.deficitUnits());
    writer.number(value.excessUnits());
    writer.bool(value.illegal());
    writer.bool(value.supplyLegal());
    writer.bool(value.demandLegal());
    writer.optionalNumber(value.exportMarketSharePpm());
    writer.optionalNumber(value.marketValueSharePpm());
    writer.optionalNumber(value.maxExportGlobal());
    writer.optionalNumber(value.maxExportForFaction());
    writer.optionalNumber(value.marketValueRaw());
    writer.optionalNumber(value.marketValueOutsideFactionRaw());
    return writer.finish();
  }

  static String marketCondition(GameMarketConditionObservation value) {
    Objects.requireNonNull(value, "value");
    Writer writer = new Writer("SXB_GAME_MARKET_CONDITION_V1");
    writer.text(value.conditionId());
    writer.text(value.instanceId());
    writer.text(value.sourceModId());
    writer.textList(value.relatedCommodityIds());
    writer.textList(value.tags());
    return writer.finish();
  }

  static String priceUpdate(GamePriceUpdateObservation value) {
    Objects.requireNonNull(value, "value");
    Writer writer = new Writer("SXB_GAME_PRICE_UPDATE_V1");
    writer.text(value.marketId());
    writer.text(value.commodityId());
    writer.text(value.state().name());
    writer.optionalNumber(value.supplyPriceRaw());
    writer.optionalNumber(value.demandPriceRaw());
    writer.optionalNumber(value.demandRaw());
    writer.optionalNumber(value.availableRaw());
    writer.number(value.timestamp());
    return writer.finish();
  }

  static String market(GameMarketObservation value) {
    Objects.requireNonNull(value, "value");
    Writer writer = new Writer("SXB_GAME_MARKET_V2");
    writer.text(value.marketId());
    writer.text(value.factionId());
    writer.number(value.size());
    writer.bool(value.playerOwned());
    writer.optionalNumber(value.stabilityMilli());
    writer.optionalNumber(value.netIncomeMinorUnits());
    writer.optionalNumber(value.grossIncomeMinorUnits());
    writer.optionalNumber(value.exportIncomeMinorUnits());
    writer.optionalNumber(value.industryIncomeMinorUnits());
    writer.optionalNumber(value.industryUpkeepMinorUnits());
    writer.textList(value.tags());
    writer.number(value.conditions().size());
    for (GameMarketConditionObservation condition : value.conditions()) {
      writer.text(condition.sourceHash());
    }
    writer.textList(value.industryIds());
    writer.textList(value.commodityIds());
    writer.number(value.industries().size());
    for (GameIndustryObservation industry : value.industries()) {
      writer.text(industry.sourceHash());
    }
    writer.number(value.commodities().size());
    for (GameCommodityObservation commodity : value.commodities()) {
      writer.text(commodity.sourceHash());
    }
    return writer.finish();
  }

  private static final class Writer {
    private final StringBuilder value;

    private Writer(String domain) {
      value = new StringBuilder(domain);
    }

    private void text(String text) {
      // 先写 UTF-8 字节长度再写十六进制字节，避免不同字段拼接产生歧义。
      byte[] bytes = Objects.requireNonNull(text, "text").getBytes(StandardCharsets.UTF_8);
      value.append('|').append(bytes.length).append(':');
      for (byte element : bytes) {
        int unsigned = element & 0xff;
        value.append(LOWER_HEX[unsigned >>> 4]);
        value.append(LOWER_HEX[unsigned & 0x0f]);
      }
    }

    private void number(long number) {
      value.append('|').append(number);
    }

    private void optionalNumber(OptionalLong number) {
      if (!number.isPresent()) {
        value.append("|n");
        return;
      }
      value.append("|v");
      number(number.getAsLong());
    }

    private void bool(boolean bool) {
      value.append(bool ? "|1" : "|0");
    }

    private void textList(List<String> values) {
      number(values.size());
      for (String element : values) {
        text(element);
      }
    }

    private String finish() {
      try {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return lowerHex(digest.digest(value.toString().getBytes(StandardCharsets.UTF_8)));
      } catch (NoSuchAlgorithmException exception) {
        throw new IllegalStateException("SHA-256 is unavailable", exception);
      }
    }
  }

  private static String lowerHex(byte[] bytes) {
    char[] output = new char[bytes.length * 2];
    int cursor = 0;
    for (byte element : bytes) {
      int unsigned = element & 0xff;
      output[cursor++] = LOWER_HEX[unsigned >>> 4];
      output[cursor++] = LOWER_HEX[unsigned & 0x0f];
    }
    return String.valueOf(output);
  }
}
