/*
 * 职责：把运行时契约输入映射为 ABI156 生成请求并取回 Rust 计算的哈希、排序与比较结果。
 * 边界：只搬运字段和枚举名称，不执行配置校验、摘要、排序或数量公式。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.ContractClosureProtocolV1;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.TimeInForce;
import sxb.protocol.SxbContractClosureComparePriceSampleRequestV1T;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleLaneRequestV1T;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleRequestV1T;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleResponseV1T;
import sxb.protocol.SxbContractClosureMarketRuntimeConfigurationRequestV1T;
import sxb.protocol.SxbContractClosureRequestBodyV1KindV1;
import sxb.protocol.SxbContractClosureRequestBodyV1T;
import sxb.protocol.SxbContractClosureResponseBodyV1KindV1;
import sxb.protocol.SxbContractClosureResponseBodyV1T;
import sxb.protocol.SxbContractClosureScalarResponseV1T;
import sxb.protocol.SxbContractClosureSortIdentifiersRequestV1T;
import sxb.protocol.SxbContractClosureStringListResponseV1T;
import sxb.protocol.SxbContractClosureTerminalTradingSettingsRequestV1T;

/** 运行时 ABI156 的包内生成式映射。 */
final class RuntimeContractProtocolV1 {
  private RuntimeContractProtocolV1() {}

  static String marketRuntimeConfigurationHash(
      String primaryInstrumentId,
      boolean multiInstrumentEnabled,
      long maximumInstrumentCount,
      boolean synchronizedClockRequired,
      boolean dynamicInstrumentRegistrationEnabled) {
    SxbContractClosureMarketRuntimeConfigurationRequestV1T request =
        new SxbContractClosureMarketRuntimeConfigurationRequestV1T();
    request.setPrimaryInstrumentId(
        Objects.requireNonNull(primaryInstrumentId, "primaryInstrumentId"));
    request.setMultiInstrumentEnabled(multiInstrumentEnabled);
    request.setMaximumInstrumentCount(maximumInstrumentCount);
    request.setSynchronizedClockRequired(synchronizedClockRequired);
    request.setDynamicInstrumentRegistrationEnabled(dynamicInstrumentRegistrationEnabled);
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.MarketRuntimeConfiguration,
            action -> action.setMarketRuntimeConfigurationRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.Hash)
        .getHashResponse()
        .getValue();
  }

  static String terminalTradingSettingsHash(
      long walletDepositCredits,
      long walletWithdrawalCredits,
      long primaryOrderQuantity,
      long secondaryOrderQuantity,
      boolean marginLongEnabled,
      boolean shortSellingEnabled,
      int maximumMarginLeverageHalfUnits,
      TimeInForce defaultTimeInForce,
      long stopTriggerDiscountMinorUnits,
      long stopProtectionMinorUnits) {
    SxbContractClosureTerminalTradingSettingsRequestV1T request =
        new SxbContractClosureTerminalTradingSettingsRequestV1T();
    request.setWalletDepositCredits(walletDepositCredits);
    request.setWalletWithdrawalCredits(walletWithdrawalCredits);
    request.setPrimaryOrderQuantity(primaryOrderQuantity);
    request.setSecondaryOrderQuantity(secondaryOrderQuantity);
    request.setMarginLongEnabled(marginLongEnabled);
    request.setShortSellingEnabled(shortSellingEnabled);
    request.setMaximumMarginLeverageHalfUnits(maximumMarginLeverageHalfUnits);
    request.setDefaultTimeInForce(
        Objects.requireNonNull(defaultTimeInForce, "defaultTimeInForce").name());
    request.setStopTriggerDiscountMinorUnits(stopTriggerDiscountMinorUnits);
    request.setStopProtectionMinorUnits(stopProtectionMinorUnits);
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.TerminalTradingSettings,
            action -> action.setTerminalTradingSettingsRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.Hash)
        .getHashResponse()
        .getValue();
  }

  static SxbContractClosureMarketDayOpenBundleResponseV1T marketDayOpenBundle(
      long dayId, Map<String, FillStagedCommitMarketStateV1> markets) {
    Objects.requireNonNull(markets, "markets");
    SxbContractClosureMarketDayOpenBundleLaneRequestV1T[] lanes =
        new SxbContractClosureMarketDayOpenBundleLaneRequestV1T[markets.size()];
    int index = 0;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      FillStagedCommitMarketStateV1 market =
          Objects.requireNonNull(entry.getValue(), "openingMarket");
      SxbContractClosureMarketDayOpenBundleLaneRequestV1T lane =
          lanes[index++] = new SxbContractClosureMarketDayOpenBundleLaneRequestV1T();
      lane.setInstrumentId(entry.getKey());
      lane.setGenerationId(market.snapshot().generationId());
      lane.setSnapshotInstrumentId(market.snapshot().instrumentId());
      lane.setSnapshotDayId(market.snapshot().dayId());
      lane.setSnapshotTick(market.snapshot().tick());
      lane.setSnapshotDailyPlayerConsumedUnits(market.snapshot().dailyPlayerConsumed().units());
      lane.setDayStateInstrumentId(market.dayState().instrumentId());
      lane.setDayStateDayId(market.dayState().dayId());
      lane.setDayStateTickCursor(market.dayState().tickCursor());
      lane.setDayStateDailyPlayerConsumedUnits(market.dayState().dailyPlayerConsumed().units());
      List<Quantity> consumed = market.dayState().tickConsumed();
      long[] consumedUnits = new long[consumed.size()];
      for (int consumedIndex = 0; consumedIndex < consumed.size(); consumedIndex++) {
        consumedUnits[consumedIndex] = consumed.get(consumedIndex).units();
      }
      lane.setDayStateTickConsumedUnits(consumedUnits);
      lane.setSnapshotHash(market.snapshot().snapshotHash());
      lane.setDayStateHash(market.dayState().liquidityDayStateHash());
      lane.setImpactStateHash(market.impactState().impactStateHash());
      lane.setInstrumentStatus(market.instrumentStatus().name());
      lane.setAvailability(market.availability().name());
      lane.setExecutablePriceRaw(market.executablePrice().raw());
    }
    SxbContractClosureMarketDayOpenBundleRequestV1T request =
        new SxbContractClosureMarketDayOpenBundleRequestV1T();
    request.setDayId(dayId);
    request.setLanes(lanes);
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.MarketDayOpenBundle,
            action -> action.setMarketDayOpenBundleRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.MarketDayOpenBundle)
        .getMarketDayOpenBundleResponse();
  }

  static int comparePriceSample(long leftDayId, long leftTick, long rightDayId, long rightTick) {
    SxbContractClosureComparePriceSampleRequestV1T request =
        new SxbContractClosureComparePriceSampleRequestV1T();
    request.setLeftDayId(leftDayId);
    request.setLeftTick(leftTick);
    request.setRightDayId(rightDayId);
    request.setRightTick(rightTick);
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.ComparePriceSample,
            action -> action.setComparePriceSampleRequest(request));
    SxbContractClosureScalarResponseV1T response =
        requireKind(body, SxbContractClosureResponseBodyV1KindV1.Scalar).getScalarResponse();
    return Math.toIntExact(response.getValue());
  }

  static List<String> sortedIdentifiers(Collection<String> identifiers) {
    Objects.requireNonNull(identifiers, "identifiers");
    SxbContractClosureSortIdentifiersRequestV1T request =
        new SxbContractClosureSortIdentifiersRequestV1T();
    request.setIdentifiers(identifiers.toArray(new String[identifiers.size()]));
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.SortIdentifiers,
            action -> action.setSortIdentifiersRequest(request));
    SxbContractClosureStringListResponseV1T response =
        requireKind(body, SxbContractClosureResponseBodyV1KindV1.StringList)
            .getStringListResponse();
    String[] values = Objects.requireNonNull(response.getValues(), "values");
    List<String> result = new ArrayList<String>(values.length);
    for (String value : values) {
      result.add(value);
    }
    return result;
  }

  private static SxbContractClosureResponseBodyV1T invoke(
      int kind, Consumer<SxbContractClosureRequestBodyV1T> setter) {
    SxbContractClosureRequestBodyV1T action = new SxbContractClosureRequestBodyV1T();
    action.setKind(kind);
    setter.accept(action);
    return ContractClosureProtocolV1.invoke(action);
  }

  private static SxbContractClosureResponseBodyV1T requireKind(
      SxbContractClosureResponseBodyV1T body, int expectedKind) {
    if (body.getKind() != expectedKind) {
      throw new IllegalStateException(
          "contract closure returned unexpected body kind " + body.getKind());
    }
    return body;
  }
}
