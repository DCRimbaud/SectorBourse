// 针对 Stage 2B 输入与命令的外部包黄金测试与边界测试。
// 锁定开市/跳tick/收市输入与命令及全部子对象哈希的冻结值，构成离线周期编码 ABI 的回归防线。
// 同时验证命令的期望根序列与期望根哈希围栏：开市命令为创世围栏，后续命令必须锚定前一发布根。
// 哈希不匹配时先比对冻结常量与构造夹具的字段差异，再排查编码器变更。

package org.sectorbourse.contracts.market.offlinecycle.probe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.OfflineMarketVerificationStatusV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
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
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayCloseInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketDayOpenCommandV1;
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
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootPublishRequestV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketRootV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickCommandV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketTickInputV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/** 针对 Stage 2B 输入和命令的外部包黄金测试与边界测试。 */
class OfflineInputCommandContractTest {
  private static final int SCHEMA = MarketSchemaVersions.SCHEMA_VERSION;
  private static final int CANONICAL = MarketSchemaVersions.CANONICAL_ENCODING_VERSION;
  private static final String INSTRUMENT_ID = "sxb.equity.alpha";
  private static final String GENERATION_ID = "0000000100";
  private static final long DAY_ID = 1001L;
  private static final String RUN_ID = "offline.run.alpha.v1";
  private static final String POLICY_ID = "offline.policy.alpha";
  private static final String CONFIG_HASH = repeat('1', 64);
  private static final String PARTICIPANT_STATE_HASH = repeatPair('1', '2', 32);
  private static final String TASK_SET_HASH = repeatPair('1', '4', 32);
  private static final String LIQUIDITY_POLICY_HASH = repeatPair('1', '6', 32);
  private static final String ALLOCATION_POLICY_HASH = repeatPair('1', '7', 32);
  private static final String ALLOCATION_CURVE_HASH = repeatPair('1', '8', 32);
  private static final String SOURCE_LINK_HASH = repeatPair('1', '9', 32);
  private static final String FIXTURE_CONTENT_HASH = repeatPair('1', 'a', 32);
  private static final String OPEN_CONTEXT_HASH =
      "7e5f6afb648e7dbd5a85c684cb4ab09d2aa9ab875d076c13b4a3fb0a507427af";
  private static final String DAY_SUMMARY_HASH =
      "87aa18c5e51a30df0a8a379cc01b8e9a625c26196a7587ae9481da2e8470b146";
  private static final String DAY_SUMMARY_D2_HASH =
      "000b8191e451d54d4e1ed21d9ba5b1fd181253b6e3008fd17935e557c424f917";
  private static final String ROOT_ZERO_HASH =
      "bad444300ff5af1d46cbbd00f4964deaa6eac9a5d0eba3c54a6da542ebafe5e4";
  private static final String ROOT_ONE_HASH =
      "916ccd3062a919f12539136364b94b63c09cc5b04764b3040f7f20bccdf32a3a";
  private static final String COMMIT_ID_ZERO =
      "322a1beae71b86adb62bcb123d8ba46b745830bab2a10d29d22bab5bd163f443";
  private static final String REQUEST_KEY_ZERO =
      "74c8d3dd289248234d262f3d8bc030cfb8aa5f33e21ab5e14e101db5eb3eb2e2";
  private static final String PAYLOAD_ZERO =
      "8089ac4e7b8841c67cb3271e71e069a1289741b9b1f9fa87caa372ee1c9fbdfa";
  private static final String BUSINESS_INPUT_KEY_ZERO =
      "f03af994a85e78180b4e336ab5511eda68c26c7539f9ff1bb9fad076a2239196";
  private static final String HEADER_ZERO =
      "f9a187950f30e5d9b4e88beb71c850d35e274cae055c091fe1e4804be72b2fc5";
  private static final String RECEIPT_ZERO =
      "1e43938406db9ad7e147816a24258954f787c756215a3964cfa70f442334e56e";
  private static final String ENTRY_ZERO =
      "d60f5f2202fda7128e08a7fcc05d82aa1deb45d4f5f74c8de6d0dad0b2815361";
  private static final String INDEX_ZERO =
      "ac4bac68e2b946d912a67181e60c91f5ef593ee4b2fc492e0944d24a59b4964d";
  private static final String CANDIDATE_ZERO =
      "0b11eee0c8c536740e037c2d8edb4feeee74fa3e6cf5e3d3d781b3dd9972a2c9";
  private static final String PUBLISH_REQUEST_ZERO =
      "56999162dfdaaaa9ca0d05605a25dcecdaae984218b11b2b4d5718c1f4fc5859";

  @Test
  void d1InputsAndCommandsMatchFrozenHashes() {
    Fixture d1 = Fixture.d1();

    assertEquals(
        "e6dda9739a86a3291615b56faa63f39546b9e41933fcc4988290769c11fa34e4",
        d1.openInput.openInputHash().value());
    assertEquals(
        "5c74036d26ff95f06c73300e8c06c47619666984f3e3705b8ad8fb7d6977a9af",
        d1.tickInput.tickInputHash().value());
    assertEquals(
        "52b925a33dcab80723f1c2805cfca84b8cbc99331fdcbc4932075031237ba552",
        d1.closeInput.closeInputHash().value());
    assertEquals(
        "ecee8fad5cf040959bd7323c6d20e718e9d4887fda2f1ba7dda284b7f6288d48",
        d1.openCommand.commandHash().value());
    assertEquals(
        "9bf893146c0fdb399debdfa44d1358a653b66f4faaacf7f55231651c15259a05",
        d1.tickCommand.commandHash().value());
    assertEquals(
        "f335bcf51a5fb5f744042cd1d925a802b8f87af785cbbe6e2bfd8d17cbcbfa96",
        d1.closeCommand.commandHash().value());
  }

  @Test
  void d1ChildHashesAndFencesMatchThePublishedConstructionGraph() {
    Fixture d1 = Fixture.d1();

    assertEquals(
        "9e0ddbaf952652d594ed957ea3222949cd8a6f9a3f89d13ab2d01fd4a1f26c02",
        d1.instrumentSpec.instrumentSpecHash());
    assertEquals(
        "45efec8bf592774c97c4f0cc98146816508bdba543eb9109474be0ed65b04c5a",
        d1.base.marketBaseSnapshotHash());
    assertEquals(
        "cea640965772b3591ad2e03a1044acefb9ffb883bc0ce2c646ce45174bf772be",
        d1.participantOpen.inputHash());
    assertEquals(
        "0854d1ff8a6b46858369dc1bc342e5be2d5ee380a063007ef796466771b31f5d",
        d1.impact.impactStateHash());
    assertEquals(
        "b472e850f4baa37818a210334c03b8148a02ed190126111d7db0d34cfbffd1cf",
        d1.participantLiquidity.inputHash());
    assertEquals(
        "76a490a3b04af6be291e9d1d13a6f56f0411f11e52133cc3c58ce1848b6855f2",
        d1.snapshot.snapshotHash());
    assertEquals(
        "e494cb8d751743be21e6945b68cf6756495cee7b566715843d019ff4e2c0fc87",
        d1.dayState.liquidityDayStateHash());
    assertEquals(
        "7fa145ba75d02a863df6b87e3bbaa82b1a1d203fa20225fab79736b31fe081c7",
        d1.openingDayState.liquidityDayStateHash());
    assertEquals(
        "32f4f9616b2cb49d9d9bea1ee4b7384ef4c2b2c0ff9ca4d132568277ff8aa6af",
        d1.provenance.provenanceHash().value());
    assertEquals(
        "b43438fa1842b770197c61cda041e153150a9575d2012cdf3179928e0d123775",
        d1.identityProjection.projectionHash().value());
    assertEquals(
        "3ddfdf682ca554d7d69aa66f4c4b67885bc370c9965dffd7888617245fdd2e2d",
        d1.policy.policyHash().value());

    assertEquals(-1L, d1.openCommand.expectedRootSequence());
    assertFalse(d1.openCommand.expectedRootHash().isPresent());
    assertEquals(0L, d1.tickCommand.expectedRootSequence());
    assertEquals(ROOT_ZERO_HASH, d1.tickCommand.expectedRootHash().get().value());
    assertEquals(1L, d1.closeCommand.expectedRootSequence());
    assertEquals(ROOT_ONE_HASH, d1.closeCommand.expectedRootHash().get().value());
    assertEquals(0L, d1.closeInput.eventTick());
    assertEquals(0L, d1.closeCommand.eventTick());
  }

  @Test
  void daySummariesMatchTheFrozenD1AndD2Hashes() {
    Fixture d1 = Fixture.d1();
    OfflineMarketDaySummaryV1 d2 = d2Summary();

    assertEquals(DAY_SUMMARY_HASH, d1.summary.summaryHash().value());
    assertEquals(DAY_SUMMARY_D2_HASH, d2.summaryHash().value());
    assertEquals(d1.summary, d1.closeInput.daySummary());
  }

  @Test
  void d1OpenRootAndCommitGraphMatchesTheFrozenTable() {
    Fixture d1 = Fixture.d1();
    OfflineMarketOpenContextV1 context = openContext(d1);
    OfflineMarketCommitHeaderV1 header = openHeader(d1, context);
    OfflineMarketCommandReceiptV1 receipt = openReceipt(d1, header);
    OfflineMarketIdempotencyEntryV1 entry = openEntry(d1, receipt);
    OfflineMarketIdempotencyIndexV1 index = index(entry);
    OfflineMarketRootV1 root = openRoot(d1, context, index);
    OfflineMarketCandidateV1 candidate =
        OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, receipt, entry);
    OfflineMarketRootPublishRequestV1 request =
        OfflineMarketRootPublishRequestV1.create(
            SCHEMA,
            CANONICAL,
            nonGenesis(COMMIT_ID_ZERO),
            -1L,
            Optional.<HashRefV1>empty(),
            candidate);

    assertEquals(
        "7e5f6afb648e7dbd5a85c684cb4ab09d2aa9ab875d076c13b4a3fb0a507427af",
        context.openContextHash().value());
    assertEquals(HEADER_ZERO, header.headerHash().value());
    assertEquals(RECEIPT_ZERO, receipt.receiptHash().value());
    assertEquals(ENTRY_ZERO, entry.entryHash().value());
    assertEquals(INDEX_ZERO, index.idempotencyIndexHash().value());
    assertEquals(ROOT_ZERO_HASH, root.rootHash().value());
    assertEquals(CANDIDATE_ZERO, candidate.candidateHash().value());
    assertEquals(PUBLISH_REQUEST_ZERO, request.requestHash().value());

    assertEquals(
        "ecee8fad5cf040959bd7323c6d20e718e9d4887fda2f1ba7dda284b7f6288d48",
        d1.openCommand.commandHash().value());
    assertEquals(BUSINESS_INPUT_KEY_ZERO, entry.businessInputKeyHash().get().value());
    assertEquals(
        d1.openInput.participantOpenInput().inputHash(), entry.businessInputHash().get().value());
    assertEquals(REQUEST_KEY_ZERO, entry.requestKeyHash().value());
    assertEquals(PAYLOAD_ZERO, entry.payloadHash().value());
    assertEquals(HEADER_ZERO, entry.headerHash().value());
    assertEquals(0L, entry.entrySequence());
    assertEquals(0L, receipt.committedRootSequence());
    assertEquals(OptionalLong.empty(), receipt.eventTick());
    assertEquals(OptionalLong.of(0L), index.lastEntrySequence());
    assertEquals(1, index.entries().size());
    assertEquals(entry, index.entries().get(0));
    assertEquals(-1L, root.previousRootSequence());
    assertFalse(root.previousRootHash().isPresent());
    assertEquals(OfflineMarketPhaseV1.DAY_OPEN, root.phase());
    assertFalse(root.currentLiquiditySnapshot().isPresent());
    assertFalse(root.lastClosedDaySummary().isPresent());
    assertEquals(header, candidate.header());
    assertEquals(root, candidate.root());
    assertEquals(receipt, candidate.receipt());
    assertEquals(entry, candidate.entry());
    assertEquals(candidate, request.candidate());
    assertEquals(-1L, request.expectedRootSequence());
    assertFalse(request.expectedRootHash().isPresent());
  }

  @Test
  void commitIdDerivationMatchesGoldenZeroAndRejectsArbitraryNonZero() {
    VerificationFixture fixture = VerificationFixture.d1();

    assertTrue(
        OfflineMarketDerivedHashVerifier.matchesCommitId(
            nonGenesis(COMMIT_ID_ZERO),
            SCHEMA,
            CANONICAL,
            fixture.entry().requestKeyHash(),
            fixture.entry().payloadHash(),
            -1L,
            Optional.<HashRefV1>empty()));
    assertFalse(
        OfflineMarketDerivedHashVerifier.matchesCommitId(
            nonGenesis(repeat('f', 64)),
            SCHEMA,
            CANONICAL,
            fixture.entry().requestKeyHash(),
            fixture.entry().payloadHash(),
            -1L,
            Optional.<HashRefV1>empty()));
  }

  @Test
  void derivedOpenIdentityHashesMatchTheFrozenGoldenGraph() {
    VerificationFixture fixture = VerificationFixture.d1();
    OfflineMarketDayOpenInputV1 input = fixture.openDayInput();

    assertEquals(
        REQUEST_KEY_ZERO,
        OfflineMarketDerivedHashVerifier.recomputeRequestKeyHash(
                SCHEMA,
                CANONICAL,
                OfflineMarketCommandKindV1.OPEN_DAY,
                fixture.openCommand().commandId(),
                input.generationId(),
                input.dayId(),
                OptionalLong.empty())
            .value());
    assertEquals(
        PAYLOAD_ZERO,
        OfflineMarketDerivedHashVerifier.recomputePayloadHash(
                SCHEMA, CANONICAL, OfflineMarketCommandKindV1.OPEN_DAY, input.openInputHash())
            .value());
    assertEquals(
        BUSINESS_INPUT_KEY_ZERO,
        OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashOpen(
                SCHEMA,
                CANONICAL,
                input.instrumentSpec().instrumentId(),
                input.dayId(),
                input.generationId(),
                input.participantOpenInput().schemaVersion())
            .value());
  }

  @Test
  void derivedTickBusinessInputKeyMatchesTheFrozenGoldenGraph() {
    VerificationFixture fixture = VerificationFixture.d1();
    OfflineMarketTickInputV1 input = fixture.tickInput();

    assertEquals(
        "4a11dd43f1656da6f8691ae9e9e5a9c5003cdd236a4649358519d1de7131720c",
        OfflineMarketDerivedHashVerifier.recomputeBusinessInputKeyHashTick(
                SCHEMA,
                CANONICAL,
                input.participantLiquidityInput().instrumentId(),
                input.dayId(),
                input.tick(),
                input.generationId(),
                input.participantLiquidityInput().schemaVersion())
            .value());
  }

  @Test
  void idempotencyIndexRejectsCapacityAndSequenceViolations() {
    Fixture d1 = Fixture.d1();
    OfflineMarketCommandReceiptV1 receiptZero = openReceipt(d1, openHeader(d1, openContext(d1)));
    OfflineMarketIdempotencyEntryV1 entryZero = openEntry(d1, receiptZero);
    OfflineMarketIdempotencyEntryV1 entryOne =
        entryWithSequence(d1, openContext(d1), 1L, entryZero);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketIdempotencyIndexV1.create(
                SCHEMA,
                CANONICAL,
                4097,
                OptionalLong.empty(),
                new ArrayList<OfflineMarketIdempotencyEntryV1>()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketIdempotencyIndexV1.create(
                SCHEMA,
                CANONICAL,
                OfflineMarketIdempotencyIndexV1.CAPACITY,
                OptionalLong.of(1L),
                Arrays.asList(entryZero, entryZero)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketIdempotencyIndexV1.create(
                SCHEMA,
                CANONICAL,
                OfflineMarketIdempotencyIndexV1.CAPACITY,
                OptionalLong.of(1L),
                Arrays.asList(entryOne, entryZero)));
  }

  @Test
  void rootRejectsSequenceIndexAndPreviousReferenceMismatches() {
    Fixture d1 = Fixture.d1();
    OfflineMarketOpenContextV1 context = openContext(d1);
    OfflineMarketIdempotencyIndexV1 emptyIndex =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.empty(),
            new ArrayList<OfflineMarketIdempotencyEntryV1>());
    OfflineMarketCommandReceiptV1 receiptZero = openReceipt(d1, openHeader(d1, context));
    OfflineMarketIdempotencyEntryV1 entryZero = openEntry(d1, receiptZero);
    OfflineMarketIdempotencyEntryV1 entryOne = entryWithSequence(d1, context, 1L, entryZero);
    OfflineMarketIdempotencyIndexV1 indexWithTwoEntries =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(1L),
            Arrays.asList(entryZero, entryOne));

    assertThrows(IllegalArgumentException.class, () -> openRoot(d1, context, emptyIndex));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            rootWithSequenceAndPrevious(
                d1, context, index(entryZero), 0L, 0L, Optional.of(new HashRefV1(ROOT_ZERO_HASH))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            rootWithSequenceAndPrevious(
                d1, context, indexWithTwoEntries, 1L, 0L, Optional.<HashRefV1>empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            rootWithSequenceAndPrevious(
                d1,
                context,
                indexWithTwoEntries,
                1L,
                0L,
                Optional.of(new HashRefV1(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            rootWithSequenceAndPrevious(
                d1,
                context,
                indexWithTwoEntries,
                1L,
                1L,
                Optional.of(new HashRefV1(ROOT_ZERO_HASH))));
  }

  @Test
  void receiptApiExcludesRootCandidateEntryAndReplayFields() {
    List<String> forbiddenNames =
        Arrays.asList(
            "committedRootHash",
            "rootHash",
            "candidateHash",
            "entryHash",
            "replayStatus",
            "status");

    for (Field field : OfflineMarketCommandReceiptV1.class.getDeclaredFields()) {
      assertFalse(forbiddenNames.contains(field.getName()), field.getName());
      assertFalse(OfflineMarketCandidateV1.class.isAssignableFrom(field.getType()));
      assertFalse(OfflineMarketRootV1.class.isAssignableFrom(field.getType()));
      assertFalse(OfflineMarketIdempotencyEntryV1.class.isAssignableFrom(field.getType()));
    }
    for (Method method : OfflineMarketCommandReceiptV1.class.getMethods()) {
      assertFalse(forbiddenNames.contains(method.getName()), method.getName());
      assertFalse(OfflineMarketCandidateV1.class.isAssignableFrom(method.getReturnType()));
      assertFalse(OfflineMarketRootV1.class.isAssignableFrom(method.getReturnType()));
      assertFalse(OfflineMarketIdempotencyEntryV1.class.isAssignableFrom(method.getReturnType()));
    }
  }

  @Test
  void candidatePublishRequestAndImmutableContractsRejectNullAndMutation() {
    Fixture d1 = Fixture.d1();
    OfflineMarketOpenContextV1 context = openContext(d1);
    OfflineMarketCommitHeaderV1 header = openHeader(d1, context);
    OfflineMarketCommandReceiptV1 receipt = openReceipt(d1, header);
    OfflineMarketIdempotencyEntryV1 entry = openEntry(d1, receipt);
    OfflineMarketIdempotencyIndexV1 index = index(entry);
    OfflineMarketRootV1 root = openRoot(d1, context, index);
    OfflineMarketCandidateV1 candidate =
        OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, receipt, entry);

    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, null, root, receipt, entry));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, null, receipt, entry));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, null, entry));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, receipt, null));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketRootPublishRequestV1.create(
                SCHEMA, CANONICAL, null, -1L, Optional.<HashRefV1>empty(), candidate));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketRootPublishRequestV1.create(
                SCHEMA, CANONICAL, nonGenesis(COMMIT_ID_ZERO), -1L, null, candidate));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketRootPublishRequestV1.create(
                SCHEMA,
                CANONICAL,
                nonGenesis(COMMIT_ID_ZERO),
                -1L,
                Optional.<HashRefV1>empty(),
                null));

    List<OfflineMarketIdempotencyEntryV1> mutableEntries =
        new ArrayList<OfflineMarketIdempotencyEntryV1>();
    mutableEntries.add(entry);
    OfflineMarketIdempotencyIndexV1 defensive =
        OfflineMarketIdempotencyIndexV1.create(
            SCHEMA,
            CANONICAL,
            OfflineMarketIdempotencyIndexV1.CAPACITY,
            OptionalLong.of(0L),
            mutableEntries);
    mutableEntries.clear();
    assertEquals(1, defensive.entries().size());
    assertThrows(UnsupportedOperationException.class, () -> defensive.entries().clear());

    assertAllInstanceFieldsPrivateFinal(
        OfflineMarketOpenContextV1.class,
        OfflineMarketCommitHeaderV1.class,
        OfflineMarketCommandReceiptV1.class,
        OfflineMarketIdempotencyEntryV1.class,
        OfflineMarketIdempotencyIndexV1.class,
        OfflineMarketRootV1.class,
        OfflineMarketCandidateV1.class,
        OfflineMarketRootPublishRequestV1.class);
    assertEquals(15, instanceFieldCount(OfflineMarketOpenContextV1.class));
    assertEquals(20, instanceFieldCount(OfflineMarketCommitHeaderV1.class));
    assertEquals(14, instanceFieldCount(OfflineMarketCommandReceiptV1.class));
    assertEquals(13, instanceFieldCount(OfflineMarketIdempotencyEntryV1.class));
    assertEquals(6, instanceFieldCount(OfflineMarketIdempotencyIndexV1.class));
    assertEquals(18, instanceFieldCount(OfflineMarketRootV1.class));
    assertEquals(7, instanceFieldCount(OfflineMarketCandidateV1.class));
    assertEquals(7, instanceFieldCount(OfflineMarketRootPublishRequestV1.class));
  }

  @Test
  void objectHashVerifierMatchesAllEighteenFrozenObjects() {
    VerificationFixture fixture = VerificationFixture.d1();
    List<OfflineMarketObjectHashVerificationResultV1> results =
        Arrays.asList(
            OfflineMarketObjectHashVerifier.verifyProvenance(fixture.d1.provenance),
            OfflineMarketObjectHashVerifier.verifyIdentityProjection(fixture.d1.identityProjection),
            OfflineMarketObjectHashVerifier.verifyTickPolicy(fixture.d1.policy),
            OfflineMarketObjectHashVerifier.verifyDayOpenInput(fixture.d1.openInput),
            OfflineMarketObjectHashVerifier.verifyTickInput(fixture.d1.tickInput),
            OfflineMarketObjectHashVerifier.verifyDayCloseInput(fixture.d1.closeInput),
            OfflineMarketObjectHashVerifier.verifyDayOpenCommand(fixture.d1.openCommand),
            OfflineMarketObjectHashVerifier.verifyTickCommand(fixture.d1.tickCommand),
            OfflineMarketObjectHashVerifier.verifyDayCloseCommand(fixture.d1.closeCommand),
            OfflineMarketObjectHashVerifier.verifyOpenContext(fixture.context),
            OfflineMarketObjectHashVerifier.verifyDaySummary(fixture.d1.summary),
            OfflineMarketObjectHashVerifier.verifyCommitHeader(fixture.header),
            OfflineMarketObjectHashVerifier.verifyReceipt(fixture.receipt),
            OfflineMarketObjectHashVerifier.verifyIdempotencyEntry(fixture.entry),
            OfflineMarketObjectHashVerifier.verifyIdempotencyIndex(fixture.index),
            OfflineMarketObjectHashVerifier.verifyRoot(fixture.root),
            OfflineMarketObjectHashVerifier.verifyCandidate(fixture.candidate),
            OfflineMarketObjectHashVerifier.verifyRootPublishRequest(fixture.request));
    List<OfflineMarketObjectKindV1> expectedKinds =
        Arrays.asList(
            OfflineMarketObjectKindV1.OFFLINE_FIXTURE_PROVENANCE,
            OfflineMarketObjectKindV1.ISSUER_INSTRUMENT_IDENTITY_PROJECTION,
            OfflineMarketObjectKindV1.OFFLINE_TICK_POLICY,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_INPUT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_INPUT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_INPUT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_COMMAND,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_COMMAND,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_COMMAND,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMAND_RECEIPT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT_PUBLISH_REQUEST);

    assertEquals(18, results.size());
    assertEquals(results.size(), expectedKinds.size());
    for (int index = 0; index < results.size(); index++) {
      assertMatch(results.get(index), expectedKinds.get(index));
    }
  }

  @Test
  void objectHashVerifierDetectsMismatchForEveryFrozenObject() throws Exception {
    VerificationFixture fixture = VerificationFixture.d1();
    corruptStoredHash(fixture.d1.provenance, "provenanceHash");
    corruptStoredHash(fixture.d1.identityProjection, "projectionHash");
    corruptStoredHash(fixture.d1.policy, "policyHash");
    corruptStoredHash(fixture.d1.openInput, "openInputHash");
    corruptStoredHash(fixture.d1.tickInput, "tickInputHash");
    corruptStoredHash(fixture.d1.closeInput, "closeInputHash");
    corruptStoredHash(fixture.d1.openCommand, "commandHash");
    corruptStoredHash(fixture.d1.tickCommand, "commandHash");
    corruptStoredHash(fixture.d1.closeCommand, "commandHash");
    corruptStoredHash(fixture.context, "openContextHash");
    corruptStoredHash(fixture.d1.summary, "summaryHash");
    corruptStoredHash(fixture.header, "headerHash");
    corruptStoredHash(fixture.receipt, "receiptHash");
    corruptStoredHash(fixture.entry, "entryHash");
    corruptStoredHash(fixture.index, "idempotencyIndexHash");
    corruptStoredHash(fixture.root, "rootHash");
    corruptStoredHash(fixture.candidate, "candidateHash");
    corruptStoredHash(fixture.request, "requestHash");

    List<OfflineMarketObjectHashVerificationResultV1> results =
        Arrays.asList(
            OfflineMarketObjectHashVerifier.verifyProvenance(fixture.d1.provenance),
            OfflineMarketObjectHashVerifier.verifyIdentityProjection(fixture.d1.identityProjection),
            OfflineMarketObjectHashVerifier.verifyTickPolicy(fixture.d1.policy),
            OfflineMarketObjectHashVerifier.verifyDayOpenInput(fixture.d1.openInput),
            OfflineMarketObjectHashVerifier.verifyTickInput(fixture.d1.tickInput),
            OfflineMarketObjectHashVerifier.verifyDayCloseInput(fixture.d1.closeInput),
            OfflineMarketObjectHashVerifier.verifyDayOpenCommand(fixture.d1.openCommand),
            OfflineMarketObjectHashVerifier.verifyTickCommand(fixture.d1.tickCommand),
            OfflineMarketObjectHashVerifier.verifyDayCloseCommand(fixture.d1.closeCommand),
            OfflineMarketObjectHashVerifier.verifyOpenContext(fixture.context),
            OfflineMarketObjectHashVerifier.verifyDaySummary(fixture.d1.summary),
            OfflineMarketObjectHashVerifier.verifyCommitHeader(fixture.header),
            OfflineMarketObjectHashVerifier.verifyReceipt(fixture.receipt),
            OfflineMarketObjectHashVerifier.verifyIdempotencyEntry(fixture.entry),
            OfflineMarketObjectHashVerifier.verifyIdempotencyIndex(fixture.index),
            OfflineMarketObjectHashVerifier.verifyRoot(fixture.root),
            OfflineMarketObjectHashVerifier.verifyCandidate(fixture.candidate),
            OfflineMarketObjectHashVerifier.verifyRootPublishRequest(fixture.request));

    assertEquals(18, results.size());
    for (OfflineMarketObjectHashVerificationResultV1 result : results) {
      assertEquals(OfflineMarketVerificationStatusV1.MISMATCH, result.status());
      assertFalse(result.storedHash().value().equals(result.recomputedHash().value()));
    }
  }

  @Test
  void objectHashVerifierPublicApiIsExactlyTheFrozenTypedSurface() throws Exception {
    Class<?> canonicalEncoder =
        Class.forName("org.sectorbourse.contracts.market.offlinecycle.OfflineCanonicalHash");
    assertFalse(Modifier.isPublic(canonicalEncoder.getModifiers()));
    assertTrue(Modifier.isPublic(OfflineMarketObjectHashVerifier.class.getModifiers()));
    assertTrue(Modifier.isFinal(OfflineMarketObjectHashVerifier.class.getModifiers()));
    assertTrue(Modifier.isPublic(OfflineMarketObjectHashVerificationResultV1.class.getModifiers()));
    assertTrue(Modifier.isFinal(OfflineMarketObjectHashVerificationResultV1.class.getModifiers()));
    assertEquals(4, instanceFieldCount(OfflineMarketObjectHashVerificationResultV1.class));
    assertAllInstanceFieldsPrivateFinal(OfflineMarketObjectHashVerificationResultV1.class);
    for (java.lang.reflect.Constructor<?> constructor :
        OfflineMarketObjectHashVerificationResultV1.class.getDeclaredConstructors()) {
      assertFalse(Modifier.isPublic(constructor.getModifiers()));
    }

    int publicMethodCount = 0;
    for (Method method : OfflineMarketObjectHashVerifier.class.getDeclaredMethods()) {
      if (!Modifier.isPublic(method.getModifiers())) {
        continue;
      }
      publicMethodCount++;
      assertTrue(Modifier.isStatic(method.getModifiers()), method.getName());
      assertEquals(OfflineMarketObjectHashVerificationResultV1.class, method.getReturnType());
      assertEquals(1, method.getParameterCount());
      assertFalse(method.getParameterTypes()[0].getSimpleName().contains("Canonical"));
    }
    assertEquals(18, publicMethodCount);
    assertEquals(1, OfflineMarketObjectHashVerifier.class.getDeclaredConstructors().length);
    assertTrue(
        Modifier.isPrivate(
            OfflineMarketObjectHashVerifier.class.getDeclaredConstructors()[0].getModifiers()));

    String[] methodNames =
        new String[] {
          "verifyProvenance",
          "verifyIdentityProjection",
          "verifyTickPolicy",
          "verifyDayOpenInput",
          "verifyTickInput",
          "verifyDayCloseInput",
          "verifyDayOpenCommand",
          "verifyTickCommand",
          "verifyDayCloseCommand",
          "verifyOpenContext",
          "verifyDaySummary",
          "verifyCommitHeader",
          "verifyReceipt",
          "verifyIdempotencyEntry",
          "verifyIdempotencyIndex",
          "verifyRoot",
          "verifyCandidate",
          "verifyRootPublishRequest"
        };
    Class<?>[] parameterTypes =
        new Class<?>[] {
          OfflineFixtureProvenanceV1.class,
          IssuerInstrumentIdentityProjectionV1.class,
          OfflineTickPolicyV1.class,
          OfflineMarketDayOpenInputV1.class,
          OfflineMarketTickInputV1.class,
          OfflineMarketDayCloseInputV1.class,
          OfflineMarketDayOpenCommandV1.class,
          OfflineMarketTickCommandV1.class,
          OfflineMarketDayCloseCommandV1.class,
          OfflineMarketOpenContextV1.class,
          OfflineMarketDaySummaryV1.class,
          OfflineMarketCommitHeaderV1.class,
          OfflineMarketCommandReceiptV1.class,
          OfflineMarketIdempotencyEntryV1.class,
          OfflineMarketIdempotencyIndexV1.class,
          OfflineMarketRootV1.class,
          OfflineMarketCandidateV1.class,
          OfflineMarketRootPublishRequestV1.class
        };
    for (int index = 0; index < methodNames.length; index++) {
      Method method =
          OfflineMarketObjectHashVerifier.class.getMethod(
              methodNames[index], parameterTypes[index]);
      assertEquals(OfflineMarketObjectHashVerificationResultV1.class, method.getReturnType());
    }
  }

  @Test
  void objectHashVerifierRejectsNullForEveryTypedEntry() {
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyProvenance(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyIdentityProjection(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyTickPolicy(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyDayOpenInput(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyTickInput(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyDayCloseInput(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyDayOpenCommand(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyTickCommand(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyDayCloseCommand(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyOpenContext(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyDaySummary(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyCommitHeader(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyReceipt(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyIdempotencyEntry(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyIdempotencyIndex(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyRoot(null));
    assertThrows(
        NullPointerException.class, () -> OfflineMarketObjectHashVerifier.verifyCandidate(null));
    assertThrows(
        NullPointerException.class,
        () -> OfflineMarketObjectHashVerifier.verifyRootPublishRequest(null));
  }

  @Test
  void summaryLocalBoundsPreviousLinksAndNonGenesisRulesAreStrict() {
    Fixture d1 = Fixture.d1();
    OfflineMarketDaySummaryV1 summary = d1.summary;
    String genesis = MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH;

    assertThrows(IllegalArgumentException.class, () -> summaryWithVersions(summary, 0, CANONICAL));
    assertThrows(IllegalArgumentException.class, () -> summaryWithVersions(summary, SCHEMA, 2));
    assertThrows(IllegalArgumentException.class, () -> summaryWithSequence(summary, -1L));
    assertThrows(IllegalArgumentException.class, () -> summaryWithDayId(summary, -1L));
    assertThrows(IllegalArgumentException.class, () -> summaryWithOpenRootSequence(summary, -1L));
    assertThrows(IllegalArgumentException.class, () -> summaryWithCloseRootSequence(summary, -1L));
    assertThrows(
        IllegalArgumentException.class, () -> summaryWithGenerationId(summary, "000000010"));
    assertThrows(
        IllegalArgumentException.class, () -> summaryWithGenerationId(summary, "00000001000"));
    assertThrows(NullPointerException.class, () -> summaryWithPreviousSummary(summary, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> summaryWithPreviousSummary(summary, Optional.of(new HashRefV1(DAY_SUMMARY_HASH))));
    assertThrows(
        IllegalArgumentException.class,
        () -> summaryWithPreviousSummary(summary, Optional.of(new HashRefV1(genesis))));
    assertThrows(
        IllegalArgumentException.class,
        () -> summaryWithSequenceAndPrevious(summary, 1L, Optional.<HashRefV1>empty()));
  }

  @Test
  void versionsAndGenerationIdentifiersAreStrict() {
    Fixture d1 = Fixture.d1();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayOpenInputV1.create(
                0,
                CANONICAL,
                RUN_ID,
                GENERATION_ID,
                DAY_ID,
                d1.instrumentSpec,
                d1.identityProjection,
                POLICY_ID,
                1L,
                d1.participantOpen,
                d1.base,
                d1.impact,
                d1.dayState,
                d1.provenance));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketTickInputV1.create(
                SCHEMA,
                2,
                GENERATION_ID,
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                d1.base,
                d1.participantLiquidity,
                d1.snapshot,
                d1.impact,
                d1.dayState));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseInputV1.create(
                SCHEMA,
                CANONICAL,
                "000000010",
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                nonGenesis(d1.dayState.liquidityDayStateHash()),
                Optional.of(new HashRefV1(d1.snapshot.snapshotHash())),
                d1.summary));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.close.d1",
                1L,
                Optional.of(new HashRefV1(ROOT_ONE_HASH)),
                -1L,
                d1.closeInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseInputV1.create(
                SCHEMA,
                CANONICAL,
                "00000001000",
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                nonGenesis(d1.dayState.liquidityDayStateHash()),
                Optional.of(new HashRefV1(d1.snapshot.snapshotHash())),
                d1.summary));
  }

  @Test
  void negativeAndOverflowLikeLocalValuesAreRejected() {
    Fixture d1 = Fixture.d1();
    String oversizedRunId = repeat('a', 97);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayOpenInputV1.create(
                SCHEMA,
                CANONICAL,
                oversizedRunId,
                GENERATION_ID,
                DAY_ID,
                d1.instrumentSpec,
                d1.identityProjection,
                POLICY_ID,
                1L,
                d1.participantOpen,
                d1.base,
                d1.impact,
                d1.dayState,
                d1.provenance));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayOpenInputV1.create(
                SCHEMA,
                CANONICAL,
                RUN_ID,
                GENERATION_ID,
                -1L,
                d1.instrumentSpec,
                d1.identityProjection,
                POLICY_ID,
                -1L,
                d1.participantOpen,
                d1.base,
                d1.impact,
                d1.dayState,
                d1.provenance));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketTickInputV1.create(
                SCHEMA,
                CANONICAL,
                GENERATION_ID,
                Long.MIN_VALUE,
                Long.MIN_VALUE,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                d1.base,
                d1.participantLiquidity,
                d1.snapshot,
                d1.impact,
                d1.dayState));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseInputV1.create(
                SCHEMA,
                CANONICAL,
                GENERATION_ID,
                DAY_ID,
                Long.MIN_VALUE,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                nonGenesis(d1.dayState.liquidityDayStateHash()),
                Optional.of(new HashRefV1(d1.snapshot.snapshotHash())),
                d1.summary));
  }

  @Test
  void commandRootFencesAreLocallyConsistent() {
    Fixture d1 = Fixture.d1();
    HashRefV1 rootZero = new HashRefV1(ROOT_ZERO_HASH);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayOpenCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.open.d1",
                -2L,
                Optional.<HashRefV1>empty(),
                d1.openInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayOpenCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.open.d1",
                -1L,
                Optional.of(rootZero),
                d1.openInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayOpenCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.open.d1",
                0L,
                Optional.<HashRefV1>empty(),
                d1.openInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketTickCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.tick.d1",
                -1L,
                Optional.of(rootZero),
                d1.tickInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketTickCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.tick.d1",
                0L,
                Optional.<HashRefV1>empty(),
                d1.tickInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.close.d1",
                1L,
                Optional.<HashRefV1>empty(),
                0L,
                d1.closeInput));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.close.d1",
                -1L,
                Optional.of(new HashRefV1(ROOT_ONE_HASH)),
                0L,
                d1.closeInput));
  }

  @Test
  void commandEventTickRemainsAnIndependentLocalField() {
    Fixture d1 = Fixture.d1();

    OfflineMarketDayCloseCommandV1 command =
        OfflineMarketDayCloseCommandV1.create(
            SCHEMA,
            CANONICAL,
            "offline.command.close.d1",
            1L,
            Optional.of(new HashRefV1(ROOT_ONE_HASH)),
            1L,
            d1.closeInput);

    assertEquals(1L, command.eventTick());
    assertEquals(0L, command.closeDayInput().eventTick());
  }

  @Test
  void nullChildrenAndOptionalContainersAreRejected() {
    Fixture d1 = Fixture.d1();

    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketDayOpenInputV1.create(
                SCHEMA,
                CANONICAL,
                RUN_ID,
                GENERATION_ID,
                DAY_ID,
                null,
                d1.identityProjection,
                POLICY_ID,
                1L,
                d1.participantOpen,
                d1.base,
                d1.impact,
                d1.dayState,
                d1.provenance));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketTickInputV1.create(
                SCHEMA,
                CANONICAL,
                GENERATION_ID,
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                d1.base,
                d1.participantLiquidity,
                null,
                d1.impact,
                d1.dayState));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketDayCloseInputV1.create(
                SCHEMA,
                CANONICAL,
                GENERATION_ID,
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                nonGenesis(d1.dayState.liquidityDayStateHash()),
                null,
                d1.summary));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketDayOpenCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.open.d1",
                -1L,
                Optional.<HashRefV1>empty(),
                null));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketTickCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.tick.d1",
                0L,
                Optional.of(new HashRefV1(ROOT_ZERO_HASH)),
                null));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineMarketDayCloseCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.close.d1",
                1L,
                Optional.of(new HashRefV1(ROOT_ONE_HASH)),
                0L,
                null));
  }

  @Test
  void genesisIsRejectedWhereNonGenesisHashesAreRequired() {
    Fixture d1 = Fixture.d1();
    String genesis = MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH;

    assertThrows(IllegalArgumentException.class, () -> new NonGenesisHashRefV1(genesis));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseInputV1.create(
                SCHEMA,
                CANONICAL,
                GENERATION_ID,
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                nonGenesis(genesis),
                nonGenesis(ALLOCATION_POLICY_HASH),
                nonGenesis(SOURCE_LINK_HASH),
                nonGenesis(FIXTURE_CONTENT_HASH),
                Optional.of(new HashRefV1(SOURCE_LINK_HASH)),
                d1.summary));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketDayCloseInputV1.create(
                SCHEMA,
                CANONICAL,
                GENERATION_ID,
                DAY_ID,
                0L,
                nonGenesis(OPEN_CONTEXT_HASH),
                d1.identityProjection.projectionHash(),
                d1.policy.policyHash(),
                d1.provenance.provenanceHash(),
                nonGenesis(d1.dayState.liquidityDayStateHash()),
                Optional.of(new HashRefV1(genesis)),
                d1.summary));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineMarketTickCommandV1.create(
                SCHEMA,
                CANONICAL,
                "offline.command.tick.d1",
                0L,
                Optional.of(new HashRefV1(genesis)),
                d1.tickInput));
  }

  @Test
  void closeFieldsAcceptLocalNonNegativeValuesWithoutCrossObjectEquality() {
    Fixture d1 = Fixture.d1();

    OfflineMarketDayCloseInputV1 closeInput =
        OfflineMarketDayCloseInputV1.create(
            SCHEMA,
            CANONICAL,
            GENERATION_ID,
            DAY_ID,
            Long.MAX_VALUE,
            nonGenesis(OPEN_CONTEXT_HASH),
            d1.identityProjection.projectionHash(),
            d1.policy.policyHash(),
            d1.provenance.provenanceHash(),
            nonGenesis(d1.dayState.liquidityDayStateHash()),
            Optional.<HashRefV1>empty(),
            d1.summary);

    assertEquals(Long.MAX_VALUE, closeInput.eventTick());
    assertFalse(closeInput.expectedLastSnapshotHash().isPresent());
  }

  @Test
  void inputAndCommandTypesAreFinalPrivateAndDefensive() throws ReflectiveOperationException {
    List<Class<?>> types =
        Arrays.asList(
            OfflineMarketDaySummaryV1.class,
            OfflineMarketDayOpenInputV1.class,
            OfflineMarketTickInputV1.class,
            OfflineMarketDayCloseInputV1.class,
            OfflineMarketDayOpenCommandV1.class,
            OfflineMarketTickCommandV1.class,
            OfflineMarketDayCloseCommandV1.class);

    for (Class<?> type : types) {
      assertTrue(Modifier.isFinal(type.getModifiers()), type.getName());
      for (Field field : type.getDeclaredFields()) {
        assertTrue(Modifier.isPrivate(field.getModifiers()), field.toString());
        assertTrue(Modifier.isFinal(field.getModifiers()), field.toString());
      }
      for (Method method : type.getMethods()) {
        assertFalse(method.getName().startsWith("set"), method.toString());
      }
    }

    Fixture first = Fixture.d1();
    Fixture second = Fixture.d1();
    assertEquals(first.openInput, second.openInput);
    assertEquals(first.tickInput, second.tickInput);
    assertEquals(first.closeInput, second.closeInput);
    assertEquals(first.summary, second.summary);
    assertEquals(first.openCommand, second.openCommand);
    assertEquals(first.tickCommand, second.tickCommand);
    assertEquals(first.closeCommand, second.closeCommand);
  }

  private static NonGenesisHashRefV1 nonGenesis(String value) {
    return new NonGenesisHashRefV1(value);
  }

  private static String repeat(char value, int count) {
    char[] characters = new char[count];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static String repeatPair(char first, char second, int count) {
    char[] characters = new char[count * 2];
    for (int index = 0; index < count; index++) {
      characters[index * 2] = first;
      characters[index * 2 + 1] = second;
    }
    return new String(characters);
  }

  private static OfflineMarketDaySummaryV1 summaryWithSequence(
      OfflineMarketDaySummaryV1 value, long summarySequence) {
    return summaryWith(
        value,
        summarySequence,
        value.generationId(),
        value.dayId(),
        value.dayOpenRootSequence(),
        value.dayCloseRootSequence(),
        value.previousSummaryHash());
  }

  private static OfflineMarketDaySummaryV1 summaryWithVersions(
      OfflineMarketDaySummaryV1 value, int schemaVersion, int canonicalEncodingVersion) {
    return OfflineMarketDaySummaryV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        value.summarySequence(),
        value.generationId(),
        value.dayId(),
        value.dayOpenRootSequence(),
        value.dayCloseRootSequence(),
        value.openContextHash(),
        value.participantOpenInputHash(),
        value.openingBaseSnapshotHash(),
        value.closingBaseSnapshotHash(),
        value.openingImpactStateHash(),
        value.closingImpactStateHash(),
        value.finalLiquiditySnapshotHash(),
        value.closingLiquidityDayStateHash(),
        value.previousSummaryHash(),
        value.fixtureProvenanceHash(),
        value.tickPolicyHash());
  }

  private static OfflineMarketDaySummaryV1 summaryWithDayId(
      OfflineMarketDaySummaryV1 value, long dayId) {
    return summaryWith(
        value,
        value.summarySequence(),
        value.generationId(),
        dayId,
        value.dayOpenRootSequence(),
        value.dayCloseRootSequence(),
        value.previousSummaryHash());
  }

  private static OfflineMarketDaySummaryV1 summaryWithOpenRootSequence(
      OfflineMarketDaySummaryV1 value, long dayOpenRootSequence) {
    return summaryWith(
        value,
        value.summarySequence(),
        value.generationId(),
        value.dayId(),
        dayOpenRootSequence,
        value.dayCloseRootSequence(),
        value.previousSummaryHash());
  }

  private static OfflineMarketDaySummaryV1 summaryWithCloseRootSequence(
      OfflineMarketDaySummaryV1 value, long dayCloseRootSequence) {
    return summaryWith(
        value,
        value.summarySequence(),
        value.generationId(),
        value.dayId(),
        value.dayOpenRootSequence(),
        dayCloseRootSequence,
        value.previousSummaryHash());
  }

  private static OfflineMarketDaySummaryV1 summaryWithGenerationId(
      OfflineMarketDaySummaryV1 value, String generationId) {
    return summaryWith(
        value,
        value.summarySequence(),
        generationId,
        value.dayId(),
        value.dayOpenRootSequence(),
        value.dayCloseRootSequence(),
        value.previousSummaryHash());
  }

  private static OfflineMarketDaySummaryV1 summaryWithPreviousSummary(
      OfflineMarketDaySummaryV1 value, Optional<HashRefV1> previousSummaryHash) {
    return summaryWith(
        value,
        value.summarySequence(),
        value.generationId(),
        value.dayId(),
        value.dayOpenRootSequence(),
        value.dayCloseRootSequence(),
        previousSummaryHash);
  }

  private static OfflineMarketDaySummaryV1 summaryWithSequenceAndPrevious(
      OfflineMarketDaySummaryV1 value,
      long summarySequence,
      Optional<HashRefV1> previousSummaryHash) {
    return summaryWith(
        value,
        summarySequence,
        value.generationId(),
        value.dayId(),
        value.dayOpenRootSequence(),
        value.dayCloseRootSequence(),
        previousSummaryHash);
  }

  private static OfflineMarketDaySummaryV1 summaryWith(
      OfflineMarketDaySummaryV1 value,
      long summarySequence,
      String generationId,
      long dayId,
      long dayOpenRootSequence,
      long dayCloseRootSequence,
      Optional<HashRefV1> previousSummaryHash) {
    return OfflineMarketDaySummaryV1.create(
        SCHEMA,
        CANONICAL,
        summarySequence,
        generationId,
        dayId,
        dayOpenRootSequence,
        dayCloseRootSequence,
        value.openContextHash(),
        value.participantOpenInputHash(),
        value.openingBaseSnapshotHash(),
        value.closingBaseSnapshotHash(),
        value.openingImpactStateHash(),
        value.closingImpactStateHash(),
        value.finalLiquiditySnapshotHash(),
        value.closingLiquidityDayStateHash(),
        previousSummaryHash,
        value.fixtureProvenanceHash(),
        value.tickPolicyHash());
  }

  private static OfflineMarketDaySummaryV1 d2Summary() {
    return OfflineMarketDaySummaryV1.create(
        SCHEMA,
        CANONICAL,
        1L,
        "0000000200",
        1002L,
        3L,
        5L,
        nonGenesis("6cb1a8d10bd7eb25df002610aa0836a5ac0bf0d374ca0ae3485cc2573cccbbb3"),
        nonGenesis("9d89ca76938d6bfeb84419c4dec11d91daefa9d52db03f6cfd73ab9f58f90a45"),
        nonGenesis("5609fadbe51c8e2e07ddc81cbbe7bf94fe7d3d40e82ed2038750b6832f062e4d"),
        nonGenesis("5609fadbe51c8e2e07ddc81cbbe7bf94fe7d3d40e82ed2038750b6832f062e4d"),
        nonGenesis("0854d1ff8a6b46858369dc1bc342e5be2d5ee380a063007ef796466771b31f5d"),
        nonGenesis("0854d1ff8a6b46858369dc1bc342e5be2d5ee380a063007ef796466771b31f5d"),
        nonGenesis("17413d47e1aaed88fe793c1e95d882edb5959606dca8a93aec835cd623c85888"),
        nonGenesis("13bdeab0627acc1d620d4a927b3b137af98243e88662642dbf79d42d8d886978"),
        Optional.of(new HashRefV1(DAY_SUMMARY_HASH)),
        nonGenesis("f4aaaf513501dde92c57166d9bf62785cced3244397b872b7d8de38ca1587f94"),
        nonGenesis("3ddfdf682ca554d7d69aa66f4c4b67885bc370c9965dffd7888617245fdd2e2d"));
  }

  private static OfflineMarketOpenContextV1 openContext(Fixture fixture) {
    return OfflineMarketOpenContextV1.create(
        SCHEMA,
        CANONICAL,
        RUN_ID,
        GENERATION_ID,
        DAY_ID,
        0L,
        fixture.instrumentSpec,
        fixture.identityProjection,
        fixture.participantOpen,
        fixture.base,
        fixture.impact,
        InstrumentAvailability.TRADABLE,
        fixture.policy,
        fixture.provenance);
  }

  private static OfflineMarketCommitHeaderV1 openHeader(
      Fixture fixture, OfflineMarketOpenContextV1 context) {
    return OfflineMarketCommitHeaderV1.create(
        SCHEMA,
        CANONICAL,
        nonGenesis(COMMIT_ID_ZERO),
        OfflineMarketCommandKindV1.OPEN_DAY,
        nonGenesis(REQUEST_KEY_ZERO),
        nonGenesis(PAYLOAD_ZERO),
        GENERATION_ID,
        DAY_ID,
        OptionalLong.empty(),
        -1L,
        Optional.<HashRefV1>empty(),
        0L,
        OfflineMarketPhaseV1.DAY_OPEN,
        context.openContextHash(),
        nonGenesis(fixture.base.marketBaseSnapshotHash()),
        Optional.<HashRefV1>empty(),
        nonGenesis(fixture.impact.impactStateHash()),
        nonGenesis(fixture.openingDayState.liquidityDayStateHash()),
        Optional.<HashRefV1>empty());
  }

  private static OfflineMarketCommandReceiptV1 openReceipt(
      Fixture fixture, OfflineMarketCommitHeaderV1 header) {
    return OfflineMarketCommandReceiptV1.create(
        SCHEMA,
        CANONICAL,
        nonGenesis(COMMIT_ID_ZERO),
        OfflineMarketCommandKindV1.OPEN_DAY,
        nonGenesis(REQUEST_KEY_ZERO),
        nonGenesis(PAYLOAD_ZERO),
        header.headerHash(),
        -1L,
        Optional.<HashRefV1>empty(),
        0L,
        fixture.base.dayId(),
        OfflineMarketPhaseV1.DAY_OPEN,
        OptionalLong.empty());
  }

  private static OfflineMarketIdempotencyEntryV1 openEntry(
      Fixture fixture, OfflineMarketCommandReceiptV1 receipt) {
    return OfflineMarketIdempotencyEntryV1.create(
        SCHEMA,
        CANONICAL,
        0L,
        nonGenesis(COMMIT_ID_ZERO),
        Optional.of(nonGenesis(BUSINESS_INPUT_KEY_ZERO)),
        Optional.of(nonGenesis(fixture.openInput.participantOpenInput().inputHash())),
        nonGenesis(REQUEST_KEY_ZERO),
        nonGenesis(PAYLOAD_ZERO),
        receipt.headerHash(),
        receipt,
        OfflineMarketCommandKindV1.OPEN_DAY,
        OptionalLong.empty());
  }

  private static OfflineMarketIdempotencyIndexV1 index(OfflineMarketIdempotencyEntryV1 entry) {
    return OfflineMarketIdempotencyIndexV1.create(
        SCHEMA,
        CANONICAL,
        OfflineMarketIdempotencyIndexV1.CAPACITY,
        OptionalLong.of(entry.entrySequence()),
        Arrays.asList(entry));
  }

  private static OfflineMarketRootV1 openRoot(
      Fixture fixture, OfflineMarketOpenContextV1 context, OfflineMarketIdempotencyIndexV1 index) {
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
        fixture.base,
        Optional.<LiquiditySnapshot>empty(),
        fixture.impact,
        fixture.openingDayState,
        Optional.<OfflineMarketDaySummaryV1>empty(),
        index);
  }

  private static OfflineMarketRootV1 rootWithSequenceAndPrevious(
      Fixture fixture,
      OfflineMarketOpenContextV1 context,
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
        GENERATION_ID,
        DAY_ID,
        0L,
        OptionalLong.empty(),
        context,
        fixture.base,
        Optional.<LiquiditySnapshot>empty(),
        fixture.impact,
        fixture.openingDayState,
        Optional.<OfflineMarketDaySummaryV1>empty(),
        index);
  }

  private static OfflineMarketIdempotencyEntryV1 entryWithSequence(
      Fixture fixture,
      OfflineMarketOpenContextV1 context,
      long sequence,
      OfflineMarketIdempotencyEntryV1 baseline) {
    OfflineMarketCommitHeaderV1 header = openHeader(fixture, context);
    OfflineMarketCommandReceiptV1 receipt =
        OfflineMarketCommandReceiptV1.create(
            SCHEMA,
            CANONICAL,
            nonGenesis(COMMIT_ID_ZERO),
            OfflineMarketCommandKindV1.OPEN_DAY,
            nonGenesis(REQUEST_KEY_ZERO),
            nonGenesis(PAYLOAD_ZERO),
            header.headerHash(),
            sequence - 1L,
            Optional.of(new HashRefV1(ROOT_ZERO_HASH)),
            sequence,
            fixture.base.dayId(),
            OfflineMarketPhaseV1.DAY_OPEN,
            OptionalLong.empty());
    return OfflineMarketIdempotencyEntryV1.create(
        SCHEMA,
        CANONICAL,
        sequence,
        receipt.commitId(),
        baseline.businessInputKeyHash(),
        baseline.businessInputHash(),
        receipt.requestKeyHash(),
        receipt.payloadHash(),
        receipt.headerHash(),
        receipt,
        OfflineMarketCommandKindV1.OPEN_DAY,
        OptionalLong.empty());
  }

  private static void assertMatch(
      OfflineMarketObjectHashVerificationResultV1 result, OfflineMarketObjectKindV1 expectedKind) {
    assertEquals(OfflineMarketVerificationStatusV1.MATCH, result.status());
    assertEquals(expectedKind, result.objectKind());
    assertEquals(result.storedHash().value(), result.recomputedHash().value());
  }

  private static void corruptStoredHash(Object value, String fieldName) throws Exception {
    Field field = value.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(value, new NonGenesisHashRefV1(repeat('f', 64)));
  }

  private static void assertAllInstanceFieldsPrivateFinal(Class<?>... types) {
    for (Class<?> type : types) {
      for (Field field : type.getDeclaredFields()) {
        if (Modifier.isStatic(field.getModifiers())) {
          continue;
        }
        assertTrue(Modifier.isPrivate(field.getModifiers()), type.getSimpleName() + "." + field);
        assertTrue(Modifier.isFinal(field.getModifiers()), type.getSimpleName() + "." + field);
      }
      for (Method method : type.getMethods()) {
        assertFalse(method.getName().startsWith("set"), method.getName());
      }
    }
  }

  private static long instanceFieldCount(Class<?> type) {
    long count = 0L;
    for (Field field : type.getDeclaredFields()) {
      if (!Modifier.isStatic(field.getModifiers())) {
        count++;
      }
    }
    return count;
  }

  static final class VerificationFixture {
    private final Fixture d1;
    private final OfflineMarketOpenContextV1 context;
    private final OfflineMarketCommitHeaderV1 header;
    private final OfflineMarketCommandReceiptV1 receipt;
    private final OfflineMarketIdempotencyEntryV1 entry;
    private final OfflineMarketIdempotencyIndexV1 index;
    private final OfflineMarketRootV1 root;
    private final OfflineMarketCandidateV1 candidate;
    private final OfflineMarketRootPublishRequestV1 request;

    private VerificationFixture() {
      d1 = Fixture.d1();
      context = openContext(d1);
      header = openHeader(d1, context);
      receipt = openReceipt(d1, header);
      entry = openEntry(d1, receipt);
      index = index(entry);
      root = openRoot(d1, context, index);
      candidate = OfflineMarketCandidateV1.create(SCHEMA, CANONICAL, header, root, receipt, entry);
      request =
          OfflineMarketRootPublishRequestV1.create(
              SCHEMA,
              CANONICAL,
              nonGenesis(COMMIT_ID_ZERO),
              -1L,
              Optional.<HashRefV1>empty(),
              candidate);
    }

    static VerificationFixture d1() {
      return new VerificationFixture();
    }

    OfflineMarketOpenContextV1 context() {
      return context;
    }

    OfflineMarketCommitHeaderV1 header() {
      return header;
    }

    OfflineMarketCommandReceiptV1 receipt() {
      return receipt;
    }

    OfflineMarketIdempotencyEntryV1 entry() {
      return entry;
    }

    OfflineMarketIdempotencyIndexV1 idempotencyIndex() {
      return index;
    }

    OfflineMarketRootV1 root() {
      return root;
    }

    OfflineMarketCandidateV1 candidate() {
      return candidate;
    }

    OfflineMarketRootPublishRequestV1 request() {
      return request;
    }

    OfflineMarketDayOpenCommandV1 openCommand() {
      return d1.openCommand;
    }

    OfflineMarketDayOpenInputV1 openDayInput() {
      return d1.openInput;
    }

    OfflineTickPolicyV1 policy() {
      return d1.policy;
    }

    org.sectorbourse.contracts.market.LiquiditySnapshot liquiditySnapshot() {
      return d1.snapshot;
    }

    org.sectorbourse.contracts.market.LiquidityDayState tickDayState() {
      return d1.dayState;
    }

    ParticipantLiquidityInput participantLiquidityInput() {
      return d1.participantLiquidity;
    }

    OfflineMarketTickInputV1 tickInput() {
      return d1.tickInput;
    }

    OfflineMarketTickCommandV1 tickCommand() {
      return d1.tickCommand;
    }

    OfflineMarketDayCloseInputV1 closeInput() {
      return d1.closeInput;
    }

    OfflineMarketDayCloseCommandV1 closeCommand() {
      return d1.closeCommand;
    }
  }

  private static final class Fixture {
    private final InstrumentSpec instrumentSpec;
    private final MarketBaseSnapshot base;
    private final ParticipantOpenInput participantOpen;
    private final ImpactState impact;
    private final ParticipantLiquidityInput participantLiquidity;
    private final LiquiditySnapshot snapshot;
    private final LiquidityDayState openingDayState;
    private final LiquidityDayState dayState;
    private final OfflineFixtureProvenanceV1 provenance;
    private final IssuerInstrumentIdentityProjectionV1 identityProjection;
    private final OfflineTickPolicyV1 policy;
    private final OfflineMarketDaySummaryV1 summary;
    private final OfflineMarketDayOpenInputV1 openInput;
    private final OfflineMarketTickInputV1 tickInput;
    private final OfflineMarketDayCloseInputV1 closeInput;
    private final OfflineMarketDayOpenCommandV1 openCommand;
    private final OfflineMarketTickCommandV1 tickCommand;
    private final OfflineMarketDayCloseCommandV1 closeCommand;

    private Fixture() {
      instrumentSpec =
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
              instrumentSpec.instrumentSpecHash(),
              DAY_ID,
              0L,
              GENERATION_ID,
              Price.ofRaw(250000L),
              VolatilityState.NORMAL,
              Arrays.asList("DIVIDEND", "GUIDANCE"),
              InstrumentAvailability.TRADABLE,
              MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
      participantOpen =
          ParticipantOpenInput.create(
              SCHEMA,
              "open.input.alpha.1001",
              INSTRUMENT_ID,
              instrumentSpec.instrumentSpecHash(),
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
      participantLiquidity =
          ParticipantLiquidityInput.create(
              SCHEMA,
              "liquidity.input.alpha.1001.0",
              participantOpen.inputId(),
              participantOpen.inputHash(),
              INSTRUMENT_ID,
              DAY_ID,
              0L,
              GENERATION_ID,
              -20261203L,
              CONFIG_HASH,
              1L,
              1L,
              PARTICIPANT_STATE_HASH,
              base.marketBaseSnapshotHash(),
              MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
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
      snapshot =
          LiquiditySnapshot.create(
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
              impact.permanentImpact(),
              RateBps.ofMinorUnits(60000L),
              impact.permanentImpactCapBps(),
              impact.inventoryPressureBps(),
              impact.inventoryPressureCapBps(),
              impact.stateVersion(),
              impact.impactStateHash(),
              1L,
              LIQUIDITY_POLICY_HASH,
              base.marketBaseSnapshotHash(),
              participantOpen.inputId(),
              participantOpen.inputHash(),
              participantLiquidity.inputId(),
              participantLiquidity.inputHash(),
              1L);
      openingDayState =
          LiquidityDayState.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              DAY_ID,
              GENERATION_ID,
              1L,
              LIQUIDITY_POLICY_HASH,
              participantOpen.inputId(),
              participantOpen.inputHash(),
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
      dayState =
          LiquidityDayState.create(
              SCHEMA,
              CANONICAL,
              INSTRUMENT_ID,
              DAY_ID,
              GENERATION_ID,
              1L,
              LIQUIDITY_POLICY_HASH,
              participantOpen.inputId(),
              participantOpen.inputHash(),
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
      summary =
          OfflineMarketDaySummaryV1.create(
              SCHEMA,
              CANONICAL,
              0L,
              GENERATION_ID,
              DAY_ID,
              0L,
              2L,
              nonGenesis(OPEN_CONTEXT_HASH),
              nonGenesis(participantOpen.inputHash()),
              nonGenesis(base.marketBaseSnapshotHash()),
              nonGenesis(base.marketBaseSnapshotHash()),
              nonGenesis(impact.impactStateHash()),
              nonGenesis(impact.impactStateHash()),
              nonGenesis(snapshot.snapshotHash()),
              nonGenesis(dayState.liquidityDayStateHash()),
              Optional.<HashRefV1>empty(),
              provenance.provenanceHash(),
              policy.policyHash());
      openInput =
          OfflineMarketDayOpenInputV1.create(
              SCHEMA,
              CANONICAL,
              RUN_ID,
              GENERATION_ID,
              DAY_ID,
              instrumentSpec,
              identityProjection,
              POLICY_ID,
              1L,
              participantOpen,
              base,
              impact,
              openingDayState,
              provenance);
      tickInput =
          OfflineMarketTickInputV1.create(
              SCHEMA,
              CANONICAL,
              GENERATION_ID,
              DAY_ID,
              0L,
              nonGenesis(OPEN_CONTEXT_HASH),
              identityProjection.projectionHash(),
              policy.policyHash(),
              provenance.provenanceHash(),
              base,
              participantLiquidity,
              snapshot,
              impact,
              dayState);
      closeInput =
          OfflineMarketDayCloseInputV1.create(
              SCHEMA,
              CANONICAL,
              GENERATION_ID,
              DAY_ID,
              0L,
              nonGenesis(OPEN_CONTEXT_HASH),
              identityProjection.projectionHash(),
              policy.policyHash(),
              provenance.provenanceHash(),
              nonGenesis(dayState.liquidityDayStateHash()),
              Optional.of(new HashRefV1(snapshot.snapshotHash())),
              summary);
      openCommand =
          OfflineMarketDayOpenCommandV1.create(
              SCHEMA,
              CANONICAL,
              "offline.command.open.d1",
              -1L,
              Optional.<HashRefV1>empty(),
              openInput);
      tickCommand =
          OfflineMarketTickCommandV1.create(
              SCHEMA,
              CANONICAL,
              "offline.command.tick.d1",
              0L,
              Optional.of(new HashRefV1(ROOT_ZERO_HASH)),
              tickInput);
      closeCommand =
          OfflineMarketDayCloseCommandV1.create(
              SCHEMA,
              CANONICAL,
              "offline.command.close.d1",
              1L,
              Optional.of(new HashRefV1(ROOT_ONE_HASH)),
              0L,
              closeInput);
    }

    private static Fixture d1() {
      return new Fixture();
    }
  }
}
