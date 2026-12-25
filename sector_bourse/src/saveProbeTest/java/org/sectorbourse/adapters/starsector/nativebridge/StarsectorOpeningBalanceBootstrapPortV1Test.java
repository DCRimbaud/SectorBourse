/*
 * 职责：验证 ABI94 typed 请求、期初交易与 journal 原文保持，并确认结果闭合。
 * 边界：使用假 typed 响应与内存夹具，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.OpeningBalanceBootstrapResultV1;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimApplyStatusV1;
import org.sectorbourse.contracts.wallet.GameWalletObservation;
import org.sectorbourse.contracts.wallet.WalletFloatConverter;
import org.sectorbourse.contracts.wallet.WalletObservationTestSupportV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp094PrepareOpeningBalanceBootstrapRequestV1T;
import sxb.protocol.SxbOp094PrepareOpeningBalanceBootstrapResultV1T;
import sxb.protocol.SxbOpeningBalanceBootstrapBootstrapViewV1T;
import sxb.protocol.SxbOpeningBalanceBootstrapTransactionViewV1T;

class StarsectorOpeningBalanceBootstrapPortV1Test {
  static {
    WalletObservationTestSupportV1.bind();
  }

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
    AtomicReference<SxbOp094PrepareOpeningBalanceBootstrapRequestV1T> captured =
        new AtomicReference<SxbOp094PrepareOpeningBalanceBootstrapRequestV1T>();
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

    assertEquals("campaign-lineage", captured.get().getLineageId());
    assertEquals("opening-basis-stage1b", captured.get().getOpeningBasisId());
    assertEquals("player", captured.get().getAccountId());
    assertEquals(100_000_000L, captured.get().getWalletMinorUnits());
    assertEquals(100L, captured.get().getGameDay());
    assertEquals(OpeningBalanceClaimApplyStatusV1.POSTED, opening.status());
    assertEquals(1, opening.transactions().size());
    assertEquals(JOURNAL_TEXT, opening.journalText());
    assertEquals(94, LiveOperation.PREPARE_OPENING_BALANCE_BOOTSTRAP);
  }

  @Test
  void zeroWalletReturnsNoTransactionAndRejectsBrokenTypedPayloads() {
    OpeningBalanceBootstrapResultV1 zero =
        StarsectorOpeningBalanceBootstrapPortV1.mapResponse(zeroResponse());
    assertEquals(OpeningBalanceClaimApplyStatusV1.POSTED_ZERO, zero.status());
    assertTrue(zero.transactions().isEmpty());

    ResponseEnvelopeV1T rejected =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PREPARE_OPENING_BALANCE_BOOTSTRAP,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp094PrepareOpeningBalanceBootstrapResultV1T());
    rejected.setDiagnosticCode("SXB-OPENING-BALANCE-INPUT");
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () -> StarsectorOpeningBalanceBootstrapPortV1.mapResponse(rejected));
    assertEquals("SXB-OPENING-BALANCE-INPUT", diagnostic.getMessage());

    ResponseEnvelopeV1T missing =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PREPARE_OPENING_BALANCE_BOOTSTRAP,
            LiveStatus.PREPARED,
            null,
            new SxbOp094PrepareOpeningBalanceBootstrapResultV1T());
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorOpeningBalanceBootstrapPortV1.mapResponse(missing));

    ResponseEnvelopeV1T postedWithoutTransaction = positiveResponse();
    postedWithoutTransaction
        .getResult()
        .asSxbOp094PrepareOpeningBalanceBootstrapResultV1()
        .getResult()
        .setTransaction(null);
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorOpeningBalanceBootstrapPortV1.mapResponse(postedWithoutTransaction));
  }

  private static ResponseEnvelopeV1T positiveResponse() {
    SxbOpeningBalanceBootstrapTransactionViewV1T transaction =
        new SxbOpeningBalanceBootstrapTransactionViewV1T();
    transaction.setTransactionId(
        "opening-fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65");
    transaction.setAccountId("player");
    transaction.setIdempotencyKey(
        "opening-balance:fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65");
    transaction.setAmountMinorUnits(100_000_000L);
    transaction.setSourceBusinessKey(
        "sector_bourse.opening-balance/fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65");
    return response("POSTED", transaction, JOURNAL_TEXT);
  }

  private static ResponseEnvelopeV1T zeroResponse() {
    return response("POSTED_ZERO", null, "{\"schema\":\"sector_bourse.journal.v1\"}");
  }

  private static ResponseEnvelopeV1T response(
      String claimStatus,
      SxbOpeningBalanceBootstrapTransactionViewV1T transaction,
      String journalText) {
    SxbOpeningBalanceBootstrapBootstrapViewV1T result =
        new SxbOpeningBalanceBootstrapBootstrapViewV1T();
    result.setClaimStatus(claimStatus);
    result.setTransaction(transaction);
    result.setJournalText(journalText);
    SxbOp094PrepareOpeningBalanceBootstrapResultV1T envelope =
        new SxbOp094PrepareOpeningBalanceBootstrapResultV1T();
    envelope.setResult(result);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PREPARE_OPENING_BALANCE_BOOTSTRAP, LiveStatus.PREPARED, null, envelope);
  }
}
