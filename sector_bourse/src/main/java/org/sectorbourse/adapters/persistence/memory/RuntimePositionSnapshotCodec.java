/*
 * 职责：编解码完整持仓 lot 快照，并验证账户、工具、版本和载荷哈希。
 * 边界：不生成缺失 lot 字段或伪造账本证据；非 canonical 输入直接拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1.AccountPositionSnapshotV1;

/** 单份完整持仓快照的严格 canonical JSON codec。 */
public final class RuntimePositionSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final int MAX_CANONICAL_CHARS = 8 * 1024 * 1024;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version", "canonical_encoding_version", "accounts", "state_hash");
  private static final Set<String> ACCOUNT_KEYS =
      CanonicalSnapshotJson.keys("account_id", "version", "payload_hash", "lots");
  private static final Set<String> LOT_KEYS =
      CanonicalSnapshotJson.keys(
          "lot_id",
          "instrument_id",
          "signed_quantity",
          "opened_tick",
          "cost_per_unit",
          "source_fill_id");

  private RuntimePositionSnapshotCodec() {}

  /**
   * 编码一份完整持仓快照。
   *
   * @param snapshot 不可变持仓快照
   * @return canonical JSON 文本
   */
  public static String encode(RuntimePositionSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(1024);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendKey(result, "accounts", false);
    result.append('[');
    boolean firstAccount = true;
    for (AccountPositionSnapshotV1 account : snapshot.accounts().values()) {
      if (!firstAccount) {
        result.append(',');
      }
      appendAccount(result, account);
      firstAccount = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical 持仓快照。
   *
   * @param source 精确 canonical JSON 文本
   * @return 不可变持仓快照
   * @throws IllegalArgumentException 文档非 canonical 或不一致时抛出
   */
  public static RuntimePositionSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimePositionSnapshotV1 decoded = decodeObject(root);
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("position snapshot is not canonical");
    }
    return decoded;
  }

  /** 解码一个已解析子对象，用于 root snapshot 组合。 */
  static RuntimePositionSnapshotV1 decodeObject(Map<String, Object> root) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "position snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    List<Object> encodedAccounts =
        CanonicalSnapshotJson.requireArray(root.get("accounts"), "accounts");
    Map<String, AccountPositionSnapshotV1> accounts =
        new TreeMap<String, AccountPositionSnapshotV1>();
    for (Object encodedAccount : encodedAccounts) {
      Map<String, Object> account =
          CanonicalSnapshotJson.requireObject(encodedAccount, "position account");
      CanonicalSnapshotJson.requireExactKeys(account, ACCOUNT_KEYS, "position account");
      List<Object> encodedLots = CanonicalSnapshotJson.requireArray(account.get("lots"), "lots");
      List<PositionLotV1> lots = new ArrayList<PositionLotV1>(encodedLots.size());
      for (Object encodedLot : encodedLots) {
        lots.add(decodeLot(encodedLot));
      }
      String accountId =
          CanonicalSnapshotJson.requireString(account.get("account_id"), "account_id");
      AccountPositionSnapshotV1 decoded =
          new AccountPositionSnapshotV1(
              accountId,
              CanonicalSnapshotJson.requireLong(account.get("version"), "version"),
              CanonicalSnapshotJson.requireString(account.get("payload_hash"), "payload_hash"),
              lots);
      if (accounts.put(accountId, decoded) != null) {
        throw new IllegalArgumentException("duplicate position account");
      }
    }
    RuntimePositionSnapshotV1 decoded = new RuntimePositionSnapshotV1(accounts);
    String storedHash = CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash");
    if (!storedHash.equals(decoded.stateHash())) {
      throw new IllegalArgumentException("position snapshot hash mismatch");
    }
    return decoded;
  }

  private static void appendAccount(StringBuilder result, AccountPositionSnapshotV1 account) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", account.accountId(), true);
    CanonicalSnapshotJson.appendLong(result, "version", account.version(), false);
    CanonicalSnapshotJson.appendString(result, "payload_hash", account.payloadHash(), false);
    CanonicalSnapshotJson.appendKey(result, "lots", false);
    result.append('[');
    boolean first = true;
    for (PositionLotV1 lot : account.lots()) {
      if (!first) {
        result.append(',');
      }
      appendLot(result, lot);
      first = false;
    }
    result.append("]}");
  }

  private static void appendLot(StringBuilder result, PositionLotV1 lot) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "lot_id", lot.lotId(), true);
    CanonicalSnapshotJson.appendString(result, "instrument_id", lot.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(result, "signed_quantity", lot.signedQuantity(), false);
    CanonicalSnapshotJson.appendLong(result, "opened_tick", lot.openedTick(), false);
    CanonicalSnapshotJson.appendLong(
        result, "cost_per_unit", lot.costPerUnit().minorUnits(), false);
    CanonicalSnapshotJson.appendString(result, "source_fill_id", lot.sourceFillId(), false);
    result.append('}');
  }

  private static PositionLotV1 decodeLot(Object value) {
    Map<String, Object> lot = CanonicalSnapshotJson.requireObject(value, "position lot");
    CanonicalSnapshotJson.requireExactKeys(lot, LOT_KEYS, "position lot");
    return new PositionLotV1(
        CanonicalSnapshotJson.requireString(lot.get("lot_id"), "lot_id"),
        CanonicalSnapshotJson.requireString(lot.get("instrument_id"), "instrument_id"),
        CanonicalSnapshotJson.requireLong(lot.get("signed_quantity"), "signed_quantity"),
        CanonicalSnapshotJson.requireLong(lot.get("opened_tick"), "opened_tick"),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(lot.get("cost_per_unit"), "cost_per_unit")),
        CanonicalSnapshotJson.requireString(lot.get("source_fill_id"), "source_fill_id"));
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("position snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("position snapshot exceeds the character limit");
    }
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }
}
