/*
 * 测试职责：复用 Stage 2B 开盘 golden graph 构造 offline root repository fixture。
 * 边界：fixture 不可变且不发布真实 root，只供离线 repository 测试使用。
 */
package org.sectorbourse.adapters.persistence.memory.offlinecycle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCandidateV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandReceiptV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommitHeaderV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDaySummaryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDerivedHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyEntryV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketIdempotencyIndexV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.probe.OfflineMarketOpenGraphFixture;

/** 基于既有 Stage 2B 开盘 golden 夹具构建的共享 repository 测试图。 */
final class OfflineMarketRootRepositoryTestFixtures {
  private static final int SCHEMA = MarketSchemaVersions.SCHEMA_VERSION;
  private static final int CANONICAL = MarketSchemaVersions.CANONICAL_ENCODING_VERSION;

  private final OfflineMarketOpenGraphFixture base;

  private OfflineMarketRootRepositoryTestFixtures(OfflineMarketOpenGraphFixture base) {
    this.base = base;
  }

  static OfflineMarketRootRepositoryTestFixtures openDayOne() {
    return new OfflineMarketRootRepositoryTestFixtures(OfflineMarketOpenGraphFixture.openDayOne());
  }

  OfflineMarketOpenGraphFixture base() {
    return base;
  }

  CandidateGraph candidate(
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 businessInputKeyHash,
      NonGenesisHashRefV1 businessInputHash) {
    return candidateForCommitFence(
        -1L,
        Optional.<HashRefV1>empty(),
        requestKeyHash,
        payloadHash,
        businessInputKeyHash,
        businessInputHash);
  }

  CandidateGraph candidateForRoot(
      OfflineMarketRootV1 previousRoot,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 businessInputKeyHash,
      NonGenesisHashRefV1 businessInputHash) {
    Optional<HashRefV1> previousRootHash =
        Optional.of(new HashRefV1(previousRoot.rootHash().value()));
    return buildCandidate(
        previousRoot.rootSequence(),
        previousRootHash,
        previousRoot.rootSequence() + 1L,
        previousRoot.rootSequence(),
        previousRootHash,
        previousRoot.idempotencyIndex().entries(),
        requestKeyHash,
        payloadHash,
        businessInputKeyHash,
        businessInputHash,
        null);
  }

  CandidateGraph candidateForCommitFence(
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 businessInputKeyHash,
      NonGenesisHashRefV1 businessInputHash) {
    return buildCandidate(
        expectedRootSequence,
        expectedRootHash,
        0L,
        -1L,
        Optional.<HashRefV1>empty(),
        Collections.<OfflineMarketIdempotencyEntryV1>emptyList(),
        requestKeyHash,
        payloadHash,
        businessInputKeyHash,
        businessInputHash,
        null);
  }

  CandidateGraph candidateWithCommitId(
      NonGenesisHashRefV1 commitId,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 businessInputKeyHash,
      NonGenesisHashRefV1 businessInputHash) {
    return buildCandidate(
        -1L,
        Optional.<HashRefV1>empty(),
        0L,
        -1L,
        Optional.<HashRefV1>empty(),
        Collections.<OfflineMarketIdempotencyEntryV1>emptyList(),
        requestKeyHash,
        payloadHash,
        businessInputKeyHash,
        businessInputHash,
        commitId);
  }

  private CandidateGraph buildCandidate(
      long commitExpectedRootSequence,
      Optional<HashRefV1> commitExpectedRootHash,
      long candidateRootSequence,
      long candidatePreviousRootSequence,
      Optional<HashRefV1> candidatePreviousRootHash,
      List<OfflineMarketIdempotencyEntryV1> priorEntries,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      NonGenesisHashRefV1 businessInputKeyHash,
      NonGenesisHashRefV1 businessInputHash,
      NonGenesisHashRefV1 explicitCommitId) {
    OfflineMarketRootV1 baseRoot = base.root();
    NonGenesisHashRefV1 commitId =
        explicitCommitId == null
            ? OfflineMarketDerivedHashVerifier.recomputeCommitId(
                SCHEMA,
                CANONICAL,
                requestKeyHash,
                payloadHash,
                commitExpectedRootSequence,
                commitExpectedRootHash)
            : explicitCommitId;
    OfflineMarketOpenContextV1 context = baseRoot.currentOpenContext();
    OfflineMarketCommitHeaderV1 header =
        OfflineMarketCommitHeaderV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.OPEN_DAY,
            requestKeyHash,
            payloadHash,
            baseRoot.generationId(),
            baseRoot.currentDayId(),
            OptionalLong.empty(),
            candidatePreviousRootSequence,
            candidatePreviousRootHash,
            candidateRootSequence,
            OfflineMarketPhaseV1.DAY_OPEN,
            context.openContextHash(),
            new NonGenesisHashRefV1(baseRoot.currentBaseSnapshot().marketBaseSnapshotHash()),
            Optional.<HashRefV1>empty(),
            new NonGenesisHashRefV1(baseRoot.currentImpactState().impactStateHash()),
            new NonGenesisHashRefV1(baseRoot.currentLiquidityDayState().liquidityDayStateHash()),
            Optional.<HashRefV1>empty());
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            commitId,
            OfflineMarketCommandKindV1.OPEN_DAY,
            requestKeyHash,
            payloadHash,
            header.headerHash(),
            candidatePreviousRootSequence,
            candidatePreviousRootHash,
            candidateRootSequence,
            baseRoot.currentDayId(),
            OfflineMarketPhaseV1.DAY_OPEN,
            OptionalLong.empty());
    OfflineMarketIdempotencyEntryV1 entry =
        OfflineMarketIdempotencyEntryV1.create(
            SCHEMA,
            CANONICAL,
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
        new ArrayList<OfflineMarketIdempotencyEntryV1>(priorEntries);
    if (entries.size() != candidateRootSequence) {
      throw new IllegalArgumentException("prior entries must align with candidate root sequence");
    }
    entries.add(entry);
    OfflineMarketIdempotencyIndexV1 index =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(candidateRootSequence),
            entries);
    OfflineMarketRootV1 root =
        root(
            baseRoot,
            index,
            candidateRootSequence,
            candidatePreviousRootSequence,
            candidatePreviousRootHash);
    OfflineMarketCandidateV1 candidate =
        OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, receipt, entry);
    return new CandidateGraph(header, receipt, entry, root, candidate);
  }

  OfflineMarketCandidateV1 candidateWithRoot(
      CandidateGraph graph, OfflineMarketRootV1 replacementRoot) {
    return OfflineMarketCandidateV1.create(
        SCHEMA, CANONICAL, graph.header, replacementRoot, graph.receipt, graph.entry);
  }

  OfflineMarketRootPublishRequestV1 request(
      OfflineMarketCandidateV1 candidate,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash) {
    return OfflineMarketRootPublishRequestV1.create(
        SCHEMA,
        CANONICAL,
        candidate.header().commitId(),
        expectedRootSequence,
        expectedRootHash,
        candidate);
  }

  OfflineMarketRootV1 fullCapacityRoot() {
    OfflineMarketRootV1 baseRoot = base.root();
    List<OfflineMarketIdempotencyEntryV1> entries =
        new ArrayList<OfflineMarketIdempotencyEntryV1>(OfflineMarketIdempotencyIndexV1.CAPACITY);
    NonGenesisHashRefV1 historicalRootHash = hash('d');
    for (int position = 0; position < OfflineMarketIdempotencyIndexV1.CAPACITY; position++) {
      Optional<HashRefV1> previousHash =
          position == 0
              ? Optional.<HashRefV1>empty()
              : Optional.of(new HashRefV1(historicalRootHash.value()));
      OfflineMarketCommandReceiptV1 receipt =
          OfflineMarketCommandReceiptV1.create(
              SCHEMA,
              CANONICAL,
              base.header().commitId(),
              OfflineMarketCommandKindV1.OPEN_DAY,
              base.header().requestKeyHash(),
              base.header().payloadHash(),
              base.header().headerHash(),
              position - 1L,
              previousHash,
              position,
              baseRoot.currentDayId(),
              OfflineMarketPhaseV1.DAY_OPEN,
              OptionalLong.empty());
      entries.add(
          OfflineMarketIdempotencyEntryV1.create(
              SCHEMA,
              CANONICAL,
              position,
              base.header().commitId(),
              base.entry().businessInputKeyHash(),
              base.entry().businessInputHash(),
              base.header().requestKeyHash(),
              base.header().payloadHash(),
              base.header().headerHash(),
              receipt,
              OfflineMarketCommandKindV1.OPEN_DAY,
              OptionalLong.empty()));
    }
    OfflineMarketIdempotencyIndexV1 index =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of((long) entries.size() - 1L),
            entries);
    return OfflineMarketRootV1.create(
        SCHEMA,
        CANONICAL,
        (long) entries.size() - 1L,
        (long) entries.size() - 2L,
        Optional.of(new HashRefV1(hash('e').value())),
        OfflineMarketPhaseV1.DAY_OPEN,
        baseRoot.generationId(),
        baseRoot.currentDayId(),
        0L,
        OptionalLong.empty(),
        baseRoot.currentOpenContext(),
        baseRoot.currentBaseSnapshot(),
        Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
        baseRoot.currentImpactState(),
        baseRoot.currentLiquidityDayState(),
        Optional.<OfflineMarketDaySummaryV1>empty(),
        index);
  }

  static NonGenesisHashRefV1 hash(char seed) {
    StringBuilder value = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      value.append(seed);
    }
    return new NonGenesisHashRefV1(value.toString());
  }

  private static OfflineMarketRootV1 root(
      OfflineMarketRootV1 baseRoot,
      OfflineMarketIdempotencyIndexV1 index,
      long rootSequence,
      long previousRootSequence,
      Optional<HashRefV1> previousRootHash) {
    return OfflineMarketRootV1.create(
        SCHEMA,
        CANONICAL,
        rootSequence,
        previousRootSequence,
        previousRootHash,
        OfflineMarketPhaseV1.DAY_OPEN,
        baseRoot.generationId(),
        baseRoot.currentDayId(),
        0L,
        OptionalLong.empty(),
        baseRoot.currentOpenContext(),
        baseRoot.currentBaseSnapshot(),
        Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
        baseRoot.currentImpactState(),
        baseRoot.currentLiquidityDayState(),
        Optional.<OfflineMarketDaySummaryV1>empty(),
        index);
  }

  static final class CandidateGraph {
    final OfflineMarketCommitHeaderV1 header;
    final OfflineMarketCommandReceiptV1 receipt;
    final OfflineMarketIdempotencyEntryV1 entry;
    final OfflineMarketRootV1 root;
    final OfflineMarketCandidateV1 candidate;

    CandidateGraph(
        OfflineMarketCommitHeaderV1 header,
        OfflineMarketCommandReceiptV1 receipt,
        OfflineMarketIdempotencyEntryV1 entry,
        OfflineMarketRootV1 root,
        OfflineMarketCandidateV1 candidate) {
      this.header = header;
      this.receipt = receipt;
      this.entry = entry;
      this.root = root;
      this.candidate = candidate;
    }
  }
}
