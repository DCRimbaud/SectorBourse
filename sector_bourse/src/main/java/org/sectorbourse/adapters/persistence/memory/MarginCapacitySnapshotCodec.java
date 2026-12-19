/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacitySnapshotCodec.java
 * 模块：org.sectorbourse.adapters.persistence.memory
 * 主要类型：MarginCapacitySnapshotCodec
 *
 * 职责：
 *   编解码影子保证金容量快照的固定 snake_case canonical JSON，校验字段集合、版本、nullable
 *   耦合、有符号 64 位整数范围、32 MiB 上限、held 总量、状态哈希和逐字规范形式。
 *
 * 边界与不变量：
 *   解码只产生只读 Java 契约，不执行 reserve/settle，不写 StateStore，也不建立第二 authority。
 *   非规范空白、字段顺序、转义、条目顺序以及未知、缺失或重复字段均 fail closed。
 *
 * 已知风险：
 *   Java String 上限按 UTF-16 单元预检，Rust 按 UTF-8 字节预检；合法 canonical wire 仅含 ASCII，
 *   因此当前等价，但未来若允许非 ASCII 标识符必须统一长度口径。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.MarginCapacityEntryStatusV1;
import org.sectorbourse.contracts.risk.MarginCapacityEntryV1;
import org.sectorbourse.contracts.risk.MarginCapacitySnapshotV1;

/** 影子保证金容量快照的严格 canonical JSON codec。 */
public final class MarginCapacitySnapshotCodec {
  private static final int MAX_CANONICAL_CHARS = 33_554_432;
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version",
          "canonical_encoding_version",
          "account_id",
          "generation_id",
          "risk_policy_id",
          "risk_policy_hash",
          "entries",
          "total_held_minor_units",
          "state_hash");
  private static final Set<String> ENTRY_KEYS =
      CanonicalSnapshotJson.keys(
          "reservation_id",
          "order_id",
          "instrument_id",
          "amount_minor_units",
          "account_ledger_version",
          "created_tick",
          "status",
          "consumed_amount_minor_units",
          "released_amount_minor_units",
          "settlement_tick",
          "version",
          "reserve_command_id",
          "settle_command_id");

  private MarginCapacitySnapshotCodec() {}

  /**
   * 将已验证快照编码为精确 canonical JSON。
   *
   * @param snapshot 不可变容量快照
   * @return 固定字段顺序的紧凑 JSON
   * @throws IllegalArgumentException 输出超过共享上限时抛出
   */
  public static String encode(MarginCapacitySnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(1024);
    result.append('{');
    CanonicalSnapshotJson.appendInt(
        result, "schema_version", MarginCapacitySnapshotV1.SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result,
        "canonical_encoding_version",
        MarginCapacitySnapshotV1.CANONICAL_ENCODING_VERSION,
        false);
    CanonicalSnapshotJson.appendString(result, "account_id", snapshot.accountId(), false);
    CanonicalSnapshotJson.appendString(
        result, "generation_id", snapshot.generationId().toString(), false);
    CanonicalSnapshotJson.appendString(result, "risk_policy_id", snapshot.riskPolicyId(), false);
    CanonicalSnapshotJson.appendString(
        result, "risk_policy_hash", snapshot.riskPolicyHash(), false);
    CanonicalSnapshotJson.appendKey(result, "entries", false);
    result.append('[');
    boolean first = true;
    for (MarginCapacityEntryV1 entry : snapshot.entries()) {
      if (!first) {
        result.append(',');
      }
      appendEntry(result, entry);
      first = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendLong(
        result, "total_held_minor_units", snapshot.totalHeld().minorUnits(), false);
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    requireSize(result.length());
    return result.toString();
  }

  /**
   * 解码并验证一份 exact canonical 容量快照。
   *
   * @param source canonical JSON 文本
   * @return 经过闭合校验的只读快照
   * @throws IllegalArgumentException 输入超限、schema、哈希或 canonical 形式无效时抛出
   */
  public static MarginCapacitySnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    requireSize(source.length());
    requireAsciiCanonicalSource(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    MarginCapacitySnapshotV1 decoded = decodeObject(root);
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("margin capacity snapshot is not canonical");
    }
    return decoded;
  }

  /**
   * 从已解析的严格 JSON object 解码一份容量快照。
   *
   * <p>该入口供 live snapshot v4 的嵌套 object 复用同一字段和闭包校验；调用方仍必须保证输入来自 有界严格 JSON parser，不能把任意 Java map 当作
   * canonical 文本。
   *
   * @param root 已解析的 JSON object
   * @return 经过闭合校验的只读快照
   * @throws IllegalArgumentException schema、字段、金额或哈希无效时抛出
   */
  public static MarginCapacitySnapshotV1 decodeObject(Map<String, Object> root) {
    Objects.requireNonNull(root, "root");
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "margin capacity snapshot");
    requireVersion(root, "schema_version", MarginCapacitySnapshotV1.SCHEMA_VERSION);
    requireVersion(
        root, "canonical_encoding_version", MarginCapacitySnapshotV1.CANONICAL_ENCODING_VERSION);
    List<Object> encodedEntries =
        CanonicalSnapshotJson.requireArray(root.get("entries"), "entries");
    List<MarginCapacityEntryV1> entries =
        new ArrayList<MarginCapacityEntryV1>(encodedEntries.size());
    for (Object encodedEntry : encodedEntries) {
      entries.add(decodeEntry(CanonicalSnapshotJson.requireObject(encodedEntry, "entry")));
    }
    MarginCapacitySnapshotV1 decoded =
        new MarginCapacitySnapshotV1(
            CanonicalSnapshotJson.requireString(root.get("account_id"), "account_id"),
            new GenerationId(
                CanonicalSnapshotJson.requireString(root.get("generation_id"), "generation_id")),
            CanonicalSnapshotJson.requireString(root.get("risk_policy_id"), "risk_policy_id"),
            CanonicalSnapshotJson.requireString(root.get("risk_policy_hash"), "risk_policy_hash"),
            entries,
            Money.ofMinorUnits(
                CanonicalSnapshotJson.requireLong(
                    root.get("total_held_minor_units"), "total_held_minor_units")));
    String storedHash = CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash");
    if (!decoded.stateHash().equals(storedHash)) {
      throw new IllegalArgumentException(
          "margin capacity snapshot hash mismatch: expected "
              + storedHash
              + ", actual "
              + decoded.stateHash());
    }
    return decoded;
  }

  private static void appendEntry(StringBuilder result, MarginCapacityEntryV1 entry) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "reservation_id", entry.reservationId(), true);
    CanonicalSnapshotJson.appendString(result, "order_id", entry.orderId(), false);
    CanonicalSnapshotJson.appendString(result, "instrument_id", entry.instrumentId(), false);
    CanonicalSnapshotJson.appendLong(
        result, "amount_minor_units", entry.amount().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "account_ledger_version", entry.accountLedgerVersion(), false);
    CanonicalSnapshotJson.appendLong(result, "created_tick", entry.createdTick(), false);
    CanonicalSnapshotJson.appendString(result, "status", entry.status().name(), false);
    CanonicalSnapshotJson.appendLong(
        result, "consumed_amount_minor_units", entry.consumedAmount().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "released_amount_minor_units", entry.releasedAmount().minorUnits(), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "settlement_tick",
        entry.settlementTick().isPresent()
            ? Long.valueOf(entry.settlementTick().getAsLong())
            : null,
        false);
    CanonicalSnapshotJson.appendLong(result, "version", entry.version(), false);
    CanonicalSnapshotJson.appendString(
        result, "reserve_command_id", entry.reserveCommandId(), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "settle_command_id",
        entry.settleCommandId().isPresent() ? entry.settleCommandId().get() : null,
        false);
    result.append('}');
  }

  private static MarginCapacityEntryV1 decodeEntry(Map<String, Object> object) {
    CanonicalSnapshotJson.requireExactKeys(object, ENTRY_KEYS, "margin capacity entry");
    OptionalLong settlementTick = optionalLong(object.get("settlement_tick"), "settlement_tick");
    return new MarginCapacityEntryV1(
        CanonicalSnapshotJson.requireString(object.get("reservation_id"), "reservation_id"),
        CanonicalSnapshotJson.requireString(object.get("order_id"), "order_id"),
        CanonicalSnapshotJson.requireString(object.get("instrument_id"), "instrument_id"),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("amount_minor_units"), "amount_minor_units")),
        CanonicalSnapshotJson.requireLong(
            object.get("account_ledger_version"), "account_ledger_version"),
        CanonicalSnapshotJson.requireLong(object.get("created_tick"), "created_tick"),
        status(CanonicalSnapshotJson.requireString(object.get("status"), "status")),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("consumed_amount_minor_units"), "consumed_amount_minor_units")),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                object.get("released_amount_minor_units"), "released_amount_minor_units")),
        settlementTick.isPresent() ? Long.valueOf(settlementTick.getAsLong()) : null,
        CanonicalSnapshotJson.requireLong(object.get("version"), "version"),
        CanonicalSnapshotJson.requireString(object.get("reserve_command_id"), "reserve_command_id"),
        CanonicalSnapshotJson.optionalString(object.get("settle_command_id"), "settle_command_id"));
  }

  private static OptionalLong optionalLong(Object value, String label) {
    Long number = CanonicalSnapshotJson.optionalLong(value, label);
    return number == null ? OptionalLong.empty() : OptionalLong.of(number.longValue());
  }

  private static MarginCapacityEntryStatusV1 status(String value) {
    try {
      return MarginCapacityEntryStatusV1.valueOf(value);
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException("status has an unknown enum value", exception);
    }
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    if (CanonicalSnapshotJson.requireInt(root.get(key), key) != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }

  private static void requireSize(int length) {
    if (length > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("margin capacity snapshot exceeds character limit");
    }
  }

  private static void requireAsciiCanonicalSource(String source) {
    for (int index = 0; index < source.length(); index++) {
      if (source.charAt(index) > 0x7e) {
        throw new IllegalArgumentException(
            "margin capacity snapshot source must be canonical ASCII JSON");
      }
    }
  }
}
