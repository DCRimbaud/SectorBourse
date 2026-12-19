/*
 * 测试职责：验证 ABI112 账本摘要请求编码和严格响应解析。
 * 边界：只测试值型 JSON 与不可变 DTO，不加载 DLL、不读取或写入存档。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.modules.accounting.LedgerSnapshot;

class RuntimeLedgerSnapshotDigestCodecTest {
  private static final String ACCOUNT_ID = "account-player";
  private static final String HASH = repeat('a', 64);

  @Test
  void encodesStrictCamelCaseRequestWithCanonicalTransactions() {
    LedgerTransaction second = transaction("tx-b", 2L);
    LedgerTransaction first = transaction("tx-a", 1L);

    String encoded =
        RuntimeLedgerSnapshotCodec.encodeLedgerDigestRequest(
            ACCOUNT_ID, Arrays.asList(second, first));
    Map<String, Object> root = StrictJson.parseObject(encoded);

    assertEquals(
        CanonicalSnapshotJson.keys("schemaVersion", "accountId", "transactionsJson"),
        root.keySet());
    assertEquals(Long.valueOf(1L), root.get("schemaVersion"));
    assertEquals(ACCOUNT_ID, root.get("accountId"));
    List<?> transactions = (List<?>) root.get("transactionsJson");
    assertEquals(2, transactions.size());
    assertEquals(
        second, RuntimeLedgerSnapshotCodec.decodeTransactionJson((String) transactions.get(0)));
    assertEquals(
        first, RuntimeLedgerSnapshotCodec.decodeTransactionJson((String) transactions.get(1)));
  }

  @Test
  void decodesSuccessStrictlyAndPreservesPortResult() {
    String response =
        "{\"schemaVersion\":1,\"status\":\"DIGESTED\",\"accountId\":\""
            + ACCOUNT_ID
            + "\",\"ledgerHash\":\""
            + HASH
            + "\",\"orderedTransactionIndices\":[1,0],"
            + "\"inputStrictlyOrdered\":false,\"diagnosticCode\":null}";

    LedgerSnapshot.DigestResultV1 result =
        RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(response, ACCOUNT_ID, 2);

    assertEquals(Arrays.asList(1, 0), result.orderedTransactionIndices());
    assertEquals(HASH, result.ledgerHash());
    assertFalse(result.inputStrictlyOrdered());
  }

  @Test
  void rejectsMalformedUnknownAndNativeRejectedResponses() {
    String success =
        "{\"schemaVersion\":1,\"status\":\"DIGESTED\",\"accountId\":\""
            + ACCOUNT_ID
            + "\",\"ledgerHash\":\""
            + HASH
            + "\",\"orderedTransactionIndices\":[1,0],"
            + "\"inputStrictlyOrdered\":false,\"diagnosticCode\":null}";

    String unknown = success.substring(0, success.length() - 1) + ",\"unexpected\":true}";
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(unknown, ACCOUNT_ID, 2));

    String uppercaseHash = success.replace(HASH, HASH.toUpperCase(java.util.Locale.ROOT));
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(uppercaseHash, ACCOUNT_ID, 2));

    String duplicateIndex =
        success.replace(
            "\"orderedTransactionIndices\":[1,0]", "\"orderedTransactionIndices\":[0,0]");
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(duplicateIndex, ACCOUNT_ID, 2));

    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(success, "account-other", 2));

    String wrongSchema = success.replace("\"schemaVersion\":1", "\"schemaVersion\":2");
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(wrongSchema, ACCOUNT_ID, 2));

    String rejected =
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"accountId\":null,"
            + "\"ledgerHash\":null,\"orderedTransactionIndices\":null,"
            + "\"inputStrictlyOrdered\":null,"
            + "\"diagnosticCode\":\"SXB-LEDGER-DIGEST-REQUEST\"}";
    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(rejected, ACCOUNT_ID, 2));
    assertTrue(failure.getMessage().contains("SXB-LEDGER-DIGEST-REQUEST"));

    String malformedDiagnostic = rejected.replace("SXB-LEDGER-DIGEST-REQUEST", "SXB-UNRELATED");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(
                malformedDiagnostic, ACCOUNT_ID, 2));

    String barePrefix = rejected.replace("SXB-LEDGER-DIGEST-REQUEST", "SXB-LEDGER-DIGEST-");
    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeLedgerSnapshotCodec.decodeLedgerDigestResponse(barePrefix, ACCOUNT_ID, 2));
  }

  private static LedgerTransaction transaction(String transactionId, long tick) {
    return new LedgerTransaction(
        transactionId,
        ACCOUNT_ID,
        "idem-" + transactionId,
        tick,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        null,
        Arrays.asList(
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(10L)),
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(10L))));
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
