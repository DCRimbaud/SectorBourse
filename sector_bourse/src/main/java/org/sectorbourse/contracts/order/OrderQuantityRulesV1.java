/*
 * 职责：集中定义现金股票订单按方向区分的整数股数量规则。
 * 边界：只做整数逻辑，不读取账户持仓、价格、流动性或 UI 状态。
 * 不变量：买入数量必须对齐标的每手股数；卖出允许任意正整数股。
 * 最近修改：2026-12-06。
 */
package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderSide;

/** UI、执行器和成交校验共用的整数股数量规则。 */
public final class OrderQuantityRulesV1 {
  private OrderQuantityRulesV1() {}

  /**
   * 返回指定方向的最小有效订单数量。
   *
   * @param side 买入或卖出
   * @param boardLotSize 正数每手股数
   * @return 买入返回一手，卖出返回一股
   */
  public static long minimumQuantity(OrderSide side, long boardLotSize) {
    Objects.requireNonNull(side, "side");
    requirePositiveLot(boardLotSize);
    return side == OrderSide.BUY ? boardLotSize : 1L;
  }

  /**
   * 返回加减控件使用的数量步长。
   *
   * @param side 买入或卖出
   * @param boardLotSize 正数每手股数
   * @return 买入返回一手，卖出返回一股
   */
  public static long quantityStep(OrderSide side, long boardLotSize) {
    return minimumQuantity(side, boardLotSize);
  }

  /**
   * 判断订单请求或成交数量是否满足方向相关的整数股规则。
   *
   * @param side 买入或卖出
   * @param quantity 请求或成交的整数股数量
   * @param boardLotSize 正数每手股数
   * @return 数量为正且符合方向规则时为 {@code true}
   */
  public static boolean isValidQuantity(OrderSide side, long quantity, long boardLotSize) {
    Objects.requireNonNull(side, "side");
    requirePositiveLot(boardLotSize);
    if (quantity <= 0L) {
      return false;
    }
    return side == OrderSide.SELL || quantity % boardLotSize == 0L;
  }

  /**
   * 将买入请求向上对齐到整手，同时保持卖出数量不变。
   *
   * @param side 买入或卖出
   * @param quantity 正数配置数量
   * @param boardLotSize 正数每手股数
   * @return 指定方向的有效数量
   */
  public static long normalizeRequestedQuantity(OrderSide side, long quantity, long boardLotSize) {
    Objects.requireNonNull(side, "side");
    requirePositiveLot(boardLotSize);
    long positive = Math.max(1L, quantity);
    if (side == OrderSide.SELL) {
      return positive;
    }
    long lots = positive / boardLotSize;
    if (positive % boardLotSize != 0L) {
      lots++;
    }
    return lots > Long.MAX_VALUE / boardLotSize ? boardLotSize : lots * boardLotSize;
  }

  /**
   * 返回指定方向当前可执行的整数股数量。
   *
   * @param side 买入或卖出
   * @param requested 请求数量
   * @param tickBudgetRemaining 当前 tick 剩余预算
   * @param dayBudgetRemaining 当日剩余预算
   * @param boardLotSize 正数每手股数
   * @return 可执行整数股数量；不可执行时为零
   */
  public static long executableQuantity(
      OrderSide side,
      long requested,
      long tickBudgetRemaining,
      long dayBudgetRemaining,
      long boardLotSize) {
    Objects.requireNonNull(side, "side");
    requirePositiveLot(boardLotSize);
    long executable = Math.min(Math.max(0L, requested), Math.max(0L, tickBudgetRemaining));
    executable = Math.min(executable, Math.max(0L, dayBudgetRemaining));
    if (side == OrderSide.BUY) {
      executable = executable / boardLotSize * boardLotSize;
    }
    return executable;
  }

  /**
   * 把后端返回的最大可买数量向下对齐到整手，确保“全部”结果能通过同一手数校验。
   *
   * @param maximumUnits 后端最大可买原始数量
   * @param boardLotSize 正数每手股数
   * @return 不超过原始最大值的最大整手数量；不足一手时为零
   */
  public static long maximumBuyQuantity(long maximumUnits, long boardLotSize) {
    requirePositiveLot(boardLotSize);
    return Math.max(0L, maximumUnits) / boardLotSize * boardLotSize;
  }

  private static void requirePositiveLot(long boardLotSize) {
    if (boardLotSize <= 0L) {
      throw new IllegalArgumentException("boardLotSize must be positive");
    }
  }
}
