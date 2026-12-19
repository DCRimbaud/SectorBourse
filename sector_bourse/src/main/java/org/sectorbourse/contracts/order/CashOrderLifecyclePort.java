// 面向内部的现金订单生命周期与预占端口，应用层是唯一产品入口，UI 不得直接调用。
// 提供预览（无变更）、提交（幂等重放）、取消（恰好释放一次预占）、观察、预规划成交执行与公开 tick 重放识别等操作。
// executePlannedFill 必须针对已提交报价重算限价/止损保护，拒绝价格、tick、代次或行情基础哈希不一致的提案；replayTick
// 必须校验完整保留请求与属主证据，不能仅凭幂等键判定可重放。
// 所有变更与读取共享账本和持仓批次的聚合 MutationBarrierV1；cancelAllForInstrument 按统一序列号围栏批量取消退市品种订单并返回逐单真实结果。

package org.sectorbourse.contracts.order;

import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 面向内部的现金订单生命周期与预占端口。
 *
 * <p>应用层是唯一的产品入口。UI 代码不得直接调用此端口 。每次变更和读取都共享已提交账本和持仓批次所使用的聚合 {@link MutationBarrierV1}。 已提交账本和持仓批次。
 */
public interface CashOrderLifecyclePort extends MutationBarrierAwareV1 {
  /**
   * 预览一笔订单及其保守预占，不做任何变更。
   *
   * @param command 客户端订单意图
   * @param quote 已提交的市场报价
   * @return 可用或被拒绝的预占预览
   */
  OrderPreviewV1 preview(OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote);

  /**
   * 提交一笔订单和预占，或返回与之前完全相同的提交结果。
   *
   * @param command 客户端订单意图
   * @param quote 已提交的市场报价
   * @return 接受、重放或被拒绝的结果
   */
  OrderResultV1 submit(OrderSubmissionCommandV1 command, CashMarketQuoteV1 quote);

  /**
   * 取消或过期一笔非终态订单，并恰好释放一次其预占。
   *
   * @param command 乐观终态命令
   * @return 已取消、已过期、重放或被拒绝的结果
   */
  OrderResultV1 cancel(OrderCancelCommandV1 command);

  /**
   * 应用一次非终态触发/保护状态观察。
   *
   * @param command 乐观观察
   * @return 已更新、重放或被拒绝的结果
   */
  OrderResultV1 observe(OrderObservationCommandV1 command);

  /**
   * 在重新校验订单价格与快照保护之后，执行一笔预先规划的现金成交。
   *
   * <p>这是面向内部的生命周期操作，不是公开的客户端执行接口。实现必须 针对已提交报价重新计算订单的限价/基础止损保护，并拒绝任何价格、tick、 代次或市场基础哈希与所提供围栏不一致的提案。
   * 所提供的围栏。
   *
   * @param command 预先规划的成交标识与提案
   * @param quote 产生该提案的已提交报价
   * @return 已提交、重放、被拒绝或需要恢复的结果
   */
  CashFillExecutionResultV1 executePlannedFill(
      CashFillExecutionCommandV1 command, CashMarketQuoteV1 quote);

  /**
   * 以产生该成交的确切公开 tick 请求执行一笔预先规划的现金成交。
   *
   * <p>实现会保留该请求用于重放校验。此重载存在的目的是， 在乐观订单版本与终态检查拒绝之前，能够识别后续完全相同的公开 tick。 检查拒绝之前。
   *
   * @param command 预先规划的成交标识与提案
   * @param quote 产生该提案的已提交报价
   * @param tickCommand 原始公开 tick 请求
   * @return 已提交、重放、被拒绝或需要恢复的结果
   */
  default CashFillExecutionResultV1 executePlannedFill(
      CashFillExecutionCommandV1 command,
      CashMarketQuoteV1 quote,
      CashTradingTickCommandV1 tickCommand) {
    return executePlannedFill(command, quote);
  }

  /**
   * 在常规生命周期门控之前查找一笔已提交的公开 tick 请求。
   *
   * <p>空结果表示该账户与交易幂等键没有已提交的成交。存在结果时，要么是 确切的的重放结果，要么是稳定的冲突/重放拒绝。 实现必须校验完整保留的请求和已提交的属主证据，
   * 而不是仅凭幂等键就视为可重放。
   *
   * @param command 要识别的公开 tick 请求
   * @return 可选的重放或冲突结果
   */
  Optional<OrderResultV1> replayTick(CashTradingTickCommandV1 command);

  /**
   * 读取一笔已提交的订单。
   *
   * @param accountId 稳定的账户标识
   * @param orderId 稳定的订单标识
   * @return 可选的已提交视图
   */
  Optional<OrderReadViewV1> read(String accountId, String orderId);

  /**
   * 按稳定序列顺序列出一个账户的所有非终态订单。
   *
   * @param accountId 稳定的账户标识
   * @return 不可变的活动订单列表
   */
  List<OrderReadViewV1> activeOrders(String accountId);

  /**
   * 取消一个已退市品种的所有非终态订单，并返回每个订单的真实结果。
   *
   * @param instrumentId 稳定的品种标识
   * @param generationId 当前保存代次
   * @param tick 取消 tick
   * @param globalSequenceNo 预期的统一首命令序列号，零表示有序分配
   * @return 每个尝试的订单各一个结果
   */
  List<OrderCancellationResultV1> cancelAllForInstrument(
      String instrumentId, GenerationId generationId, long tick, long globalSequenceNo);
}
