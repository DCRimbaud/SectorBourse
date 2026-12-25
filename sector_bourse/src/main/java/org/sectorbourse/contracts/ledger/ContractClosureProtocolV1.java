/*
 * 职责：构造 ABI156 typed 请求并校验统一响应封装，供运行时、结算与账本薄 DTO 复用。
 * 边界：只做生成式字段传输和稳定错误映射，不执行公式、哈希、排序或领域校验。
 */
package org.sectorbourse.contracts.ledger;

import java.util.List;
import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbContractClosureLedgerPostingRequestV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionRequestV1T;
import sxb.protocol.SxbContractClosureRequestBodyV1T;
import sxb.protocol.SxbOp156ProjectContractClosureRequestV1T;
import sxb.protocol.SxbOp156ProjectContractClosureResultV1T;

/** ABI156 契约闭包投影的公共协议适配。 */
public final class ContractClosureProtocolV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final String MONEY_OVERFLOW = "SXB-CONTRACT-MONEY-OVERFLOW";

  private ContractClosureProtocolV1() {}

  /** 调用 Rust 并提供已校验的响应 body。 */
  public static sxb.protocol.SxbContractClosureResponseBodyV1T invoke(
      SxbContractClosureRequestBodyV1T action) {
    SxbOp156ProjectContractClosureRequestV1T request =
        new SxbOp156ProjectContractClosureRequestV1T();
    request.setSchemaVersion(SCHEMA_VERSION);
    request.setAction(Objects.requireNonNull(action, "action"));
    ResponseEnvelopeV1T response = ContractClosureTransportV1.invoke(request);
    if (response == null) {
      throw new IllegalStateException("contract closure response is missing");
    }
    int status = response.getStatus();
    if (status == LiveStatus.INVALID_INPUT) {
      String diagnostic = Objects.toString(response.getDiagnosticCode(), "SXB-CONTRACT-INVALID");
      if (MONEY_OVERFLOW.equals(diagnostic)) {
        throw new ArithmeticException(diagnostic);
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (status != LiveStatus.PROJECTED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException(
          "contract closure returned unexpected status "
              + LiveStatus.name(status)
              + ": "
              + Objects.toString(response.getDiagnosticCode(), ""));
    }
    SxbOp156ProjectContractClosureResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp156(response);
    if (result.getResult() == null) {
      throw new IllegalStateException("contract closure result body is missing");
    }
    return result.getResult();
  }

  /** 将账本分录映射为 ABI156 生成请求。 */
  public static SxbContractClosureLedgerPostingRequestV1T encodeLedgerPosting(
      LedgerPosting posting) {
    Objects.requireNonNull(posting, "posting");
    SxbContractClosureLedgerPostingRequestV1T request =
        new SxbContractClosureLedgerPostingRequestV1T();
    request.setAccountCode(posting.accountCode().name());
    request.setDebitMinorUnits(posting.debit().minorUnits());
    request.setCreditMinorUnits(posting.credit().minorUnits());
    request.setInstrumentId(posting.instrumentId().orElse(null));
    boolean hasQuantity = posting.quantity().isPresent();
    request.setHasQuantity(hasQuantity);
    request.setQuantity(hasQuantity ? posting.quantity().getAsLong() : 0L);
    request.setTerminationBatchIdentityHash(posting.terminationBatchIdentityHash().orElse(null));
    boolean hasVersion = posting.settlementCashflowVersion().isPresent();
    request.setHasSettlementCashflowVersion(hasVersion);
    request.setSettlementCashflowVersion(
        hasVersion ? posting.settlementCashflowVersion().getAsInt() : 0);
    request.setMemoKey(posting.memoKey().orElse(null));
    return request;
  }

  /** 将账本交易映射为 ABI156 生成请求。 */
  public static SxbContractClosureLedgerTransactionRequestV1T encodeLedgerTransaction(
      LedgerTransaction transaction) {
    Objects.requireNonNull(transaction, "transaction");
    SxbContractClosureLedgerTransactionRequestV1T request =
        new SxbContractClosureLedgerTransactionRequestV1T();
    request.setTransactionId(transaction.transactionId());
    request.setAccountId(transaction.accountId());
    request.setIdempotencyKey(transaction.idempotencyKey());
    request.setTick(transaction.tick());
    request.setKind(transaction.kind().name());
    request.setStatus(transaction.status().name());
    request.setSourceEventId(transaction.sourceEventId().orElse(null));
    request.setSourceBusinessKey(transaction.sourceBusinessKey().orElse(null));
    request.setTerminationBatchIdentityHash(
        transaction.terminationBatchIdentityHash().orElse(null));
    boolean hasVersion = transaction.settlementCashflowVersion().isPresent();
    request.setHasSettlementCashflowVersion(hasVersion);
    request.setSettlementCashflowVersion(
        hasVersion ? transaction.settlementCashflowVersion().getAsInt() : 0);
    List<LedgerPosting> postings = transaction.postings();
    SxbContractClosureLedgerPostingRequestV1T[] encoded =
        new SxbContractClosureLedgerPostingRequestV1T[postings.size()];
    for (int index = 0; index < postings.size(); index++) {
      encoded[index] = encodeLedgerPosting(postings.get(index));
    }
    request.setPostings(encoded);
    return request;
  }
}
