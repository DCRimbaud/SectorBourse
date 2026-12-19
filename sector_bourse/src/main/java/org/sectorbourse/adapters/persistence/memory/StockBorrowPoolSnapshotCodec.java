/*
 * 职责：严格验证 Rust live snapshot v5 中的借券池对象及其内嵌合同 canonical 快照。
 * 边界：合同快照只通过冻结合同编解码器做只读验证，本编解码器不创建或修复借券权威状态。
 * 失败语义：非 ASCII、非 canonical、字段缺失/未知、供应恒等式不闭合或状态哈希不匹配均拒绝。
 * 最近修改：2026-12-19 15:26:51 +08:00
 */
package org.sectorbourse.adapters.persistence.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Rust 借券池 canonical snapshot 的只读验证器。 */
public final class StockBorrowPoolSnapshotCodec {
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys("schemaVersion", "pool", "stateHash");
  private static final Set<String> POOL_KEYS =
      CanonicalSnapshotJson.keys(
          "schemaVersion",
          "poolId",
          "instrumentId",
          "dailyFeeRateBps",
          "totalSupplyUnits",
          "unencumberedQuantityUnits",
          "reservedQuantityUnits",
          "borrowedQuantityUnits",
          "reservations",
          "releasedRequests",
          "committedRequests",
          "releaseRecords",
          "contractSnapshots");
  private static final Set<String> RESERVATION_KEYS =
      CanonicalSnapshotJson.keys("requestId", "quantityUnits", "reservedTick");
  private static final Set<String> COMMITTED_KEYS =
      CanonicalSnapshotJson.keys(
          "requestId",
          "borrowId",
          "quantityUnits",
          "accountId",
          "openedTick",
          "recallEligibleTick");
  private static final Set<String> RELEASE_KEYS =
      CanonicalSnapshotJson.keys(
          "releaseId",
          "requestId",
          "status",
          "releasedQuantityUnits",
          "unencumberedQuantityUnits",
          "reservedQuantityUnits");

  private StockBorrowPoolSnapshotCodec() {}

  /**
   * 验证一份借券池及其内嵌合同快照。
   *
   * @param source Rust 规范快照 JSON
   * @return 已验证的池身份和状态哈希
   */
  public static ValidatedSnapshotV1 validate(String source) {
    if (source == null) {
      throw new NullPointerException("source");
    }
    requireCanonicalAscii(source);
    return validateRoot(StrictJson.parseObject(source), source);
  }

  /**
   * 从 live snapshot v5 已解析的严格 JSON object 验证一份借券池。
   *
   * @param root 已解析的池快照 object
   * @return 已验证的池身份和状态哈希
   */
  public static ValidatedSnapshotV1 validateObject(Map<String, Object> root) {
    if (root == null) {
      throw new NullPointerException("root");
    }
    return validateRoot(root, null);
  }

  private static ValidatedSnapshotV1 validateRoot(
      Map<String, Object> root, String canonicalSource) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "stock borrow pool snapshot");
    if (CanonicalSnapshotJson.requireInt(root.get("schemaVersion"), "schemaVersion") != 1) {
      throw new IllegalArgumentException("stock borrow pool schemaVersion mismatch");
    }
    Map<String, Object> pool = CanonicalSnapshotJson.requireObject(root.get("pool"), "pool");
    CanonicalSnapshotJson.requireExactKeys(pool, POOL_KEYS, "stock borrow pool");
    if (CanonicalSnapshotJson.requireInt(pool.get("schemaVersion"), "pool.schemaVersion") != 1) {
      throw new IllegalArgumentException("stock borrow pool inner schemaVersion mismatch");
    }
    String poolId = requireIdentifier(pool.get("poolId"), "pool.poolId", 128);
    String instrumentId = requireIdentifier(pool.get("instrumentId"), "pool.instrumentId", 128);
    long dailyFeeRate =
        CanonicalSnapshotJson.requireLong(pool.get("dailyFeeRateBps"), "pool.dailyFeeRateBps");
    long total =
        CanonicalSnapshotJson.requireLong(pool.get("totalSupplyUnits"), "totalSupplyUnits");
    long unencumbered =
        CanonicalSnapshotJson.requireLong(
            pool.get("unencumberedQuantityUnits"), "unencumberedQuantityUnits");
    long reserved =
        CanonicalSnapshotJson.requireLong(
            pool.get("reservedQuantityUnits"), "reservedQuantityUnits");
    long borrowed =
        CanonicalSnapshotJson.requireLong(
            pool.get("borrowedQuantityUnits"), "borrowedQuantityUnits");
    if (dailyFeeRate < 0
        || total <= 0
        || unencumbered < 0
        || reserved < 0
        || borrowed < 0
        || total != Math.addExact(Math.addExact(unencumbered, reserved), borrowed)) {
      throw new IllegalArgumentException("stock borrow pool supply invariant failed");
    }
    List<Object> reservations =
        CanonicalSnapshotJson.requireArray(pool.get("reservations"), "reservations");
    List<Object> released =
        CanonicalSnapshotJson.requireArray(pool.get("releasedRequests"), "releasedRequests");
    List<Object> committed =
        CanonicalSnapshotJson.requireArray(pool.get("committedRequests"), "committedRequests");
    List<Object> releases =
        CanonicalSnapshotJson.requireArray(pool.get("releaseRecords"), "releaseRecords");
    List<Object> contracts =
        CanonicalSnapshotJson.requireArray(pool.get("contractSnapshots"), "contractSnapshots");
    long reservationTotal = 0L;
    for (Object value : reservations) {
      Map<String, Object> reservation = CanonicalSnapshotJson.requireObject(value, "reservation");
      CanonicalSnapshotJson.requireExactKeys(
          reservation, RESERVATION_KEYS, "stock borrow reservation");
      requireIdentifier(reservation.get("requestId"), "requestId", 128);
      long quantity =
          CanonicalSnapshotJson.requireLong(reservation.get("quantityUnits"), "quantityUnits");
      long tick =
          CanonicalSnapshotJson.requireLong(reservation.get("reservedTick"), "reservedTick");
      if (quantity <= 0 || tick < 0) {
        throw new IllegalArgumentException("stock borrow reservation is invalid");
      }
      reservationTotal = Math.addExact(reservationTotal, quantity);
    }
    if (reservationTotal != reserved) {
      throw new IllegalArgumentException("stock borrow active reservation total mismatch");
    }
    for (Object value : released) {
      validateReservation(value, "released reservation");
    }
    Map<String, StockBorrowContractSnapshotCodec.ValidatedSnapshotV1> contractById =
        new java.util.LinkedHashMap<String, StockBorrowContractSnapshotCodec.ValidatedSnapshotV1>();
    Set<String> contractAccountIds = new TreeSet<String>();
    String previousContract = null;
    long contractRemaining = 0L;
    for (Object value : contracts) {
      String contractJson = CanonicalSnapshotJson.requireString(value, "contract snapshot");
      StockBorrowContractSnapshotCodec.ValidatedSnapshotV1 contract =
          StockBorrowContractSnapshotCodec.validate(contractJson);
      if (!poolId.equals(contract.lenderPoolId())
          || !instrumentId.equals(contract.instrumentId())
          || (previousContract != null && previousContract.compareTo(contract.borrowId()) >= 0)
          || contractById.put(contract.borrowId(), contract) != null) {
        throw new IllegalArgumentException("stock borrow contract snapshot is outside the pool");
      }
      previousContract = contract.borrowId();
      contractAccountIds.add(contract.accountId());
      contractRemaining = Math.addExact(contractRemaining, contract.remainingQuantityUnits());
    }
    if (contractRemaining != borrowed) {
      throw new IllegalArgumentException("stock borrow contract remaining quantity mismatch");
    }
    for (Object value : committed) {
      Map<String, Object> request = CanonicalSnapshotJson.requireObject(value, "committed request");
      CanonicalSnapshotJson.requireExactKeys(request, COMMITTED_KEYS, "committed request");
      requireIdentifier(request.get("requestId"), "committed.requestId", 128);
      String borrowId = requireIdentifier(request.get("borrowId"), "committed.borrowId", 128);
      long quantity =
          CanonicalSnapshotJson.requireLong(
              request.get("quantityUnits"), "committed.quantityUnits");
      String accountId = requireIdentifier(request.get("accountId"), "committed.accountId", 64);
      long openedTick =
          CanonicalSnapshotJson.requireLong(request.get("openedTick"), "committed.openedTick");
      long recallEligibleTick =
          CanonicalSnapshotJson.requireLong(
              request.get("recallEligibleTick"), "committed.recallEligibleTick");
      StockBorrowContractSnapshotCodec.ValidatedSnapshotV1 contract = contractById.get(borrowId);
      if (quantity <= 0
          || openedTick < 0
          || recallEligibleTick < openedTick
          || contract == null
          || contract.originalQuantityUnits() != quantity
          || !contract.accountId().equals(accountId)
          || contract.openedTick() != openedTick
          || contract.recallEligibleTick() != recallEligibleTick) {
        throw new IllegalArgumentException("stock borrow committed request closure failed");
      }
    }
    for (Object value : releases) {
      Map<String, Object> release = CanonicalSnapshotJson.requireObject(value, "release record");
      CanonicalSnapshotJson.requireExactKeys(release, RELEASE_KEYS, "stock borrow release record");
      requireIdentifier(release.get("releaseId"), "releaseId", 128);
      requireIdentifier(release.get("requestId"), "release.requestId", 128);
      String status = CanonicalSnapshotJson.requireString(release.get("status"), "release.status");
      if (!"APPLIED".equals(status) && !"REPLAYED".equals(status)) {
        throw new IllegalArgumentException("stock borrow release status is invalid");
      }
      if (CanonicalSnapshotJson.requireLong(
                  release.get("releasedQuantityUnits"), "releasedQuantityUnits")
              <= 0
          || CanonicalSnapshotJson.requireLong(
                  release.get("unencumberedQuantityUnits"), "unencumberedQuantityUnits")
              < 0
          || CanonicalSnapshotJson.requireLong(
                  release.get("reservedQuantityUnits"), "reservedQuantityUnits")
              < 0) {
        throw new IllegalArgumentException("stock borrow release amounts are invalid");
      }
    }
    String poolJson = encodePool(pool);
    String document =
        encodeDocument(
            poolJson, CanonicalSnapshotJson.requireString(root.get("stateHash"), "stateHash"));
    if (canonicalSource != null && !document.equals(canonicalSource)) {
      throw new IllegalArgumentException("stock borrow pool snapshot is not canonical");
    }
    String stateHash = hashTextDomain("SXB_STOCK_BORROW_POOL_SNAPSHOT_V1", "pool", poolJson);
    if (!stateHash.equals(root.get("stateHash"))) {
      throw new IllegalArgumentException("stock borrow pool state hash mismatch");
    }
    return new ValidatedSnapshotV1(
        poolId, instrumentId, Collections.unmodifiableSet(contractAccountIds), stateHash);
  }

  private static void validateReservation(Object value, String label) {
    Map<String, Object> reservation = CanonicalSnapshotJson.requireObject(value, label);
    CanonicalSnapshotJson.requireExactKeys(reservation, RESERVATION_KEYS, label);
    requireIdentifier(reservation.get("requestId"), label + ".requestId", 128);
    if (CanonicalSnapshotJson.requireLong(reservation.get("quantityUnits"), "quantityUnits") <= 0
        || CanonicalSnapshotJson.requireLong(reservation.get("reservedTick"), "reservedTick") < 0) {
      throw new IllegalArgumentException(label + " is invalid");
    }
  }

  private static String encodePool(Map<String, Object> pool) {
    StringBuilder result = new StringBuilder();
    result.append('{');
    CanonicalSnapshotJson.appendInt(
        result,
        "schemaVersion",
        CanonicalSnapshotJson.requireInt(pool.get("schemaVersion"), "schemaVersion"),
        true);
    CanonicalSnapshotJson.appendString(
        result, "poolId", CanonicalSnapshotJson.requireString(pool.get("poolId"), "poolId"), false);
    CanonicalSnapshotJson.appendString(
        result,
        "instrumentId",
        CanonicalSnapshotJson.requireString(pool.get("instrumentId"), "instrumentId"),
        false);
    CanonicalSnapshotJson.appendLong(
        result,
        "dailyFeeRateBps",
        CanonicalSnapshotJson.requireLong(pool.get("dailyFeeRateBps"), "dailyFeeRateBps"),
        false);
    appendLongField(result, pool, "totalSupplyUnits");
    appendLongField(result, pool, "unencumberedQuantityUnits");
    appendLongField(result, pool, "reservedQuantityUnits");
    appendLongField(result, pool, "borrowedQuantityUnits");
    appendReservationArray(result, pool, "reservations", false);
    appendReservationArray(result, pool, "releasedRequests", false);
    appendCommittedArray(result, pool);
    appendReleaseArray(result, pool);
    appendContractArray(result, pool);
    result.append('}');
    return result.toString();
  }

  private static void appendLongField(StringBuilder result, Map<String, Object> pool, String key) {
    CanonicalSnapshotJson.appendLong(
        result, key, CanonicalSnapshotJson.requireLong(pool.get(key), key), false);
  }

  private static void appendReservationArray(
      StringBuilder result, Map<String, Object> pool, String key, boolean first) {
    CanonicalSnapshotJson.appendKey(result, key, first);
    result.append('[');
    List<Object> values = CanonicalSnapshotJson.requireArray(pool.get(key), key);
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      Map<String, Object> value = CanonicalSnapshotJson.requireObject(values.get(index), key);
      result.append('{');
      CanonicalSnapshotJson.appendString(
          result,
          "requestId",
          CanonicalSnapshotJson.requireString(value.get("requestId"), "requestId"),
          true);
      CanonicalSnapshotJson.appendLong(
          result,
          "quantityUnits",
          CanonicalSnapshotJson.requireLong(value.get("quantityUnits"), "quantityUnits"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "reservedTick",
          CanonicalSnapshotJson.requireLong(value.get("reservedTick"), "reservedTick"),
          false);
      result.append('}');
    }
    result.append(']');
  }

  private static void appendCommittedArray(StringBuilder result, Map<String, Object> pool) {
    CanonicalSnapshotJson.appendKey(result, "committedRequests", false);
    result.append('[');
    List<Object> values =
        CanonicalSnapshotJson.requireArray(pool.get("committedRequests"), "committedRequests");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      Map<String, Object> value =
          CanonicalSnapshotJson.requireObject(values.get(index), "committed request");
      CanonicalSnapshotJson.requireExactKeys(value, COMMITTED_KEYS, "committed request");
      result.append('{');
      CanonicalSnapshotJson.appendString(
          result,
          "requestId",
          CanonicalSnapshotJson.requireString(value.get("requestId"), "requestId"),
          true);
      CanonicalSnapshotJson.appendString(
          result,
          "borrowId",
          CanonicalSnapshotJson.requireString(value.get("borrowId"), "borrowId"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "quantityUnits",
          CanonicalSnapshotJson.requireLong(value.get("quantityUnits"), "quantityUnits"),
          false);
      CanonicalSnapshotJson.appendString(
          result,
          "accountId",
          CanonicalSnapshotJson.requireString(value.get("accountId"), "accountId"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "openedTick",
          CanonicalSnapshotJson.requireLong(value.get("openedTick"), "openedTick"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "recallEligibleTick",
          CanonicalSnapshotJson.requireLong(value.get("recallEligibleTick"), "recallEligibleTick"),
          false);
      result.append('}');
    }
    result.append(']');
  }

  private static void appendReleaseArray(StringBuilder result, Map<String, Object> pool) {
    CanonicalSnapshotJson.appendKey(result, "releaseRecords", false);
    result.append('[');
    List<Object> values =
        CanonicalSnapshotJson.requireArray(pool.get("releaseRecords"), "releaseRecords");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      Map<String, Object> value =
          CanonicalSnapshotJson.requireObject(values.get(index), "release record");
      CanonicalSnapshotJson.requireExactKeys(value, RELEASE_KEYS, "release record");
      result.append('{');
      CanonicalSnapshotJson.appendString(
          result,
          "releaseId",
          CanonicalSnapshotJson.requireString(value.get("releaseId"), "releaseId"),
          true);
      CanonicalSnapshotJson.appendString(
          result,
          "requestId",
          CanonicalSnapshotJson.requireString(value.get("requestId"), "requestId"),
          false);
      CanonicalSnapshotJson.appendString(
          result,
          "status",
          CanonicalSnapshotJson.requireString(value.get("status"), "status"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "releasedQuantityUnits",
          CanonicalSnapshotJson.requireLong(
              value.get("releasedQuantityUnits"), "releasedQuantityUnits"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "unencumberedQuantityUnits",
          CanonicalSnapshotJson.requireLong(
              value.get("unencumberedQuantityUnits"), "unencumberedQuantityUnits"),
          false);
      CanonicalSnapshotJson.appendLong(
          result,
          "reservedQuantityUnits",
          CanonicalSnapshotJson.requireLong(
              value.get("reservedQuantityUnits"), "reservedQuantityUnits"),
          false);
      result.append('}');
    }
    result.append(']');
  }

  private static void appendContractArray(StringBuilder result, Map<String, Object> pool) {
    CanonicalSnapshotJson.appendKey(result, "contractSnapshots", false);
    result.append('[');
    List<Object> values =
        CanonicalSnapshotJson.requireArray(pool.get("contractSnapshots"), "contractSnapshots");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(
          result, CanonicalSnapshotJson.requireString(values.get(index), "contract snapshot"));
    }
    result.append(']');
  }

  private static String encodeDocument(String poolJson, String stateHash) {
    StringBuilder result = new StringBuilder();
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schemaVersion", 1, true);
    CanonicalSnapshotJson.appendKey(result, "pool", false);
    result.append(poolJson);
    CanonicalSnapshotJson.appendString(result, "stateHash", stateHash, false);
    result.append('}');
    return result.toString();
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
        throw new IllegalArgumentException("stock borrow pool snapshot must be canonical ASCII");
      }
    }
  }

  /** 已验证快照的只读身份。 */
  public static final class ValidatedSnapshotV1 {
    private final String poolId;
    private final String instrumentId;
    private final Set<String> contractAccountIds;
    private final String stateHash;

    private ValidatedSnapshotV1(
        String poolId, String instrumentId, Set<String> contractAccountIds, String stateHash) {
      this.poolId = poolId;
      this.instrumentId = instrumentId;
      this.contractAccountIds = contractAccountIds;
      this.stateHash = stateHash;
    }

    /** 返回池身份。 */
    public String poolId() {
      return poolId;
    }

    /** 返回标的身份。 */
    public String instrumentId() {
      return instrumentId;
    }

    /** 返回池内合同引用账户身份的独立副本。 */
    public Set<String> contractAccountIds() {
      return new TreeSet<String>(contractAccountIds);
    }

    /** 返回状态哈希。 */
    public String stateHash() {
      return stateHash;
    }
  }
}
