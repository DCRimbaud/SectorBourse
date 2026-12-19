/*
 * 职责：第 2B 阶段离线开放日协调员路径的可执行测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.market.offlinecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.sectorbourse.adapters.persistence.memory.offlinecycle.InMemoryOfflineMarketRootRepository;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketClockPort;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketClockReadingV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDaySummaryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDerivedHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootRepositoryPort;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyLookupResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyRegistryPort;
import org.sectorbourse.contracts.market.offlinecycle.probe.OfflineMarketOpenGraphFixture;

/** 第 2B 阶段离线开放日协调员路径的可执行测试。 */
class OfflineMarketTickCoordinatorTest {
  private static final int SCHEMA = MarketSchemaVersions.SCHEMA_VERSION;
  private static final int CANONICAL = MarketSchemaVersions.CANONICAL_ENCODING_VERSION;
  private static final String TICK_COMMIT_ID =
      "db10fd49f322aa3d83865ac7c7309ce8ca4f142a2a65dc6b57a064b91c4675ff";
  private static final String TICK_ROOT_HASH =
      "352b2a18476c0f4d091f4accf45375afa04ee18fb4f4f4ad258b0b557cd2bf5e";
  private static final String TICK_RECEIPT_HASH =
      "d868b02b9fca5a7aec46a4ca020bd49b83eab8cf6b98b5acd5845fa05bb2c77c";
  private static final String TICK_ENTRY_HASH =
      "4d2b382d14bd55fa140a8bdb742e8970167816134477c55d8e50e83c1c9a47f8";
  private static final String TICK_PUBLISH_REQUEST_HASH =
      "383fd570d038b400ceac01caa10e7265b39a61da4309f1bdd211f2e317820d7c";
  private static final String CLOSE_COMMIT_ID =
      "11bb9f1eaa79f5ecbbd01dc90a3c6502eab873cd7fcbd8c636366582145f0bc3";
  private static final String CLOSE_ROOT_HASH =
      "beb5f4f17eb5579d2894b755e28539d5b74b49e6d07c1ea10ffccc16888e0724";
  private static final String CLOSE_RECEIPT_HASH =
      "7ec9ba807fc9c5efbecb2fd5e6fb96701c168177946cb703f0671d0c6b26f09a";
  private static final String CLOSE_ENTRY_HASH =
      "e01501293665cf297a86eabb84ade472b053ff24915f9026e0e2c53110b62658";
  private static final String CLOSE_PUBLISH_REQUEST_HASH =
      "16469048c95e828a7023aa18db6075b392b566893743e270c52186e98c25ed52";

  @Test
  void openDayCommitsTheGoldenRootAndCallsEachPortOnce() {
    Fixture fixture = new Fixture();

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(fixture.graph.openCommand());

    assertEquals(
        OfflineMarketCommandStatusV1.COMMITTED, result.status(), result.reasonCode().toString());
    assertEquals(OfflineMarketCommandKindV1.OPEN_DAY, result.commandKind());
    assertEquals(fixture.graph.receipt(), result.receipt().get());
    assertEquals(0L, result.observedRootSequence());
    assertEquals(fixture.graph.root().rootHash().value(), result.observedRootHash().get().value());
    assertEquals(OfflineMarketPhaseV1.DAY_OPEN, result.observedRootPhase().get());
    assertFalse(result.reasonCode().isPresent());
    assertEquals(fixture.graph.root(), fixture.repository.delegate.load().get());
    assertEquals(1, fixture.clock.reads);
    assertEquals(1, fixture.policyRegistry.calls);
    assertEquals(1, fixture.repository.publishCalls);
  }

  @Test
  void candidateFactoryProducesTheVerifiedGoldenOpenCandidate() {
    Fixture fixture = new Fixture();
    OfflineMarketDayOpenInputV1 input = fixture.graph.openDayInput();
    OfflineMarketOpenContextV1 context =
        OfflineMarketOpenContextV1.create(
            SCHEMA,
            CANONICAL,
            input.runId(),
            input.generationId(),
            input.dayId(),
            0L,
            input.instrumentSpec(),
            input.identityProjection(),
            input.participantOpenInput(),
            input.openingBaseSnapshot(),
            input.openingImpactState(),
            input.openingBaseSnapshot().instrumentAvailability(),
            fixture.graph.policy(),
            input.fixtureProvenance());
    OfflineMarketRootPublishRequestV1 request =
        new OfflineMarketCandidateFactory()
            .createOpenPublishRequest(
                fixture.graph.openCommand(),
                fixture.graph.policy(),
                context,
                Optional.<OfflineMarketRootV1>empty());

    org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagVerificationResultV1 result =
        new OfflineMarketDagIntegrityVerifier().verifyOpenCandidate(request.candidate());

    assertEquals(
        org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagStatusV1.VALID,
        result.status(),
        result.reasonCode() + " " + result.failingKind());
    assertEquals(fixture.graph.root(), request.candidate().root());
  }

  @Test
  void processTickCommitsTheGoldenTickWithoutResolvingPolicyAgain() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(graph.tickInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());
    assertEquals(
        graph.context().openContextHash().value(), graph.tickInput().openContextHash().value());
    assertEquals(
        graph.context().identityProjection().projectionHash().value(),
        graph.tickInput().identityProjectionHash().value());
    assertEquals(
        graph.context().tickPolicy().policyHash().value(), graph.tickInput().policyHash().value());
    assertEquals(
        graph.context().fixtureProvenance().provenanceHash().value(),
        graph.tickInput().fixtureProvenanceHash().value());
    assertEquals(
        graph.context().participantOpenInput().inputId(),
        graph.tickInput().participantLiquidityInput().openInputId());
    assertEquals(
        graph.context().participantOpenInput().inputHash(),
        graph.tickInput().participantLiquidityInput().openInputHash());
    assertEquals(
        graph.tickInput().liquiditySnapshot().impactStateHash(),
        graph.tickInput().impactState().impactStateHash());
    assertEquals(
        graph.tickInput().liquiditySnapshot().participantOpenInputId(),
        graph.context().participantOpenInput().inputId());
    assertEquals(
        graph.tickInput().liquiditySnapshot().participantOpenInputHash(),
        graph.context().participantOpenInput().inputHash());
    assertEquals(
        graph.tickInput().liquiditySnapshot().participantLiquidityInputId(),
        graph.tickInput().participantLiquidityInput().inputId());
    assertEquals(
        graph.tickInput().liquiditySnapshot().participantLiquidityInputHash(),
        graph.tickInput().participantLiquidityInput().inputHash());
    assertEquals(
        graph.tickInput().participantLiquidityInput().marketBaseSnapshotHash(),
        graph.tickInput().marketBaseSnapshot().marketBaseSnapshotHash());
    assertEquals(
        graph.tickInput().liquiditySnapshot().marketBaseSnapshotHash(),
        graph.tickInput().marketBaseSnapshot().marketBaseSnapshotHash());
    assertEquals(
        graph.context().participantOpenInput().configHash(),
        graph.tickInput().participantLiquidityInput().configHash());
    assertEquals(
        graph.context().participantOpenInput().participantPolicyVersion(),
        graph.tickInput().participantLiquidityInput().participantPolicyVersion());
    assertEquals(
        graph.context().participantOpenInput().instrumentStateVersion(),
        graph.tickInput().participantLiquidityInput().instrumentStateVersion());
    assertEquals(
        graph.context().participantOpenInput().participantStateHash(),
        graph.tickInput().participantLiquidityInput().participantStateHash());
    assertEquals(
        "b42f67b17659df45fc1ab1fb111d8530f58597e3ec7c43bb3da07b351c982ad1",
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
                SCHEMA,
                CANONICAL,
                OfflineMarketCommandKindV1.PROCESS_TICK,
                graph.tickCommand().commandId(),
                graph.tickInput().generationId(),
                graph.tickInput().dayId(),
                OptionalLong.of(graph.tickInput().tick()))
            .value());
    assertEquals(graph.entry(), graph.root().idempotencyIndex().entries().get(0));
    assertFalse(
        graph
            .root()
            .idempotencyIndex()
            .entries()
            .get(0)
            .requestKeyHash()
            .value()
            .equals(
                OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
                        SCHEMA,
                        CANONICAL,
                        OfflineMarketCommandKindV1.PROCESS_TICK,
                        graph.tickCommand().commandId(),
                        graph.tickInput().generationId(),
                        graph.tickInput().dayId(),
                        OptionalLong.of(graph.tickInput().tick()))
                    .value()));
    OfflineMarketRootPublishRequestV1 expected =
        new OfflineMarketCandidateFactory()
            .createTickPublishRequest(graph.tickCommand(), graph.root());
    org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagVerificationResultV1
        expectedDag =
            new OfflineMarketDagIntegrityVerifier()
                .verifyTickCandidate(graph.root(), graph.tickInput(), expected.candidate());
    assertEquals(
        OfflineMarketDagStatusV1.VALID,
        expectedDag.status(),
        expectedDag.reasonCode() + " " + expectedDag.failingKind());
    assertFalse(
        graph
            .entry()
            .businessInputKeyHash()
            .get()
            .value()
            .equals(expected.candidate().entry().businessInputKeyHash().get().value()));

    OfflineMarketCommandResultV1 result = coordinator.processTick(graph.tickCommand());

    assertEquals(expected, repository.lastPublishedRequest, result.reasonCode().toString());
    assertEquals(
        OfflineMarketCommandStatusV1.COMMITTED, result.status(), result.reasonCode().toString());
    assertEquals(OfflineMarketCommandKindV1.PROCESS_TICK, result.commandKind());
    assertEquals(expected.candidate().receipt(), result.receipt().get());
    OfflineMarketRootV1 committedRoot = repository.delegate.load().get();
    assertEquals(expected.candidate().root(), committedRoot);
    assertEquals(graph.tickInput().marketBaseSnapshot(), committedRoot.currentBaseSnapshot());
    assertEquals(
        graph.tickInput().liquiditySnapshot(), committedRoot.currentLiquiditySnapshot().get());
    assertEquals(graph.tickInput().impactState(), committedRoot.currentImpactState());
    assertEquals(graph.tickInput().liquidityDayState(), committedRoot.currentLiquidityDayState());
    assertEquals(1L, committedRoot.nextTick());
    assertEquals(0L, committedRoot.lastProcessedTick().getAsLong());
    assertEquals(0L, committedRoot.currentLiquidityDayState().dailyPlayerConsumed().units());
    assertEquals(0L, committedRoot.currentLiquidityDayState().lastCommittedFillSeq());
    assertEquals(0L, committedRoot.currentImpactState().lastFillSeq());
    assertFalse(committedRoot.currentImpactState().lastPressureInputHash().isPresent());
    assertFalse(committedRoot.currentImpactState().lastPressureFillId().isPresent());
    assertEquals(2, repository.loadCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void closeDayCommitsTheGoldenCloseWithoutResolvingPolicyAgain() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootPublishRequestV1 tickRequest =
        new OfflineMarketCandidateFactory()
            .createTickPublishRequest(graph.tickCommand(), graph.root());
    OfflineMarketRootV1 tickRoot = tickRequest.candidate().root();
    OfflineMarketDayCloseCommandV1 closeCommand =
        OfflineMarketDayCloseCommandV1.create(
            graph.closeCommand().schemaVersion(),
            graph.closeCommand().canonicalEncodingVersion(),
            graph.closeCommand().commandId(),
            tickRoot.rootSequence(),
            Optional.of(new HashRefV1(tickRoot.rootHash().value())),
            graph.closeCommand().eventTick(),
            graph.closeCommand().closeDayInput());
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());
    OfflineMarketRootPublishRequestV1 expected =
        new OfflineMarketCandidateFactory().createClosePublishRequest(closeCommand, tickRoot);

    OfflineMarketCommandResultV1 result = coordinator.closeDay(closeCommand);

    assertEquals(
        OfflineMarketCommandStatusV1.COMMITTED, result.status(), result.reasonCode().toString());
    assertEquals(OfflineMarketCommandKindV1.CLOSE_DAY, result.commandKind());
    assertEquals(expected.candidate().receipt(), result.receipt().get());
    OfflineMarketRootV1 committedRoot = repository.delegate.load().get();
    assertEquals(expected.candidate().root(), committedRoot);
    assertEquals(OfflineMarketPhaseV1.DAY_CLOSED, result.observedRootPhase().get());
    assertEquals(tickRoot.currentBaseSnapshot(), committedRoot.currentBaseSnapshot());
    assertEquals(tickRoot.currentLiquiditySnapshot(), committedRoot.currentLiquiditySnapshot());
    assertEquals(tickRoot.currentImpactState(), committedRoot.currentImpactState());
    assertEquals(tickRoot.currentLiquidityDayState(), committedRoot.currentLiquidityDayState());
    assertEquals(1L, committedRoot.nextTick());
    assertEquals(0L, committedRoot.lastProcessedTick().getAsLong());
    assertEquals(
        Optional.of(graph.closeInput().daySummary()), committedRoot.lastClosedDaySummary());
    List<OfflineMarketIdempotencyEntryV1> previousEntries = tickRoot.idempotencyIndex().entries();
    List<OfflineMarketIdempotencyEntryV1> committedEntries =
        committedRoot.idempotencyIndex().entries();
    assertEquals(previousEntries.size() + 1, committedEntries.size());
    for (int position = 0; position < previousEntries.size(); position++) {
      assertEquals(previousEntries.get(position), committedEntries.get(position));
    }
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void tickAndCloseCandidatesMatchIndependentFrozenHashesAndDirectProjections() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketCandidateFactory factory = new OfflineMarketCandidateFactory();
    OfflineMarketRootPublishRequestV1 tickRequest =
        factory.createTickPublishRequest(graph.tickCommand(), graph.root());

    assertEquals(TICK_COMMIT_ID, tickRequest.commitId().value());
    assertEquals(TICK_ROOT_HASH, tickRequest.candidate().root().rootHash().value());
    assertEquals(TICK_RECEIPT_HASH, tickRequest.candidate().receipt().receiptHash().value());
    assertEquals(TICK_ENTRY_HASH, tickRequest.candidate().entry().entryHash().value());
    assertEquals(TICK_PUBLISH_REQUEST_HASH, tickRequest.requestHash().value());
    assertEquals(
        graph.tickInput().marketBaseSnapshot(),
        tickRequest.candidate().root().currentBaseSnapshot());
    assertEquals(
        Optional.of(graph.tickInput().liquiditySnapshot()),
        tickRequest.candidate().root().currentLiquiditySnapshot());
    assertEquals(
        graph.tickInput().impactState(), tickRequest.candidate().root().currentImpactState());
    assertEquals(
        graph.tickInput().liquidityDayState(),
        tickRequest.candidate().root().currentLiquidityDayState());
    assertEquals(1L, tickRequest.candidate().root().nextTick());
    assertEquals(0L, tickRequest.candidate().root().lastProcessedTick().getAsLong());
    assertFalse(tickRequest.candidate().root().lastClosedDaySummary().isPresent());

    OfflineMarketRootV1 tickRoot = tickRequest.candidate().root();
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, tickRoot, graph.closeCommand().commandId());
    OfflineMarketRootPublishRequestV1 closeRequest =
        factory.createClosePublishRequest(command, tickRoot);

    assertEquals(CLOSE_COMMIT_ID, closeRequest.commitId().value());
    assertEquals(CLOSE_ROOT_HASH, closeRequest.candidate().root().rootHash().value());
    assertEquals(CLOSE_RECEIPT_HASH, closeRequest.candidate().receipt().receiptHash().value());
    assertEquals(CLOSE_ENTRY_HASH, closeRequest.candidate().entry().entryHash().value());
    assertEquals(CLOSE_PUBLISH_REQUEST_HASH, closeRequest.requestHash().value());
    assertEquals(
        tickRoot.currentBaseSnapshot(), closeRequest.candidate().root().currentBaseSnapshot());
    assertEquals(
        tickRoot.currentLiquiditySnapshot(),
        closeRequest.candidate().root().currentLiquiditySnapshot());
    assertEquals(
        tickRoot.currentImpactState(), closeRequest.candidate().root().currentImpactState());
    assertEquals(
        tickRoot.currentLiquidityDayState(),
        closeRequest.candidate().root().currentLiquidityDayState());
    assertEquals(1L, closeRequest.candidate().root().nextTick());
    assertEquals(0L, closeRequest.candidate().root().lastProcessedTick().getAsLong());
    assertEquals(
        Optional.of(graph.closeInput().daySummary()),
        closeRequest.candidate().root().lastClosedDaySummary());
  }

  @Test
  void tickReplayReturnsTheOriginalReceiptWithoutClockPolicyOrPublish() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 committedRoot = tickRoot(graph);
    OfflineMarketCommandReceiptV1 receipt =
        new OfflineMarketCandidateFactory()
            .createTickPublishRequest(graph.tickCommand(), graph.root())
            .candidate()
            .receipt();
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(graph.tickInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(graph.tickCommand());

    assertEquals(OfflineMarketCommandStatusV1.REPLAYED, result.status());
    assertEquals(OfflineMarketCommandKindV1.PROCESS_TICK, result.commandKind());
    assertEquals(receipt, result.receipt().get());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(1, repository.loadCalls);
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeReplayReturnsTheOriginalReceiptWithoutClockPolicyOrPublish() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, tickRoot, graph.closeCommand().commandId());
    OfflineMarketRootV1 committedRoot =
        new OfflineMarketCandidateFactory()
            .createClosePublishRequest(command, tickRoot)
            .candidate()
            .root();
    OfflineMarketCommandReceiptV1 receipt =
        new OfflineMarketCandidateFactory()
            .createClosePublishRequest(command, tickRoot)
            .candidate()
            .receipt();
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertEquals(OfflineMarketCommandStatusV1.REPLAYED, result.status());
    assertEquals(OfflineMarketCommandKindV1.CLOSE_DAY, result.commandKind());
    assertEquals(receipt, result.receipt().get());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(1, repository.loadCalls);
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickBusinessIdentityConflictPrecedesClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 committedRoot = tickRoot(graph);
    OfflineMarketTickInputV1 original = graph.tickInput();
    ParticipantLiquidityInput conflictingParticipant =
        participantWithSeed(
            original.participantLiquidityInput(), original.participantLiquidityInput().seed() + 1L);
    OfflineMarketTickInputV1 conflictingInput =
        tickInput(
            committedRoot,
            original.tick(),
            original.marketBaseSnapshot(),
            conflictingParticipant,
            original.liquiditySnapshot(),
            original.impactState(),
            original.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(conflictingInput, committedRoot, "offline.command.tick.business.conflict");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(conflictingInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result,
        OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT,
        committedRoot.rootSequence());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRequestConflictPrecedesClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 committedCommand =
        closeCommand(graph, tickRoot, graph.closeCommand().commandId());
    OfflineMarketRootV1 committedRoot =
        new OfflineMarketCandidateFactory()
            .createClosePublishRequest(committedCommand, tickRoot)
            .candidate()
            .root();
    OfflineMarketDayCloseInputV1 original = graph.closeInput();
    OfflineMarketDayCloseInputV1 conflictingInput =
        OfflineMarketDayCloseInputV1.create(
            original.schemaVersion(),
            original.canonicalEncodingVersion(),
            original.generationId(),
            original.dayId(),
            original.eventTick(),
            original.openContextHash(),
            original.identityProjectionHash(),
            original.policyHash(),
            original.fixtureProvenanceHash(),
            new NonGenesisHashRefV1(repeat('d')),
            original.expectedLastSnapshotHash(),
            original.daySummary());
    OfflineMarketDayCloseCommandV1 command =
        OfflineMarketDayCloseCommandV1.create(
            SCHEMA,
            CANONICAL,
            committedCommand.commandId(),
            committedRoot.rootSequence(),
            Optional.of(new HashRefV1(committedRoot.rootHash().value())),
            conflictingInput.eventTick(),
            conflictingInput);
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(conflictingInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(
        result,
        OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT,
        committedRoot.rootSequence());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void commitIdentityConflictPrecedesClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootPublishRequestV1 incoming =
        new OfflineMarketCandidateFactory()
            .createTickPublishRequest(graph.tickCommand(), graph.root());
    OfflineMarketIdempotencyEntryV1 original = graph.entry();
    OfflineMarketCommandReceiptV1 conflictingReceipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            incoming.commitId(),
            original.commandKind(),
            original.requestKeyHash(),
            original.payloadHash(),
            original.headerHash(),
            original.receipt().previousRootSequence(),
            original.receipt().previousRootHash(),
            original.entrySequence(),
            original.receipt().committedDayId(),
            original.receipt().committedPhase(),
            original.eventTick());
    OfflineMarketIdempotencyEntryV1 conflictingEntry =
        OfflineMarketIdempotencyEntryV1.create(
            SCHEMA,
            CANONICAL,
            original.entrySequence(),
            incoming.commitId(),
            original.businessInputKeyHash(),
            original.businessInputHash(),
            original.requestKeyHash(),
            original.payloadHash(),
            original.headerHash(),
            conflictingReceipt,
            original.commandKind(),
            original.eventTick());
    OfflineMarketIdempotencyIndexV1 index =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(conflictingEntry.entrySequence()),
            Arrays.asList(conflictingEntry));
    OfflineMarketRootV1 source = graph.root();
    OfflineMarketRootV1 conflictingRoot =
        OfflineMarketRootV1.create(
            source.schemaVersion(),
            source.canonicalEncodingVersion(),
            source.rootSequence(),
            source.previousRootSequence(),
            source.previousRootHash(),
            source.phase(),
            source.generationId(),
            source.currentDayId(),
            source.nextTick(),
            source.lastProcessedTick(),
            source.currentOpenContext(),
            source.currentBaseSnapshot(),
            source.currentLiquiditySnapshot(),
            source.currentImpactState(),
            source.currentLiquidityDayState(),
            source.lastClosedDaySummary(),
            index);
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(conflictingRoot));
    MutableClock clock = new MutableClock(graph.tickInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(graph.tickCommand());

    assertRejected(
        result, OfflineMarketReasonCodeV1.COMMIT_ID_CONFLICT, conflictingRoot.rootSequence());
    assertEquals(conflictingRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsAStaleExpectedRootWithoutClockPolicyOrPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickCommandV1 command =
        OfflineMarketTickCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.tick.stale.root",
            graph.root().rootSequence(),
            Optional.of(new HashRefV1(repeat('e'))),
            graph.tickInput());
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(graph.tickInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsAClockTickMismatchWithoutPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(graph.tickInput());
    clock.reading =
        OfflineMarketClockReadingV1.create(
            SCHEMA, CANONICAL, graph.tickInput().dayId(), graph.tickInput().tick() + 1L, 2L);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(graph.tickCommand());

    assertRejected(
        result, OfflineMarketReasonCodeV1.CLOCK_TICK_MISMATCH, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsOrderViolationsBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    OfflineMarketTickInputV1 outOfOrder =
        tickInput(
            graph.root(),
            1L,
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            original.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(outOfOrder, graph.root(), "offline.command.tick.out.of.order");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(outOfOrder);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.TICK_OUT_OF_ORDER, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsAnExhaustedOpenDayBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 committedRoot = tickRoot(graph);
    OfflineMarketTickInputV1 original = graph.tickInput();
    OfflineMarketTickInputV1 nextInput =
        tickInput(
            committedRoot,
            1L,
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            original.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(nextInput, committedRoot, "offline.command.tick.exhausted");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(nextInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.DAY_TICKS_EXHAUSTED, committedRoot.rootSequence());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsAClosedRootBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 committedRoot = closedRoot(graph);
    OfflineMarketTickInputV1 original = graph.tickInput();
    OfflineMarketTickInputV1 nextInput =
        tickInput(
            committedRoot,
            1L,
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            original.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(nextInput, committedRoot, "offline.command.tick.closed.phase");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(nextInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(result, OfflineMarketReasonCodeV1.DAY_NOT_OPEN, committedRoot.rootSequence());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsALocalCommandHashMismatchBeforeClockAndPublication() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickCommandV1 command = graph.tickCommand();
    corruptStoredHash(command, "commandHash");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(graph.tickInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(result, OfflineMarketReasonCodeV1.HASH_MISMATCH, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickZeroRejectsAReplacementBaseBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    MarketBaseSnapshot replacementBase =
        baseWithCleanMark(original.marketBaseSnapshot(), Price.ofRaw(250001L));
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            replacementBase,
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            original.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(invalidInput, graph.root(), "offline.command.tick.wrong.open.base");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(invalidInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickAfterZeroRejectsAWrongPreviousBaseWithoutPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 source = tickRoot(graph);
    LiquidityDayState twoTickState = dayStateWithTwoTicks(source.currentLiquidityDayState());
    OfflineMarketRootV1 twoTickRoot = rootWithDayState(source, twoTickState, 1L);
    OfflineMarketTickInputV1 original = graph.tickInput();
    MarketBaseSnapshot baseAtTickOne =
        MarketBaseSnapshot.create(
            original.marketBaseSnapshot().instrumentId(),
            original.marketBaseSnapshot().instrumentSpecHash(),
            original.marketBaseSnapshot().dayId(),
            1L,
            original.marketBaseSnapshot().generationId(),
            original.marketBaseSnapshot().cleanMark(),
            original.marketBaseSnapshot().volatilityState(),
            original.marketBaseSnapshot().eventTags(),
            original.marketBaseSnapshot().instrumentAvailability(),
            repeat('a'));
    ParticipantLiquidityInput participantAtTickOne =
        participantAtTick(
            original.participantLiquidityInput(),
            1L,
            baseAtTickOne.marketBaseSnapshotHash(),
            source.currentLiquiditySnapshot().get().snapshotHash());
    LiquiditySnapshot snapshotAtTickOne =
        snapshotAtTick(
            original.liquiditySnapshot(),
            1L,
            baseAtTickOne.marketBaseSnapshotHash(),
            participantAtTickOne.inputId(),
            participantAtTickOne.inputHash());
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            twoTickRoot,
            1L,
            baseAtTickOne,
            participantAtTickOne,
            snapshotAtTickOne,
            original.impactState(),
            twoTickState);
    OfflineMarketTickCommandV1 command =
        tickCommand(invalidInput, twoTickRoot, "offline.command.tick.wrong.previous.base");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(twoTickRoot));
    MutableClock clock = new MutableClock(invalidInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.PREVIOUS_BASE_HASH_MISMATCH, twoTickRoot.rootSequence());
    assertEquals(twoTickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickDagRejectionDoesNotPublishTheCandidate() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            snapshotWithCleanMark(original.liquiditySnapshot(), Price.ofRaw(250001L)),
            original.impactState(),
            original.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(invalidInput, graph.root(), "offline.command.tick.dag.reject");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(invalidInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertEquals(OfflineMarketCommandStatusV1.REJECTED, result.status());
    assertTrue(result.reasonCode().isPresent());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRejectsAStaleExpectedRootWithoutClockPolicyOrPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        OfflineMarketDayCloseCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.close.stale.root",
            tickRoot.rootSequence(),
            Optional.of(new HashRefV1(repeat('b'))),
            graph.closeInput().eventTick(),
            graph.closeInput());
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(result, OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT, tickRoot.rootSequence());
    assertEquals(tickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRejectsAnIncompleteCursorBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, graph.root(), "offline.command.close.incomplete");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.DAY_CLOSE_BEFORE_ALL_TICKS, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRejectsAClosedRootBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 committedRoot = closedRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, committedRoot, "offline.command.close.closed.phase");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(committedRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(result, OfflineMarketReasonCodeV1.DAY_NOT_OPEN, committedRoot.rootSequence());
    assertEquals(committedRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRejectsCommandInputEventTickMismatchBeforeClockAndPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        OfflineMarketDayCloseCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.close.event.mismatch",
            tickRoot.rootSequence(),
            Optional.of(new HashRefV1(tickRoot.rootHash().value())),
            graph.closeInput().eventTick() + 1L,
            graph.closeInput());
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(result, OfflineMarketReasonCodeV1.CURSOR_MISMATCH, tickRoot.rootSequence());
    assertEquals(tickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRejectsAClockTickMismatchWithoutPublication() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, tickRoot, "offline.command.close.clock.mismatch");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    clock.reading =
        OfflineMarketClockReadingV1.create(
            SCHEMA, CANONICAL, graph.closeInput().dayId(), graph.closeInput().eventTick(), 2L);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(result, OfflineMarketReasonCodeV1.CLOCK_TICK_MISMATCH, tickRoot.rootSequence());
    assertEquals(tickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeRejectsALocalCommandHashMismatchBeforeClockAndPublication() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, tickRoot, "offline.command.close.hash.mismatch");
    corruptStoredHash(command, "commandHash");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(result, OfflineMarketReasonCodeV1.HASH_MISMATCH, tickRoot.rootSequence());
    assertEquals(tickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(0, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void closeDagRejectionOfThePreviousRootDoesNotPublish() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketIdempotencyEntryV1 validTickEntry = tickRoot.idempotencyIndex().entries().get(1);
    OfflineMarketCommandReceiptV1 wrongPhaseReceipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            validTickEntry.receipt().commitId(),
            validTickEntry.receipt().commandKind(),
            validTickEntry.receipt().requestKeyHash(),
            validTickEntry.receipt().payloadHash(),
            validTickEntry.receipt().headerHash(),
            validTickEntry.receipt().previousRootSequence(),
            validTickEntry.receipt().previousRootHash(),
            validTickEntry.receipt().committedRootSequence(),
            validTickEntry.receipt().committedDayId(),
            OfflineMarketPhaseV1.DAY_CLOSED,
            validTickEntry.receipt().eventTick());
    OfflineMarketIdempotencyEntryV1 wrongPhaseEntry =
        OfflineMarketIdempotencyEntryV1.create(
            SCHEMA,
            CANONICAL,
            validTickEntry.entrySequence(),
            validTickEntry.commitId(),
            validTickEntry.businessInputKeyHash(),
            validTickEntry.businessInputHash(),
            validTickEntry.requestKeyHash(),
            validTickEntry.payloadHash(),
            validTickEntry.headerHash(),
            wrongPhaseReceipt,
            validTickEntry.commandKind(),
            validTickEntry.eventTick());
    OfflineMarketIdempotencyIndexV1 malformedIndex =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(wrongPhaseEntry.entrySequence()),
            Arrays.asList(graph.entry(), wrongPhaseEntry));
    OfflineMarketRootV1 malformedRoot = rootWithIndex(tickRoot, malformedIndex);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, malformedRoot, "offline.command.close.dag.reject");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(malformedRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertEquals(OfflineMarketCommandStatusV1.REJECTED, result.status());
    assertTrue(result.reasonCode().isPresent());
    assertEquals(malformedRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("closeSummaryMutations")
  void closeSummaryDeletionGateRejectsEachMutatedField(
      SummaryField field, OfflineMarketReasonCodeV1 expectedReason) throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDaySummaryV1 mutatedSummary =
        mutateSummary(graph.closeInput().daySummary(), field);
    OfflineMarketDayCloseInputV1 mutatedInput =
        closeInputWithSummary(graph.closeInput(), mutatedSummary);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(
            mutatedInput,
            tickRoot,
            "offline.command.close.summary." + field.name().toLowerCase(java.util.Locale.ROOT));
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(mutatedInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(result, expectedReason, tickRoot.rootSequence());
    assertEquals(tickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void tickRejectsDayStateDailyConsumptionOnlyForTheZeroPlayerMvs() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    LiquidityDayState invalidDayState = original.liquidityDayState();
    setObjectField(invalidDayState, "dailyPlayerConsumed", Quantity.ofUnits(1L));
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            invalidDayState);

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.daily",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void tickRejectsDayStateTickConsumptionOnlyForTheZeroPlayerMvs() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    LiquidityDayState invalidDayState = original.liquidityDayState();
    setObjectField(
        invalidDayState, "tickConsumed", java.util.Collections.singletonList(Quantity.ofUnits(1L)));
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            invalidDayState);

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.tick",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void tickRejectsAnIncreasedDayStateFillSequenceForTheZeroPlayerMvs() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            original.liquiditySnapshot(),
            original.impactState(),
            dayStateWithConsumption(original.liquidityDayState(), 0L, 0L, 1L));

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.day.fill",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void tickRejectsAnIncreasedImpactFillSequenceForTheZeroPlayerMvs() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    ImpactState invalidImpact = impactWithLastFill(original.impactState(), 1L);
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            snapshotWithImpactState(original.liquiditySnapshot(), invalidImpact),
            invalidImpact,
            original.liquidityDayState());

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.impact.fill",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void tickRejectsLastPressureInputHashOnlyForTheZeroPlayerMvs() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    ImpactState invalidImpact = impactWithPressureMarkers(original.impactState());
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            snapshotWithImpactState(original.liquiditySnapshot(), invalidImpact),
            invalidImpact,
            original.liquidityDayState());
    setObjectField(invalidImpact, "lastPressureFillId", Optional.<String>empty());

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.pressure.hash",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void tickRejectsLastPressureFillIdOnlyForTheZeroPlayerMvs() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    ImpactState invalidImpact = impactWithPressureMarkers(original.impactState());
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            snapshotWithImpactState(original.liquiditySnapshot(), invalidImpact),
            invalidImpact,
            original.liquidityDayState());
    setObjectField(invalidImpact, "lastPressureInputHash", Optional.<String>empty());

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.pressure.fill",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void tickRejectsSnapshotDailyConsumptionForTheZeroPlayerMvs() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketTickInputV1 original = graph.tickInput();
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            graph.root(),
            original.tick(),
            original.marketBaseSnapshot(),
            original.participantLiquidityInput(),
            snapshotWithDailyConsumed(original.liquiditySnapshot(), 1L),
            original.impactState(),
            original.liquidityDayState());

    assertTickRejectedWithoutPublish(
        graph,
        invalidInput,
        "offline.command.tick.zero.player.snapshot",
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void closeRejectsDayStateDailyConsumptionWithoutPublishing() throws Exception {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    setObjectField(
        tickRoot.currentLiquidityDayState(), "dailyPlayerConsumed", Quantity.ofUnits(1L));
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, tickRoot, "offline.command.close.zero.player.daily");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(tickRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION, tickRoot.rootSequence());
    assertEquals(tickRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
  }

  @Test
  void closeRejectsPressureMarkersWithoutPublishing() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootV1 validTickRoot = tickRoot(graph);
    ImpactState pressureImpact = impactWithPressureMarkers(validTickRoot.currentImpactState());
    OfflineMarketRootV1 pressureRoot = rootWithImpact(validTickRoot, pressureImpact);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, pressureRoot, "offline.command.close.zero.player.pressure");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(pressureRoot));
    MutableClock clock = new MutableClock(graph.closeInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.closeDay(command);

    assertRejected(
        result, OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION, pressureRoot.rootSequence());
    assertEquals(pressureRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
  }

  @Test
  void crossDayFirstTickReferencesThePreviousSummaryFinalSnapshot() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketRootV1 dayTwoRoot = fixture.dayTwoRequest().candidate().root();
    OfflineMarketTickInputV1 crossDayInput = crossDayFirstTickInput(fixture, dayTwoRoot);
    OfflineMarketTickCommandV1 command =
        tickCommand(crossDayInput, dayTwoRoot, "offline.command.tick.d2.first");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(dayTwoRoot));
    MutableClock clock = new MutableClock(crossDayInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(fixture.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertEquals(
        OfflineMarketCommandStatusV1.COMMITTED, result.status(), result.reasonCode().toString());
    assertEquals(OfflineMarketCommandKindV1.PROCESS_TICK, result.commandKind());
    OfflineMarketRootV1 committedRoot = repository.delegate.load().get();
    assertEquals(dayTwoRoot.rootSequence() + 1L, committedRoot.rootSequence());
    assertEquals(1L, committedRoot.nextTick());
    assertEquals(0L, committedRoot.lastProcessedTick().getAsLong());
    assertEquals(
        fixture.closedRoot().lastClosedDaySummary().get().finalLiquiditySnapshotHash().value(),
        crossDayInput.participantLiquidityInput().previousLiquiditySnapshotHash());
    assertEquals(1, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void crossDayFirstTickRejectsAStalePreviousFinalSnapshotWithoutPublishing() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketRootV1 dayTwoRoot = fixture.dayTwoRequest().candidate().root();
    OfflineMarketTickInputV1 valid = crossDayFirstTickInput(fixture, dayTwoRoot);
    ParticipantLiquidityInput staleParticipant =
        participantAtTick(
            valid.participantLiquidityInput(),
            valid.tick(),
            valid.marketBaseSnapshot().marketBaseSnapshotHash(),
            repeat('f'));
    LiquiditySnapshot staleSnapshot =
        snapshotForTick(
            dayTwoRoot,
            valid.marketBaseSnapshot(),
            staleParticipant,
            valid.liquiditySnapshot(),
            valid.impactState());
    OfflineMarketTickInputV1 invalidInput =
        tickInput(
            dayTwoRoot,
            0L,
            valid.marketBaseSnapshot(),
            staleParticipant,
            staleSnapshot,
            valid.impactState(),
            valid.liquidityDayState());
    OfflineMarketTickCommandV1 command =
        tickCommand(invalidInput, dayTwoRoot, "offline.command.tick.d2.stale.final");
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(dayTwoRoot));
    MutableClock clock = new MutableClock(invalidInput);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(fixture.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(
        result,
        OfflineMarketReasonCodeV1.PREVIOUS_LIQUIDITY_HASH_MISMATCH,
        dayTwoRoot.rootSequence());
    assertEquals(dayTwoRoot, repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  @Test
  void concurrentTickReplaySurvivesALegalAdvanceToTheClosedRoot() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootPublishRequestV1 tickRequest =
        new OfflineMarketCandidateFactory()
            .createTickPublishRequest(graph.tickCommand(), graph.root());
    OfflineMarketRootV1 committedRoot = closedRoot(graph);
    ConcurrentReplayRepository repository =
        new ConcurrentReplayRepository(graph.root(), committedRoot, tickRequest.candidate());
    MutableClock clock = new MutableClock(graph.tickInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(graph.tickCommand());

    assertEquals(OfflineMarketCommandStatusV1.REPLAYED, result.status());
    assertEquals(tickRequest.candidate().receipt(), result.receipt().get());
    assertEquals(committedRoot.rootSequence(), result.observedRootSequence());
    assertEquals(committedRoot.rootHash().value(), result.observedRootHash().get().value());
    assertEquals(OfflineMarketPhaseV1.DAY_CLOSED, result.observedRootPhase().get());
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void concurrentTickReplayRejectsADifferentRootAtTheCandidateSequence() {
    OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    OfflineMarketRootPublishRequestV1 tickRequest =
        new OfflineMarketCandidateFactory()
            .createTickPublishRequest(graph.tickCommand(), graph.root());
    OfflineMarketRootV1 candidateRoot = tickRequest.candidate().root();
    OfflineMarketRootV1 differentRoot =
        OfflineMarketRootV1.create(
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
            dayStateWithConsumption(candidateRoot.currentLiquidityDayState(), 0L, 0L, 1L),
            candidateRoot.lastClosedDaySummary(),
            candidateRoot.idempotencyIndex());
    assertFalse(candidateRoot.rootHash().value().equals(differentRoot.rootHash().value()));
    ConcurrentReplayRepository repository =
        new ConcurrentReplayRepository(graph.root(), differentRoot, tickRequest.candidate());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(graph.tickInput()),
            new MutablePolicyRegistry(graph.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(graph.tickCommand());

    assertRejected(
        result, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, differentRoot.rootSequence());
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void emptyRepositoryRejectsANonFirstExpectedRootWithoutClockPolicyOrPublish() {
    Fixture fixture = new Fixture();
    OfflineMarketDayOpenCommandV1 command =
        OfflineMarketDayOpenCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.open.wrong.fence",
            0L,
            Optional.of(new HashRefV1(repeat('f'))),
            fixture.graph.openDayInput());

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(command);

    assertRejected(result, OfflineMarketReasonCodeV1.EXPECTED_ROOT_SEQUENCE_CONFLICT, -1L);
    assertEquals(0, fixture.clock.reads);
    assertEquals(0, fixture.policyRegistry.calls);
    assertEquals(0, fixture.repository.publishCalls);
  }

  @Test
  void policyLookupFailureRejectsWithoutPublishing() {
    Fixture fixture = new Fixture();
    fixture.policyRegistry.result =
        new OfflineTickPolicyLookupResultV1(
            Optional.empty(), Optional.of(OfflineMarketReasonCodeV1.POLICY_NOT_FOUND));

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(fixture.graph.openCommand());

    assertRejected(result, OfflineMarketReasonCodeV1.POLICY_NOT_FOUND, -1L);
    assertEquals(1, fixture.clock.reads);
    assertEquals(1, fixture.policyRegistry.calls);
    assertEquals(0, fixture.repository.publishCalls);
    assertFalse(fixture.repository.delegate.load().isPresent());
  }

  @Test
  void clockDayMismatchRejectsBeforePolicyLookup() {
    Fixture fixture = new Fixture();
    fixture.clock.reading =
        OfflineMarketClockReadingV1.create(
            SCHEMA, CANONICAL, fixture.graph.openDayInput().dayId() + 1L, 0L, 2L);

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(fixture.graph.openCommand());

    assertRejected(result, OfflineMarketReasonCodeV1.CLOCK_DAY_MISMATCH, -1L);
    assertEquals(1, fixture.clock.reads);
    assertEquals(0, fixture.policyRegistry.calls);
    assertEquals(0, fixture.repository.publishCalls);
  }

  @Test
  void clockTickMismatchRejectsOpenDay() {
    Fixture fixture = new Fixture();
    fixture.clock.reading =
        OfflineMarketClockReadingV1.create(
            SCHEMA, CANONICAL, fixture.graph.openDayInput().dayId(), 1L, 2L);

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(fixture.graph.openCommand());

    assertRejected(result, OfflineMarketReasonCodeV1.CLOCK_TICK_MISMATCH, -1L);
    assertEquals(1, fixture.clock.reads);
    assertEquals(0, fixture.policyRegistry.calls);
    assertEquals(0, fixture.repository.publishCalls);
  }

  @Test
  void replayReturnsTheOriginalReceiptWithoutClockPolicyOrPublication() {
    Fixture fixture = new Fixture();
    OfflineMarketCommandResultV1 committed =
        fixture.coordinator.openDay(fixture.graph.openCommand());
    fixture.clock.reads = 0;
    fixture.policyRegistry.calls = 0;
    fixture.repository.publishCalls = 0;

    OfflineMarketCommandResultV1 replay = fixture.coordinator.openDay(fixture.graph.openCommand());

    assertEquals(
        OfflineMarketCommandStatusV1.REPLAYED, replay.status(), replay.reasonCode().toString());
    assertEquals(
        committed.receipt().get().receiptHash().value(),
        replay.receipt().get().receiptHash().value());
    assertEquals(0L, replay.observedRootSequence());
    assertEquals(0, fixture.clock.reads);
    assertEquals(0, fixture.policyRegistry.calls);
    assertEquals(0, fixture.repository.publishCalls);
    assertEquals(fixture.graph.root(), fixture.repository.delegate.load().get());
  }

  @Test
  void businessInputConflictRejectsBeforeClockPolicyOrPublication() {
    Fixture fixture = new Fixture();
    OfflineMarketDayOpenInputV1 input = fixture.graph.openDayInput();
    ParticipantOpenInput original = input.participantOpenInput();
    ParticipantOpenInput conflicting =
        ParticipantOpenInput.create(
            original.schemaVersion(),
            original.inputId() + ".conflict",
            original.instrumentId(),
            original.instrumentSpecHash(),
            original.dayId(),
            original.generationId(),
            original.seed() + 1L,
            original.configHash(),
            original.participantPolicyVersion(),
            original.instrumentStateVersion(),
            original.participantStateHash(),
            original.previousDaySummaryHash(),
            original.marketOpenBaseSnapshotHash(),
            original.canonicalEncodingVersion(),
            original.retailActivityDeltaPpm(),
            original.institutionActivityDeltaPpm(),
            original.factionActivityDeltaPpm(),
            original.retailParticipationPpm(),
            original.institutionParticipationPpm(),
            original.factionParticipationPpm(),
            original.externalFlowPressureBps(),
            original.attentionPpm(),
            original.liquidityStressPpm(),
            original.borrowSupplyHintUnits(),
            original.dataQuality());
    OfflineMarketDayOpenInputV1 changedInput =
        OfflineMarketDayOpenInputV1.create(
            input.schemaVersion(),
            input.canonicalEncodingVersion(),
            input.runId(),
            input.generationId(),
            input.dayId(),
            input.instrumentSpec(),
            input.identityProjection(),
            input.requestedPolicyId(),
            input.requestedPolicyVersion(),
            conflicting,
            input.openingBaseSnapshot(),
            input.openingImpactState(),
            input.liquidityDayState(),
            input.fixtureProvenance());
    OfflineMarketDayOpenCommandV1 command =
        OfflineMarketDayOpenCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.open.business.conflict",
            fixture.graph.root().rootSequence(),
            Optional.of(new HashRefV1(fixture.graph.root().rootHash().value())),
            changedInput);
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(fixture.graph.root()));
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            fixture.clock,
            fixture.policyRegistry,
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(command);

    assertRejected(
        result,
        OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT,
        fixture.graph.root().rootSequence());
    assertEquals(0, fixture.clock.reads);
    assertEquals(0, fixture.policyRegistry.calls);
    assertEquals(0, repository.publishCalls);
    assertEquals(fixture.graph.root(), repository.delegate.load().get());
  }

  @Test
  void dagRejectionLeavesTheRepositoryUnchangedAndDoesNotPublish() {
    Fixture fixture = new Fixture();
    OfflineMarketDayOpenInputV1 validInput = fixture.graph.openDayInput();
    MarketBaseSnapshot validBase = validInput.openingBaseSnapshot();
    MarketBaseSnapshot badBase =
        MarketBaseSnapshot.create(
            validBase.instrumentId(),
            validBase.instrumentSpecHash(),
            validBase.dayId(),
            1L,
            validBase.generationId(),
            validBase.cleanMark(),
            validBase.volatilityState(),
            validBase.eventTags(),
            validBase.instrumentAvailability(),
            validBase.marketBaseSnapshotHash());
    OfflineMarketDayOpenInputV1 badInput =
        OfflineMarketDayOpenInputV1.create(
            validInput.schemaVersion(),
            validInput.canonicalEncodingVersion(),
            validInput.runId(),
            validInput.generationId(),
            validInput.dayId(),
            validInput.instrumentSpec(),
            validInput.identityProjection(),
            validInput.requestedPolicyId(),
            validInput.requestedPolicyVersion(),
            validInput.participantOpenInput(),
            badBase,
            validInput.openingImpactState(),
            validInput.liquidityDayState(),
            validInput.fixtureProvenance());
    OfflineMarketDayOpenCommandV1 command =
        OfflineMarketDayOpenCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.open.bad.base",
            -1L,
            Optional.<HashRefV1>empty(),
            badInput);

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(command);

    assertEquals(OfflineMarketCommandStatusV1.REJECTED, result.status());
    assertTrue(result.reasonCode().isPresent());
    assertEquals(0, fixture.repository.publishCalls);
    assertFalse(fixture.repository.delegate.load().isPresent());
  }

  @Test
  void repositoryRejectionIsMappedWithoutInventingAReceipt() {
    Fixture fixture = new Fixture();
    RejectingRepository repository = new RejectingRepository();
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            fixture.clock,
            fixture.policyRegistry,
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.graph.openCommand());

    assertRejected(result, OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT, -1L);
    assertEquals(1, repository.publishCalls);
    assertEquals(1, fixture.clock.reads);
    assertEquals(1, fixture.policyRegistry.calls);
  }

  @Test
  void repositoryReplayFromAConcurrentCommitMapsTheCommittedReceipt() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketRootV1 committedRoot = fixture.dayTwoRequest().candidate().root();
    ConcurrentReplayRepository repository =
        new ConcurrentReplayRepository(
            fixture.closedRoot(), committedRoot, fixture.dayTwoRequest().candidate());
    MutableClock clock = new MutableClock(fixture.dayTwoInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(fixture.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertEquals(OfflineMarketCommandStatusV1.REPLAYED, result.status());
    assertEquals(fixture.dayTwoRequest().candidate().receipt(), result.receipt().get());
    assertFalse(result.reasonCode().isPresent());
    assertEquals(committedRoot.rootSequence(), result.observedRootSequence());
    assertEquals(committedRoot.rootHash().value(), result.observedRootHash().get().value());
    assertEquals(OfflineMarketPhaseV1.DAY_OPEN, result.observedRootPhase().get());
    assertEquals(1, clock.reads);
    assertEquals(1, policyRegistry.calls);
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void replayWithLaterObservedRootUsesTheHistoricalCandidateEntry() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            new ConcurrentReplayRepository(
                null, fixture.dayOneTickRoot(), fixture.dayOne().candidate()),
            new MutableClock(fixture.dayOne().openDayInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayOne().openCommand());

    assertEquals(OfflineMarketCommandStatusV1.REPLAYED, result.status());
    assertEquals(fixture.dayOne().candidate().receipt(), result.receipt().get());
    assertEquals(fixture.dayOneTickRoot().rootSequence(), result.observedRootSequence());
    assertEquals(
        fixture.dayOneTickRoot().rootHash().value(), result.observedRootHash().get().value());
    assertEquals(OfflineMarketPhaseV1.DAY_OPEN, result.observedRootPhase().get());
  }

  @Test
  void replayAtCandidateSequenceRejectsAValidRootWithDifferentHash() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketRootV1 wrongRoot = fixture.wrongDayTwoOpenRoot();
    assertEquals(
        OfflineMarketDagStatusV1.VALID,
        new OfflineMarketDagIntegrityVerifier().verifyPublishedRoot(wrongRoot).status());
    assertEquals(
        fixture.dayTwoRequest().candidate().root().rootSequence(), wrongRoot.rootSequence());
    assertFalse(
        fixture
            .dayTwoRequest()
            .candidate()
            .root()
            .rootHash()
            .value()
            .equals(wrongRoot.rootHash().value()));
    ConcurrentReplayRepository repository =
        new ConcurrentReplayRepository(
            fixture.closedRoot(), wrongRoot, fixture.dayTwoRequest().candidate());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(fixture.dayTwoInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertRejected(
        result, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, wrongRoot.rootSequence());
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void committedPublishSurvivesALegalAdvanceToTheNextObservedRoot() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketRootV1 candidateRoot = fixture.dayOne().candidate().root();
    OfflineMarketRootV1 advancedRoot = fixture.dayOneTickRoot();
    org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagVerificationResultV1
        advancedRootResult =
            new OfflineMarketDagIntegrityVerifier().verifyPublishedRoot(advancedRoot);
    assertEquals(
        OfflineMarketDagStatusV1.VALID,
        advancedRootResult.status(),
        advancedRootResult.reasonCode() + " " + advancedRootResult.failingKind());
    assertEquals(candidateRoot.rootSequence() + 1L, advancedRoot.rootSequence());
    CommitResponseRepository repository = new CommitResponseRepository(null, advancedRoot);
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(fixture.dayOne().openDayInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayOne().openCommand());

    assertEquals(
        OfflineMarketCommandStatusV1.COMMITTED, result.status(), result.reasonCode().toString());
    assertEquals(fixture.dayOne().candidate().receipt(), result.receipt().get());
    assertEquals(advancedRoot.rootSequence(), result.observedRootSequence());
    assertEquals(advancedRoot.rootHash().value(), result.observedRootHash().get().value());
    assertEquals(OfflineMarketPhaseV1.DAY_OPEN, result.observedRootPhase().get());
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void committedPublishWithEmptyReloadIsRejectedAsAnInternalFailure() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    CommitResponseRepository repository = new CommitResponseRepository(fixture.closedRoot(), null);
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(fixture.dayTwoInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertRejected(result, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, -1L);
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void replayedPublishWithEmptyReloadIsRejectedAsAnInternalFailure() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    BrokenReplayRepository repository = new BrokenReplayRepository(fixture.closedRoot());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(fixture.dayTwoInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertRejected(result, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, -1L);
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void committedPublishWithWrongReloadedRootIsRejectedAsAnInternalFailure() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    CommitResponseRepository repository =
        new CommitResponseRepository(fixture.closedRoot(), fixture.closedRoot());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(fixture.dayTwoInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertRejected(
        result,
        OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE,
        fixture.closedRoot().rootSequence());
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void committedPublishWithWrongReloadedRootHashIsRejectedAsAnInternalFailure() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    OfflineMarketRootV1 candidateRoot = fixture.dayTwoRequest().candidate().root();
    OfflineMarketRootV1 wrongRoot =
        OfflineMarketRootV1.create(
            candidateRoot.schemaVersion(),
            candidateRoot.canonicalEncodingVersion(),
            candidateRoot.rootSequence(),
            candidateRoot.previousRootSequence(),
            candidateRoot.previousRootHash(),
            candidateRoot.phase(),
            candidateRoot.generationId(),
            candidateRoot.currentDayId(),
            candidateRoot.nextTick() + 1L,
            java.util.OptionalLong.of(candidateRoot.nextTick()),
            candidateRoot.currentOpenContext(),
            candidateRoot.currentBaseSnapshot(),
            Optional.of(fixture.dayOne().liquiditySnapshot()),
            candidateRoot.currentImpactState(),
            candidateRoot.currentLiquidityDayState(),
            candidateRoot.lastClosedDaySummary(),
            candidateRoot.idempotencyIndex());
    CommitResponseRepository repository =
        new CommitResponseRepository(fixture.closedRoot(), wrongRoot);
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository,
            new MutableClock(fixture.dayTwoInput()),
            new MutablePolicyRegistry(fixture.policy()),
            new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertRejected(
        result, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, wrongRoot.rootSequence());
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void crossDayOpenCommitsDayPlusOneAfterASeededClosedRoot() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(fixture.closedRoot()));
    MutableClock clock = new MutableClock(fixture.dayTwoInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(fixture.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(fixture.dayTwoCommand());

    assertEquals(
        OfflineMarketCommandStatusV1.COMMITTED, result.status(), result.reasonCode().toString());
    assertEquals(fixture.dayTwoRequest().candidate().receipt(), result.receipt().get());
    OfflineMarketRootV1 committedRoot = repository.delegate.load().get();
    assertEquals(fixture.closedRoot().currentDayId() + 1L, committedRoot.currentDayId());
    assertEquals(fixture.closedRoot().rootSequence() + 1L, committedRoot.rootSequence());
    assertEquals(fixture.closedRoot().rootSequence(), committedRoot.previousRootSequence());
    assertEquals(
        fixture.closedRoot().rootHash().value(), committedRoot.previousRootHash().get().value());
    assertEquals(fixture.closedRoot().lastClosedDaySummary(), committedRoot.lastClosedDaySummary());
    List<OfflineMarketIdempotencyEntryV1> previousEntries =
        fixture.closedRoot().idempotencyIndex().entries();
    List<OfflineMarketIdempotencyEntryV1> committedEntries =
        committedRoot.idempotencyIndex().entries();
    assertTrue(committedEntries.size() == previousEntries.size() + 1);
    for (int position = 0; position < previousEntries.size(); position++) {
      assertEquals(previousEntries.get(position), committedEntries.get(position));
    }
    assertEquals(committedRoot.rootSequence(), result.observedRootSequence());
    assertEquals(committedRoot.rootHash().value(), result.observedRootHash().get().value());
    assertEquals(OfflineMarketPhaseV1.DAY_OPEN, result.observedRootPhase().get());
    assertEquals(1, clock.reads);
    assertEquals(1, policyRegistry.calls);
    assertEquals(1, repository.publishCalls);
  }

  @Test
  void crossDayOpenRejectsWrongPreviousSummaryWithoutPublishing() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();

    assertCrossDayRejected(
        fixture,
        fixture.commandWithPreviousSummary(repeat('a')),
        OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH);
  }

  @Test
  void crossDayOpenRejectsWrongPreviousBaseWithoutPublishing() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();

    assertCrossDayRejected(
        fixture,
        fixture.commandWithPreviousBase(repeat('b')),
        OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH);
  }

  @Test
  void crossDayOpenRejectsNonConsecutiveDayWithoutPublishing() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();

    assertCrossDayRejected(
        fixture,
        fixture.commandWithDayId(fixture.dayTwo() + 1L),
        OfflineMarketReasonCodeV1.DAY_SEQUENCE_GAP);
  }

  @Test
  void crossDayOpenRejectsWrongPreviousRootReferenceWithoutPublishing() {
    OfflineMarketClosedDayFixture fixture = OfflineMarketClosedDayFixture.create();

    assertCrossDayRejected(
        fixture,
        fixture.commandWithExpectedRootHash(repeat('c')),
        OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT);
  }

  @Test
  void nullCommandReturnsStableRejectionWithoutReadingPorts() {
    Fixture fixture = new Fixture();

    OfflineMarketCommandResultV1 result = fixture.coordinator.openDay(null);

    assertRejected(result, OfflineMarketReasonCodeV1.INVALID_FIELD, -1L);
    assertEquals(0, fixture.repository.loadCalls);
    assertEquals(0, fixture.clock.reads);
    assertEquals(0, fixture.policyRegistry.calls);
    assertEquals(0, fixture.repository.publishCalls);
  }

  @Test
  void commandResultHasExactlyTheSevenContractFields() {
    Set<String> fieldNames = new HashSet<String>();
    for (Field field : OfflineMarketCommandResultV1.class.getDeclaredFields()) {
      fieldNames.add(field.getName());
    }

    assertEquals(
        new HashSet<String>(
            Arrays.asList(
                "status",
                "commandKind",
                "receipt",
                "observedRootSequence",
                "observedRootHash",
                "observedRootPhase",
                "reasonCode")),
        fieldNames);
  }

  private static void assertRejected(
      OfflineMarketCommandResultV1 result,
      OfflineMarketReasonCodeV1 reasonCode,
      long observedSequence) {
    assertEquals(OfflineMarketCommandStatusV1.REJECTED, result.status());
    assertFalse(result.receipt().isPresent());
    assertEquals(reasonCode, result.reasonCode().get(), result.reasonCode().toString());
    assertEquals(observedSequence, result.observedRootSequence());
  }

  private static void assertTickRejectedWithoutPublish(
      OfflineMarketOpenGraphFixture graph,
      OfflineMarketTickInputV1 input,
      String commandId,
      OfflineMarketReasonCodeV1 reasonCode) {
    OfflineMarketTickCommandV1 command = tickCommand(input, graph.root(), commandId);
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(graph.root()));
    MutableClock clock = new MutableClock(input);
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.processTick(command);

    assertRejected(result, reasonCode, graph.root().rootSequence());
    assertEquals(graph.root(), repository.delegate.load().get());
    assertEquals(0, repository.publishCalls);
    assertEquals(1, clock.reads);
    assertEquals(0, policyRegistry.calls);
  }

  private static void assertCrossDayRejected(
      OfflineMarketClosedDayFixture fixture,
      OfflineMarketDayOpenCommandV1 command,
      OfflineMarketReasonCodeV1 reasonCode) {
    CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository(fixture.closedRoot()));
    MutableClock clock = new MutableClock(command.openDayInput());
    MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(fixture.policy());
    OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());

    OfflineMarketCommandResultV1 result = coordinator.openDay(command);

    assertRejected(result, reasonCode, fixture.closedRoot().rootSequence());
    assertEquals(0, repository.publishCalls);
    assertEquals(fixture.closedRoot(), repository.delegate.load().get());
  }

  private static String repeat(char value) {
    StringBuilder text = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      text.append(value);
    }
    return text.toString();
  }

  private static Stream<Arguments> closeSummaryMutations() {
    return Stream.of(
        Arguments.of(
            SummaryField.SUMMARY_SEQUENCE, OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH),
        Arguments.of(SummaryField.DAY_ID, OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH),
        Arguments.of(
            SummaryField.DAY_OPEN_ROOT_SEQUENCE,
            OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH),
        Arguments.of(
            SummaryField.DAY_CLOSE_ROOT_SEQUENCE,
            OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH),
        Arguments.of(
            SummaryField.PREVIOUS_SUMMARY_HASH,
            OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH),
        Arguments.of(
            SummaryField.OPENING_BASE_SNAPSHOT_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.CLOSING_BASE_SNAPSHOT_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.OPENING_IMPACT_STATE_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.CLOSING_IMPACT_STATE_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.FINAL_LIQUIDITY_SNAPSHOT_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.CLOSING_LIQUIDITY_DAY_STATE_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.FIXTURE_PROVENANCE_HASH,
            OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH),
        Arguments.of(
            SummaryField.TICK_POLICY_HASH, OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH));
  }

  private static OfflineMarketDaySummaryV1 mutateSummary(
      OfflineMarketDaySummaryV1 value, SummaryField field) throws Exception {
    if (field == SummaryField.SUMMARY_SEQUENCE) {
      setObjectField(value, "summarySequence", value.summarySequence() + 1L);
      return value;
    }
    if (field == SummaryField.PREVIOUS_SUMMARY_HASH) {
      setObjectField(value, "previousSummaryHash", Optional.of(new HashRefV1(repeat('f'))));
      return value;
    }
    long summarySequence = value.summarySequence();
    long dayId = value.dayId();
    long dayOpenRootSequence = value.dayOpenRootSequence();
    long dayCloseRootSequence = value.dayCloseRootSequence();
    NonGenesisHashRefV1 openingBaseSnapshotHash = value.openingBaseSnapshotHash();
    NonGenesisHashRefV1 closingBaseSnapshotHash = value.closingBaseSnapshotHash();
    NonGenesisHashRefV1 openingImpactStateHash = value.openingImpactStateHash();
    NonGenesisHashRefV1 closingImpactStateHash = value.closingImpactStateHash();
    NonGenesisHashRefV1 finalLiquiditySnapshotHash = value.finalLiquiditySnapshotHash();
    NonGenesisHashRefV1 closingLiquidityDayStateHash = value.closingLiquidityDayStateHash();
    Optional<HashRefV1> previousSummaryHash = value.previousSummaryHash();
    NonGenesisHashRefV1 fixtureProvenanceHash = value.fixtureProvenanceHash();
    NonGenesisHashRefV1 tickPolicyHash = value.tickPolicyHash();
    NonGenesisHashRefV1 replacement = new NonGenesisHashRefV1(repeat('f'));

    switch (field) {
      case SUMMARY_SEQUENCE:
      case PREVIOUS_SUMMARY_HASH:
        throw new IllegalArgumentException("reflective summary mutation not handled");
      case DAY_ID:
        dayId++;
        break;
      case DAY_OPEN_ROOT_SEQUENCE:
        dayOpenRootSequence++;
        break;
      case DAY_CLOSE_ROOT_SEQUENCE:
        dayCloseRootSequence++;
        break;
      case OPENING_BASE_SNAPSHOT_HASH:
        openingBaseSnapshotHash = replacement;
        break;
      case CLOSING_BASE_SNAPSHOT_HASH:
        closingBaseSnapshotHash = replacement;
        break;
      case OPENING_IMPACT_STATE_HASH:
        openingImpactStateHash = replacement;
        break;
      case CLOSING_IMPACT_STATE_HASH:
        closingImpactStateHash = replacement;
        break;
      case FINAL_LIQUIDITY_SNAPSHOT_HASH:
        finalLiquiditySnapshotHash = replacement;
        break;
      case CLOSING_LIQUIDITY_DAY_STATE_HASH:
        closingLiquidityDayStateHash = replacement;
        break;
      case FIXTURE_PROVENANCE_HASH:
        fixtureProvenanceHash = replacement;
        break;
      case TICK_POLICY_HASH:
        tickPolicyHash = replacement;
        break;
      default:
        throw new IllegalArgumentException("unsupported summary field");
    }
    return OfflineMarketDaySummaryV1.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        summarySequence,
        value.generationId(),
        dayId,
        dayOpenRootSequence,
        dayCloseRootSequence,
        value.openContextHash(),
        value.participantOpenInputHash(),
        openingBaseSnapshotHash,
        closingBaseSnapshotHash,
        openingImpactStateHash,
        closingImpactStateHash,
        finalLiquiditySnapshotHash,
        closingLiquidityDayStateHash,
        previousSummaryHash,
        fixtureProvenanceHash,
        tickPolicyHash);
  }

  private static void corruptStoredHash(Object target, String fieldName) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, new NonGenesisHashRefV1(repeat('f')));
  }

  private static void setObjectField(Object target, String fieldName, Object value)
      throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  private static OfflineMarketRootV1 tickRoot(OfflineMarketOpenGraphFixture graph) {
    return new OfflineMarketCandidateFactory()
        .createTickPublishRequest(graph.tickCommand(), graph.root())
        .candidate()
        .root();
  }

  private static OfflineMarketDayCloseCommandV1 closeCommand(
      OfflineMarketOpenGraphFixture graph, OfflineMarketRootV1 expectedRoot, String commandId) {
    return closeCommand(graph.closeInput(), expectedRoot, commandId);
  }

  private static OfflineMarketDayCloseCommandV1 closeCommand(
      OfflineMarketDayCloseInputV1 input, OfflineMarketRootV1 expectedRoot, String commandId) {
    return OfflineMarketDayCloseCommandV1.create(
        SCHEMA,
        CANONICAL,
        commandId,
        expectedRoot.rootSequence(),
        Optional.of(new HashRefV1(expectedRoot.rootHash().value())),
        input.eventTick(),
        input);
  }

  private static OfflineMarketDayCloseInputV1 closeInputWithSummary(
      OfflineMarketDayCloseInputV1 input, OfflineMarketDaySummaryV1 summary) {
    return OfflineMarketDayCloseInputV1.create(
        input.schemaVersion(),
        input.canonicalEncodingVersion(),
        input.generationId(),
        input.dayId(),
        input.eventTick(),
        input.openContextHash(),
        input.identityProjectionHash(),
        input.policyHash(),
        input.fixtureProvenanceHash(),
        input.expectedDayStateHash(),
        input.expectedLastSnapshotHash(),
        summary);
  }

  private static OfflineMarketRootV1 closedRoot(OfflineMarketOpenGraphFixture graph) {
    OfflineMarketRootV1 tickRoot = tickRoot(graph);
    OfflineMarketDayCloseCommandV1 command =
        closeCommand(graph, tickRoot, graph.closeCommand().commandId());
    return new OfflineMarketCandidateFactory()
        .createClosePublishRequest(command, tickRoot)
        .candidate()
        .root();
  }

  private static OfflineMarketTickCommandV1 tickCommand(
      OfflineMarketTickInputV1 input, OfflineMarketRootV1 expectedRoot, String commandId) {
    return OfflineMarketTickCommandV1.create(
        SCHEMA,
        CANONICAL,
        commandId,
        expectedRoot.rootSequence(),
        Optional.of(new HashRefV1(expectedRoot.rootHash().value())),
        input);
  }

  private static OfflineMarketTickInputV1 tickInput(
      OfflineMarketRootV1 root,
      long tick,
      MarketBaseSnapshot base,
      ParticipantLiquidityInput participant,
      LiquiditySnapshot snapshot,
      ImpactState impact,
      LiquidityDayState dayState) {
    return OfflineMarketTickInputV1.create(
        SCHEMA,
        CANONICAL,
        root.generationId(),
        root.currentDayId(),
        tick,
        root.currentOpenContext().openContextHash(),
        root.currentOpenContext().identityProjection().projectionHash(),
        root.currentOpenContext().tickPolicy().policyHash(),
        root.currentOpenContext().fixtureProvenance().provenanceHash(),
        base,
        participant,
        snapshot,
        impact,
        dayState);
  }

  private static ParticipantLiquidityInput participantWithSeed(
      ParticipantLiquidityInput value, long seed) {
    return ParticipantLiquidityInput.create(
        value.schemaVersion(),
        value.inputId(),
        value.openInputId(),
        value.openInputHash(),
        value.instrumentId(),
        value.dayId(),
        value.tick(),
        value.generationId(),
        seed,
        value.configHash(),
        value.participantPolicyVersion(),
        value.instrumentStateVersion(),
        value.participantStateHash(),
        value.marketBaseSnapshotHash(),
        value.previousLiquiditySnapshotHash(),
        value.taskSetHash(),
        value.canonicalEncodingVersion(),
        value.retailFlowPpm(),
        value.institutionFlowPpm(),
        value.factionFlowPpm(),
        value.retailParticipationPpm(),
        value.institutionParticipationPpm(),
        value.factionParticipationPpm(),
        value.borrowSupplyHintUnits(),
        value.flowPressureBps(),
        value.attentionPpm(),
        value.liquidityStressPpm(),
        value.dataQuality());
  }

  private static ParticipantLiquidityInput participantAtTick(
      ParticipantLiquidityInput value,
      long tick,
      String marketBaseSnapshotHash,
      String previousLiquiditySnapshotHash) {
    return ParticipantLiquidityInput.create(
        value.schemaVersion(),
        value.inputId(),
        value.openInputId(),
        value.openInputHash(),
        value.instrumentId(),
        value.dayId(),
        tick,
        value.generationId(),
        value.seed(),
        value.configHash(),
        value.participantPolicyVersion(),
        value.instrumentStateVersion(),
        value.participantStateHash(),
        marketBaseSnapshotHash,
        previousLiquiditySnapshotHash,
        value.taskSetHash(),
        value.canonicalEncodingVersion(),
        value.retailFlowPpm(),
        value.institutionFlowPpm(),
        value.factionFlowPpm(),
        value.retailParticipationPpm(),
        value.institutionParticipationPpm(),
        value.factionParticipationPpm(),
        value.borrowSupplyHintUnits(),
        value.flowPressureBps(),
        value.attentionPpm(),
        value.liquidityStressPpm(),
        value.dataQuality());
  }

  private static LiquiditySnapshot snapshotAtTick(
      LiquiditySnapshot value,
      long tick,
      String marketBaseSnapshotHash,
      String participantLiquidityInputId,
      String participantLiquidityInputHash) {
    return LiquiditySnapshot.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        tick,
        value.dayId(),
        value.generationId(),
        value.cleanMark(),
        value.bid(),
        value.ask(),
        value.spreadBps(),
        value.effectiveSpreadBps(),
        value.lotSizeUnits(),
        value.baseVolumeAtOpen(),
        value.tickBudget(),
        value.dailyPlayerBudget(),
        value.dailyPlayerConsumed(),
        value.permanentImpact(),
        value.temporaryImpactCapBps(),
        value.permanentImpactCapBps(),
        value.inventoryPressureBps(),
        value.inventoryPressureCapBps(),
        value.impactStateVersion(),
        value.impactStateHash(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        marketBaseSnapshotHash,
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        participantLiquidityInputId,
        participantLiquidityInputHash,
        value.stateVersion());
  }

  private static LiquidityDayState dayStateWithConsumption(
      LiquidityDayState value, long dailyConsumed, long tickConsumed, long lastCommittedFillSeq) {
    return LiquidityDayState.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.dayId(),
        value.generationId(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        value.baseVolumeAtOpen(),
        value.ticksPerDay(),
        value.tickAllocationPolicyVersion(),
        value.tickAllocationPolicyHash(),
        value.tickCumulativeBudget(),
        value.tickBudget(),
        value.tickAllocationCurveHash(),
        value.effectivePlayerParticipationPpm(),
        value.dailyPlayerBudget(),
        Quantity.ofUnits(dailyConsumed),
        java.util.Collections.singletonList(Quantity.ofUnits(tickConsumed)),
        value.tickCursor(),
        lastCommittedFillSeq,
        value.stateVersion() + 1L);
  }

  private static LiquidityDayState dayStateWithTwoTicks(LiquidityDayState value) {
    return LiquidityDayState.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.dayId(),
        value.generationId(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        value.baseVolumeAtOpen(),
        2,
        value.tickAllocationPolicyVersion(),
        value.tickAllocationPolicyHash(),
        Arrays.asList(value.dailyPlayerBudget(), value.dailyPlayerBudget()),
        Arrays.asList(value.dailyPlayerBudget(), Quantity.ofUnits(0L)),
        value.tickAllocationCurveHash(),
        value.effectivePlayerParticipationPpm(),
        value.dailyPlayerBudget(),
        Quantity.ofUnits(0L),
        Arrays.asList(Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
        1L,
        0L,
        value.stateVersion() + 1L);
  }

  private static LiquidityDayState dayStateAtCursor(
      LiquidityDayState value, long tickCursor, long stateVersion) {
    return LiquidityDayState.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.dayId(),
        value.generationId(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        value.baseVolumeAtOpen(),
        value.ticksPerDay(),
        value.tickAllocationPolicyVersion(),
        value.tickAllocationPolicyHash(),
        value.tickCumulativeBudget(),
        value.tickBudget(),
        value.tickAllocationCurveHash(),
        value.effectivePlayerParticipationPpm(),
        value.dailyPlayerBudget(),
        value.dailyPlayerConsumed(),
        value.tickConsumed(),
        tickCursor,
        value.lastCommittedFillSeq(),
        stateVersion);
  }

  private static ImpactState impactWithLastFill(ImpactState value, long lastFillSeq) {
    return ImpactState.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.permanentImpact(),
        value.permanentImpactCapBps(),
        value.inventoryPressureBps(),
        value.inventoryPressureCapBps(),
        value.lastPressureInputHash(),
        value.lastPressureFillId(),
        value.lastDecayTick(),
        lastFillSeq,
        value.mathAlgorithmVersion(),
        value.stateVersion());
  }

  private static ImpactState impactWithPressureMarkers(ImpactState value) {
    return ImpactState.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.permanentImpact(),
        value.permanentImpactCapBps(),
        value.inventoryPressureBps(),
        value.inventoryPressureCapBps(),
        Optional.of(repeat('a')),
        Optional.of("offline.pressure.fill"),
        value.lastDecayTick(),
        value.lastFillSeq(),
        value.mathAlgorithmVersion(),
        value.stateVersion());
  }

  private static LiquiditySnapshot snapshotWithDailyConsumed(
      LiquiditySnapshot value, long dailyConsumed) {
    return LiquiditySnapshot.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.tick(),
        value.dayId(),
        value.generationId(),
        value.cleanMark(),
        value.bid(),
        value.ask(),
        value.spreadBps(),
        value.effectiveSpreadBps(),
        value.lotSizeUnits(),
        value.baseVolumeAtOpen(),
        value.tickBudget(),
        value.dailyPlayerBudget(),
        Quantity.ofUnits(dailyConsumed),
        value.permanentImpact(),
        value.temporaryImpactCapBps(),
        value.permanentImpactCapBps(),
        value.inventoryPressureBps(),
        value.inventoryPressureCapBps(),
        value.impactStateVersion(),
        value.impactStateHash(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        value.marketBaseSnapshotHash(),
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        value.participantLiquidityInputId(),
        value.participantLiquidityInputHash(),
        value.stateVersion());
  }

  private static LiquiditySnapshot snapshotWithCleanMark(LiquiditySnapshot value, Price cleanMark) {
    return LiquiditySnapshot.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.tick(),
        value.dayId(),
        value.generationId(),
        cleanMark,
        value.bid(),
        value.ask(),
        value.spreadBps(),
        value.effectiveSpreadBps(),
        value.lotSizeUnits(),
        value.baseVolumeAtOpen(),
        value.tickBudget(),
        value.dailyPlayerBudget(),
        value.dailyPlayerConsumed(),
        value.permanentImpact(),
        value.temporaryImpactCapBps(),
        value.permanentImpactCapBps(),
        value.inventoryPressureBps(),
        value.inventoryPressureCapBps(),
        value.impactStateVersion(),
        value.impactStateHash(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        value.marketBaseSnapshotHash(),
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        value.participantLiquidityInputId(),
        value.participantLiquidityInputHash(),
        value.stateVersion());
  }

  private static LiquiditySnapshot snapshotWithImpactState(
      LiquiditySnapshot value, ImpactState impact) {
    return LiquiditySnapshot.create(
        value.schemaVersion(),
        value.canonicalEncodingVersion(),
        value.instrumentId(),
        value.tick(),
        value.dayId(),
        value.generationId(),
        value.cleanMark(),
        value.bid(),
        value.ask(),
        value.spreadBps(),
        value.effectiveSpreadBps(),
        value.lotSizeUnits(),
        value.baseVolumeAtOpen(),
        value.tickBudget(),
        value.dailyPlayerBudget(),
        value.dailyPlayerConsumed(),
        impact.permanentImpact(),
        value.temporaryImpactCapBps(),
        impact.permanentImpactCapBps(),
        impact.inventoryPressureBps(),
        impact.inventoryPressureCapBps(),
        impact.stateVersion(),
        impact.impactStateHash(),
        value.liquidityPolicyVersion(),
        value.liquidityPolicyHash(),
        value.marketBaseSnapshotHash(),
        value.participantOpenInputId(),
        value.participantOpenInputHash(),
        value.participantLiquidityInputId(),
        value.participantLiquidityInputHash(),
        value.stateVersion());
  }

  private static LiquiditySnapshot snapshotForTick(
      OfflineMarketRootV1 root,
      MarketBaseSnapshot base,
      ParticipantLiquidityInput participant,
      LiquiditySnapshot template,
      ImpactState impact) {
    return LiquiditySnapshot.create(
        SCHEMA,
        CANONICAL,
        base.instrumentId(),
        0L,
        root.currentDayId(),
        root.generationId(),
        base.cleanMark(),
        template.bid(),
        template.ask(),
        template.spreadBps(),
        template.effectiveSpreadBps(),
        template.lotSizeUnits(),
        template.baseVolumeAtOpen(),
        template.tickBudget(),
        template.dailyPlayerBudget(),
        template.dailyPlayerConsumed(),
        impact.permanentImpact(),
        template.temporaryImpactCapBps(),
        impact.permanentImpactCapBps(),
        impact.inventoryPressureBps(),
        impact.inventoryPressureCapBps(),
        impact.stateVersion(),
        impact.impactStateHash(),
        template.liquidityPolicyVersion(),
        template.liquidityPolicyHash(),
        base.marketBaseSnapshotHash(),
        root.currentOpenContext().participantOpenInput().inputId(),
        root.currentOpenContext().participantOpenInput().inputHash(),
        participant.inputId(),
        participant.inputHash(),
        template.stateVersion());
  }

  private static MarketBaseSnapshot baseWithCleanMark(MarketBaseSnapshot value, Price cleanMark) {
    return MarketBaseSnapshot.create(
        value.instrumentId(),
        value.instrumentSpecHash(),
        value.dayId(),
        value.tick(),
        value.generationId(),
        cleanMark,
        value.volatilityState(),
        value.eventTags(),
        value.instrumentAvailability(),
        value.marketBaseSnapshotHash());
  }

  private static OfflineMarketRootV1 rootWithDayState(
      OfflineMarketRootV1 source, LiquidityDayState dayState, long nextTick) {
    return OfflineMarketRootV1.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        source.rootSequence(),
        source.previousRootSequence(),
        source.previousRootHash(),
        source.phase(),
        source.generationId(),
        source.currentDayId(),
        nextTick,
        source.lastProcessedTick(),
        source.currentOpenContext(),
        source.currentBaseSnapshot(),
        source.currentLiquiditySnapshot(),
        source.currentImpactState(),
        dayState,
        source.lastClosedDaySummary(),
        source.idempotencyIndex());
  }

  private static OfflineMarketRootV1 rootWithIndex(
      OfflineMarketRootV1 source, OfflineMarketIdempotencyIndexV1 index) {
    return OfflineMarketRootV1.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        source.rootSequence(),
        source.previousRootSequence(),
        source.previousRootHash(),
        source.phase(),
        source.generationId(),
        source.currentDayId(),
        source.nextTick(),
        source.lastProcessedTick(),
        source.currentOpenContext(),
        source.currentBaseSnapshot(),
        source.currentLiquiditySnapshot(),
        source.currentImpactState(),
        source.currentLiquidityDayState(),
        source.lastClosedDaySummary(),
        index);
  }

  private static OfflineMarketRootV1 rootWithImpact(
      OfflineMarketRootV1 source, ImpactState impact) {
    return OfflineMarketRootV1.create(
        source.schemaVersion(),
        source.canonicalEncodingVersion(),
        source.rootSequence(),
        source.previousRootSequence(),
        source.previousRootHash(),
        source.phase(),
        source.generationId(),
        source.currentDayId(),
        source.nextTick(),
        source.lastProcessedTick(),
        source.currentOpenContext(),
        source.currentBaseSnapshot(),
        source.currentLiquiditySnapshot(),
        impact,
        source.currentLiquidityDayState(),
        source.lastClosedDaySummary(),
        source.idempotencyIndex());
  }

  private static OfflineMarketTickInputV1 crossDayFirstTickInput(
      OfflineMarketClosedDayFixture fixture, OfflineMarketRootV1 dayTwoRoot) {
    OfflineMarketDayOpenInputV1 dayTwoInput = fixture.dayTwoInput();
    ParticipantOpenInput openInput = dayTwoInput.participantOpenInput();
    OfflineMarketTickInputV1 template = fixture.dayOne().tickInput();
    String previousFinal =
        fixture.closedRoot().lastClosedDaySummary().get().finalLiquiditySnapshotHash().value();
    MarketBaseSnapshot base = dayTwoInput.openingBaseSnapshot();
    ParticipantLiquidityInput participant =
        ParticipantLiquidityInput.create(
            SCHEMA,
            "liquidity.input.alpha." + dayTwoInput.dayId() + ".0",
            openInput.inputId(),
            openInput.inputHash(),
            openInput.instrumentId(),
            openInput.dayId(),
            0L,
            openInput.generationId(),
            template.participantLiquidityInput().seed(),
            openInput.configHash(),
            openInput.participantPolicyVersion(),
            openInput.instrumentStateVersion(),
            openInput.participantStateHash(),
            base.marketBaseSnapshotHash(),
            previousFinal,
            template.participantLiquidityInput().taskSetHash(),
            CANONICAL,
            template.participantLiquidityInput().retailFlowPpm(),
            template.participantLiquidityInput().institutionFlowPpm(),
            template.participantLiquidityInput().factionFlowPpm(),
            template.participantLiquidityInput().retailParticipationPpm(),
            template.participantLiquidityInput().institutionParticipationPpm(),
            template.participantLiquidityInput().factionParticipationPpm(),
            template.participantLiquidityInput().borrowSupplyHintUnits(),
            template.participantLiquidityInput().flowPressureBps(),
            template.participantLiquidityInput().attentionPpm(),
            template.participantLiquidityInput().liquidityStressPpm(),
            template.participantLiquidityInput().dataQuality());
    LiquidityDayState dayState = dayStateAtCursor(dayTwoInput.liquidityDayState(), 1L, 2L);
    LiquiditySnapshot snapshot =
        snapshotForTick(
            dayTwoRoot, base, participant, template.liquiditySnapshot(), template.impactState());
    return tickInput(dayTwoRoot, 0L, base, participant, snapshot, template.impactState(), dayState);
  }

  private static final class Fixture {
    private final OfflineMarketOpenGraphFixture graph = OfflineMarketOpenGraphFixture.openDayOne();
    private final CountingRepository repository =
        new CountingRepository(new InMemoryOfflineMarketRootRepository());
    private final MutableClock clock = new MutableClock(graph.openDayInput());
    private final MutablePolicyRegistry policyRegistry = new MutablePolicyRegistry(graph.policy());
    private final OfflineMarketTickCoordinator coordinator =
        new OfflineMarketTickCoordinator(
            repository, clock, policyRegistry, new OfflineMarketDagIntegrityVerifier());
  }

  private enum SummaryField {
    SUMMARY_SEQUENCE,
    DAY_ID,
    DAY_OPEN_ROOT_SEQUENCE,
    DAY_CLOSE_ROOT_SEQUENCE,
    PREVIOUS_SUMMARY_HASH,
    OPENING_BASE_SNAPSHOT_HASH,
    CLOSING_BASE_SNAPSHOT_HASH,
    OPENING_IMPACT_STATE_HASH,
    CLOSING_IMPACT_STATE_HASH,
    FINAL_LIQUIDITY_SNAPSHOT_HASH,
    CLOSING_LIQUIDITY_DAY_STATE_HASH,
    FIXTURE_PROVENANCE_HASH,
    TICK_POLICY_HASH
  }

  private static final class CountingRepository implements OfflineMarketRootRepositoryPort {
    private final OfflineMarketRootRepositoryPort delegate;
    private int loadCalls;
    private int publishCalls;
    private OfflineMarketRootPublishRequestV1 lastPublishedRequest;

    private CountingRepository(OfflineMarketRootRepositoryPort delegate) {
      this.delegate = delegate;
    }

    @Override
    public Optional<OfflineMarketRootV1> load() {
      loadCalls++;
      return delegate.load();
    }

    @Override
    public OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request) {
      publishCalls++;
      lastPublishedRequest = request;
      return delegate.publish(request);
    }
  }

  private static final class RejectingRepository implements OfflineMarketRootRepositoryPort {
    private int publishCalls;

    @Override
    public Optional<OfflineMarketRootV1> load() {
      return Optional.empty();
    }

    @Override
    public OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request) {
      publishCalls++;
      return new OfflineMarketRootPublishResultV1(
          OfflineMarketRootPublishStatusV1.REJECTED,
          Optional.<OfflineMarketCommandReceiptV1>empty(),
          Optional.of(OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT));
    }
  }

  private static final class ConcurrentReplayRepository implements OfflineMarketRootRepositoryPort {
    private final OfflineMarketRootV1 initialRoot;
    private final OfflineMarketRootV1 committedRoot;
    private final org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1
        committedCandidate;
    private boolean committed;
    private int publishCalls;

    private ConcurrentReplayRepository(
        OfflineMarketRootV1 initialRoot,
        OfflineMarketRootV1 committedRoot,
        org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1
            committedCandidate) {
      this.initialRoot = initialRoot;
      this.committedRoot = committedRoot;
      this.committedCandidate = committedCandidate;
    }

    @Override
    public Optional<OfflineMarketRootV1> load() {
      return Optional.ofNullable(committed ? committedRoot : initialRoot);
    }

    @Override
    public OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request) {
      assertEquals(committedCandidate, request.candidate());
      publishCalls++;
      committed = true;
      return new OfflineMarketRootPublishResultV1(
          OfflineMarketRootPublishStatusV1.REPLAYED,
          Optional.of(committedCandidate.receipt()),
          Optional.<OfflineMarketReasonCodeV1>empty());
    }
  }

  private static final class CommitResponseRepository implements OfflineMarketRootRepositoryPort {
    private OfflineMarketRootV1 currentRoot;
    private final OfflineMarketRootV1 replacementRoot;
    private int publishCalls;

    private CommitResponseRepository(
        OfflineMarketRootV1 initialRoot, OfflineMarketRootV1 replacementRoot) {
      this.currentRoot = initialRoot;
      this.replacementRoot = replacementRoot;
    }

    @Override
    public Optional<OfflineMarketRootV1> load() {
      return Optional.ofNullable(currentRoot);
    }

    @Override
    public OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request) {
      publishCalls++;
      currentRoot = replacementRoot;
      return new OfflineMarketRootPublishResultV1(
          OfflineMarketRootPublishStatusV1.COMMITTED,
          Optional.of(request.candidate().receipt()),
          Optional.<OfflineMarketReasonCodeV1>empty());
    }
  }

  private static final class BrokenReplayRepository implements OfflineMarketRootRepositoryPort {
    private OfflineMarketRootV1 currentRoot;
    private int publishCalls;

    private BrokenReplayRepository(OfflineMarketRootV1 initialRoot) {
      this.currentRoot = initialRoot;
    }

    @Override
    public Optional<OfflineMarketRootV1> load() {
      return Optional.ofNullable(currentRoot);
    }

    @Override
    public OfflineMarketRootPublishResultV1 publish(OfflineMarketRootPublishRequestV1 request) {
      publishCalls++;
      currentRoot = null;
      return new OfflineMarketRootPublishResultV1(
          OfflineMarketRootPublishStatusV1.REPLAYED,
          Optional.of(request.candidate().receipt()),
          Optional.<OfflineMarketReasonCodeV1>empty());
    }
  }

  private static final class MutableClock implements OfflineMarketClockPort {
    private OfflineMarketClockReadingV1 reading;
    private int reads;

    private MutableClock(OfflineMarketDayOpenInputV1 input) {
      this.reading =
          OfflineMarketClockReadingV1.create(
              input.schemaVersion(), input.canonicalEncodingVersion(), input.dayId(), 0L, 1L);
    }

    private MutableClock(OfflineMarketTickInputV1 input) {
      this.reading =
          OfflineMarketClockReadingV1.create(
              input.schemaVersion(),
              input.canonicalEncodingVersion(),
              input.dayId(),
              input.tick(),
              1L);
    }

    private MutableClock(OfflineMarketDayCloseInputV1 input) {
      this.reading =
          OfflineMarketClockReadingV1.create(
              input.schemaVersion(),
              input.canonicalEncodingVersion(),
              input.dayId(),
              input.eventTick() + 1L,
              1L);
    }

    @Override
    public OfflineMarketClockReadingV1 read() {
      reads++;
      return reading;
    }
  }

  private static final class MutablePolicyRegistry implements OfflineTickPolicyRegistryPort {
    private OfflineTickPolicyLookupResultV1 result;
    private int calls;

    private MutablePolicyRegistry(
        org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1 policy) {
      this.result =
          new OfflineTickPolicyLookupResultV1(
              Optional.of(policy), Optional.<OfflineMarketReasonCodeV1>empty());
    }

    @Override
    public OfflineTickPolicyLookupResultV1 resolve(
        String policyId, long policyVersion, NonGenesisHashRefV1 fixtureProvenanceHash) {
      calls++;
      return result;
    }
  }
}
