// 保护保存尝试契约：尝试标识按序号零填充且字典序与数值序一致，哈希对相同输入确定可复现。
// 验证回调成功不等于物理落盘确认：任何阶段都不得允许写入或视为已结算。
// 验证阶段与证据载荷的一致性校验：冻结期不得携带成功回调，裁决阶段必须绑定磁盘证据与决策。
// 验证磁盘证据哈希绑定分类、根提交与开盘基准，结果哈希与恢复校验确定性。
// 失败诊断方向：哈希漂移查哈希重算函数，误放行查阶段载荷校验分支。

package org.sectorbourse.contracts.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.RootCommitId;

/** 针对保存契约的确定性哈希、阶段校验和非确认测试。 */
class SaveAttemptContractTest {
  private static final String SESSION = "session-a";
  private static final String OPENING = "opening-a";

  @Test
  void attemptIdentityAndHashAreDeterministicAndLexicallyOrdered() {
    SaveAttemptBasisV1 basis = basis();
    SaveAttemptV1 first = attempt(1L, basis);
    SaveAttemptV1 same = attempt(1L, basis);
    SaveAttemptV1 second = attempt(2L, basis);
    SaveAttemptV1 tenth = attempt(10L, basis);

    assertEquals(first, same);
    assertEquals(first.attemptHash(), same.attemptHash());
    assertEquals("sxb-save-session-a-00000000000000000001", first.attemptId());
    assertTrue(first.attemptId().compareTo(second.attemptId()) < 0);
    assertTrue(second.attemptId().compareTo(tenth.attemptId()) < 0);
    assertTrue(first.ordinal() < second.ordinal());
  }

  @Test
  void callbackSuccessNeverRepresentsPhysicalConfirmation() {
    SaveAttemptV1 attempt =
        new SaveAttemptV1(
            SESSION,
            1L,
            basis(),
            SaveAttemptPhaseV1.CALLBACK_SUCCEEDED,
            SaveCallbackEvidenceV1.succeeded(),
            null,
            null,
            null);

    assertFalse(attempt.writesAllowed());
    assertFalse(attempt.settled());
    for (SaveAttemptPhaseV1 phase : SaveAttemptPhaseV1.values()) {
      assertNotEquals("CONFIRMED", phase.name());
    }
  }

  @Test
  void attemptRejectsInconsistentPhasePayloads() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptV1(
                SESSION,
                1L,
                basis(),
                SaveAttemptPhaseV1.FROZEN,
                SaveCallbackEvidenceV1.succeeded(),
                null,
                null,
                null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptV1(
                SESSION,
                1L,
                basis(),
                SaveAttemptPhaseV1.RECOVERY_REQUIRED,
                SaveCallbackEvidenceV1.notReported(),
                null,
                SaveAdjudicationDecisionV1.RECOVERY_REQUIRED,
                null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptV1(
                SESSION,
                1L,
                basis(),
                SaveAttemptPhaseV1.ADJUDICATED,
                SaveCallbackEvidenceV1.notReported(),
                SaveDiskEvidenceV1.truncated(
                    "sxb-save-session-a-00000000000000000001", "TRUNCATED"),
                SaveAdjudicationDecisionV1.RECOVERY_REQUIRED,
                "UNSAFE"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptV1(
                SESSION,
                1L,
                basis(),
                SaveAttemptPhaseV1.ADJUDICATED,
                SaveCallbackEvidenceV1.succeeded(),
                SaveDiskEvidenceV1.candidateComplete(
                    "sxb-save-session-a-00000000000000000001", root('b'), "opening-copy"),
                SaveAdjudicationDecisionV1.ADOPT,
                null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptV1(
                SESSION,
                1L,
                basis(),
                SaveAttemptPhaseV1.ADJUDICATED,
                SaveCallbackEvidenceV1.succeeded(),
                SaveDiskEvidenceV1.candidateComplete(
                    "sxb-save-session-a-00000000000000000001", root('b'), OPENING),
                SaveAdjudicationDecisionV1.DISCARD,
                null));
  }

  @Test
  void diskEvidenceHashBindsClassificationRootAndOpeningBasis() {
    String attemptId = attempt(1L, basis()).attemptId();
    SaveDiskEvidenceV1 complete =
        SaveDiskEvidenceV1.candidateComplete(attemptId, root('b'), OPENING);
    SaveDiskEvidenceV1 same = SaveDiskEvidenceV1.candidateComplete(attemptId, root('b'), OPENING);
    SaveDiskEvidenceV1 changedRoot =
        SaveDiskEvidenceV1.candidateComplete(attemptId, root('c'), OPENING);
    SaveDiskEvidenceV1 changedKind =
        SaveDiskEvidenceV1.oldRootComplete(attemptId, root('a'), OPENING);

    assertEquals(complete, same);
    assertEquals(complete.evidenceHash(), same.evidenceHash());
    assertNotEquals(complete.evidenceHash(), changedRoot.evidenceHash());
    assertNotEquals(complete.evidenceHash(), changedKind.evidenceHash());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveDiskEvidenceV1(
                attemptId, SaveDiskEvidenceKindV1.CANDIDATE_COMPLETE, null, OPENING, null));
  }

  @Test
  void resultHashAndRecoveryValidationAreDeterministic() {
    SaveAttemptV1 frozen = attempt(1L, basis());
    SaveAttemptResultV1 first =
        new SaveAttemptResultV1(SaveAttemptResultStatusV1.STARTED, frozen, null, false, null);
    SaveAttemptResultV1 same =
        new SaveAttemptResultV1(SaveAttemptResultStatusV1.STARTED, frozen, null, false, null);

    assertEquals(first.resultHash(), same.resultHash());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptResultV1(
                SaveAttemptResultStatusV1.RECOVERY_REQUIRED,
                frozen,
                SaveAdjudicationDecisionV1.RECOVERY_REQUIRED,
                true,
                "RECOVERY"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SaveAttemptResultV1(
                SaveAttemptResultStatusV1.ADJUDICATED,
                frozen,
                SaveAdjudicationDecisionV1.ADOPT,
                true,
                "NOT_SETTLED"));
  }

  private static SaveAttemptV1 attempt(long ordinal, SaveAttemptBasisV1 basis) {
    return new SaveAttemptV1(
        SESSION,
        ordinal,
        basis,
        SaveAttemptPhaseV1.FROZEN,
        SaveCallbackEvidenceV1.notReported(),
        null,
        null,
        null);
  }

  private static SaveAttemptBasisV1 basis() {
    return new SaveAttemptBasisV1("lineage-a", OPENING, root('a'), root('b'));
  }

  private static RootCommitId root(char digit) {
    StringBuilder value = new StringBuilder("sha256:");
    for (int index = 0; index < 64; index++) {
      value.append(digit);
    }
    return RootCommitId.parse(value.toString());
  }
}
