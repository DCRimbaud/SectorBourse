/*
 * 职责：把账本不可变值对象映射为 ABI156 生成请求并取回 Rust 规范化结果。
 * 边界：只搬运字段和转换枚举/数值包装，不实现金额公式、分录校验或规范排序。
 */
package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import java.util.function.Consumer;
import sxb.protocol.SxbContractClosureLedgerPostingCompareRequestV1T;
import sxb.protocol.SxbContractClosureLedgerPostingRequestV1T;
import sxb.protocol.SxbContractClosureLedgerPostingResponseV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionRequestV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionResponseV1T;
import sxb.protocol.SxbContractClosureMoneyRequestV1T;
import sxb.protocol.SxbContractClosureMoneyResponseV1T;
import sxb.protocol.SxbContractClosureRequestBodyV1KindV1;
import sxb.protocol.SxbContractClosureRequestBodyV1T;
import sxb.protocol.SxbContractClosureResponseBodyV1KindV1;
import sxb.protocol.SxbContractClosureResponseBodyV1T;
import sxb.protocol.SxbContractClosureScalarResponseV1T;

/** 账本 ABI156 的包内生成式映射。 */
final class LedgerContractProtocolV1 {
  private LedgerContractProtocolV1() {}

  static SxbContractClosureMoneyResponseV1T money(
      String operation, long leftMinorUnits, long rightMinorUnits, long credits, long factor) {
    SxbContractClosureMoneyRequestV1T request = new SxbContractClosureMoneyRequestV1T();
    request.setOperation(Objects.requireNonNull(operation, "operation"));
    request.setLeftMinorUnits(leftMinorUnits);
    request.setRightMinorUnits(rightMinorUnits);
    request.setCredits(credits);
    request.setFactor(factor);
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.Money, action -> action.setMoneyRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.Money).getMoneyResponse();
  }

  static SxbContractClosureLedgerPostingResponseV1T posting(
      SxbContractClosureLedgerPostingRequestV1T request) {
    Objects.requireNonNull(request, "request");
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.LedgerPosting,
            action -> action.setLedgerPostingRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.LedgerPosting)
        .getLedgerPostingResponse();
  }

  static int compare(
      SxbContractClosureLedgerPostingRequestV1T left,
      SxbContractClosureLedgerPostingRequestV1T right) {
    SxbContractClosureLedgerPostingCompareRequestV1T request =
        new SxbContractClosureLedgerPostingCompareRequestV1T();
    request.setLeft(Objects.requireNonNull(left, "left"));
    request.setRight(Objects.requireNonNull(right, "right"));
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.LedgerPostingCompare,
            action -> action.setLedgerPostingCompareRequest(request));
    SxbContractClosureScalarResponseV1T response =
        requireKind(body, SxbContractClosureResponseBodyV1KindV1.Scalar).getScalarResponse();
    return Math.toIntExact(response.getValue());
  }

  static SxbContractClosureLedgerTransactionResponseV1T transaction(
      SxbContractClosureLedgerTransactionRequestV1T request) {
    Objects.requireNonNull(request, "request");
    SxbContractClosureResponseBodyV1T body =
        invoke(
            SxbContractClosureRequestBodyV1KindV1.LedgerTransaction,
            action -> action.setLedgerTransactionRequest(request));
    return requireKind(body, SxbContractClosureResponseBodyV1KindV1.LedgerTransaction)
        .getLedgerTransactionResponse();
  }

  static SxbContractClosureLedgerPostingRequestV1T wire(LedgerPosting posting) {
    return ContractClosureProtocolV1.encodeLedgerPosting(posting);
  }

  private static SxbContractClosureResponseBodyV1T invoke(
      int kind, Consumer<SxbContractClosureRequestBodyV1T> setter) {
    SxbContractClosureRequestBodyV1T action = new SxbContractClosureRequestBodyV1T();
    action.setKind(kind);
    setter.accept(action);
    return ContractClosureProtocolV1.invoke(action);
  }

  private static SxbContractClosureResponseBodyV1T requireKind(
      SxbContractClosureResponseBodyV1T body, int expectedKind) {
    if (body.getKind() != expectedKind) {
      throw new IllegalStateException(
          "contract closure returned unexpected body kind " + body.getKind());
    }
    return body;
  }
}
