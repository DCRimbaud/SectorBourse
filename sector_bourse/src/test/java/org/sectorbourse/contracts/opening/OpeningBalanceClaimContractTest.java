// 验证期初余额请求的标识稳定性、载荷哈希绑定与意图状态机转换。
// 保护的不变量：claimKey 仅由血缘、期初依据与账户决定，payloadHash 绑定金额及全部载荷字段。
// 意图冻结后哈希对金额、日次与证据敏感，应用与放弃转换必须匹配冻结请求，否则拒绝。
// 失败诊断方向：若哈希未随字段变化，检查哈希输入的字段覆盖清单是否遗漏。

package org.sectorbourse.contracts.opening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;

/** 针对显式期初余额请求标识的稳定性与验证测试。 */
class OpeningBalanceClaimContractTest {
  private static final String EVIDENCE =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void identityAndPayloadHashesAreStableForTheSameRequest() {
    OpeningBalanceClaimRequestV1 first = request(Money.ofCredits(100L), "v1", EVIDENCE);
    OpeningBalanceClaimRequestV1 same = request(Money.ofCredits(100L), "v1", EVIDENCE);

    assertEquals(first, same);
    assertEquals(first.claimKey(), same.claimKey());
    assertEquals(first.payloadHash(), same.payloadHash());
    assertEquals(first.transactionId(), same.transactionId());
    assertEquals(first.idempotencyKey(), same.idempotencyKey());
    assertEquals(first.sourceBusinessKey(), same.sourceBusinessKey());
  }

  @Test
  void payloadHashBindsAmountAndEveryRequestPayloadField() {
    OpeningBalanceClaimRequestV1 baseline = request(Money.ofCredits(100L), "v1", EVIDENCE);
    OpeningBalanceClaimRequestV1 amountChanged = request(Money.ofCredits(101L), "v1", EVIDENCE);
    OpeningBalanceClaimRequestV1 sourceKindChanged =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-a",
            "account-a",
            Money.ofCredits(100L),
            "manual-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            12L);
    OpeningBalanceClaimRequestV1 sourceChanged =
        request(
            Money.ofCredits(100L),
            "v2",
            "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789");
    OpeningBalanceClaimRequestV1 policyChanged =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-a",
            "account-a",
            Money.ofCredits(100L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v2",
            12L);
    OpeningBalanceClaimRequestV1 gameDayChanged =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-a",
            "account-a",
            Money.ofCredits(100L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            13L);

    assertEquals(baseline.claimKey(), amountChanged.claimKey());
    assertEquals(baseline.claimKey(), sourceKindChanged.claimKey());
    assertEquals(baseline.claimKey(), sourceChanged.claimKey());
    assertEquals(baseline.claimKey(), policyChanged.claimKey());
    assertEquals(baseline.claimKey(), gameDayChanged.claimKey());
    assertNotEquals(baseline.payloadHash(), amountChanged.payloadHash());
    assertNotEquals(baseline.payloadHash(), sourceKindChanged.payloadHash());
    assertNotEquals(baseline.payloadHash(), sourceChanged.payloadHash());
    assertNotEquals(baseline.payloadHash(), policyChanged.payloadHash());
    assertNotEquals(baseline.payloadHash(), gameDayChanged.payloadHash());
    assertEquals(baseline.transactionId(), amountChanged.transactionId());
    assertEquals(baseline.idempotencyKey(), sourceChanged.idempotencyKey());
    assertEquals(baseline.sourceBusinessKey(), sourceChanged.sourceBusinessKey());
  }

  @Test
  void lineageAndOpeningBasisChangeClaimIdentityButAccountRemainsBound() {
    OpeningBalanceClaimRequestV1 baseline =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-a",
            "account-a",
            Money.ofCredits(10L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            12L);
    OpeningBalanceClaimRequestV1 otherLineage =
        new OpeningBalanceClaimRequestV1(
            "lineage-b",
            "basis-a",
            "account-a",
            Money.ofCredits(10L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            12L);
    OpeningBalanceClaimRequestV1 otherBasis =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-b",
            "account-a",
            Money.ofCredits(10L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            12L);
    OpeningBalanceClaimRequestV1 otherAccount =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-a",
            "account-b",
            Money.ofCredits(10L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            12L);

    assertNotEquals(baseline.claimKey(), otherLineage.claimKey());
    assertNotEquals(baseline.claimKey(), otherBasis.claimKey());
    assertNotEquals(baseline.claimKey(), otherAccount.claimKey());
    assertNotEquals(baseline.transactionId(), otherLineage.transactionId());
  }

  @Test
  void zeroAmountIsValidAndNegativeAmountIsRejected() {
    OpeningBalanceClaimRequestV1 zero = request(Money.zero(), "v1", EVIDENCE);
    OpeningBalanceClaimV1 postedZero = OpeningBalanceClaimV1.postedZero(zero);

    assertTrue(zero.amount().isZero());
    assertEquals(OpeningBalanceClaimStatusV1.POSTED_ZERO, postedZero.status());
    assertFalse(postedZero.ledgerTransactionId().isPresent());
    assertThrows(
        IllegalArgumentException.class, () -> request(Money.ofCredits(-1L), "v1", EVIDENCE));
  }

  @Test
  void preparedIntentStablyFreezesEveryRequestField() {
    OpeningBalanceClaimRequestV1 request = request(Money.ofCredits(100L), "v1", EVIDENCE);
    OpeningBalanceIntentV1 first = OpeningBalanceIntentV1.prepared(request);
    OpeningBalanceIntentV1 same = OpeningBalanceIntentV1.prepared(request);
    OpeningBalanceIntentV1 abandoned = first.abandoned();

    assertEquals(first, same);
    assertEquals(first.hashCode(), same.hashCode());
    assertEquals(first.intentId(), same.intentId());
    assertEquals(first.frozenEvidenceHash(), same.frozenEvidenceHash());
    assertEquals(first.intentHash(), same.intentHash());
    assertEquals(OpeningBalanceIntentV1.intentIdForClaimKey(request.claimKey()), first.intentId());
    assertEquals(OpeningBalanceIntentStatusV1.PREPARED, first.status());
    assertEquals(request, first.request());
    assertFalse(first.claim().isPresent());
    assertEquals(OpeningBalanceIntentStatusV1.ABANDONED, abandoned.status());
    assertEquals(first.frozenEvidenceHash(), abandoned.frozenEvidenceHash());
    assertNotEquals(first.intentHash(), abandoned.intentHash());
  }

  @Test
  void appliedIntentBindsTheMatchingClaimAndState() {
    OpeningBalanceClaimRequestV1 request = request(Money.ofCredits(100L), "v1", EVIDENCE);
    OpeningBalanceIntentV1 prepared = OpeningBalanceIntentV1.prepared(request);
    OpeningBalanceIntentV1 applied = prepared.applied(OpeningBalanceClaimV1.posted(request));

    assertEquals(OpeningBalanceIntentStatusV1.APPLIED, applied.status());
    assertTrue(applied.claim().isPresent());
    assertNotEquals(prepared.intentHash(), applied.intentHash());
    assertThrows(
        IllegalStateException.class,
        () -> assertTrue(applied.applied(OpeningBalanceClaimV1.posted(request)).equals(applied)));
    assertThrows(IllegalStateException.class, applied::abandoned);
  }

  @Test
  void intentRejectsStateEvidenceThatDoesNotMatchTheFrozenRequest() {
    OpeningBalanceClaimRequestV1 request = request(Money.ofCredits(100L), "v1", EVIDENCE);
    OpeningBalanceClaimRequestV1 other = request(Money.ofCredits(101L), "v1", EVIDENCE);

    assertThrows(
        IllegalArgumentException.class,
        () -> new OpeningBalanceIntentV1(request, OpeningBalanceIntentStatusV1.APPLIED, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OpeningBalanceIntentV1(
                request,
                OpeningBalanceIntentStatusV1.PREPARED,
                OpeningBalanceClaimV1.posted(request)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OpeningBalanceIntentV1(
                request,
                OpeningBalanceIntentStatusV1.ABANDONED,
                OpeningBalanceClaimV1.posted(request)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OpeningBalanceIntentV1(
                request,
                OpeningBalanceIntentStatusV1.APPLIED,
                OpeningBalanceClaimV1.posted(other)));
  }

  @Test
  void intentHashesAreSensitiveToFrozenAmountDayAndEvidence() {
    OpeningBalanceClaimRequestV1 baseline = request(Money.ofCredits(100L), "v1", EVIDENCE);
    OpeningBalanceClaimRequestV1 amountChanged = request(Money.ofCredits(101L), "v1", EVIDENCE);
    OpeningBalanceClaimRequestV1 dayChanged =
        new OpeningBalanceClaimRequestV1(
            "lineage-a",
            "basis-a",
            "account-a",
            Money.ofCredits(100L),
            "legacy-proof",
            "v1",
            EVIDENCE,
            "opening-policy-v1",
            13L);
    OpeningBalanceClaimRequestV1 evidenceChanged =
        request(
            Money.ofCredits(100L),
            "v1",
            "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789");

    String baselineHash = OpeningBalanceIntentV1.prepared(baseline).intentHash();

    assertNotEquals(baselineHash, OpeningBalanceIntentV1.prepared(amountChanged).intentHash());
    assertNotEquals(baselineHash, OpeningBalanceIntentV1.prepared(dayChanged).intentHash());
    assertNotEquals(baselineHash, OpeningBalanceIntentV1.prepared(evidenceChanged).intentHash());
    assertNotEquals(
        OpeningBalanceIntentV1.prepared(baseline).frozenEvidenceHash(),
        OpeningBalanceIntentV1.prepared(dayChanged).frozenEvidenceHash());
  }

  private static OpeningBalanceClaimRequestV1 request(
      Money amount, String sourceVersion, String evidenceHash) {
    return new OpeningBalanceClaimRequestV1(
        "lineage-a",
        "basis-a",
        "account-a",
        amount,
        "legacy-proof",
        sourceVersion,
        evidenceHash,
        "opening-policy-v1",
        12L);
  }
}
