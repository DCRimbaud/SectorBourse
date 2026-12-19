/*
 * 职责：纯候选构建为Stage 2B线下市场开放日指令。 工厂通过公共合约助手派生每个身份和父哈希。确实如此 不读取端口、验证完整的 DAG 或发布根。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 */
package org.sectorbourse.modules.market.offlinecycle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommitHeaderV1;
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
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/**
 * 纯候选构建为Stage 2B线下市场开放日指令。
 *
 * <p>工厂通过公共合约助手派生每个身份和父哈希。确实如此 不读取端口、验证完整的 DAG 或发布根。
 */
public final class OfflineMarketCandidateFactory {
  /** 创建一个无状态候选工厂。 */
  public OfflineMarketCandidateFactory() {}

  /**
   * 构造一个完全散列的开放候选者及其根发布请求。
   *
   * @param command 不可变的日开盘命令 已解决此打开命令的 @param resolvedPolicy 策略
   * @param context 与命令输入对齐的不可变打开上下文
   * @param previousRoot 当前根目录，或者第一次发布时为空
   * @return 包含其候选者的完全哈希发布请求
   * @throws NullPointerException 如果必需的参考或可选容器是 {@code null}
   * @throws IllegalArgumentException 如果命令、输入、上下文、策略或前根栅栏执行 不作曲
   */
  public OfflineMarketRootPublishRequestV1 createOpenPublishRequest(
      OfflineMarketDayOpenCommandV1 command,
      OfflineTickPolicyV1 resolvedPolicy,
      OfflineMarketOpenContextV1 context,
      Optional<OfflineMarketRootV1> previousRoot) {
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(resolvedPolicy, "resolvedPolicy");
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(previousRoot, "previousRoot");
    OfflineMarketDayOpenInputV1 input = command.openDayInput();
    requireContextComposition(command, resolvedPolicy, context, previousRoot);

    long candidateRootSequence =
        previousRoot.isPresent() ? previousRoot.get().rootSequence() + 1L : 0L;
    if (candidateRootSequence > OfflineMarketIdempotencyIndexV1.CAPACITY - 1L) {
      throw new IllegalArgumentException("candidate root sequence exceeds index capacity");
    }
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
    NonGenesisHashRefV1 commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            requestKeyHash,
            payloadHash,
            command.expectedRootSequence(),
            command.expectedRootHash());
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

    Optional<OfflineMarketDaySummaryV1> retainedSummary =
        previousRoot.isPresent()
            ? previousRoot.get().lastClosedDaySummary()
            : Optional.<OfflineMarketDaySummaryV1>empty();
    Optional<HashRefV1> retainedSummaryHash =
        retainedSummary.isPresent()
            ? Optional.of(new HashRefV1(retainedSummary.get().summaryHash().value()))
            : Optional.<HashRefV1>empty();
    OfflineMarketCommitHeaderV1 header =
        OfflineMarketCommitHeaderV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            commitId,
            OfflineMarketCommandKindV1.OPEN_DAY,
            requestKeyHash,
            payloadHash,
            input.generationId(),
            input.dayId(),
            OptionalLong.empty(),
            command.expectedRootSequence(),
            command.expectedRootHash(),
            candidateRootSequence,
            OfflineMarketPhaseV1.DAY_OPEN,
            context.openContextHash(),
            new NonGenesisHashRefV1(input.openingBaseSnapshot().marketBaseSnapshotHash()),
            Optional.<HashRefV1>empty(),
            new NonGenesisHashRefV1(input.openingImpactState().impactStateHash()),
            new NonGenesisHashRefV1(input.liquidityDayState().liquidityDayStateHash()),
            retainedSummaryHash);
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            commitId,
            OfflineMarketCommandKindV1.OPEN_DAY,
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            command.expectedRootSequence(),
            command.expectedRootHash(),
            candidateRootSequence,
            input.dayId(),
            OfflineMarketPhaseV1.DAY_OPEN,
            OptionalLong.empty());
    OfflineMarketIdempotencyEntryV1 entry =
        OfflineMarketIdempotencyEntryV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            candidateRootSequence,
            commitId,
            Optional.of(businessInputKeyHash),
            Optional.of(businessInputHash),
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            receipt,
            OfflineMarketCommandKindV1.OPEN_DAY,
            OptionalLong.empty());
    List<OfflineMarketIdempotencyEntryV1> entries =
        previousRoot.isPresent()
            ? new ArrayList<OfflineMarketIdempotencyEntryV1>(
                previousRoot.get().idempotencyIndex().entries())
            : new ArrayList<OfflineMarketIdempotencyEntryV1>();
    entries.add(entry);
    OfflineMarketIdempotencyIndexV1 index =
        OfflineMarketIdempotencyIndexV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(candidateRootSequence),
            entries);
    OfflineMarketRootV1 root =
        OfflineMarketRootV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            candidateRootSequence,
            command.expectedRootSequence(),
            command.expectedRootHash(),
            OfflineMarketPhaseV1.DAY_OPEN,
            input.generationId(),
            input.dayId(),
            0L,
            OptionalLong.empty(),
            context,
            input.openingBaseSnapshot(),
            Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
            input.openingImpactState(),
            input.liquidityDayState(),
            retainedSummary,
            index);
    OfflineMarketCandidateV1 candidate =
        OfflineMarketCandidateV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            header,
            root,
            receipt,
            entry);
    return OfflineMarketRootPublishRequestV1.create(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        commitId,
        command.expectedRootSequence(),
        command.expectedRootHash(),
        candidate);
  }

  /**
   * 构造一个完全散列的进程标记候选者及其根发布请求。
   *
   * @param command 不可变的有序刻度命令
   * @param previousRoot 确切的当前开放日根
   * @return 包含其候选者的完全哈希发布请求
   * @throws NullPointerException 如果所需参考是 {@code null}
   * @throws IllegalArgumentException 如果命令、输入、根、上下文或栅栏不组成
   */
  public OfflineMarketRootPublishRequestV1 createTickPublishRequest(
      OfflineMarketTickCommandV1 command, OfflineMarketRootV1 previousRoot) {
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(previousRoot, "previousRoot");
    OfflineMarketTickInputV1 input = command.tickInput();
    requireRootFence(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        command.expectedRootSequence(),
        command.expectedRootHash(),
        previousRoot);
    requireTickContext(command, input, previousRoot);
    long candidateRootSequence = previousRoot.rootSequence() + 1L;
    requireIndexCapacity(candidateRootSequence);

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
    NonGenesisHashRefV1 commitId =
        OfflineMarketDerivedHashVerifier.recomputeCommitId(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            requestKeyHash,
            payloadHash,
            command.expectedRootSequence(),
            command.expectedRootHash());
    NonGenesisHashRefV1 businessInputKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashTick(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            input.participantLiquidityInput().instrumentId(),
            input.dayId(),
            input.tick(),
            input.generationId(),
            input.participantLiquidityInput().schemaVersion());
    NonGenesisHashRefV1 businessInputHash =
        new NonGenesisHashRefV1(input.participantLiquidityInput().inputHash());
    Optional<OfflineMarketDaySummaryV1> retainedSummary = previousRoot.lastClosedDaySummary();
    Optional<HashRefV1> retainedSummaryHash =
        retainedSummary.isPresent()
            ? Optional.of(new HashRefV1(retainedSummary.get().summaryHash().value()))
            : Optional.<HashRefV1>empty();
    OfflineMarketCommitHeaderV1 header =
        OfflineMarketCommitHeaderV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            commitId,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            requestKeyHash,
            payloadHash,
            input.generationId(),
            input.dayId(),
            OptionalLong.of(input.tick()),
            command.expectedRootSequence(),
            command.expectedRootHash(),
            candidateRootSequence,
            OfflineMarketPhaseV1.DAY_OPEN,
            previousRoot.currentOpenContext().openContextHash(),
            new NonGenesisHashRefV1(input.marketBaseSnapshot().marketBaseSnapshotHash()),
            Optional.of(new HashRefV1(input.liquiditySnapshot().snapshotHash())),
            new NonGenesisHashRefV1(input.impactState().impactStateHash()),
            new NonGenesisHashRefV1(input.liquidityDayState().liquidityDayStateHash()),
            retainedSummaryHash);
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            commitId,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            command.expectedRootSequence(),
            command.expectedRootHash(),
            candidateRootSequence,
            input.dayId(),
            OfflineMarketPhaseV1.DAY_OPEN,
            OptionalLong.of(input.tick()));
    OfflineMarketIdempotencyEntryV1 entry =
        OfflineMarketIdempotencyEntryV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            candidateRootSequence,
            commitId,
            Optional.of(businessInputKeyHash),
            Optional.of(businessInputHash),
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            receipt,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            OptionalLong.of(input.tick()));
    OfflineMarketIdempotencyIndexV1 index =
        appendIndexEntry(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            previousRoot,
            candidateRootSequence,
            entry);
    OfflineMarketRootV1 root =
        OfflineMarketRootV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            candidateRootSequence,
            command.expectedRootSequence(),
            command.expectedRootHash(),
            OfflineMarketPhaseV1.DAY_OPEN,
            input.generationId(),
            input.dayId(),
            input.tick() + 1L,
            OptionalLong.of(input.tick()),
            previousRoot.currentOpenContext(),
            input.marketBaseSnapshot(),
            Optional.of(input.liquiditySnapshot()),
            input.impactState(),
            input.liquidityDayState(),
            retainedSummary,
            index);
    OfflineMarketCandidateV1 candidate =
        OfflineMarketCandidateV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            header,
            root,
            receipt,
            entry);
    return OfflineMarketRootPublishRequestV1.create(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        commitId,
        command.expectedRootSequence(),
        command.expectedRootHash(),
        candidate);
  }

  /**
   * 构造一个完全散列的日结束候选者及其根发布请求。
   *
   * @param command 不可变的日收盘命令
   * @param previousRoot 准确的当前完全勾选的开放日根
   * @return 包含其候选者的完全哈希发布请求
   * @throws NullPointerException 如果所需参考是 {@code null}
   * @throws IllegalArgumentException 如果命令、输入、根、上下文或栅栏不组成
   */
  public OfflineMarketRootPublishRequestV1 createClosePublishRequest(
      OfflineMarketDayCloseCommandV1 command, OfflineMarketRootV1 previousRoot) {
    Objects.requireNonNull(command, "command");
    Objects.requireNonNull(previousRoot, "previousRoot");
    OfflineMarketDayCloseInputV1 input = command.closeDayInput();
    requireRootFence(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        command.expectedRootSequence(),
        command.expectedRootHash(),
        previousRoot);
    requireCloseContext(command, input, previousRoot);
    long candidateRootSequence = previousRoot.rootSequence() + 1L;
    requireIndexCapacity(candidateRootSequence);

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
    Optional<HashRefV1> snapshotHash =
        previousRoot.currentLiquiditySnapshot().isPresent()
            ? Optional.of(
                new HashRefV1(previousRoot.currentLiquiditySnapshot().get().snapshotHash()))
            : Optional.<HashRefV1>empty();
    OfflineMarketCommitHeaderV1 header =
        OfflineMarketCommitHeaderV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            commitId,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            requestKeyHash,
            payloadHash,
            input.generationId(),
            input.dayId(),
            OptionalLong.of(input.eventTick()),
            command.expectedRootSequence(),
            command.expectedRootHash(),
            candidateRootSequence,
            OfflineMarketPhaseV1.DAY_CLOSED,
            previousRoot.currentOpenContext().openContextHash(),
            new NonGenesisHashRefV1(previousRoot.currentBaseSnapshot().marketBaseSnapshotHash()),
            snapshotHash,
            new NonGenesisHashRefV1(previousRoot.currentImpactState().impactStateHash()),
            new NonGenesisHashRefV1(
                previousRoot.currentLiquidityDayState().liquidityDayStateHash()),
            Optional.of(new HashRefV1(input.daySummary().summaryHash().value())));
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            commitId,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            command.expectedRootSequence(),
            command.expectedRootHash(),
            candidateRootSequence,
            input.dayId(),
            OfflineMarketPhaseV1.DAY_CLOSED,
            OptionalLong.of(input.eventTick()));
    OfflineMarketIdempotencyEntryV1 entry =
        OfflineMarketIdempotencyEntryV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            candidateRootSequence,
            commitId,
            Optional.<NonGenesisHashRefV1>empty(),
            Optional.<NonGenesisHashRefV1>empty(),
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            receipt,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            OptionalLong.of(input.eventTick()));
    OfflineMarketIdempotencyIndexV1 index =
        appendIndexEntry(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            previousRoot,
            candidateRootSequence,
            entry);
    OfflineMarketRootV1 root =
        OfflineMarketRootV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            candidateRootSequence,
            command.expectedRootSequence(),
            command.expectedRootHash(),
            OfflineMarketPhaseV1.DAY_CLOSED,
            input.generationId(),
            input.dayId(),
            previousRoot.nextTick(),
            previousRoot.lastProcessedTick(),
            previousRoot.currentOpenContext(),
            previousRoot.currentBaseSnapshot(),
            previousRoot.currentLiquiditySnapshot(),
            previousRoot.currentImpactState(),
            previousRoot.currentLiquidityDayState(),
            Optional.of(input.daySummary()),
            index);
    OfflineMarketCandidateV1 candidate =
        OfflineMarketCandidateV1.create(
            command.schemaVersion(),
            command.canonicalEncodingVersion(),
            header,
            root,
            receipt,
            entry);
    return OfflineMarketRootPublishRequestV1.create(
        command.schemaVersion(),
        command.canonicalEncodingVersion(),
        commitId,
        command.expectedRootSequence(),
        command.expectedRootHash(),
        candidate);
  }

  private static void requireRootFence(
      int schemaVersion,
      int canonicalEncodingVersion,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      OfflineMarketRootV1 previousRoot) {
    if (previousRoot.schemaVersion() != schemaVersion
        || previousRoot.canonicalEncodingVersion() != canonicalEncodingVersion
        || previousRoot.rootSequence() != expectedRootSequence
        || !expectedRootHash.isPresent()
        || !expectedRootHash.get().value().equals(previousRoot.rootHash().value())) {
      throw new IllegalArgumentException("command root fence must match the previous root");
    }
  }

  private static void requireTickContext(
      OfflineMarketTickCommandV1 command,
      OfflineMarketTickInputV1 input,
      OfflineMarketRootV1 previousRoot) {
    if (command.schemaVersion() != input.schemaVersion()
        || command.canonicalEncodingVersion() != input.canonicalEncodingVersion()
        || previousRoot.phase() != OfflineMarketPhaseV1.DAY_OPEN
        || input.tick() != previousRoot.nextTick()
        || input.dayId() != previousRoot.currentDayId()
        || !input.generationId().equals(previousRoot.generationId())) {
      throw new IllegalArgumentException("tick command and input must compose the previous root");
    }
    requireContextReferences(
        input.openContextHash(),
        input.identityProjectionHash(),
        input.policyHash(),
        input.fixtureProvenanceHash(),
        previousRoot);
  }

  private static void requireCloseContext(
      OfflineMarketDayCloseCommandV1 command,
      OfflineMarketDayCloseInputV1 input,
      OfflineMarketRootV1 previousRoot) {
    if (command.schemaVersion() != input.schemaVersion()
        || command.canonicalEncodingVersion() != input.canonicalEncodingVersion()
        || command.eventTick() != input.eventTick()
        || previousRoot.phase() != OfflineMarketPhaseV1.DAY_OPEN
        || input.dayId() != previousRoot.currentDayId()
        || !input.generationId().equals(previousRoot.generationId())
        || !previousRoot.currentLiquiditySnapshot().isPresent()) {
      throw new IllegalArgumentException("close command and input must compose the previous root");
    }
    requireContextReferences(
        input.openContextHash(),
        input.identityProjectionHash(),
        input.policyHash(),
        input.fixtureProvenanceHash(),
        previousRoot);
  }

  private static void requireContextReferences(
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      OfflineMarketRootV1 previousRoot) {
    OfflineMarketOpenContextV1 context = previousRoot.currentOpenContext();
    if (!openContextHash.value().equals(context.openContextHash().value())
        || !identityProjectionHash
            .value()
            .equals(context.identityProjection().projectionHash().value())
        || !policyHash.value().equals(context.tickPolicy().policyHash().value())
        || !fixtureProvenanceHash
            .value()
            .equals(context.fixtureProvenance().provenanceHash().value())) {
      throw new IllegalArgumentException("input context references must match the previous root");
    }
  }

  private static OfflineMarketIdempotencyIndexV1 appendIndexEntry(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketRootV1 previousRoot,
      long candidateRootSequence,
      OfflineMarketIdempotencyEntryV1 entry) {
    List<OfflineMarketIdempotencyEntryV1> entries =
        new ArrayList<OfflineMarketIdempotencyEntryV1>(previousRoot.idempotencyIndex().entries());
    entries.add(entry);
    return OfflineMarketIdempotencyIndexV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        OfflineMarketIdempotencyIndexV1.CAPACITY,
        OptionalLong.of(candidateRootSequence),
        entries);
  }

  private static void requireIndexCapacity(long candidateRootSequence) {
    if (candidateRootSequence > OfflineMarketIdempotencyIndexV1.CAPACITY - 1L) {
      throw new IllegalArgumentException("candidate root sequence exceeds index capacity");
    }
  }

  private static void requireContextComposition(
      OfflineMarketDayOpenCommandV1 command,
      OfflineTickPolicyV1 policy,
      OfflineMarketOpenContextV1 context,
      Optional<OfflineMarketRootV1> previousRoot) {
    OfflineMarketDayOpenInputV1 input = command.openDayInput();
    if (command.schemaVersion() != input.schemaVersion()
        || command.canonicalEncodingVersion() != input.canonicalEncodingVersion()) {
      throw new IllegalArgumentException("command and input versions must agree");
    }
    if (!context.runId().equals(input.runId())
        || !context.openingGenerationId().equals(input.generationId())
        || context.dayId() != input.dayId()
        || !context.instrumentSpec().equals(input.instrumentSpec())
        || !context.identityProjection().equals(input.identityProjection())
        || !context.participantOpenInput().equals(input.participantOpenInput())
        || !context.openingBaseSnapshot().equals(input.openingBaseSnapshot())
        || !context.openingImpactState().equals(input.openingImpactState())
        || !context.fixtureProvenance().equals(input.fixtureProvenance())
        || !context.tickPolicy().equals(policy)) {
      throw new IllegalArgumentException("context must compose the command input and policy");
    }
    long expectedSequence = previousRoot.isPresent() ? previousRoot.get().rootSequence() : -1L;
    Optional<HashRefV1> expectedHash =
        previousRoot.isPresent()
            ? Optional.of(new HashRefV1(previousRoot.get().rootHash().value()))
            : Optional.<HashRefV1>empty();
    if (command.expectedRootSequence() != expectedSequence
        || !optionalHashEquals(command.expectedRootHash(), expectedHash)
        || context.dayOpenRootSequence() != expectedSequence + 1L) {
      throw new IllegalArgumentException("command, context, and previous-root fences must agree");
    }
  }

  private static boolean optionalHashEquals(Optional<HashRefV1> first, Optional<HashRefV1> second) {
    if (first.isPresent() != second.isPresent()) {
      return false;
    }
    return !first.isPresent() || first.get().value().equals(second.get().value());
  }
}
