/*
 * 职责：共享有效的第一天封闭根和第二天开放协调器测试请求。 该赛事以一个零玩家勾选并结束，扩展了现有的开放日黄金向量， 然后通过生产候选工厂导出下一个开盘。
 * 边界：Fixture 不进入生产 JAR，提供确定性输入且不得泄漏共享可变状态。
 */
package org.sectorbourse.modules.market.offlinecycle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommitHeaderV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDaySummaryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDerivedHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;
import org.sectorbourse.contracts.market.offlinecycle.probe.OfflineMarketOpenGraphFixture;

/**
 * 共享有效的第一天封闭根和第二天开放协调器测试请求。
 *
 * <p>该赛事以一个零玩家勾选并结束，扩展了现有的开放日黄金向量， 然后通过生产候选工厂导出下一个开盘。
 */
final class OfflineMarketClosedDayFixture {
  private static final int SCHEMA = MarketSchemaVersions.SCHEMA_VERSION;
  private static final int CANONICAL = MarketSchemaVersions.CANONICAL_ENCODING_VERSION;
  private static final long DAY_TWO = 1002L;
  private static final String GENERATION_TWO = "0000000200";

  private final OfflineMarketOpenGraphFixture dayOne;
  private OfflineMarketRootV1 dayOneTickRoot;
  private final OfflineMarketDaySummaryV1 dayOneSummary;
  private final OfflineMarketRootV1 closedRoot;
  private final OfflineMarketDayOpenInputV1 dayTwoInput;
  private final OfflineMarketOpenContextV1 dayTwoContext;
  private final OfflineMarketDayOpenCommandV1 dayTwoCommand;
  private final OfflineMarketRootPublishRequestV1 dayTwoRequest;
  private final OfflineMarketRootV1 wrongDayTwoOpenRoot;

  /**
   * 构建共享的收盘日图表。
   *
   * @return 不可变测试夹具
   */
  static OfflineMarketClosedDayFixture create() {
    return new OfflineMarketClosedDayFixture();
  }

  OfflineMarketOpenGraphFixture dayOne() {
    return dayOne;
  }

  OfflineMarketRootV1 dayOneTickRoot() {
    return dayOneTickRoot;
  }

  OfflineMarketRootV1 closedRoot() {
    return closedRoot;
  }

  OfflineMarketDayOpenInputV1 dayTwoInput() {
    return dayTwoInput;
  }

  OfflineMarketDayOpenCommandV1 dayTwoCommand() {
    return dayTwoCommand;
  }

  OfflineMarketRootPublishRequestV1 dayTwoRequest() {
    return dayTwoRequest;
  }

  OfflineMarketRootV1 wrongDayTwoOpenRoot() {
    return wrongDayTwoOpenRoot;
  }

  long dayTwo() {
    return DAY_TWO;
  }

  OfflineTickPolicyV1 policy() {
    return dayOne.policy();
  }

  OfflineMarketDayOpenCommandV1 commandWithPreviousSummary(String previousSummaryHash) {
    return command(
        DAY_TWO,
        GENERATION_TWO,
        Optional.of(previousSummaryHash),
        dayOneSummary.closingBaseSnapshotHash().value());
  }

  OfflineMarketDayOpenCommandV1 commandWithPreviousBase(String previousBaseHash) {
    return command(
        DAY_TWO,
        GENERATION_TWO,
        Optional.of(dayOneSummary.summaryHash().value()),
        previousBaseHash);
  }

  OfflineMarketDayOpenCommandV1 commandWithDayId(long dayId) {
    return command(
        dayId,
        GENERATION_TWO,
        Optional.of(dayOneSummary.summaryHash().value()),
        dayOneSummary.closingBaseSnapshotHash().value());
  }

  OfflineMarketDayOpenCommandV1 commandWithExpectedRootHash(String expectedRootHash) {
    return OfflineMarketDayOpenCommandV1.create(
        SCHEMA,
        CANONICAL,
        "offline.command.open.d" + DAY_TWO + ".wrong.root",
        closedRoot.rootSequence(),
        Optional.of(new HashRefV1(expectedRootHash)),
        dayTwoInput);
  }

  private OfflineMarketClosedDayFixture() {
    dayOne = OfflineMarketOpenGraphFixture.openDayOne();
    dayOneSummary = buildDayOneSummary();
    closedRoot = closedRoot(dayOneSummary);
    dayTwoInput =
        openInput(
            DAY_TWO,
            GENERATION_TWO,
            Optional.of(dayOneSummary.summaryHash().value()),
            dayOneSummary.closingBaseSnapshotHash().value());
    dayTwoContext =
        OfflineMarketOpenContextV1.create(
            SCHEMA,
            CANONICAL,
            dayTwoInput.runId(),
            dayTwoInput.generationId(),
            dayTwoInput.dayId(),
            closedRoot.rootSequence() + 1L,
            dayTwoInput.instrumentSpec(),
            dayTwoInput.identityProjection(),
            dayTwoInput.participantOpenInput(),
            dayTwoInput.openingBaseSnapshot(),
            dayTwoInput.openingImpactState(),
            dayTwoInput.openingBaseSnapshot().instrumentAvailability(),
            policy(),
            dayTwoInput.fixtureProvenance());
    dayTwoCommand =
        command(
            DAY_TWO,
            GENERATION_TWO,
            Optional.of(dayOneSummary.summaryHash().value()),
            dayOneSummary.closingBaseSnapshotHash().value());
    dayTwoRequest =
        new OfflineMarketCandidateFactory()
            .createOpenPublishRequest(
                dayTwoCommand, policy(), dayTwoContext, Optional.of(closedRoot));
    wrongDayTwoOpenRoot = buildWrongDayTwoOpenRoot();
  }

  private OfflineMarketDaySummaryV1 buildDayOneSummary() {
    OfflineMarketRootV1 openRoot = dayOne.root();
    OfflineMarketDayOpenInputV1 input = dayOne.openDayInput();
    LiquiditySnapshot snapshot = dayOne.liquiditySnapshot();
    LiquidityDayState closingDayState = dayOne.tickDayState();
    return OfflineMarketDaySummaryV1.create(
        SCHEMA,
        CANONICAL,
        0L,
        input.generationId(),
        input.dayId(),
        openRoot.rootSequence(),
        openRoot.rootSequence() + 2L,
        openRoot.currentOpenContext().openContextHash(),
        new NonGenesisHashRefV1(input.participantOpenInput().inputHash()),
        new NonGenesisHashRefV1(input.openingBaseSnapshot().marketBaseSnapshotHash()),
        new NonGenesisHashRefV1(input.openingBaseSnapshot().marketBaseSnapshotHash()),
        new NonGenesisHashRefV1(input.openingImpactState().impactStateHash()),
        new NonGenesisHashRefV1(input.openingImpactState().impactStateHash()),
        new NonGenesisHashRefV1(snapshot.snapshotHash()),
        new NonGenesisHashRefV1(closingDayState.liquidityDayStateHash()),
        Optional.<HashRefV1>empty(),
        input.fixtureProvenance().provenanceHash(),
        policy().policyHash());
  }

  private OfflineMarketRootV1 closedRoot(OfflineMarketDaySummaryV1 summary) {
    OfflineMarketRootV1 openRoot = dayOne.root();
    OfflineMarketDayOpenInputV1 input = dayOne.openDayInput();
    OfflineMarketTickInputV1 tickInput =
        OfflineMarketTickInputV1.create(
            SCHEMA,
            CANONICAL,
            input.generationId(),
            input.dayId(),
            0L,
            openRoot.currentOpenContext().openContextHash(),
            input.identityProjection().projectionHash(),
            policy().policyHash(),
            input.fixtureProvenance().provenanceHash(),
            input.openingBaseSnapshot(),
            dayOne.participantLiquidityInput(),
            dayOne.liquiditySnapshot(),
            input.openingImpactState(),
            dayOne.tickDayState());
    NonGenesisHashRefV1 requestKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
            SCHEMA,
            CANONICAL,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            "offline.command.tick.d1.continuity",
            input.generationId(),
            input.dayId(),
            OptionalLong.of(0L));
    NonGenesisHashRefV1 payloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            SCHEMA, CANONICAL, OfflineMarketCommandKindV1.PROCESS_TICK, tickInput.tickInputHash());
    Optional<HashRefV1> openRootHash = Optional.of(new HashRefV1(openRoot.rootHash().value()));
    NonGenesisHashRefV1 commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            SCHEMA, CANONICAL, requestKeyHash, payloadHash, openRoot.rootSequence(), openRootHash);
    OfflineMarketCommitHeaderV1 tickHeader =
        OfflineMarketCommitHeaderV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            requestKeyHash,
            payloadHash,
            input.generationId(),
            input.dayId(),
            OptionalLong.of(0L),
            openRoot.rootSequence(),
            openRootHash,
            openRoot.rootSequence() + 1L,
            OfflineMarketPhaseV1.DAY_OPEN,
            openRoot.currentOpenContext().openContextHash(),
            new NonGenesisHashRefV1(input.openingBaseSnapshot().marketBaseSnapshotHash()),
            Optional.of(new HashRefV1(dayOne.liquiditySnapshot().snapshotHash())),
            new NonGenesisHashRefV1(input.openingImpactState().impactStateHash()),
            new NonGenesisHashRefV1(dayOne.tickDayState().liquidityDayStateHash()),
            Optional.<HashRefV1>empty());
    OfflineMarketCommandReceiptV1 tickReceipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            requestKeyHash,
            payloadHash,
            tickHeader.headerHash(),
            openRoot.rootSequence(),
            openRootHash,
            openRoot.rootSequence() + 1L,
            input.dayId(),
            OfflineMarketPhaseV1.DAY_OPEN,
            OptionalLong.of(0L));
    OfflineMarketIdempotencyEntryV1 tickEntry =
        OfflineMarketIdempotencyEntryV1.create(
            SCHEMA,
            CANONICAL,
            openRoot.rootSequence() + 1L,
            commitId,
            Optional.of(
                OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashTick(
                    SCHEMA,
                    CANONICAL,
                    tickInput.participantLiquidityInput().instrumentId(),
                    tickInput.dayId(),
                    tickInput.tick(),
                    tickInput.generationId(),
                    tickInput.participantLiquidityInput().schemaVersion())),
            Optional.of(new NonGenesisHashRefV1(tickInput.participantLiquidityInput().inputHash())),
            requestKeyHash,
            payloadHash,
            tickHeader.headerHash(),
            tickReceipt,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            OptionalLong.of(0L));
    OfflineMarketIdempotencyIndexV1 tickIndex =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(openRoot.rootSequence() + 1L),
            Arrays.asList(dayOne.entry(), tickEntry));
    OfflineMarketRootV1 tickRoot =
        OfflineMarketRootV1.create(
            SCHEMA,
            CANONICAL,
            openRoot.rootSequence() + 1L,
            openRoot.rootSequence(),
            openRootHash,
            OfflineMarketPhaseV1.DAY_OPEN,
            input.generationId(),
            input.dayId(),
            1L,
            OptionalLong.of(0L),
            openRoot.currentOpenContext(),
            input.openingBaseSnapshot(),
            Optional.of(dayOne.liquiditySnapshot()),
            input.openingImpactState(),
            dayOne.tickDayState(),
            Optional.<OfflineMarketDaySummaryV1>empty(),
            tickIndex);
    this.dayOneTickRoot = tickRoot;
    OfflineMarketDayCloseInputV1 closeInput =
        OfflineMarketDayCloseInputV1.create(
            SCHEMA,
            CANONICAL,
            input.generationId(),
            input.dayId(),
            0L,
            openRoot.currentOpenContext().openContextHash(),
            input.identityProjection().projectionHash(),
            policy().policyHash(),
            input.fixtureProvenance().provenanceHash(),
            new NonGenesisHashRefV1(dayOne.tickDayState().liquidityDayStateHash()),
            Optional.of(new HashRefV1(dayOne.liquiditySnapshot().snapshotHash())),
            summary);
    requestKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
            SCHEMA,
            CANONICAL,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            "offline.command.close.d1.continuity",
            input.generationId(),
            input.dayId(),
            OptionalLong.of(0L));
    payloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            SCHEMA, CANONICAL, OfflineMarketCommandKindV1.CLOSE_DAY, closeInput.closeInputHash());
    Optional<HashRefV1> previousRootHash = Optional.of(new HashRefV1(tickRoot.rootHash().value()));
    commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            SCHEMA,
            CANONICAL,
            requestKeyHash,
            payloadHash,
            tickRoot.rootSequence(),
            previousRootHash);
    OfflineMarketCommitHeaderV1 header =
        OfflineMarketCommitHeaderV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            requestKeyHash,
            payloadHash,
            input.generationId(),
            input.dayId(),
            OptionalLong.of(0L),
            tickRoot.rootSequence(),
            previousRootHash,
            tickRoot.rootSequence() + 1L,
            OfflineMarketPhaseV1.DAY_CLOSED,
            openRoot.currentOpenContext().openContextHash(),
            new NonGenesisHashRefV1(input.openingBaseSnapshot().marketBaseSnapshotHash()),
            Optional.of(new HashRefV1(dayOne.liquiditySnapshot().snapshotHash())),
            new NonGenesisHashRefV1(input.openingImpactState().impactStateHash()),
            new NonGenesisHashRefV1(dayOne.tickDayState().liquidityDayStateHash()),
            Optional.of(new HashRefV1(summary.summaryHash().value())));
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            tickRoot.rootSequence(),
            previousRootHash,
            tickRoot.rootSequence() + 1L,
            input.dayId(),
            OfflineMarketPhaseV1.DAY_CLOSED,
            OptionalLong.of(0L));
    OfflineMarketIdempotencyEntryV1 closeEntry =
        OfflineMarketIdempotencyEntryV1.create(
            SCHEMA,
            CANONICAL,
            tickRoot.rootSequence() + 1L,
            commitId,
            Optional.<NonGenesisHashRefV1>empty(),
            Optional.<NonGenesisHashRefV1>empty(),
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            receipt,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            OptionalLong.of(0L));
    OfflineMarketIdempotencyIndexV1 index =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(tickRoot.rootSequence() + 1L),
            Arrays.asList(dayOne.entry(), tickEntry, closeEntry));
    return OfflineMarketRootV1.create(
        SCHEMA,
        CANONICAL,
        tickRoot.rootSequence() + 1L,
        tickRoot.rootSequence(),
        previousRootHash,
        OfflineMarketPhaseV1.DAY_CLOSED,
        input.generationId(),
        input.dayId(),
        dayOne.tickDayState().ticksPerDay(),
        OptionalLong.of(0L),
        openRoot.currentOpenContext(),
        input.openingBaseSnapshot(),
        Optional.of(dayOne.liquiditySnapshot()),
        input.openingImpactState(),
        dayOne.tickDayState(),
        Optional.of(summary),
        index);
  }

  private OfflineMarketRootV1 buildWrongDayTwoOpenRoot() {
    OfflineMarketRootV1 candidateRoot = dayTwoRequest.candidate().root();
    List<OfflineMarketIdempotencyEntryV1> entries =
        new ArrayList<OfflineMarketIdempotencyEntryV1>(candidateRoot.idempotencyIndex().entries());
    NonGenesisHashRefV1 commitId = new NonGenesisHashRefV1(candidateRoot.rootHash().value());
    NonGenesisHashRefV1 requestKeyHash =
        new NonGenesisHashRefV1(dayTwoContext.openContextHash().value());
    NonGenesisHashRefV1 payloadHash =
        new NonGenesisHashRefV1(dayOne.liquiditySnapshot().snapshotHash());
    NonGenesisHashRefV1 headerHash = new NonGenesisHashRefV1(dayOneSummary.summaryHash().value());
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.OPEN_DAY,
            requestKeyHash,
            payloadHash,
            headerHash,
            -1L,
            Optional.<HashRefV1>empty(),
            0L,
            dayOne.openDayInput().dayId(),
            OfflineMarketPhaseV1.DAY_OPEN,
            OptionalLong.empty());
    entries.set(
        0,
        OfflineMarketIdempotencyEntryV1.create(
            SCHEMA,
            CANONICAL,
            0L,
            commitId,
            dayOne.entry().businessInputKeyHash(),
            dayOne.entry().businessInputHash(),
            requestKeyHash,
            payloadHash,
            headerHash,
            receipt,
            OfflineMarketCommandKindV1.OPEN_DAY,
            OptionalLong.empty()));
    OfflineMarketIdempotencyIndexV1 index =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(candidateRoot.rootSequence()),
            entries);
    return OfflineMarketRootV1.create(
        candidateRoot.schemaVersion(),
        candidateRoot.canonicalEncodingVersion(),
        candidateRoot.rootSequence(),
        candidateRoot.previousRootSequence(),
        candidateRoot.previousRootHash(),
        candidateRoot.phase(),
        candidateRoot.generationId(),
        candidateRoot.currentDayId(),
        candidateRoot.nextTick(),
        candidateRoot.lastProcessedTick(),
        candidateRoot.currentOpenContext(),
        candidateRoot.currentBaseSnapshot(),
        candidateRoot.currentLiquiditySnapshot(),
        candidateRoot.currentImpactState(),
        candidateRoot.currentLiquidityDayState(),
        candidateRoot.lastClosedDaySummary(),
        index);
  }

  private OfflineMarketDayOpenCommandV1 command(
      long dayId,
      String generationId,
      Optional<String> previousSummaryHash,
      String previousBaseHash) {
    OfflineMarketDayOpenInputV1 input =
        dayId == DAY_TWO
                && generationId.equals(GENERATION_TWO)
                && previousSummaryHash.equals(Optional.of(dayOneSummary.summaryHash().value()))
                && previousBaseHash.equals(dayOneSummary.closingBaseSnapshotHash().value())
            ? dayTwoInput
            : openInput(dayId, generationId, previousSummaryHash, previousBaseHash);
    return OfflineMarketDayOpenCommandV1.create(
        SCHEMA,
        CANONICAL,
        "offline.command.open.d" + dayId,
        closedRoot.rootSequence(),
        Optional.of(new HashRefV1(closedRoot.rootHash().value())),
        input);
  }

  private OfflineMarketDayOpenInputV1 openInput(
      long dayId,
      String generationId,
      Optional<String> previousSummaryHash,
      String previousBaseHash) {
    OfflineMarketDayOpenInputV1 dayOneInput = dayOne.openDayInput();
    MarketBaseSnapshot openingBase =
        MarketBaseSnapshot.create(
            dayOneInput.instrumentSpec().instrumentId(),
            dayOneInput.instrumentSpec().instrumentSpecHash(),
            dayId,
            0L,
            generationId,
            dayOneInput.openingBaseSnapshot().cleanMark(),
            dayOneInput.openingBaseSnapshot().volatilityState(),
            dayOneInput.openingBaseSnapshot().eventTags(),
            dayOneInput.openingBaseSnapshot().instrumentAvailability(),
            previousBaseHash);
    ParticipantOpenInput participant = participant(dayOneInput, openingBase, previousSummaryHash);
    LiquidityDayState openingDayState =
        openingDayState(dayOneInput.liquidityDayState(), participant);
    return OfflineMarketDayOpenInputV1.create(
        SCHEMA,
        CANONICAL,
        dayOneInput.runId(),
        generationId,
        dayId,
        dayOneInput.instrumentSpec(),
        dayOneInput.identityProjection(),
        dayOneInput.requestedPolicyId(),
        dayOneInput.requestedPolicyVersion(),
        participant,
        openingBase,
        dayOneInput.openingImpactState(),
        openingDayState,
        dayOneInput.fixtureProvenance());
  }

  private static ParticipantOpenInput participant(
      OfflineMarketDayOpenInputV1 dayOneInput,
      MarketBaseSnapshot openingBase,
      Optional<String> previousSummaryHash) {
    ParticipantOpenInput base = dayOneInput.participantOpenInput();
    return ParticipantOpenInput.create(
        SCHEMA,
        "open.input.alpha." + openingBase.dayId(),
        base.instrumentId(),
        base.instrumentSpecHash(),
        openingBase.dayId(),
        openingBase.generationId(),
        base.seed(),
        base.configHash(),
        base.participantPolicyVersion(),
        base.instrumentStateVersion(),
        base.participantStateHash(),
        previousSummaryHash,
        openingBase.marketBaseSnapshotHash(),
        CANONICAL,
        base.retailActivityDeltaPpm(),
        base.institutionActivityDeltaPpm(),
        base.factionActivityDeltaPpm(),
        base.retailParticipationPpm(),
        base.institutionParticipationPpm(),
        base.factionParticipationPpm(),
        base.externalFlowPressureBps(),
        base.attentionPpm(),
        base.liquidityStressPpm(),
        base.borrowSupplyHintUnits(),
        base.dataQuality());
  }

  private static LiquidityDayState openingDayState(
      LiquidityDayState base, ParticipantOpenInput participant) {
    return LiquidityDayState.create(
        SCHEMA,
        CANONICAL,
        base.instrumentId(),
        participant.dayId(),
        participant.generationId(),
        base.liquidityPolicyVersion(),
        base.liquidityPolicyHash(),
        participant.inputId(),
        participant.inputHash(),
        base.baseVolumeAtOpen(),
        base.ticksPerDay(),
        base.tickAllocationPolicyVersion(),
        base.tickAllocationPolicyHash(),
        base.tickCumulativeBudget(),
        base.tickBudget(),
        base.tickAllocationCurveHash(),
        base.effectivePlayerParticipationPpm(),
        base.dailyPlayerBudget(),
        base.dailyPlayerConsumed(),
        base.tickConsumed(),
        0L,
        0L,
        1L);
  }
}
