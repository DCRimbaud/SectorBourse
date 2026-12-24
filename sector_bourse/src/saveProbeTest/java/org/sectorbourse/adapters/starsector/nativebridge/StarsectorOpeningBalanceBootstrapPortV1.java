/*
 * 职责：把已观测钱包映射为 ABI94 生成 typed 请求，并还原期初交易与 journal。
 * 边界：不生成 claim/intent/交易身份/分录或 journal；只做前置校验、协议与 DTO 映射。
 * 失败语义：钱包不可用、Rust 拒绝、缺失结果或状态闭合失败时 fail closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.bootstrap.runtime.OpeningBalanceBootstrapPortV1;
import org.sectorbourse.bootstrap.runtime.OpeningBalanceBootstrapResultV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimApplyStatusV1;
import org.sectorbourse.contracts.wallet.GameWalletObservation;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp094PrepareOpeningBalanceBootstrapRequestV1T;
import sxb.protocol.SxbOp094PrepareOpeningBalanceBootstrapResultV1T;
import sxb.protocol.SxbOpeningBalanceBootstrapBootstrapViewV1T;
import sxb.protocol.SxbOpeningBalanceBootstrapTransactionViewV1T;

/** 期初余额 bootstrap 的 Starsector Rust ABI94 端口。 */
public final class StarsectorOpeningBalanceBootstrapPortV1
    implements OpeningBalanceBootstrapPortV1 {
  /** 生产单例。 */
  public static final StarsectorOpeningBalanceBootstrapPortV1 INSTANCE =
      new StarsectorOpeningBalanceBootstrapPortV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PREPARE_OPENING_BALANCE_BOOTSTRAP,
                  request,
                  LiveRuntimeOperationContextV1.Origin.LOAD,
                  "opening-balance:"
                      + request.getLineageId()
                      + ":"
                      + request.getOpeningBasisId()
                      + ":"
                      + request.getAccountId()
                      + ":"
                      + request.getSourceEvidenceHash()
                      + ":"
                      + request.getGameDay()));

  private final Function<SxbOp094PrepareOpeningBalanceBootstrapRequestV1T, ResponseEnvelopeV1T>
      nativeCall;

  StarsectorOpeningBalanceBootstrapPortV1(
      Function<SxbOp094PrepareOpeningBalanceBootstrapRequestV1T, ResponseEnvelopeV1T> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public OpeningBalanceBootstrapResultV1 prepare(
      String lineageId, String openingBasisId, String accountId, GameWalletObservation wallet) {
    Objects.requireNonNull(lineageId, "lineageId");
    Objects.requireNonNull(openingBasisId, "openingBasisId");
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(wallet, "wallet");
    if (!wallet.isObserved() || !wallet.gameDay().isPresent()) {
      throw new IllegalArgumentException("opening bootstrap requires an observed wallet and day");
    }
    SxbOp094PrepareOpeningBalanceBootstrapRequestV1T request =
        new SxbOp094PrepareOpeningBalanceBootstrapRequestV1T();
    request.setLineageId(lineageId);
    request.setOpeningBasisId(openingBasisId);
    request.setAccountId(accountId);
    request.setWalletMinorUnits(wallet.requireMinorUnits());
    request.setSourceEvidenceHash(wallet.sourceHash());
    request.setGameDay(wallet.gameDay().getAsLong());
    ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(nativeCall.apply(request), "opening balance bootstrap response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("opening balance bootstrap native call failed", failure);
    }
    return mapResponse(response);
  }

  static OpeningBalanceBootstrapResultV1 mapResponse(ResponseEnvelopeV1T response) {
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String code = diagnosticCode(response);
      throw new IllegalArgumentException(code);
    }
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PREPARED);
    SxbOp094PrepareOpeningBalanceBootstrapResultV1T envelope =
        GeneratedLiveOperationBindingsV1.requireResultOp094(response);
    SxbOpeningBalanceBootstrapBootstrapViewV1T result = envelope.getResult();
    if (result == null) {
      throw new IllegalStateException("opening balance bootstrap result is missing");
    }
    String statusText = requireText(result.getClaimStatus(), "claimStatus");
    OpeningBalanceClaimApplyStatusV1 claimStatus;
    if ("POSTED".equals(statusText)) {
      claimStatus = OpeningBalanceClaimApplyStatusV1.POSTED;
    } else if ("POSTED_ZERO".equals(statusText)) {
      claimStatus = OpeningBalanceClaimApplyStatusV1.POSTED_ZERO;
    } else {
      throw new IllegalStateException("opening balance claim status is unsupported");
    }
    String journalText = requireText(result.getJournalText(), "journalText");
    SxbOpeningBalanceBootstrapTransactionViewV1T transaction = result.getTransaction();
    List<LedgerTransaction> transactions = new ArrayList<LedgerTransaction>(1);
    if (claimStatus == OpeningBalanceClaimApplyStatusV1.POSTED) {
      if (transaction == null) {
        throw new IllegalStateException("POSTED opening balance requires a transaction");
      }
      transactions.add(mapTransaction(transaction));
    } else if (transaction != null) {
      throw new IllegalStateException("POSTED_ZERO opening balance cannot carry a transaction");
    }
    return new OpeningBalanceBootstrapResultV1(claimStatus, transactions, journalText);
  }

  private static LedgerTransaction mapTransaction(
      SxbOpeningBalanceBootstrapTransactionViewV1T transaction) {
    try {
      Money amount = Money.ofMinorUnits(transaction.getAmountMinorUnits());
      return new LedgerTransaction(
          requireText(transaction.getTransactionId(), "transactionId"),
          requireText(transaction.getAccountId(), "accountId"),
          requireText(transaction.getIdempotencyKey(), "idempotencyKey"),
          0L,
          LedgerTransactionKind.OPENING_BALANCE,
          LedgerStatus.COMMITTED,
          null,
          requireText(transaction.getSourceBusinessKey(), "sourceBusinessKey"),
          Arrays.asList(
              LedgerPosting.debit(AccountCode.CASH_FREE, amount),
              LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "opening balance transaction violates Java contract", failure);
    }
  }

  private static String diagnosticCode(ResponseEnvelopeV1T response) {
    String code = response.getDiagnosticCode();
    if (code == null || code.trim().isEmpty()) {
      throw new IllegalStateException("opening balance rejection has no diagnostic");
    }
    return code;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("opening balance bootstrap " + label + " is invalid");
    }
    return value;
  }
}
