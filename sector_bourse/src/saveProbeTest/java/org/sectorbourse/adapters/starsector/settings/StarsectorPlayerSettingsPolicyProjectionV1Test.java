/*
 * 测试职责：验证 ABI129 玩家设置 typed 请求、结果 union 和失败关闭。
 * 边界：使用假 typed 调用，不加载 DLL、不读取 LunaLib 或访问存档。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbMarketRuntimePolicyResultV1T;
import sxb.protocol.SxbMarketSettingsInputV1T;
import sxb.protocol.SxbMergedPlayerSettingsInputV1T;
import sxb.protocol.SxbOp129ResolvePlayerSettingsPolicyRequestV1T;
import sxb.protocol.SxbOp129ResolvePlayerSettingsPolicyResultV1T;
import sxb.protocol.SxbOp157NormalizeMergedSettingsJsonResultV1T;
import sxb.protocol.SxbOrderCapacityPolicyResultV1T;
import sxb.protocol.SxbOrderPolicyResultV1T;
import sxb.protocol.SxbOrderReservationPolicyResultV1T;
import sxb.protocol.SxbPlayerSettingsEnvelopeResultV1T;
import sxb.protocol.SxbPlayerSettingsOperationV1;
import sxb.protocol.SxbPlayerSettingsResultUnion;
import sxb.protocol.SxbPlayerSettingsResultUnionUnion;
import sxb.protocol.SxbStockOnlyPolicyResultV1T;

class StarsectorPlayerSettingsPolicyProjectionV1Test {
  @Test
  void resolvesTypedMarketRuntimePolicyAndWarnings() {
    AtomicReference<SxbOp129ResolvePlayerSettingsPolicyRequestV1T> captured =
        new AtomicReference<SxbOp129ResolvePlayerSettingsPolicyRequestV1T>();
    StarsectorPlayerSettingsPolicyProjectionV1 projection =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> {
              captured.set(request);
              return response(
                  SxbPlayerSettingsResultUnion.SxbMarketRuntimePolicyResultV1,
                  marketRuntime(),
                  new String[] {"SETTING_WARNING"});
            },
            normalizerWithMarket(12L, 4L, 50L));

    StarsectorPlayerSettingsPolicyProjectionV1.MarketRuntimePolicyV1 result =
        projection.resolveMarketRuntime(
            "{\"market\":{\"multiInstrumentEnabled\":false,"
                + "\"maximumInstrumentCount\":12,\"ticksPerDay\":4,"
                + "\"boardLotSize\":50}}");

    assertEquals(129, LiveOperation.RESOLVE_PLAYER_SETTINGS_POLICY);
    assertEquals(SxbPlayerSettingsOperationV1.MarketRuntime, captured.get().getOperation());
    assertTrue(captured.get().getSettings().getMarket().getHasMultiInstrumentEnabled());
    assertFalse(captured.get().getSettings().getMarket().getMultiInstrumentEnabled());
    assertEquals(12L, captured.get().getSettings().getMarket().getMaximumInstrumentCount());
    assertEquals(4L, captured.get().getSettings().getMarket().getTicksPerDay());
    assertEquals(50L, captured.get().getSettings().getMarket().getBoardLotSize());

    assertFalse(result.multiInstrumentEnabled());
    assertEquals(12L, result.maximumInstrumentCount());
    assertTrue(result.synchronizedClockRequired());
    assertTrue(result.dynamicInstrumentRegistrationEnabled());
    assertEquals(4, result.ticksPerDay());
    assertEquals(8, result.maximumCatchUpTicksPerFrame());
    assertEquals(50L, result.boardLotSize());
    assertEquals(Arrays.asList("SETTING_WARNING"), result.warnings());
  }

  @Test
  void acceptsUnlimitedAndLargeMarketAndGameplayOrderCounts() {
    for (long maximum : new long[] {0L, 257L, 0xffff_ffffL}) {
      SxbMarketRuntimePolicyResultV1T market = marketRuntime();
      market.setMaximumInstrumentCount(maximum);
      StarsectorPlayerSettingsPolicyProjectionV1 projection =
          new StarsectorPlayerSettingsPolicyProjectionV1(
              request ->
                  response(
                      SxbPlayerSettingsResultUnion.SxbMarketRuntimePolicyResultV1,
                      market,
                      new String[0]),
              emptyNormalizer());
      assertEquals(
          maximum, projection.resolveMarketRuntime("{\"market\":{}}").maximumInstrumentCount());
    }

    for (long maximum : new long[] {20L, 257L, 0xffff_ffffL}) {
      SxbOrderPolicyResultV1T order = orderPolicy(maximum);
      StarsectorPlayerSettingsPolicyProjectionV1 projection =
          new StarsectorPlayerSettingsPolicyProjectionV1(
              request ->
                  response(
                      SxbPlayerSettingsResultUnion.SxbOrderPolicyResultV1, order, new String[0]),
              emptyNormalizer());
      assertEquals(
          maximum,
          projection
              .resolveOrder("{\"orders\":{}}")
              .capacityPolicy()
              .maximumActiveOrdersPerAccount());
    }
  }

  @Test
  void resolvesTypedBooleanStockScopeAndRejectsWrongUnion() {
    StarsectorPlayerSettingsPolicyProjectionV1 stockOnly =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> {
              assertEquals(
                  SxbPlayerSettingsOperationV1.StockOnlyProductScope, request.getOperation());
              SxbStockOnlyPolicyResultV1T value = new SxbStockOnlyPolicyResultV1T();
              value.setStockOnlyMode(true);
              return response(
                  SxbPlayerSettingsResultUnion.SxbStockOnlyPolicyResultV1, value, new String[0]);
            },
            emptyNormalizer());
    assertTrue(stockOnly.resolveStockOnlyProductScope("{\"products\":{}}"));

    StarsectorPlayerSettingsPolicyProjectionV1 wrongUnion =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request ->
                response(
                    SxbPlayerSettingsResultUnion.SxbStockOnlyPolicyResultV1,
                    new SxbStockOnlyPolicyResultV1T(),
                    new String[0]),
            emptyNormalizer());
    assertThrows(
        IllegalStateException.class, () -> wrongUnion.resolveMarketRuntime("{\"market\":{}}"));
  }

  @Test
  void missingEnvelopeOrInvalidResultFailsClosed() {
    StarsectorPlayerSettingsPolicyProjectionV1 missing =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.RESOLVE_PLAYER_SETTINGS_POLICY,
                    LiveStatus.RESOLVED,
                    null,
                    new SxbOp129ResolvePlayerSettingsPolicyResultV1T()),
            emptyNormalizer());
    assertThrows(
        IllegalStateException.class, () -> missing.resolveMarketRuntime("{\"market\":{}}"));

    SxbMarketRuntimePolicyResultV1T invalid = marketRuntime();
    invalid.setTicksPerDay(0L);
    StarsectorPlayerSettingsPolicyProjectionV1 invalidRange =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request ->
                response(
                    SxbPlayerSettingsResultUnion.SxbMarketRuntimePolicyResultV1,
                    invalid,
                    new String[0]),
            normalizerWithMarket(12L, 4L, 50L));
    assertThrows(
        IllegalStateException.class, () -> invalidRange.resolveMarketRuntime("{\"market\":{}}"));
  }

  private static ResponseEnvelopeV1T response(
      byte unionType, Object unionValue, String[] warnings) {
    SxbPlayerSettingsResultUnionUnion union = new SxbPlayerSettingsResultUnionUnion();
    union.setType(unionType);
    union.setValue(unionValue);
    SxbPlayerSettingsEnvelopeResultV1T envelope = new SxbPlayerSettingsEnvelopeResultV1T();
    envelope.setResult(union);
    envelope.setWarnings(warnings);
    SxbOp129ResolvePlayerSettingsPolicyResultV1T result =
        new SxbOp129ResolvePlayerSettingsPolicyResultV1T();
    result.setEnvelope(envelope);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.RESOLVE_PLAYER_SETTINGS_POLICY, LiveStatus.RESOLVED, null, result);
  }

  private static SxbMarketRuntimePolicyResultV1T marketRuntime() {
    SxbMarketRuntimePolicyResultV1T value = new SxbMarketRuntimePolicyResultV1T();
    value.setMultiInstrumentEnabled(false);
    value.setMaximumInstrumentCount(12L);
    value.setSynchronizedClockRequired(true);
    value.setDynamicInstrumentRegistrationEnabled(true);
    value.setTicksPerDay(4L);
    value.setMaximumCatchUpTicksPerFrame(8L);
    value.setBoardLotSize(50L);
    return value;
  }

  private static SxbOrderPolicyResultV1T orderPolicy(long maximum) {
    SxbOrderReservationPolicyResultV1T reservation = new SxbOrderReservationPolicyResultV1T();
    reservation.setPolicyId("starsector-reservation-v1");
    reservation.setPriceBufferBpsMinorUnits(100_000L);
    reservation.setImpactBufferBpsMinorUnits(4_000_000L);
    reservation.setFeeRateBpsMinorUnits(100_000L);
    reservation.setMinimumFeeMinorUnits(10_000L);
    reservation.setPolicyHash("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
    SxbOrderCapacityPolicyResultV1T capacity = new SxbOrderCapacityPolicyResultV1T();
    capacity.setPolicyId("starsector-order-capacity-v1");
    capacity.setMaximumActiveOrdersPerAccount(maximum);
    SxbOrderPolicyResultV1T result = new SxbOrderPolicyResultV1T();
    result.setReservationPolicy(reservation);
    result.setCapacityPolicy(capacity);
    return result;
  }

  private static LuaSettingsBridgeNormalizer normalizerWithMarket(
      long maximumInstrumentCount, long ticksPerDay, long boardLotSize) {
    SxbMarketSettingsInputV1T market = new SxbMarketSettingsInputV1T();
    market.setHasMultiInstrumentEnabled(true);
    market.setMultiInstrumentEnabled(false);
    market.setHasMaximumInstrumentCount(true);
    market.setMaximumInstrumentCount(maximumInstrumentCount);
    market.setHasTicksPerDay(true);
    market.setTicksPerDay(ticksPerDay);
    market.setHasBoardLotSize(true);
    market.setBoardLotSize(boardLotSize);
    SxbMergedPlayerSettingsInputV1T settings = new SxbMergedPlayerSettingsInputV1T();
    settings.setMarket(market);
    return mergedSettings -> normalized(settings);
  }

  private static LuaSettingsBridgeNormalizer emptyNormalizer() {
    return mergedSettings -> normalized(new SxbMergedPlayerSettingsInputV1T());
  }

  private static SxbOp157NormalizeMergedSettingsJsonResultV1T normalized(
      SxbMergedPlayerSettingsInputV1T settings) {
    SxbOp157NormalizeMergedSettingsJsonResultV1T result =
        new SxbOp157NormalizeMergedSettingsJsonResultV1T();
    result.setSchemaVersion(1L);
    result.setStatus("NORMALIZED");
    result.setSettings(settings);
    result.setCampaignStartValid(true);
    return result;
  }

  private interface LuaSettingsBridgeNormalizer
      extends org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge
          .MergedSettingsNormalizerV1 {}
}
