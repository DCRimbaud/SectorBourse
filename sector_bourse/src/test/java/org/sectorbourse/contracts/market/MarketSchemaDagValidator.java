// 测试专用的组合级校验器：重算七个对象的规范哈希，并逐项核对 DAG 内标识符、哈希引用与投影字段的一致性。
// 边界：仅做组合检查，不重复对象本地校验；前向引用无上游对象时必须为创世哈希，有上游时必须精确匹配。
// 失败语义：任何不一致立即抛出 IllegalArgumentException，消息以字段标签开头，便于测试断言定位违规点。

package org.sectorbourse.contracts.market;

import java.util.Objects;
import java.util.Optional;

/** 仅用于测试的组合检查，针对七对象的 Stage 2A 市场 DAG。 */
final class MarketSchemaDagValidator {
  private MarketSchemaDagValidator() {}

  static void validate(MarketSchemaFixtures.Dag dag) {
    validate(dag, Optional.<MarketBaseSnapshot>empty(), Optional.<LiquiditySnapshot>empty());
  }

  static void validate(
      MarketSchemaFixtures.Dag dag,
      MarketBaseSnapshot expectedPreviousBase,
      LiquiditySnapshot expectedPreviousFinal) {
    validate(dag, Optional.of(expectedPreviousBase), Optional.of(expectedPreviousFinal));
  }

  private static void validate(
      MarketSchemaFixtures.Dag dag,
      Optional<MarketBaseSnapshot> expectedPreviousBase,
      Optional<LiquiditySnapshot> expectedPreviousFinal) {
    Objects.requireNonNull(dag, "dag");

    requireRecomputedHash(
        "InstrumentSpec.instrumentSpecHash",
        dag.spec.instrumentSpecHash(),
        CanonicalMarketHash.instrumentSpec(dag.spec));
    requireRecomputedHash(
        "MarketBaseSnapshot.marketBaseSnapshotHash",
        dag.base.marketBaseSnapshotHash(),
        CanonicalMarketHash.marketBaseSnapshot(dag.base));
    requireRecomputedHash(
        "ParticipantOpenInput.inputHash",
        dag.open.inputHash(),
        CanonicalMarketHash.participantOpenInput(dag.open));
    requireRecomputedHash(
        "ParticipantLiquidityInput.inputHash",
        dag.participant.inputHash(),
        CanonicalMarketHash.participantLiquidityInput(dag.participant));
    requireRecomputedHash(
        "ImpactState.impactStateHash",
        dag.impact.impactStateHash(),
        CanonicalMarketHash.impactState(dag.impact));
    requireRecomputedHash(
        "LiquiditySnapshot.snapshotHash",
        dag.snapshot.snapshotHash(),
        CanonicalMarketHash.liquiditySnapshot(dag.snapshot));
    requireRecomputedHash(
        "LiquidityDayState.liquidityDayStateHash",
        dag.day.liquidityDayStateHash(),
        CanonicalMarketHash.liquidityDayState(dag.day));

    requireEqual("chain.instrumentId", dag.spec.instrumentId(), dag.base.instrumentId());
    requireEqual("chain.instrumentId", dag.spec.instrumentId(), dag.open.instrumentId());
    requireEqual("chain.instrumentId", dag.spec.instrumentId(), dag.participant.instrumentId());
    requireEqual("chain.instrumentId", dag.spec.instrumentId(), dag.impact.instrumentId());
    requireEqual("chain.instrumentId", dag.spec.instrumentId(), dag.snapshot.instrumentId());
    requireEqual("chain.instrumentId", dag.spec.instrumentId(), dag.day.instrumentId());

    requireEqual("chain.generationId", dag.base.generationId(), dag.open.generationId());
    requireEqual("chain.generationId", dag.base.generationId(), dag.participant.generationId());
    requireEqual("chain.generationId", dag.base.generationId(), dag.snapshot.generationId());
    requireEqual("chain.generationId", dag.base.generationId(), dag.day.generationId());

    requireEqual("chain.dayId", dag.base.dayId(), dag.open.dayId());
    requireEqual("chain.dayId", dag.base.dayId(), dag.participant.dayId());
    requireEqual("chain.dayId", dag.base.dayId(), dag.snapshot.dayId());
    requireEqual("chain.dayId", dag.base.dayId(), dag.day.dayId());
    requireEqual("chain.tick", dag.base.tick(), dag.participant.tick());
    requireEqual("chain.tick", dag.base.tick(), dag.snapshot.tick());

    requireEqual(
        "base.instrumentSpecHash", dag.spec.instrumentSpecHash(), dag.base.instrumentSpecHash());
    requireEqual(
        "open.instrumentSpecHash", dag.spec.instrumentSpecHash(), dag.open.instrumentSpecHash());
    requireEqual(
        "open.marketOpenBaseSnapshotHash",
        dag.base.marketBaseSnapshotHash(),
        dag.open.marketOpenBaseSnapshotHash());
    requireEqual("participant.openInputId", dag.open.inputId(), dag.participant.openInputId());
    requireEqual(
        "participant.openInputHash", dag.open.inputHash(), dag.participant.openInputHash());
    requireEqual(
        "participant.marketBaseSnapshotHash",
        dag.base.marketBaseSnapshotHash(),
        dag.participant.marketBaseSnapshotHash());
    requireEqual("participant.configHash", dag.open.configHash(), dag.participant.configHash());
    requireEqual(
        "participant.participantPolicyVersion",
        dag.open.participantPolicyVersion(),
        dag.participant.participantPolicyVersion());
    requireEqual(
        "participant.instrumentStateVersion",
        dag.open.instrumentStateVersion(),
        dag.participant.instrumentStateVersion());
    requireEqual(
        "participant.participantStateHash",
        dag.open.participantStateHash(),
        dag.participant.participantStateHash());

    requireEqual(
        "snapshot.marketBaseSnapshotHash",
        dag.base.marketBaseSnapshotHash(),
        dag.snapshot.marketBaseSnapshotHash());
    requireEqual(
        "snapshot.participantOpenInputId",
        dag.open.inputId(),
        dag.snapshot.participantOpenInputId());
    requireEqual(
        "snapshot.participantOpenInputHash",
        dag.open.inputHash(),
        dag.snapshot.participantOpenInputHash());
    requireEqual(
        "snapshot.participantLiquidityInputId",
        dag.participant.inputId(),
        dag.snapshot.participantLiquidityInputId());
    requireEqual(
        "snapshot.participantLiquidityInputHash",
        dag.participant.inputHash(),
        dag.snapshot.participantLiquidityInputHash());
    requireEqual(
        "snapshot.impactStateHash", dag.impact.impactStateHash(), dag.snapshot.impactStateHash());
    requireEqual(
        "snapshot.impactStateVersion",
        dag.impact.stateVersion(),
        dag.snapshot.impactStateVersion());
    requireEqual(
        "snapshot.permanentImpact", dag.impact.permanentImpact(), dag.snapshot.permanentImpact());
    requireEqual(
        "snapshot.permanentImpactCapBps",
        dag.impact.permanentImpactCapBps(),
        dag.snapshot.permanentImpactCapBps());
    requireEqual(
        "snapshot.inventoryPressureBps",
        dag.impact.inventoryPressureBps(),
        dag.snapshot.inventoryPressureBps());
    requireEqual(
        "snapshot.inventoryPressureCapBps",
        dag.impact.inventoryPressureCapBps(),
        dag.snapshot.inventoryPressureCapBps());
    requireEqual("snapshot.lotSizeUnits", dag.spec.lotSizeUnits(), dag.snapshot.lotSizeUnits());
    requireEqual("snapshot.cleanMark", dag.base.cleanMark(), dag.snapshot.cleanMark());

    requireEqual(
        "day.participantOpenInputId", dag.open.inputId(), dag.day.participantOpenInputId());
    requireEqual(
        "day.participantOpenInputHash", dag.open.inputHash(), dag.day.participantOpenInputHash());
    requireEqual(
        "day.liquidityPolicyVersion",
        dag.snapshot.liquidityPolicyVersion(),
        dag.day.liquidityPolicyVersion());
    requireEqual(
        "day.liquidityPolicyHash",
        dag.snapshot.liquidityPolicyHash(),
        dag.day.liquidityPolicyHash());
    requireEqual(
        "day.baseVolumeAtOpen", dag.snapshot.baseVolumeAtOpen(), dag.day.baseVolumeAtOpen());

    requirePreviousReference(
        "base.previousMarketBaseSnapshotHash",
        dag.base.previousMarketBaseSnapshotHash(),
        expectedPreviousBase.map(MarketBaseSnapshot::marketBaseSnapshotHash));
    requirePreviousReference(
        "participant.previousLiquiditySnapshotHash",
        dag.participant.previousLiquiditySnapshotHash(),
        expectedPreviousFinal.map(LiquiditySnapshot::snapshotHash));
  }

  private static void requireRecomputedHash(String label, String actual, String expected) {
    if (!expected.equals(actual)) {
      throw new IllegalArgumentException(label + " does not match its canonical recomputation");
    }
  }

  private static void requirePreviousReference(
      String label, String actual, Optional<String> expected) {
    if (expected.isPresent()) {
      requireEqual(label, expected.get(), actual);
      return;
    }
    if (!MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH.equals(actual)) {
      throw new IllegalArgumentException(label + " has no matching previous committed object");
    }
  }

  private static void requireEqual(String label, Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new IllegalArgumentException(label + " does not match its source object");
    }
  }
}
