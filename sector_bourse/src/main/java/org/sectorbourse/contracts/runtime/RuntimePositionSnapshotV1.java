// 全账户已提交持仓批次的不可变快照，含嵌套的单账户快照 AccountPositionSnapshotV1。
// 账户映射复制为 TreeMap 并校验键与快照账户标识一致；账户内保留批次精确顺序、
// 单调递增非负版本与所有者载荷哈希（64 位小写十六进制）；空列表配正版本合法。
// stateHash 在构造时按规范账户顺序对版本、哈希、批次字段做域分离 SHA-256，
// 构造后不可变；equals/hashCode 同时覆盖账户映射与状态哈希。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.account.PositionLotV1;

/**
 * 不可变的全账户已提交持仓批次快照。
 *
 * <p>每个账户保留其精确的列表顺序、单调递增版本，以及由所有者计算的载荷哈希。 空列表配合正版本号是有效的已提交状态。
 */
public final class RuntimePositionSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_POSITION_SNAPSHOT_V1";

  private final Map<String, AccountPositionSnapshotV1> accounts;
  private final String stateHash;

  /**
   * 创建一个完整的持仓快照。
   *
   * @param accounts 以稳定账户标识为键的账户快照
   * @throws NullPointerException 如果映射或某个元素为 {@code null}
   * @throws IllegalArgumentException 如果账户键与其快照标识不一致
   */
  public RuntimePositionSnapshotV1(Map<String, AccountPositionSnapshotV1> accounts) {
    Objects.requireNonNull(accounts, "accounts");
    Map<String, AccountPositionSnapshotV1> copied =
        new TreeMap<String, AccountPositionSnapshotV1>();
    for (Map.Entry<String, AccountPositionSnapshotV1> entry : accounts.entrySet()) {
      String accountId = requireIdentifier(entry.getKey());
      AccountPositionSnapshotV1 account = Objects.requireNonNull(entry.getValue(), "account");
      if (!accountId.equals(account.accountId())) {
        throw new IllegalArgumentException("position account key does not match snapshot identity");
      }
      copied.put(accountId, account);
    }
    this.accounts = Collections.unmodifiableMap(copied);
    this.stateHash = computeHash(this.accounts);
  }

  /**
   * 按规范的账户键顺序返回账户快照。
   *
   * @return 不可修改的账户快照
   */
  public Map<String, AccountPositionSnapshotV1> accounts() {
    return accounts;
  }

  /**
   * 返回所有版本、哈希和有序批次的规范摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  /** 比较所有账户快照及规范状态哈希。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimePositionSnapshotV1)) {
      return false;
    }
    RuntimePositionSnapshotV1 that = (RuntimePositionSnapshotV1) other;
    return accounts.equals(that.accounts) && stateHash.equals(that.stateHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(accounts, stateHash);
  }

  private static String computeHash(Map<String, AccountPositionSnapshotV1> accounts) {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(accounts.size()));
    for (Map.Entry<String, AccountPositionSnapshotV1> entry : accounts.entrySet()) {
      AccountPositionSnapshotV1 account = entry.getValue();
      fields.add(entry.getKey());
      fields.add(Long.toString(account.version()));
      fields.add(account.payloadHash());
      fields.add(Integer.toString(account.lots().size()));
      for (PositionLotV1 lot : account.lots()) {
        fields.add(lot.lotId());
        fields.add(lot.instrumentId());
        fields.add(Long.toString(lot.signedQuantity()));
        fields.add(Long.toString(lot.openedTick()));
        fields.add(Long.toString(lot.costPerUnit().minorUnits()));
        fields.add(lot.sourceFillId());
      }
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static String requireIdentifier(String value) {
    Objects.requireNonNull(value, "accountId");
    if (value.isEmpty() || value.length() > 64) {
      throw new IllegalArgumentException("accountId length is invalid");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException("accountId must be visible ASCII without spaces");
      }
    }
    return value;
  }

  /** 单个账户的不可变持仓状态。 */
  public static final class AccountPositionSnapshotV1 {
    private final String accountId;
    private final long version;
    private final String payloadHash;
    private final List<PositionLotV1> lots;

    /**
     * 创建一个账户持仓快照。
     *
     * @param accountId 稳定账户标识
     * @param version 非负的已提交持仓版本
     * @param payloadHash 小写 SHA-256 所有者载荷哈希
     * @param lots 有序的已提交批次
     * @throws IllegalArgumentException 如果版本、哈希或列表无效
     */
    public AccountPositionSnapshotV1(
        String accountId, long version, String payloadHash, List<PositionLotV1> lots) {
      this.accountId = requireIdentifier(accountId);
      if (version < 0L) {
        throw new IllegalArgumentException("position version must be non-negative");
      }
      this.version = version;
      this.payloadHash = requireSha256(payloadHash);
      Objects.requireNonNull(lots, "lots");
      List<PositionLotV1> copied = new ArrayList<PositionLotV1>(lots.size());
      for (PositionLotV1 lot : lots) {
        copied.add(Objects.requireNonNull(lot, "lot"));
      }
      this.lots = Collections.unmodifiableList(copied);
    }

    /**
     * 返回所属账户标识。
     *
     * @return 可见 ASCII 账户 ID
     */
    public String accountId() {
      return accountId;
    }

    /**
     * 返回已提交持仓版本。
     *
     * @return 非负版本
     */
    public long version() {
      return version;
    }

    /**
     * 返回由所有者计算的载荷哈希。
     *
     * @return 小写 SHA-256 摘要
     */
    public String payloadHash() {
      return payloadHash;
    }

    /**
     * 返回精确的有序批次列表。
     *
     * @return 不可修改的批次
     */
    public List<PositionLotV1> lots() {
      return lots;
    }

    /** 比较每个账户持仓字段。 */
    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof AccountPositionSnapshotV1)) {
        return false;
      }
      AccountPositionSnapshotV1 that = (AccountPositionSnapshotV1) other;
      return version == that.version
          && accountId.equals(that.accountId)
          && payloadHash.equals(that.payloadHash)
          && lots.equals(that.lots);
    }

    /** 返回与 {@link #equals(Object)} 一致的哈希。 */
    @Override
    public int hashCode() {
      return Objects.hash(accountId, version, payloadHash, lots);
    }
  }

  private static String requireSha256(String value) {
    Objects.requireNonNull(value, "payloadHash");
    if (value.length() != 64) {
      throw new IllegalArgumentException("payloadHash must contain 64 lower-case hex digits");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException("payloadHash must contain 64 lower-case hex digits");
      }
    }
    return value;
  }
}
