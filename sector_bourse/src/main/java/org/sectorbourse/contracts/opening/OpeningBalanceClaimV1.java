// 已过账期初余额认领的不可变投影，工厂方法强制正数金额对应 POSTED、零金额对应 POSTED_ZERO。
// 构造时计算规范哈希 claimHash，用于重放检测与投影一致性比对；正数认领必须携带确定性账簿事务标识。
// equals 与 hashCode 基于请求、状态与账簿事务标识，matches() 用于同键不同载荷的冲突判定。
// 线程安全：所有字段为 final，可跨线程自由共享。

package org.sectorbourse.contracts.opening;

import java.util.Objects;
import java.util.Optional;

/** 一个期初余额认领的不可变已过账投影。 */
public final class OpeningBalanceClaimV1 {
  private final OpeningBalanceClaimRequestV1 request;
  private final OpeningBalanceClaimStatusV1 status;
  private final String ledgerTransactionId;
  private final String claimHash;

  /**
   * 创建一个带一条确定性账务交易的已过账认领。
   *
   * @param request 正数期初请求
   * @return 不可变的已过账认领
   * @throws IllegalArgumentException 如果请求金额不是正数
   */
  public static OpeningBalanceClaimV1 posted(OpeningBalanceClaimRequestV1 request) {
    Objects.requireNonNull(request, "request");
    if (!request.amount().isPositive()) {
      throw new IllegalArgumentException("POSTED requires a positive opening amount");
    }
    return new OpeningBalanceClaimV1(
        request, OpeningBalanceClaimStatusV1.POSTED, request.transactionId());
  }

  /**
   * 创建一个不带账务交易的已过账零值认领。
   *
   * @param request 零值期初请求
   * @return 不可变的已过账零值认领
   * @throws IllegalArgumentException 如果请求金额不是零
   */
  public static OpeningBalanceClaimV1 postedZero(OpeningBalanceClaimRequestV1 request) {
    Objects.requireNonNull(request, "request");
    if (!request.amount().isZero()) {
      throw new IllegalArgumentException("POSTED_ZERO requires a zero opening amount");
    }
    return new OpeningBalanceClaimV1(request, OpeningBalanceClaimStatusV1.POSTED_ZERO, null);
  }

  private OpeningBalanceClaimV1(
      OpeningBalanceClaimRequestV1 request,
      OpeningBalanceClaimStatusV1 status,
      String ledgerTransactionId) {
    this.request = Objects.requireNonNull(request, "request");
    this.status = Objects.requireNonNull(status, "status");
    this.ledgerTransactionId = ledgerTransactionId;
    this.claimHash = OpeningBalanceCanonicalHash.claim(this);
  }

  /**
   * 返回保留的请求载荷。
   *
   * @return 不可变的期初请求
   */
  public OpeningBalanceClaimRequestV1 request() {
    return request;
  }

  /**
   * 返回持久化的认领状态。
   *
   * @return posted 或 posted-zero 状态
   */
  public OpeningBalanceClaimStatusV1 status() {
    return status;
  }

  /**
   * 返回正数认领的确定性账务交易标识。
   *
   * @return 可选的账务交易标识
   */
  public Optional<String> ledgerTransactionId() {
    return Optional.ofNullable(ledgerTransactionId);
  }

  /**
   * 返回规范的认领投影哈希。
   *
   * @return 小写 SHA-256 认领哈希
   */
  public String claimHash() {
    return claimHash;
  }

  /**
   * 测试请求是否具有完全相同的期初载荷。
   *
   * @param candidate 候选请求
   * @return 当每个请求字段都相等时返回 {@code true}
   */
  public boolean matches(OpeningBalanceClaimRequestV1 candidate) {
    return request.equals(candidate);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OpeningBalanceClaimV1)) {
      return false;
    }
    OpeningBalanceClaimV1 that = (OpeningBalanceClaimV1) other;
    return status == that.status
        && request.equals(that.request)
        && Objects.equals(ledgerTransactionId, that.ledgerTransactionId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(request, status, ledgerTransactionId);
  }
}
