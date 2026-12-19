// 不可变的平衡账本交易值对象，每笔交易恰好属于一个账户，可安全用作仅追加账本记录。
// 构造时复制并按规范排序分录，要求至少两行、无重复行、借贷总额相等；身份字段经 LedgerContractText 校验长度与格式。
// 终止围栏不变量：terminationBatchIdentityHash 与正的 settlementCashflowVersion 必须成对出现，TERMINATION_SETTLEMENT
// 必须携带完整围栏，且每条分录重复相同的哈希与版本。
// 携带围栏时 sourceBusinessKey 必须等于 sector_bourse.termination-batch/<哈希>/v<版本> 的规范形式，否则拒绝。
// postings() 与 copy() 返回防御性副本；equals/hashCode 覆盖全部字段与规范分录，toString 仅用于诊断、不参与确定性哈希。

package org.sectorbourse.contracts.ledger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * 不可变的平衡账本交易。
 *
 * <p>每笔交易恰好属于一个账户。构造器会复制并按规范排序 分录，拒绝重复行，拒绝少于两行的情况，并要求借贷 完全相等。终止交易必须在交易本身及每条分录上携带一个身份哈希和正的现金流版本，
 * 且其源业务键必须能够从这些值重建。 这些检查使暴露的对象可安全地用作仅追加的账本记录， 而不会存在隐藏的可变性。
 */
public final class LedgerTransaction {
  /** 拥有此交易的稳定账户身份。 */
  private final String accountId;

  /** 稳定的交易身份。 */
  private final String transactionId;

  /** 命令重试所使用的稳定幂等键。 */
  private final String idempotencyKey;

  /** 非负的模拟 tick。 */
  private final long tick;

  /** 交易的业务原因。 */
  private final LedgerTransactionKind kind;

  /** 已持久化的交易生命周期状态。 */
  private final LedgerStatus status;

  /** 可选的上游事件身份。 */
  private final String sourceEventId;

  /** 可选的稳定业务源身份。 */
  private final String sourceBusinessKey;

  /** 可选的、由每条分录共享的终止批次身份。 */
  private final String terminationBatchIdentityHash;

  /** 可选的正数结算现金流版本；零表示不存在。 */
  private final int settlementCashflowVersion;

  /** 按规范排序的不可变分录。 */
  private final List<LedgerPosting> postings;

  /**
   * 创建不带终止审计元数据的交易。
   *
   * @param transactionId 稳定的交易身份
   * @param accountId 稳定的所属账户身份
   * @param idempotencyKey 稳定的命令幂等键
   * @param tick 非负的模拟 tick
   * @param kind 业务原因
   * @param status 已持久化的生命周期状态
   * @param sourceEventId 可选的上游事件身份
   * @param sourceBusinessKey 可选的稳定业务源身份
   * @param postings 账本行
   * @throws NullPointerException 当必需参数或分录为 {@code null} 时
   * @throws IllegalArgumentException 当身份格式错误、分录不足、 重复、不平衡或无效时
   */
  public LedgerTransaction(
      String transactionId,
      String accountId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      LedgerStatus status,
      String sourceEventId,
      String sourceBusinessKey,
      List<LedgerPosting> postings) {
    this(
        transactionId,
        accountId,
        idempotencyKey,
        tick,
        kind,
        status,
        sourceEventId,
        sourceBusinessKey,
        null,
        0,
        postings);
  }

  /**
   * 创建带可选终止审计元数据的交易。
   *
   * @param transactionId 稳定的交易身份
   * @param accountId 稳定的所属账户身份
   * @param idempotencyKey 稳定的命令幂等键
   * @param tick 非负的模拟 tick
   * @param kind 业务原因
   * @param status 已持久化的生命周期状态
   * @param sourceEventId 可选的上游事件身份
   * @param sourceBusinessKey 可选的稳定业务源身份
   * @param terminationBatchIdentityHash 可选的小写 SHA-256 终止身份
   * @param settlementCashflowVersion 可选的正数结算版本，不存在时为零
   * @param postings 账本行
   * @throws NullPointerException 当必需参数或分录为 {@code null} 时
   * @throws IllegalArgumentException 当身份格式错误、分录不足、 重复、不平衡或无效，或终止审计元数据不一致时
   */
  public LedgerTransaction(
      String transactionId,
      String accountId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      LedgerStatus status,
      String sourceEventId,
      String sourceBusinessKey,
      String terminationBatchIdentityHash,
      int settlementCashflowVersion,
      List<LedgerPosting> postings) {
    this.transactionId = LedgerContractText.requireIdentifier(transactionId, "transactionId", 128);
    this.accountId = LedgerContractText.requireIdentifier(accountId, "accountId", 64);
    this.idempotencyKey =
        LedgerContractText.requireIdentifier(idempotencyKey, "idempotencyKey", 256);
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    this.tick = tick;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.status = Objects.requireNonNull(status, "status");
    this.sourceEventId = LedgerContractText.optionalIdentifier(sourceEventId, "sourceEventId", 128);
    this.sourceBusinessKey =
        LedgerContractText.optionalIdentifier(sourceBusinessKey, "sourceBusinessKey", 256);
    this.terminationBatchIdentityHash =
        terminationBatchIdentityHash == null
            ? null
            : LedgerContractText.requireSha256(
                terminationBatchIdentityHash, "terminationBatchIdentityHash");
    if (settlementCashflowVersion < 0) {
      throw new IllegalArgumentException("settlementCashflowVersion must be non-negative");
    }
    this.settlementCashflowVersion = settlementCashflowVersion;
    this.postings = canonicalPostings(postings);
    validateBalance();
    validateTerminationFence();
  }

  /**
   * 返回稳定的所属账户身份。
   *
   * @return 可见 ASCII 的账户身份
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回稳定的交易身份。
   *
   * @return 可见 ASCII 的交易身份
   */
  public String transactionId() {
    return transactionId;
  }

  /**
   * 返回稳定的幂等键。
   *
   * @return 可见 ASCII 的幂等键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回模拟 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回业务交易类型。
   *
   * @return 不可变的类型
   */
  public LedgerTransactionKind kind() {
    return kind;
  }

  /**
   * 返回已持久化的交易状态。
   *
   * @return 不可变的状态
   */
  public LedgerStatus status() {
    return status;
  }

  /**
   * 返回可选的上游事件身份。
   *
   * @return 可选的可见 ASCII 源事件身份
   */
  public Optional<String> sourceEventId() {
    return Optional.ofNullable(sourceEventId);
  }

  /**
   * 返回可选的稳定业务源身份。
   *
   * @return 可选的可见 ASCII 源业务身份
   */
  public Optional<String> sourceBusinessKey() {
    return Optional.ofNullable(sourceBusinessKey);
  }

  /**
   * 返回可选的终止批次身份围栏。
   *
   * @return 可选的小写 SHA-256 哈希
   */
  public Optional<String> terminationBatchIdentityHash() {
    return Optional.ofNullable(terminationBatchIdentityHash);
  }

  /**
   * 返回可选的正数结算现金流版本。
   *
   * @return 可选的结算版本
   */
  public OptionalInt settlementCashflowVersion() {
    return settlementCashflowVersion > 0
        ? OptionalInt.of(settlementCashflowVersion)
        : OptionalInt.empty();
  }

  /**
   * 返回按规范排序的分录的防御性不可变副本。
   *
   * @return 不可修改的分录列表
   */
  public List<LedgerPosting> postings() {
    return Collections.unmodifiableList(new ArrayList<LedgerPosting>(postings));
  }

  /**
   * 返回此交易的防御性不可变副本。
   *
   * @return 具有相同载荷的独立交易值
   */
  public LedgerTransaction copy() {
    return new LedgerTransaction(
        transactionId,
        accountId,
        idempotencyKey,
        tick,
        kind,
        status,
        sourceEventId,
        sourceBusinessKey,
        terminationBatchIdentityHash,
        settlementCashflowVersion,
        postings);
  }

  /**
   * 按稳定交易身份比较已持久化的交易字段。
   *
   * @param other 候选对象
   * @return 当每个字段和规范分录都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerTransaction)) {
      return false;
    }
    LedgerTransaction that = (LedgerTransaction) other;
    return tick == that.tick
        && settlementCashflowVersion == that.settlementCashflowVersion
        && accountId.equals(that.accountId)
        && transactionId.equals(that.transactionId)
        && idempotencyKey.equals(that.idempotencyKey)
        && kind == that.kind
        && status == that.status
        && Objects.equals(sourceEventId, that.sourceEventId)
        && Objects.equals(sourceBusinessKey, that.sourceBusinessKey)
        && Objects.equals(terminationBatchIdentityHash, that.terminationBatchIdentityHash)
        && postings.equals(that.postings);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        transactionId,
        idempotencyKey,
        tick,
        kind,
        status,
        sourceEventId,
        sourceBusinessKey,
        terminationBatchIdentityHash,
        settlementCashflowVersion,
        postings);
  }

  /**
   * 返回诊断表示；确定性哈希不使用此方法。
   *
   * @return 交易摘要
   */
  @Override
  public String toString() {
    return "LedgerTransaction{"
        + "accountId="
        + accountId
        + ", transactionId="
        + transactionId
        + ", idempotencyKey="
        + idempotencyKey
        + ", tick="
        + tick
        + ", kind="
        + kind
        + ", status="
        + status
        + ", sourceEventId="
        + sourceEventId
        + ", sourceBusinessKey="
        + sourceBusinessKey
        + ", terminationBatchIdentityHash="
        + terminationBatchIdentityHash
        + ", settlementCashflowVersion="
        + settlementCashflowVersion
        + ", postings="
        + postings
        + '}';
  }

  private static List<LedgerPosting> canonicalPostings(List<LedgerPosting> source) {
    Objects.requireNonNull(source, "postings");
    List<LedgerPosting> copied = new ArrayList<LedgerPosting>(source.size());
    for (LedgerPosting posting : source) {
      copied.add(Objects.requireNonNull(posting, "posting"));
    }
    if (copied.size() < 2) {
      throw new IllegalArgumentException("A ledger transaction requires at least two postings");
    }
    Collections.sort(copied);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).equals(copied.get(index))) {
        throw new IllegalArgumentException("Duplicate ledger posting");
      }
    }
    return Collections.unmodifiableList(copied);
  }

  private void validateBalance() {
    Money debitTotal = Money.zero();
    Money creditTotal = Money.zero();
    for (LedgerPosting posting : postings) {
      debitTotal = debitTotal.plus(posting.debit());
      creditTotal = creditTotal.plus(posting.credit());
    }
    if (!debitTotal.equals(creditTotal)) {
      throw new IllegalArgumentException("Ledger transaction is not balanced");
    }
  }

  private void validateTerminationFence() {
    boolean transactionHasHash = terminationBatchIdentityHash != null;
    if (transactionHasHash != (settlementCashflowVersion > 0)) {
      throw new IllegalArgumentException("Transaction termination hash and version must be paired");
    }
    if (kind == LedgerTransactionKind.TERMINATION_SETTLEMENT && !transactionHasHash) {
      throw new IllegalArgumentException(
          "TERMINATION_SETTLEMENT requires a complete termination audit fence");
    }
    for (LedgerPosting posting : postings) {
      boolean postingHasHash = posting.terminationBatchIdentityHash().isPresent();
      if (transactionHasHash != postingHasHash) {
        throw new IllegalArgumentException("Every posting must repeat the transaction audit fence");
      }
      if (transactionHasHash) {
        boolean sameHash =
            terminationBatchIdentityHash.equals(posting.terminationBatchIdentityHash().get());
        boolean sameVersion =
            settlementCashflowVersion == posting.settlementCashflowVersion().getAsInt();
        if (!sameHash || !sameVersion) {
          throw new IllegalArgumentException("Posting audit fence differs from its transaction");
        }
      }
    }
    if (transactionHasHash) {
      String expectedSource =
          "sector_bourse.termination-batch/"
              + terminationBatchIdentityHash
              + "/v"
              + settlementCashflowVersion;
      if (!expectedSource.equals(sourceBusinessKey)) {
        throw new IllegalArgumentException("Termination sourceBusinessKey is not canonical");
      }
    }
  }
}
