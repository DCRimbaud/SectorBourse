/*
 * 职责：Stage 2B 线下市场完整性验证器的 DAG 级测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.market.offlinecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.SettlementMode;
import org.sectorbourse.contracts.market.VolatilityState;
import org.sectorbourse.contracts.market.offlinecycle.IssuerInstrumentIdentityProjectionV1;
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
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectHashVerifier;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketOpenContextV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketReasonCodeV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/** Stage 2B 线下市场完整性验证器的 DAG 级测试。 */
class OfflineMarketDagIntegrityVerifierTest {
  private static final int SCHEMA = MarketSchemaVersions.SCHEMA_VERSION;
  private static final int CANONICAL = MarketSchemaVersions.CANONICAL_ENCODING_VERSION;
  private static final String INSTRUMENT_ID = "sxb.equity.alpha";
  private static final String GENERATION_ID = "0000000100";
  private static final long DAY_ID = 1001L;
  private static final String RUN_ID = "offline.run.alpha.v1";
  private static final String POLICY_ID = "offline.policy.alpha";
  private static final String CONFIG_HASH = repeat('1', 64);
  private static final String PARTICIPANT_STATE_HASH = repeat('2', 64);
  private static final String TASK_SET_HASH = repeat('3', 64);
  private static final String LIQUIDITY_POLICY_HASH = repeat('4', 64);
  private static final String ALLOCATION_POLICY_HASH = repeat('5', 64);
  private static final String ALLOCATION_CURVE_HASH = repeat('6', 64);
  private static final String SOURCE_LINK_HASH = repeat('7', 64);
  private static final String FIXTURE_CONTENT_HASH = repeat('8', 64);
  private static final String COMMIT_HASH = repeat('9', 64);
  private static final String REQUEST_KEY_HASH = repeat('a', 64);
  private static final String TAMPERED_HASH = repeat('f', 64);

  private final OfflineMarketDagIntegrityVerifier verifier =
      new OfflineMarketDagIntegrityVerifier();

  @Test
  void validOpenTickCloseAndPublishedRootsPass() {
    Graph graph = new Graph();

    assertValid(verifier.verifyOpenCandidate(graph.openCandidate));
    assertValid(verifier.verifyPublishedRoot(graph.openRoot));
    assertValid(verifier.verifyTickCandidate(graph.openRoot, graph.tickInput, graph.tickCandidate));
    assertValid(verifier.verifyPublishedRoot(graph.tickRoot));
    assertValid(
        verifier.verifyCloseCandidate(graph.tickRoot, graph.closeInput, graph.closeCandidate));
    assertValid(verifier.verifyPublishedRoot(graph.closeRoot));
  }

  @Test
  void rejectsWrongTickBusinessInputKeyIndependently() {
    Graph graph = new Graph();
    OfflineMarketCandidateV1 candidate =
        graph.tickCandidateWithBusinessIdentity(
            Optional.of(nonGenesis(repeat('c', 64))),
            Optional.of(graph.tickBusinessInput(graph.tickInput)));

    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyCandidate(candidate).status());
    assertInvalid(
        verifier.verifyTickCandidate(graph.openRoot, graph.tickInput, candidate),
        OfflineMarketReasonCodeV1.BUSINESS_INPUT_KEY_CONFLICT,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
  }

  @Test
  void rejectsWrongTickBusinessInputHashIndependently() {
    Graph graph = new Graph();
    OfflineMarketCandidateV1 candidate =
        graph.tickCandidateWithBusinessIdentity(
            Optional.of(graph.tickBusinessKey(graph.tickInput)),
            Optional.of(nonGenesis(repeat('d', 64))));

    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyCandidate(candidate).status());
    assertInvalid(
        verifier.verifyTickCandidate(graph.openRoot, graph.tickInput, candidate),
        OfflineMarketReasonCodeV1.DAG_CHILD_MISSING,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
  }

  @Test
  void rejectsCandidateHeaderReceiptEntryAndIndexHashTampering() throws Exception {
    assertHashFailure(Graph.Field.CANDIDATE, OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE);
    assertHashFailure(Graph.Field.HEADER, OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    assertHashFailure(
        Graph.Field.RECEIPT, OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMAND_RECEIPT);
    assertHashFailure(
        Graph.Field.ENTRY, OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    assertHashFailure(
        Graph.Field.INDEX, OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX);
  }

  @Test
  void reportsCoreObjectHashTamperingThroughTheSharedAggregator() throws Exception {
    Graph graph = new Graph();
    ParticipantOpenInput participantOpenInput =
        graph.openRoot.currentOpenContext().participantOpenInput();
    corrupt(participantOpenInput, "inputHash");
    assertEquals(TAMPERED_HASH, participantOpenInput.inputHash());

    OfflineMarketDagVerificationResultV1 result = verifier.verifyPublishedRoot(graph.openRoot);
    assertEquals(OfflineMarketDagStatusV1.INVALID, result.status());
    assertEquals(Optional.of(OfflineMarketReasonCodeV1.HASH_MISMATCH), result.reasonCode());
    assertEquals(
        Optional.of(OfflineMarketObjectKindV1.PARTICIPANT_OPEN_INPUT), result.failingKind());
  }

  @Test
  void candidateHeaderInputGenerationMustMatchRootForEveryCommand() {
    Graph graph = new Graph();
    String wrongGeneration = "0000000101";

    assertInvalid(
        verifier.verifyOpenCandidate(graph.openCandidateWithHeaderGeneration(wrongGeneration)),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    assertInvalid(
        verifier.verifyTickCandidate(
            graph.openRoot,
            graph.tickInput,
            graph.tickCandidateWithHeaderGeneration(wrongGeneration)),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
    assertInvalid(
        verifier.verifyCloseCandidate(
            graph.tickRoot,
            graph.closeInput,
            graph.closeCandidateWithHeaderGeneration(wrongGeneration)),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
  }

  @Test
  void rejectsNonDerivedCommitIdEvenWhenCandidateObjectHashesAreSelfConsistent() {
    Graph graph = new Graph();
    NonGenesisHashRefV1 arbitraryCommitId = nonGenesis(repeat('e', 64));
    OfflineMarketCandidateV1 candidate = graph.openCandidateWithCommitId(arbitraryCommitId);

    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyCandidate(candidate).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyCommitHeader(candidate.header()).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyReceipt(candidate.receipt()).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyIdempotencyEntry(candidate.entry()).status());
    assertEquals(
        OfflineMarketVerificationStatusV1.MATCH,
        OfflineMarketObjectHashVerifier.verifyRoot(candidate.root()).status());

    assertInvalid(
        verifier.verifyOpenCandidate(candidate),
        OfflineMarketReasonCodeV1.PUBLISH_EXPECTATION_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER);
  }

  @Test
  void rejectsOpenAnchorThatDoesNotResolveToAnOpenEntry() {
    Graph graph = new Graph();
    OfflineMarketOpenContextV1 badContext = graph.openContext(1L);
    OfflineMarketRootV1 root =
        OfflineMarketRootV1.create(
            SCHEMA,
            CANONICAL,
            1L,
            0L,
            Optional.of(new HashRefV1(graph.openRoot.rootHash().value())),
            OfflineMarketPhaseV1.DAY_OPEN,
            GENERATION_ID,
            DAY_ID,
            0L,
            OptionalLong.empty(),
            badContext,
            graph.base,
            Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
            graph.impact,
            graph.openingDayState,
            Optional.<OfflineMarketDaySummaryV1>empty(),
            graph.tickIndex);

    assertInvalid(
        verifier.verifyPublishedRoot(root),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT);
  }

  @Test
  void rejectsInvalidLastIndexEntryAndReceiptPhase() {
    Graph graph = new Graph();

    assertInvalid(
        verifier.verifyPublishedRoot(graph.tickRoot(graph.tickIndexWithWrongPhase())),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    assertInvalid(
        verifier.verifyPublishedRoot(graph.tickRoot(graph.tickIndexWithWrongLastCommand())),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
    assertInvalid(
        verifier.verifyPublishedRoot(graph.tickRoot(graph.tickIndexWithWrongPreviousSequence())),
        OfflineMarketReasonCodeV1.IDEMPOTENCY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY);
  }

  @Test
  void rejectsWrongPreviousRoot() {
    Graph graph = new Graph();
    OfflineMarketRootV1 alternateOpenRoot =
        OfflineMarketRootV1.create(
            SCHEMA,
            CANONICAL,
            0L,
            -1L,
            Optional.<HashRefV1>empty(),
            OfflineMarketPhaseV1.DAY_OPEN,
            GENERATION_ID,
            DAY_ID,
            0L,
            OptionalLong.empty(),
            graph.openContext,
            graph.base,
            Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
            graph.impact,
            graph.openingDayState(2L),
            Optional.<OfflineMarketDaySummaryV1>empty(),
            graph.openIndex);

    assertValid(verifier.verifyPublishedRoot(alternateOpenRoot));
    assertInvalid(
        verifier.verifyTickCandidate(alternateOpenRoot, graph.tickInput, graph.tickCandidate),
        OfflineMarketReasonCodeV1.ROOT_SEQUENCE_CONFLICT);
  }

  @Test
  void rejectsGenerationDayAndTickMismatches() {
    Graph graph = new Graph();

    OfflineMarketTickInputV1 wrongGeneration = graph.tickInput("0000000101", DAY_ID, 0L);
    assertInvalid(
        verifier.verifyTickCandidate(
            graph.openRoot, wrongGeneration, graph.tickCandidateWithRoot(wrongGeneration)),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH);

    OfflineMarketTickInputV1 wrongDay = graph.tickInput(GENERATION_ID, DAY_ID + 1L, 0L);
    assertInvalid(
        verifier.verifyTickCandidate(
            graph.openRoot, wrongDay, graph.tickCandidateWithRoot(wrongDay)),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH);

    MarketBaseSnapshot wrongTickBase =
        MarketBaseSnapshot.create(
            INSTRUMENT_ID,
            graph.spec.instrumentSpecHash(),
            DAY_ID,
            1L,
            GENERATION_ID,
            graph.base.cleanMark(),
            graph.base.volatilityState(),
            graph.base.eventTags(),
            graph.base.instrumentAvailability(),
            graph.base.previousMarketBaseSnapshotHash());
    OfflineMarketTickInputV1 wrongTick = graph.tickInputWithBase(wrongTickBase);
    assertInvalid(
        verifier.verifyTickCandidate(
            graph.openRoot, wrongTick, graph.tickCandidateWithRoot(wrongTick)),
        OfflineMarketReasonCodeV1.GENERATION_DAY_MISMATCH);
  }

  @Test
  void rejectsCursorMismatch() {
    Graph graph = new Graph();
    OfflineMarketRootV1 wrongCursor =
        OfflineMarketRootV1.create(
            SCHEMA,
            CANONICAL,
            0L,
            -1L,
            Optional.<HashRefV1>empty(),
            OfflineMarketPhaseV1.DAY_OPEN,
            GENERATION_ID,
            DAY_ID,
            1L,
            OptionalLong.empty(),
            graph.openContext,
            graph.base,
            Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
            graph.impact,
            graph.openingDayState,
            Optional.<OfflineMarketDaySummaryV1>empty(),
            graph.openIndex);

    assertInvalid(
        verifier.verifyPublishedRoot(wrongCursor), OfflineMarketReasonCodeV1.CURSOR_MISMATCH);
  }

  @Test
  void rejectsZeroPlayerFillEvidence() {
    Graph graph = new Graph();
    ImpactState nonzeroImpact =
        ImpactState.create(
            SCHEMA,
            CANONICAL,
            INSTRUMENT_ID,
            graph.impact.permanentImpact(),
            graph.impact.permanentImpactCapBps(),
            graph.impact.inventoryPressureBps(),
            graph.impact.inventoryPressureCapBps(),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            1L,
            MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
            graph.impact.stateVersion() + 1L);
    org.sectorbourse.contracts.market.LiquiditySnapshot nonzeroSnapshot =
        graph.snapshot(nonzeroImpact);
    OfflineMarketRootV1 root =
        OfflineMarketRootV1.create(
            SCHEMA,
            CANONICAL,
            1L,
            0L,
            Optional.of(new HashRefV1(graph.openRoot.rootHash().value())),
            OfflineMarketPhaseV1.DAY_OPEN,
            GENERATION_ID,
            DAY_ID,
            1L,
            OptionalLong.of(0L),
            graph.openContext,
            graph.base,
            Optional.of(nonzeroSnapshot),
            nonzeroImpact,
            graph.tickDayState,
            Optional.<OfflineMarketDaySummaryV1>empty(),
            graph.tickIndex);

    assertInvalid(
        verifier.verifyPublishedRoot(root), OfflineMarketReasonCodeV1.ZERO_PLAYER_FILL_VIOLATION);
  }

  @Test
  void rejectsContextAndSummaryReferenceMismatches() {
    Graph graph = new Graph();
    OfflineMarketDayCloseInputV1 wrongContext =
        OfflineMarketDayCloseInputV1.create(
            SCHEMA,
            CANONICAL,
            GENERATION_ID,
            DAY_ID,
            0L,
            new NonGenesisHashRefV1(repeat('c', 64)),
            graph.identityProjection.projectionHash(),
            graph.policy.policyHash(),
            graph.provenance.provenanceHash(),
            new NonGenesisHashRefV1(graph.tickDayState.liquidityDayStateHash()),
            Optional.of(new HashRefV1(graph.snapshot.snapshotHash())),
            graph.closeSummary);
    assertInvalid(
        verifier.verifyCloseCandidate(
            graph.tickRoot, wrongContext, graph.closeCandidateWithRoot(wrongContext)),
        OfflineMarketReasonCodeV1.OPEN_CONTEXT_MISMATCH);

    OfflineMarketDaySummaryV1 wrongSummary =
        OfflineMarketDaySummaryV1.create(
            SCHEMA,
            CANONICAL,
            graph.closeSummary.summarySequence(),
            GENERATION_ID,
            DAY_ID,
            graph.closeSummary.dayOpenRootSequence(),
            graph.closeSummary.dayCloseRootSequence(),
            new NonGenesisHashRefV1(repeat('d', 64)),
            new NonGenesisHashRefV1(graph.open.inputHash()),
            new NonGenesisHashRefV1(graph.base.marketBaseSnapshotHash()),
            new NonGenesisHashRefV1(graph.base.marketBaseSnapshotHash()),
            new NonGenesisHashRefV1(graph.impact.impactStateHash()),
            new NonGenesisHashRefV1(graph.impact.impactStateHash()),
            new NonGenesisHashRefV1(graph.snapshot.snapshotHash()),
            new NonGenesisHashRefV1(graph.tickDayState.liquidityDayStateHash()),
            Optional.<HashRefV1>empty(),
            graph.provenance.provenanceHash(),
            graph.policy.policyHash());
    OfflineMarketRootV1 wrongSummaryRoot =
        OfflineMarketRootV1.create(
            SCHEMA,
            CANONICAL,
            2L,
            1L,
            Optional.of(new HashRefV1(graph.tickRoot.rootHash().value())),
            OfflineMarketPhaseV1.DAY_CLOSED,
            GENERATION_ID,
            DAY_ID,
            1L,
            OptionalLong.of(0L),
            graph.openContext,
            graph.base,
            Optional.of(graph.snapshot),
            graph.impact,
            graph.tickDayState,
            Optional.of(wrongSummary),
            graph.closeIndex);

    assertInvalid(
        verifier.verifyPublishedRoot(wrongSummaryRoot),
        OfflineMarketReasonCodeV1.SUMMARY_REFERENCE_MISMATCH);
  }

  @Test
  void rejectsCrossDayPreviousSummaryCloseRootSequenceMismatch() {
    Graph graph = new Graph();

    assertInvalid(
        verifier.verifyPublishedRoot(graph.previousSummaryMismatchRoot()),
        OfflineMarketReasonCodeV1.SUMMARY_SEQUENCE_MISMATCH,
        OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY);
  }

  private void assertHashFailure(Graph.Field field, OfflineMarketObjectKindV1 expectedKind)
      throws Exception {
    Graph graph = new Graph();
    Object target;
    String fieldName;
    switch (field) {
      case CANDIDATE:
        target = graph.openCandidate;
        fieldName = "candidateHash";
        break;
      case HEADER:
        target = graph.openHeader;
        fieldName = "headerHash";
        break;
      case RECEIPT:
        target = graph.openReceipt;
        fieldName = "receiptHash";
        break;
      case ENTRY:
        target = graph.openEntry;
        fieldName = "entryHash";
        break;
      case INDEX:
        target = graph.openIndex;
        fieldName = "idempotencyIndexHash";
        break;
      default:
        throw new IllegalArgumentException("unsupported hash field");
    }
    corrupt(target, fieldName);
    OfflineMarketDagVerificationResultV1 result = verifier.verifyOpenCandidate(graph.openCandidate);
    assertEquals(OfflineMarketDagStatusV1.INVALID, result.status());
    assertEquals(Optional.of(OfflineMarketReasonCodeV1.HASH_MISMATCH), result.reasonCode());
    assertEquals(Optional.of(expectedKind), result.failingKind());
  }

  private static void assertValid(OfflineMarketDagVerificationResultV1 result) {
    assertEquals(
        OfflineMarketDagStatusV1.VALID,
        result.status(),
        "failure: " + result.reasonCode() + " " + result.failingKind());
    assertTrue(!result.reasonCode().isPresent());
  }

  private static void assertInvalid(
      OfflineMarketDagVerificationResultV1 result, OfflineMarketReasonCodeV1 reasonCode) {
    assertEquals(OfflineMarketDagStatusV1.INVALID, result.status());
    assertEquals(
        Optional.of(reasonCode), result.reasonCode(), "actual kind: " + result.failingKind());
    assertTrue(result.failingKind().isPresent());
  }

  private static void assertInvalid(
      OfflineMarketDagVerificationResultV1 result,
      OfflineMarketReasonCodeV1 reasonCode,
      OfflineMarketObjectKindV1 failingKind) {
    assertInvalid(result, reasonCode);
    assertEquals(Optional.of(failingKind), result.failingKind());
  }

  private static void corrupt(Object target, String fieldName) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    if (field.getType() == String.class) {
      field.set(target, TAMPERED_HASH);
    } else {
      field.set(target, new NonGenesisHashRefV1(TAMPERED_HASH));
    }
  }

  private static NonGenesisHashRefV1 nonGenesis(String value) {
    return new NonGenesisHashRefV1(value);
  }

  private static String repeat(char value, int count) {
    char[] result = new char[count];
    Arrays.fill(result, value);
    return new String(result);
  }

  /** 验证者测试使用的完整开盘、勾选和收盘图表。 */
  private static final class Graph {
    private enum Field {
      CANDIDATE,
      HEADER,
      RECEIPT,
      ENTRY,
      INDEX
    }

    private final InstrumentSpec spec;
    private final MarketBaseSnapshot base;
    private final ParticipantOpenInput open;
    private final ParticipantLiquidityInput participant;
    private final ImpactState impact;
    private final org.sectorbourse.contracts.market.LiquiditySnapshot snapshot;
    private final LiquidityDayState openingDayState;
    private final LiquidityDayState tickDayState;
    private final OfflineFixtureProvenanceV1 provenance;
    private final IssuerInstrumentIdentityProjectionV1 identityProjection;
    private final OfflineTickPolicyV1 policy;
    private final OfflineMarketDaySummaryV1 closeSummary;
    private final OfflineMarketOpenContextV1 openContext;
    private final OfflineMarketDayOpenInputV1 openInput;
    private final OfflineMarketIdempotencyIndexV1 openIndex;
    private final OfflineMarketIdempotencyIndexV1 tickIndex;
    private final OfflineMarketIdempotencyIndexV1 closeIndex;
    private final OfflineMarketCommitHeaderV1 openHeader;
    private final OfflineMarketCommandReceiptV1 openReceipt;
    private final OfflineMarketIdempotencyEntryV1 openEntry;
    private final OfflineMarketRootV1 openRoot;
    private final OfflineMarketCandidateV1 openCandidate;
    private final OfflineMarketTickInputV1 tickInput;
    private final OfflineMarketRootV1 tickRoot;
    private final OfflineMarketCandidateV1 tickCandidate;
    private final OfflineMarketDayCloseInputV1 closeInput;
    private final OfflineMarketRootV1 closeRoot;
    private final OfflineMarketCandidateV1 closeCandidate;

    private Graph() {
      spec =
          InstrumentSpec.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              InstrumentKind.STOCK,
              "SXB-ALPHA",
              Quantity.ofUnits(25L),
              Price.ofRaw(100L),
              OptionalLong.empty(),
              SettlementMode.NONE,
              "margin.offline.v1",
              "liquidity.offline.v1",
              "sxb.market.equity.alpha",
              InstrumentStatus.ACTIVE,
              Optional.<String>empty());
      base =
          MarketBaseSnapshot.create(
              INSTRUMENT_ID,
              spec.instrumentSpecHash(),
              DAY_ID,
              0L,
              GENERATION_ID,
              Price.ofRaw(250000L),
              VolatilityState.NORMAL,
              Arrays.asList("DIVIDEND", "GUIDANCE"),
              InstrumentAvailability.TRADABLE,
              org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
      open =
          ParticipantOpenInput.create(
              SCHEMA,
              "open.input.alpha.1001",
              INSTRUMENT_ID,
              spec.instrumentSpecHash(),
              DAY_ID,
              GENERATION_ID,
              -20261201L,
              CONFIG_HASH,
              1L,
              1L,
              PARTICIPANT_STATE_HASH,
              Optional.<String>empty(),
              base.marketBaseSnapshotHash(),
              CANONICAL,
              RatePpm.ofPpm(10000L),
              RatePpm.ofPpm(-5000L),
              RatePpm.ofPpm(0L),
              RatePpm.ofUnitInterval(450000L),
              RatePpm.ofUnitInterval(350000L),
              RatePpm.ofUnitInterval(200000L),
              RateBps.ofMinorUnits(1250L),
              RatePpm.ofUnitInterval(750000L),
              RatePpm.ofUnitInterval(250000L),
              Quantity.ofUnits(1000L),
              DataQuality.VALID);
      impact =
          ImpactState.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              RateBps.ofMinorUnits(1000L),
              RateBps.ofMinorUnits(50000L),
              RateBps.ofMinorUnits(-2000L),
              RateBps.ofMinorUnits(40000L),
              Optional.<String>empty(),
              Optional.<String>empty(),
              0L,
              0L,
              MarketSchemaVersions.MARKET_MATH_ALGORITHM_VERSION,
              1L);
      participant =
          ParticipantLiquidityInput.create(
              SCHEMA,
              "liquidity.input.alpha.1001.0",
              open.inputId(),
              open.inputHash(),
              INSTRUMENT_ID,
              DAY_ID,
              0L,
              GENERATION_ID,
              -20261201L,
              CONFIG_HASH,
              1L,
              1L,
              PARTICIPANT_STATE_HASH,
              base.marketBaseSnapshotHash(),
              org.sectorbourse.contracts.market.MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
              TASK_SET_HASH,
              CANONICAL,
              RatePpm.ofPpm(-100000L),
              RatePpm.ofPpm(125000L),
              RatePpm.ofPpm(0L),
              RatePpm.ofUnitInterval(450000L),
              RatePpm.ofUnitInterval(350000L),
              RatePpm.ofUnitInterval(200000L),
              Quantity.ofUnits(900L),
              RateBps.ofMinorUnits(500L),
              RatePpm.ofUnitInterval(700000L),
              RatePpm.ofUnitInterval(300000L),
              DataQuality.VALID);
      snapshot = snapshot(impact);
      openingDayState =
          LiquidityDayState.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              DAY_ID,
              GENERATION_ID,
              1L,
              LIQUIDITY_POLICY_HASH,
              open.inputId(),
              open.inputHash(),
              Quantity.ofUnits(120000L),
              1,
              1L,
              ALLOCATION_POLICY_HASH,
              Arrays.asList(Quantity.ofUnits(30000L)),
              Arrays.asList(Quantity.ofUnits(30000L)),
              ALLOCATION_CURVE_HASH,
              RatePpm.ofUnitInterval(250000L),
              Quantity.ofUnits(30000L),
              Quantity.ofUnits(0L),
              Arrays.asList(Quantity.ofUnits(0L)),
              0L,
              0L,
              1L);
      tickDayState =
          LiquidityDayState.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              DAY_ID,
              GENERATION_ID,
              1L,
              LIQUIDITY_POLICY_HASH,
              open.inputId(),
              open.inputHash(),
              Quantity.ofUnits(120000L),
              1,
              1L,
              ALLOCATION_POLICY_HASH,
              Arrays.asList(Quantity.ofUnits(30000L)),
              Arrays.asList(Quantity.ofUnits(30000L)),
              ALLOCATION_CURVE_HASH,
              RatePpm.ofUnitInterval(250000L),
              Quantity.ofUnits(30000L),
              Quantity.ofUnits(0L),
              Arrays.asList(Quantity.ofUnits(0L)),
              1L,
              0L,
              2L);
      provenance =
          OfflineFixtureProvenanceV1.create(
              SCHEMA,
              CANONICAL,
              "fixture.alpha.d1",
              1L,
              "fixture.generator.v1",
              1L,
              OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
              false,
              nonGenesis(FIXTURE_CONTENT_HASH));
      identityProjection =
          IssuerInstrumentIdentityProjectionV1.create(
              SCHEMA,
              CANONICAL,
              "sxb.issuer.alpha",
              "sxb.listing.alpha",
              INSTRUMENT_ID,
              1L,
              nonGenesis(SOURCE_LINK_HASH));
      policy =
          OfflineTickPolicyV1.create(
              SCHEMA,
              CANONICAL,
              POLICY_ID,
              1L,
              1,
              240,
              1L,
              nonGenesis(ALLOCATION_POLICY_HASH),
              nonGenesis(ALLOCATION_CURVE_HASH));
      openContext =
          OfflineMarketOpenContextV1.create(
              SCHEMA,
              CANONICAL,
              RUN_ID,
              GENERATION_ID,
              DAY_ID,
              0L,
              spec,
              identityProjection,
              open,
              base,
              impact,
              InstrumentAvailability.TRADABLE,
              policy,
              provenance);
      openInput =
          OfflineMarketDayOpenInputV1.create(
              SCHEMA,
              CANONICAL,
              RUN_ID,
              GENERATION_ID,
              DAY_ID,
              spec,
              identityProjection,
              POLICY_ID,
              1L,
              open,
              base,
              impact,
              openingDayState,
              provenance);
      closeSummary =
          OfflineMarketDaySummaryV1.create(
              SCHEMA,
              CANONICAL,
              0L,
              GENERATION_ID,
              DAY_ID,
              0L,
              2L,
              nonGenesis(openContext.openContextHash().value()),
              nonGenesis(open.inputHash()),
              nonGenesis(base.marketBaseSnapshotHash()),
              nonGenesis(base.marketBaseSnapshotHash()),
              nonGenesis(impact.impactStateHash()),
              nonGenesis(impact.impactStateHash()),
              nonGenesis(snapshot.snapshotHash()),
              nonGenesis(tickDayState.liquidityDayStateHash()),
              Optional.<HashRefV1>empty(),
              provenance.provenanceHash(),
              policy.policyHash());
      openHeader = openHeader(openInput.openInputHash());
      openReceipt = openReceipt(openHeader);
      openEntry = openEntry(openReceipt, nonGenesis(open.inputHash()));
      openIndex = index(openEntry);
      openRoot = openRoot(openContext, openingDayState, Optional.empty(), openIndex);
      openCandidate = candidate(openHeader, openRoot, openReceipt, openEntry);
      tickInput = tickInput(GENERATION_ID, DAY_ID, 0L);
      OfflineMarketCommitHeaderV1 initialTickHeader = tickHeader(tickInput);
      OfflineMarketCommandReceiptV1 initialTickReceipt = tickReceipt(initialTickHeader);
      OfflineMarketIdempotencyEntryV1 initialTickEntry =
          entry(
              1L,
              tickPayload(tickInput),
              Optional.of(tickBusinessKey(tickInput)),
              Optional.of(tickBusinessInput(tickInput)),
              initialTickReceipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(tickInput.tick()));
      tickIndex =
          OfflineMarketIdempotencyIndexV1.create(
              SCHEMA,
              CANONICAL,
              OfflineMarketIdempotencyIndexV1.CAPACITY,
              OptionalLong.of(1L),
              Arrays.asList(openEntry, initialTickEntry));
      tickRoot = tickRoot(tickInput, tickDayState, snapshot, impact, tickIndex);
      tickCandidate = tickCandidate(tickInput, tickRoot);
      closeInput = closeInput(closeSummary);
      closeIndex = closeIndex(closeInput);
      closeRoot = closeRoot(closeInput, closeSummary, closeIndex);
      closeCandidate = closeCandidate(closeInput, closeRoot);
    }

    private OfflineMarketOpenContextV1 openContext(long dayOpenRootSequence) {
      return OfflineMarketOpenContextV1.create(
          SCHEMA,
          CANONICAL,
          RUN_ID,
          GENERATION_ID,
          DAY_ID,
          dayOpenRootSequence,
          spec,
          identityProjection,
          open,
          base,
          impact,
          InstrumentAvailability.TRADABLE,
          policy,
          provenance);
    }

    private OfflineMarketTickInputV1 tickInput(String generation, long day, long tick) {
      return OfflineMarketTickInputV1.create(
          SCHEMA,
          CANONICAL,
          generation,
          day,
          tick,
          new NonGenesisHashRefV1(openContext.openContextHash().value()),
          identityProjection.projectionHash(),
          policy.policyHash(),
          provenance.provenanceHash(),
          base,
          participant,
          snapshot,
          impact,
          tickDayState);
    }

    private LiquidityDayState openingDayState(long stateVersion) {
      return LiquidityDayState.create(
          SCHEMA,
          CANONICAL,
          INSTRUMENT_ID,
          DAY_ID,
          GENERATION_ID,
          1L,
          LIQUIDITY_POLICY_HASH,
          open.inputId(),
          open.inputHash(),
          Quantity.ofUnits(120000L),
          1,
          1L,
          ALLOCATION_POLICY_HASH,
          Arrays.asList(Quantity.ofUnits(30000L)),
          Arrays.asList(Quantity.ofUnits(30000L)),
          ALLOCATION_CURVE_HASH,
          RatePpm.ofUnitInterval(250000L),
          Quantity.ofUnits(30000L),
          Quantity.ofUnits(0L),
          Arrays.asList(Quantity.ofUnits(0L)),
          0L,
          0L,
          stateVersion);
    }

    private OfflineMarketRootV1 previousSummaryMismatchRoot() {
      String previousClosingBaseHash = repeat('e', 64);
      OfflineMarketDaySummaryV1 previousSummary =
          OfflineMarketDaySummaryV1.create(
              SCHEMA,
              CANONICAL,
              0L,
              GENERATION_ID,
              DAY_ID - 1L,
              0L,
              7L,
              new NonGenesisHashRefV1(repeat('c', 64)),
              new NonGenesisHashRefV1(repeat('d', 64)),
              new NonGenesisHashRefV1(previousClosingBaseHash),
              new NonGenesisHashRefV1(previousClosingBaseHash),
              new NonGenesisHashRefV1(impact.impactStateHash()),
              new NonGenesisHashRefV1(impact.impactStateHash()),
              new NonGenesisHashRefV1(snapshot.snapshotHash()),
              new NonGenesisHashRefV1(openingDayState.liquidityDayStateHash()),
              Optional.<HashRefV1>empty(),
              provenance.provenanceHash(),
              policy.policyHash());
      MarketBaseSnapshot previousBase =
          MarketBaseSnapshot.create(
              INSTRUMENT_ID,
              spec.instrumentSpecHash(),
              DAY_ID,
              0L,
              GENERATION_ID,
              base.cleanMark(),
              base.volatilityState(),
              base.eventTags(),
              base.instrumentAvailability(),
              previousClosingBaseHash);
      ParticipantOpenInput previousOpen =
          ParticipantOpenInput.create(
              SCHEMA,
              "open.input.alpha.previous",
              INSTRUMENT_ID,
              spec.instrumentSpecHash(),
              DAY_ID,
              GENERATION_ID,
              open.seed(),
              CONFIG_HASH,
              open.participantPolicyVersion(),
              open.instrumentStateVersion(),
              PARTICIPANT_STATE_HASH,
              Optional.of(previousSummary.summaryHash().value()),
              previousBase.marketBaseSnapshotHash(),
              CANONICAL,
              open.retailActivityDeltaPpm(),
              open.institutionActivityDeltaPpm(),
              open.factionActivityDeltaPpm(),
              open.retailParticipationPpm(),
              open.institutionParticipationPpm(),
              open.factionParticipationPpm(),
              open.externalFlowPressureBps(),
              open.attentionPpm(),
              open.liquidityStressPpm(),
              open.borrowSupplyHintUnits(),
              open.dataQuality());
      LiquidityDayState previousDayState =
          LiquidityDayState.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              DAY_ID,
              GENERATION_ID,
              1L,
              LIQUIDITY_POLICY_HASH,
              previousOpen.inputId(),
              previousOpen.inputHash(),
              Quantity.ofUnits(120000L),
              1,
              1L,
              ALLOCATION_POLICY_HASH,
              Arrays.asList(Quantity.ofUnits(30000L)),
              Arrays.asList(Quantity.ofUnits(30000L)),
              ALLOCATION_CURVE_HASH,
              RatePpm.ofUnitInterval(250000L),
              Quantity.ofUnits(30000L),
              Quantity.ofUnits(0L),
              Arrays.asList(Quantity.ofUnits(0L)),
              0L,
              0L,
              3L);
      OfflineMarketOpenContextV1 previousContext =
          OfflineMarketOpenContextV1.create(
              SCHEMA,
              CANONICAL,
              RUN_ID,
              GENERATION_ID,
              DAY_ID,
              0L,
              spec,
              identityProjection,
              previousOpen,
              previousBase,
              impact,
              InstrumentAvailability.TRADABLE,
              policy,
              provenance);
      OfflineMarketCommitHeaderV1 lastHeader =
          OfflineMarketCommitHeaderV1.create(
              SCHEMA,
              CANONICAL,
              nonGenesis(COMMIT_HASH),
              OfflineMarketCommandKindV1.OPEN_DAY,
              nonGenesis(REQUEST_KEY_HASH),
              openInput.openInputHash(),
              GENERATION_ID,
              DAY_ID,
              OptionalLong.empty(),
              1L,
              Optional.of(new HashRefV1(openRoot.rootHash().value())),
              2L,
              OfflineMarketPhaseV1.DAY_OPEN,
              previousContext.openContextHash(),
              new NonGenesisHashRefV1(previousBase.marketBaseSnapshotHash()),
              Optional.<HashRefV1>empty(),
              new NonGenesisHashRefV1(impact.impactStateHash()),
              new NonGenesisHashRefV1(previousDayState.liquidityDayStateHash()),
              Optional.<HashRefV1>empty());
      OfflineMarketCommandReceiptV1 lastReceipt =
          OfflineMarketCommandReceiptV1.create(
              SCHEMA,
              CANONICAL,
              lastHeader.commitId(),
              OfflineMarketCommandKindV1.OPEN_DAY,
              lastHeader.requestKeyHash(),
              lastHeader.payloadHash(),
              lastHeader.headerHash(),
              1L,
              Optional.of(new HashRefV1(openRoot.rootHash().value())),
              2L,
              DAY_ID,
              OfflineMarketPhaseV1.DAY_OPEN,
              OptionalLong.empty());
      OfflineMarketIdempotencyEntryV1 lastEntry =
          entry(
              2L,
              lastHeader.payloadHash(),
              Optional.of(openBusinessKey()),
              Optional.of(nonGenesis(open.inputHash())),
              lastReceipt,
              OfflineMarketCommandKindV1.OPEN_DAY,
              OptionalLong.empty());
      OfflineMarketIdempotencyIndexV1 index =
          OfflineMarketIdempotencyIndexV1.create(
              SCHEMA,
              CANONICAL,
              OfflineMarketIdempotencyIndexV1.CAPACITY,
              OptionalLong.of(2L),
              Arrays.asList(openEntry, tickIndex.entries().get(1), lastEntry));
      return OfflineMarketRootV1.create(
          SCHEMA,
          CANONICAL,
          2L,
          1L,
          Optional.of(new HashRefV1(tickRoot.rootHash().value())),
          OfflineMarketPhaseV1.DAY_OPEN,
          GENERATION_ID,
          DAY_ID,
          0L,
          OptionalLong.empty(),
          previousContext,
          previousBase,
          Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
          impact,
          previousDayState,
          Optional.of(previousSummary),
          index);
    }

    private OfflineMarketTickInputV1 tickInputWithBase(MarketBaseSnapshot baseSnapshot) {
      return OfflineMarketTickInputV1.create(
          SCHEMA,
          CANONICAL,
          GENERATION_ID,
          DAY_ID,
          0L,
          new NonGenesisHashRefV1(openContext.openContextHash().value()),
          identityProjection.projectionHash(),
          policy.policyHash(),
          provenance.provenanceHash(),
          baseSnapshot,
          participant,
          snapshot,
          impact,
          tickDayState);
    }

    private OfflineMarketRootV1 tickRoot(
        OfflineMarketTickInputV1 input,
        LiquidityDayState dayState,
        org.sectorbourse.contracts.market.LiquiditySnapshot liquiditySnapshot,
        ImpactState impactState,
        OfflineMarketIdempotencyIndexV1 index) {
      return OfflineMarketRootV1.create(
          SCHEMA,
          CANONICAL,
          1L,
          0L,
          Optional.of(new HashRefV1(openRoot.rootHash().value())),
          OfflineMarketPhaseV1.DAY_OPEN,
          GENERATION_ID,
          DAY_ID,
          1L,
          OptionalLong.of(0L),
          openContext,
          base,
          Optional.of(liquiditySnapshot),
          impactState,
          dayState,
          Optional.<OfflineMarketDaySummaryV1>empty(),
          index);
    }

    private OfflineMarketRootV1 tickRoot(OfflineMarketIdempotencyIndexV1 index) {
      return tickRoot(tickInput, tickDayState, snapshot, impact, index);
    }

    private OfflineMarketIdempotencyIndexV1 tickIndexWithWrongPhase() {
      OfflineMarketCommitHeaderV1 header = tickHeader(tickInput);
      OfflineMarketCommandReceiptV1 receipt =
          OfflineMarketCommandReceiptV1.create(
              SCHEMA,
              CANONICAL,
              header.commitId(),
              OfflineMarketCommandKindV1.PROCESS_TICK,
              header.requestKeyHash(),
              header.payloadHash(),
              header.headerHash(),
              0L,
              Optional.of(new HashRefV1(openRoot.rootHash().value())),
              1L,
              DAY_ID,
              OfflineMarketPhaseV1.DAY_CLOSED,
              OptionalLong.of(0L));
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              1L,
              tickPayload(tickInput),
              Optional.of(tickBusinessKey(tickInput)),
              Optional.of(tickBusinessInput(tickInput)),
              receipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(0L));
      return OfflineMarketIdempotencyIndexV1.create(
          SCHEMA,
          CANONICAL,
          OfflineMarketIdempotencyIndexV1.CAPACITY,
          OptionalLong.of(1L),
          Arrays.asList(openEntry, entry));
    }

    private OfflineMarketIdempotencyIndexV1 tickIndexWithWrongLastCommand() {
      OfflineMarketCommitHeaderV1 header = tickHeader(tickInput);
      OfflineMarketCommandReceiptV1 receipt =
          OfflineMarketCommandReceiptV1.create(
              SCHEMA,
              CANONICAL,
              header.commitId(),
              OfflineMarketCommandKindV1.OPEN_DAY,
              header.requestKeyHash(),
              header.payloadHash(),
              header.headerHash(),
              0L,
              Optional.of(new HashRefV1(openRoot.rootHash().value())),
              1L,
              DAY_ID,
              OfflineMarketPhaseV1.DAY_OPEN,
              OptionalLong.empty());
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              1L,
              header.payloadHash(),
              Optional.of(openBusinessKey()),
              Optional.of(nonGenesis(open.inputHash())),
              receipt,
              OfflineMarketCommandKindV1.OPEN_DAY,
              OptionalLong.empty());
      return OfflineMarketIdempotencyIndexV1.create(
          SCHEMA,
          CANONICAL,
          OfflineMarketIdempotencyIndexV1.CAPACITY,
          OptionalLong.of(1L),
          Arrays.asList(openEntry, entry));
    }

    private OfflineMarketIdempotencyIndexV1 tickIndexWithWrongPreviousSequence() {
      OfflineMarketCommitHeaderV1 header = tickHeader(tickInput);
      OfflineMarketCommandReceiptV1 receipt =
          OfflineMarketCommandReceiptV1.create(
              SCHEMA,
              CANONICAL,
              header.commitId(),
              OfflineMarketCommandKindV1.PROCESS_TICK,
              header.requestKeyHash(),
              header.payloadHash(),
              header.headerHash(),
              1L,
              Optional.of(new HashRefV1(openRoot.rootHash().value())),
              1L,
              DAY_ID,
              OfflineMarketPhaseV1.DAY_OPEN,
              OptionalLong.of(0L));
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              1L,
              tickPayload(tickInput),
              Optional.of(tickBusinessKey(tickInput)),
              Optional.of(tickBusinessInput(tickInput)),
              receipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(0L));
      return OfflineMarketIdempotencyIndexV1.create(
          SCHEMA,
          CANONICAL,
          OfflineMarketIdempotencyIndexV1.CAPACITY,
          OptionalLong.of(1L),
          Arrays.asList(openEntry, entry));
    }

    private OfflineMarketCandidateV1 tickCandidate(
        OfflineMarketTickInputV1 input, OfflineMarketRootV1 root) {
      OfflineMarketCommitHeaderV1 header = tickHeader(input);
      OfflineMarketCommandReceiptV1 receipt = tickReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              1L,
              tickPayload(input),
              Optional.of(tickBusinessKey(input)),
              Optional.of(tickBusinessInput(input)),
              receipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(input.tick()));
      return candidate(header, root, receipt, entry);
    }

    private OfflineMarketCandidateV1 tickCandidateWithBusinessIdentity(
        Optional<NonGenesisHashRefV1> businessInputKey,
        Optional<NonGenesisHashRefV1> businessInput) {
      OfflineMarketCommitHeaderV1 header = tickHeader(tickInput);
      OfflineMarketCommandReceiptV1 receipt = tickReceipt(header);
      OfflineMarketIdempotencyEntryV1 tickEntry =
          entry(
              1L,
              tickPayload(tickInput),
              businessInputKey,
              businessInput,
              receipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(tickInput.tick()));
      OfflineMarketIdempotencyIndexV1 candidateIndex =
          OfflineMarketIdempotencyIndexV1.create(
              SCHEMA,
              CANONICAL,
              OfflineMarketIdempotencyIndexV1.CAPACITY,
              OptionalLong.of(1L),
              Arrays.asList(openEntry, tickEntry));
      OfflineMarketRootV1 candidateRoot =
          tickRoot(tickInput, tickDayState, snapshot, impact, candidateIndex);
      return candidate(header, candidateRoot, receipt, tickEntry);
    }

    private OfflineMarketCandidateV1 tickCandidateWithHeaderGeneration(String generation) {
      OfflineMarketCommitHeaderV1 header = tickHeader(generation, tickInput);
      OfflineMarketCommandReceiptV1 receipt = tickReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              1L,
              tickPayload(tickInput),
              Optional.of(tickBusinessKey(tickInput)),
              Optional.of(tickBusinessInput(tickInput)),
              receipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(tickInput.tick()));
      return candidate(header, tickRoot, receipt, entry);
    }

    private OfflineMarketCandidateV1 tickCandidateWithRoot(OfflineMarketTickInputV1 input) {
      OfflineMarketCommitHeaderV1 header = tickHeader(input);
      OfflineMarketCommandReceiptV1 receipt = tickReceipt(header);
      OfflineMarketIdempotencyEntryV1 tickEntry =
          entry(
              1L,
              tickPayload(input),
              Optional.of(tickBusinessKey(input)),
              Optional.of(tickBusinessInput(input)),
              receipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(input.tick()));
      OfflineMarketIdempotencyIndexV1 index =
          OfflineMarketIdempotencyIndexV1.create(
              SCHEMA,
              CANONICAL,
              OfflineMarketIdempotencyIndexV1.CAPACITY,
              OptionalLong.of(1L),
              Arrays.asList(openEntry, tickEntry));
      OfflineMarketRootV1 root = tickRoot(input, tickDayState, snapshot, impact, index);
      return candidate(header, root, receipt, tickEntry);
    }

    private OfflineMarketDayCloseInputV1 closeInput(OfflineMarketDaySummaryV1 summary) {
      return OfflineMarketDayCloseInputV1.create(
          SCHEMA,
          CANONICAL,
          GENERATION_ID,
          DAY_ID,
          0L,
          new NonGenesisHashRefV1(openContext.openContextHash().value()),
          identityProjection.projectionHash(),
          policy.policyHash(),
          provenance.provenanceHash(),
          new NonGenesisHashRefV1(tickDayState.liquidityDayStateHash()),
          Optional.of(new HashRefV1(snapshot.snapshotHash())),
          summary);
    }

    private OfflineMarketRootV1 closeRoot(
        OfflineMarketDayCloseInputV1 input,
        OfflineMarketDaySummaryV1 summary,
        OfflineMarketIdempotencyIndexV1 index) {
      return OfflineMarketRootV1.create(
          SCHEMA,
          CANONICAL,
          2L,
          1L,
          Optional.of(new HashRefV1(tickRoot.rootHash().value())),
          OfflineMarketPhaseV1.DAY_CLOSED,
          GENERATION_ID,
          DAY_ID,
          1L,
          OptionalLong.of(0L),
          openContext,
          base,
          Optional.of(snapshot),
          impact,
          tickDayState,
          Optional.of(summary),
          index);
    }

    private OfflineMarketCandidateV1 closeCandidate(
        OfflineMarketDayCloseInputV1 input, OfflineMarketRootV1 root) {
      OfflineMarketCommitHeaderV1 header = closeHeader(input);
      OfflineMarketCommandReceiptV1 receipt = closeReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              2L,
              header.payloadHash(),
              Optional.<NonGenesisHashRefV1>empty(),
              Optional.<NonGenesisHashRefV1>empty(),
              receipt,
              OfflineMarketCommandKindV1.CLOSE_DAY,
              OptionalLong.of(input.eventTick()));
      return candidate(header, root, receipt, entry);
    }

    private OfflineMarketCandidateV1 closeCandidateWithHeaderGeneration(String generation) {
      OfflineMarketCommitHeaderV1 header = closeHeader(generation, closeInput);
      OfflineMarketCommandReceiptV1 receipt = closeReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              2L,
              header.payloadHash(),
              Optional.<NonGenesisHashRefV1>empty(),
              Optional.<NonGenesisHashRefV1>empty(),
              receipt,
              OfflineMarketCommandKindV1.CLOSE_DAY,
              OptionalLong.of(closeInput.eventTick()));
      return candidate(header, closeRoot, receipt, entry);
    }

    private OfflineMarketCandidateV1 closeCandidateWithRoot(OfflineMarketDayCloseInputV1 input) {
      OfflineMarketCommitHeaderV1 header = closeHeader(input);
      OfflineMarketCommandReceiptV1 receipt = closeReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry =
          entry(
              2L,
              header.payloadHash(),
              Optional.<NonGenesisHashRefV1>empty(),
              Optional.<NonGenesisHashRefV1>empty(),
              receipt,
              OfflineMarketCommandKindV1.CLOSE_DAY,
              OptionalLong.of(input.eventTick()));
      OfflineMarketIdempotencyIndexV1 index = closeIndex(input);
      OfflineMarketRootV1 root = closeRoot(input, input.daySummary(), index);
      return candidate(header, root, receipt, entry);
    }

    private OfflineMarketIdempotencyIndexV1 closeIndex(OfflineMarketDayCloseInputV1 input) {
      OfflineMarketCommitHeaderV1 tickHeader = tickHeader(tickInput);
      OfflineMarketCommandReceiptV1 tickReceipt = tickReceipt(tickHeader);
      OfflineMarketIdempotencyEntryV1 tickEntry =
          entry(
              1L,
              tickPayload(tickInput),
              Optional.of(tickBusinessKey(tickInput)),
              Optional.of(tickBusinessInput(tickInput)),
              tickReceipt,
              OfflineMarketCommandKindV1.PROCESS_TICK,
              OptionalLong.of(tickInput.tick()));
      OfflineMarketCommitHeaderV1 closeHeader = closeHeader(input);
      OfflineMarketCommandReceiptV1 closeReceipt = closeReceipt(closeHeader);
      OfflineMarketIdempotencyEntryV1 closeEntry =
          entry(
              2L,
              closeHeader.payloadHash(),
              Optional.<NonGenesisHashRefV1>empty(),
              Optional.<NonGenesisHashRefV1>empty(),
              closeReceipt,
              OfflineMarketCommandKindV1.CLOSE_DAY,
              OptionalLong.of(input.eventTick()));
      return OfflineMarketIdempotencyIndexV1.create(
          SCHEMA,
          CANONICAL,
          OfflineMarketIdempotencyIndexV1.CAPACITY,
          OptionalLong.of(2L),
          Arrays.asList(openEntry, tickEntry, closeEntry));
    }

    private OfflineMarketCommitHeaderV1 openHeader(NonGenesisHashRefV1 payload) {
      return openHeader(GENERATION_ID, payload);
    }

    private OfflineMarketCommitHeaderV1 openHeader(String generation, NonGenesisHashRefV1 payload) {
      NonGenesisHashRefV1 requestKeyHash = nonGenesis(REQUEST_KEY_HASH);
      NonGenesisHashRefV1 payloadHash =
          OfflineMarketDerivedHashVerifier.recomputePayloadHash(
              SCHEMA, CANONICAL, OfflineMarketCommandKindV1.OPEN_DAY, payload);
      NonGenesisHashRefV1 commitId =
          OfflineMarketDerivedHashVerifier.recomputeCommitId(
              SCHEMA, CANONICAL, requestKeyHash, payloadHash, -1L, Optional.<HashRefV1>empty());
      return openHeader(generation, commitId, requestKeyHash, payloadHash);
    }

    private OfflineMarketCommitHeaderV1 openHeader(
        String generation,
        NonGenesisHashRefV1 commitId,
        NonGenesisHashRefV1 requestKeyHash,
        NonGenesisHashRefV1 payload) {
      return OfflineMarketCommitHeaderV1.create(
          SCHEMA,
          CANONICAL,
          commitId,
          OfflineMarketCommandKindV1.OPEN_DAY,
          requestKeyHash,
          payload,
          generation,
          DAY_ID,
          OptionalLong.empty(),
          -1L,
          Optional.<HashRefV1>empty(),
          0L,
          OfflineMarketPhaseV1.DAY_OPEN,
          openContext.openContextHash(),
          new NonGenesisHashRefV1(base.marketBaseSnapshotHash()),
          Optional.<HashRefV1>empty(),
          new NonGenesisHashRefV1(impact.impactStateHash()),
          new NonGenesisHashRefV1(openingDayState.liquidityDayStateHash()),
          Optional.<HashRefV1>empty());
    }

    private OfflineMarketCandidateV1 openCandidateWithHeaderGeneration(String generation) {
      OfflineMarketCommitHeaderV1 header = openHeader(generation, openInput.openInputHash());
      OfflineMarketCommandReceiptV1 receipt = openReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry = openEntry(receipt, nonGenesis(open.inputHash()));
      return candidate(header, openRoot, receipt, entry);
    }

    private OfflineMarketCandidateV1 openCandidateWithCommitId(NonGenesisHashRefV1 commitId) {
      NonGenesisHashRefV1 payloadHash =
          OfflineMarketDerivedHashVerifier.recomputePayloadHash(
              SCHEMA, CANONICAL, OfflineMarketCommandKindV1.OPEN_DAY, openInput.openInputHash());
      OfflineMarketCommitHeaderV1 header =
          openHeader(GENERATION_ID, commitId, nonGenesis(REQUEST_KEY_HASH), payloadHash);
      OfflineMarketCommandReceiptV1 receipt = openReceipt(header);
      OfflineMarketIdempotencyEntryV1 entry = openEntry(receipt, nonGenesis(open.inputHash()));
      OfflineMarketIdempotencyIndexV1 candidateIndex = index(entry);
      OfflineMarketRootV1 candidateRoot =
          openRoot(
              openContext,
              openingDayState,
              Optional.<OfflineMarketDaySummaryV1>empty(),
              candidateIndex);
      return candidate(header, candidateRoot, receipt, entry);
    }

    private OfflineMarketCommandReceiptV1 openReceipt(OfflineMarketCommitHeaderV1 header) {
      return OfflineMarketCommandReceiptV1.create(
          SCHEMA,
          CANONICAL,
          header.commitId(),
          OfflineMarketCommandKindV1.OPEN_DAY,
          header.requestKeyHash(),
          header.payloadHash(),
          header.headerHash(),
          -1L,
          Optional.<HashRefV1>empty(),
          0L,
          DAY_ID,
          OfflineMarketPhaseV1.DAY_OPEN,
          OptionalLong.empty());
    }

    private OfflineMarketIdempotencyEntryV1 openEntry(
        OfflineMarketCommandReceiptV1 receipt, NonGenesisHashRefV1 businessInput) {
      return entry(
          0L,
          receipt.payloadHash(),
          Optional.of(openBusinessKey()),
          Optional.of(businessInput),
          receipt,
          OfflineMarketCommandKindV1.OPEN_DAY,
          OptionalLong.empty());
    }

    private OfflineMarketIdempotencyEntryV1 entry(
        long sequence,
        NonGenesisHashRefV1 payload,
        Optional<NonGenesisHashRefV1> businessInputKey,
        Optional<NonGenesisHashRefV1> businessInput,
        OfflineMarketCommandReceiptV1 receipt,
        OfflineMarketCommandKindV1 kind,
        OptionalLong eventTick) {
      return OfflineMarketIdempotencyEntryV1.create(
          SCHEMA,
          CANONICAL,
          sequence,
          receipt.commitId(),
          businessInputKey,
          businessInput,
          receipt.requestKeyHash(),
          payload,
          receipt.headerHash(),
          receipt,
          kind,
          eventTick);
    }

    private OfflineMarketIdempotencyIndexV1 index(OfflineMarketIdempotencyEntryV1 entry) {
      return OfflineMarketIdempotencyIndexV1.create(
          SCHEMA,
          CANONICAL,
          OfflineMarketIdempotencyIndexV1.CAPACITY,
          OptionalLong.of(entry.entrySequence()),
          Arrays.asList(entry));
    }

    private OfflineMarketRootV1 openRoot(
        OfflineMarketOpenContextV1 context,
        LiquidityDayState dayState,
        Optional<OfflineMarketDaySummaryV1> summary,
        OfflineMarketIdempotencyIndexV1 index) {
      return OfflineMarketRootV1.create(
          SCHEMA,
          CANONICAL,
          0L,
          -1L,
          Optional.<HashRefV1>empty(),
          OfflineMarketPhaseV1.DAY_OPEN,
          GENERATION_ID,
          DAY_ID,
          0L,
          OptionalLong.empty(),
          context,
          base,
          Optional.<org.sectorbourse.contracts.market.LiquiditySnapshot>empty(),
          impact,
          dayState,
          summary,
          index);
    }

    private OfflineMarketCandidateV1 candidate(
        OfflineMarketCommitHeaderV1 header,
        OfflineMarketRootV1 root,
        OfflineMarketCommandReceiptV1 receipt,
        OfflineMarketIdempotencyEntryV1 entry) {
      return OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, receipt, entry);
    }

    private OfflineMarketCommitHeaderV1 tickHeader(OfflineMarketTickInputV1 input) {
      return tickHeader(GENERATION_ID, input);
    }

    private NonGenesisHashRefV1 openBusinessKey() {
      return OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashOpen(
          SCHEMA,
          CANONICAL,
          open.instrumentId(),
          open.dayId(),
          open.generationId(),
          open.schemaVersion());
    }

    private NonGenesisHashRefV1 tickBusinessKey(OfflineMarketTickInputV1 input) {
      ParticipantLiquidityInput participant = input.participantLiquidityInput();
      return OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashTick(
          input.schemaVersion(),
          input.canonicalEncodingVersion(),
          participant.instrumentId(),
          input.dayId(),
          input.tick(),
          input.generationId(),
          participant.schemaVersion());
    }

    private NonGenesisHashRefV1 tickBusinessInput(OfflineMarketTickInputV1 input) {
      return new NonGenesisHashRefV1(input.participantLiquidityInput().inputHash());
    }

    private static NonGenesisHashRefV1 tickPayload(OfflineMarketTickInputV1 input) {
      return OfflineMarketDerivedHashVerifier.recomputePayloadHash(
          SCHEMA, CANONICAL, OfflineMarketCommandKindV1.PROCESS_TICK, input.tickInputHash());
    }

    private OfflineMarketCommitHeaderV1 tickHeader(
        String generation, OfflineMarketTickInputV1 input) {
      NonGenesisHashRefV1 requestKeyHash = nonGenesis(REQUEST_KEY_HASH);
      Optional<HashRefV1> previousRootHash =
          Optional.of(new HashRefV1(openRoot.rootHash().value()));
      NonGenesisHashRefV1 commitId =
          OfflineMarketDerivedHashVerifier.recomputeCommitId(
              SCHEMA, CANONICAL, requestKeyHash, tickPayload(input), 0L, previousRootHash);
      return OfflineMarketCommitHeaderV1.create(
          SCHEMA,
          CANONICAL,
          commitId,
          OfflineMarketCommandKindV1.PROCESS_TICK,
          requestKeyHash,
          tickPayload(input),
          generation,
          DAY_ID,
          OptionalLong.of(input.tick()),
          0L,
          previousRootHash,
          1L,
          OfflineMarketPhaseV1.DAY_OPEN,
          openContext.openContextHash(),
          new NonGenesisHashRefV1(base.marketBaseSnapshotHash()),
          Optional.of(new HashRefV1(snapshot.snapshotHash())),
          new NonGenesisHashRefV1(impact.impactStateHash()),
          new NonGenesisHashRefV1(tickDayState.liquidityDayStateHash()),
          Optional.<HashRefV1>empty());
    }

    private OfflineMarketCommandReceiptV1 tickReceipt(OfflineMarketCommitHeaderV1 header) {
      return OfflineMarketCommandReceiptV1.create(
          SCHEMA,
          CANONICAL,
          header.commitId(),
          OfflineMarketCommandKindV1.PROCESS_TICK,
          header.requestKeyHash(),
          header.payloadHash(),
          header.headerHash(),
          0L,
          Optional.of(new HashRefV1(openRoot.rootHash().value())),
          1L,
          DAY_ID,
          OfflineMarketPhaseV1.DAY_OPEN,
          header.eventTick());
    }

    private OfflineMarketCommitHeaderV1 closeHeader(OfflineMarketDayCloseInputV1 input) {
      return closeHeader(GENERATION_ID, input);
    }

    private static NonGenesisHashRefV1 closePayload(OfflineMarketDayCloseInputV1 input) {
      return OfflineMarketDerivedHashVerifier.recomputePayloadHash(
          SCHEMA, CANONICAL, OfflineMarketCommandKindV1.CLOSE_DAY, input.closeInputHash());
    }

    private OfflineMarketCommitHeaderV1 closeHeader(
        String generation, OfflineMarketDayCloseInputV1 input) {
      NonGenesisHashRefV1 requestKeyHash = nonGenesis(REQUEST_KEY_HASH);
      Optional<HashRefV1> previousRootHash =
          Optional.of(new HashRefV1(tickRoot.rootHash().value()));
      NonGenesisHashRefV1 commitId =
          OfflineMarketDerivedHashVerifier.recomputeCommitId(
              SCHEMA, CANONICAL, requestKeyHash, closePayload(input), 1L, previousRootHash);
      return OfflineMarketCommitHeaderV1.create(
          SCHEMA,
          CANONICAL,
          commitId,
          OfflineMarketCommandKindV1.CLOSE_DAY,
          requestKeyHash,
          closePayload(input),
          generation,
          DAY_ID,
          OptionalLong.of(input.eventTick()),
          1L,
          previousRootHash,
          2L,
          OfflineMarketPhaseV1.DAY_CLOSED,
          openContext.openContextHash(),
          new NonGenesisHashRefV1(base.marketBaseSnapshotHash()),
          Optional.of(new HashRefV1(snapshot.snapshotHash())),
          new NonGenesisHashRefV1(impact.impactStateHash()),
          new NonGenesisHashRefV1(tickDayState.liquidityDayStateHash()),
          Optional.of(new HashRefV1(input.daySummary().summaryHash().value())));
    }

    private OfflineMarketCommandReceiptV1 closeReceipt(OfflineMarketCommitHeaderV1 header) {
      return OfflineMarketCommandReceiptV1.create(
          SCHEMA,
          CANONICAL,
          header.commitId(),
          OfflineMarketCommandKindV1.CLOSE_DAY,
          header.requestKeyHash(),
          header.payloadHash(),
          header.headerHash(),
          1L,
          Optional.of(new HashRefV1(tickRoot.rootHash().value())),
          2L,
          DAY_ID,
          OfflineMarketPhaseV1.DAY_CLOSED,
          OptionalLong.of(0L));
    }

    private org.sectorbourse.contracts.market.LiquiditySnapshot snapshot(ImpactState impactState) {
      return org.sectorbourse.contracts.market.LiquiditySnapshot.create(
          SCHEMA,
          CANONICAL,
          INSTRUMENT_ID,
          0L,
          DAY_ID,
          GENERATION_ID,
          Price.ofRaw(250000L),
          Price.ofRaw(249900L),
          Price.ofRaw(250100L),
          RateBps.ofMinorUnits(16000L),
          RateBps.ofMinorUnits(22000L),
          Quantity.ofUnits(25L),
          Quantity.ofUnits(120000L),
          Quantity.ofUnits(30000L),
          Quantity.ofUnits(30000L),
          Quantity.ofUnits(0L),
          impactState.permanentImpact(),
          RateBps.ofMinorUnits(60000L),
          impactState.permanentImpactCapBps(),
          impactState.inventoryPressureBps(),
          impactState.inventoryPressureCapBps(),
          impactState.stateVersion(),
          impactState.impactStateHash(),
          1L,
          LIQUIDITY_POLICY_HASH,
          base.marketBaseSnapshotHash(),
          open.inputId(),
          open.inputHash(),
          participant.inputId(),
          participant.inputHash(),
          1L);
    }
  }
}
