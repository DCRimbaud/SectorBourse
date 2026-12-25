// 不可变的平衡账本交易值对象；身份、借贷平衡、规范排序与终止审计围栏均由 Rust ABI156 单源校验。
// postings() 与 copy() 只返回已投影不可变值的防御性副本。

package org.sectorbourse.contracts.ledger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import sxb.protocol.SxbContractClosureLedgerPostingRequestV1T;
import sxb.protocol.SxbContractClosureLedgerPostingResponseV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionRequestV1T;
import sxb.protocol.SxbContractClosureLedgerTransactionResponseV1T;

/**
 * 不可变的平衡账本交易。
 *
 * <p>构造器把字段交给 Rust ABI156 校验、排序并返回规范分录；Java 对象只保存不可变投影结果。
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
    this(
        toRequest(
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
            postings));
  }

  private LedgerTransaction(SxbContractClosureLedgerTransactionRequestV1T request) {
    SxbContractClosureLedgerTransactionResponseV1T projected =
        LedgerContractProtocolV1.transaction(Objects.requireNonNull(request, "request"));
    this.transactionId = request.getTransactionId();
    this.accountId = request.getAccountId();
    this.idempotencyKey = request.getIdempotencyKey();
    this.tick = request.getTick();
    this.kind = LedgerTransactionKind.valueOf(request.getKind());
    this.status = LedgerStatus.valueOf(request.getStatus());
    this.sourceEventId = request.getSourceEventId();
    this.sourceBusinessKey = request.getSourceBusinessKey();
    this.terminationBatchIdentityHash = request.getTerminationBatchIdentityHash();
    this.settlementCashflowVersion =
        request.getHasSettlementCashflowVersion() ? request.getSettlementCashflowVersion() : 0;
    SxbContractClosureLedgerPostingResponseV1T[] projectedPostings =
        Objects.requireNonNull(projected.getPostings(), "postings");
    LedgerPosting[] copied = new LedgerPosting[projectedPostings.length];
    for (int index = 0; index < projectedPostings.length; index++) {
      copied[index] =
          LedgerPosting.fromRustProjected(
              Objects.requireNonNull(projectedPostings[index], "posting"));
    }
    this.postings = Collections.unmodifiableList(java.util.Arrays.asList(copied));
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

  private static SxbContractClosureLedgerTransactionRequestV1T toRequest(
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
    SxbContractClosureLedgerTransactionRequestV1T request =
        new SxbContractClosureLedgerTransactionRequestV1T();
    request.setTransactionId(Objects.requireNonNull(transactionId, "transactionId"));
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setIdempotencyKey(Objects.requireNonNull(idempotencyKey, "idempotencyKey"));
    request.setTick(tick);
    request.setKind(Objects.requireNonNull(kind, "kind").name());
    request.setStatus(Objects.requireNonNull(status, "status").name());
    request.setSourceEventId(sourceEventId);
    request.setSourceBusinessKey(sourceBusinessKey);
    request.setTerminationBatchIdentityHash(terminationBatchIdentityHash);
    request.setHasSettlementCashflowVersion(settlementCashflowVersion != 0);
    request.setSettlementCashflowVersion(settlementCashflowVersion);
    Objects.requireNonNull(postings, "postings");
    SxbContractClosureLedgerPostingRequestV1T[] encoded =
        new SxbContractClosureLedgerPostingRequestV1T[postings.size()];
    for (int index = 0; index < postings.size(); index++) {
      encoded[index] = Objects.requireNonNull(postings.get(index), "posting").toWire();
    }
    request.setPostings(encoded);
    return request;
  }
}
