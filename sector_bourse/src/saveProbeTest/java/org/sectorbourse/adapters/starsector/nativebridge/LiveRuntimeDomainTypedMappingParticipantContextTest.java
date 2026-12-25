/*
 * 测试职责：验证宿主市场 lane 从生成式 typed 上下文重建参与者 DTO，不再读取二进制快照。
 * 边界：只使用内存夹具，不加载原生库、不启动游戏、不访问存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.flatbuffers.FlatBufferBuilder;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.testfixtures.ParticipantTestContextFactoryV1;
import org.sectorbourse.testfixtures.ParticipantTestContextWireFactoryV1;
import sxb.protocol.SxbHostSnapshotHostImpactStateViewV1T;
import sxb.protocol.SxbHostSnapshotHostLiquidityDayStateViewV1T;
import sxb.protocol.SxbHostSnapshotHostLiquiditySnapshotViewV1T;
import sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1;
import sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T;

class LiveRuntimeDomainTypedMappingParticipantContextTest {
  @Test
  void reconstructsParticipantContextFromTypedHostLane() {
    ParticipantMarketContextV1 context =
        ParticipantTestContextFactoryV1.context(
            "equity:a", 10L, Collections.<PublicMarketSignalV1>emptyList());
    SxbHostSnapshotHostMarketLaneViewV1T typedLane = lane(context);

    LiveRuntimeDomainAdapterV1.HostMarketLaneV1 mapped =
        LiveRuntimeDomainTypedMappingV1.typedHostMarketLane(typedLane);

    assertEquals("equity:a", mapped.instrumentId());
    assertTrue(mapped.state().participantContext().isPresent());
    assertEquals(context, mapped.state().participantContext().get());
    assertEquals(
        context.canonicalPayload(), mapped.state().participantContext().get().canonicalPayload());
  }

  @Test
  void acceptsLaneWithoutParticipantContextAndRejectsMalformedTypedContext() {
    ParticipantMarketContextV1 context =
        ParticipantTestContextFactoryV1.context(
            "equity:a", 10L, Collections.<PublicMarketSignalV1>emptyList());
    SxbHostSnapshotHostMarketLaneViewV1T withoutContext = lane(context);
    withoutContext.setParticipantContext(null);
    assertFalse(
        LiveRuntimeDomainTypedMappingV1.typedHostMarketLane(withoutContext)
            .state()
            .participantContext()
            .isPresent());

    SxbHostSnapshotHostMarketLaneViewV1T tampered = lane(context);
    tampered.getParticipantContext().setContextHash(repeat('0'));
    assertThrows(
        LiveRuntimeClientException.class,
        () -> LiveRuntimeDomainTypedMappingV1.typedHostMarketLane(tampered));
  }

  @Test
  void typedHostLaneRoundTripsThroughFlatBuffers() {
    ParticipantMarketContextV1 context =
        ParticipantTestContextFactoryV1.context(
            "equity:a", 10L, Collections.<PublicMarketSignalV1>emptyList());
    FlatBufferBuilder builder = new FlatBufferBuilder(1024);
    int offset = SxbHostSnapshotHostMarketLaneViewV1.pack(builder, lane(context));
    builder.finish(offset);
    SxbHostSnapshotHostMarketLaneViewV1T unpacked =
        SxbHostSnapshotHostMarketLaneViewV1.getRootAsSxbHostSnapshotHostMarketLaneViewV1(
                ByteBuffer.wrap(builder.sizedByteArray()))
            .unpack();

    LiveRuntimeDomainAdapterV1.HostMarketLaneV1 mapped =
        LiveRuntimeDomainTypedMappingV1.typedHostMarketLane(unpacked);

    assertEquals(context, mapped.state().participantContext().get());
  }

  private static SxbHostSnapshotHostMarketLaneViewV1T lane(ParticipantMarketContextV1 context) {
    ParticipantOpenInput open = context.openInput();
    ImpactState impact =
        ImpactState.fromAuthoritativeFields(
            1,
            1,
            open.instrumentId(),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(100L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            "market-math-v1",
            1L,
            repeat('1'));
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.fromAuthoritativeFields(
            1,
            1,
            open.instrumentId(),
            0L,
            open.dayId(),
            open.generationId(),
            Price.ofRaw(10_000L),
            Price.ofRaw(9_900L),
            Price.ofRaw(10_100L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(10L),
            Quantity.ofUnits(20L),
            Quantity.ofUnits(0L),
            impact.permanentImpact(),
            RateBps.ofMinorUnits(20L),
            impact.permanentImpactCapBps(),
            impact.inventoryPressureBps(),
            impact.inventoryPressureCapBps(),
            impact.stateVersion(),
            impact.impactStateHash(),
            1L,
            repeat('c'),
            repeat('b'),
            open.inputId(),
            open.inputHash(),
            "liquidity-input-1",
            repeat('a'),
            1L,
            repeat('2'));
    LiquidityDayState day =
        LiquidityDayState.fromAuthoritativeFields(
            1,
            1,
            open.instrumentId(),
            open.dayId(),
            open.generationId(),
            1L,
            repeat('c'),
            open.inputId(),
            open.inputHash(),
            Quantity.ofUnits(100L),
            2,
            1L,
            repeat('d'),
            Arrays.asList(Quantity.ofUnits(10L), Quantity.ofUnits(20L)),
            Arrays.asList(Quantity.ofUnits(10L), Quantity.ofUnits(10L)),
            repeat('e'),
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(20L),
            Quantity.ofUnits(0L),
            Arrays.asList(Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
            0L,
            0L,
            1L,
            repeat('3'));
    SxbHostSnapshotHostMarketLaneViewV1T lane = new SxbHostSnapshotHostMarketLaneViewV1T();
    lane.setInstrumentId(open.instrumentId());
    lane.setInstrumentStatus("ACTIVE");
    lane.setAvailability("TRADABLE");
    lane.setExecutablePriceRaw(10_000L);
    lane.setSnapshot(snapshotView(snapshot));
    lane.setDayState(dayStateView(day));
    lane.setImpactState(impactView(impact));
    lane.setParticipantContext(ParticipantTestContextWireFactoryV1.toTyped(context));
    return lane;
  }

  private static SxbHostSnapshotHostLiquiditySnapshotViewV1T snapshotView(LiquiditySnapshot value) {
    SxbHostSnapshotHostLiquiditySnapshotViewV1T view =
        new SxbHostSnapshotHostLiquiditySnapshotViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setInstrumentId(value.instrumentId());
    view.setTick(value.tick());
    view.setDayId(value.dayId());
    view.setGenerationId(value.generationId());
    view.setCleanMarkRaw(value.cleanMark().raw());
    view.setBidRaw(value.bid().raw());
    view.setAskRaw(value.ask().raw());
    view.setSpreadBps(value.spreadBps().minorUnits());
    view.setEffectiveSpreadBps(value.effectiveSpreadBps().minorUnits());
    view.setLotSizeUnits(value.lotSizeUnits().units());
    view.setBaseVolumeAtOpenUnits(value.baseVolumeAtOpen().units());
    view.setTickBudgetUnits(value.tickBudget().units());
    view.setDailyPlayerBudgetUnits(value.dailyPlayerBudget().units());
    view.setDailyPlayerConsumedUnits(value.dailyPlayerConsumed().units());
    view.setPermanentImpact(value.permanentImpact().minorUnits());
    view.setTemporaryImpactCapBps(value.temporaryImpactCapBps().minorUnits());
    view.setPermanentImpactCapBps(value.permanentImpactCapBps().minorUnits());
    view.setInventoryPressureBps(value.inventoryPressureBps().minorUnits());
    view.setInventoryPressureCapBps(value.inventoryPressureCapBps().minorUnits());
    view.setImpactStateVersion(value.impactStateVersion());
    view.setImpactStateHash(value.impactStateHash());
    view.setLiquidityPolicyVersion(value.liquidityPolicyVersion());
    view.setLiquidityPolicyHash(value.liquidityPolicyHash());
    view.setMarketBaseSnapshotHash(value.marketBaseSnapshotHash());
    view.setParticipantOpenInputId(value.participantOpenInputId());
    view.setParticipantOpenInputHash(value.participantOpenInputHash());
    view.setParticipantLiquidityInputId(value.participantLiquidityInputId());
    view.setParticipantLiquidityInputHash(value.participantLiquidityInputHash());
    view.setStateVersion(value.stateVersion());
    view.setSnapshotHash(value.snapshotHash());
    return view;
  }

  private static SxbHostSnapshotHostLiquidityDayStateViewV1T dayStateView(LiquidityDayState value) {
    SxbHostSnapshotHostLiquidityDayStateViewV1T view =
        new SxbHostSnapshotHostLiquidityDayStateViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setInstrumentId(value.instrumentId());
    view.setDayId(value.dayId());
    view.setGenerationId(value.generationId());
    view.setLiquidityPolicyVersion(value.liquidityPolicyVersion());
    view.setLiquidityPolicyHash(value.liquidityPolicyHash());
    view.setParticipantOpenInputId(value.participantOpenInputId());
    view.setParticipantOpenInputHash(value.participantOpenInputHash());
    view.setBaseVolumeAtOpenUnits(value.baseVolumeAtOpen().units());
    view.setTicksPerDay(value.ticksPerDay());
    view.setTickAllocationPolicyVersion(value.tickAllocationPolicyVersion());
    view.setTickAllocationPolicyHash(value.tickAllocationPolicyHash());
    view.setTickCumulativeBudgetUnits(units(value.tickCumulativeBudget()));
    view.setTickBudgetUnits(units(value.tickBudget()));
    view.setTickAllocationCurveHash(value.tickAllocationCurveHash());
    view.setEffectivePlayerParticipationPpm(value.effectivePlayerParticipationPpm().ppm());
    view.setDailyPlayerBudgetUnits(value.dailyPlayerBudget().units());
    view.setDailyPlayerConsumedUnits(value.dailyPlayerConsumed().units());
    view.setTickConsumedUnits(units(value.tickConsumed()));
    view.setTickCursor(value.tickCursor());
    view.setLastCommittedFillSeq(value.lastCommittedFillSeq());
    view.setStateVersion(value.stateVersion());
    view.setLiquidityDayStateHash(value.liquidityDayStateHash());
    return view;
  }

  private static SxbHostSnapshotHostImpactStateViewV1T impactView(ImpactState value) {
    SxbHostSnapshotHostImpactStateViewV1T view = new SxbHostSnapshotHostImpactStateViewV1T();
    view.setSchemaVersion(value.schemaVersion());
    view.setCanonicalEncodingVersion(value.canonicalEncodingVersion());
    view.setInstrumentId(value.instrumentId());
    view.setPermanentImpact(value.permanentImpact().minorUnits());
    view.setPermanentImpactCapBps(value.permanentImpactCapBps().minorUnits());
    view.setInventoryPressureBps(value.inventoryPressureBps().minorUnits());
    view.setInventoryPressureCapBps(value.inventoryPressureCapBps().minorUnits());
    view.setLastPressureInputHash(value.lastPressureInputHash().orElse(null));
    view.setLastPressureFillId(value.lastPressureFillId().orElse(null));
    view.setLastDecayTick(value.lastDecayTick());
    view.setLastFillSeq(value.lastFillSeq());
    view.setMathAlgorithmVersion(value.mathAlgorithmVersion());
    view.setStateVersion(value.stateVersion());
    view.setImpactStateHash(value.impactStateHash());
    return view;
  }

  private static long[] units(List<Quantity> values) {
    long[] output = new long[values.size()];
    for (int index = 0; index < output.length; index++) {
      output[index] = values.get(index).units();
    }
    return output;
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
