/*
 * 测试职责：为离线 JVM 测试提供 ABI156 的冻结传输替身，覆盖账本、运行时配置与纯协议映射。
 * 边界：仅位于 test 源集，不进入生产 JAR；结算专项测试可显式覆盖 responder。
 */
package org.sectorbourse.contracts.ledger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbContractClosureComparePriceSampleRequestV1T;
import sxb.protocol.SxbContractClosureLedgerPostingCompareRequestV1T;
import sxb.protocol.SxbContractClosureLedgerPostingRequestV1T;
import sxb.protocol.SxbContractClosureLedgerPostingResponseV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionRequestV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionResponseV1T;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleLaneRequestV1T;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleRequestV1T;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleResponseV1T;
import sxb.protocol.SxbContractClosureMarketRuntimeConfigurationRequestV1T;
import sxb.protocol.SxbContractClosureMoneyRequestV1T;
import sxb.protocol.SxbContractClosureMoneyResponseV1T;
import sxb.protocol.SxbContractClosureRequestBodyV1KindV1;
import sxb.protocol.SxbContractClosureRequestBodyV1T;
import sxb.protocol.SxbContractClosureResponseBodyV1KindV1;
import sxb.protocol.SxbContractClosureResponseBodyV1T;
import sxb.protocol.SxbContractClosureScalarResponseV1T;
import sxb.protocol.SxbContractClosureSortIdentifiersRequestV1T;
import sxb.protocol.SxbContractClosureStringListResponseV1T;
import sxb.protocol.SxbContractClosureTerminalTradingSettingsRequestV1T;
import sxb.protocol.SxbOp156ProjectContractClosureRequestV1T;
import sxb.protocol.SxbOp156ProjectContractClosureResultV1T;

/** ABI156 离线测试路由器。 */
public final class ContractClosureTestTransportV1 {
  private static final String INVALID = "SXB-CONTRACT-CLOSURE-INVALID";
  private static final String MONEY_OVERFLOW = "SXB-CONTRACT-MONEY-OVERFLOW";
  private static volatile ContractClosureTransportV1.Call responder = defaultResponder();

  private ContractClosureTestTransportV1() {}

  /** 幂等绑定进程级测试路由。 */
  public static synchronized void bindDefault() {
    ContractClosureTransportV1.bind(ContractClosureTestTransportV1::route);
  }

  /** 在单个测试内覆盖 responder。 */
  public static void useResponder(ContractClosureTransportV1.Call replacement) {
    responder = Objects.requireNonNull(replacement, "replacement");
  }

  /** 恢复默认 responder；JUnit 扩展在每个测试后调用。 */
  public static void restoreDefault() {
    responder = defaultResponder();
  }

  private static ResponseEnvelopeV1T route(SxbOp156ProjectContractClosureRequestV1T request) {
    return responder.invoke(request);
  }

  private static ContractClosureTransportV1.Call defaultResponder() {
    return request -> {
      SxbContractClosureRequestBodyV1T action = request.getAction();
      if (action == null) {
        return invalid(INVALID);
      }
      try {
        switch (action.getKind()) {
          case SxbContractClosureRequestBodyV1KindV1.Money:
            return money(action.getMoneyRequest());
          case SxbContractClosureRequestBodyV1KindV1.LedgerPosting:
            return ledgerPosting(action.getLedgerPostingRequest());
          case SxbContractClosureRequestBodyV1KindV1.LedgerPostingCompare:
            return ledgerCompare(action.getLedgerPostingCompareRequest());
          case SxbContractClosureRequestBodyV1KindV1.LedgerTransaction:
            return ledgerTransaction(action.getLedgerTransactionRequest());
          case SxbContractClosureRequestBodyV1KindV1.MarketRuntimeConfiguration:
            return marketConfiguration(action.getMarketRuntimeConfigurationRequest());
          case SxbContractClosureRequestBodyV1KindV1.TerminalTradingSettings:
            return terminalSettings(action.getTerminalTradingSettingsRequest());
          case SxbContractClosureRequestBodyV1KindV1.MarketDayOpenBundle:
            return dayOpenBundle(action.getMarketDayOpenBundleRequest());
          case SxbContractClosureRequestBodyV1KindV1.ComparePriceSample:
            return comparePriceSample(action.getComparePriceSampleRequest());
          case SxbContractClosureRequestBodyV1KindV1.SortIdentifiers:
            return sortIdentifiers(action.getSortIdentifiersRequest());
          default:
            throw new IllegalStateException(
                "test responder required for ABI156 kind " + action.getKind());
        }
      } catch (ArithmeticException overflow) {
        return invalid(MONEY_OVERFLOW);
      } catch (RuntimeException invalid) {
        return invalid(INVALID);
      }
    };
  }

  private static ResponseEnvelopeV1T money(SxbContractClosureMoneyRequestV1T request) {
    long value;
    switch (Objects.requireNonNull(request.getOperation(), "operation")) {
      case "FROM_CREDITS":
        value = Math.multiplyExact(request.getCredits(), (long) Money.MONEY_SCALE);
        break;
      case "ADD":
        value = Math.addExact(request.getLeftMinorUnits(), request.getRightMinorUnits());
        break;
      case "SUBTRACT":
        value = Math.subtractExact(request.getLeftMinorUnits(), request.getRightMinorUnits());
        break;
      case "NEGATE":
        value = Math.negateExact(request.getLeftMinorUnits());
        break;
      case "ABSOLUTE":
        value = Math.abs(request.getLeftMinorUnits());
        if (request.getLeftMinorUnits() == Long.MIN_VALUE) {
          throw new ArithmeticException("absolute overflow");
        }
        break;
      case "MULTIPLY":
        value = Math.multiplyExact(request.getLeftMinorUnits(), request.getFactor());
        break;
      case "FORMAT":
        value = request.getLeftMinorUnits();
        break;
      default:
        throw new IllegalArgumentException("unknown money operation");
    }
    SxbContractClosureMoneyResponseV1T response = new SxbContractClosureMoneyResponseV1T();
    response.setMinorUnits(value);
    response.setText(formatMoney(value));
    return projected(
        SxbContractClosureResponseBodyV1KindV1.Money, body -> body.setMoneyResponse(response));
  }

  private static ResponseEnvelopeV1T ledgerPosting(
      SxbContractClosureLedgerPostingRequestV1T request) {
    LedgerRow row = LedgerRow.decode(request);
    row.validate();
    return projected(
        SxbContractClosureResponseBodyV1KindV1.LedgerPosting,
        body -> body.setLedgerPostingResponse(row.encode()));
  }

  private static ResponseEnvelopeV1T ledgerCompare(
      SxbContractClosureLedgerPostingCompareRequestV1T request) {
    LedgerRow left = LedgerRow.decode(Objects.requireNonNull(request.getLeft(), "left"));
    LedgerRow right = LedgerRow.decode(Objects.requireNonNull(request.getRight(), "right"));
    left.validate();
    right.validate();
    SxbContractClosureScalarResponseV1T response = new SxbContractClosureScalarResponseV1T();
    response.setValue(Integer.signum(left.compareTo(right)));
    return projected(
        SxbContractClosureResponseBodyV1KindV1.Scalar, body -> body.setScalarResponse(response));
  }

  private static ResponseEnvelopeV1T ledgerTransaction(
      SxbContractClosureLedgerTransactionRequestV1T request) {
    Objects.requireNonNull(request.getTransactionId(), "transactionId");
    Objects.requireNonNull(request.getAccountId(), "accountId");
    Objects.requireNonNull(request.getIdempotencyKey(), "idempotencyKey");
    requireIdentifier(request.getTransactionId(), "transactionId", 128);
    requireIdentifier(request.getAccountId(), "accountId", 64);
    requireIdentifier(request.getIdempotencyKey(), "idempotencyKey", 256);
    if (request.getTick() < 0L) {
      throw new IllegalArgumentException("tick");
    }
    requireIdentifier(request.getKind(), "kind", 64);
    LedgerTransactionKind.forName(request.getKind());
    LedgerStatus.forName(request.getStatus());
    optionalIdentifier(request.getSourceEventId(), "sourceEventId", 128);
    optionalIdentifier(request.getSourceBusinessKey(), "sourceBusinessKey", 256);
    String terminationHash = request.getTerminationBatchIdentityHash();
    optionalSha256(terminationHash, "terminationBatchIdentityHash");
    int version =
        request.getHasSettlementCashflowVersion() ? request.getSettlementCashflowVersion() : 0;
    if (version < 0 || (terminationHash == null) != (version == 0)) {
      throw new IllegalArgumentException("termination fence");
    }
    SxbContractClosureLedgerPostingRequestV1T[] source = request.getPostings();
    if (source == null || source.length < 2) {
      throw new IllegalArgumentException("postings");
    }
    List<LedgerRow> rows = new ArrayList<LedgerRow>(source.length);
    for (SxbContractClosureLedgerPostingRequestV1T posting : source) {
      LedgerRow row = LedgerRow.decode(Objects.requireNonNull(posting, "posting"));
      row.validate();
      rows.add(row);
    }
    Collections.sort(rows);
    for (int index = 1; index < rows.size(); index++) {
      if (rows.get(index - 1).equals(rows.get(index))) {
        throw new IllegalArgumentException("duplicate posting");
      }
    }
    long debit = 0L;
    long credit = 0L;
    for (LedgerRow row : rows) {
      debit = Math.addExact(debit, row.debit);
      credit = Math.addExact(credit, row.credit);
    }
    if (debit != credit) {
      throw new IllegalArgumentException("unbalanced");
    }
    boolean transactionHasHash = terminationHash != null;
    if (LedgerTransactionKind.forName(request.getKind())
            == LedgerTransactionKind.TERMINATION_SETTLEMENT
        && !transactionHasHash) {
      throw new IllegalArgumentException("termination fence missing");
    }
    for (LedgerRow row : rows) {
      if ((row.terminationHash != null) != transactionHasHash
          || (transactionHasHash
              && (!row.terminationHash.equals(terminationHash) || row.version != version))) {
        throw new IllegalArgumentException("posting fence");
      }
    }
    if (transactionHasHash) {
      String expected = "sector_bourse.termination-batch/" + terminationHash + "/v" + version;
      if (!expected.equals(request.getSourceBusinessKey())) {
        throw new IllegalArgumentException("source business key");
      }
    }
    SxbContractClosureLedgerPostingResponseV1T[] encoded =
        new SxbContractClosureLedgerPostingResponseV1T[rows.size()];
    for (int index = 0; index < rows.size(); index++) {
      encoded[index] = rows.get(index).encode();
    }
    SxbContractClosureLedgerTransactionResponseV1T response =
        new SxbContractClosureLedgerTransactionResponseV1T();
    response.setPostings(encoded);
    return projected(
        SxbContractClosureResponseBodyV1KindV1.LedgerTransaction,
        body -> body.setLedgerTransactionResponse(response));
  }

  private static ResponseEnvelopeV1T marketConfiguration(
      SxbContractClosureMarketRuntimeConfigurationRequestV1T request) {
    requireIdentifier(request.getPrimaryInstrumentId(), "primaryInstrumentId", 128);
    if (request.getMaximumInstrumentCount() < 0L
        || request.getMaximumInstrumentCount() > 0xffff_ffffL) {
      throw new IllegalArgumentException("maximumInstrumentCount");
    }
    String hash =
        sha256(
            "SECTOR_BOURSE_MARKET_RUNTIME_CONFIGURATION_V1",
            "1",
            request.getPrimaryInstrumentId(),
            Boolean.toString(request.getMultiInstrumentEnabled()),
            Long.toString(request.getMaximumInstrumentCount()),
            Boolean.toString(request.getSynchronizedClockRequired()),
            Boolean.toString(request.getDynamicInstrumentRegistrationEnabled()));
    return hash(hash);
  }

  private static ResponseEnvelopeV1T terminalSettings(
      SxbContractClosureTerminalTradingSettingsRequestV1T request) {
    if (request.getWalletDepositCredits() < 1L
        || request.getWalletDepositCredits() > Money.MAX_WHOLE_CREDITS
        || request.getWalletWithdrawalCredits() < 1L
        || request.getWalletWithdrawalCredits() > Money.MAX_WHOLE_CREDITS
        || request.getPrimaryOrderQuantity() < 1L
        || request.getPrimaryOrderQuantity() > TerminalTradingSettingsV1.MAX_ORDER_QUANTITY
        || request.getSecondaryOrderQuantity() < 1L
        || request.getSecondaryOrderQuantity() > TerminalTradingSettingsV1.MAX_ORDER_QUANTITY
        // 离线传输替身必须复用生产杠杆边界常量；这里曾硬编码 2..10，导致权限上限放宽到
        // 10x 后纯 Java 测试仍把合法请求判成 INVALID_INPUT，制造与真实 Rust 内核不一致的假失败。
        || request.getMaximumMarginLeverageHalfUnits() < MarginLeverageV1.MIN_HALF_UNITS
        || request.getMaximumMarginLeverageHalfUnits() > MarginLeverageV1.MAX_HALF_UNITS
        || !("DAY".equals(request.getDefaultTimeInForce())
            || "GTC".equals(request.getDefaultTimeInForce()))
        || request.getStopTriggerDiscountMinorUnits() <= 0L
        || request.getStopTriggerDiscountMinorUnits() >= 100_000_000L
        || request.getStopProtectionMinorUnits() < 0L
        || request.getStopProtectionMinorUnits() > 100_000_000L) {
      throw new IllegalArgumentException("terminal settings");
    }
    return hash(
        sha256(
            "SECTOR_BOURSE_TERMINAL_TRADING_SETTINGS_V1",
            Long.toString(request.getWalletDepositCredits()),
            Long.toString(request.getWalletWithdrawalCredits()),
            Long.toString(request.getPrimaryOrderQuantity()),
            Long.toString(request.getSecondaryOrderQuantity()),
            Boolean.toString(request.getMarginLongEnabled()),
            Boolean.toString(request.getShortSellingEnabled()),
            Long.toString(request.getMaximumMarginLeverageHalfUnits()),
            request.getDefaultTimeInForce(),
            Long.toString(request.getStopTriggerDiscountMinorUnits()),
            Long.toString(request.getStopProtectionMinorUnits())));
  }

  private static ResponseEnvelopeV1T dayOpenBundle(
      SxbContractClosureMarketDayOpenBundleRequestV1T request) {
    if (request.getDayId() < 0L || request.getLanes() == null || request.getLanes().length == 0) {
      throw new IllegalArgumentException("bundle");
    }
    Map<String, SxbContractClosureMarketDayOpenBundleLaneRequestV1T> ordered =
        new TreeMap<String, SxbContractClosureMarketDayOpenBundleLaneRequestV1T>();
    String generation = null;
    for (SxbContractClosureMarketDayOpenBundleLaneRequestV1T lane : request.getLanes()) {
      Objects.requireNonNull(lane, "lane");
      requireIdentifier(lane.getInstrumentId(), "instrumentId", 128);
      requireIdentifier(lane.getGenerationId(), "generationId", 64);
      requireSha256(lane.getSnapshotHash(), "snapshotHash");
      requireSha256(lane.getDayStateHash(), "dayStateHash");
      requireSha256(lane.getImpactStateHash(), "impactStateHash");
      if (!lane.getInstrumentId().equals(lane.getSnapshotInstrumentId())
          || !lane.getInstrumentId().equals(lane.getDayStateInstrumentId())
          || lane.getSnapshotDayId() != request.getDayId()
          || lane.getDayStateDayId() != request.getDayId()
          || lane.getSnapshotTick() != 0L
          || lane.getDayStateTickCursor() != 0L
          || lane.getSnapshotDailyPlayerConsumedUnits() != 0L
          || lane.getDayStateDailyPlayerConsumedUnits() != 0L
          || lane.getExecutablePriceRaw() <= 0L
          || lane.getExecutablePriceRaw() > 1_000_000_000_000L) {
        throw new IllegalArgumentException("lane");
      }
      if (lane.getDayStateTickConsumedUnits() != null) {
        for (long units : lane.getDayStateTickConsumedUnits()) {
          if (units != 0L) {
            throw new IllegalArgumentException("consumed");
          }
        }
      }
      if (generation == null) {
        generation = lane.getGenerationId();
      } else if (!generation.equals(lane.getGenerationId())) {
        throw new IllegalArgumentException("generation");
      }
      if (ordered.put(lane.getInstrumentId(), lane) != null) {
        throw new IllegalArgumentException("duplicate lane");
      }
    }
    List<String> fields = new ArrayList<String>();
    fields.add(Long.toString(request.getDayId()));
    fields.add(Integer.toString(ordered.size()));
    for (Map.Entry<String, SxbContractClosureMarketDayOpenBundleLaneRequestV1T> entry :
        ordered.entrySet()) {
      SxbContractClosureMarketDayOpenBundleLaneRequestV1T lane = entry.getValue();
      fields.add(entry.getKey());
      fields.add(lane.getSnapshotHash());
      fields.add(lane.getDayStateHash());
      fields.add(lane.getImpactStateHash());
      fields.add(lane.getInstrumentStatus());
      fields.add(lane.getAvailability());
      fields.add(Long.toString(lane.getExecutablePriceRaw()));
    }
    SxbContractClosureMarketDayOpenBundleResponseV1T response =
        new SxbContractClosureMarketDayOpenBundleResponseV1T();
    response.setInstrumentIds(ordered.keySet().toArray(new String[ordered.size()]));
    response.setBundleHash(
        sha256(
            "SECTOR_BOURSE_MARKET_DAY_OPEN_BUNDLE_V1", fields.toArray(new String[fields.size()])));
    return projected(
        SxbContractClosureResponseBodyV1KindV1.MarketDayOpenBundle,
        body -> body.setMarketDayOpenBundleResponse(response));
  }

  private static ResponseEnvelopeV1T comparePriceSample(
      SxbContractClosureComparePriceSampleRequestV1T request) {
    int order =
        request.getLeftDayId() != request.getRightDayId()
            ? Long.compare(request.getLeftDayId(), request.getRightDayId())
            : Long.compare(request.getLeftTick(), request.getRightTick());
    SxbContractClosureScalarResponseV1T response = new SxbContractClosureScalarResponseV1T();
    response.setValue(Integer.signum(order));
    return projected(
        SxbContractClosureResponseBodyV1KindV1.Scalar, body -> body.setScalarResponse(response));
  }

  private static ResponseEnvelopeV1T sortIdentifiers(
      SxbContractClosureSortIdentifiersRequestV1T request) {
    String[] identifiers = Objects.requireNonNull(request.getIdentifiers(), "identifiers");
    List<String> sorted = new ArrayList<String>(identifiers.length);
    for (String value : identifiers) {
      requireIdentifier(value, "identifier", 128);
      sorted.add(value);
    }
    Collections.sort(sorted);
    for (int index = 1; index < sorted.size(); index++) {
      if (sorted.get(index - 1).equals(sorted.get(index))) {
        throw new IllegalArgumentException("duplicate identifier");
      }
    }
    SxbContractClosureStringListResponseV1T response =
        new SxbContractClosureStringListResponseV1T();
    response.setValues(sorted.toArray(new String[sorted.size()]));
    return projected(
        SxbContractClosureResponseBodyV1KindV1.StringList,
        body -> body.setStringListResponse(response));
  }

  private static ResponseEnvelopeV1T hash(String value) {
    sxb.protocol.SxbContractClosureHashResponseV1T response =
        new sxb.protocol.SxbContractClosureHashResponseV1T();
    response.setValue(value);
    return projected(
        SxbContractClosureResponseBodyV1KindV1.Hash, body -> body.setHashResponse(response));
  }

  private static ResponseEnvelopeV1T projected(
      int kind, java.util.function.Consumer<SxbContractClosureResponseBodyV1T> setter) {
    SxbContractClosureResponseBodyV1T body = new SxbContractClosureResponseBodyV1T();
    body.setKind(kind);
    setter.accept(body);
    SxbOp156ProjectContractClosureResultV1T result = new SxbOp156ProjectContractClosureResultV1T();
    result.setResult(body);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_CONTRACT_CLOSURE, LiveStatus.PROJECTED, null, result);
  }

  private static ResponseEnvelopeV1T invalid(String diagnosticCode) {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_CONTRACT_CLOSURE,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp156ProjectContractClosureResultV1T());
    response.setDiagnosticCode(diagnosticCode);
    return response;
  }

  private static void requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label);
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label);
      }
    }
  }

  private static void optionalIdentifier(String value, String label, int maximumLength) {
    if (value != null) {
      requireIdentifier(value, label, maximumLength);
    }
  }

  private static void requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label);
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(label);
      }
    }
  }

  private static void optionalSha256(String value, String label) {
    if (value != null) {
      requireSha256(value, label);
    }
  }

  private static String formatMoney(long minorUnits) {
    java.math.BigInteger absolute = java.math.BigInteger.valueOf(minorUnits).abs();
    java.math.BigInteger whole = absolute.divide(java.math.BigInteger.valueOf(10_000L));
    java.math.BigInteger fraction = absolute.remainder(java.math.BigInteger.valueOf(10_000L));
    return (minorUnits < 0L ? "-" : "")
        + whole
        + "."
        + String.format(java.util.Locale.ROOT, "%04d", fraction.intValue());
  }

  private static String sha256(String domain, String... values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, domain);
      for (String value : values) {
        update(digest, value);
      }
      byte[] encoded = digest.digest();
      StringBuilder output = new StringBuilder(encoded.length * 2);
      for (byte value : encoded) {
        output.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
      }
      return output.toString();
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private enum LedgerTransactionKind {
    OPENING_BALANCE,
    DEPOSIT,
    WITHDRAWAL,
    CASH_RECLASSIFICATION,
    ORDER_RESERVATION,
    TRADE_SETTLEMENT,
    FEE,
    INTEREST_ACCRUAL,
    BORROW_FEE_ACCRUAL,
    FINANCING_FEE_ACCRUAL,
    DIVIDEND_ACCRUAL,
    DIVIDEND_PAYMENT,
    DEBT_REPAYMENT,
    LOAN_REPAYMENT,
    OBLIGATION_PAYMENT,
    LIQUIDATION,
    TERMINATION_SETTLEMENT,
    ROUNDING_ADJUSTMENT,
    REVERSAL,
    LEGACY_MIGRATION,
    GAP_SETTLEMENT;

    static LedgerTransactionKind forName(String value) {
      return valueOf(value);
    }
  }

  private enum LedgerStatus {
    PREPARED,
    COMMITTED,
    REVERSED;

    static LedgerStatus forName(String value) {
      return valueOf(value);
    }
  }

  private static final class LedgerRow implements Comparable<LedgerRow> {
    private final AccountCode accountCode;
    private final long debit;
    private final long credit;
    private final String instrumentId;
    private final long quantity;
    private final boolean hasQuantity;
    private final String terminationHash;
    private final int version;
    private final boolean hasVersion;
    private final String memoKey;

    private LedgerRow(
        AccountCode accountCode,
        long debit,
        long credit,
        String instrumentId,
        long quantity,
        boolean hasQuantity,
        String terminationHash,
        int version,
        boolean hasVersion,
        String memoKey) {
      this.accountCode = accountCode;
      this.debit = debit;
      this.credit = credit;
      this.instrumentId = instrumentId;
      this.quantity = quantity;
      this.hasQuantity = hasQuantity;
      this.terminationHash = terminationHash;
      this.version = version;
      this.hasVersion = hasVersion;
      this.memoKey = memoKey;
    }

    static LedgerRow decode(SxbContractClosureLedgerPostingRequestV1T request) {
      return new LedgerRow(
          AccountCode.valueOf(Objects.requireNonNull(request.getAccountCode(), "accountCode")),
          request.getDebitMinorUnits(),
          request.getCreditMinorUnits(),
          request.getInstrumentId(),
          request.getHasQuantity() ? request.getQuantity() : 0L,
          request.getHasQuantity(),
          request.getTerminationBatchIdentityHash(),
          request.getHasSettlementCashflowVersion() ? request.getSettlementCashflowVersion() : 0,
          request.getHasSettlementCashflowVersion(),
          request.getMemoKey());
    }

    void validate() {
      if (accountCode == AccountCode.CASH_CONTROL
          || debit < 0L
          || credit < 0L
          || (debit > 0L) == (credit > 0L)) {
        throw new IllegalArgumentException("posting amounts");
      }
      optionalIdentifier(instrumentId, "instrumentId", 128);
      if (hasQuantity && quantity <= 0L) {
        throw new IllegalArgumentException("quantity");
      }
      if (hasQuantity && instrumentId == null) {
        throw new IllegalArgumentException("quantity instrument");
      }
      optionalSha256(terminationHash, "terminationHash");
      if (hasVersion && version <= 0) {
        throw new IllegalArgumentException("version");
      }
      if ((terminationHash != null) != hasVersion) {
        throw new IllegalArgumentException("audit fence");
      }
      optionalIdentifier(memoKey, "memoKey", 128);
    }

    SxbContractClosureLedgerPostingResponseV1T encode() {
      SxbContractClosureLedgerPostingResponseV1T response =
          new SxbContractClosureLedgerPostingResponseV1T();
      response.setAccountCode(accountCode.name());
      response.setDebitMinorUnits(debit);
      response.setCreditMinorUnits(credit);
      response.setInstrumentId(instrumentId);
      response.setHasQuantity(hasQuantity);
      response.setQuantity(quantity);
      response.setTerminationBatchIdentityHash(terminationHash);
      response.setHasSettlementCashflowVersion(hasVersion);
      response.setSettlementCashflowVersion(version);
      response.setMemoKey(memoKey);
      return response;
    }

    @Override
    public int compareTo(LedgerRow other) {
      int comparison = Integer.compare(accountCode.ordinal(), other.accountCode.ordinal());
      if (comparison != 0) {
        return comparison;
      }
      comparison = Long.compare(debit, other.debit);
      if (comparison != 0) {
        return comparison;
      }
      comparison = Long.compare(credit, other.credit);
      if (comparison != 0) {
        return comparison;
      }
      comparison = compareOptional(instrumentId, other.instrumentId);
      if (comparison != 0) {
        return comparison;
      }
      comparison = Long.compare(quantity, other.quantity);
      if (comparison != 0) {
        return comparison;
      }
      comparison = compareOptional(terminationHash, other.terminationHash);
      if (comparison != 0) {
        return comparison;
      }
      comparison = Integer.compare(version, other.version);
      if (comparison != 0) {
        return comparison;
      }
      return compareOptional(memoKey, other.memoKey);
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof LedgerRow && compareTo((LedgerRow) other) == 0;
    }

    @Override
    public int hashCode() {
      return Objects.hash(
          accountCode, debit, credit, instrumentId, quantity, terminationHash, version, memoKey);
    }

    private static int compareOptional(String left, String right) {
      if (left == null) {
        return right == null ? 0 : -1;
      }
      return right == null ? 1 : left.compareTo(right);
    }
  }
}
