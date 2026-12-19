// 开盘余额意图：组合不可变请求、生命周期状态、可选认领和意图哈希。
// 只有 PREPARED 可转为 APPLIED 或 ABANDONED；应用态必须携带匹配的已过账认领。
package org.sectorbourse.contracts.opening;

import java.util.Objects;
import java.util.Optional;

/**
 * 不可变的持久化意图，冻结一个明确的期初余额请求。
 *
 * <p>意图标识仅由认领键派生。其冻结证据哈希绑定每一个 请求载荷字段，而其当前意图哈希还绑定生命周期状态和已应用的 认领。一旦 PREPARED
 * 持久化，重试必须加载此对象，而不是从新的游戏日、钱包观察或源证据扫描重建请求 。
 */
public final class OpeningBalanceIntentV1 {
  private final OpeningBalanceClaimRequestV1 request;
  private final OpeningBalanceIntentStatusV1 status;
  private final OpeningBalanceClaimV1 claim;
  private final String intentId;
  private final String frozenEvidenceHash;
  private final String intentHash;

  /**
   * 重建一个完全校验过的持久化意图。
   *
   * @param request 冻结的期初请求
   * @param status 持久化生命周期状态
   * @param claim APPLIED 时为已应用的认领，PREPARED 和 ABANDONED 时为 {@code null}
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果状态证据不一致
   */
  public OpeningBalanceIntentV1(
      OpeningBalanceClaimRequestV1 request,
      OpeningBalanceIntentStatusV1 status,
      OpeningBalanceClaimV1 claim) {
    this.request = Objects.requireNonNull(request, "request");
    this.status = Objects.requireNonNull(status, "status");
    this.claim = claim;
    if (status == OpeningBalanceIntentStatusV1.APPLIED && claim == null) {
      throw new IllegalArgumentException("APPLIED intent requires a posted claim");
    }
    if (status != OpeningBalanceIntentStatusV1.APPLIED && claim != null) {
      throw new IllegalArgumentException("Only APPLIED intent may carry a posted claim");
    }
    if (claim != null && !claim.matches(request)) {
      throw new IllegalArgumentException("Applied claim must match the frozen request");
    }
    this.intentId = intentIdForClaimKey(request.claimKey());
    this.frozenEvidenceHash = OpeningBalanceCanonicalHash.frozenEvidence(request);
    this.intentHash = OpeningBalanceCanonicalHash.intent(this);
  }

  /**
   * 在任何账本提交之前创建 PREPARED 意图。
   *
   * @param request 精确的明确期初请求
   * @return 不可变的 PREPARED 意图
   * @throws NullPointerException 如果 {@code request} 为 {@code null}
   */
  public static OpeningBalanceIntentV1 prepared(OpeningBalanceClaimRequestV1 request) {
    return new OpeningBalanceIntentV1(request, OpeningBalanceIntentStatusV1.PREPARED, null);
  }

  /**
   * 返回一个认领键的确定性意图标识。
   *
   * @param claimKey 小写 SHA-256 认领键
   * @return 确定性的可见 ASCII 意图标识
   * @throws IllegalArgumentException 如果 {@code claimKey} 不是小写 SHA-256 值
   */
  public static String intentIdForClaimKey(String claimKey) {
    return "opening-intent-" + OpeningBalanceContractText.requireSha256(claimKey, "claimKey");
  }

  /**
   * 返回精确的冻结期初请求。
   *
   * @return 不可变请求
   */
  public OpeningBalanceClaimRequestV1 request() {
    return request;
  }

  /**
   * 返回持久化生命周期状态。
   *
   * @return 意图状态
   */
  public OpeningBalanceIntentStatusV1 status() {
    return status;
  }

  /**
   * 返回 APPLIED 意图对应的已过账认领。
   *
   * @return 可选的已过账认领
   */
  public Optional<OpeningBalanceClaimV1> claim() {
    return Optional.ofNullable(claim);
  }

  /**
   * 返回确定性意图标识。
   *
   * @return 可见 ASCII 意图标识
   */
  public String intentId() {
    return intentId;
  }

  /**
   * 返回不可变请求证据的规范哈希。
   *
   * @return 小写 SHA-256 冻结证据哈希
   */
  public String frozenEvidenceHash() {
    return frozenEvidenceHash;
  }

  /**
   * 返回请求、状态和已应用认领的规范哈希。
   *
   * @return 小写 SHA-256 意图哈希
   */
  public String intentHash() {
    return intentHash;
  }

  /**
   * 测试候选请求是否与冻结请求完全匹配。
   *
   * @param candidate 候选期初请求
   * @return 当每个冻结请求字段都相等时为 {@code true}
   */
  public boolean matches(OpeningBalanceClaimRequestV1 candidate) {
    return request.equals(candidate);
  }

  /**
   * 将此 PREPARED 意图推进为 APPLIED，并附带一个匹配的认领。
   *
   * @param appliedClaim 已过账或过账为零的认领
   * @return 不可变的 APPLIED 意图
   * @throws NullPointerException 如果 {@code appliedClaim} 为 {@code null}
   * @throws IllegalStateException 如果此意图不是 PREPARED
   * @throws IllegalArgumentException 如果认领与冻结请求不匹配
   */
  public OpeningBalanceIntentV1 applied(OpeningBalanceClaimV1 appliedClaim) {
    if (status != OpeningBalanceIntentStatusV1.PREPARED) {
      throw new IllegalStateException("Only PREPARED intents may transition to APPLIED");
    }
    Objects.requireNonNull(appliedClaim, "appliedClaim");
    return new OpeningBalanceIntentV1(request, OpeningBalanceIntentStatusV1.APPLIED, appliedClaim);
  }

  /**
   * 将此 PREPARED 意图推进为 ABANDONED，不授权任何账本操作。
   *
   * @return 不可变的 ABANDONED 意图
   * @throws IllegalStateException 如果此意图不是 PREPARED
   */
  public OpeningBalanceIntentV1 abandoned() {
    if (status != OpeningBalanceIntentStatusV1.PREPARED) {
      throw new IllegalStateException("Only PREPARED intents may transition to ABANDONED");
    }
    return new OpeningBalanceIntentV1(request, OpeningBalanceIntentStatusV1.ABANDONED, null);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OpeningBalanceIntentV1)) {
      return false;
    }
    OpeningBalanceIntentV1 that = (OpeningBalanceIntentV1) other;
    return status == that.status
        && request.equals(that.request)
        && Objects.equals(claim, that.claim);
  }

  @Override
  public int hashCode() {
    return Objects.hash(request, status, claim);
  }
}
