/*
 * 职责：协调实施的第 2B 阶段线下市场命令。 协调器公开打开、有序勾选和关闭垂直路径。上面写着没有 文件系统、保存或 UI 状态并且不执行分类帐操作。它是一个单命令编排器 过度注入确定性端口和纯候选工厂。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 * 事务：离线 tick 按 generation/day/tick fence 推进；失败不得发布部分市场根或推进游标。
 */
package org.sectorbourse.modules.market.offlinecycle;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.offlinecycle.OfflineFixtureSourceKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketClockPort;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketClockReadingV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagVerificationResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDaySummaryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDerivedHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootRepositoryPort;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyLookupResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyRegistryPort;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/**
 * 协调实施的第 2B 阶段线下市场命令。
 *
 * <p>协调器公开打开、有序勾选和关闭垂直路径。上面写着没有 文件系统、保存或 UI 状态并且不执行分类帐操作。它是一个单命令编排器 过度注入确定性端口和纯候选工厂。
 */
public final class OfflineMarketTickCoordinator {
  private final OfflineMarketRootRepositoryPort repository;
  private final OfflineMarketClockPort clock;
  private final OfflineTickPolicyRegistryPort policyRegistry;
  private final OfflineMarketDagIntegrityVerifier dagVerifier;
  private final OfflineMarketCandidateFactory candidateFactory;

  /**
   * 在确定性离线端口和完整性验证上创建协调器。
   *
   * @param repository 单根发布存储库
   * @param clock 确定性离线时钟端口
   * @param policyRegistry 勾选策略注册表端口
   * @param dagVerifier 完整的候选完整性验证器
   * @throws NullPointerException 如果所需的依赖项是 {@code null}
   */
  public OfflineMarketTickCoordinator(
      OfflineMarketRootRepositoryPort repository,
      OfflineMarketClockPort clock,
      OfflineTickPolicyRegistryPort policyRegistry,
      OfflineMarketDagIntegrityVerifier dagVerifier) {
    this.repository = Objects.requireNonNull(repository, "repository");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.policyRegistry = Objects.requireNonNull(policyRegistry, "policyRegistry");
    this.dagVerifier = Objects.requireNonNull(dagVerifier, "dagVerifier");
    this.candidateFactory = new OfflineMarketCandidateFactory();
  }

  /**
   * 执行一个离线日开盘命令。
   *
   * <p>该方法验证命令，读取根一次，解决之前的重播或冲突 任何时钟或策略访问，验证预期根围栏，然后才读取 确定性时间和政策状态。被拒绝的命令永远不会调用存储库发布。
   *
   * @param command 日开盘命令，或 {@code null} 用于稳定拒绝
   * @return 具有权威观察根的不可变七字段命令结果
   */
  public OfflineMarketCommandResultV1 openDay(OfflineMarketDayOpenCommandV1 command) {
    if (command == null) {
      return rejected(
          OfflineMarketCommandKindV1.OPEN_DAY,
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          Optional.<OfflineMarketRootV1>empty());
    }
    OfflineMarketReasonCodeV1 validationFailure = validateCommand(command);
    Optional<OfflineMarketRootV1> observedRoot = repository.load();
    if (validationFailure != null) {
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, validationFailure, observedRoot);
    }

    CommandIdentity identity = deriveOpenIdentity(command);
    OfflineMarketRootV1 currentRoot = observedRoot.orElse(null);
    List<OfflineMarketIdempotencyEntryV1> entries = entriesOf(currentRoot);
    OfflineMarketCommandResultV1 replayOrConflict =
        resolveReplayOrConflict(
            identity, entries, observedRoot, OfflineMarketCommandKindV1.OPEN_DAY);
    if (replayOrConflict != null) {
      return replayOrConflict;
    }

    OfflineMarketReasonCodeV1 expectedRootFailure = validateExpectedRoot(command, currentRoot);
    if (expectedRootFailure != null) {
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, expectedRootFailure, observedRoot);
    }
    if (entries.size() >= OfflineMarketIdempotencyIndexV1.CAPACITY) {
      return rejected(
          OfflineMarketCommandKindV1.OPEN_DAY,
          OfflineMarketReasonCodeV1.IDEMPOTENCY_CAPACITY_EXHAUSTED,
          observedRoot);
    }

    OfflineMarketClockReadingV1 reading = clock.read();
    OfflineMarketReasonCodeV1 clockFailure = validateClock(command, reading);
    if (clockFailure != null) {
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, clockFailure, observedRoot);
    }

    OfflineMarketDayOpenInputV1 input = command.openDayInput();
    OfflineTickPolicyLookupResultV1 lookup =
        policyRegistry.resolve(
            input.requestedPolicyId(),
            input.requestedPolicyVersion(),
            input.fixtureProvenance().provenanceHash());
    if (lookup == null || !lookup.policy().isPresent()) {
      OfflineMarketReasonCodeV1 reason =
          lookup == null
              ? OfflineMarketReasonCodeV1.POLICY_NOT_FOUND
              : lookup.reasonCode().orElse(OfflineMarketReasonCodeV1.POLICY_NOT_FOUND);
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, reason, observedRoot);
    }
    OfflineTickPolicyV1 policy = lookup.policy().get();
    OfflineMarketReasonCodeV1 rootStateFailure = validateRootState(command, currentRoot);
    if (rootStateFailure != null) {
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, rootStateFailure, observedRoot);
    }
    OfflineMarketReasonCodeV1 compositionFailure =
        validateOpenComposition(input, policy, currentRoot);
    if (compositionFailure != null) {
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, compositionFailure, observedRoot);
    }

    long candidateRootSequence = currentRoot == null ? 0L : currentRoot.rootSequence() + 1L;
    OfflineMarketOpenContextV1 context =
        OfflineMarketOpenContextV1.create(
            input.schemaVersion(),
            input.canonicalEncodingVersion(),
            input.runId(),
            input.generationId(),
            input.dayId(),
            candidateRootSequence,
            input.instrumentSpec(),
            input.identityProjection(),
            input.participantOpenInput(),
            input.openingBaseSnapshot(),
            input.openingImpactState(),
            input.openingBaseSnapshot().instrumentAvailability(),
            policy,
            input.fixtureProvenance());
    OfflineMarketRootPublishRequestV1 request =
        candidateFactory.createOpenPublishRequest(command, policy, context, observedRoot);
    OfflineMarketDagVerificationResultV1 dagResult =
        dagVerifier.verifyOpenCandidate(request.candidate());
    if (dagResult == null || dagResult.status() != OfflineMarketDagStatusV1.VALID) {
      OfflineMarketReasonCodeV1 reason =
          dagResult == null || !dagResult.reasonCode().isPresent()
              ? OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE
              : dagResult.reasonCode().get();
      return rejected(OfflineMarketCommandKindV1.OPEN_DAY, reason, observedRoot);
    }

    return publishAndMap(request, observedRoot, OfflineMarketCommandKindV1.OPEN_DAY);
  }

  /**
   * 执行一个已订购的离线市场报价。
   *
   * <p>命令和输入在一次根加载之前进行验证。重播和冲突解决 在预期根、阶段、时钟和业务连续性检查之前进行。保留的开口 政策再也没有得到解决。
   *
   * @param command 刻度命令，或 {@code null} 以获得稳定的拒绝
   * @return 具有权威观察根的不可变命令结果
   */
  public OfflineMarketCommandResultV1 processTick(OfflineMarketTickCommandV1 command) {
    if (command == null) {
      return rejected(
          OfflineMarketCommandKindV1.PROCESS_TICK,
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          Optional.<OfflineMarketRootV1>empty());
    }
    OfflineMarketReasonCodeV1 validationFailure = validateTickCommand(command);
    Optional<OfflineMarketRootV1> observedRoot = repository.load();
    if (validationFailure != null) {
      return rejected(OfflineMarketCommandKindV1.PROCESS_TICK, validationFailure, observedRoot);
    }
    CommandIdentity identity = deriveTickIdentity(command);
    OfflineMarketRootV1 currentRoot = observedRoot.orElse(null);
    List<OfflineMarketIdempotencyEntryV1> entries = entriesOf(currentRoot);
    OfflineMarketCommandResultV1 replayOrConflict =
        resolveReplayOrConflict(
            identity, entries, observedRoot, OfflineMarketCommandKindV1.PROCESS_TICK);
    if (replayOrConflict != null) {
      return replayOrConflict;
    }
    OfflineMarketReasonCodeV1 expectedRootFailure =
        validateExpectedRoot(
            command.expectedRootSequence(), command.expectedRootHash(), currentRoot);
    if (expectedRootFailure != null) {
      return rejected(OfflineMarketCommandKindV1.PROCESS_TICK, expectedRootFailure, observedRoot);
    }
    if (entries.size() >= OfflineMarketIdempotencyIndexV1.CAPACITY) {
      return rejected(
          OfflineMarketCommandKindV1.PROCESS_TICK,
          OfflineMarketReasonCodeV1.IDEMPOTENCY_CAPACITY_EXHAUSTED,
          observedRoot);
    }
    OfflineMarketReasonCodeV1 stateFailure = validateTickState(command, currentRoot);
    if (stateFailure != null) {
      return rejected(OfflineMarketCommandKindV1.PROCESS_TICK, stateFailure, observedRoot);
    }
    OfflineMarketClockReadingV1 reading = clock.read();
    OfflineMarketReasonCodeV1 clockFailure = validateClock(command, currentRoot, reading);
    if (clockFailure != null) {
      return rejected(OfflineMarketCommandKindV1.PROCESS_TICK, clockFailure, observedRoot);
    }
    OfflineMarketReasonCodeV1 compositionFailure = validateTickComposition(command, currentRoot);
    if (compositionFailure != null) {
      return rejected(OfflineMarketCommandKindV1.PROCESS_TICK, compositionFailure, observedRoot);
    }
    OfflineMarketRootPublishRequestV1 request;
    try {
      request = candidateFactory.createTickPublishRequest(command, currentRoot);
    } catch (IllegalArgumentException exception) {
      return rejected(
          OfflineMarketCommandKindV1.PROCESS_TICK,
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          observedRoot);
    }
    OfflineMarketDagVerificationResultV1 dagResult =
        dagVerifier.verifyTickCandidate(currentRoot, command.tickInput(), request.candidate());
    if (dagResult == null || dagResult.status() != OfflineMarketDagStatusV1.VALID) {
      OfflineMarketReasonCodeV1 reason =
          dagResult == null || !dagResult.reasonCode().isPresent()
              ? OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE
              : dagResult.reasonCode().get();
      return rejected(OfflineMarketCommandKindV1.PROCESS_TICK, reason, observedRoot);
    }
    return publishAndMap(request, observedRoot, OfflineMarketCommandKindV1.PROCESS_TICK);
  }

  /**
   * 执行一个离线市场日收盘。
   *
   * <p>命令和输入在一次根加载之前进行验证。重播和冲突解决 在预期根、相位/光标、时钟和摘要连续性检查之前进行。保留的开口 政策再也没有得到解决。
   *
   * @param command 日收盘命令，或 {@code null} 用于稳定拒绝
   * @return 具有权威观察根的不可变命令结果
   */
  public OfflineMarketCommandResultV1 closeDay(OfflineMarketDayCloseCommandV1 command) {
    if (command == null) {
      return rejected(
          OfflineMarketCommandKindV1.CLOSE_DAY,
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          Optional.<OfflineMarketRootV1>empty());
    }
    OfflineMarketReasonCodeV1 validationFailure = validateCloseCommand(command);
    Optional<OfflineMarketRootV1> observedRoot = repository.load();
    if (validationFailure != null) {
      return rejected(OfflineMarketCommandKindV1.CLOSE_DAY, validationFailure, observedRoot);
    }
    CommandIdentity identity = deriveCloseIdentity(command);
    OfflineMarketRootV1 currentRoot = observedRoot.orElse(null);
    List<OfflineMarketIdempotencyEntryV1> entries = entriesOf(currentRoot);
    OfflineMarketCommandResultV1 replayOrConflict =
        resolveReplayOrConflict(
            identity, entries, observedRoot, OfflineMarketCommandKindV1.CLOSE_DAY);
    if (replayOrConflict != null) {
      return replayOrConflict;
    }
    OfflineMarketReasonCodeV1 expectedRootFailure =
        validateExpectedRoot(
            command.expectedRootSequence(), command.expectedRootHash(), currentRoot);
    if (expectedRootFailure != null) {
      return rejected(OfflineMarketCommandKindV1.CLOSE_DAY, expectedRootFailure, observedRoot);
    }
    if (entries.size() >= OfflineMarketIdempotencyIndexV1.CAPACITY) {
      return rejected(
          OfflineMarketCommandKindV1.CLOSE_DAY,
          OfflineMarketReasonCodeV1.IDEMPOTENCY_CAPACITY_EXHAUSTED,
          observedRoot);
    }
    OfflineMarketReasonCodeV1 stateFailure = validateCloseState(command, currentRoot);
    if (stateFailure != null) {
      return rejected(OfflineMarketCommandKindV1.CLOSE_DAY, stateFailure, observedRoot);
    }
    OfflineMarketClockReadingV1 reading = clock.read();
    OfflineMarketReasonCodeV1 clockFailure = validateClock(command, currentRoot, reading);
    if (clockFailure != null) {
      return rejected(OfflineMarketCommandKindV1.CLOSE_DAY, clockFailure, observedRoot);
    }
    OfflineMarketReasonCodeV1 compositionFailure = validateCloseComposition(command, currentRoot);
    if (compositionFailure != null) {
      return rejected(OfflineMarketCommandKindV1.CLOSE_DAY, compositionFailure, observedRoot);
    }
    OfflineMarketRootPublishRequestV1 request;
    try {
      request = candidateFactory.createClosePublishRequest(command, currentRoot);
    } catch (IllegalArgumentException exception) {
      return rejected(
          OfflineMarketCommandKindV1.CLOSE_DAY,
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          observedRoot);
    }
    OfflineMarketDagVerificationResultV1 dagResult =
        dagVerifier.verifyCloseCandidate(currentRoot, command.closeDayInput(), request.candidate());
    if (dagResult == null || dagResult.status() != OfflineMarketDagStatusV1.VALID) {
      OfflineMarketReasonCodeV1 reason =
          dagResult == null || !dagResult.reasonCode().isPresent()
              ? OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE
              : dagResult.reasonCode().get();
      return rejected(OfflineMarketCommandKindV1.CLOSE_DAY, reason, observedRoot);
    }
    return publishAndMap(request, observedRoot, OfflineMarketCommandKindV1.CLOSE_DAY);
  }

  private static OfflineMarketReasonCodeV1 validateCommand(OfflineMarketDayOpenCommandV1 command) {
    OfflineMarketDayOpenInputV1 input = command.openDayInput();
    if (command.schemaVersion() != input.schemaVersion()
        || command.canonicalEncodingVersion() != input.canonicalEncodingVersion()) {
      return OfflineMarketReasonCodeV1.INVALID_FIELD;
    }
    if (OfflineMarketObjectHashVerifier.verifyDayOpenCommand(command).status()
            != OfflineMarketVerificationStatusV1.MATCH
        || OfflineMarketObjectHashVerifier.verifyDayOpenInput(input).status()
            != OfflineMarketVerificationStatusV1.MATCH) {
      return OfflineMarketReasonCodeV1.HASH_MISMATCH;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateTickCommand(OfflineMarketTickCommandV1 command) {
    OfflineMarketTickInputV1 input = command.tickInput();
    if (command.schemaVersion() != input.schemaVersion()
        || command.canonicalEncodingVersion() != input.canonicalEncodingVersion()) {
      return OfflineMarketReasonCodeV1.INVALID_FIELD;
    }
    if (OfflineMarketObjectHashVerifier.verifyTickCommand(command).status()
            != OfflineMarketVerificationStatusV1.MATCH
        || OfflineMarketObjectHashVerifier.verifyTickInput(input).status()
            != OfflineMarketVerificationStatusV1.MATCH) {
      return OfflineMarketReasonCodeV1.HASH_MISMATCH;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateCloseCommand(
      OfflineMarketDayCloseCommandV1 command) {
    OfflineMarketDayCloseInputV1 input = command.closeDayInput();
    if (command.schemaVersion() != input.schemaVersion()
        || command.canonicalEncodingVersion() != input.canonicalEncodingVersion()) {
      return OfflineMarketReasonCodeV1.INVALID_FIELD;
    }
    if (command.eventTick() != input.eventTick()) {
      return OfflineMarketReasonCodeV1.CURSOR_MISMATCH;
    }
    if (OfflineMarketObjectHashVerifier.verifyDayCloseCommand(command).status()
            != OfflineMarketVerificationStatusV1.MATCH
        || OfflineMarketObjectHashVerifier.verifyDayCloseInput(input).status()
            != OfflineMarketVerificationStatusV1.MATCH) {
      return OfflineMarketReasonCodeV1.HASH_MISMATCH;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateTickState(
      OfflineMarketTickCommandV1 command, OfflineMarketRootV1 currentRoot) {
    if (currentRoot == null || currentRoot.phase() != OfflineMarketPhaseV1.DAY_OPEN) {
      return OfflineMarketReasonCodeV1.DAY_NOT_OPEN;
    }
    long nextTick = currentRoot.nextTick();
    if (nextTick >= currentRoot.currentLiquidityDayState().ticksPerDay()) {
      return OfflineMarketReasonCodeV1.DAY_TICKS_EXHAUSTED;
    }
    if (command.tickInput().tick() != nextTick) {
      return OfflineMarketReasonCodeV1.TICK_OUT_OF_ORDER;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateCloseState(
      OfflineMarketDayCloseCommandV1 command, OfflineMarketRootV1 currentRoot) {
    if (currentRoot == null || currentRoot.phase() != OfflineMarketPhaseV1.DAY_OPEN) {
      return OfflineMarketReasonCodeV1.DAY_NOT_OPEN;
    }
    int ticksPerDay = currentRoot.currentLiquidityDayState().ticksPerDay();
    if (currentRoot.currentLiquidityDayState().tickCursor() != ticksPerDay) {
      return OfflineMarketReasonCodeV1.DAY_CLOSE_BEFORE_ALL_TICKS;
    }
    long expectedTick = ticksPerDay - 1L;
    if (!currentRoot.lastProcessedTick().isPresent()
        || currentRoot.lastProcessedTick().getAsLong() != expectedTick
        || command.eventTick() != expectedTick
        || command.closeDayInput().eventTick() != expectedTick
        || !currentRoot.currentLiquiditySnapshot().isPresent()) {
      return OfflineMarketReasonCodeV1.CURSOR_MISMATCH;
    }
    return null;
  }

  private static CommandIdentity deriveOpenIdentity(OfflineMarketDayOpenCommandV1 command) {
    OfflineMarketDayOpenInputV1 input = command.openDayInput();
    NonGenesisHashRefV1 requestKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.OPEN_DAY,
            command.commandId(),
            input.generationId(),
            input.dayId(),
            OptionalLong.empty());
    NonGenesisHashRefV1 payloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.OPEN_DAY,
            input.openInputHash());
    NonGenesisHashRefV1 businessInputKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashOpen(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            input.instrumentSpec().instrumentId(),
            input.dayId(),
            input.generationId(),
            input.participantOpenInput().schemaVersion());
    NonGenesisHashRefV1 businessInputHash =
        new NonGenesisHashRefV1(input.participantOpenInput().inputHash());
    NonGenesisHashRefV1 commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            requestKeyHash,
            payloadHash,
            command.expectedRootSequence(),
            command.expectedRootHash());
    return new CommandIdentity(
        Optional.of(businessInputKeyHash),
        Optional.of(businessInputHash),
        requestKeyHash,
        payloadHash,
        commitId);
  }

  private static CommandIdentity deriveTickIdentity(OfflineMarketTickCommandV1 command) {
    OfflineMarketTickInputV1 input = command.tickInput();
    ParticipantLiquidityInput participant = input.participantLiquidityInput();
    NonGenesisHashRefV1 requestKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.PROCESS_TICK,
            command.commandId(),
            input.generationId(),
            input.dayId(),
            OptionalLong.of(input.tick()));
    NonGenesisHashRefV1 payloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.PROCESS_TICK,
            input.tickInputHash());
    NonGenesisHashRefV1 businessInputKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashTick(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            participant.instrumentId(),
            input.dayId(),
            input.tick(),
            input.generationId(),
            participant.schemaVersion());
    NonGenesisHashRefV1 businessInputHash = new NonGenesisHashRefV1(participant.inputHash());
    NonGenesisHashRefV1 commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            requestKeyHash,
            payloadHash,
            command.expectedRootSequence(),
            command.expectedRootHash());
    return new CommandIdentity(
        Optional.of(businessInputKeyHash),
        Optional.of(businessInputHash),
        requestKeyHash,
        payloadHash,
        commitId);
  }

  private static CommandIdentity deriveCloseIdentity(OfflineMarketDayCloseCommandV1 command) {
    OfflineMarketDayCloseInputV1 input = command.closeDayInput();
    NonGenesisHashRefV1 requestKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.CLOSE_DAY,
            command.commandId(),
            input.generationId(),
            input.dayId(),
            OptionalLong.of(input.eventTick()));
    NonGenesisHashRefV1 payloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.CLOSE_DAY,
            input.closeInputHash());
    NonGenesisHashRefV1 commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            requestKeyHash,
            payloadHash,
            command.expectedRootSequence(),
            command.expectedRootHash());
    return new CommandIdentity(
        Optional.<NonGenesisHashRefV1>empty(),
        Optional.<NonGenesisHashRefV1>empty(),
        requestKeyHash,
        payloadHash,
        commitId);
  }

  private static OfflineMarketCommandResultV1 resolveReplayOrConflict(
      CommandIdentity identity,
      List<OfflineMarketIdempotencyEntryV1> entries,
      Optional<OfflineMarketRootV1> observedRoot,
      OfflineMarketCommandKindV1 commandKind) {
    if (identity.businessInputKeyHash.isPresent()) {
      for (OfflineMarketIdempotencyEntryV1 entry : entries) {
        if (entry.businessInputKeyHash().isPresent()
            && entry
                .businessInputKeyHash()
                .get()
                .value()
                .equals(identity.businessInputKeyHash.get().value())) {
          if (entry.businessInputHash().isPresent()
              && entry
                  .businessInputHash()
                  .get()
                  .value()
                  .equals(identity.businessInputHash.get().value())) {
            return replayed(entry.receipt(), observedRoot, commandKind);
          }
          return rejected(
              commandKind, OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT, observedRoot);
        }
      }
    }
    for (OfflineMarketIdempotencyEntryV1 entry : entries) {
      if (entry.requestKeyHash().value().equals(identity.requestKeyHash.value())) {
        if (entry.payloadHash().value().equals(identity.payloadHash.value())) {
          return replayed(entry.receipt(), observedRoot, commandKind);
        }
        return rejected(
            commandKind, OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT, observedRoot);
      }
    }
    for (OfflineMarketIdempotencyEntryV1 entry : entries) {
      if (entry.commitId().value().equals(identity.commitId.value())) {
        return rejected(commandKind, OfflineMarketReasonCodeV1.COMMIT_ID_CONFLICT, observedRoot);
      }
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateExpectedRoot(
      OfflineMarketDayOpenCommandV1 command, OfflineMarketRootV1 currentRoot) {
    return validateExpectedRoot(
        command.expectedRootSequence(), command.expectedRootHash(), currentRoot);
  }

  private static OfflineMarketReasonCodeV1 validateExpectedRoot(
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketRootV1 currentRoot) {
    if (currentRoot == null) {
      return expectedRootSequence == -1L && !expectedRootHash.isPresent()
          ? null
          : OfflineMarketReasonCodeV1.EXPECTED_ROOT_SEQUENCE_CONFLICT;
    }
    if (expectedRootSequence != currentRoot.rootSequence()) {
      return OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT;
    }
    if (!expectedRootHash.isPresent()) {
      return OfflineMarketReasonCodeV1.ROOT_HASH_REQUIRED;
    }
    if (!expectedRootHash.get().value().equals(currentRoot.rootHash().value())) {
      return OfflineMarketReasonCodeV1.ROOT_HASH_CONFLICT;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateRootState(
      OfflineMarketDayOpenCommandV1 command, OfflineMarketRootV1 currentRoot) {
    if (currentRoot == null) {
      return null;
    }
    if (currentRoot.phase() == OfflineMarketPhaseV1.DAY_OPEN) {
      return OfflineMarketReasonCodeV1.DAY_ALREADY_OPEN;
    }
    if (command.openDayInput().dayId() != currentRoot.currentDayId() + 1L) {
      return OfflineMarketReasonCodeV1.DAY_SEQUENCE_GAP;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateClock(
      OfflineMarketDayOpenCommandV1 command, OfflineMarketClockReadingV1 reading) {
    OfflineMarketDayOpenInputV1 input = command.openDayInput();
    return validateClock(
        command.schemaVersion(), command.canonicalEncodingVersion(), input.dayId(), 0L, reading);
  }

  private static OfflineMarketReasonCodeV1 validateClock(
      OfflineMarketTickCommandV1 command,
      OfflineMarketRootV1 currentRoot,
      OfflineMarketClockReadingV1 reading) {
    return validateClock(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        currentRoot.currentDayId(),
        currentRoot.nextTick(),
        reading);
  }

  private static OfflineMarketReasonCodeV1 validateClock(
      OfflineMarketDayCloseCommandV1 command,
      OfflineMarketRootV1 currentRoot,
      OfflineMarketClockReadingV1 reading) {
    return validateClock(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        currentRoot.currentDayId(),
        currentRoot.nextTick(),
        reading);
  }

  private static OfflineMarketReasonCodeV1 validateClock(
      int schemaVersion,
      int canonicalEncodingVersion,
      long expectedDay,
      long expectedTick,
      OfflineMarketClockReadingV1 reading) {
    if (reading == null) {
      return OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE;
    }
    if (reading.schemaVersion() != schemaVersion) {
      return OfflineMarketReasonCodeV1.INVALID_SCHEMA_VERSION;
    }
    if (reading.canonicalEncodingVersion() != canonicalEncodingVersion) {
      return OfflineMarketReasonCodeV1.INVALID_CANONICAL_ENCODING_VERSION;
    }
    if (reading.gameDay() != expectedDay) {
      return OfflineMarketReasonCodeV1.CLOCK_DAY_MISMATCH;
    }
    if (reading.nextTick() != expectedTick) {
      return OfflineMarketReasonCodeV1.CLOCK_TICK_MISMATCH;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateOpenComposition(
      OfflineMarketDayOpenInputV1 input,
      OfflineTickPolicyV1 policy,
      OfflineMarketRootV1 currentRoot) {
    if (!policy.policyId().equals(input.requestedPolicyId())
        || policy.policyVersion() != input.requestedPolicyVersion()) {
      return OfflineMarketReasonCodeV1.POLICY_VERSION_MISMATCH;
    }
    if (input.fixtureProvenance().sourceKind() != OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE
        || input.fixtureProvenance().productionEligible()) {
      return OfflineMarketReasonCodeV1.NON_PRODUCTION_FIXTURE_REQUIRED;
    }
    if (input.instrumentSpec().kind() != InstrumentKind.STOCK
        || input.instrumentSpec().status() != InstrumentStatus.ACTIVE) {
      return OfflineMarketReasonCodeV1.INSTRUMENT_STATUS_NOT_ACTIVE;
    }
    if (!input.identityProjection().instrumentId().equals(input.instrumentSpec().instrumentId())
        || !input
            .identityProjection()
            .equals(
                currentRoot == null
                    ? input.identityProjection()
                    : currentRoot.currentOpenContext().identityProjection())) {
      return OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH;
    }
    if (!input
            .openingBaseSnapshot()
            .instrumentSpecHash()
            .equals(input.instrumentSpec().instrumentSpecHash())
        || !input
            .participantOpenInput()
            .instrumentSpecHash()
            .equals(input.instrumentSpec().instrumentSpecHash())) {
      return OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH;
    }
    if (input.openingBaseSnapshot().tick() != 0L) {
      return OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH;
    }
    if (input.liquidityDayState().tickCursor() != 0L) {
      return OfflineMarketReasonCodeV1.CURSOR_MISMATCH;
    }
    if (input.liquidityDayState().ticksPerDay() != policy.ticksPerDay()
        || input.liquidityDayState().tickAllocationPolicyVersion()
            != policy.tickAllocationPolicyVersion()
        || !input
            .liquidityDayState()
            .tickAllocationPolicyHash()
            .equals(policy.tickAllocationPolicyHash().value())
        || !input
            .liquidityDayState()
            .tickAllocationCurveHash()
            .equals(policy.tickAllocationCurveHash().value())) {
      return OfflineMarketReasonCodeV1.POLICY_CONTEXT_MISMATCH;
    }
    if (currentRoot != null) {
      Optional<OfflineMarketDaySummaryV1> previousSummary = currentRoot.lastClosedDaySummary();
      if (!previousSummary.isPresent()) {
        return OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_REQUIRED;
      }
      if (!input
              .participantOpenInput()
              .previousDaySummaryHash()
              .orElse("")
              .equals(previousSummary.get().summaryHash().value())
          || !input
              .openingBaseSnapshot()
              .previousMarketBaseSnapshotHash()
              .equals(previousSummary.get().closingBaseSnapshotHash().value())) {
        return OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH;
      }
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 validateTickComposition(
      OfflineMarketTickCommandV1 command, OfflineMarketRootV1 currentRoot) {
    OfflineMarketTickInputV1 input = command.tickInput();
    OfflineMarketOpenContextV1 context = currentRoot.currentOpenContext();
    OfflineMarketReasonCodeV1 contextFailure =
        validateContextReferences(
            currentRoot,
            input.openContextHash(),
            input.identityProjectionHash(),
            input.policyHash(),
            input.fixtureProvenanceHash());
    if (contextFailure != null) {
      return contextFailure;
    }
    if (!input.generationId().equals(currentRoot.generationId())
        || input.dayId() != currentRoot.currentDayId()) {
      return OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH;
    }
    MarketBaseSnapshot base = input.marketBaseSnapshot();
    ParticipantLiquidityInput participant = input.participantLiquidityInput();
    LiquiditySnapshot snapshot = input.liquiditySnapshot();
    ImpactState impact = input.impactState();
    LiquidityDayState dayState = input.liquidityDayState();
    if (!base.instrumentId().equals(context.instrumentSpec().instrumentId())
        || !base.instrumentSpecHash().equals(context.instrumentSpec().instrumentSpecHash())
        || !participant.instrumentId().equals(context.instrumentSpec().instrumentId())
        || !snapshot.instrumentId().equals(context.instrumentSpec().instrumentId())
        || !impact.instrumentId().equals(context.instrumentSpec().instrumentId())
        || !dayState.instrumentId().equals(context.instrumentSpec().instrumentId())) {
      return OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH;
    }
    if (base.dayId() != currentRoot.currentDayId()
        || !base.generationId().equals(currentRoot.generationId())
        || participant.dayId() != currentRoot.currentDayId()
        || participant.tick() != input.tick()
        || !participant.generationId().equals(currentRoot.generationId())
        || snapshot.dayId() != currentRoot.currentDayId()
        || snapshot.tick() != input.tick()
        || !snapshot.generationId().equals(currentRoot.generationId())
        || dayState.dayId() != currentRoot.currentDayId()
        || !dayState.generationId().equals(currentRoot.generationId())) {
      return OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH;
    }
    if (input.tick() == 0L) {
      if (!base.equals(currentRoot.currentBaseSnapshot())
          || !base.marketBaseSnapshotHash()
              .equals(context.openingBaseSnapshot().marketBaseSnapshotHash())) {
        return OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH;
      }
    } else if (base.tick() != input.tick()
        || !base.previousMarketBaseSnapshotHash()
            .equals(currentRoot.currentBaseSnapshot().marketBaseSnapshotHash())) {
      return OfflineMarketReasonCodeV1.PREVIOUS_BASE_HASH_MISMATCH;
    }
    if (!participant.openInputId().equals(context.participantOpenInput().inputId())
        || !participant.openInputHash().equals(context.participantOpenInput().inputHash())
        || !sameParticipantContext(context.participantOpenInput(), participant)) {
      return OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH;
    }
    if (!participant.marketBaseSnapshotHash().equals(base.marketBaseSnapshotHash())
        || !snapshot.marketBaseSnapshotHash().equals(base.marketBaseSnapshotHash())
        || !snapshot.participantOpenInputId().equals(context.participantOpenInput().inputId())
        || !snapshot.participantOpenInputHash().equals(context.participantOpenInput().inputHash())
        || !snapshot.participantLiquidityInputId().equals(participant.inputId())
        || !snapshot.participantLiquidityInputHash().equals(participant.inputHash())
        || !snapshot.impactStateHash().equals(impact.impactStateHash())) {
      return OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH;
    }
    if (!participant.previousLiquiditySnapshotHash().equals(previousLiquidityHash(currentRoot))) {
      return OfflineMarketReasonCodeV1.PREVIOUS_LIQUIDITY_HASH_MISMATCH;
    }
    if (dayState.tickCursor() != input.tick() + 1L
        || dayState.ticksPerDay() != context.tickPolicy().ticksPerDay()
        || !dayState.participantOpenInputId().equals(context.participantOpenInput().inputId())
        || !dayState
            .participantOpenInputHash()
            .equals(context.participantOpenInput().inputHash())) {
      return OfflineMarketReasonCodeV1.CURSOR_MISMATCH;
    }
    return zeroPlayerFailure(dayState, Optional.of(snapshot), impact);
  }

  private static OfflineMarketReasonCodeV1 validateCloseComposition(
      OfflineMarketDayCloseCommandV1 command, OfflineMarketRootV1 currentRoot) {
    OfflineMarketDayCloseInputV1 input = command.closeDayInput();
    OfflineMarketOpenContextV1 context = currentRoot.currentOpenContext();
    OfflineMarketReasonCodeV1 contextFailure =
        validateContextReferences(
            currentRoot,
            input.openContextHash(),
            input.identityProjectionHash(),
            input.policyHash(),
            input.fixtureProvenanceHash());
    if (contextFailure != null) {
      return contextFailure;
    }
    if (!input.generationId().equals(currentRoot.generationId())
        || input.dayId() != currentRoot.currentDayId()
        || input.eventTick() != currentRoot.lastProcessedTick().getAsLong()
        || command.eventTick() != input.eventTick()) {
      return OfflineMarketReasonCodeV1.CURSOR_MISMATCH;
    }
    if (!input
            .expectedDayStateHash()
            .value()
            .equals(currentRoot.currentLiquidityDayState().liquidityDayStateHash())
        || !currentRoot.currentLiquiditySnapshot().isPresent()
        || !input.expectedLastSnapshotHash().isPresent()
        || !input
            .expectedLastSnapshotHash()
            .get()
            .value()
            .equals(currentRoot.currentLiquiditySnapshot().get().snapshotHash())) {
      return OfflineMarketReasonCodeV1.CURSOR_MISMATCH;
    }
    OfflineMarketReasonCodeV1 zeroPlayerFailure =
        zeroPlayerFailure(
            currentRoot.currentLiquidityDayState(),
            currentRoot.currentLiquiditySnapshot(),
            currentRoot.currentImpactState());
    if (zeroPlayerFailure != null) {
      return zeroPlayerFailure;
    }
    OfflineMarketDaySummaryV1 summary = input.daySummary();
    long expectedSequence =
        currentRoot.lastClosedDaySummary().isPresent()
            ? currentRoot.lastClosedDaySummary().get().summarySequence() + 1L
            : 0L;
    if (summary.summarySequence() != expectedSequence
        || summary.dayId() != currentRoot.currentDayId()
        || summary.dayOpenRootSequence() != context.dayOpenRootSequence()
        || summary.dayCloseRootSequence() != currentRoot.rootSequence() + 1L) {
      return OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH;
    }
    boolean previousSummaryMatches =
        currentRoot.lastClosedDaySummary().isPresent()
            ? summary.previousSummaryHash().isPresent()
                && summary
                    .previousSummaryHash()
                    .get()
                    .value()
                    .equals(currentRoot.lastClosedDaySummary().get().summaryHash().value())
            : !summary.previousSummaryHash().isPresent();
    if (!previousSummaryMatches) {
      return OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH;
    }
    boolean summaryReferencesMatch =
        summary.generationId().equals(currentRoot.generationId())
            && summary.openContextHash().value().equals(context.openContextHash().value())
            && summary
                .participantOpenInputHash()
                .value()
                .equals(context.participantOpenInput().inputHash())
            && summary
                .openingBaseSnapshotHash()
                .value()
                .equals(context.openingBaseSnapshot().marketBaseSnapshotHash())
            && summary
                .closingBaseSnapshotHash()
                .value()
                .equals(currentRoot.currentBaseSnapshot().marketBaseSnapshotHash())
            && summary
                .openingImpactStateHash()
                .value()
                .equals(context.openingImpactState().impactStateHash())
            && summary
                .closingImpactStateHash()
                .value()
                .equals(currentRoot.currentImpactState().impactStateHash())
            && summary
                .finalLiquiditySnapshotHash()
                .value()
                .equals(currentRoot.currentLiquiditySnapshot().get().snapshotHash())
            && summary
                .closingLiquidityDayStateHash()
                .value()
                .equals(currentRoot.currentLiquidityDayState().liquidityDayStateHash())
            && summary
                .fixtureProvenanceHash()
                .value()
                .equals(context.fixtureProvenance().provenanceHash().value())
            && summary.tickPolicyHash().value().equals(context.tickPolicy().policyHash().value());
    return summaryReferencesMatch ? null : OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH;
  }

  private static OfflineMarketReasonCodeV1 validateContextReferences(
      OfflineMarketRootV1 root,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash) {
    OfflineMarketOpenContextV1 context = root.currentOpenContext();
    if (!openContextHash.value().equals(context.openContextHash().value())) {
      return OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH;
    }
    if (!identityProjectionHash
        .value()
        .equals(context.identityProjection().projectionHash().value())) {
      return OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH;
    }
    if (!policyHash.value().equals(context.tickPolicy().policyHash().value())) {
      return OfflineMarketReasonCodeV1.POLICY_CONTEXT_MISMATCH;
    }
    if (!fixtureProvenanceHash
        .value()
        .equals(context.fixtureProvenance().provenanceHash().value())) {
      return OfflineMarketReasonCodeV1.FIXTURE_PROVENANCE_MISMATCH;
    }
    return null;
  }

  private static OfflineMarketReasonCodeV1 zeroPlayerFailure(
      LiquidityDayState dayState, Optional<LiquiditySnapshot> snapshot, ImpactState impact) {
    boolean nonzeroTickConsumed = false;
    for (org.sectorbourse.contracts.market.Quantity consumed : dayState.tickConsumed()) {
      nonzeroTickConsumed |= consumed.units() != 0L;
    }
    if (dayState.dailyPlayerConsumed().units() != 0L
        || nonzeroTickConsumed
        || dayState.lastCommittedFillSeq() != 0L
        || impact.lastFillSeq() != 0L
        || impact.lastPressureInputHash().isPresent()
        || impact.lastPressureFillId().isPresent()
        || (snapshot.isPresent() && snapshot.get().dailyPlayerConsumed().units() != 0L)) {
      return OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION;
    }
    return null;
  }

  private static String previousLiquidityHash(OfflineMarketRootV1 root) {
    if (root.currentLiquiditySnapshot().isPresent()) {
      return root.currentLiquiditySnapshot().get().snapshotHash();
    }
    if (root.lastClosedDaySummary().isPresent()
        && root.lastClosedDaySummary().get().dayId() < root.currentDayId()) {
      return root.lastClosedDaySummary().get().finalLiquiditySnapshotHash().value();
    }
    return MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH;
  }

  private static boolean sameParticipantContext(
      org.sectorbourse.contracts.market.ParticipantOpenInput openInput,
      ParticipantLiquidityInput liquidityInput) {
    return liquidityInput.openInputId().equals(openInput.inputId())
        && liquidityInput.openInputHash().equals(openInput.inputHash())
        && liquidityInput.instrumentId().equals(openInput.instrumentId())
        && liquidityInput.dayId() == openInput.dayId()
        && liquidityInput.generationId().equals(openInput.generationId())
        && liquidityInput.configHash().equals(openInput.configHash())
        && liquidityInput.participantPolicyVersion() == openInput.participantPolicyVersion()
        && liquidityInput.instrumentStateVersion() == openInput.instrumentStateVersion()
        && liquidityInput.participantStateHash().equals(openInput.participantStateHash());
  }

  private OfflineMarketCommandResultV1 publishAndMap(
      OfflineMarketRootPublishRequestV1 request,
      Optional<OfflineMarketRootV1> expectedRoot,
      OfflineMarketCommandKindV1 commandKind) {
    OfflineMarketRootPublishResultV1 publishResult = repository.publish(request);
    Optional<OfflineMarketRootV1> observedRoot = repository.load();
    if (publishResult == null) {
      return rejected(
          commandKind, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, observedRoot);
    }
    return mapPublishResult(publishResult, request, expectedRoot, observedRoot, commandKind);
  }

  private OfflineMarketCommandResultV1 mapPublishResult(
      OfflineMarketRootPublishResultV1 publishResult,
      OfflineMarketRootPublishRequestV1 request,
      Optional<OfflineMarketRootV1> expectedRoot,
      Optional<OfflineMarketRootV1> observedRoot,
      OfflineMarketCommandKindV1 commandKind) {
    switch (publishResult.status()) {
      case COMMITTED:
        if (!publishResult.receipt().isPresent()
            || publishResult.reasonCode().isPresent()
            || !committedEvidenceMatches(
                publishResult.receipt().get(), request, expectedRoot, observedRoot, commandKind)) {
          return rejected(
              commandKind, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, observedRoot);
        }
        return new OfflineMarketCommandResultV1(
            OfflineMarketCommandStatusV1.COMMITTED,
            commandKind,
            publishResult.receipt(),
            observedRoot.map(OfflineMarketRootV1::rootSequence).orElse(-1L),
            observedRoot.map(root -> new NonGenesisHashRefV1(root.rootHash().value())),
            observedRoot.map(OfflineMarketRootV1::phase),
            Optional.<OfflineMarketReasonCodeV1>empty());
      case REPLAYED:
        if (!publishResult.receipt().isPresent()
            || publishResult.reasonCode().isPresent()
            || !replayedEvidenceMatches(
                publishResult.receipt().get(), request, expectedRoot, observedRoot, commandKind)) {
          return rejected(
              commandKind, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, observedRoot);
        }
        return replayed(publishResult.receipt().get(), observedRoot, commandKind);
      case REJECTED:
        if (publishResult.receipt().isPresent() || !publishResult.reasonCode().isPresent()) {
          return rejected(
              commandKind, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, observedRoot);
        }
        return rejected(commandKind, publishResult.reasonCode().get(), observedRoot);
      default:
        return rejected(
            commandKind, OfflineMarketReasonCodeV1.INTERNAL_INVARIANT_FAILURE, observedRoot);
    }
  }

  private boolean committedEvidenceMatches(
      OfflineMarketCommandReceiptV1 receipt,
      OfflineMarketRootPublishRequestV1 request,
      Optional<OfflineMarketRootV1> expectedRoot,
      Optional<OfflineMarketRootV1> observedRoot,
      OfflineMarketCommandKindV1 commandKind) {
    if (!observedRoot.isPresent()
        || !receipt.equals(request.candidate().receipt())
        || receipt.commandKind() != commandKind
        || expectedRoot.isPresent()
            && (!request.expectedRootHash().isPresent()
                || !request
                    .expectedRootHash()
                    .get()
                    .value()
                    .equals(expectedRoot.get().rootHash().value()))) {
      return false;
    }
    OfflineMarketRootV1 root = observedRoot.get();
    OfflineMarketRootV1 candidateRoot = request.candidate().root();
    long candidateRootSequence = candidateRoot.rootSequence();
    if (root.rootSequence() < candidateRootSequence
        || receipt.committedRootSequence() != candidateRootSequence
        || (root.rootSequence() == candidateRootSequence
            && !root.rootHash().value().equals(candidateRoot.rootHash().value()))) {
      return false;
    }
    return historicalCandidateEntryMatches(root, request, receipt) && validPublishedRoot(root);
  }

  private boolean replayedEvidenceMatches(
      OfflineMarketCommandReceiptV1 receipt,
      OfflineMarketRootPublishRequestV1 request,
      Optional<OfflineMarketRootV1> expectedRoot,
      Optional<OfflineMarketRootV1> observedRoot,
      OfflineMarketCommandKindV1 commandKind) {
    if (!observedRoot.isPresent()) {
      return false;
    }
    OfflineMarketRootV1 root = observedRoot.get();
    OfflineMarketRootV1 candidateRoot = request.candidate().root();
    if ((root.rootSequence() == candidateRoot.rootSequence()
            && !root.rootHash().value().equals(candidateRoot.rootHash().value()))
        || receipt.commandKind() != commandKind
        || receipt.committedRootSequence() > root.rootSequence()
        || OfflineMarketObjectHashVerifier.verifyReceipt(receipt).status()
            != OfflineMarketVerificationStatusV1.MATCH
        || !validPublishedRoot(root)) {
      return false;
    }
    return historicalCandidateEntryMatches(root, request, receipt);
  }

  private static boolean historicalCandidateEntryMatches(
      OfflineMarketRootV1 observedRoot,
      OfflineMarketRootPublishRequestV1 request,
      OfflineMarketCommandReceiptV1 receipt) {
    List<OfflineMarketIdempotencyEntryV1> entries = observedRoot.idempotencyIndex().entries();
    long candidateRootSequence = request.candidate().root().rootSequence();
    if (candidateRootSequence < 0L || candidateRootSequence >= entries.size()) {
      return false;
    }
    OfflineMarketIdempotencyEntryV1 entry = entries.get((int) candidateRootSequence);
    return entry.equals(request.candidate().entry())
        && entry.receipt().equals(receipt)
        && entry.headerHash().value().equals(request.candidate().header().headerHash().value())
        && entry.commitId().value().equals(request.candidate().header().commitId().value())
        && entry
            .requestKeyHash()
            .value()
            .equals(request.candidate().header().requestKeyHash().value())
        && entry.payloadHash().value().equals(request.candidate().header().payloadHash().value());
  }

  private boolean validPublishedRoot(OfflineMarketRootV1 root) {
    return OfflineMarketObjectHashVerifier.verifyRoot(root).status()
            == OfflineMarketVerificationStatusV1.MATCH
        && dagVerifier.verifyPublishedRoot(root).status() == OfflineMarketDagStatusV1.VALID;
  }

  private static List<OfflineMarketIdempotencyEntryV1> entriesOf(OfflineMarketRootV1 root) {
    return root == null
        ? java.util.Collections.<OfflineMarketIdempotencyEntryV1>emptyList()
        : root.idempotencyIndex().entries();
  }

  private static OfflineMarketCommandResultV1 replayed(
      OfflineMarketCommandReceiptV1 receipt,
      Optional<OfflineMarketRootV1> observedRoot,
      OfflineMarketCommandKindV1 commandKind) {
    return new OfflineMarketCommandResultV1(
        OfflineMarketCommandStatusV1.REPLAYED,
        commandKind,
        Optional.of(receipt),
        observedRoot.map(OfflineMarketRootV1::rootSequence).orElse(-1L),
        observedRoot.map(root -> new NonGenesisHashRefV1(root.rootHash().value())),
        observedRoot.map(OfflineMarketRootV1::phase),
        Optional.<OfflineMarketReasonCodeV1>empty());
  }

  private static OfflineMarketCommandResultV1 rejected(
      OfflineMarketCommandKindV1 commandKind,
      OfflineMarketReasonCodeV1 reasonCode,
      Optional<OfflineMarketRootV1> observedRoot) {
    return new OfflineMarketCommandResultV1(
        OfflineMarketCommandStatusV1.REJECTED,
        commandKind,
        Optional.<OfflineMarketCommandReceiptV1>empty(),
        observedRoot.map(OfflineMarketRootV1::rootSequence).orElse(-1L),
        observedRoot.map(root -> new NonGenesisHashRefV1(root.rootHash().value())),
        observedRoot.map(OfflineMarketRootV1::phase),
        Optional.of(reasonCode));
  }

  private static final class CommandIdentity {
    private final Optional<NonGenesisHashRefV1> businessInputKeyHash;
    private final Optional<NonGenesisHashRefV1> businessInputHash;
    private final NonGenesisHashRefV1 requestKeyHash;
    private final NonGenesisHashRefV1 payloadHash;
    private final NonGenesisHashRefV1 commitId;

    private CommandIdentity(
        Optional<NonGenesisHashRefV1> businessInputKeyHash,
        Optional<NonGenesisHashRefV1> businessInputHash,
        NonGenesisHashRefV1 requestKeyHash,
        NonGenesisHashRefV1 payloadHash,
        NonGenesisHashRefV1 commitId) {
      this.businessInputKeyHash = businessInputKeyHash;
      this.businessInputHash = businessInputHash;
      this.requestKeyHash = requestKeyHash;
      this.payloadHash = payloadHash;
      this.commitId = commitId;
    }
  }
}
