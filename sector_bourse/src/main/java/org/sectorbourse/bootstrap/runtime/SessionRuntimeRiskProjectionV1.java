/*
 * 职责：声明已提交股票风险的读取与纯投影端口，并把参数校验集中在一个薄委托入口。
 * 边界：不包含保证金公式、持仓聚合、标记选择或本地回退；真实计算必须由注入的 Rust 端口完成。
 * 失败语义：未绑定评估端口时抛出 IllegalStateException，禁止伪造零值、空快照或其他回退结果。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;

/** 已提交股票风险的端口声明与 fail-closed 委托入口。 */
public final class SessionRuntimeRiskProjectionV1 {
  private static final RuntimeRiskEvaluationPortV1 UNBOUND =
      new RuntimeRiskEvaluationPortV1() {
        @Override
        public StockRiskResultV1 evaluate(
            CashAccountSnapshotV1 account,
            List<PositionLotV1> lots,
            Map<String, FillStagedCommitMarketStateV1> markets,
            StockRiskPolicyV1 policy) {
          throw new IllegalStateException("committed stock risk evaluation port is unbound");
        }
      };

  private SessionRuntimeRiskProjectionV1() {}

  /**
   * 窄只读股票风险投影端口。
   *
   * <p>实现必须返回完整 {@code AVAILABLE} 快照或显式 unavailable 原因。fence 过期、账户未知、策略不支持、 owner
   * 结果格式错误或域闭包失败时，必须在暴露部分结果前 fail closed。端口不得提交订单、推进 tick 或以其他方式修改 runtime 状态。
   */
  @FunctionalInterface
  public interface RuntimeRiskReadPortV1 {
    /**
     * 读取指定账户与策略的当前封闭股票风险结果。
     *
     * @param accountId 稳定账户身份
     * @param riskPolicyId 稳定风险策略身份
     * @return 完整 available 快照或显式 unavailable 原因
     */
    StockRiskResultV1 readRisk(String accountId, String riskPolicyId);
  }

  /**
   * 从一组已提交账户、持仓批次和市场事实计算封闭股票风险结果的纯端口。
   *
   * <p>端口实现负责协议传输与严格 DTO 还原；持仓聚合、标记选择、保证金公式、风险状态和不可用原因 均由 Rust owner 生成。
   */
  @FunctionalInterface
  public interface RuntimeRiskEvaluationPortV1 {
    /**
     * 评估一份已提交账户风险输入。
     *
     * @param account 已提交现金账户
     * @param lots 已提交持仓批次
     * @param markets 按标的唯一索引的已提交市场状态
     * @param policy 已验证股票风险策略
     * @return 完整 available 快照或显式 unavailable 原因
     */
    StockRiskResultV1 evaluate(
        CashAccountSnapshotV1 account,
        List<PositionLotV1> lots,
        Map<String, FillStagedCommitMarketStateV1> markets,
        StockRiskPolicyV1 policy);
  }

  /**
   * 返回未绑定评估端口；用于显式接线缺失时 fail closed。
   *
   * @return 始终拒绝评估的端口
   */
  public static RuntimeRiskEvaluationPortV1 unboundEvaluationPort() {
    return UNBOUND;
  }

  /**
   * 通过窄端口委托一次只读风险读取。
   *
   * @param port 只读风险实现
   * @param accountId 稳定账户身份
   * @param riskPolicyId 稳定风险策略身份
   * @return 完整 available 快照或显式 unavailable 原因
   */
  public static StockRiskResultV1 readRisk(
      RuntimeRiskReadPortV1 port, String accountId, String riskPolicyId) {
    Objects.requireNonNull(port, "port");
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(riskPolicyId, "riskPolicyId");
    return port.readRisk(accountId, riskPolicyId);
  }

  /**
   * 校验对象非空后把已提交事实委托给注入的评估端口。
   *
   * @param port 风险计算实现
   * @param account 已提交现金账户
   * @param lots 已提交持仓批次
   * @param markets 已提交市场状态
   * @param policy 风险策略
   * @return 风险端口返回值
   */
  public static StockRiskResultV1 evaluate(
      RuntimeRiskEvaluationPortV1 port,
      CashAccountSnapshotV1 account,
      List<PositionLotV1> lots,
      Map<String, FillStagedCommitMarketStateV1> markets,
      StockRiskPolicyV1 policy) {
    Objects.requireNonNull(port, "port");
    Objects.requireNonNull(account, "account");
    Objects.requireNonNull(lots, "lots");
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(policy, "policy");
    return port.evaluate(account, lots, markets, policy);
  }
}
