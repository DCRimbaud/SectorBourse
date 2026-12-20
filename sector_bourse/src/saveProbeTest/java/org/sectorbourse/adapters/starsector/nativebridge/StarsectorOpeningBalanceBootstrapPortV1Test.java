/*
 * 职责：验证 ABI94 请求编码、期初交易与 journal 原文保持，并确认结果可装配全新 runtime。
 * 边界：使用假原生响应与内存夹具，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.OpeningBalanceBootstrapResultV1;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimApplyStatusV1;
import org.sectorbourse.contracts.wallet.GameWalletObservation;
import org.sectorbourse.contracts.wallet.WalletFloatConverter;

class StarsectorOpeningBalanceBootstrapPortV1Test {
  private static final String JOURNAL_TEXT =
      "{\"schema\":\"sector_bourse.journal.v1\",\"opening_balance\":{"
          + "\"schema\":\"sector_bourse.opening_intent_journal.v1\","
          + "\"opening_basis_id\":\"opening-basis-stage1b\","
          + "\"snapshot_hash\":\"1df6a6103ebdc6b323aea275cbd6b992051a564121e96454d0484cb51fa0934d\","
          + "\"intents\":[{\"intent_id\":\"opening-intent-"
          + "fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65\","
          + "\"frozen_evidence_hash\":\"5b34732459e8e8fbaff7bd5110e536f88ce4fe3e3e0fd561a76620e4ea31cc9e\","
          + "\"intent_hash\":\"e51be5cc0afff8cc84fd3ed4eb17ab0b3499b35fbb62b28bf53bcc01f6a8f85e\","
          + "\"status\":\"APPLIED\",\"request\":{\"lineage_id\":\"campaign-lineage\","
          + "\"opening_basis_id\":\"opening-basis-stage1b\",\"account_id\":\"player\","
          + "\"amount_minor_units\":100000000,\"source_kind\":\"starsector-player-wallet\","
          + "\"source_version\":\"starsector-wallet-v1\","
          + "\"source_evidence_hash\":\"98493dde7551be2db2be579077b01236ba428d492c3171e6d28e5fdb41f954a0\","
          + "\"policy_version\":\"opening-balance-v1\",\"game_day\":100},"
          + "\"claim\":{\"status\":\"POSTED\",\"ledger_transaction_id\":\"opening-"
          + "fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65\"}}]},"
          + "\"snapshot_hash\":\"12d4088b41171cef734983df54fb6648034ed53d74fe34f16dc7648febd3afaf\"}";

  @Test
  void serializesWalletAndBuildsOpeningTransactions() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorOpeningBalanceBootstrapPortV1 port =
        new StarsectorOpeningBalanceBootstrapPortV1(
            request -> {
              captured.set(request);
              return positiveResponse();
            });
    GameWalletObservation wallet =
        GameWalletObservation.fromConversion(
            WalletFloatConverter.convert(10_000.0f),
            GameWalletObservation.DEFAULT_WALLET_QUANTUM_MINOR_UNITS,
            100L,
            "100-1-1");

    OpeningBalanceBootstrapResultV1 opening =
        port.prepare("campaign-lineage", "opening-basis-stage1b", "player", wallet);

    assertTrue(captured.get().contains("\"lineageId\":\"campaign-lineage\""));
    assertTrue(captured.get().contains("\"openingBasisId\":\"opening-basis-stage1b\""));
    assertTrue(captured.get().contains("\"walletMinorUnits\":100000000"));
    assertTrue(captured.get().contains("\"gameDay\":100"));
    assertEquals(OpeningBalanceClaimApplyStatusV1.POSTED, opening.status());
    assertEquals(1, opening.transactions().size());
    assertEquals(JOURNAL_TEXT, opening.journalText());
    assertEquals(94, SectorBourseNativeBridge.LIVE_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP);
  }

  @Test
  void zeroWalletReturnsNoTransactionAndRejectsBrokenPayloads() {
    OpeningBalanceBootstrapResultV1 zero =
        StarsectorOpeningBalanceBootstrapPortV1.parseResponse(zeroResponse());
    assertEquals(OpeningBalanceClaimApplyStatusV1.POSTED_ZERO, zero.status());
    assertTrue(zero.transactions().isEmpty());

    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorOpeningBalanceBootstrapPortV1.parseResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-OPENING-BALANCE-INPUT\",\"result\":null}"));
    assertEquals("SXB-OPENING-BALANCE-INPUT", diagnostic.getMessage());
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorOpeningBalanceBootstrapPortV1.parseResponse(
                positiveResponse().replace("\"result\":", "\"extra\":true,\"result\":")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorOpeningBalanceBootstrapPortV1.parseResponse(
                positiveResponse()
                    .replace("\"transaction\":{", "\"transaction\":null,\"ignored\":{")));
  }

  private static String positiveResponse() {
    Map<String, Object> transaction = new LinkedHashMap<String, Object>();
    transaction.put(
        "transactionId",
        "opening-fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65");
    transaction.put("accountId", "player");
    transaction.put(
        "idempotencyKey",
        "opening-balance:fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65");
    transaction.put("amountMinorUnits", Long.valueOf(100_000_000L));
    transaction.put(
        "sourceBusinessKey",
        "sector_bourse.opening-balance/fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65");
    return response("POSTED", transaction, JOURNAL_TEXT);
  }

  private static String zeroResponse() {
    return response("POSTED_ZERO", null, "{\"schema\":\"sector_bourse.journal.v1\"}");
  }

  private static String response(
      String claimStatus, Map<String, Object> transaction, String journalText) {
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("claimStatus", claimStatus);
    result.put("transaction", transaction);
    result.put("journalText", journalText);
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "PREPARED");
    root.put("diagnosticCode", null);
    root.put("result", result);
    return LiveRuntimeJsonWriteV1.write(root);
  }
}
