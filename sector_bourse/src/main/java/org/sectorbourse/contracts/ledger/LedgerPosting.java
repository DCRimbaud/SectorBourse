// 不可变的单边账簿行：借、贷金额必须恰好一边严格为正，另一边为零。
// 拒绝负值、双边行、零行及 CASH_CONTROL 控制账户过账；可选数量须为正整数且依赖 instrumentId。
// 终止批次 SHA-256 哈希与结算现金流版本必须成对出现，二者均存在或均不存在。
// compareTo 按账户、借贷金额、工具、数量、终止哈希、结算版本、备注键的规范顺序比较，
// equals/hashCode 覆盖全部持久化字段；toString 仅用于诊断，不参与确定性哈希。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * 不可变的单边账簿行。
 *
 * <p>{@code debit} 和 {@code credit} 中必须恰好有一个严格为正，另一个必须 为零。负值、双边行、零行、重复的审计元数据不匹配， 以及所有 {@link
 * AccountCode#CASH_CONTROL} 过账均被拒绝。可选数量为正的 整单位数量；带符号的头寸方向保留在账户代码和过账方向中。
 */
public final class LedgerPosting implements Comparable<LedgerPosting> {
  /** 此行影响的账户。 */
  private final AccountCode accountCode;

  /** 非负借方金额；恰好一边为正。 */
  private final Money debit;

  /** 非负贷方金额；恰好一边为正。 */
  private final Money credit;

  /** 与该过账关联的可选工具标识。 */
  private final String instrumentId;

  /** 可选的正整单位数量；零表示不存在。 */
  private final long quantity;

  /** 可选的终止批次标识围栏，由终止批次中的所有行共享。 */
  private final String terminationBatchIdentityHash;

  /** 可选的正结算现金流版本；零表示不存在。 */
  private final int settlementCashflowVersion;

  /** 可选的稳定资源键或诊断备注标识。 */
  private final String memoKey;

  /**
   * 创建不带可选工具或审计元数据的借方过账。
   *
   * @param accountCode 要借记的账户
   * @param amount 严格为正的借方金额
   * @return 不可变的借方过账
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果金额不严格为正或账户为 不可过账
   */
  public static LedgerPosting debit(AccountCode accountCode, Money amount) {
    return new LedgerPosting(accountCode, amount, Money.zero(), null, 0L, null, 0, null);
  }

  /**
   * 创建不带可选工具或审计元数据的贷方过账。
   *
   * @param accountCode 要贷记的账户
   * @param amount 严格为正的贷方金额
   * @return 不可变的贷方过账
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws IllegalArgumentException 如果金额不严格为正或账户为 不可过账
   */
  public static LedgerPosting credit(AccountCode accountCode, Money amount) {
    return new LedgerPosting(accountCode, Money.zero(), amount, null, 0L, null, 0, null);
  }

  /**
   * 创建经过完整校验的过账行。
   *
   * @param accountCode 此行影响的账户
   * @param debit 非负借方金额
   * @param credit 非负贷方金额
   * @param instrumentId 可选的可见 ASCII 工具标识
   * @param quantity 可选的正整单位数量，不存在时为零
   * @param terminationBatchIdentityHash 可选的小写 SHA-256 终止标识
   * @param settlementCashflowVersion 可选的正结算版本，不存在时为零
   * @param memoKey 可选的可见 ASCII 备注或资源键
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果两边不是恰好一个正值、账户 不可过账、数量无效、可选文本格式错误，或审计元数据仅 部分存在
   */
  public LedgerPosting(
      AccountCode accountCode,
      Money debit,
      Money credit,
      String instrumentId,
      long quantity,
      String terminationBatchIdentityHash,
      int settlementCashflowVersion,
      String memoKey) {
    this.accountCode = Objects.requireNonNull(accountCode, "accountCode");
    this.debit = Objects.requireNonNull(debit, "debit");
    this.credit = Objects.requireNonNull(credit, "credit");
    if (accountCode.isControlAccount()) {
      throw new IllegalArgumentException("CASH_CONTROL must not appear in ledger postings");
    }
    if (debit.isNegative() || credit.isNegative()) {
      throw new IllegalArgumentException("Ledger posting amounts must be non-negative");
    }
    boolean debitPositive = debit.isPositive();
    boolean creditPositive = credit.isPositive();
    if (debitPositive == creditPositive) {
      throw new IllegalArgumentException("Exactly one posting side must be strictly positive");
    }
    this.instrumentId = LedgerContractText.optionalIdentifier(instrumentId, "instrumentId", 128);
    if (quantity < 0L) {
      throw new IllegalArgumentException("quantity must be non-negative");
    }
    if (quantity > 0L && this.instrumentId == null) {
      throw new IllegalArgumentException("quantity requires instrumentId");
    }
    this.quantity = quantity;
    this.terminationBatchIdentityHash =
        terminationBatchIdentityHash == null
            ? null
            : LedgerContractText.requireSha256(
                terminationBatchIdentityHash, "terminationBatchIdentityHash");
    if (settlementCashflowVersion < 0) {
      throw new IllegalArgumentException("settlementCashflowVersion must be non-negative");
    }
    if ((this.terminationBatchIdentityHash == null) != (settlementCashflowVersion == 0)) {
      throw new IllegalArgumentException("Termination hash and settlement version must be paired");
    }
    this.settlementCashflowVersion = settlementCashflowVersion;
    this.memoKey = LedgerContractText.optionalIdentifier(memoKey, "memoKey", 128);
  }

  /**
   * 返回受影响的账户。
   *
   * @return 不可变的账户代码
   */
  public AccountCode accountCode() {
    return accountCode;
  }

  /**
   * 返回借方金额。
   *
   * @return 非负借方金额
   */
  public Money debit() {
    return debit;
  }

  /**
   * 返回贷方金额。
   *
   * @return 非负贷方金额
   */
  public Money credit() {
    return credit;
  }

  /**
   * 返回可选的工具标识。
   *
   * @return 可选的可见 ASCII 工具标识
   */
  public Optional<String> instrumentId() {
    return Optional.ofNullable(instrumentId);
  }

  /**
   * 返回可选的正整单位数量。
   *
   * @return 可选数量
   */
  public OptionalLong quantity() {
    return quantity > 0L ? OptionalLong.of(quantity) : OptionalLong.empty();
  }

  /**
   * 返回可选的终止批次标识围栏。
   *
   * @return 可选的小写 SHA-256 哈希
   */
  public Optional<String> terminationBatchIdentityHash() {
    return Optional.ofNullable(terminationBatchIdentityHash);
  }

  /**
   * 返回可选的正结算现金流版本。
   *
   * @return 可选的结算版本
   */
  public OptionalInt settlementCashflowVersion() {
    return settlementCashflowVersion > 0
        ? OptionalInt.of(settlementCashflowVersion)
        : OptionalInt.empty();
  }

  /**
   * 返回可选的备注或资源键。
   *
   * @return 可选的可见 ASCII 备注键
   */
  public Optional<String> memoKey() {
    return Optional.ofNullable(memoKey);
  }

  /**
   * 以与区域设置无关的规范顺序比较所有持久化字段。
   *
   * @param other 要比较的过账
   * @return 按规范字段顺序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(LedgerPosting other) {
    Objects.requireNonNull(other, "other");
    int comparison = accountCode.compareTo(other.accountCode);
    if (comparison != 0) {
      return comparison;
    }
    comparison = debit.compareTo(other.debit);
    if (comparison != 0) {
      return comparison;
    }
    comparison = credit.compareTo(other.credit);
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
    comparison = compareOptional(terminationBatchIdentityHash, other.terminationBatchIdentityHash);
    if (comparison != 0) {
      return comparison;
    }
    comparison = Integer.compare(settlementCashflowVersion, other.settlementCashflowVersion);
    if (comparison != 0) {
      return comparison;
    }
    return compareOptional(memoKey, other.memoKey);
  }

  /**
   * 比较所有持久化的过账字段。
   *
   * @param other 候选对象
   * @return 当所有过账字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerPosting)) {
      return false;
    }
    LedgerPosting that = (LedgerPosting) other;
    return quantity == that.quantity
        && settlementCashflowVersion == that.settlementCashflowVersion
        && accountCode == that.accountCode
        && debit.equals(that.debit)
        && credit.equals(that.credit)
        && Objects.equals(instrumentId, that.instrumentId)
        && Objects.equals(terminationBatchIdentityHash, that.terminationBatchIdentityHash)
        && Objects.equals(memoKey, that.memoKey);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountCode,
        debit,
        credit,
        instrumentId,
        quantity,
        terminationBatchIdentityHash,
        settlementCashflowVersion,
        memoKey);
  }

  /**
   * 返回诊断表示；确定性哈希不使用此方法。
   *
   * @return 过账摘要
   */
  @Override
  public String toString() {
    return "LedgerPosting{"
        + "accountCode="
        + accountCode
        + ", debit="
        + debit
        + ", credit="
        + credit
        + ", instrumentId="
        + instrumentId
        + ", quantity="
        + quantity
        + ", terminationBatchIdentityHash="
        + terminationBatchIdentityHash
        + ", settlementCashflowVersion="
        + settlementCashflowVersion
        + ", memoKey="
        + memoKey
        + '}';
  }

  private static int compareOptional(String left, String right) {
    if (left == null) {
      return right == null ? 0 : -1;
    }
    return right == null ? 1 : left.compareTo(right);
  }
}
