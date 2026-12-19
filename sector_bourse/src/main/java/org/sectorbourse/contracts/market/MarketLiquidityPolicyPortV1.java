/*
 * 职责：声明运营公司投影到每日市场流动性策略的只读投影端口。
 * 边界：不包含市值锚定、压力插值或价差公式；实现必须委托 Rust owner。
 * 失败语义：无有效市值或证据/投影不合法时抛出稳定异常，不得伪造零流动性策略。
 */
package org.sectorbourse.contracts.market;

import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;

/** 公司股票每日流动性策略的窄只读端口。 */
@FunctionalInterface
public interface MarketLiquidityPolicyPortV1 {
  /**
   * 返回未绑定端口；显式接线缺失时在调用处 fail closed。
   *
   * @return 始终拒绝的端口
   */
  static MarketLiquidityPolicyPortV1 unbound() {
    return (projection, marketCapCredits) -> {
      throw new IllegalStateException("equity market liquidity policy port is unbound");
    };
  }

  /**
   * 根据已分类公司投影和正基本面市值生成策略。
   *
   * @param projection 已提交公司经济投影
   * @param marketCapCredits 正基本面市值
   * @return 归一后的每日流动性策略
   */
  MarketLiquidityPolicyV1 forCompany(EconomyCompanyProjectionV1 projection, long marketCapCredits);
}
