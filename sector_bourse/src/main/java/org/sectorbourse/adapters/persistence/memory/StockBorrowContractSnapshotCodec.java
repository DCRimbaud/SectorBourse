/*
 * 职责：严格验证 Rust 借券合同 canonical snapshot。
 * 边界：只读验证身份、数量、费率、召回/BUY_IN 证据、日费、归还记录和状态哈希，不建立借券权威。
 * 失败语义：非 ASCII、非 canonical、未知/缺失字段、金额闭包或状态哈希不一致均拒绝。
 * 最近修改：2026-12-19 15:26:51 +08:00
 */
package org.sectorbourse.adapters.persistence.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Rust 借券合同 canonical snapshot 的只读验证器。 */
public final class StockBorrowContractSnapshotCodec {
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys("schemaVersion", "contract", "stateHash");
  private static final Set<String> CONTRACT_KEYS =
      CanonicalSnapshotJson.keys(
          "schemaVersion",
          "borrowId",
          "accountId",
          "instrumentId",
          "lenderPoolId",
          "originalQuantityUnits",
          "remainingQuantityUnits",
          "dailyFeeRateBps",
          "openedTick",
          "recallEligibleTick",
          "recallTick",
          "buyInDeadlineTick",
          "buyInTick",
          "buyInEvidenceHash",
          "status",
          "closedTick",
          "accruals",
          "totalAccruedFeeMinorUnits",
          "lastAccrualDay",
          "lastCloseTick",
          "closeRecords");
  private static final Set<String> ACCRUAL_KEYS =
      CanonicalSnapshotJson.keys(
          "gameDay", "quantityUnits", "riskMarkRaw", "dailyFeeRateBps", "feeMinorUnits");
  private static final Set<String> CLOSE_KEYS =
      CanonicalSnapshotJson.keys(
          "closeId",
          "closeTick",
          "quantityUnits",
          "status",
          "remainingQuantityUnits",
          "contractStatus");

  private StockBorrowContractSnapshotCodec() {}

  /**
   * 验证一份借券合同快照。
   *
   * @param source Rust 规范快照 JSON
   * @return 已验证的合同身份和状态哈希
   */
  public static ValidatedSnapshotV1 validate(String source) {
    if (source == null) {
      throw new NullPointerException("source");
    }
    requireCanonicalAscii(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "stock borrow contract snapshot");
    if (CanonicalSnapshotJson.requireInt(root.get("schemaVersion"), "schemaVersion") != 1) {
      throw new IllegalArgumentException("stock borrow contract schemaVersion mismatch");
    }
    Map<String, Object> contract =
        CanonicalSnapshotJson.requireObject(root.get("contract"), "contract");
    CanonicalSnapshotJson.requireExactKeys(contract, CONTRACT_KEYS, "stock borrow contract");
    if (CanonicalSnapshotJson.requireInt(contract.get("schemaVersion"), "contract.schemaVersion")
        != 1) {
      throw new IllegalArgumentException("stock borrow contract inner schemaVersion mismatch");
    }
    String borrowId = requireIdentifier(contract.get("borrowId"), "borrowId", 128);
    String accountId = requireIdentifier(contract.get("accountId"), "accountId", 64);
    String instrumentId = requireIdentifier(contract.get("instrumentId"), "instrumentId", 128);
    String lenderPoolId = requireIdentifier(contract.get("lenderPoolId"), "lenderPoolId", 128);
    long original =
        CanonicalSnapshotJson.requireLong(
            contract.get("originalQuantityUnits"), "originalQuantityUnits");
    long remaining =
        CanonicalSnapshotJson.requireLong(
            contract.get("remainingQuantityUnits"), "remainingQuantityUnits");
    long dailyFee =
        CanonicalSnapshotJson.requireLong(contract.get("dailyFeeRateBps"), "dailyFeeRateBps");
    long openedTick = CanonicalSnapshotJson.requireLong(contract.get("openedTick"), "openedTick");
    long recallEligibleTick =
        CanonicalSnapshotJson.requireLong(contract.get("recallEligibleTick"), "recallEligibleTick");
    String status = CanonicalSnapshotJson.requireString(contract.get("status"), "status");
    if (original <= 0
        || remaining < 0
        || remaining > original
        || dailyFee < 0
        || openedTick < 0
        || recallEligibleTick < openedTick
        || !isContractStatus(status)
        || (("CLOSED".equals(status)) != (remaining == 0L))) {
      throw new IllegalArgumentException("stock borrow contract fields are invalid");
    }
    validateOptionalTick(contract.get("recallTick"), "recallTick", openedTick);
    validateOptionalTick(contract.get("buyInDeadlineTick"), "buyInDeadlineTick", openedTick);
    validateOptionalTick(contract.get("buyInTick"), "buyInTick", openedTick);
    String evidence =
        CanonicalSnapshotJson.optionalString(
            contract.get("buyInEvidenceHash"), "buyInEvidenceHash");
    if (evidence != null && !isLowerHex64(evidence)) {
      throw new IllegalArgumentException("buyInEvidenceHash must be lower-case SHA-256");
    }
    List<Object> accruals =
        CanonicalSnapshotJson.requireArray(contract.get("accruals"), "accruals");
    long previousDay = -1L;
    long accruedTotal = 0L;
    for (Object value : accruals) {
      Map<String, Object> accrual = CanonicalSnapshotJson.requireObject(value, "borrow accrual");
      CanonicalSnapshotJson.requireExactKeys(accrual, ACCRUAL_KEYS, "borrow accrual");
      long day = CanonicalSnapshotJson.requireLong(accrual.get("gameDay"), "gameDay");
      long quantity =
          CanonicalSnapshotJson.requireLong(accrual.get("quantityUnits"), "quantityUnits");
      long mark = CanonicalSnapshotJson.requireLong(accrual.get("riskMarkRaw"), "riskMarkRaw");
      long rate =
          CanonicalSnapshotJson.requireLong(accrual.get("dailyFeeRateBps"), "dailyFeeRateBps");
      long fee = CanonicalSnapshotJson.requireLong(accrual.get("feeMinorUnits"), "feeMinorUnits");
      if (day <= previousDay || quantity <= 0 || mark <= 0 || rate < 0 || fee < 0) {
        throw new IllegalArgumentException("borrow accrual is invalid or unsorted");
      }
      previousDay = day;
      accruedTotal = Math.addExact(accruedTotal, fee);
    }
    long expectedAccrued =
        CanonicalSnapshotJson.requireLong(
            contract.get("totalAccruedFeeMinorUnits"), "totalAccruedFeeMinorUnits");
    if (accruedTotal != expectedAccrued) {
      throw new IllegalArgumentException("borrow accrual total mismatch");
    }
    List<Object> closes =
        CanonicalSnapshotJson.requireArray(contract.get("closeRecords"), "closeRecords");
    String previousClose = null;
    for (Object value : closes) {
      Map<String, Object> close = CanonicalSnapshotJson.requireObject(value, "borrow close record");
      CanonicalSnapshotJson.requireExactKeys(close, CLOSE_KEYS, "borrow close record");
      String closeId = requireIdentifier(close.get("closeId"), "closeId", 128);
      if (previousClose != null && previousClose.compareTo(closeId) >= 0) {
        throw new IllegalArgumentException("borrow close records are not sorted");
      }
      previousClose = closeId;
      if (CanonicalSnapshotJson.requireLong(close.get("closeTick"), "closeTick") < openedTick
          || CanonicalSnapshotJson.requireLong(close.get("quantityUnits"), "quantityUnits") <= 0
          || CanonicalSnapshotJson.requireLong(
                  close.get("remainingQuantityUnits"), "remainingQuantityUnits")
              < 0
          || !"APPLIED"
              .equals(CanonicalSnapshotJson.requireString(close.get("status"), "close.status"))
          || !isContractStatus(
              CanonicalSnapshotJson.requireString(
                  close.get("contractStatus"), "close.contractStatus"))) {
        throw new IllegalArgumentException("borrow close record is invalid");
      }
    }
    String contractJson = encodeContract(contract);
    String document =
        encodeDocument(
            contractJson, CanonicalSnapshotJson.requireString(root.get("stateHash"), "stateHash"));
    if (!document.equals(source)) {
      throw new IllegalArgumentException("stock borrow contract snapshot is not canonical");
    }
    String stateHash =
        hashTextDomain("SXB_STOCK_BORROW_CONTRACT_SNAPSHOT_V1", "contract", contractJson);
    if (!stateHash.equals(root.get("stateHash"))) {
      throw new IllegalArgumentException("stock borrow contract state hash mismatch");
    }
    return new ValidatedSnapshotV1(
        borrowId,
        accountId,
        instrumentId,
        lenderPoolId,
        original,
        remaining,
        openedTick,
        recallEligibleTick,
        stateHash);
  }

  private static String encodeContract(Map<String, Object> contract) {
    StringBuilder result = new StringBuilder();
    result.append('{');
    CanonicalSnapshotJson.appendInt(
        result,
        "schemaVersion",
        CanonicalSnapshotJson.requireInt(contract.get("schemaVersion"), "schemaVersion"),
        true);
    CanonicalSnapshotJson.appendString(
        result, "borrowId", requireIdentifier(contract.get("borrowId"), "borrowId", 128), false);
    CanonicalSnapshotJson.appendString(
        result, "accountId", requireIdentifier(contract.get("accountId"), "accountId", 64), false);
    CanonicalSnapshotJson.appendString(
        result,
        "instrumentId",
        requireIdentifier(contract.get("instrumentId"), "instrumentId", 128),
        false);
    CanonicalSnapshotJson.appendString(
        result,
        "lenderPoolId",
        requireIdentifier(contract.get("lenderPoolId"), "lenderPoolId", 128),
        false);
    appendLongField(result, contract, "originalQuantityUnits");
    appendLongField(result, contract, "remainingQuantityUnits");
    appendLongField(result, contract, "dailyFeeRateBps");
    appendLongField(result, contract, "openedTick");
    appendLongField(result, contract, "recallEligibleTick");
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "recallTick",
        CanonicalSnapshotJson.optionalLong(contract.get("recallTick"), "recallTick"),
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "buyInDeadlineTick",
        CanonicalSnapshotJson.optionalLong(contract.get("buyInDeadlineTick"), "buyInDeadlineTick"),
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "buyInTick",
        CanonicalSnapshotJson.optionalLong(contract.get("buyInTick"), "buyInTick"),
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "buyInEvidenceHash",
        CanonicalSnapshotJson.optionalString(
            contract.get("buyInEvidenceHash"), "buyInEvidenceHash"),
        false);
    CanonicalSnapshotJson.appendString(
        result,
        "status",
        CanonicalSnapshotJson.requireString(contract.get("status"), "status"),
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "closedTick",
        CanonicalSnapshotJson.optionalLong(contract.get("closedTick"), "closedTick"),
        false);
    appendAccrualArray(result, contract);
    appendLongField(result, contract, "totalAccruedFeeMinorUnits");
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "lastAccrualDay",
        CanonicalSnapshotJson.optionalLong(contract.get("lastAccrualDay"), "lastAccrualDay"),
        false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "lastCloseTick",
        CanonicalSnapshotJson.optionalLong(contract.get("lastCloseTick"), "lastCloseTick"),
        false);
    appendCloseArray(result, contract);
    result.append('}');
    return result.toString();
  }

  private static void appendLongField(
      StringBuilder result, Map<String, Object> object, String key) {
    CanonicalSnapshotJson.appendLong(
        result, key, CanonicalSnapshotJson.requireLong(object.get(key), key), false);
  }

  private static void appendAccrualArray(StringBuilder result, Map<String, Object> contract) {
    CanonicalSnapshotJson.appendKey(result, "accruals", false);
    result.append('[');
    List<Object> values = CanonicalSnapshotJson.requireArray(contract.get("accruals"), "accruals");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      Map<String, Object> value =
          CanonicalSnapshotJson.requireObject(values.get(index), "borrow accrual");
      result.append('{');
      CanonicalSnapshotJson.appendLong(
          result,
          "gameDay",
          CanonicalSnapshotJson.requireLong(value.get("gameDay"), "gameDay"),
          true);
      CanonicalSnapshotJson.appendLong(
          result,
          "quantityUnits",
          CanonicalSnapshotJson.requireLong(value.get("quantityUnits"), "quantityUnits"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "riskMarkRaw",
          CanonicalSnapshotJson.requireLong(value.get("riskMarkRaw"), "riskMarkRaw"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "dailyFeeRateBps",
          CanonicalSnapshotJson.requireLong(value.get("dailyFeeRateBps"), "dailyFeeRateBps"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "feeMinorUnits",
          CanonicalSnapshotJson.requireLong(value.get("feeMinorUnits"), "feeMinorUnits"),
          false);
      result.append('}');
    }
    result.append(']');
  }

  private static void appendCloseArray(StringBuilder result, Map<String, Object> contract) {
    CanonicalSnapshotJson.appendKey(result, "closeRecords", false);
    result.append('[');
    List<Object> values =
        CanonicalSnapshotJson.requireArray(contract.get("closeRecords"), "closeRecords");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      Map<String, Object> value =
          CanonicalSnapshotJson.requireObject(values.get(index), "borrow close record");
      result.append('{');
      CanonicalSnapshotJson.appendString(
          result, "closeId", requireIdentifier(value.get("closeId"), "closeId", 128), true);
      CanonicalSnapshotJson.appendLong(
          result,
          "closeTick",
          CanonicalSnapshotJson.requireLong(value.get("closeTick"), "closeTick"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "quantityUnits",
          CanonicalSnapshotJson.requireLong(value.get("quantityUnits"), "quantityUnits"),
          false);
      CanonicalSnapshotJson.appendString(
          result,
          "status",
          CanonicalSnapshotJson.requireString(value.get("status"), "status"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "remainingQuantityUnits",
          CanonicalSnapshotJson.requireLong(
              value.get("remainingQuantityUnits"), "remainingQuantityUnits"),
          false);
      CanonicalSnapshotJson.appendString(
          result,
          "contractStatus",
          CanonicalSnapshotJson.requireString(value.get("contractStatus"), "contractStatus"),
          false);
      result.append('}');
    }
    result.append(']');
  }

  private static String encodeDocument(String contractJson, String stateHash) {
    StringBuilder result = new StringBuilder();
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schemaVersion", 1, true);
    CanonicalSnapshotJson.appendKey(result, "contract", false);
    result.append(contractJson);
    CanonicalSnapshotJson.appendString(result, "stateHash", stateHash, false);
    result.append('}');
    return result.toString();
  }

  private static void validateOptionalTick(Object value, String label, long minimum) {
    Long tick = CanonicalSnapshotJson.optionalLong(value, label);
    if (tick != null && tick.longValue() < minimum) {
      throw new IllegalArgumentException(label + " is before openedTick");
    }
  }

  private static boolean isContractStatus(String value) {
    return "ACTIVE".equals(value)
        || "RECALLED".equals(value)
        || "BUY_IN_REQUIRED".equals(value)
        || "CLOSED".equals(value);
  }

  private static boolean isLowerHex64(String value) {
    if (value.length() != 64) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        return false;
      }
    }
    return true;
  }

  private static String hashTextDomain(String domain, String tag, String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      updateText(digest, domain);
      updateText(digest, tag);
      updateText(digest, value);
      byte[] bytes = digest.digest();
      StringBuilder output = new StringBuilder(64);
      for (byte valueByte : bytes) {
        output.append(Character.forDigit((valueByte >> 4) & 0xf, 16));
        output.append(Character.forDigit(valueByte & 0xf, 16));
      }
      return output.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void updateText(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String requireIdentifier(Object value, String label, int maximum) {
    String text = CanonicalSnapshotJson.requireString(value, label);
    if (text.isEmpty()
        || text.length() > maximum
        || text.chars().anyMatch(character -> character < 0x21 || character > 0x7e)) {
      throw new IllegalArgumentException(label + " is not a visible identifier");
    }
    return text;
  }

  private static void requireCanonicalAscii(String source) {
    for (int index = 0; index < source.length(); index++) {
      char value = source.charAt(index);
      if (value < 0x20 || value > 0x7e) {
        throw new IllegalArgumentException(
            "stock borrow contract snapshot must be canonical ASCII");
      }
    }
  }

  /** 已验证合同快照的只读身份。 */
  public static final class ValidatedSnapshotV1 {
    private final String borrowId;
    private final String accountId;
    private final String instrumentId;
    private final String lenderPoolId;
    private final long originalQuantityUnits;
    private final long remainingQuantityUnits;
    private final long openedTick;
    private final long recallEligibleTick;
    private final String stateHash;

    private ValidatedSnapshotV1(
        String borrowId,
        String accountId,
        String instrumentId,
        String lenderPoolId,
        long originalQuantityUnits,
        long remainingQuantityUnits,
        long openedTick,
        long recallEligibleTick,
        String stateHash) {
      this.borrowId = borrowId;
      this.accountId = accountId;
      this.instrumentId = instrumentId;
      this.lenderPoolId = lenderPoolId;
      this.originalQuantityUnits = originalQuantityUnits;
      this.remainingQuantityUnits = remainingQuantityUnits;
      this.openedTick = openedTick;
      this.recallEligibleTick = recallEligibleTick;
      this.stateHash = stateHash;
    }

    /** 返回借券合同身份。 */
    public String borrowId() {
      return borrowId;
    }

    /** 返回借券账户身份。 */
    public String accountId() {
      return accountId;
    }

    /** 返回借券标的身份。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回出借池身份。 */
    public String lenderPoolId() {
      return lenderPoolId;
    }

    /** 返回合同原始借券数量。 */
    public long originalQuantityUnits() {
      return originalQuantityUnits;
    }

    /** 返回尚未归还的合同数量。 */
    public long remainingQuantityUnits() {
      return remainingQuantityUnits;
    }

    /** 返回合同开仓 tick。 */
    public long openedTick() {
      return openedTick;
    }

    /** 返回允许召回的最早 tick。 */
    public long recallEligibleTick() {
      return recallEligibleTick;
    }

    /** 返回合同 canonical 状态哈希。 */
    public String stateHash() {
      return stateHash;
    }
  }
}
