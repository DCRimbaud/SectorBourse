// 不可变的确定性逐 tick 玩家预算分配曲线，含累计与相邻预算列表及曲线哈希。
// derive 由策略与每日预算推导曲线；create 重建时校验列表长度、单调性、差值一致且与策略 CDF 匹配。
// 构造时执行 validateAlgebra，任何不一致抛 IllegalArgumentException，哈希在构造末尾计算。
// 列表访问器返回防御性不可修改副本，equals 比较除内存哈希外的全部规范字段。

package org.sectorbourse.contracts.market.allocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RatePpm;

/** 不可变的确定性累计与逐 tick 玩家预算分配曲线。 */
public final class TickAllocationCurveV1 {
  private final TickAllocationPolicyV1 policy;
  private final List<Quantity> tickCumulativeBudget;
  private final List<Quantity> tickBudget;
  private final String curveHash;

  private TickAllocationCurveV1(
      TickAllocationPolicyV1 policy,
      List<Quantity> tickCumulativeBudget,
      List<Quantity> tickBudget) {
    this.policy = Objects.requireNonNull(policy, "policy");
    this.tickCumulativeBudget =
        TickAllocationContractText.immutableQuantities(
            tickCumulativeBudget, "tickCumulativeBudget");
    this.tickBudget = TickAllocationContractText.immutableQuantities(tickBudget, "tickBudget");
    validateAlgebra();
    this.curveHash = CanonicalTickAllocationHash.curve(this);
  }

  /**
   * 由单一策略和每日玩家预算推导出完整的分配曲线。
   *
   * @param policy 来源策略
   * @param dailyPlayerBudget 非负的冻结每日玩家预算
   * @return 不可变的确定性曲线
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws ArithmeticException 如果经检查的分配算术运算溢出
   */
  public static TickAllocationCurveV1 derive(
      TickAllocationPolicyV1 policy, Quantity dailyPlayerBudget) {
    Objects.requireNonNull(policy, "policy");
    List<Quantity> cumulative =
        CanonicalTickAllocationHash.cumulativeBudgets(policy, dailyPlayerBudget);
    List<Quantity> budgets = CanonicalTickAllocationHash.adjacentBudgets(cumulative);
    return new TickAllocationCurveV1(policy, cumulative, budgets);
  }

  /**
   * 重建并校验完整的分配曲线。
   *
   * @param policy 来源策略
   * @param tickCumulativeBudget 每个 tick 的累计玩家预算
   * @param tickBudget 每个 tick 的逐 tick 玩家预算
   * @return 不可变的已校验曲线
   * @throws NullPointerException 如果参数或列表元素为 {@code null}
   * @throws IllegalArgumentException 如果曲线与其策略不匹配
   */
  public static TickAllocationCurveV1 create(
      TickAllocationPolicyV1 policy,
      List<Quantity> tickCumulativeBudget,
      List<Quantity> tickBudget) {
    return new TickAllocationCurveV1(policy, tickCumulativeBudget, tickBudget);
  }

  /**
   * 返回模式版本。
   *
   * @return 固定的模式版本
   */
  public int schemaVersion() {
    return policy.schemaVersion();
  }

  /**
   * 返回规范编码版本。
   *
   * @return 固定的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return policy.canonicalEncodingVersion();
  }

  /**
   * 返回规范的标的标识。
   *
   * @return 标的标识
   */
  public String instrumentId() {
    return policy.instrumentId();
  }

  /**
   * 返回游戏日。
   *
   * @return 非负的游戏日
   */
  public long dayId() {
    return policy.dayId();
  }

  /**
   * 返回生成标识。
   *
   * @return 十位数字的生成标识
   */
  public String generationId() {
    return policy.generationId();
  }

  /**
   * 返回当日的 tick 数量。
   *
   * @return 正的 tick 数量
   */
  public int ticksPerDay() {
    return policy.ticksPerDay();
  }

  /**
   * 返回来源分配策略版本。
   *
   * @return 非负的策略版本
   */
  public long tickAllocationPolicyVersion() {
    return policy.tickAllocationPolicyVersion();
  }

  /**
   * 返回来源分配策略哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String tickAllocationPolicyHash() {
    return policy.policyHash();
  }

  /**
   * 返回不可变的累计玩家预算列表。
   *
   * @return 不可修改的累计预算列表
   */
  public List<Quantity> tickCumulativeBudget() {
    return Collections.unmodifiableList(new ArrayList<Quantity>(tickCumulativeBudget));
  }

  /**
   * 返回不可变的逐 tick 玩家预算列表。
   *
   * @return 不可修改的逐 tick 预算列表
   */
  public List<Quantity> tickBudget() {
    return Collections.unmodifiableList(new ArrayList<Quantity>(tickBudget));
  }

  /**
   * 返回不可变的归一化累计分配权重。
   *
   * @return 不可修改的归一化 ppm 曲线
   */
  public List<RatePpm> normalizedCumulativeAllocationPpm() {
    return CanonicalTickAllocationHash.normalizedCumulativeWeights(policy);
  }

  /**
   * 返回最终的累计玩家预算。
   *
   * @return 非负的每日玩家预算
   */
  public Quantity dailyPlayerBudget() {
    return tickCumulativeBudget.get(tickCumulativeBudget.size() - 1);
  }

  /**
   * 返回推导出的规范曲线哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String curveHash() {
    return curveHash;
  }

  /**
   * 比较除内存中哈希之外的每个规范字段。
   *
   * @param other 候选对象
   * @return 当每个规范字段都相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TickAllocationCurveV1)) {
      return false;
    }
    TickAllocationCurveV1 that = (TickAllocationCurveV1) other;
    return policy.equals(that.policy)
        && tickCumulativeBudget.equals(that.tickCumulativeBudget)
        && tickBudget.equals(that.tickBudget);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(policy, tickCumulativeBudget, tickBudget);
  }

  List<Quantity> rawTickCumulativeBudget() {
    return tickCumulativeBudget;
  }

  List<Quantity> rawTickBudget() {
    return tickBudget;
  }

  private void validateAlgebra() {
    int count = policy.ticksPerDay();
    if (tickCumulativeBudget.size() != count || tickBudget.size() != count) {
      throw new IllegalArgumentException("allocation lists must have ticksPerDay entries");
    }
    long previousCumulative = 0L;
    long budgetTotal = 0L;
    for (int index = 0; index < count; index++) {
      long cumulative = tickCumulativeBudget.get(index).units();
      long currentBudget = tickBudget.get(index).units();
      if (index > 0 && cumulative < previousCumulative) {
        throw new IllegalArgumentException("tickCumulativeBudget must be non-decreasing");
      }
      long expectedBudget =
          index == 0 ? cumulative : FixedPointMath.checkedSubtract(cumulative, previousCumulative);
      if (currentBudget != expectedBudget) {
        throw new IllegalArgumentException(
            "tickBudget must be the adjacent cumulative-budget difference");
      }
      budgetTotal = FixedPointMath.checkedAdd(budgetTotal, currentBudget);
      previousCumulative = cumulative;
    }
    if (budgetTotal != previousCumulative) {
      throw new IllegalArgumentException("tickBudget sum must equal final cumulative budget");
    }
    List<Quantity> expectedCumulative =
        CanonicalTickAllocationHash.cumulativeBudgets(policy, Quantity.ofUnits(previousCumulative));
    if (!expectedCumulative.equals(tickCumulativeBudget)) {
      throw new IllegalArgumentException(
          "tickCumulativeBudget must match the deterministic policy CDF");
    }
  }
}
