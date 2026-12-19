/*
 * 测试职责：验证期初余额意图 journal 的 canonical 往返和损坏拒绝。
 * 边界：不读取钱包或创建 ledger transaction，只校验持久化文本与证据。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimRequestV1;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentV1;

/** 期初余额意图 journal 的 canonical 持久化测试。 */
class OpeningBalanceIntentJournalCodecTest {
  private static final String EVIDENCE_HASH = repeat("a", 64);

  @Test
  void roundTripsPreparedAppliedAbandonedAndZeroIntents() {
    OpeningBalanceClaimRequestV1 positive = request("basis-a", "account-a", 100L);
    OpeningBalanceIntentV1 applied =
        OpeningBalanceIntentV1.prepared(positive).applied(OpeningBalanceClaimV1.posted(positive));

    OpeningBalanceClaimRequestV1 zero = request("basis-a", "account-b", 0L);
    OpeningBalanceIntentV1 abandoned = OpeningBalanceIntentV1.prepared(zero).abandoned();

    OpeningBalanceIntentJournalSnapshotV1 snapshot =
        new OpeningBalanceIntentJournalSnapshotV1("basis-a", Arrays.asList(applied, abandoned));
    String encoded = OpeningBalanceIntentJournalCodec.encode(snapshot);
    OpeningBalanceIntentJournalSnapshotV1 decoded =
        OpeningBalanceIntentJournalCodec.decode(encoded);

    assertEquals(snapshot, decoded);
    assertEquals(2, decoded.intents().size());
  }

  @Test
  void rejectsTamperedSnapshotHashAndIntentPayload() {
    OpeningBalanceClaimRequestV1 request = request("basis-a", "account-a", 10L);
    OpeningBalanceIntentJournalSnapshotV1 snapshot =
        new OpeningBalanceIntentJournalSnapshotV1(
            "basis-a", Arrays.asList(OpeningBalanceIntentV1.prepared(request)));
    String encoded = OpeningBalanceIntentJournalCodec.encode(snapshot);

    String changedHash =
        encoded.replaceFirst(
            "\"snapshot_hash\":\"[0-9a-f]{64}\"", "\"snapshot_hash\":\"" + repeat("0", 64) + "\"");
    assertThrows(
        IllegalArgumentException.class, () -> OpeningBalanceIntentJournalCodec.decode(changedHash));

    String changedAmount =
        encoded.replace("\"amount_minor_units\":10", "\"amount_minor_units\":11");
    assertThrows(
        IllegalArgumentException.class,
        () -> OpeningBalanceIntentJournalCodec.decode(changedAmount));
  }

  private static OpeningBalanceClaimRequestV1 request(
      String openingBasisId, String accountId, long amount) {
    return new OpeningBalanceClaimRequestV1(
        "lineage-a",
        openingBasisId,
        accountId,
        Money.ofCredits(amount),
        "fleet-wallet",
        "v1",
        EVIDENCE_HASH,
        "opening-policy-v1",
        10L);
  }

  private static String repeat(String value, int count) {
    StringBuilder result = new StringBuilder(value.length() * count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
