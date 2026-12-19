/*
 * 测试职责：验证 save-attempt recovery envelope 的 schema、状态转移和完整性。
 * 关键不变量：候选代、写模式、裁决和嵌套哈希必须一致，非法 envelope 不得参与恢复。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.PartDescriptor;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.save.SaveAdjudicationDecisionV1;
import org.sectorbourse.contracts.save.SaveAttemptBasisV1;
import org.sectorbourse.contracts.save.SaveAttemptPhaseV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.RecordState;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.StorageProgress;
import org.sectorbourse.contracts.save.SaveAttemptV1;
import org.sectorbourse.contracts.save.SaveCallbackEvidenceV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceV1;

/** recovery envelope 的 canonical schema、状态转移、决策矩阵与完整性测试。 */
class SaveAttemptRecoveryRecordCodecTest {
  private static final String SESSION = "session-a";
  private static final String LINEAGE = StateStoreTestFixtures.LINEAGE;
  private static final String OPENING = "opening-basis-stage1b";
  private static final String ATTEMPT_ID = "sxb-save-session-a-00000000000000000001";
  private static final String NEXT_ATTEMPT_ID = "sxb-save-session-a-00000000000000000002";
  private static final GenerationId GENERATION = GenerationId.of(7L);
  private static final String MANIFEST = "sha256:" + repeat('f', 64);
  private static final String NEXT_MANIFEST = "sha256:" + repeat('e', 64);

  @Test
  void roundTripsEnvelopeAndCompleteAttemptSnapshot() {
    SaveAttemptRecoveryRecordV1 record = record(frozen());
    String encoded = SaveAttemptRecoveryRecordCodec.encode(record);
    SaveAttemptRecoveryRecordV1 decoded = SaveAttemptRecoveryRecordCodec.decode(encoded);

    assertEquals(record, decoded);
    assertEquals(frozen(), decoded.toAttempt());
    assertEquals(1, decoded.schemaVersion());
    assertEquals(1, decoded.recordVersion());
    assertEquals(RecordState.ACTIVE, decoded.recordState());
    assertEquals(StorageProgress.PREPARED, decoded.storageProgress());
    assertEquals(GENERATION, decoded.candidateGenerationId());
    assertEquals(MANIFEST, decoded.candidateManifestSha256());
    assertEquals(SaveWriteModeV1.ORDINARY, decoded.writeMode());
    assertEquals(root('b'), decoded.candidateRootCommitId());
    assertFalse(decoded.diskEvidence().isPresent());
    assertFalse(decoded.decision().isPresent());
    assertFalse(decoded.writesAllowed());
    assertCanonicalHash(decoded.attemptHash());
    assertCanonicalHash(decoded.recordHash());
    assertTrue(encoded.startsWith("{\"schema_version\":1,\"record_version\":1,"));
    assertTrue(encoded.contains("\"disk_evidence\":null"));
    assertTrue(encoded.contains("\"decision\":null"));
  }

  @Test
  void roundTripsEveryUnsettledAttemptPhase() {
    List<SaveAttemptV1> attempts =
        Arrays.asList(frozen(), callbackSucceeded(), callbackFailed(), callbackUnknown());

    for (SaveAttemptV1 attempt : attempts) {
      SaveAttemptRecoveryRecordV1 decoded = decode(record(attempt));

      assertEquals(attempt, decoded.toAttempt());
      assertEquals(attempt.attemptHash(), decoded.attemptHash());
      assertEquals(RecordState.ACTIVE, decoded.recordState());
      assertFalse(decoded.writesAllowed());
    }
  }

  @Test
  void newSaveAllowsNullOldRootButSaveAsRequiresPriorRoot() {
    SaveAttemptV1 newSave = newSaveFrozen();
    SaveAttemptRecoveryRecordV1 record = record(newSave);
    SaveAttemptRecoveryRecordV1 decoded = decode(record);

    assertFalse(newSave.oldRootCommitId().isPresent());
    assertFalse(decoded.oldRootCommitId().isPresent());
    assertEquals(newSave, decoded.toAttempt());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SaveAttemptRecoveryRecordV1.from(
                newSave, GENERATION, MANIFEST, SaveWriteModeV1.SAVE_AS));
  }

  @Test
  void roundTripsAllRecordStatesAndIncrementsVersion() {
    SaveAttemptRecoveryRecordV1 active = record(frozen());
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));
    SaveAttemptRecoveryRecordV1 settling = evidence.withDecision(SaveAdjudicationDecisionV1.ADOPT);
    SaveAttemptRecoveryRecordV1 tombstone = settling.markTombstone();

    assertEquals(RecordState.ACTIVE, active.recordState());
    assertEquals(RecordState.EVIDENCE_PERSISTED, evidence.recordState());
    assertEquals(RecordState.SETTLING, settling.recordState());
    assertEquals(RecordState.TOMBSTONE, tombstone.recordState());
    assertEquals(1, active.recordVersion());
    assertEquals(2, evidence.recordVersion());
    assertEquals(3, settling.recordVersion());
    assertEquals(4, tombstone.recordVersion());
    for (SaveAttemptRecoveryRecordV1 record :
        Arrays.asList(active, evidence, settling, tombstone)) {
      assertEquals(record, decode(record));
    }
  }

  @Test
  void roundTripsAllSixStorageProgressValues() {
    SaveAttemptRecoveryRecordV1 prepared = record(frozen());
    SaveAttemptRecoveryRecordV1 parts = prepared.withStorageProgress(StorageProgress.PARTS_STAGED);
    SaveAttemptRecoveryRecordV1 intent =
        parts.withStorageProgress(StorageProgress.ROOT_WRITE_INTENT);
    SaveAttemptRecoveryRecordV1 returned =
        intent.withStorageProgress(StorageProgress.ROOT_WRITE_RETURNED);
    SaveAttemptRecoveryRecordV1 returnedUnknown =
        returned.withStorageProgress(StorageProgress.ROOT_UNKNOWN);
    SaveAttemptRecoveryRecordV1 verified =
        returned.withStorageProgress(StorageProgress.ROOT_VERIFIED);
    SaveAttemptRecoveryRecordV1 unknown = intent.withStorageProgress(StorageProgress.ROOT_UNKNOWN);

    assertEquals(StorageProgress.PREPARED, prepared.storageProgress());
    assertEquals(StorageProgress.PARTS_STAGED, parts.storageProgress());
    assertEquals(StorageProgress.ROOT_WRITE_INTENT, intent.storageProgress());
    assertEquals(StorageProgress.ROOT_WRITE_RETURNED, returned.storageProgress());
    assertEquals(StorageProgress.ROOT_UNKNOWN, returnedUnknown.storageProgress());
    assertEquals(StorageProgress.ROOT_VERIFIED, verified.storageProgress());
    assertEquals(StorageProgress.ROOT_UNKNOWN, unknown.storageProgress());
    assertEquals(1, prepared.recordVersion());
    assertEquals(2, parts.recordVersion());
    assertEquals(3, intent.recordVersion());
    assertEquals(4, returned.recordVersion());
    assertEquals(5, returnedUnknown.recordVersion());
    assertEquals(5, verified.recordVersion());
    assertEquals(4, unknown.recordVersion());
    assertEquals(
        StorageProgress.ROOT_VERIFIED,
        unknown.withStorageProgress(StorageProgress.ROOT_VERIFIED).storageProgress());
    for (SaveAttemptRecoveryRecordV1 record :
        Arrays.asList(prepared, parts, intent, returned, verified, unknown)) {
      assertEquals(record, decode(record));
    }
  }

  @Test
  void transitionsIncrementVersionAndChangeRecordHashOnly() {
    SaveAttemptRecoveryRecordV1 active = record(frozen());
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));
    SaveAttemptRecoveryRecordV1 settling = evidence.withDecision(SaveAdjudicationDecisionV1.ADOPT);

    assertEquals(active.attemptHash(), evidence.attemptHash());
    assertEquals(active.attemptHash(), settling.attemptHash());
    assertNotEquals(active.recordHash(), evidence.recordHash());
    assertNotEquals(evidence.recordHash(), settling.recordHash());
    assertEquals(2, evidence.recordVersion());
    assertEquals(3, settling.recordVersion());
  }

  @Test
  void writesAreReleasedOnlyBySafeTombstone() {
    SaveAttemptRecoveryRecordV1 adoptSettling =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
            SaveAdjudicationDecisionV1.ADOPT);
    SaveAttemptRecoveryRecordV1 recoverySettling =
        decisionRecord(
            frozen(),
            SaveDiskEvidenceV1.mixed(ATTEMPT_ID, root('b'), "opening-copy", "MIXED_GENERATION"),
            SaveAdjudicationDecisionV1.RECOVERY_REQUIRED);

    assertFalse(adoptSettling.writesAllowed());
    assertFalse(recoverySettling.writesAllowed());
    assertEquals(SaveAdjudicationDecisionV1.ADOPT, adoptSettling.decision().get());
    assertEquals(SaveAdjudicationDecisionV1.RECOVERY_REQUIRED, recoverySettling.decision().get());

    SaveAttemptRecoveryRecordV1 adoptTombstone = adoptSettling.markTombstone();
    SaveAttemptRecoveryRecordV1 replayTombstone =
        decisionRecord(
                callbackSucceeded(),
                SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
                SaveAdjudicationDecisionV1.REPLAY)
            .markTombstone();
    SaveAttemptRecoveryRecordV1 discardTombstone =
        decisionRecord(
                callbackFailed(),
                SaveDiskEvidenceV1.orphanCandidate(ATTEMPT_ID, root('a'), OPENING),
                SaveAdjudicationDecisionV1.DISCARD)
            .markTombstone();

    assertTrue(adoptTombstone.writesAllowed());
    assertTrue(replayTombstone.writesAllowed());
    assertTrue(discardTombstone.writesAllowed());
  }

  @Test
  void recoveryRequiredCanNeverBecomeTombstone() {
    SaveAttemptRecoveryRecordV1 recovery =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.mixed(ATTEMPT_ID, root('b'), "opening-copy", "MIXED_GENERATION"),
            SaveAdjudicationDecisionV1.RECOVERY_REQUIRED);

    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = recovery.markTombstone();
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              envelope(
                  callbackSucceeded(),
                  RecordState.TOMBSTONE,
                  StorageProgress.PREPARED,
                  recovery.diskEvidence().get(),
                  SaveAdjudicationDecisionV1.RECOVERY_REQUIRED,
                  3);
        });
    assertRejected(replaceField(encode(recovery), "record_state", RecordState.TOMBSTONE.name()));
  }

  @Test
  void decisionMatrixEnforcesEvidenceAndCallbackRules() {
    SaveAttemptRecoveryRecordV1 adopt =
        decisionRecord(
            callbackFailed(),
            SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
            SaveAdjudicationDecisionV1.ADOPT);
    SaveAttemptRecoveryRecordV1 replay =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
            SaveAdjudicationDecisionV1.REPLAY);
    SaveAttemptRecoveryRecordV1 replayOrphan =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.orphanCandidate(ATTEMPT_ID, root('a'), OPENING),
            SaveAdjudicationDecisionV1.REPLAY);
    SaveAttemptRecoveryRecordV1 discardOldRoot =
        decisionRecord(
            callbackFailed(),
            SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
            SaveAdjudicationDecisionV1.DISCARD);
    SaveAttemptRecoveryRecordV1 discardOrphan =
        decisionRecord(
            callbackUnknown(),
            SaveDiskEvidenceV1.orphanCandidate(ATTEMPT_ID, root('a'), OPENING),
            SaveAdjudicationDecisionV1.DISCARD);
    SaveAttemptRecoveryRecordV1 recovery =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.truncated(ATTEMPT_ID, "TRUNCATED_ROOT"),
            SaveAdjudicationDecisionV1.RECOVERY_REQUIRED);

    assertEquals(SaveAdjudicationDecisionV1.ADOPT, adopt.decision().get());
    assertEquals(SaveAdjudicationDecisionV1.REPLAY, replay.decision().get());
    assertEquals(SaveAdjudicationDecisionV1.REPLAY, replayOrphan.decision().get());
    assertEquals(SaveAdjudicationDecisionV1.DISCARD, discardOldRoot.decision().get());
    assertEquals(SaveAdjudicationDecisionV1.DISCARD, discardOrphan.decision().get());
    assertEquals(SaveAdjudicationDecisionV1.RECOVERY_REQUIRED, recovery.decision().get());

    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              decisionRecord(
                  callbackFailed(),
                  SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
                  SaveAdjudicationDecisionV1.REPLAY);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              decisionRecord(
                  callbackSucceeded(),
                  SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
                  SaveAdjudicationDecisionV1.DISCARD);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              decisionRecord(
                  callbackFailed(),
                  SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
                  SaveAdjudicationDecisionV1.DISCARD);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              decisionRecord(
                  callbackFailed(),
                  SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
                  SaveAdjudicationDecisionV1.ADOPT);
        });
  }

  @Test
  void outerEvidenceAndDecisionDoNotChangeFrozenSnapshot() {
    SaveAttemptV1 frozen = frozen();
    SaveAttemptRecoveryRecordV1 record = record(frozen);
    SaveDiskEvidenceV1 mixed =
        SaveDiskEvidenceV1.mixed(ATTEMPT_ID, root('b'), "opening-copy", "MIXED_GENERATION");

    SaveAttemptRecoveryRecordV1 evidence = record.withEvidence(mixed);
    SaveAttemptRecoveryRecordV1 settling =
        evidence.withDecision(SaveAdjudicationDecisionV1.RECOVERY_REQUIRED);

    assertEquals(frozen, settling.attemptSnapshot());
    assertEquals(frozen, settling.toAttempt());
    assertEquals(SaveAttemptPhaseV1.FROZEN, settling.toAttempt().phase());
    assertFalse(settling.toAttempt().diskEvidence().isPresent());
    assertFalse(settling.toAttempt().decision().isPresent());
    assertEquals(record.attemptHash(), settling.attemptHash());
    assertEquals(mixed, settling.diskEvidence().get());
    assertEquals(SaveAdjudicationDecisionV1.RECOVERY_REQUIRED, settling.decision().get());
    assertEquals(settling, decode(settling));
  }

  @Test
  void settledAttemptSnapshotsUseMatchingOuterEvidence() {
    for (SaveAttemptV1 attempt :
        Arrays.asList(adopted(), replayed(), discarded(), recoveryRequired())) {
      SaveAttemptRecoveryRecordV1 record = record(attempt);
      SaveAttemptRecoveryRecordV1 decoded = decode(record);

      assertEquals(RecordState.SETTLING, decoded.recordState());
      assertEquals(attempt, decoded.toAttempt());
      assertEquals(attempt.diskEvidence(), decoded.diskEvidence());
      assertEquals(attempt.decision(), decoded.decision());
      assertFalse(decoded.writesAllowed());
    }
  }

  @Test
  void tombstoneIsTerminalAndPreservesAuditData() {
    SaveAttemptRecoveryRecordV1 settling =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
            SaveAdjudicationDecisionV1.ADOPT);
    SaveAttemptRecoveryRecordV1 tombstone = settling.markTombstone();

    assertEquals(RecordState.TOMBSTONE, tombstone.recordState());
    assertEquals(settling.diskEvidence(), tombstone.diskEvidence());
    assertEquals(settling.decision(), tombstone.decision());
    assertEquals(settling.attemptSnapshot(), tombstone.attemptSnapshot());
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.withStorageProgress(StorageProgress.PARTS_STAGED);
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.withEvidence(
                  SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.withDecision(SaveAdjudicationDecisionV1.ADOPT);
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = tombstone.markTombstone();
        });
    assertEquals(tombstone, decode(tombstone));
  }

  @Test
  void attemptSnapshotReplacementKeepsIdentityAndAdvancesVersion() {
    SaveAttemptRecoveryRecordV1 active = record(frozen());
    SaveAttemptV1 nextSnapshot = callbackSucceeded();
    SaveAttemptRecoveryRecordV1 updated = active.withAttemptSnapshot(nextSnapshot);
    SaveAttemptRecoveryRecordV1 escalated = updated.withAttemptSnapshot(callbackFailed());

    assertEquals(2, updated.recordVersion());
    assertEquals(RecordState.ACTIVE, updated.recordState());
    assertEquals(StorageProgress.PREPARED, updated.storageProgress());
    assertEquals(nextSnapshot, updated.toAttempt());
    assertNotEquals(active.recordHash(), updated.recordHash());
    assertEquals(SaveAttemptPhaseV1.CALLBACK_FAILED, escalated.phase());
    assertEquals(3, escalated.recordVersion());

    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = updated.withAttemptSnapshot(frozen());
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              record(callbackFailed()).withAttemptSnapshot(callbackSucceeded());
        });

    SaveAttemptV1 changedBasis =
        attempt(
            1L,
            new SaveAttemptBasisV1(LINEAGE, OPENING, root('a'), root('c')),
            SaveAttemptPhaseV1.CALLBACK_SUCCEEDED,
            SaveCallbackEvidenceV1.succeeded(),
            null,
            null,
            null);
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = active.withAttemptSnapshot(changedBasis);
        });

    SaveAttemptRecoveryRecordV1 tombstone =
        decisionRecord(
                callbackSucceeded(),
                SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
                SaveAdjudicationDecisionV1.ADOPT)
            .markTombstone();
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = tombstone.withAttemptSnapshot(nextSnapshot);
        });
  }

  @Test
  void tombstoneCanBeginOnlyALaterCampaignAttempt() {
    SaveAttemptRecoveryRecordV1 tombstone =
        decisionRecord(
                callbackSucceeded(),
                SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
                SaveAdjudicationDecisionV1.ADOPT)
            .markTombstone();
    SaveAttemptV1 next = frozenAtOrdinalAndRoot(2L, root('c'));
    SaveAttemptRecoveryRecordV1 nextRecord =
        tombstone.beginNextAttempt(
            next, GenerationId.of(8L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY);

    assertEquals(5, nextRecord.recordVersion());
    assertEquals(RecordState.ACTIVE, nextRecord.recordState());
    assertEquals(StorageProgress.PREPARED, nextRecord.storageProgress());
    assertEquals(2L, nextRecord.ordinal());
    assertEquals(NEXT_ATTEMPT_ID, nextRecord.attemptId());
    assertEquals(GenerationId.of(8L), nextRecord.candidateGenerationId());
    assertEquals(NEXT_MANIFEST, nextRecord.candidateManifestSha256());
    assertFalse(nextRecord.diskEvidence().isPresent());
    assertFalse(nextRecord.decision().isPresent());
    assertFalse(nextRecord.writesAllowed());

    SaveAttemptV1 lowerOrdinal = frozenAtOrdinalAndRoot(1L, root('c'));
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.beginNextAttempt(
                  lowerOrdinal, GenerationId.of(8L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY);
        });
    SaveAttemptV1 staleRoot = frozenAtOrdinalAndRoots(2L, root('a'), root('c'));
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.beginNextAttempt(
                  staleRoot, GenerationId.of(8L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.beginNextAttempt(
                  next, GenerationId.of(7L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY);
        });
    SaveAttemptV1 prematureCallback =
        attempt(
            2L,
            new SaveAttemptBasisV1(LINEAGE, OPENING, root('b'), root('c')),
            SaveAttemptPhaseV1.CALLBACK_SUCCEEDED,
            SaveCallbackEvidenceV1.succeeded(),
            null,
            null,
            null);
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              tombstone.beginNextAttempt(
                  prematureCallback, GenerationId.of(8L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY);
        });

    SaveAttemptRecoveryRecordV1 replayTombstone = record(replayed()).markTombstone();
    SaveAttemptV1 replayNext = frozenAtOrdinalAndRoots(2L, root('a'), root('d'));
    assertDoesNotThrow(
        () ->
            replayTombstone.beginNextAttempt(
                replayNext, GenerationId.of(8L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY));

    SaveAttemptRecoveryRecordV1 settling =
        decisionRecord(
            callbackSucceeded(),
            SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
            SaveAdjudicationDecisionV1.ADOPT);
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              settling.beginNextAttempt(
                  next, GenerationId.of(8L), NEXT_MANIFEST, SaveWriteModeV1.ORDINARY);
        });
  }

  @Test
  void candidateIdentityAndManifestBindRecordHashNotAttemptHash() {
    SaveAttemptV1 attempt = frozen();
    SaveAttemptRecoveryRecordV1 first = record(attempt, GENERATION, MANIFEST);
    SaveAttemptRecoveryRecordV1 otherGeneration = record(attempt, GenerationId.of(8L), MANIFEST);
    SaveAttemptRecoveryRecordV1 otherManifest = record(attempt, GENERATION, NEXT_MANIFEST);

    assertEquals(first.attemptHash(), otherGeneration.attemptHash());
    assertEquals(first.attemptHash(), otherManifest.attemptHash());
    assertNotEquals(first.recordHash(), otherGeneration.recordHash());
    assertNotEquals(first.recordHash(), otherManifest.recordHash());
  }

  @Test
  void candidateGenerationMustBePositiveAndManifestMustBeNonZero() {
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = record(frozen(), GenerationId.of(0L), MANIFEST);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              record(frozen(), GENERATION, "sha256:" + repeat('0', 64));
        });
    String encoded = encode(record(frozen()));
    assertRejected(replaceField(encoded, "candidate_generation_id", "0000000000"));
    assertRejected(replaceField(encoded, "candidate_manifest_sha256", "sha256:" + repeat('0', 64)));
  }

  @Test
  void candidateSemanticGateChecksManifestAndRootIdentity() {
    CandidateFixture fixture = candidateFixture(GENERATION, ATTEMPT_ID, "candidate");
    SaveAttemptV1 candidateAttempt = frozenAtRoot(fixture.root.rootCommitId());
    SaveAttemptRecoveryRecordV1 valid =
        record(
            candidateAttempt, fixture.manifest.generationId(), fixture.manifest.manifestSha256());

    assertDoesNotThrow(() -> valid.validateAgainstCandidate(fixture.manifest, fixture.root));

    SaveAttemptRecoveryRecordV1 wrongGeneration =
        record(candidateAttempt, GenerationId.of(8L), fixture.manifest.manifestSha256());
    assertThrows(
        IllegalArgumentException.class,
        () -> wrongGeneration.validateAgainstCandidate(fixture.manifest, fixture.root));

    SaveAttemptRecoveryRecordV1 wrongManifest =
        record(candidateAttempt, fixture.manifest.generationId(), NEXT_MANIFEST);
    assertThrows(
        IllegalArgumentException.class,
        () -> wrongManifest.validateAgainstCandidate(fixture.manifest, fixture.root));

    CandidateFixture otherAttempt = candidateFixture(GENERATION, NEXT_ATTEMPT_ID, "other-attempt");
    SaveAttemptRecoveryRecordV1 wrongAttempt =
        record(
            frozenAtRoot(otherAttempt.root.rootCommitId()),
            otherAttempt.manifest.generationId(),
            otherAttempt.manifest.manifestSha256());
    assertThrows(
        IllegalArgumentException.class,
        () -> wrongAttempt.validateAgainstCandidate(otherAttempt.manifest, otherAttempt.root));

    assertThrows(
        IllegalArgumentException.class,
        () -> valid.validateAgainstCandidate(fixture.manifest, otherAttempt.root));

    SaveAttemptV1 wrongLineageAttempt =
        attempt(
            1L,
            new SaveAttemptBasisV1(
                "lineage-other", OPENING, root('a'), fixture.root.rootCommitId()),
            SaveAttemptPhaseV1.FROZEN,
            SaveCallbackEvidenceV1.notReported(),
            null,
            null,
            null);
    SaveAttemptRecoveryRecordV1 wrongLineage =
        record(
            wrongLineageAttempt,
            fixture.manifest.generationId(),
            fixture.manifest.manifestSha256());
    assertThrows(
        IllegalArgumentException.class,
        () -> wrongLineage.validateAgainstCandidate(fixture.manifest, fixture.root));

    SaveAttemptV1 wrongOpeningAttempt =
        attempt(
            1L,
            new SaveAttemptBasisV1(
                LINEAGE, "opening-other", root('a'), fixture.root.rootCommitId()),
            SaveAttemptPhaseV1.FROZEN,
            SaveCallbackEvidenceV1.notReported(),
            null,
            null,
            null);
    SaveAttemptRecoveryRecordV1 wrongOpening =
        record(
            wrongOpeningAttempt,
            fixture.manifest.generationId(),
            fixture.manifest.manifestSha256());
    assertThrows(
        IllegalArgumentException.class,
        () -> wrongOpening.validateAgainstCandidate(fixture.manifest, fixture.root));

    CandidateFixture otherManifestFixture =
        candidateFixture(GENERATION, ATTEMPT_ID, "other-manifest");
    RootEnvelope wrongActiveManifest =
        otherManifestFixture.root.withRootCommitId(fixture.root.rootCommitId());
    assertThrows(
        IllegalArgumentException.class,
        () -> valid.validateAgainstCandidate(fixture.manifest, wrongActiveManifest));
  }

  @Test
  void rejectsInvalidTransitions() {
    SaveAttemptRecoveryRecordV1 active = record(frozen());
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));

    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              active.withDecision(SaveAdjudicationDecisionV1.ADOPT);
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = active.markTombstone();
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              active.withStorageProgress(StorageProgress.ROOT_WRITE_RETURNED);
        });
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              evidence.withEvidence(
                  SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));
        });
  }

  @Test
  void rejectsStatePayloadCombinations() {
    SaveDiskEvidenceV1 candidate =
        SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING);

    assertThrows(
        IllegalArgumentException.class,
        () -> envelope(frozen(), RecordState.ACTIVE, StorageProgress.PREPARED, candidate, null, 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            envelope(
                frozen(), RecordState.EVIDENCE_PERSISTED, StorageProgress.PREPARED, null, null, 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            envelope(
                frozen(),
                RecordState.EVIDENCE_PERSISTED,
                StorageProgress.PREPARED,
                candidate,
                SaveAdjudicationDecisionV1.ADOPT,
                1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            envelope(frozen(), RecordState.SETTLING, StorageProgress.PREPARED, candidate, null, 1));
  }

  @Test
  void rejectsDecisionEvidenceMismatches() {
    SaveAttemptRecoveryRecordV1 oldEvidence =
        record(frozen())
            .withEvidence(SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING));
    SaveAttemptRecoveryRecordV1 candidateEvidence =
        record(frozen())
            .withEvidence(SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));
    SaveAttemptRecoveryRecordV1 wrongOpening =
        record(frozen())
            .withEvidence(
                SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), "opening-copy"));

    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              oldEvidence.withDecision(SaveAdjudicationDecisionV1.ADOPT);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              candidateEvidence.withDecision(SaveAdjudicationDecisionV1.REPLAY);
        });
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              wrongOpening.withDecision(SaveAdjudicationDecisionV1.ADOPT);
        });
  }

  @Test
  void rejectsEvidenceFromAnotherAttemptAndInvalidWriteCombinations() {
    SaveDiskEvidenceV1 otherAttempt =
        SaveDiskEvidenceV1.candidateComplete(
            "sxb-save-session-a-00000000000000000002", root('b'), OPENING);

    assertThrows(
        IllegalArgumentException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored = record(frozen()).withEvidence(otherAttempt);
        });
    assertThrows(
        IllegalArgumentException.class,
        () ->
            envelope(
                newSaveFrozen(),
                RecordState.ACTIVE,
                StorageProgress.PREPARED,
                null,
                null,
                SaveWriteModeV1.SAVE_AS,
                GENERATION,
                MANIFEST,
                1));
  }

  @Test
  void rejectsDuplicateUnknownMissingAndNoncanonicalFields() {
    String encoded = encode(record(frozen()));

    assertRejected(encoded.substring(0, 1) + "\"record_version\":1," + encoded.substring(1));
    assertRejected("{\"unknown\":\"value\"," + encoded.substring(1));
    assertRejected(encoded.replace(",\"decision\":null", ""));
    assertRejected(" " + encoded);
    assertRejected(
        encoded.replace(
            "{\"schema_version\":1,\"record_version\":1,",
            "{\"record_version\":1,\"schema_version\":1,"));
  }

  @Test
  void rejectsUnknownAndMissingNestedKeys() {
    String encoded = encode(record(adopted()));

    assertRejected(
        encoded.replace(
            "\"callback\":{\"outcome\"", "\"callback\":{\"unknown\":\"value\",\"outcome\""));
    assertRejected(encoded.replace(",\"detail_code\":null", ""));
    assertRejected(
        encoded.replace(
            "\"disk_evidence\":{\"attempt_id\"",
            "\"disk_evidence\":{\"unknown\":\"value\",\"attempt_id\""));
  }

  @Test
  void rejectsWrongSchemaVersionStateProgressAndMode() {
    String encoded = encode(record(frozen()));

    assertRejected(encoded.replace("\"schema_version\":1", "\"schema_version\":2"));
    assertRejected(encoded.replace("\"record_version\":1", "\"record_version\":0"));
    assertRejected(encoded.replace("\"record_state\":\"ACTIVE\"", "\"record_state\":\"UNKNOWN\""));
    assertRejected(
        encoded.replace("\"storage_progress\":\"PREPARED\"", "\"storage_progress\":\"UNKNOWN\""));
    assertRejected(encoded.replace("\"write_mode\":\"ORDINARY\"", "\"write_mode\":\"UNKNOWN\""));
  }

  @Test
  void rejectsTamperedHashesAndAttemptIdentity() {
    SaveAttemptRecoveryRecordV1 record = record(frozen());
    String encoded = encode(record);
    String otherAttemptId = "sxb-save-session-a-00000000000000000002";

    assertRejected(replaceField(encoded, "record_hash", repeat('0', 64)));
    assertRejected(replaceField(encoded, "attempt_hash", repeat('0', 64)));
    assertRejected(replaceField(encoded, "evidence_hash", repeat('0', 64)));
    assertRejected(replaceField(encoded, "attempt_id", otherAttemptId));
  }

  @Test
  void rejectsTamperedCandidateIdentityManifestAndRoots() {
    String encoded = encode(record(frozen()));

    assertRejected(replaceField(encoded, "candidate_generation_id", "7"));
    assertRejected(replaceField(encoded, "candidate_manifest_sha256", "sha256:" + repeat('F', 64)));
    assertRejected(replaceField(encoded, "candidate_manifest_sha256", repeat('f', 64)));
    assertRejected(replaceField(encoded, "candidate_root_commit_id", root('a').value()));
  }

  @Test
  void rejectsTamperedOuterDiskEvidenceIdentityAndHash() {
    String encoded = encode(record(adopted()));
    String otherAttemptId = "sxb-save-session-a-00000000000000000002";
    String diskPrefix = "\"disk_evidence\":{\"attempt_id\":\"";

    assertRejected(
        replaceOnce(encoded, diskPrefix + ATTEMPT_ID + "\"", diskPrefix + otherAttemptId + "\""));
    assertRejected(replaceLastField(encoded, "evidence_hash", repeat('0', 64)));
  }

  @Test
  void recordVersionMustBePositiveAndCannotOverflow() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            envelope(
                frozen(),
                RecordState.ACTIVE,
                StorageProgress.PREPARED,
                null,
                null,
                SaveWriteModeV1.ORDINARY,
                GENERATION,
                MANIFEST,
                0));

    SaveAttemptRecoveryRecordV1 maximum =
        envelope(
            frozen(),
            RecordState.ACTIVE,
            StorageProgress.PREPARED,
            null,
            null,
            SaveWriteModeV1.ORDINARY,
            GENERATION,
            MANIFEST,
            Integer.MAX_VALUE);
    assertThrows(
        IllegalStateException.class,
        () -> {
          SaveAttemptRecoveryRecordV1 ignored =
              maximum.withEvidence(
                  SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING));
        });
  }

  @Test
  void decodeRejectsOversizedDeepBomAndSurrogateSourcesBeforeJsonParsing() {
    String valid = encode(record(frozen()));

    assertRejected(repeat(' ', 16385));
    assertRejected("{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":1}}}}}");
    assertRejected("\uFEFF" + valid);
    assertRejected("{\"value\":\"" + new String(new char[] {'\uD800'}) + "\"}");
    assertRejected("{\"value\":\"" + new String(new char[] {'\uDC00'}) + "\"}");
    assertRejected("{\"value\":\"\\uD800\"}");
  }

  private static SaveAttemptRecoveryRecordV1 decisionRecord(
      SaveAttemptV1 attempt, SaveDiskEvidenceV1 evidence, SaveAdjudicationDecisionV1 decision) {
    return record(attempt).withEvidence(evidence).withDecision(decision);
  }

  private static CandidateFixture candidateFixture(
      GenerationId generationId, String attemptId, String marker) {
    EnumMap<GenerationDomain, String> texts = StateStoreTestFixtures.standardParts(marker);
    EnumMap<GenerationDomain, PartDescriptor> parts =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : texts.entrySet()) {
      parts.put(
          entry.getKey(),
          CanonicalPersistenceCodec.describe(generationId, entry.getKey(), entry.getValue()));
    }
    GenerationManifest manifest =
        CanonicalPersistenceCodec.buildManifest(generationId, attemptId, parts);
    RootEnvelope draft =
        new RootEnvelope(
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            1L,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            StateStoreTestFixtures.metadata(42L, OPENING),
            manifest,
            null,
            null,
            null);
    return new CandidateFixture(manifest, CanonicalPersistenceCodec.bindRootCommit(draft));
  }

  private static SaveAttemptRecoveryRecordV1 record(SaveAttemptV1 attempt) {
    return record(attempt, GENERATION, MANIFEST);
  }

  private static SaveAttemptRecoveryRecordV1 record(
      SaveAttemptV1 attempt, GenerationId generationId, String manifest) {
    return SaveAttemptRecoveryRecordV1.from(
        attempt, generationId, manifest, SaveWriteModeV1.ORDINARY);
  }

  private static SaveAttemptRecoveryRecordV1 envelope(
      SaveAttemptV1 attempt,
      RecordState state,
      StorageProgress progress,
      SaveDiskEvidenceV1 disk,
      SaveAdjudicationDecisionV1 decision,
      int recordVersion) {
    return envelope(
        attempt,
        state,
        progress,
        disk,
        decision,
        SaveWriteModeV1.ORDINARY,
        GENERATION,
        MANIFEST,
        recordVersion);
  }

  private static SaveAttemptRecoveryRecordV1 envelope(
      SaveAttemptV1 attempt,
      RecordState state,
      StorageProgress progress,
      SaveDiskEvidenceV1 disk,
      SaveAdjudicationDecisionV1 decision,
      SaveWriteModeV1 writeMode,
      GenerationId generationId,
      String manifest,
      int recordVersion) {
    return new SaveAttemptRecoveryRecordV1(
        1,
        recordVersion,
        state,
        progress,
        attempt,
        generationId,
        manifest,
        writeMode,
        disk,
        decision);
  }

  private static SaveAttemptRecoveryRecordV1 decode(SaveAttemptRecoveryRecordV1 record) {
    return SaveAttemptRecoveryRecordCodec.decode(encode(record));
  }

  private static String encode(SaveAttemptRecoveryRecordV1 record) {
    return SaveAttemptRecoveryRecordCodec.encode(record);
  }

  private static SaveAttemptV1 frozen() {
    return frozenAtRoot(root('b'));
  }

  private static SaveAttemptV1 frozenAtRoot(RootCommitId candidateRoot) {
    return attempt(
        1L,
        new SaveAttemptBasisV1(LINEAGE, OPENING, root('a'), candidateRoot),
        SaveAttemptPhaseV1.FROZEN,
        SaveCallbackEvidenceV1.notReported(),
        null,
        null,
        null);
  }

  private static SaveAttemptV1 frozenAtOrdinalAndRoot(long ordinal, RootCommitId candidateRoot) {
    return frozenAtOrdinalAndRoots(ordinal, root('b'), candidateRoot);
  }

  private static SaveAttemptV1 frozenAtOrdinalAndRoots(
      long ordinal, RootCommitId oldRoot, RootCommitId candidateRoot) {
    return attempt(
        ordinal,
        new SaveAttemptBasisV1(LINEAGE, OPENING, oldRoot, candidateRoot),
        SaveAttemptPhaseV1.FROZEN,
        SaveCallbackEvidenceV1.notReported(),
        null,
        null,
        null);
  }

  private static SaveAttemptV1 newSaveFrozen() {
    return attempt(
        1L,
        basis(null),
        SaveAttemptPhaseV1.FROZEN,
        SaveCallbackEvidenceV1.notReported(),
        null,
        null,
        null);
  }

  private static SaveAttemptV1 callbackSucceeded() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.CALLBACK_SUCCEEDED,
        SaveCallbackEvidenceV1.succeeded(),
        null,
        null,
        null);
  }

  private static SaveAttemptV1 callbackFailed() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.CALLBACK_FAILED,
        SaveCallbackEvidenceV1.failed("ENGINE_FAILED"),
        null,
        null,
        null);
  }

  private static SaveAttemptV1 callbackUnknown() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.UNKNOWN,
        SaveCallbackEvidenceV1.missing("CALLBACK_MISSING"),
        null,
        null,
        null);
  }

  private static SaveAttemptV1 adopted() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.ADJUDICATED,
        SaveCallbackEvidenceV1.succeeded(),
        SaveDiskEvidenceV1.candidateComplete(ATTEMPT_ID, root('b'), OPENING),
        SaveAdjudicationDecisionV1.ADOPT,
        null);
  }

  private static SaveAttemptV1 replayed() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.ADJUDICATED,
        SaveCallbackEvidenceV1.succeeded(),
        SaveDiskEvidenceV1.oldRootComplete(ATTEMPT_ID, root('a'), OPENING),
        SaveAdjudicationDecisionV1.REPLAY,
        null);
  }

  private static SaveAttemptV1 discarded() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.ADJUDICATED,
        SaveCallbackEvidenceV1.failed("ENGINE_FAILED"),
        SaveDiskEvidenceV1.orphanCandidate(ATTEMPT_ID, root('a'), OPENING),
        SaveAdjudicationDecisionV1.DISCARD,
        null);
  }

  private static SaveAttemptV1 recoveryRequired() {
    return attempt(
        1L,
        basis(root('a')),
        SaveAttemptPhaseV1.RECOVERY_REQUIRED,
        SaveCallbackEvidenceV1.succeeded(),
        SaveDiskEvidenceV1.mixed(ATTEMPT_ID, root('b'), "opening-copy", "MIXED_GENERATION"),
        SaveAdjudicationDecisionV1.RECOVERY_REQUIRED,
        "MIXED_GENERATION");
  }

  private static SaveAttemptV1 attempt(
      long ordinal,
      SaveAttemptBasisV1 basis,
      SaveAttemptPhaseV1 phase,
      SaveCallbackEvidenceV1 callback,
      SaveDiskEvidenceV1 disk,
      SaveAdjudicationDecisionV1 decision,
      String diagnosticCode) {
    return new SaveAttemptV1(
        SESSION, ordinal, basis, phase, callback, disk, decision, diagnosticCode);
  }

  private static SaveAttemptBasisV1 basis(RootCommitId oldRoot) {
    return new SaveAttemptBasisV1(LINEAGE, OPENING, oldRoot, root('b'));
  }

  private static RootCommitId root(char digit) {
    return RootCommitId.parse("sha256:" + repeat(digit, 64));
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static String replaceField(String source, String field, String value) {
    String needle = "\"" + field + "\":\"";
    int fieldStart = source.indexOf(needle);
    if (fieldStart < 0) {
      throw new IllegalArgumentException("field not found: " + field);
    }
    int valueStart = fieldStart + needle.length();
    int valueEnd = source.indexOf('"', valueStart);
    return source.substring(0, valueStart) + value + source.substring(valueEnd);
  }

  private static String replaceLastField(String source, String field, String value) {
    String needle = "\"" + field + "\":\"";
    int fieldStart = source.lastIndexOf(needle);
    if (fieldStart < 0) {
      throw new IllegalArgumentException("field not found: " + field);
    }
    int valueStart = fieldStart + needle.length();
    int valueEnd = source.indexOf('"', valueStart);
    return source.substring(0, valueStart) + value + source.substring(valueEnd);
  }

  private static String replaceOnce(String source, String target, String replacement) {
    int start = source.indexOf(target);
    if (start < 0) {
      throw new IllegalArgumentException("target not found");
    }
    return source.substring(0, start) + replacement + source.substring(start + target.length());
  }

  private static void assertRejected(String source) {
    assertThrows(
        IllegalArgumentException.class, () -> SaveAttemptRecoveryRecordCodec.decode(source));
  }

  private static void assertCanonicalHash(String value) {
    assertEquals(64, value.length());
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      assertTrue((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'));
    }
  }

  /** 语义门禁测试使用的确定性 candidate manifest 与 active root。 */
  private static final class CandidateFixture {
    private final GenerationManifest manifest;
    private final RootEnvelope root;

    private CandidateFixture(GenerationManifest manifest, RootEnvelope root) {
      this.manifest = manifest;
      this.root = root;
    }
  }
}
