/*
 * 职责：向终端 UI 暴露订单、基金申赎/结算预检、钱包恢复和 NPC 终止的窄主线程端口。
 * 输入/输出：不可变命令与稳定幂等 ID 输出已提交结果、类型化拒绝或恢复状态。
 * 不变量：账本暂存、订单修改、基金结算、预占和存档所有权留在组合根；UI 只能发起意图。
 * 失败语义：过期版本、恢复中、重放和终态必须原样返回；不得转换为乐观 UI 投影。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Optional;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;

/**
 * 终端 UI 发起的交易命令所使用的窄战役主线程端口。
 *
 * <p>端口只暴露预览、提交并执行、撤单、钱包和终止操作；账本暂存、订单仓库修改、预占细节、钱包 saga 恢复、结算和存档所有权留在组合根内，对话框代码无法发布半提交状态。
 */
public interface TradingCommandProvider {
  // SXB-DESIGN: UI 只获得窄交易命令，不持有账本、订单仓库或运行时写入口，避免呈现层绕过原子提交。
  /** 只预览订单，不预占现金、不修改订单状态；仅无可写运行时时返回空。 */
  Optional<OrderPreviewV1> preview(OrderSubmissionCommandV1 command);

  /** 只预览保证金多头订单；默认不支持，生产组合根必须显式覆盖。 */
  default Optional<OrderPreviewV1> previewMarginLong(OrderSubmissionCommandV1 command) {
    return Optional.empty();
  }

  /** 只预览股票空头开仓；默认不支持，生产组合根必须显式覆盖。 */
  default Optional<StockShortPreviewV1> previewOpenShort(OrderSubmissionCommandV1 command) {
    return Optional.empty();
  }

  /** 只预览股票空头买入回补；默认不支持，生产组合根必须显式覆盖。 */
  default Optional<OrderPreviewV1> previewCloseShort(OrderSubmissionCommandV1 command) {
    return Optional.empty();
  }

  /**
   * 提交订单，并在可能时按当前已提交市场 tick 执行。
   *
   * <p>必须原样保留拒绝、需恢复、重放和终态结果，不能强行改写为执行； 非空结果只描述已提交或明确拒绝的业务状态，不是乐观 UI 投影。 同一尝试重试必须复用 {@code
   * executionId}。
   */
  Optional<OrderResultV1> submitAndExecute(OrderSubmissionCommandV1 command, String executionId);

  /** 提交保证金多头订单；默认不支持，生产组合根必须显式覆盖。 */
  default Optional<OrderResultV1> submitMarginLong(
      OrderSubmissionCommandV1 command, String executionId) {
    return Optional.empty();
  }

  /** 提交股票空头开仓订单；默认不支持，生产组合根必须显式覆盖。 */
  default Optional<OrderResultV1> submitOpenShort(
      OrderSubmissionCommandV1 command, String executionId) {
    return Optional.empty();
  }

  /** 提交股票空头买入回补订单；默认不支持，生产组合根必须显式覆盖。 */
  default Optional<OrderResultV1> submitCloseShort(
      OrderSubmissionCommandV1 command, String executionId) {
    return Optional.empty();
  }

  /** 提交基金申购；默认不支持，基金适配器必须显式覆盖。 */
  default Optional<FundCommandResultUiV1> submitFundSubscription(
      String fundId, long amountMinorUnits, long authoritySequence) {
    return Optional.empty();
  }

  /** 提交基金赎回；默认不支持，基金适配器必须显式覆盖。 */
  default Optional<FundCommandResultUiV1> submitFundRedemption(
      String fundId, long units, long authoritySequence) {
    return Optional.empty();
  }

  /** 撤销基金订单；默认不支持，基金适配器必须显式覆盖。 */
  default Optional<FundCommandResultUiV1> cancelFundOrder(String orderId, long authoritySequence) {
    return Optional.empty();
  }

  /** 准备基金结算 intent；默认不支持，且绝不能在此默认路径报告已结算。 */
  default Optional<FundCommandResultUiV1> prepareFundSettlement(
      String orderId, long authoritySequence) {
    return Optional.empty();
  }

  /** 预览玩家账户商品 LONG 开仓；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> previewCommodityOpen(
      String sourceModId, String commodityId, long quantityUnits) {
    return Optional.empty();
  }

  /** 预览玩家账户商品 LONG 平仓；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> previewCommodityClose(
      String contractInstrumentId, long quantityUnits) {
    return Optional.empty();
  }

  /** 开立玩家账户商品 LONG 仓位；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityTradeResultV1> openCommodityPosition(
      String requestId, String sourceModId, String commodityId, long quantityUnits) {
    return Optional.empty();
  }

  /** 平掉玩家账户商品 LONG 仓位；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityTradeResultV1> closeCommodityPosition(
      String requestId, String contractInstrumentId, long quantityUnits) {
    return Optional.empty();
  }

  /** 标记玩家持有商品合约；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityMarkResultV1> markCommodityContracts(
      java.util.List<String> contractInstrumentIds) {
    return Optional.empty();
  }

  /** 结算商品到期合约；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityExpiryResultV1> settleCommodityExpiry(
      String requestId, String contractInstrumentId) {
    return Optional.empty();
  }

  /** 读取玩家账户商品 book；默认不支持。 */
  default Optional<LiveRuntimeClientV1.CommodityBookViewV1> readCommodityBook(
      String accountId, String contractInstrumentId) {
    return Optional.empty();
  }

  /** 使用命令携带的期望版本撤单；版本过期返回类型化拒绝，UI 必须刷新已提交状态而不能覆盖新修订。 */
  Optional<OrderResultV1> cancel(OrderCancelCommandV1 command);

  /** 通过同一 Rust owner 短事务执行存款、取款或还款；无钱包会话时返回空。 */
  Optional<WalletShortTransactionResultV1> executeWalletTransaction(
      WalletShortTransactionModeV1 mode, Money amount, String requestId);

  /** 返回阻塞账户的钱包恢复状态，不修改钱包或账本；不可用状态也显式返回。 */
  WalletRecoverySnapshotV1 walletRecoverySnapshot();

  /** 对一个股票持仓执行完整现金 NPC 终止流程，并返回应用、重放、延迟、拒绝、冲突或需恢复结果。 */
  Optional<TerminationSettlementResultV1> settleNpcTermination(
      String accountId, String instrumentId, String idempotencyKey);
}
