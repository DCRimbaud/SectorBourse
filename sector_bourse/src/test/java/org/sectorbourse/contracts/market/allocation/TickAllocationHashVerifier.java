// 对 tick 分配策略与曲线重算规范哈希并与存储哈希比较的校验入口。
// verifyPolicy/verifyCurve 返回不可变的 VerificationResultV1，仅含 match 布尔结果。
// 存储与重算哈希均先经 requireHashRef 格式校验，不匹配不抛异常而以结果表达。

package org.sectorbourse.contracts.market.allocation;

import java.util.Objects;

/** 针对 tick 分配策略与曲线契约的类型化对象本地哈希重算。 */
public final class TickAllocationHashVerifier {

  /** 禁止实例化。 */
  private TickAllocationHashVerifier() {}

  /**
   * 重算单个策略的规范哈希。
   *
   * @param value 待哈希的策略
   * @return 小写 SHA-256 值
   * @throws NullPointerException 若 {@code value} 为 {@code null}
   */
  public static String recomputePolicyHash(TickAllocationPolicyV1 value) {
    return CanonicalTickAllocationHash.policy(Objects.requireNonNull(value, "value"));
  }

  /**
   * 重算单条曲线的规范哈希。
   *
   * @param value 待哈希的曲线
   * @return 小写 SHA-256 值
   * @throws NullPointerException 若 {@code value} 为 {@code null}
   */
  public static String recomputeCurveHash(TickAllocationCurveV1 value) {
    return CanonicalTickAllocationHash.curve(Objects.requireNonNull(value, "value"));
  }

  /**
   * 针对存储的规范哈希校验策略。
   *
   * @param value 待校验的策略
   * @return 不可变的校验结果
   * @throws NullPointerException 若 {@code value} 为 {@code null}
   */
  public static VerificationResultV1 verifyPolicy(TickAllocationPolicyV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(value.policyHash(), recomputePolicyHash(value));
  }

  /**
   * 针对存储的规范哈希校验曲线。
   *
   * @param value 待校验的曲线
   * @return 不可变的校验结果
   * @throws NullPointerException 若 {@code value} 为 {@code null}
   */
  public static VerificationResultV1 verifyCurve(TickAllocationCurveV1 value) {
    Objects.requireNonNull(value, "value");
    return verify(value.curveHash(), recomputeCurveHash(value));
  }

  private static VerificationResultV1 verify(String stored, String recomputed) {
    TickAllocationContractText.requireHashRef(stored, "storedHash");
    TickAllocationContractText.requireHashRef(recomputed, "recomputedHash");
    return new VerificationResultV1(stored.equals(recomputed));
  }

  /** 不可变的对象本地哈希比较结果。 */
  public static final class VerificationResultV1 {
    private final boolean match;

    private VerificationResultV1(boolean match) {
      this.match = match;
    }

    /**
     * 返回存储哈希与重算哈希是否匹配。
     *
     * @return 哈希匹配时为 {@code true}
     */
    public boolean match() {
      return match;
    }
  }
}
