/*
 * 职责：声明市场开日与离线重放共享的基本面价格锚收敛端口。
 * 边界：只接受规范正价格；实现必须由 Rust 单源算法提供，不在端口内重复公式。
 */
package org.sectorbourse.contracts.market;

/** 基本面价格锚的单步收敛端口。 */
public interface FundamentalPriceAnchorPortV1 {
  /**
   * 使用当前冻结默认比例向基本面目标收敛一步。
   *
   * @param observedPrice 上一已提交正价格
   * @param fundamentalPrice 正基本面目标
   * @return 不会越过目标的新正价格
   */
  Price convergeTowardAnchor(Price observedPrice, Price fundamentalPrice);

  /**
   * 使用显式单位区间 ppm 向基本面目标收敛一步。
   *
   * @param observedPrice 上一已提交正价格
   * @param fundamentalPrice 正基本面目标
   * @param convergencePpm 严格位于 `(0, 1_000_000]` 的收敛比例
   * @return 不会越过目标的新正价格
   */
  Price converge(Price observedPrice, Price fundamentalPrice, long convergencePpm);
}
