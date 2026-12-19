/*
 * 职责：把已观测游戏钱包编码为 ABI94 请求，并严格还原期初交易与组合 journal。
 * 边界：不生成 claim/intent/交易身份/分录或 journal；只做可用性前置校验、协议和 DTO 映射。
 * 失败语义：钱包不可用、Rust 拒绝、未知字段、类型错误或状态闭合失败时 fail closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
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

/** 期初余额 bootstrap 的 Starsector Rust ABI94 端口。 */
public final class StarsectorOpeningBalanceBootstrapPortV1
    implements OpeningBalanceBootstrapPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "result")));
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(Arrays.asList("claimStatus", "transaction", "journalText")));
  private static final Set<String> TRANSACTION_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "transactionId",
                  "accountId",
                  "idempotencyKey",
                  "amountMinorUnits",
                  "sourceBusinessKey")));

  /** 生产单例。 */
  public static final StarsectorOpeningBalanceBootstrapPortV1 INSTANCE =
      new StarsectorOpeningBalanceBootstrapPortV1(
          SectorBourseNativeBridge::prepareOpeningBalanceBootstrap);

  private final UnaryOperator<String> nativeCall;

  StarsectorOpeningBalanceBootstrapPortV1(UnaryOperator<String> nativeCall) {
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
    String request;
    try {
      Map<String, Object> values = new LinkedHashMap<String, Object>();
      values.put("lineageId", lineageId);
      values.put("openingBasisId", openingBasisId);
      values.put("accountId", accountId);
      values.put("walletMinorUnits", Long.valueOf(wallet.requireMinorUnits()));
      values.put("sourceEvidenceHash", wallet.sourceHash());
      values.put("gameDay", Long.valueOf(wallet.gameDay().getAsLong()));
      request = LiveRuntimeJsonWriteV1.write(values);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("opening balance request encoding failed", failure);
    }
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("opening balance bootstrap native call failed", failure);
    }
    return parseResponse(response);
  }

  static OpeningBalanceBootstrapResultV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("opening balance bootstrap response is null");
    }
    final Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "opening balance bootstrap response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException(
          "opening balance bootstrap response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("opening balance bootstrap schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object resultValue = root.get("result");
    if ("INVALID_INPUT".equals(status)) {
      if (resultValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("opening balance bootstrap failure payload is not closed");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PREPARED".equals(status) || diagnostic != null || !(resultValue instanceof Map)) {
      throw new IllegalStateException("opening balance bootstrap success payload is invalid");
    }
    return parseResult((Map<?, ?>) resultValue);
  }

  private static OpeningBalanceBootstrapResultV1 parseResult(Map<?, ?> result) {
    if (!result.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("opening balance bootstrap result fields are not canonical");
    }
    String statusText = requireText(result.get("claimStatus"), "claimStatus");
    OpeningBalanceClaimApplyStatusV1 claimStatus;
    if ("POSTED".equals(statusText)) {
      claimStatus = OpeningBalanceClaimApplyStatusV1.POSTED;
    } else if ("POSTED_ZERO".equals(statusText)) {
      claimStatus = OpeningBalanceClaimApplyStatusV1.POSTED_ZERO;
    } else {
      throw new IllegalStateException("opening balance claim status is unsupported");
    }
    String journalText = requireText(result.get("journalText"), "journalText");
    Object transactionValue = result.get("transaction");
    List<LedgerTransaction> transactions = new ArrayList<LedgerTransaction>(1);
    if (claimStatus == OpeningBalanceClaimApplyStatusV1.POSTED) {
      if (!(transactionValue instanceof Map)) {
        throw new IllegalStateException("POSTED opening balance requires a transaction");
      }
      transactions.add(parseTransaction((Map<?, ?>) transactionValue));
    } else if (transactionValue != null) {
      throw new IllegalStateException("POSTED_ZERO opening balance cannot carry a transaction");
    }
    return new OpeningBalanceBootstrapResultV1(claimStatus, transactions, journalText);
  }

  private static LedgerTransaction parseTransaction(Map<?, ?> transaction) {
    if (!transaction.keySet().equals(TRANSACTION_FIELDS)) {
      throw new IllegalStateException("opening balance transaction fields are not canonical");
    }
    try {
      Money amount =
          Money.ofMinorUnits(requireLong(transaction.get("amountMinorUnits"), "amountMinorUnits"));
      return new LedgerTransaction(
          requireText(transaction.get("transactionId"), "transactionId"),
          requireText(transaction.get("accountId"), "accountId"),
          requireText(transaction.get("idempotencyKey"), "idempotencyKey"),
          0L,
          LedgerTransactionKind.OPENING_BALANCE,
          LedgerStatus.COMMITTED,
          null,
          requireText(transaction.get("sourceBusinessKey"), "sourceBusinessKey"),
          Arrays.asList(
              LedgerPosting.debit(AccountCode.CASH_FREE, amount),
              LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
    } catch (IllegalArgumentException | ArithmeticException failure) {
      throw new IllegalStateException(
          "opening balance transaction violates Java contract", failure);
    }
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("opening balance bootstrap " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("opening balance bootstrap " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }
}
