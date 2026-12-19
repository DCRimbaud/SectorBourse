/*
 * 职责：验证完整的第 2B 阶段离线候选者和已发布的根对象图。 验证器执行对象本地哈希验证、跨对象引用检查、根 不变量、零玩家约束以及开放/勾选/关闭投影规则。它永远不会变异 输入、读取文件或游戏状态、执行策略或时钟查找或授权存储库 出版。预期的无效图返回不可变的 结果而不是 抛出业务异常。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 * 校验：节点排序、跨引用、前序 hash 和根闭包必须全部通过；任一缺口阻止发布。
 */
package org.sectorbourse.modules.market.offlinecycle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.MarketObjectHashVerificationResultV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.MarketObjectKindV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.offlinecycle.OfflineFixtureProvenanceV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineFixtureSourceKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommitHeaderV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagStatusV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDagVerificationResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDaySummaryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDerivedHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectHashVerificationResultV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/**
 * 验证完整的第 2B 阶段离线候选者和已发布的根对象图。
 *
 * <p>验证器执行对象本地哈希验证、跨对象引用检查、根 不变量、零玩家约束以及开放/勾选/关闭投影规则。它永远不会变异 输入、读取文件或游戏状态、执行策略或时钟查找或授权存储库
 * 出版。预期的无效图返回不可变的 {@code INVALID} 结果而不是 抛出业务异常。
 */
public final class OfflineMarketDagIntegrityVerifier {
  /** 创建无状态 DAG 完整性验证器。 */
  public OfflineMarketDagIntegrityVerifier() {}

  /**
   * 验证一名独立的日间开放候选人。
   *
   * @param candidate 日间开放候选人进行验证
   * @return 不可变 DAG 验证结果
   */
  public OfflineMarketDagVerificationResultV1 verifyOpenCandidate(
      OfflineMarketCandidateV1 candidate) {
    if (candidate == null) {
      return invalid(
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE);
    }
    Optional<OfflineMarketDagVerificationResultV1> failure = verifyCandidateObjectHashes(candidate);
    if (failure.isPresent()) {
      return failure.get();
    }
    failure = verifyRootObjectHashes(candidate.root());
    if (failure.isPresent()) {
      return failure.get();
    }
    failure =
        checkCandidateIdentity(
            candidate, OfflineMarketCommandKindV1.OPEN_DAY, OptionalLong.empty());
    if (failure.isPresent()) {
      return failure.get();
    }

    Validator validator = new Validator();
    verifyOpenRelations(validator, candidate);
    verifyPublishedRootRelations(validator, candidate.root());
    return validator.result();
  }

  /**
   * 根据确切的前一个开放日根验证一个蜱候选者。
   *
   * @param previousRoot 当前发布的根
   * @param tickInput 考生使用的完整勾选输入
   * @param candidate 提议的候选蜱
   * @return 不可变 DAG 验证结果
   */
  public OfflineMarketDagVerificationResultV1 verifyTickCandidate(
      OfflineMarketRootV1 previousRoot,
      OfflineMarketTickInputV1 tickInput,
      OfflineMarketCandidateV1 candidate) {
    if (previousRoot == null || tickInput == null || candidate == null) {
      return invalid(
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE);
    }
    OfflineMarketDagVerificationResultV1 previousResult = verifyPublishedRoot(previousRoot);
    if (previousResult.status() == OfflineMarketDagStatusV1.INVALID) {
      return previousResult;
    }
    Optional<OfflineMarketDagVerificationResultV1> failure = verifyCandidateObjectHashes(candidate);
    if (failure.isPresent()) {
      return failure.get();
    }
    failure = verifyRootObjectHashes(candidate.root());
    if (failure.isPresent()) {
      return failure.get();
    }
    failure = verifyTickObjectHashes(tickInput);
    if (failure.isPresent()) {
      return failure.get();
    }
    failure =
        checkCandidateIdentity(
            candidate, OfflineMarketCommandKindV1.PROCESS_TICK, OptionalLong.of(tickInput.tick()));
    if (failure.isPresent()) {
      return failure.get();
    }
    NonGenesisHashRefV1 expectedTickPayloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            tickInput.schemaVersion(),
            tickInput.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.PROCESS_TICK,
            tickInput.tickInputHash());
    failure = checkCandidatePayload(candidate, expectedTickPayloadHash);
    if (failure.isPresent()) {
      return failure.get();
    }

    Validator validator = new Validator();
    verifyTickRelations(validator, previousRoot, tickInput, candidate);
    verifyPublishedRootRelations(validator, candidate.root());
    return validator.result();
  }

  /**
   * 根据确切的前一个开放日根验证一天收盘候选者。
   *
   * @param previousRoot 当前发布的开放日根
   * @param closeInput 候选人使用的完整关闭输入
   * @param candidate 提议的接近候选人
   * @return 不可变 DAG 验证结果
   */
  public OfflineMarketDagVerificationResultV1 verifyCloseCandidate(
      OfflineMarketRootV1 previousRoot,
      OfflineMarketDayCloseInputV1 closeInput,
      OfflineMarketCandidateV1 candidate) {
    if (previousRoot == null || closeInput == null || candidate == null) {
      return invalid(
          OfflineMarketReasonCodeV1.INVALID_FIELD,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE);
    }
    OfflineMarketDagVerificationResultV1 previousResult = verifyPublishedRoot(previousRoot);
    if (previousResult.status() == OfflineMarketDagStatusV1.INVALID) {
      return previousResult;
    }
    Optional<OfflineMarketDagVerificationResultV1> failure = verifyCandidateObjectHashes(candidate);
    if (failure.isPresent()) {
      return failure.get();
    }
    failure = verifyRootObjectHashes(candidate.root());
    if (failure.isPresent()) {
      return failure.get();
    }
    failure = verifyCloseObjectHashes(closeInput);
    if (failure.isPresent()) {
      return failure.get();
    }
    failure =
        checkCandidateIdentity(
            candidate,
            OfflineMarketCommandKindV1.CLOSE_DAY,
            OptionalLong.of(closeInput.eventTick()));
    if (failure.isPresent()) {
      return failure.get();
    }
    NonGenesisHashRefV1 expectedClosePayloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            closeInput.schemaVersion(),
            closeInput.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.CLOSE_DAY,
            closeInput.closeInputHash());
    failure = checkCandidatePayload(candidate, expectedClosePayloadHash);
    if (failure.isPresent()) {
      return failure.get();
    }

    Validator validator = new Validator();
    verifyCloseRelations(validator, previousRoot, closeInput, candidate);
    verifyPublishedRootRelations(validator, candidate.root());
    return validator.result();
  }

  /**
   * 验证一个已发布的根及其保留的每个不可变对象。
   *
   * @param root 发布线下市场根进行验证
   * @return 不可变 DAG 验证结果
   */
  public OfflineMarketDagVerificationResultV1 verifyPublishedRoot(OfflineMarketRootV1 root) {
    if (root == null) {
      return invalid(
          OfflineMarketReasonCodeV1.INVALID_FIELD, OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    }
    Optional<OfflineMarketDagVerificationResultV1> failure = verifyRootObjectHashes(root);
    if (failure.isPresent()) {
      return failure.get();
    }
    Validator validator = new Validator();
    verifyPublishedRootRelations(validator, root);
    return validator.result();
  }

  private static Optional<OfflineMarketDagVerificationResultV1> verifyCandidateObjectHashes(
      OfflineMarketCandidateV1 candidate) {
    return firstHashFailure(
        Arrays.asList(
            hashCheck(OfflineMarketObjectHashVerifier.verifyCommitHeader(candidate.header())),
            hashCheck(OfflineMarketObjectHashVerifier.verifyReceipt(candidate.receipt())),
            hashCheck(OfflineMarketObjectHashVerifier.verifyIdempotencyEntry(candidate.entry())),
            hashCheck(OfflineMarketObjectHashVerifier.verifyCandidate(candidate))));
  }

  private static Optional<OfflineMarketDagVerificationResultV1> verifyRootObjectHashes(
      OfflineMarketRootV1 root) {
    if (root == null) {
      return Optional.of(
          invalid(
              OfflineMarketReasonCodeV1.INVALID_FIELD,
              OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT));
    }
    List<HashCheckV1> results = new ArrayList<HashCheckV1>();
    OfflineMarketOpenContextV1 context = root.currentOpenContext();
    results.add(hashCheck(MarketObjectHashVerifier.verifyInstrumentSpec(context.instrumentSpec())));
    results.add(
        hashCheck(OfflineMarketObjectHashVerifier.verifyProvenance(context.fixtureProvenance())));
    results.add(
        hashCheck(
            OfflineMarketObjectHashVerifier.verifyIdentityProjection(
                context.identityProjection())));
    results.add(
        hashCheck(
            MarketObjectHashVerifier.verifyParticipantOpenInput(context.participantOpenInput())));
    results.add(
        hashCheck(
            MarketObjectHashVerifier.verifyMarketBaseSnapshot(context.openingBaseSnapshot())));
    results.add(
        hashCheck(MarketObjectHashVerifier.verifyImpactState(context.openingImpactState())));
    results.add(hashCheck(OfflineMarketObjectHashVerifier.verifyTickPolicy(context.tickPolicy())));
    results.add(hashCheck(OfflineMarketObjectHashVerifier.verifyOpenContext(context)));
    results.add(
        hashCheck(MarketObjectHashVerifier.verifyMarketBaseSnapshot(root.currentBaseSnapshot())));
    results.add(hashCheck(MarketObjectHashVerifier.verifyImpactState(root.currentImpactState())));
    results.add(
        hashCheck(
            MarketObjectHashVerifier.verifyLiquidityDayState(root.currentLiquidityDayState())));
    if (root.currentLiquiditySnapshot().isPresent()) {
      results.add(
          hashCheck(
              MarketObjectHashVerifier.verifyLiquiditySnapshot(
                  root.currentLiquiditySnapshot().get())));
    }
    if (root.lastClosedDaySummary().isPresent()) {
      results.add(
          hashCheck(
              OfflineMarketObjectHashVerifier.verifyDaySummary(root.lastClosedDaySummary().get())));
    }
    for (OfflineMarketIdempotencyEntryV1 entry : root.idempotencyIndex().entries()) {
      results.add(hashCheck(OfflineMarketObjectHashVerifier.verifyReceipt(entry.receipt())));
      results.add(hashCheck(OfflineMarketObjectHashVerifier.verifyIdempotencyEntry(entry)));
    }
    results.add(
        hashCheck(OfflineMarketObjectHashVerifier.verifyIdempotencyIndex(root.idempotencyIndex())));
    results.add(hashCheck(OfflineMarketObjectHashVerifier.verifyRoot(root)));
    return firstHashFailure(results);
  }

  private static Optional<OfflineMarketDagVerificationResultV1> verifyTickObjectHashes(
      OfflineMarketTickInputV1 tickInput) {
    return firstHashFailure(
        Arrays.asList(
            hashCheck(
                MarketObjectHashVerifier.verifyMarketBaseSnapshot(tickInput.marketBaseSnapshot())),
            hashCheck(
                MarketObjectHashVerifier.verifyParticipantLiquidityInput(
                    tickInput.participantLiquidityInput())),
            hashCheck(
                MarketObjectHashVerifier.verifyLiquiditySnapshot(tickInput.liquiditySnapshot())),
            hashCheck(MarketObjectHashVerifier.verifyImpactState(tickInput.impactState())),
            hashCheck(
                MarketObjectHashVerifier.verifyLiquidityDayState(tickInput.liquidityDayState())),
            hashCheck(OfflineMarketObjectHashVerifier.verifyTickInput(tickInput))));
  }

  private static Optional<OfflineMarketDagVerificationResultV1> verifyCloseObjectHashes(
      OfflineMarketDayCloseInputV1 closeInput) {
    return firstHashFailure(
        Arrays.asList(
            hashCheck(OfflineMarketObjectHashVerifier.verifyDaySummary(closeInput.daySummary())),
            hashCheck(OfflineMarketObjectHashVerifier.verifyDayCloseInput(closeInput))));
  }

  private static Optional<OfflineMarketDagVerificationResultV1> firstHashFailure(
      List<HashCheckV1> results) {
    for (HashCheckV1 result : results) {
      if (result.status() == OfflineMarketVerificationStatusV1.MISMATCH) {
        return Optional.of(
            invalid(
                OfflineMarketReasonCodeV1.HASH_MISMATCH,
                result.objectKind(),
                Optional.of(result.recomputedHash()),
                Optional.of(result.storedHash())));
      }
    }
    return Optional.empty();
  }

  private static HashCheckV1 hashCheck(MarketObjectHashVerificationResultV1 result) {
    return new HashCheckV1(
        result.status(),
        coreObjectKind(result.objectKind()),
        result.storedHash(),
        result.recomputedHash());
  }

  private static HashCheckV1 hashCheck(OfflineMarketObjectHashVerificationResultV1 result) {
    return new HashCheckV1(
        result.status(), result.objectKind(), result.storedHash(), result.recomputedHash());
  }

  private static OfflineMarketObjectKindV1 coreObjectKind(MarketObjectKindV1 objectKind) {
    switch (objectKind) {
      case INSTRUMENT_SPEC:
        return OfflineMarketObjectKindV1.INSTRUMENT_SPEC;
      case MARKET_BASE_SNAPSHOT:
        return OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT;
      case PARTICIPANT_OPEN_INPUT:
        return OfflineMarketObjectKindV1.PARTICIPANT_OPEN_INPUT;
      case PARTICIPANT_LIQUIDITY_INPUT:
        return OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT;
      case IMPACT_STATE:
        return OfflineMarketObjectKindV1.IMPACT_STATE;
      case LIQUIDITY_SNAPSHOT:
        return OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT;
      case LIQUIDITY_DAY_STATE:
        return OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE;
      default:
        throw new IllegalArgumentException("unsupported core market object kind");
    }
  }

  private static Optional<OfflineMarketDagVerificationResultV1> checkCandidateIdentity(
      OfflineMarketCandidateV1 candidate,
      OfflineMarketCommandKindV1 expectedKind,
      OptionalLong expectedEventTick) {
    Validator validator = new Validator();
    OfflineMarketCommitHeaderV1 header = candidate.header();
    OfflineMarketRootV1 root = candidate.root();
    OfflineMarketCommandReceiptV1 receipt = candidate.receipt();
    OfflineMarketIdempotencyEntryV1 entry = candidate.entry();

    validator.require(
        header.commandKind() == expectedKind,
        OfflineMarketReasonCodeV1.INVALID_FIELD,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header.eventTick().equals(expectedEventTick),
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        receipt.commandKind() == expectedKind && entry.commandKind() == expectedKind,
        OfflineMarketReasonCodeV1.INVALID_FIELD,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMAND_RECEIPT);
    validator.require(
        header.commitId().value().equals(receipt.commitId().value())
            && header.commitId().value().equals(entry.commitId().value()),
        OfflineMarketReasonCodeV1.COMMIT_ID_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        OfflineMarketDerivedHashVerifier.matchesCommitId(
            header.commitId(),
            candidate.schemaVersion(),
            candidate.canonicalEncodingVersion(),
            header.requestKeyHash(),
            header.payloadHash(),
            root.previousRootSequence(),
            root.previousRootHash()),
        OfflineMarketReasonCodeV1.PUBLISH_EXPECTATION_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header.requestKeyHash().value().equals(receipt.requestKeyHash().value())
            && header.requestKeyHash().value().equals(entry.requestKeyHash().value()),
        OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header.payloadHash().value().equals(receipt.payloadHash().value())
            && header.payloadHash().value().equals(entry.payloadHash().value()),
        OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header.headerHash().value().equals(receipt.headerHash().value())
            && header.headerHash().value().equals(entry.headerHash().value()),
        OfflineMarketReasonCodeV1.CANDIDATE_HASH_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        entry.receipt().equals(receipt),
        OfflineMarketReasonCodeV1.INVALID_FIELD,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    validator.require(
        entry.eventTick().equals(header.eventTick())
            && entry.eventTick().equals(receipt.eventTick()),
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    validator.require(
        header.candidateRootSequence() == root.rootSequence()
            && receipt.committedRootSequence() == root.rootSequence()
            && entry.entrySequence() == root.rootSequence(),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        header.candidatePhase() == root.phase() && receipt.committedPhase() == root.phase(),
        OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        header.dayId() == root.currentDayId() && receipt.committedDayId() == root.currentDayId(),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        header.inputGenerationId().equals(root.generationId()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header.previousRootSequence() == root.previousRootSequence()
            && receipt.previousRootSequence() == root.previousRootSequence()
            && sameOptionalHash(header.previousRootHash(), root.previousRootHash())
            && sameOptionalHash(receipt.previousRootHash(), root.previousRootHash()),
        OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        expectedKind == OfflineMarketCommandKindV1.CLOSE_DAY
            ? !entry.businessInputKeyHash().isPresent() && !entry.businessInputHash().isPresent()
            : entry.businessInputKeyHash().isPresent() && entry.businessInputHash().isPresent(),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    verifyHeaderOutputs(validator, header, root);
    verifyIndexLastEntry(validator, root, entry);
    return validator.optionalResult();
  }

  private static Optional<OfflineMarketDagVerificationResultV1> checkCandidatePayload(
      OfflineMarketCandidateV1 candidate, NonGenesisHashRefV1 expectedPayload) {
    if (!candidate.header().payloadHash().value().equals(expectedPayload.value())) {
      return Optional.of(
          invalid(
              OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT,
              OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER,
              Optional.of(expectedPayload),
              Optional.of(candidate.header().payloadHash())));
    }
    return Optional.empty();
  }

  private static void verifyHeaderOutputs(
      Validator validator, OfflineMarketCommitHeaderV1 header, OfflineMarketRootV1 root) {
    validator.require(
        header
            .outputOpenContextHash()
            .value()
            .equals(root.currentOpenContext().openContextHash().value()),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header
            .outputBaseSnapshotHash()
            .value()
            .equals(root.currentBaseSnapshot().marketBaseSnapshotHash()),
        OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        sameOptionalHash(
            header.outputLiquiditySnapshotHash(),
            root.currentLiquiditySnapshot().isPresent()
                ? Optional.<HashRefV1>of(
                    new HashRefV1(root.currentLiquiditySnapshot().get().snapshotHash()))
                : Optional.<HashRefV1>empty()),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header.outputImpactStateHash().value().equals(root.currentImpactState().impactStateHash()),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        header
            .outputLiquidityDayStateHash()
            .value()
            .equals(root.currentLiquidityDayState().liquidityDayStateHash()),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    validator.require(
        sameOptionalHash(
            header.outputDaySummaryHash(),
            root.lastClosedDaySummary().isPresent()
                ? Optional.<HashRefV1>of(
                    new HashRefV1(root.lastClosedDaySummary().get().summaryHash().value()))
                : Optional.<HashRefV1>empty()),
        OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
  }

  private static void verifyIndexLastEntry(
      Validator validator,
      OfflineMarketRootV1 root,
      OfflineMarketIdempotencyEntryV1 candidateEntry) {
    List<OfflineMarketIdempotencyEntryV1> entries = root.idempotencyIndex().entries();
    validator.require(
        !entries.isEmpty() && entries.get(entries.size() - 1).equals(candidateEntry),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
  }

  private static void verifyOpenRelations(Validator validator, OfflineMarketCandidateV1 candidate) {
    OfflineMarketRootV1 root = candidate.root();
    OfflineMarketOpenContextV1 context = root.currentOpenContext();
    InstrumentSpec spec = context.instrumentSpec();
    MarketBaseSnapshot base = context.openingBaseSnapshot();
    ParticipantOpenInput participant = context.participantOpenInput();
    ImpactState impact = context.openingImpactState();
    OfflineTickPolicyV1 policy = context.tickPolicy();
    OfflineFixtureProvenanceV1 provenance = context.fixtureProvenance();
    LiquidityDayState dayState = root.currentLiquidityDayState();

    validator.require(
        root.rootSequence() == context.dayOpenRootSequence(),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT);
    validator.require(
        root.phase() == OfflineMarketPhaseV1.DAY_OPEN
            && root.nextTick() == 0L
            && !root.lastProcessedTick().isPresent()
            && !root.currentLiquiditySnapshot().isPresent(),
        OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        root.currentBaseSnapshot().equals(base) && root.currentImpactState().equals(impact),
        OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        base.instrumentId().equals(spec.instrumentId())
            && base.instrumentSpecHash().equals(spec.instrumentSpecHash()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
    validator.require(
        participant.marketOpenBaseSnapshotHash().equals(base.marketBaseSnapshotHash()),
        OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_OPEN_INPUT);
    validator.require(
        participant.instrumentId().equals(spec.instrumentId())
            && participant.instrumentSpecHash().equals(spec.instrumentSpecHash())
            && participant.dayId() == base.dayId()
            && participant.generationId().equals(base.generationId()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_OPEN_INPUT);
    validator.require(
        impact.instrumentId().equals(spec.instrumentId()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.IMPACT_STATE);
    validator.require(
        dayState.instrumentId().equals(spec.instrumentId())
            && dayState.dayId() == context.dayId()
            && dayState.generationId().equals(context.openingGenerationId())
            && dayState.participantOpenInputId().equals(participant.inputId())
            && dayState.participantOpenInputHash().equals(participant.inputHash())
            && dayState.tickCursor() == 0L,
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    verifyPolicyProjection(validator, policy, dayState);
    validateProvenance(validator, provenance);
    validator.require(
        spec.status() == InstrumentStatus.ACTIVE,
        OfflineMarketReasonCodeV1.INSTRUMENT_STATUS_NOT_ACTIVE,
        OfflineMarketObjectKindV1.INSTRUMENT_SPEC);
    validator.require(
        context.openingInstrumentAvailability() == base.instrumentAvailability(),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT);
    validator.require(
        context.identityProjection().instrumentId().equals(spec.instrumentId()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.ISSUER_INSTRUMENT_IDENTITY_PROJECTION);

    OfflineMarketDayOpenInputV1 projectedOpenInput =
        OfflineMarketDayOpenInputV1.create(
            context.schemaVersion(),
            context.canonicalEncodingVersion(),
            context.runId(),
            context.openingGenerationId(),
            context.dayId(),
            spec,
            context.identityProjection(),
            policy.policyId(),
            policy.policyVersion(),
            participant,
            base,
            impact,
            dayState,
            provenance);
    NonGenesisHashRefV1 expectedPayloadHash =
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
            context.schemaVersion(),
            context.canonicalEncodingVersion(),
            OfflineMarketCommandKindV1.OPEN_DAY,
            projectedOpenInput.openInputHash());
    validator.require(
        candidate.header().payloadHash().value().equals(expectedPayloadHash.value()),
        OfflineMarketReasonCodeV1.REQUEST_KEY_PAYLOAD_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_INPUT);
    if (candidate.entry().businessInputHash().isPresent()) {
      validator.require(
          candidate
              .entry()
              .businessInputHash()
              .get()
              .value()
              .equals(projectedOpenInput.participantOpenInput().inputHash()),
          OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_INPUT);
    }

    if (root.rootSequence() == 0L) {
      validator.require(
          !root.lastClosedDaySummary().isPresent()
              && !participant.previousDaySummaryHash().isPresent()
              && base.tick() == 0L
              && base.previousMarketBaseSnapshotHash()
                  .equals(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH),
          OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    } else {
      validator.require(
          root.lastClosedDaySummary().isPresent(),
          OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_REQUIRED,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
      if (root.lastClosedDaySummary().isPresent()) {
        OfflineMarketDaySummaryV1 previousSummary = root.lastClosedDaySummary().get();
        validator.require(
            previousSummary.dayId() + 1L == context.dayId()
                && participant.previousDaySummaryHash().isPresent()
                && participant
                    .previousDaySummaryHash()
                    .get()
                    .equals(previousSummary.summaryHash().value())
                && base.previousMarketBaseSnapshotHash()
                    .equals(previousSummary.closingBaseSnapshotHash().value()),
            OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
      }
    }
  }

  private static void verifyTickRelations(
      Validator validator,
      OfflineMarketRootV1 previousRoot,
      OfflineMarketTickInputV1 tickInput,
      OfflineMarketCandidateV1 candidate) {
    OfflineMarketRootV1 root = candidate.root();
    OfflineMarketOpenContextV1 context = previousRoot.currentOpenContext();
    InstrumentSpec spec = context.instrumentSpec();

    validator.require(
        previousRoot.phase() == OfflineMarketPhaseV1.DAY_OPEN,
        OfflineMarketReasonCodeV1.DAY_NOT_OPEN,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        previousRoot.nextTick() < previousRoot.currentLiquidityDayState().ticksPerDay(),
        OfflineMarketReasonCodeV1.DAY_TICKS_EXHAUSTED,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    validator.require(
        tickInput.tick() == previousRoot.nextTick(),
        OfflineMarketReasonCodeV1.TICK_OUT_OF_ORDER,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_INPUT);
    verifyContextReferences(
        validator,
        previousRoot,
        tickInput.openContextHash(),
        tickInput.identityProjectionHash(),
        tickInput.policyHash(),
        tickInput.fixtureProvenanceHash());
    validator.require(
        tickInput.generationId().equals(context.openingGenerationId())
            && tickInput.dayId() == previousRoot.currentDayId(),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_INPUT);

    MarketBaseSnapshot base = tickInput.marketBaseSnapshot();
    ParticipantLiquidityInput participant = tickInput.participantLiquidityInput();
    LiquiditySnapshot snapshot = tickInput.liquiditySnapshot();
    ImpactState impact = tickInput.impactState();
    LiquidityDayState dayState = tickInput.liquidityDayState();

    validator.require(
        base.instrumentId().equals(spec.instrumentId())
            && base.instrumentSpecHash().equals(spec.instrumentSpecHash())
            && base.dayId() == previousRoot.currentDayId()
            && base.generationId().equals(context.openingGenerationId())
            && base.tick() == tickInput.tick(),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
    verifyTickBaseReference(validator, previousRoot, tickInput, base);
    validator.require(
        participant.openInputId().equals(context.participantOpenInput().inputId())
            && participant.openInputHash().equals(context.participantOpenInput().inputHash()),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT);
    validator.require(
        participant.instrumentId().equals(spec.instrumentId())
            && participant.dayId() == previousRoot.currentDayId()
            && participant.tick() == tickInput.tick()
            && participant.generationId().equals(context.openingGenerationId()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT);
    validator.require(
        participant.marketBaseSnapshotHash().equals(base.marketBaseSnapshotHash()),
        OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT);
    validator.require(
        participant
            .previousLiquiditySnapshotHash()
            .equals(previousLiquidityHash(previousRoot).value()),
        OfflineMarketReasonCodeV1.PREVIOUS_LIQUIDITY_HASH_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT);
    validator.require(
        sameParticipantContext(context.participantOpenInput(), participant),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT);
    NonGenesisHashRefV1 expectedBusinessInputKeyHash =
        OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashTick(
            tickInput.schemaVersion(),
            tickInput.canonicalEncodingVersion(),
            participant.instrumentId(),
            tickInput.dayId(),
            tickInput.tick(),
            tickInput.generationId(),
            participant.schemaVersion());
    validator.require(
        candidate.entry().businessInputKeyHash().isPresent()
            && candidate
                .entry()
                .businessInputKeyHash()
                .get()
                .value()
                .equals(expectedBusinessInputKeyHash.value()),
        OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    validator.require(
        candidate.entry().businessInputHash().isPresent()
            && candidate.entry().businessInputHash().get().value().equals(participant.inputHash()),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    verifySnapshotProjection(
        validator, context, base, participant, snapshot, impact, dayState, tickInput.tick());

    validator.require(
        root.rootSequence() == previousRoot.rootSequence() + 1L
            && root.previousRootSequence() == previousRoot.rootSequence()
            && root.previousRootHash().isPresent()
            && root.previousRootHash().get().value().equals(previousRoot.rootHash().value()),
        OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        root.phase() == OfflineMarketPhaseV1.DAY_OPEN
            && root.currentDayId() == previousRoot.currentDayId()
            && root.generationId().equals(previousRoot.generationId())
            && root.currentOpenContext().equals(context)
            && root.currentBaseSnapshot().equals(base)
            && root.currentLiquiditySnapshot().isPresent()
            && root.currentLiquiditySnapshot().get().equals(snapshot)
            && root.currentImpactState().equals(impact)
            && root.currentLiquidityDayState().equals(dayState)
            && root.lastClosedDaySummary().equals(previousRoot.lastClosedDaySummary())
            && root.nextTick() == tickInput.tick() + 1L
            && root.lastProcessedTick().equals(OptionalLong.of(tickInput.tick())),
        OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    List<OfflineMarketIdempotencyEntryV1> rootEntries = root.idempotencyIndex().entries();
    List<OfflineMarketIdempotencyEntryV1> previousEntries =
        previousRoot.idempotencyIndex().entries();
    validator.require(
        rootEntries.size() == previousEntries.size() + 1,
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
    if (rootEntries.size() == previousEntries.size() + 1) {
      for (int index = 0; index < previousEntries.size(); index++) {
        validator.require(
            rootEntries.get(index).equals(previousEntries.get(index)),
            OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
      }
    }
  }

  private static void verifyCloseRelations(
      Validator validator,
      OfflineMarketRootV1 previousRoot,
      OfflineMarketDayCloseInputV1 closeInput,
      OfflineMarketCandidateV1 candidate) {
    OfflineMarketRootV1 root = candidate.root();
    OfflineMarketOpenContextV1 context = previousRoot.currentOpenContext();
    int ticksPerDay = previousRoot.currentLiquidityDayState().ticksPerDay();

    validator.require(
        previousRoot.phase() == OfflineMarketPhaseV1.DAY_OPEN,
        OfflineMarketReasonCodeV1.DAY_NOT_OPEN,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        previousRoot.currentLiquidityDayState().tickCursor() == ticksPerDay,
        OfflineMarketReasonCodeV1.DAY_CLOSE_BEFORE_ALL_TICKS,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    validator.require(
        previousRoot.lastProcessedTick().isPresent()
            && previousRoot.lastProcessedTick().getAsLong() == ticksPerDay - 1L
            && closeInput.eventTick() == ticksPerDay - 1L
            && candidate.header().eventTick().isPresent()
            && candidate.header().eventTick().getAsLong() == closeInput.eventTick()
            && candidate.receipt().eventTick().isPresent()
            && candidate.receipt().eventTick().getAsLong() == closeInput.eventTick()
            && candidate.entry().eventTick().isPresent()
            && candidate.entry().eventTick().getAsLong() == closeInput.eventTick(),
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_INPUT);
    verifyContextReferences(
        validator,
        previousRoot,
        closeInput.openContextHash(),
        closeInput.identityProjectionHash(),
        closeInput.policyHash(),
        closeInput.fixtureProvenanceHash());
    validator.require(
        closeInput.generationId().equals(context.openingGenerationId())
            && closeInput.dayId() == previousRoot.currentDayId()
            && closeInput
                .expectedDayStateHash()
                .value()
                .equals(previousRoot.currentLiquidityDayState().liquidityDayStateHash())
            && sameOptionalHash(
                closeInput.expectedLastSnapshotHash(),
                previousRoot.currentLiquiditySnapshot().isPresent()
                    ? Optional.<HashRefV1>of(
                        new HashRefV1(previousRoot.currentLiquiditySnapshot().get().snapshotHash()))
                    : Optional.<HashRefV1>empty()),
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_INPUT);

    OfflineMarketDaySummaryV1 summary = closeInput.daySummary();
    long expectedSummarySequence =
        previousRoot.lastClosedDaySummary().isPresent()
            ? previousRoot.lastClosedDaySummary().get().summarySequence() + 1L
            : 0L;
    validator.require(
        summary.summarySequence() == expectedSummarySequence,
        OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
    validator.require(
        previousRoot.lastClosedDaySummary().isPresent()
            ? summary.previousSummaryHash().isPresent()
                && summary
                    .previousSummaryHash()
                    .get()
                    .value()
                    .equals(previousRoot.lastClosedDaySummary().get().summaryHash().value())
            : !summary.previousSummaryHash().isPresent(),
        OfflineMarketReasonCodeV1.PREVIOUS_DAY_SUMMARY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
    validator.require(
        summary.generationId().equals(previousRoot.generationId())
            && summary.dayId() == previousRoot.currentDayId()
            && summary.dayOpenRootSequence() == context.dayOpenRootSequence()
            && summary.dayCloseRootSequence() == root.rootSequence(),
        OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);

    LiquiditySnapshot snapshot = previousRoot.currentLiquiditySnapshot().get();
    validator.require(
        summary.openContextHash().value().equals(context.openContextHash().value())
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
                .equals(previousRoot.currentBaseSnapshot().marketBaseSnapshotHash())
            && summary
                .openingImpactStateHash()
                .value()
                .equals(context.openingImpactState().impactStateHash())
            && summary
                .closingImpactStateHash()
                .value()
                .equals(previousRoot.currentImpactState().impactStateHash())
            && summary.finalLiquiditySnapshotHash().value().equals(snapshot.snapshotHash())
            && summary
                .closingLiquidityDayStateHash()
                .value()
                .equals(previousRoot.currentLiquidityDayState().liquidityDayStateHash())
            && summary
                .fixtureProvenanceHash()
                .value()
                .equals(context.fixtureProvenance().provenanceHash().value())
            && summary.tickPolicyHash().value().equals(context.tickPolicy().policyHash().value()),
        OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);

    validator.require(
        root.rootSequence() == previousRoot.rootSequence() + 1L
            && root.previousRootSequence() == previousRoot.rootSequence()
            && root.previousRootHash().isPresent()
            && root.previousRootHash().get().value().equals(previousRoot.rootHash().value())
            && root.phase() == OfflineMarketPhaseV1.DAY_CLOSED
            && root.generationId().equals(previousRoot.generationId())
            && root.currentDayId() == previousRoot.currentDayId()
            && root.currentOpenContext().equals(previousRoot.currentOpenContext())
            && root.currentBaseSnapshot().equals(previousRoot.currentBaseSnapshot())
            && root.currentLiquiditySnapshot().equals(previousRoot.currentLiquiditySnapshot())
            && root.currentImpactState().equals(previousRoot.currentImpactState())
            && root.currentLiquidityDayState().equals(previousRoot.currentLiquidityDayState())
            && root.lastClosedDaySummary().isPresent()
            && root.lastClosedDaySummary().get().equals(summary)
            && root.nextTick() == ticksPerDay
            && root.lastProcessedTick().equals(previousRoot.lastProcessedTick()),
        OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    List<OfflineMarketIdempotencyEntryV1> rootEntries = root.idempotencyIndex().entries();
    List<OfflineMarketIdempotencyEntryV1> previousEntries =
        previousRoot.idempotencyIndex().entries();
    validator.require(
        rootEntries.size() == previousEntries.size() + 1,
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
    if (rootEntries.size() == previousEntries.size() + 1) {
      for (int index = 0; index < previousEntries.size(); index++) {
        validator.require(
            rootEntries.get(index).equals(previousEntries.get(index)),
            OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
      }
    }
  }

  private static void verifyPublishedRootRelations(Validator validator, OfflineMarketRootV1 root) {
    OfflineMarketOpenContextV1 context = root.currentOpenContext();
    InstrumentSpec spec = context.instrumentSpec();
    MarketBaseSnapshot base = root.currentBaseSnapshot();
    ImpactState impact = root.currentImpactState();
    LiquidityDayState dayState = root.currentLiquidityDayState();
    OfflineTickPolicyV1 policy = context.tickPolicy();

    validator.require(
        root.generationId().equals(context.openingGenerationId())
            && root.currentDayId() == context.dayId()
            && context.dayOpenRootSequence() >= 0L
            && context.dayOpenRootSequence() <= root.rootSequence(),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        root.rootSequence() == 0L
            ? root.previousRootSequence() == -1L && !root.previousRootHash().isPresent()
            : root.previousRootSequence() == root.rootSequence() - 1L
                && root.previousRootHash().isPresent(),
        OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    validator.require(
        context.openingInstrumentAvailability()
            == context.openingBaseSnapshot().instrumentAvailability(),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT);
    validator.require(
        spec.status() == InstrumentStatus.ACTIVE,
        OfflineMarketReasonCodeV1.INSTRUMENT_STATUS_NOT_ACTIVE,
        OfflineMarketObjectKindV1.INSTRUMENT_SPEC);
    validator.require(
        context.identityProjection().instrumentId().equals(spec.instrumentId()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.ISSUER_INSTRUMENT_IDENTITY_PROJECTION);
    validator.require(
        context.participantOpenInput().instrumentId().equals(spec.instrumentId())
            && context.participantOpenInput().instrumentSpecHash().equals(spec.instrumentSpecHash())
            && context.participantOpenInput().dayId() == root.currentDayId()
            && context.participantOpenInput().generationId().equals(root.generationId()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.PARTICIPANT_OPEN_INPUT);
    validator.require(
        base.instrumentId().equals(spec.instrumentId())
            && base.instrumentSpecHash().equals(spec.instrumentSpecHash())
            && base.dayId() == root.currentDayId()
            && base.generationId().equals(root.generationId()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
    validator.require(
        impact.instrumentId().equals(spec.instrumentId()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.IMPACT_STATE);
    validator.require(
        dayState.instrumentId().equals(spec.instrumentId())
            && dayState.dayId() == root.currentDayId()
            && dayState.generationId().equals(root.generationId())
            && dayState.participantOpenInputId().equals(context.participantOpenInput().inputId())
            && dayState
                .participantOpenInputHash()
                .equals(context.participantOpenInput().inputHash()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    verifyPolicyProjection(validator, policy, dayState);
    validateProvenance(validator, context.fixtureProvenance());
    verifyZeroPlayerConstraints(validator, dayState, root.currentLiquiditySnapshot(), impact);

    validator.require(
        root.nextTick() == dayState.tickCursor()
            && root.nextTick() >= 0L
            && root.nextTick() <= OfflineTickPolicyV1.MAX_TICKS_PER_DAY
            && dayState.ticksPerDay() <= OfflineTickPolicyV1.MAX_TICKS_PER_DAY,
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    if (root.nextTick() == 0L) {
      validator.require(
          !root.lastProcessedTick().isPresent()
              && !root.currentLiquiditySnapshot().isPresent()
              && base.equals(context.openingBaseSnapshot())
              && base.tick() == 0L,
          OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    } else {
      validator.require(
          root.lastProcessedTick().isPresent()
              && root.lastProcessedTick().getAsLong() == root.nextTick() - 1L
              && root.currentLiquiditySnapshot().isPresent()
              && root.currentLiquiditySnapshot().get().tick() == root.nextTick() - 1L
              && base.tick() == root.nextTick() - 1L,
          OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    }
    if (root.currentLiquiditySnapshot().isPresent()) {
      verifyPublishedSnapshotProjection(
          validator, context, base, root.currentLiquiditySnapshot().get(), impact, dayState);
    }

    verifyRootIndex(validator, root);
    verifyRootSummary(validator, root);
    verifyOpeningPreviousReferences(validator, root);
    if (root.phase() == OfflineMarketPhaseV1.DAY_CLOSED) {
      validator.require(
          root.nextTick() == dayState.ticksPerDay()
              && root.lastProcessedTick().isPresent()
              && root.lastProcessedTick().getAsLong() == dayState.ticksPerDay() - 1L
              && root.lastClosedDaySummary().isPresent()
              && root.lastClosedDaySummary().get().dayId() == root.currentDayId()
              && root.lastClosedDaySummary().get().dayCloseRootSequence() == root.rootSequence(),
          OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
    }
  }

  private static void verifyRootIndex(Validator validator, OfflineMarketRootV1 root) {
    OfflineMarketIdempotencyIndexV1 index = root.idempotencyIndex();
    List<OfflineMarketIdempotencyEntryV1> entries = index.entries();
    validator.require(
        index.capacity() == OfflineMarketIdempotencyIndexV1.CAPACITY
            && entries.size() == root.rootSequence() + 1L
            && entries.size() <= OfflineMarketIdempotencyIndexV1.CAPACITY
            && index.lastEntrySequence().isPresent()
            && index.lastEntrySequence().getAsLong() == root.rootSequence(),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
    for (int position = 0; position < entries.size(); position++) {
      OfflineMarketIdempotencyEntryV1 entry = entries.get(position);
      validator.require(
          entry.entrySequence() == position
              && entry.receipt().committedRootSequence() == position
              && entry.receipt().previousRootSequence() == position - 1L
              && entry.commitId().value().equals(entry.receipt().commitId().value())
              && entry.requestKeyHash().value().equals(entry.receipt().requestKeyHash().value())
              && entry.payloadHash().value().equals(entry.receipt().payloadHash().value())
              && entry.headerHash().value().equals(entry.receipt().headerHash().value())
              && entry.commandKind() == entry.receipt().commandKind()
              && commandPhaseCompatible(entry.commandKind(), entry.receipt().committedPhase())
              && entry.eventTick().equals(entry.receipt().eventTick()),
          OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    }
    long openAnchor = root.currentOpenContext().dayOpenRootSequence();
    boolean openAnchorValid = openAnchor >= 0L && openAnchor < entries.size();
    if (openAnchorValid) {
      OfflineMarketIdempotencyEntryV1 anchor = entries.get((int) openAnchor);
      openAnchorValid =
          anchor.commandKind() == OfflineMarketCommandKindV1.OPEN_DAY
              && anchor.receipt().committedDayId() == root.currentDayId();
    }
    validator.require(
        openAnchorValid,
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT);
    if (!entries.isEmpty()) {
      OfflineMarketIdempotencyEntryV1 last = entries.get(entries.size() - 1);
      validator.require(
          last.entrySequence() == root.rootSequence()
              && last.receipt().committedRootSequence() == root.rootSequence()
              && last.receipt().committedDayId() == root.currentDayId()
              && last.receipt().committedPhase() == root.phase(),
          OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
      validator.require(
          lastEntryMatchesRoot(root, last),
          OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    }
  }

  private static boolean commandPhaseCompatible(
      OfflineMarketCommandKindV1 commandKind, OfflineMarketPhaseV1 phase) {
    switch (commandKind) {
      case OPEN_DAY:
      case PROCESS_TICK:
        return phase == OfflineMarketPhaseV1.DAY_OPEN;
      case CLOSE_DAY:
        return phase == OfflineMarketPhaseV1.DAY_CLOSED;
      default:
        return false;
    }
  }

  private static boolean lastEntryMatchesRoot(
      OfflineMarketRootV1 root, OfflineMarketIdempotencyEntryV1 last) {
    if (root.nextTick() == 0L) {
      return last.commandKind() == OfflineMarketCommandKindV1.OPEN_DAY
          && !last.eventTick().isPresent();
    }
    if (root.phase() == OfflineMarketPhaseV1.DAY_CLOSED) {
      return last.commandKind() == OfflineMarketCommandKindV1.CLOSE_DAY
          && last.eventTick().equals(root.lastProcessedTick());
    }
    if (root.phase() == OfflineMarketPhaseV1.DAY_OPEN) {
      return last.commandKind() == OfflineMarketCommandKindV1.PROCESS_TICK
          && last.eventTick().equals(root.lastProcessedTick());
    }
    return false;
  }

  private static void verifyRootSummary(Validator validator, OfflineMarketRootV1 root) {
    if (root.rootSequence() == 0L) {
      validator.require(
          !root.lastClosedDaySummary().isPresent(),
          OfflineMarketReasonCodeV1.ROOT_INVARIANT_VIOLATION,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT);
      return;
    }
    if (!root.lastClosedDaySummary().isPresent()) {
      return;
    }
    OfflineMarketDaySummaryV1 summary = root.lastClosedDaySummary().get();
    validator.require(
        summary.dayId() <= root.currentDayId(),
        OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
    if (summary.dayId() == root.currentDayId()) {
      OfflineMarketOpenContextV1 context = root.currentOpenContext();
      validator.require(
          root.phase() == OfflineMarketPhaseV1.DAY_CLOSED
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
                  .equals(root.currentBaseSnapshot().marketBaseSnapshotHash())
              && summary
                  .openingImpactStateHash()
                  .value()
                  .equals(context.openingImpactState().impactStateHash())
              && summary
                  .closingImpactStateHash()
                  .value()
                  .equals(root.currentImpactState().impactStateHash())
              && summary
                  .fixtureProvenanceHash()
                  .value()
                  .equals(context.fixtureProvenance().provenanceHash().value())
              && summary.tickPolicyHash().value().equals(context.tickPolicy().policyHash().value())
              && root.currentLiquiditySnapshot().isPresent()
              && summary
                  .finalLiquiditySnapshotHash()
                  .value()
                  .equals(root.currentLiquiditySnapshot().get().snapshotHash())
              && summary
                  .closingLiquidityDayStateHash()
                  .value()
                  .equals(root.currentLiquidityDayState().liquidityDayStateHash())
              && summary.dayCloseRootSequence() == root.rootSequence(),
          OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
    } else {
      validator.require(
          root.phase() == OfflineMarketPhaseV1.DAY_OPEN
              && summary.dayId() + 1L == root.currentDayId(),
          OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
    }
  }

  private static void verifyOpeningPreviousReferences(
      Validator validator, OfflineMarketRootV1 root) {
    MarketBaseSnapshot openingBase = root.currentOpenContext().openingBaseSnapshot();
    ParticipantOpenInput participant = root.currentOpenContext().participantOpenInput();
    validator.require(
        openingBase.tick() == 0L,
        OfflineMarketReasonCodeV1.PREVIOUS_BASE_HASH_MISMATCH,
        OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
    if (root.rootSequence() == 0L) {
      validator.require(
          openingBase
                  .previousMarketBaseSnapshotHash()
                  .equals(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH)
              && !participant.previousDaySummaryHash().isPresent(),
          OfflineMarketReasonCodeV1.PREVIOUS_BASE_HASH_MISMATCH,
          OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
      return;
    }
    if (root.phase() == OfflineMarketPhaseV1.DAY_OPEN
        && root.lastClosedDaySummary().isPresent()
        && root.lastClosedDaySummary().get().dayId() < root.currentDayId()) {
      OfflineMarketDaySummaryV1 previous = root.lastClosedDaySummary().get();
      validator.require(
          openingBase
                  .previousMarketBaseSnapshotHash()
                  .equals(previous.closingBaseSnapshotHash().value())
              && participant.previousDaySummaryHash().isPresent()
              && participant.previousDaySummaryHash().get().equals(previous.summaryHash().value()),
          OfflineMarketReasonCodeV1.PREVIOUS_BASE_HASH_MISMATCH,
          OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
      List<OfflineMarketIdempotencyEntryV1> entries = root.idempotencyIndex().entries();
      long dayOpenRootSequence = root.currentOpenContext().dayOpenRootSequence();
      long dayCloseRootSequence =
          dayOpenRootSequence >= 0L && dayOpenRootSequence < entries.size()
              ? entries.get((int) dayOpenRootSequence).receipt().previousRootSequence()
              : -2L;
      validator.require(
          previous.dayCloseRootSequence() == dayCloseRootSequence,
          OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH,
          OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
    }
  }

  private static void verifyPublishedSnapshotProjection(
      Validator validator,
      OfflineMarketOpenContextV1 context,
      MarketBaseSnapshot base,
      LiquiditySnapshot snapshot,
      ImpactState impact,
      LiquidityDayState dayState) {
    InstrumentSpec spec = context.instrumentSpec();
    validator.require(
        snapshot.instrumentId().equals(spec.instrumentId())
            && snapshot.dayId() == base.dayId()
            && snapshot.tick() == base.tick()
            && snapshot.generationId().equals(base.generationId())
            && snapshot.marketBaseSnapshotHash().equals(base.marketBaseSnapshotHash()),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    validator.require(
        snapshot.participantOpenInputId().equals(context.participantOpenInput().inputId())
            && snapshot
                .participantOpenInputHash()
                .equals(context.participantOpenInput().inputHash())
            && !snapshot.participantLiquidityInputId().isEmpty()
            && !snapshot.participantLiquidityInputHash().isEmpty(),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    verifySnapshotImpacts(validator, snapshot, impact);
    validator.require(
        snapshot.lotSizeUnits().equals(spec.lotSizeUnits())
            && snapshot.cleanMark().equals(base.cleanMark()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    validator.require(
        snapshot.baseVolumeAtOpen().equals(dayState.baseVolumeAtOpen())
            && snapshot.dailyPlayerBudget().equals(dayState.dailyPlayerBudget())
            && snapshot.dailyPlayerConsumed().equals(dayState.dailyPlayerConsumed())
            && snapshot.dailyPlayerConsumed().units() == 0L
            && snapshot.liquidityPolicyVersion() == dayState.liquidityPolicyVersion()
            && snapshot.liquidityPolicyHash().equals(dayState.liquidityPolicyHash()),
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    validator.require(
        snapshot.tick() >= 0L
            && snapshot.tick() < dayState.ticksPerDay()
            && dayState.tickBudget().size() == dayState.ticksPerDay()
            && snapshot.tickBudget().equals(dayState.tickBudget().get((int) snapshot.tick())),
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
  }

  private static void verifySnapshotProjection(
      Validator validator,
      OfflineMarketOpenContextV1 context,
      MarketBaseSnapshot base,
      ParticipantLiquidityInput participant,
      LiquiditySnapshot snapshot,
      ImpactState impact,
      LiquidityDayState dayState,
      long tick) {
    InstrumentSpec spec = context.instrumentSpec();
    ParticipantOpenInput openInput = context.participantOpenInput();
    validator.require(
        snapshot.instrumentId().equals(spec.instrumentId())
            && snapshot.dayId() == context.dayId()
            && snapshot.tick() == tick
            && snapshot.generationId().equals(context.openingGenerationId())
            && snapshot.marketBaseSnapshotHash().equals(base.marketBaseSnapshotHash())
            && snapshot.participantOpenInputId().equals(openInput.inputId())
            && snapshot.participantOpenInputHash().equals(openInput.inputHash())
            && snapshot.participantLiquidityInputId().equals(participant.inputId())
            && snapshot.participantLiquidityInputHash().equals(participant.inputHash()),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    verifySnapshotImpacts(validator, snapshot, impact);
    validator.require(
        snapshot.lotSizeUnits().equals(spec.lotSizeUnits()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    validator.require(
        snapshot.cleanMark().equals(base.cleanMark()),
        OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT);
    validator.require(
        snapshot.baseVolumeAtOpen().equals(dayState.baseVolumeAtOpen())
            && snapshot.dailyPlayerBudget().equals(dayState.dailyPlayerBudget())
            && snapshot.dailyPlayerConsumed().equals(dayState.dailyPlayerConsumed())
            && dayState.tickBudget().size() == dayState.ticksPerDay()
            && snapshot.tickBudget().equals(dayState.tickBudget().get((int) tick)),
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    validator.require(
        dayState.instrumentId().equals(spec.instrumentId())
            && dayState.dayId() == context.dayId()
            && dayState.generationId().equals(context.openingGenerationId())
            && dayState.participantOpenInputId().equals(openInput.inputId())
            && dayState.participantOpenInputHash().equals(openInput.inputHash())
            && dayState.tickCursor() == tick + 1L,
        OfflineMarketReasonCodeV1.CURSOR_MISMATCH,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    verifyPolicyProjection(validator, context.tickPolicy(), dayState);
    verifyZeroPlayerConstraints(validator, dayState, Optional.of(snapshot), impact);
  }

  private static void verifySnapshotImpacts(
      Validator validator, LiquiditySnapshot snapshot, ImpactState impact) {
    validator.require(
        snapshot.impactStateHash().equals(impact.impactStateHash())
            && snapshot.impactStateVersion() == impact.stateVersion()
            && snapshot.permanentImpact().equals(impact.permanentImpact())
            && snapshot.permanentImpactCapBps().equals(impact.permanentImpactCapBps())
            && snapshot.inventoryPressureBps().equals(impact.inventoryPressureBps())
            && snapshot.inventoryPressureCapBps().equals(impact.inventoryPressureCapBps()),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.IMPACT_STATE);
  }

  private static void verifyPolicyProjection(
      Validator validator, OfflineTickPolicyV1 policy, LiquidityDayState dayState) {
    validator.require(
        policy.ticksPerDay() == dayState.ticksPerDay()
            && policy.tickAllocationPolicyVersion() == dayState.tickAllocationPolicyVersion()
            && policy.tickAllocationPolicyHash().value().equals(dayState.tickAllocationPolicyHash())
            && policy.tickAllocationCurveHash().value().equals(dayState.tickAllocationCurveHash()),
        OfflineMarketReasonCodeV1.POLICY_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_TICK_POLICY);
  }

  private static void validateProvenance(
      Validator validator, OfflineFixtureProvenanceV1 provenance) {
    validator.require(
        provenance.sourceKind() == OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE
            && !provenance.productionEligible(),
        OfflineMarketReasonCodeV1.NON_PRODUCTION_FIXTURE_REQUIRED,
        OfflineMarketObjectKindV1.OFFLINE_FIXTURE_PROVENANCE);
  }

  private static void verifyZeroPlayerConstraints(
      Validator validator,
      LiquidityDayState dayState,
      Optional<LiquiditySnapshot> snapshot,
      ImpactState impact) {
    boolean nonzeroTickConsumed = false;
    for (Quantity consumed : dayState.tickConsumed()) {
      nonzeroTickConsumed |= consumed.units() != 0L;
    }
    validator.require(
        dayState.dailyPlayerConsumed().units() == 0L
            && !nonzeroTickConsumed
            && dayState.lastCommittedFillSeq() == 0L
            && impact.lastFillSeq() == 0L
            && !impact.lastPressureInputHash().isPresent()
            && !impact.lastPressureFillId().isPresent()
            && (!snapshot.isPresent() || snapshot.get().dailyPlayerConsumed().units() == 0L),
        OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
    validator.require(
        dayState.baseVolumeAtOpen().units() >= dayState.dailyPlayerBudget().units(),
        OfflineMarketReasonCodeV1.INVALID_FIELD,
        OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE);
  }

  private static void verifyContextReferences(
      Validator validator,
      OfflineMarketRootV1 previousRoot,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash) {
    OfflineMarketOpenContextV1 context = previousRoot.currentOpenContext();
    validator.require(
        openContextHash.value().equals(context.openContextHash().value()),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT);
    validator.require(
        identityProjectionHash
            .value()
            .equals(context.identityProjection().projectionHash().value()),
        OfflineMarketReasonCodeV1.INSTRUMENT_IDENTITY_MISMATCH,
        OfflineMarketObjectKindV1.ISSUER_INSTRUMENT_IDENTITY_PROJECTION);
    validator.require(
        policyHash.value().equals(context.tickPolicy().policyHash().value()),
        OfflineMarketReasonCodeV1.POLICY_CONTEXT_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_TICK_POLICY);
    validator.require(
        fixtureProvenanceHash.value().equals(context.fixtureProvenance().provenanceHash().value()),
        OfflineMarketReasonCodeV1.FIXTURE_PROVENANCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_FIXTURE_PROVENANCE);
  }

  private static void verifyTickBaseReference(
      Validator validator,
      OfflineMarketRootV1 previousRoot,
      OfflineMarketTickInputV1 tickInput,
      MarketBaseSnapshot base) {
    if (tickInput.tick() == 0L) {
      validator.require(
          base.equals(previousRoot.currentBaseSnapshot())
              && base.marketBaseSnapshotHash()
                  .equals(
                      previousRoot
                          .currentOpenContext()
                          .openingBaseSnapshot()
                          .marketBaseSnapshotHash()),
          OfflineMarketReasonCodeV1.OPEN_BASE_MISMATCH,
          OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
      return;
    }
    validator.require(
        base.tick() == tickInput.tick()
            && base.previousMarketBaseSnapshotHash()
                .equals(previousRoot.currentBaseSnapshot().marketBaseSnapshotHash()),
        OfflineMarketReasonCodeV1.PREVIOUS_BASE_HASH_MISMATCH,
        OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT);
  }

  private static HashRefV1 previousLiquidityHash(OfflineMarketRootV1 previousRoot) {
    if (previousRoot.currentLiquiditySnapshot().isPresent()) {
      return new HashRefV1(previousRoot.currentLiquiditySnapshot().get().snapshotHash());
    }
    if (previousRoot.lastClosedDaySummary().isPresent()
        && previousRoot.lastClosedDaySummary().get().dayId() < previousRoot.currentDayId()) {
      return new HashRefV1(
          previousRoot.lastClosedDaySummary().get().finalLiquiditySnapshotHash().value());
    }
    return new HashRefV1(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
  }

  private static boolean sameParticipantContext(
      ParticipantOpenInput openInput, ParticipantLiquidityInput liquidityInput) {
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

  private static boolean sameOptionalHash(Optional<HashRefV1> first, Optional<HashRefV1> second) {
    if (first.isPresent() != second.isPresent()) {
      return false;
    }
    return !first.isPresent() || first.get().value().equals(second.get().value());
  }

  private static OfflineMarketDagVerificationResultV1 invalid(
      OfflineMarketReasonCodeV1 reasonCode, OfflineMarketObjectKindV1 failingKind) {
    return invalid(
        reasonCode,
        failingKind,
        Optional.<NonGenesisHashRefV1>empty(),
        Optional.<NonGenesisHashRefV1>empty());
  }

  private static OfflineMarketDagVerificationResultV1 invalid(
      OfflineMarketReasonCodeV1 reasonCode,
      OfflineMarketObjectKindV1 failingKind,
      Optional<NonGenesisHashRefV1> expectedHash,
      Optional<NonGenesisHashRefV1> observedHash) {
    return new OfflineMarketDagVerificationResultV1(
        OfflineMarketDagStatusV1.INVALID,
        Optional.of(reasonCode),
        Optional.of(failingKind),
        expectedHash,
        observedHash);
  }

  private static OfflineMarketDagVerificationResultV1 valid() {
    return new OfflineMarketDagVerificationResultV1(
        OfflineMarketDagStatusV1.VALID,
        Optional.<OfflineMarketReasonCodeV1>empty(),
        Optional.<OfflineMarketObjectKindV1>empty(),
        Optional.<NonGenesisHashRefV1>empty(),
        Optional.<NonGenesisHashRefV1>empty());
  }

  /** 从任一验证器系列接受的标准化对象本地哈希结果。 */
  private static final class HashCheckV1 {
    private final OfflineMarketVerificationStatusV1 status;
    private final OfflineMarketObjectKindV1 objectKind;
    private final NonGenesisHashRefV1 storedHash;
    private final NonGenesisHashRefV1 recomputedHash;

    private HashCheckV1(
        OfflineMarketVerificationStatusV1 status,
        OfflineMarketObjectKindV1 objectKind,
        NonGenesisHashRefV1 storedHash,
        NonGenesisHashRefV1 recomputedHash) {
      this.status = status;
      this.objectKind = objectKind;
      this.storedHash = storedHash;
      this.recomputedHash = recomputedHash;
    }

    private OfflineMarketVerificationStatusV1 status() {
      return status;
    }

    private OfflineMarketObjectKindV1 objectKind() {
      return objectKind;
    }

    private NonGenesisHashRefV1 storedHash() {
      return storedHash;
    }

    private NonGenesisHashRefV1 recomputedHash() {
      return recomputedHash;
    }
  }

  private static final class Validator {
    private OfflineMarketDagVerificationResultV1 failure;

    private void require(
        boolean condition,
        OfflineMarketReasonCodeV1 reasonCode,
        OfflineMarketObjectKindV1 failingKind) {
      if (failure == null && !condition) {
        failure = invalid(reasonCode, failingKind);
      }
    }

    private Optional<OfflineMarketDagVerificationResultV1> optionalResult() {
      return Optional.ofNullable(failure);
    }

    private OfflineMarketDagVerificationResultV1 result() {
      return failure == null ? valid() : failure;
    }
  }
}
