/*
 * 职责：保存 Rust 产出的 NPC 股票 bootstrap 估值政策版本、范围和规范哈希。
 * 边界：只承载不可变协议字段并核对文本/哈希格式，不校验政策范围，不计算市值、参考价、重定价或政策哈希。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;

/** NPC 股票 bootstrap 估值政策的只读元数据。 */
public final class NpcEquityBootstrapValuationPolicyV1 {
  private final String policyVersion;
  private final long minimumMarketCapCredits;
  private final long maximumMarketCapCredits;
  private final String policyHash;

  /** 创建经协议字段格式校验的估值政策元数据。 */
  public NpcEquityBootstrapValuationPolicyV1(
      String policyVersion,
      long minimumMarketCapCredits,
      long maximumMarketCapCredits,
      String policyHash) {
    this.policyVersion = requireText(policyVersion, "policyVersion");
    this.minimumMarketCapCredits = minimumMarketCapCredits;
    this.maximumMarketCapCredits = maximumMarketCapCredits;
    this.policyHash = requireSha256(policyHash, "policyHash");
  }

  /** 返回政策版本。 */
  public String policyVersion() {
    return policyVersion;
  }

  /** 返回模型市值闭区间下限。 */
  public long minimumMarketCapCredits() {
    return minimumMarketCapCredits;
  }

  /** 返回模型市值闭区间上限。 */
  public long maximumMarketCapCredits() {
    return maximumMarketCapCredits;
  }

  /** 返回 Rust 计算的规范政策哈希。 */
  public String policyHash() {
    return policyHash;
  }

  private static String requireText(String value, String field) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be blank");
    }
    return trimmed;
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
