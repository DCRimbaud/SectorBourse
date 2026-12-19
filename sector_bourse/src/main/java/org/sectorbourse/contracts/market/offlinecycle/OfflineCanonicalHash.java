// Stage 2B 离线契约的包私有规范编码器，为各类离线对象推导非创世规范哈希。
// 每种对象使用独立的域分隔常量，按固定字段顺序写入 CanonicalWriter 后生成哈希引用。
// 覆盖固件来源、标识投影、tick 策略、开收盘输入、日汇总、命令、回执、幂等索引与根等对象。
// 嵌套子对象（如 InstrumentSpec、ImpactState）先递归计算子哈希再写入父编码。
// 哈希算法依赖 MessageDigest，编码顺序即 ABI，字段增删会改变所有下游哈希。

package org.sectorbourse.contracts.market.offlinecycle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentSpec;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;

/** 已实现的 Stage 2B 离线契约的包私有规范编码器。 */
final class OfflineCanonicalHash {
  private static final String FIXTURE_PROVENANCE_DOMAIN = "OFFLINE_FIXTURE_PROVENANCE_V1";
  private static final String IDENTITY_PROJECTION_DOMAIN =
      "ISSUER_INSTRUMENT_IDENTITY_PROJECTION_V1";
  private static final String TICK_POLICY_DOMAIN = "OFFLINE_TICK_POLICY_V1";
  private static final String DAY_OPEN_INPUT_DOMAIN = "OFFLINE_MARKET_DAY_OPEN_INPUT_V1";
  private static final String TICK_INPUT_DOMAIN = "OFFLINE_MARKET_TICK_INPUT_V1";
  private static final String DAY_CLOSE_INPUT_DOMAIN = "OFFLINE_MARKET_DAY_CLOSE_INPUT_V1";
  private static final String DAY_SUMMARY_DOMAIN = "OFFLINE_MARKET_DAY_SUMMARY_V1";
  private static final String DAY_OPEN_COMMAND_DOMAIN = "OFFLINE_MARKET_DAY_OPEN_COMMAND_V1";
  private static final String TICK_COMMAND_DOMAIN = "OFFLINE_MARKET_TICK_COMMAND_V1";
  private static final String DAY_CLOSE_COMMAND_DOMAIN = "OFFLINE_MARKET_DAY_CLOSE_COMMAND_V1";
  private static final String OPEN_CONTEXT_DOMAIN = "OFFLINE_MARKET_OPEN_CONTEXT_V1";
  private static final String COMMIT_HEADER_DOMAIN = "OFFLINE_MARKET_COMMIT_HEADER_V1";
  private static final String COMMAND_RECEIPT_DOMAIN = "OFFLINE_MARKET_COMMAND_RECEIPT_V1";
  private static final String IDEMPOTENCY_ENTRY_DOMAIN = "OFFLINE_MARKET_IDEMPOTENCY_ENTRY_V1";
  private static final String IDEMPOTENCY_INDEX_DOMAIN = "OFFLINE_MARKET_IDEMPOTENCY_INDEX_V1";
  private static final String ROOT_DOMAIN = "OFFLINE_MARKET_ROOT_V1";
  private static final String CANDIDATE_DOMAIN = "OFFLINE_MARKET_CANDIDATE_V1";
  private static final String ROOT_PUBLISH_REQUEST_DOMAIN =
      "OFFLINE_MARKET_ROOT_PUBLISH_REQUEST_V1";
  private static final String COMMIT_ID_DOMAIN = "OFFLINE_MARKET_COMMIT_ID_V1";
  private static final String REQUEST_KEY_DOMAIN = "OFFLINE_MARKET_REQUEST_KEY_V1";
  private static final String PAYLOAD_DOMAIN = "OFFLINE_MARKET_PAYLOAD_V1";
  private static final String BUSINESS_INPUT_KEY_DOMAIN = "OFFLINE_MARKET_BUSINESS_INPUT_KEY_V1";

  /** 阻止实例化。 */
  private OfflineCanonicalHash() {}

  static NonGenesisHashRefV1 fixtureProvenance(OfflineFixtureProvenanceV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(FIXTURE_PROVENANCE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("fixtureId", value.fixtureId());
    writer.signedLong("fixtureVersion", value.fixtureVersion());
    writer.text("generatorId", value.generatorId());
    writer.signedLong("generatorVersion", value.generatorVersion());
    writer.enumeration("sourceKind", value.sourceKind());
    writer.bool("productionEligible", value.productionEligible());
    writer.hashRef("fixtureContentHash", value.fixtureContentHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 issuerInstrumentIdentityProjection(
      IssuerInstrumentIdentityProjectionV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(IDENTITY_PROJECTION_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("issuerId", value.issuerId());
    writer.text("listingSeriesId", value.listingSeriesId());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("sourceLinkVersion", value.sourceLinkVersion());
    writer.hashRef("sourceLinkHash", value.sourceLinkHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 offlineTickPolicy(OfflineTickPolicyV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(TICK_POLICY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("policyId", value.policyId());
    writer.signedLong("policyVersion", value.policyVersion());
    writer.unsignedInt("ticksPerDay", value.ticksPerDay());
    writer.unsignedInt("tickDurationGameMinutes", value.tickDurationGameMinutes());
    writer.signedLong("tickAllocationPolicyVersion", value.tickAllocationPolicyVersion());
    writer.hashRef("tickAllocationPolicyHash", value.tickAllocationPolicyHash());
    writer.hashRef("tickAllocationCurveHash", value.tickAllocationCurveHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 dayOpenInput(OfflineMarketDayOpenInputV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(DAY_OPEN_INPUT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("runId", value.runId());
    writer.text("generationId", value.generationId());
    writer.signedLong("dayId", value.dayId());
    writer.childHashRef("instrumentSpec", instrumentSpecHash(value.instrumentSpec()));
    writer.hashRef("identityProjection", value.identityProjection().projectionHash());
    writer.text("requestedPolicyId", value.requestedPolicyId());
    writer.signedLong("requestedPolicyVersion", value.requestedPolicyVersion());
    writer.childHashRef(
        "participantOpenInput", participantOpenInputHash(value.participantOpenInput()));
    writer.childHashRef("openingBaseSnapshot", marketBaseSnapshotHash(value.openingBaseSnapshot()));
    writer.childHashRef("openingImpactState", impactStateHash(value.openingImpactState()));
    writer.childHashRef("liquidityDayState", liquidityDayStateHash(value.liquidityDayState()));
    writer.hashRef("fixtureProvenance", value.fixtureProvenance().provenanceHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 tickInput(OfflineMarketTickInputV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(TICK_INPUT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("generationId", value.generationId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("tick", value.tick());
    writer.hashRef("openContextHash", value.openContextHash());
    writer.hashRef("identityProjectionHash", value.identityProjectionHash());
    writer.hashRef("policyHash", value.policyHash());
    writer.hashRef("fixtureProvenanceHash", value.fixtureProvenanceHash());
    writer.childHashRef("marketBaseSnapshot", marketBaseSnapshotHash(value.marketBaseSnapshot()));
    writer.childHashRef(
        "participantLiquidityInput",
        participantLiquidityInputHash(value.participantLiquidityInput()));
    writer.childHashRef("liquiditySnapshot", liquiditySnapshotHash(value.liquiditySnapshot()));
    writer.childHashRef("impactState", impactStateHash(value.impactState()));
    writer.childHashRef("liquidityDayState", liquidityDayStateHash(value.liquidityDayState()));
    return writer.finish();
  }

  static NonGenesisHashRefV1 dayCloseInput(OfflineMarketDayCloseInputV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(DAY_CLOSE_INPUT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("generationId", value.generationId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("eventTick", value.eventTick());
    writer.hashRef("openContextHash", value.openContextHash());
    writer.hashRef("identityProjectionHash", value.identityProjectionHash());
    writer.hashRef("policyHash", value.policyHash());
    writer.hashRef("fixtureProvenanceHash", value.fixtureProvenanceHash());
    writer.hashRef("expectedDayStateHash", value.expectedDayStateHash());
    writer.optionalHashRef("expectedLastSnapshotHash", value.expectedLastSnapshotHash());
    writer.childHashRef("daySummary", value.daySummary().summaryHash().value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 daySummary(OfflineMarketDaySummaryV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(DAY_SUMMARY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.signedLong("summarySequence", value.summarySequence());
    writer.text("generationId", value.generationId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("dayOpenRootSequence", value.dayOpenRootSequence());
    writer.signedLong("dayCloseRootSequence", value.dayCloseRootSequence());
    writer.hashRef("openContextHash", value.openContextHash());
    writer.hashRef("participantOpenInputHash", value.participantOpenInputHash());
    writer.hashRef("openingBaseSnapshotHash", value.openingBaseSnapshotHash());
    writer.hashRef("closingBaseSnapshotHash", value.closingBaseSnapshotHash());
    writer.hashRef("openingImpactStateHash", value.openingImpactStateHash());
    writer.hashRef("closingImpactStateHash", value.closingImpactStateHash());
    writer.hashRef("finalLiquiditySnapshotHash", value.finalLiquiditySnapshotHash());
    writer.hashRef("closingLiquidityDayStateHash", value.closingLiquidityDayStateHash());
    writer.optionalHashRef("previousSummaryHash", value.previousSummaryHash());
    writer.hashRef("fixtureProvenanceHash", value.fixtureProvenanceHash());
    writer.hashRef("tickPolicyHash", value.tickPolicyHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 openContext(OfflineMarketOpenContextV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(OPEN_CONTEXT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("runId", value.runId());
    writer.text("openingGenerationId", value.openingGenerationId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("dayOpenRootSequence", value.dayOpenRootSequence());
    writer.childHashRef("instrumentSpec", instrumentSpecHash(value.instrumentSpec()));
    writer.hashRef("identityProjection", value.identityProjection().projectionHash());
    writer.childHashRef(
        "participantOpenInput", participantOpenInputHash(value.participantOpenInput()));
    writer.childHashRef("openingBaseSnapshot", marketBaseSnapshotHash(value.openingBaseSnapshot()));
    writer.childHashRef("openingImpactState", impactStateHash(value.openingImpactState()));
    writer.enumeration("openingInstrumentAvailability", value.openingInstrumentAvailability());
    writer.childHashRef("tickPolicy", value.tickPolicy().policyHash().value());
    writer.hashRef("fixtureProvenance", value.fixtureProvenance().provenanceHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 commitHeader(OfflineMarketCommitHeaderV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(COMMIT_HEADER_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.hashRef("commitId", value.commitId());
    writer.enumeration("commandKind", value.commandKind());
    writer.hashRef("requestKeyHash", value.requestKeyHash());
    writer.hashRef("payloadHash", value.payloadHash());
    writer.text("inputGenerationId", value.inputGenerationId());
    writer.signedLong("dayId", value.dayId());
    writer.optionalLong("eventTick", value.eventTick());
    writer.signedLong("previousRootSequence", value.previousRootSequence());
    writer.optionalHashRef("previousRootHash", value.previousRootHash());
    writer.signedLong("candidateRootSequence", value.candidateRootSequence());
    writer.enumeration("candidatePhase", value.candidatePhase());
    writer.hashRef("outputOpenContextHash", value.outputOpenContextHash());
    writer.hashRef("outputBaseSnapshotHash", value.outputBaseSnapshotHash());
    writer.optionalHashRef("outputLiquiditySnapshotHash", value.outputLiquiditySnapshotHash());
    writer.hashRef("outputImpactStateHash", value.outputImpactStateHash());
    writer.hashRef("outputLiquidityDayStateHash", value.outputLiquidityDayStateHash());
    writer.optionalHashRef("outputDaySummaryHash", value.outputDaySummaryHash());
    return writer.finish();
  }

  static NonGenesisHashRefV1 commandReceipt(OfflineMarketCommandReceiptV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(COMMAND_RECEIPT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.hashRef("commitId", value.commitId());
    writer.enumeration("commandKind", value.commandKind());
    writer.hashRef("requestKeyHash", value.requestKeyHash());
    writer.hashRef("payloadHash", value.payloadHash());
    writer.hashRef("headerHash", value.headerHash());
    writer.signedLong("previousRootSequence", value.previousRootSequence());
    writer.optionalHashRef("previousRootHash", value.previousRootHash());
    writer.signedLong("committedRootSequence", value.committedRootSequence());
    writer.signedLong("committedDayId", value.committedDayId());
    writer.enumeration("committedPhase", value.committedPhase());
    writer.optionalLong("eventTick", value.eventTick());
    return writer.finish();
  }

  static NonGenesisHashRefV1 idempotencyEntry(OfflineMarketIdempotencyEntryV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(IDEMPOTENCY_ENTRY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.signedLong("entrySequence", value.entrySequence());
    writer.hashRef("commitId", value.commitId());
    writer.optionalNonGenesisHashRef("businessInputKeyHash", value.businessInputKeyHash());
    writer.optionalNonGenesisHashRef("businessInputHash", value.businessInputHash());
    writer.hashRef("requestKeyHash", value.requestKeyHash());
    writer.hashRef("payloadHash", value.payloadHash());
    writer.hashRef("headerHash", value.headerHash());
    writer.childHashRef("receipt", value.receipt().receiptHash().value());
    writer.enumeration("commandKind", value.commandKind());
    writer.optionalLong("eventTick", value.eventTick());
    return writer.finish();
  }

  static NonGenesisHashRefV1 idempotencyIndex(OfflineMarketIdempotencyIndexV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(IDEMPOTENCY_INDEX_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.unsignedInt("capacity", value.capacity());
    writer.optionalLong("lastEntrySequence", value.lastEntrySequence());
    writer.idempotencyEntries("entries", value.entries());
    return writer.finish();
  }

  static NonGenesisHashRefV1 root(OfflineMarketRootV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(ROOT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.signedLong("rootSequence", value.rootSequence());
    writer.signedLong("previousRootSequence", value.previousRootSequence());
    writer.optionalHashRef("previousRootHash", value.previousRootHash());
    writer.enumeration("phase", value.phase());
    writer.text("generationId", value.generationId());
    writer.signedLong("currentDayId", value.currentDayId());
    writer.signedLong("nextTick", value.nextTick());
    writer.optionalLong("lastProcessedTick", value.lastProcessedTick());
    writer.childHashRef("currentOpenContext", value.currentOpenContext().openContextHash().value());
    writer.childHashRef(
        "currentBaseSnapshot", value.currentBaseSnapshot().marketBaseSnapshotHash());
    writer.optionalChildHashRef(
        "currentLiquiditySnapshot",
        value.currentLiquiditySnapshot().isPresent()
            ? value.currentLiquiditySnapshot().get().snapshotHash()
            : null);
    writer.childHashRef("currentImpactState", value.currentImpactState().impactStateHash());
    writer.childHashRef(
        "currentLiquidityDayState", value.currentLiquidityDayState().liquidityDayStateHash());
    writer.optionalChildHashRef(
        "lastClosedDaySummary",
        value.lastClosedDaySummary().isPresent()
            ? value.lastClosedDaySummary().get().summaryHash().value()
            : null);
    writer.childHashRef(
        "idempotencyIndex", value.idempotencyIndex().idempotencyIndexHash().value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 candidate(OfflineMarketCandidateV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(CANDIDATE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.childHashRef("header", value.header().headerHash().value());
    writer.childHashRef("root", value.root().rootHash().value());
    writer.childHashRef("receipt", value.receipt().receiptHash().value());
    writer.childHashRef("entry", value.entry().entryHash().value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 rootPublishRequest(OfflineMarketRootPublishRequestV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(ROOT_PUBLISH_REQUEST_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.hashRef("commitId", value.commitId());
    writer.signedLong("expectedRootSequence", value.expectedRootSequence());
    writer.optionalHashRef("expectedRootHash", value.expectedRootHash());
    writer.childHashRef("candidate", value.candidate().candidateHash().value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 commitId(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requirePreviousRootReference(
        expectedRootSequence, expectedRootHash, "expectedRootSequence");
    CanonicalWriter writer = new CanonicalWriter(COMMIT_ID_DOMAIN);
    writer.unsignedInt("schemaVersion", schemaVersion);
    writer.unsignedInt("canonicalEncodingVersion", canonicalEncodingVersion);
    writer.hashRef("requestKeyHash", Objects.requireNonNull(requestKeyHash, "requestKeyHash"));
    writer.hashRef("payloadHash", Objects.requireNonNull(payloadHash, "payloadHash"));
    writer.signedLong("expectedRootSequence", expectedRootSequence);
    writer.optionalHashRef("expectedRootHash", expectedRootHash);
    return writer.finish();
  }

  static NonGenesisHashRefV1 requestKeyHash(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketCommandKindV1 commandKind,
      String commandId,
      String generationId,
      long dayId,
      OptionalLong eventTick) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    CanonicalWriter writer = new CanonicalWriter(REQUEST_KEY_DOMAIN);
    writer.unsignedInt("schemaVersion", schemaVersion);
    writer.unsignedInt("canonicalEncodingVersion", canonicalEncodingVersion);
    writer.enumeration("commandKind", Objects.requireNonNull(commandKind, "commandKind"));
    writer.text("commandId", OfflineContractValidation.requireStableId(commandId, "commandId"));
    writer.text(
        "generationId",
        OfflineContractValidation.requireGenerationId(generationId, "generationId"));
    writer.signedLong("dayId", dayId);
    writer.optionalLong(
        "eventTick",
        OfflineContractValidation.requireOptionalLongNonNegative(eventTick, "eventTick"));
    return writer.finish();
  }

  static NonGenesisHashRefV1 payloadHash(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketCommandKindV1 commandKind,
      NonGenesisHashRefV1 inputHash) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    CanonicalWriter writer = new CanonicalWriter(PAYLOAD_DOMAIN);
    writer.unsignedInt("schemaVersion", schemaVersion);
    writer.unsignedInt("canonicalEncodingVersion", canonicalEncodingVersion);
    writer.enumeration("commandKind", Objects.requireNonNull(commandKind, "commandKind"));
    writer.childHashRef("input", Objects.requireNonNull(inputHash, "inputHash").value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 openBusinessInputKeyHash(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      String generationId,
      int participantSchemaVersion) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    if (participantSchemaVersion != schemaVersion) {
      throw new IllegalArgumentException("participantSchemaVersion must equal schemaVersion");
    }
    CanonicalWriter writer = new CanonicalWriter(BUSINESS_INPUT_KEY_DOMAIN);
    writer.unsignedInt("schemaVersion", schemaVersion);
    writer.unsignedInt("canonicalEncodingVersion", canonicalEncodingVersion);
    writer.text("participantInputKind", "PARTICIPANT_OPEN");
    writer.text("instrumentId", instrumentId);
    writer.signedLong("dayId", dayId);
    writer.optionalLong("tick", OptionalLong.empty());
    writer.text(
        "generationId",
        OfflineContractValidation.requireGenerationId(generationId, "generationId"));
    writer.unsignedInt("participantSchemaVersion", participantSchemaVersion);
    return writer.finish();
  }

  static NonGenesisHashRefV1 tickBusinessInputKeyHash(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      int participantSchemaVersion) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(tick, "tick");
    if (participantSchemaVersion != schemaVersion) {
      throw new IllegalArgumentException("participantSchemaVersion must equal schemaVersion");
    }
    CanonicalWriter writer = new CanonicalWriter(BUSINESS_INPUT_KEY_DOMAIN);
    writer.unsignedInt("schemaVersion", schemaVersion);
    writer.unsignedInt("canonicalEncodingVersion", canonicalEncodingVersion);
    writer.text("participantInputKind", "PARTICIPANT_TICK");
    writer.text("instrumentId", instrumentId);
    writer.signedLong("dayId", dayId);
    writer.optionalLong("tick", OptionalLong.of(tick));
    writer.text(
        "generationId",
        OfflineContractValidation.requireGenerationId(generationId, "generationId"));
    writer.unsignedInt("participantSchemaVersion", participantSchemaVersion);
    return writer.finish();
  }

  static NonGenesisHashRefV1 dayOpenCommand(OfflineMarketDayOpenCommandV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(DAY_OPEN_COMMAND_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("commandId", value.commandId());
    writer.signedLong("expectedRootSequence", value.expectedRootSequence());
    writer.optionalHashRef("expectedRootHash", value.expectedRootHash());
    writer.childHashRef("openDayInput", value.openDayInput().openInputHash().value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 tickCommand(OfflineMarketTickCommandV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(TICK_COMMAND_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("commandId", value.commandId());
    writer.signedLong("expectedRootSequence", value.expectedRootSequence());
    writer.optionalHashRef("expectedRootHash", value.expectedRootHash());
    writer.childHashRef("tickInput", value.tickInput().tickInputHash().value());
    return writer.finish();
  }

  static NonGenesisHashRefV1 dayCloseCommand(OfflineMarketDayCloseCommandV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(DAY_CLOSE_COMMAND_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("commandId", value.commandId());
    writer.signedLong("expectedRootSequence", value.expectedRootSequence());
    writer.optionalHashRef("expectedRootHash", value.expectedRootHash());
    writer.signedLong("eventTick", value.eventTick());
    writer.childHashRef("closeDayInput", value.closeDayInput().closeInputHash().value());
    return writer.finish();
  }

  private static MessageDigest newSha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static String lowerHex(byte[] value) {
    String alphabet = "0123456789abcdef";
    StringBuilder digits = new StringBuilder(value.length * 2);
    for (int index = 0; index < value.length; index++) {
      int unsigned = value[index] & 0xff;
      digits.append(alphabet.charAt(unsigned >>> 4));
      digits.append(alphabet.charAt(unsigned & 0x0f));
    }
    return digits.toString();
  }

  private static void writeText(CanonicalByteArrayOutputStream output, String value) {
    String checked = Objects.requireNonNull(value, "text");
    byte[] utf8 = checked.getBytes(StandardCharsets.UTF_8);
    writeUnsignedInt(output, utf8.length, "UTF-8 byte length");
    output.write(utf8, 0, utf8.length);
  }

  private static void writeUnsignedInt(
      CanonicalByteArrayOutputStream output, int value, String label) {
    if (value < 0) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    output.write((value >>> 24) & 0xff);
    output.write((value >>> 16) & 0xff);
    output.write((value >>> 8) & 0xff);
    output.write(value & 0xff);
  }

  private static void writeSignedLong(CanonicalByteArrayOutputStream output, long value) {
    output.write((int) (value >>> 56) & 0xff);
    output.write((int) (value >>> 48) & 0xff);
    output.write((int) (value >>> 40) & 0xff);
    output.write((int) (value >>> 32) & 0xff);
    output.write((int) (value >>> 24) & 0xff);
    output.write((int) (value >>> 16) & 0xff);
    output.write((int) (value >>> 8) & 0xff);
    output.write((int) value & 0xff);
  }

  private static void writeHashRef(
      CanonicalByteArrayOutputStream output, NonGenesisHashRefV1 value) {
    String checked = Objects.requireNonNull(value, "hashRef").value();
    for (int index = 0; index < checked.length(); index += 2) {
      output.write((hexNibble(checked.charAt(index)) << 4) | hexNibble(checked.charAt(index + 1)));
    }
  }

  private static int hexNibble(char value) {
    if (value >= '0' && value <= '9') {
      return value - '0';
    }
    return value - 'a' + 10;
  }

  private static String instrumentSpecHash(InstrumentSpec value) {
    return Objects.requireNonNull(value, "instrumentSpec").instrumentSpecHash();
  }

  private static String marketBaseSnapshotHash(MarketBaseSnapshot value) {
    return Objects.requireNonNull(value, "marketBaseSnapshot").marketBaseSnapshotHash();
  }

  private static String participantOpenInputHash(ParticipantOpenInput value) {
    return Objects.requireNonNull(value, "participantOpenInput").inputHash();
  }

  private static String participantLiquidityInputHash(ParticipantLiquidityInput value) {
    return Objects.requireNonNull(value, "participantLiquidityInput").inputHash();
  }

  private static String impactStateHash(ImpactState value) {
    return Objects.requireNonNull(value, "impactState").impactStateHash();
  }

  private static String liquiditySnapshotHash(LiquiditySnapshot value) {
    return Objects.requireNonNull(value, "liquiditySnapshot").snapshotHash();
  }

  private static String liquidityDayStateHash(LiquidityDayState value) {
    return Objects.requireNonNull(value, "liquidityDayState").liquidityDayStateHash();
  }

  private static final class CanonicalWriter {
    private final CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();

    private CanonicalWriter(String domain) {
      writeText(output, domain);
    }

    private void unsignedInt(String tag, int value) {
      writeText(output, tag);
      writeUnsignedInt(output, value, tag);
    }

    private void signedLong(String tag, long value) {
      writeText(output, tag);
      writeSignedLong(output, value);
    }

    private void text(String tag, String value) {
      writeText(output, tag);
      writeText(output, value);
    }

    private void enumeration(String tag, Enum<?> value) {
      text(tag, Objects.requireNonNull(value, tag).name());
    }

    private void bool(String tag, boolean value) {
      writeText(output, tag);
      output.write(value ? 1 : 0);
    }

    private void hashRef(String tag, NonGenesisHashRefV1 value) {
      writeText(output, tag);
      writeHashRef(output, value);
    }

    private void optionalHashRef(String tag, Optional<HashRefV1> value) {
      writeText(output, tag);
      Objects.requireNonNull(value, tag);
      if (!value.isPresent()) {
        output.write(0);
        return;
      }
      output.write(1);
      writeHashRef(output, new NonGenesisHashRefV1(value.get().value()));
    }

    private void optionalNonGenesisHashRef(String tag, Optional<NonGenesisHashRefV1> value) {
      writeText(output, tag);
      Objects.requireNonNull(value, tag);
      if (!value.isPresent()) {
        output.write(0);
        return;
      }
      output.write(1);
      writeHashRef(output, value.get());
    }

    private void optionalLong(String tag, OptionalLong value) {
      writeText(output, tag);
      Objects.requireNonNull(value, tag);
      if (!value.isPresent()) {
        output.write(0);
        return;
      }
      output.write(1);
      writeSignedLong(output, value.getAsLong());
    }

    private void childHashRef(String tag, String value) {
      writeText(output, tag);
      writeHashRef(output, new NonGenesisHashRefV1(value));
    }

    private void optionalChildHashRef(String tag, String valueOrNull) {
      writeText(output, tag);
      if (valueOrNull == null) {
        output.write(0);
        return;
      }
      output.write(1);
      writeHashRef(output, new NonGenesisHashRefV1(valueOrNull));
    }

    private void idempotencyEntries(
        String tag, java.util.List<OfflineMarketIdempotencyEntryV1> entries) {
      writeText(output, tag);
      writeUnsignedInt(output, entries.size(), "idempotency entry count");
      for (OfflineMarketIdempotencyEntryV1 entry : entries) {
        writeHashRef(output, entry.entryHash());
      }
    }

    private NonGenesisHashRefV1 finish() {
      MessageDigest digest = newSha256();
      return new NonGenesisHashRefV1(lowerHex(digest.digest(output.toByteArray())));
    }
  }
}
