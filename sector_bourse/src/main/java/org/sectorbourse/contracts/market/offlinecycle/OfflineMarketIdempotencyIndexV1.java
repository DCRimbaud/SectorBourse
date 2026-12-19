// 离线市场幂等条目的不可变有序索引，固定容量 4096，条目不排序、去重或替换，构造时推导规范索引哈希。
// 不变量：条目序列必须从零开始连续且等于列表下标，lastEntrySequence 等于最后一条条目的序列，空索引时必须为空。
// 失败条件：容量不等于 4096、条目超容量或序列不连续时，create 抛出 IllegalArgumentException。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 离线市场幂等条目的不可变有序索引。
 *
 * <p>该索引具有固定容量 4096 条。条目从不排序、去重、 压缩、驱逐或替换。其序列必须从零开始连续，且必须与其 在列表中的位置一致。
 */
public final class OfflineMarketIdempotencyIndexV1 {
  /** 保留的离线命令条目的固定最大数量。 */
  public static final int CAPACITY = 4096;

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final int capacity;
  private final OptionalLong lastEntrySequence;
  private final List<OfflineMarketIdempotencyEntryV1> entries;
  private final NonGenesisHashRefV1 idempotencyIndexHash;

  private OfflineMarketIdempotencyIndexV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      int capacity,
      OptionalLong lastEntrySequence,
      List<OfflineMarketIdempotencyEntryV1> entries) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    if (capacity != CAPACITY) {
      throw new IllegalArgumentException("capacity must be 4096");
    }
    List<OfflineMarketIdempotencyEntryV1> copied = copyAndValidateEntries(entries, capacity);
    OptionalLong checkedLastSequence =
        OfflineContractValidation.requireOptionalLongNonNegative(
            lastEntrySequence, "lastEntrySequence");
    validateSequences(copied, checkedLastSequence);

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.capacity = capacity;
    this.lastEntrySequence = checkedLastSequence;
    this.entries = copied;
    this.idempotencyIndexHash = OfflineCanonicalHash.idempotencyIndex(this);
  }

  /**
   * 创建经过校验的不可变幂等索引，并推导其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param capacity 固定索引容量，必须等于 4096
   * @param lastEntrySequence 可选的最后保留条目序列
   * @param entries 有序的不可变条目对象，按调用者顺序防御性复制
   * @return 带有推导出的规范哈希的不可变幂等索引
   * @throws NullPointerException 当可选容器、列表或某个条目为 {@code null} 时
   * @throws IllegalArgumentException 当容量、顺序、连续性或最后序列无效时
   */
  public static OfflineMarketIdempotencyIndexV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      int capacity,
      OptionalLong lastEntrySequence,
      List<OfflineMarketIdempotencyEntryV1> entries) {
    return new OfflineMarketIdempotencyIndexV1(
        schemaVersion, canonicalEncodingVersion, capacity, lastEntrySequence, entries);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 当前市场 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 当前规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回固定的索引容量。
   *
   * @return 始终为 4096
   */
  public int capacity() {
    return capacity;
  }

  /**
   * 返回可选的最后保留条目序列。
   *
   * @return 空索引时为空，否则为最后一条条目的序列
   */
  public OptionalLong lastEntrySequence() {
    return lastEntrySequence;
  }

  /**
   * 返回有序条目的不可修改防御性副本。
   *
   * @return 按保留顺序排列的不可修改条目列表
   */
  public List<OfflineMarketIdempotencyEntryV1> entries() {
    return Collections.unmodifiableList(new ArrayList<OfflineMarketIdempotencyEntryV1>(entries));
  }

  /**
   * 返回推导出的规范索引哈希。
   *
   * @return 非创世（non-genesis）规范索引哈希
   */
  public NonGenesisHashRefV1 idempotencyIndexHash() {
    return idempotencyIndexHash;
  }

  /**
   * 比较每一个规范索引字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketIdempotencyIndexV1)) {
      return false;
    }
    OfflineMarketIdempotencyIndexV1 that = (OfflineMarketIdempotencyIndexV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && capacity == that.capacity
        && lastEntrySequence.equals(that.lastEntrySequence)
        && entries.equals(that.entries)
        && idempotencyIndexHash.value().equals(that.idempotencyIndexHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        capacity,
        lastEntrySequence,
        entries,
        idempotencyIndexHash.value());
  }

  private static List<OfflineMarketIdempotencyEntryV1> copyAndValidateEntries(
      List<OfflineMarketIdempotencyEntryV1> values, int capacity) {
    Objects.requireNonNull(values, "entries");
    if (values.size() > capacity) {
      throw new IllegalArgumentException("entries must not exceed capacity 4096");
    }
    List<OfflineMarketIdempotencyEntryV1> copied =
        new ArrayList<OfflineMarketIdempotencyEntryV1>(values.size());
    for (int index = 0; index < values.size(); index++) {
      OfflineMarketIdempotencyEntryV1 entry =
          Objects.requireNonNull(values.get(index), "entries[" + index + "]");
      if (entry.entrySequence() != (long) index) {
        throw new IllegalArgumentException(
            "entrySequence must equal contiguous list index " + index);
      }
      copied.add(entry);
    }
    return Collections.unmodifiableList(copied);
  }

  private static void validateSequences(
      List<OfflineMarketIdempotencyEntryV1> values, OptionalLong lastEntrySequence) {
    if (values.isEmpty()) {
      if (lastEntrySequence.isPresent()) {
        throw new IllegalArgumentException("lastEntrySequence must be empty when entries is empty");
      }
      return;
    }
    long expected = values.size() - 1L;
    if (!lastEntrySequence.isPresent() || lastEntrySequence.getAsLong() != expected) {
      throw new IllegalArgumentException("lastEntrySequence must equal the final entry sequence");
    }
  }
}
