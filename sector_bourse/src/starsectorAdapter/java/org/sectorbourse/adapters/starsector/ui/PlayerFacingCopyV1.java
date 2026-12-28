/*
 * 职责：把订单、风险、钱包、结算和保存内部枚举转换为玩家可读的双语本地化文案。
 * 输入/输出：稳定领域枚举与本地化回调输出显示文本；未知值只回落到通用玩家提示。
 * 不变量：返回值不得包含枚举名、内部 ID、哈希、generation、tick、诊断码或恢复证据。
 * 边界：只服务普通界面文案映射，不改变业务枚举、状态机、日志或诊断页上的原始技术字段。
 * 失败语义：本地化键缺失时使用调用方给出的玩家可读回退；无法解析的事件代码返回“状态已更新”。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui;

import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;

/** 普通交易界面的玩家语言映射；内部枚举不直接进入可见文本。 */
final class PlayerFacingCopyV1 {
  /** 由终端本地化目录提供的中英文回退插值入口。 */
  interface Localizer {
    String text(String key, String englishFallback, String chineseFallback);
  }

  private PlayerFacingCopyV1() {}

  static String orderSide(OrderSide side, Localizer localizer) {
    return side == OrderSide.BUY
        ? text(localizer, "sxb.ui.ticket.buy", "Buy", "买入")
        : text(localizer, "sxb.ui.ticket.sell", "Sell", "卖出");
  }

  static String orderType(OrderType type, Localizer localizer) {
    switch (type) {
      case MARKET:
        return text(localizer, "sxb.ui.ticket.market", "Market", "市价");
      case LIMIT:
        return text(localizer, "sxb.ui.ticket.limit", "Limit", "限价");
      case BASIC_STOP:
        return text(localizer, "sxb.ui.ticket.stop", "Stop", "止损");
      default:
        throw new AssertionError("unreachable order type");
    }
  }

  static String timeInForce(TimeInForce value, Localizer localizer) {
    switch (value) {
      case DAY:
        return text(localizer, "sxb.ui.ticket.tif.day", "Valid for the day", "当日有效");
      case GTC:
        return text(localizer, "sxb.ui.ticket.tif.gtc", "Valid until cancelled", "撤单前有效");
      default:
        throw new AssertionError("unreachable time in force");
    }
  }

  static String instrumentStatus(InstrumentStatus status, Localizer localizer) {
    switch (status) {
      case ACTIVE:
        return text(localizer, "sxb.ui.status.tradable", "Tradable", "可交易");
      case SUSPENDED:
        return text(localizer, "sxb.ui.status.suspended", "Paused", "已暂停");
      case DELIST_PENDING:
        return text(localizer, "sxb.ui.status.delisting", "Delisting", "退市中");
      case TERMINATION_PENDING:
        return text(localizer, "sxb.ui.status.termination_pending", "Termination pending", "待终止");
      case SETTLED:
        return text(localizer, "sxb.ui.status.settled", "Settled", "已结算");
      case LEGACY_PRICE_CONTRACT:
        return text(localizer, "sxb.ui.status.legacy_contract", "Read-only save", "只读旧档");
      default:
        throw new AssertionError("unreachable instrument status");
    }
  }

  static String availability(InstrumentAvailability availability, Localizer localizer) {
    switch (availability) {
      case TRADABLE:
        return text(localizer, "sxb.ui.availability.tradable", "Tradable", "可交易");
      case RISK_REDUCTION_ONLY:
        return text(localizer, "sxb.ui.availability.reduce_only", "Risk reduction only", "仅可降低风险");
      case HALTED:
        return text(localizer, "sxb.ui.availability.halted", "Trading paused", "暂停交易");
      case CLOSED:
        return text(localizer, "sxb.ui.availability.closed", "Market closed", "已闭市");
      default:
        throw new AssertionError("unreachable instrument availability");
    }
  }

  static String riskStatus(StockRiskStatusV1 status, Localizer localizer) {
    switch (status) {
      case NO_EXPOSURE:
        return text(localizer, "sxb.ui.risk.no_exposure", "No risk exposure", "无风险敞口");
      case HEALTHY:
        return text(localizer, "sxb.ui.risk.healthy", "Healthy", "健康");
      case WARNING:
        return text(localizer, "sxb.ui.risk.warning", "Risk warning", "风险预警");
      case MARGIN_CALL:
        return text(localizer, "sxb.ui.risk.margin_call", "Margin call", "追加保证金");
      case LIQUIDATION_REQUIRED:
        return text(localizer, "sxb.ui.risk.liquidation", "Liquidation required", "需要强平");
      default:
        throw new AssertionError("unreachable stock-risk status");
    }
  }

  static String riskUnavailableReason(StockRiskReasonCodeV1 reason, Localizer localizer) {
    if (reason == null) {
      return text(localizer, "sxb.ui.risk.unavailable", "Risk status unavailable", "风险状态暂不可用");
    }
    switch (reason) {
      case MISSING_MARK:
        return text(
            localizer,
            "sxb.ui.risk.unavailable_reason.missing_mark",
            "A valuation price is missing",
            "缺少估值价格");
      case STALE_MARK:
        return text(
            localizer,
            "sxb.ui.risk.unavailable_reason.stale_mark",
            "A valuation price is out of date",
            "估值价格已过期");
      case INCONSISTENT_MARK:
        return text(
            localizer,
            "sxb.ui.risk.unavailable_reason.inconsistent_mark",
            "Valuation prices do not match",
            "估值价格不一致");
      case OVERFLOW:
        return text(
            localizer,
            "sxb.ui.risk.unavailable_reason.overflow",
            "The risk amount is outside the supported range",
            "风险金额超出可计算范围");
      default:
        throw new AssertionError("unreachable stock-risk reason");
    }
  }

  static String orderCommandStatus(OrderCommandStatusV1 status, Localizer localizer) {
    switch (status) {
      case ACCEPTED:
        return text(localizer, "sxb.ui.order.command.accepted", "Submitted", "已提交");
      case REPLAYED:
        return text(
            localizer,
            "sxb.ui.order.command.replayed",
            "Already confirmed; not executed again",
            "已确认，未重复执行");
      case UPDATED:
        return text(localizer, "sxb.ui.order.command.updated", "Updated", "已更新");
      case CANCELLED:
        return text(localizer, "sxb.ui.order.command.cancelled", "Cancelled", "已撤销");
      case EXPIRED:
        return text(localizer, "sxb.ui.order.command.expired", "Expired", "已过期");
      case RECOVERY_REQUIRED:
        return text(
            localizer,
            "sxb.ui.order.command.recovery",
            "Recovery confirmation required; save and reload",
            "需要重新确认，请保存并重新载入存档");
      case REJECTED:
        return text(localizer, "sxb.ui.order.command.rejected", "Not submitted", "未提交");
      default:
        throw new AssertionError("unreachable order command status");
    }
  }

  static String orderStatus(OrderStatus status, Localizer localizer) {
    switch (status) {
      case PENDING_TRIGGER:
        return text(localizer, "sxb.ui.order.status.pending_trigger", "Pending trigger", "等待触发");
      case ACTIVE:
        return text(localizer, "sxb.ui.order.status.active", "Working", "活动中");
      case PARTIALLY_FILLED:
        return text(localizer, "sxb.ui.order.status.partial", "Partially filled", "部分成交");
      case PENDING_PROTECTION:
        return text(localizer, "sxb.ui.order.status.protection", "Protection pending", "保护等待");
      case SUSPENDED:
        return text(localizer, "sxb.ui.order.status.suspended", "Paused", "已暂停");
      case COMPLETED:
        return text(localizer, "sxb.ui.order.status.completed", "Filled", "已完成");
      case CANCELLED:
        return text(localizer, "sxb.ui.order.status.cancelled", "Cancelled", "已撤销");
      case PARTIALLY_FILLED_CANCELLED:
        return text(
            localizer,
            "sxb.ui.order.status.partial_cancelled",
            "Partially filled, then cancelled",
            "部分成交后撤销");
      case EXPIRED:
        return text(localizer, "sxb.ui.order.status.expired", "Expired", "已过期");
      case REJECTED:
        return text(localizer, "sxb.ui.order.status.rejected", "Rejected", "已拒绝");
      default:
        throw new AssertionError("unreachable order status");
    }
  }

  static String orderReason(OrderReasonCode reason, Localizer localizer) {
    switch (reason) {
      case ACCEPTED:
        return text(localizer, "sxb.ui.order.reason.accepted", "Accepted", "已接受");
      case INVALID_COMMAND:
        return text(
            localizer,
            "sxb.ui.order.reason.invalid",
            "Order details are invalid; enter them again",
            "订单内容无效，请重新填写");
      case IDEMPOTENCY_CONFLICT:
      case STALE_VERSION:
      case ORDER_NOT_FOUND:
      case TERMINAL_ORDER:
        return text(
            localizer,
            "sxb.ui.order.reason.conflict",
            "Order state changed or is no longer available",
            "订单状态已变化或订单已不存在");
      case ACTIVE_ORDER_LIMIT:
        return text(
            localizer,
            "sxb.ui.order.reason.active_limit",
            "Active order limit reached",
            "活动委托数量已达上限");
      case INSTRUMENT_NOT_TRADABLE:
        return text(
            localizer,
            "sxb.ui.order.reason.not_tradable",
            "This instrument cannot be traded now",
            "当前标的不支持交易");
      case INSUFFICIENT_CASH:
        return text(
            localizer,
            "sxb.ui.order.reason.insufficient_cash",
            "Insufficient available cash",
            "可用现金不足");
      case INSUFFICIENT_MARGIN:
        return text(
            localizer,
            "sxb.ui.order.reason.insufficient_margin",
            "Insufficient available margin",
            "可用保证金不足");
      case ACCOUNT_INDEBTED:
        return text(
            localizer,
            "sxb.ui.order.reason.account_indebted",
            "Debt blocks new positions; reduce or repay",
            "有未清偿欠款，暂不能新开仓");
      case INSUFFICIENT_POSITION:
        return text(
            localizer,
            "sxb.ui.order.reason.insufficient_position",
            "Insufficient sellable position",
            "可卖持仓不足");
      case RESERVATION_REJECTED:
      case FILL_REJECTED:
      case LEDGER_REJECTED:
        return text(
            localizer,
            "sxb.ui.order.reason.rejected",
            "Order was rejected before publication",
            "订单在提交前被拒绝，未产生成交");
      case PENDING_TRIGGER:
        return text(localizer, "sxb.ui.order.status.pending_trigger", "Pending trigger", "等待触发");
      case PENDING_PROTECTION:
        return text(localizer, "sxb.ui.order.status.protection", "Protection pending", "保护等待");
      case LIQUIDITY_STALL:
        return text(
            localizer,
            "sxb.ui.order.reason.liquidity_stall",
            "Not enough executable liquidity",
            "可执行流动性不足");
      case USER_CANCELLED:
      case PARTIAL_CANCEL:
        return text(
            localizer, "sxb.ui.order.reason.cancelled", "Cancelled by the player", "玩家已取消委托");
      case DAY_EXPIRED:
      case GTD_EXPIRED:
        return text(
            localizer,
            "sxb.ui.order.reason.expired",
            "Expired at the end of the trading day",
            "交易日结束时已过期");
      case TAKE_PROFIT_TRIGGERED:
        return text(
            localizer,
            "sxb.ui.order.reason.take_profit_triggered",
            "Take-profit triggered",
            "止盈条件已触发");
      case BASIC_STOP_TRIGGERED:
        return text(
            localizer, "sxb.ui.order.reason.stop_triggered", "Stop-loss triggered", "止损条件已触发");
      case TRAILING_STOP_TRIGGERED:
        return text(
            localizer,
            "sxb.ui.order.reason.trailing_stop_triggered",
            "Trailing stop triggered",
            "移动止损已触发");
      case TRAILING_REFERENCE_UPDATED:
        return text(
            localizer,
            "sxb.ui.order.reason.trailing_reference_updated",
            "Trailing stop reference updated",
            "移动止损参考价已更新");
      case OCO_SIBLING_TRIGGERED:
        return text(
            localizer,
            "sxb.ui.order.reason.oco_triggered",
            "OCO sibling order triggered",
            "OCO 同组委托已触发");
      case OCO_SIBLING_CANCELLED:
        return text(
            localizer,
            "sxb.ui.order.reason.oco_cancelled",
            "OCO sibling order cancelled",
            "OCO 同组委托已撤销");
      case OCO_SIBLING_EXPIRED:
        return text(
            localizer,
            "sxb.ui.order.reason.oco_expired",
            "OCO sibling order expired",
            "OCO 同组委托已到期");
      case OCO_SIBLING_FILLED:
        return text(
            localizer, "sxb.ui.order.reason.oco_filled", "OCO sibling order filled", "OCO 同组委托已完成");
      case TIME_REGRESSION:
      case OBSERVATION_REGRESSION:
      case OBSERVATION_CONFLICT:
      case SCHEDULER_STREAM_MISMATCH:
      case DAY_BOUNDARY_CONFLICT:
        return text(
            localizer,
            "sxb.ui.order.reason.sequence_conflict",
            "Order timing changed; refresh before retrying",
            "订单时序已变化，请刷新后重试");
      case INSTRUMENT_SUSPENDED:
        return text(localizer, "sxb.ui.order.reason.suspended", "Instrument was paused", "标的已停牌");
      case INSTRUMENT_DELISTED:
        return text(localizer, "sxb.ui.order.reason.delisted", "Instrument was delisted", "标的已退市");
      case COMPLETED:
        return text(localizer, "sxb.ui.order.reason.completed", "Completed", "已全部成交");
      case FILL_REPLAYED:
        return text(
            localizer,
            "sxb.ui.order.reason.replayed",
            "Fill already recorded; nothing ran twice",
            "该成交已记录，本次没有重复执行");
      case RECOVERY_REQUIRED:
        return text(
            localizer,
            "sxb.ui.order.reason.recovery",
            "Confirm the account state; save and reload",
            "需要重新确认资金状态，请保存并重新载入存档");
      default:
        throw new AssertionError("unreachable order reason");
    }
  }

  static String walletOutcome(WalletSagaOutcome outcome, Localizer localizer) {
    switch (outcome) {
      case COMPLETED:
        return text(localizer, "sxb.ui.wallet.outcome.completed", "Completed", "操作已完成");
      case PARTIALLY_APPLIED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.partially_applied",
            "Applied for the available amount",
            "已按可用金额部分执行");
      case NOTHING_TO_REPAY:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.nothing_to_repay",
            "Nothing needs repayment",
            "当前没有需要偿还的负债");
      case DEFERRED_BY_PRIORITY_OBLIGATION:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.priority_deferred",
            "Deferred while required payments are handled",
            "先处理必要付款，本次还款暂缓");
      case INSUFFICIENT_WITHDRAWABLE_CASH:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.insufficient_withdrawable_cash",
            "Insufficient withdrawable cash",
            "可提取现金不足");
      case FAILED_NO_SIDE_EFFECT:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.failed_no_side_effect",
            "Operation failed; no funds moved",
            "操作失败，资金未变动");
      case PREPARED_SAVE_FAILED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.not_started",
            "Operation did not start; no funds moved",
            "操作未启动，资金未变动");
      case WALLET_CALL_FAILED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.pending_confirmation",
            "Wallet result needs confirmation; save and reload",
            "资金操作结果待确认，请保存并重新载入存档");
      case OBSERVATION_FAILED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.observation_failed",
            "Wallet state could not be confirmed; no funds moved",
            "无法确认资金状态，本次未执行");
      case OBSERVED_SAVE_FAILED:
      case JOURNAL_FAILURE:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.record_incomplete",
            "Wallet record is incomplete; save and reload",
            "资金记录未完整保存，请保存并重新载入存档");
      case LEDGER_RETRY_REQUIRED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.ledger_retry",
            "Account entry is pending and can be retried safely",
            "账目暂未完成，可安全重试");
      case RECOVERY_REQUIRED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.recovery_required",
            "Confirmation is required; save and reload",
            "需要恢复确认，请保存并重新载入存档");
      case LEDGER_REJECTED:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.ledger_rejected",
            "The account entry was rejected",
            "账目拒绝了本次变更");
      case ACCOUNT_SAGA_PENDING:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.operation_pending",
            "Another wallet operation is still pending",
            "另一笔资金操作仍在处理中");
      case ACCOUNT_MISMATCH:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.account_mismatch",
            "Account information did not match; nothing ran",
            "账户信息不匹配，本次未执行");
      case INTENT_CONFLICT:
        return text(
            localizer,
            "sxb.ui.wallet.outcome.request_conflict",
            "Repeated request contents conflicted; nothing ran",
            "重复请求内容不一致，本次未执行");
      default:
        throw new AssertionError("unreachable wallet outcome");
    }
  }

  static String settlementStatus(TerminationSettlementStatusV1 status, Localizer localizer) {
    switch (status) {
      case APPLIED:
        return text(
            localizer, "sxb.ui.settlement.status.applied", "Settlement completed", "终止结算已完成");
      case REPLAYED:
        return text(
            localizer,
            "sxb.ui.settlement.status.replayed",
            "Settlement already confirmed",
            "终止结算已确认");
      case DEFERRED:
        return text(
            localizer, "sxb.ui.settlement.status.deferred", "Settlement deferred", "终止结算已暂缓");
      case REJECTED:
        return text(
            localizer, "sxb.ui.settlement.status.rejected", "Settlement not submitted", "终止结算未提交");
      case CONFLICT:
        return text(
            localizer,
            "sxb.ui.settlement.status.conflict",
            "Repeated request conflicted; nothing ran",
            "重复请求冲突，本次未执行");
      case RECOVERY_REQUIRED:
        return text(
            localizer,
            "sxb.ui.settlement.status.recovery",
            "Recovery confirmation required; save and reload",
            "需要恢复确认，请保存并重新载入存档");
      default:
        throw new AssertionError("unreachable settlement status");
    }
  }

  static String settlementReason(TerminationSettlementReasonCodeV1 reason, Localizer localizer) {
    switch (reason) {
      case INVALID_COMMAND:
      case STALE_GENERATION:
      case COMPANY_STATE_MISMATCH:
      case PLAN_NOT_ISSUED:
      case PRICE_RECORD_MISMATCH:
      case TERMINATION_QUOTE_MISMATCH:
      case SETTLEMENT_DAY_MISMATCH:
      case POSITION_EVIDENCE_MISMATCH:
      case CASH_EVIDENCE_MISMATCH:
      case QUEUE_MISMATCH:
        return text(
            localizer,
            "sxb.ui.settlement.reason.data_changed",
            "Market or account data changed; reopen the company page and try again",
            "市场或账户数据已变化，请重新打开公司页后再试");
      case COMPANY_UNAVAILABLE:
      case ILLEGAL_LIFECYCLE:
      case TERMINATION_EVENT_UNAVAILABLE:
      case TERMINATION_EVENT_MISMATCH:
      case PLAN_UNAVAILABLE:
        return text(
            localizer,
            "sxb.ui.settlement.reason.company_unavailable",
            "Company termination is not available right now",
            "该公司终止流程当前不可用");
      case STALE_MARKET_CLOCK:
      case STALE_TERMINATION_QUOTE:
        return text(
            localizer,
            "sxb.ui.settlement.reason.quote_changed",
            "The market quote changed; prepare the settlement again",
            "市场报价已更新，请重新准备结算");
      case ACTIVE_ORDERS:
        return text(
            localizer,
            "sxb.ui.settlement.reason.active_orders",
            "Cancel every working order for this company first",
            "请先撤销该公司的全部活动委托");
      case NO_POSITION:
        return text(
            localizer,
            "sxb.ui.settlement.reason.no_position",
            "There is no position to settle",
            "当前没有可结算的持仓");
      case NO_LIQUIDITY:
        return text(
            localizer,
            "sxb.ui.settlement.reason.no_cash",
            "Available cash is not enough to settle this position",
            "当前可用现金不足以完成结算");
      case OVERFLOW:
        return text(
            localizer,
            "sxb.ui.settlement.reason.amount_out_of_range",
            "The amount is outside the supported range; nothing ran",
            "金额超出可计算范围，本次未执行");
      case IDEMPOTENCY_CONFLICT:
        return text(
            localizer,
            "sxb.ui.settlement.reason.request_conflict",
            "Repeated request conflicted; nothing ran",
            "重复请求冲突，本次未执行");
      case LEDGER_REJECTED:
        return text(
            localizer,
            "sxb.ui.settlement.reason.ledger_rejected",
            "The account entry rejected this settlement",
            "账目拒绝了本次结算");
      case RECOVERY_REQUIRED:
        return text(
            localizer,
            "sxb.ui.settlement.reason.recovery",
            "Confirm the account state; save and reload",
            "需要恢复确认，请保存并重新载入存档");
      default:
        throw new AssertionError("unreachable settlement reason");
    }
  }

  static String persistenceSaveEvent(PersistenceSaveEventV1 event, Localizer localizer) {
    switch (event) {
      case NOT_OBSERVED:
        return text(
            localizer, "sxb.ui.persistence.save_event.not_observed", "Save not used yet", "尚未触发保存");
      case BEFORE_SAVE:
        return text(localizer, "sxb.ui.persistence.save_event.before_save", "Saving", "正在保存");
      case AFTER_SAVE_CALLBACK:
        return text(
            localizer, "sxb.ui.persistence.save_event.after_save", "Save requested", "已收到保存请求");
      case SAVE_FAILED:
        return text(localizer, "sxb.ui.persistence.save_event.failed", "Save failed", "保存失败");
      default:
        throw new AssertionError("unreachable persistence save event");
    }
  }

  static String riskEventSummary(RiskEventTimelineViewV1.EventV1 event, Localizer localizer) {
    return riskEventSummary(event.kind(), event.code(), event.detail(), localizer);
  }

  static String riskEventSummary(
      RiskEventTimelineViewV1.EventKindV1 kind, String code, String detail, Localizer localizer) {
    if (kind == RiskEventTimelineViewV1.EventKindV1.RISK) {
      if ("RISK_UNAVAILABLE".equals(code)) {
        try {
          return riskUnavailableReason(StockRiskReasonCodeV1.valueOf(detail), localizer);
        } catch (IllegalArgumentException ignored) {
          return riskUnavailableReason(null, localizer);
        }
      }
      try {
        return riskStatus(StockRiskStatusV1.valueOf(code), localizer);
      } catch (IllegalArgumentException ignored) {
        return text(
            localizer, "sxb.ui.risk.timeline.risk_updated", "Risk status updated", "风险状态已更新");
      }
    }
    if (kind == RiskEventTimelineViewV1.EventKindV1.MARKET) {
      for (InstrumentStatus status : InstrumentStatus.values()) {
        String prefix = status.name() + "_";
        if (!code.startsWith(prefix)) {
          continue;
        }
        try {
          InstrumentAvailability availability =
              InstrumentAvailability.valueOf(code.substring(prefix.length()));
          return instrumentStatus(status, localizer)
              + " · "
              + availability(availability, localizer);
        } catch (IllegalArgumentException ignored) {
          break;
        }
      }
      return text(
          localizer, "sxb.ui.risk.timeline.market_updated", "Trading status updated", "交易状态已更新");
    }
    try {
      return orderReason(OrderReasonCode.valueOf(code), localizer);
    } catch (IllegalArgumentException ignored) {
      try {
        return orderStatus(OrderStatus.valueOf(code), localizer);
      } catch (IllegalArgumentException alsoIgnored) {
        return text(
            localizer, "sxb.ui.risk.timeline.order_updated", "Order status updated", "订单状态已更新");
      }
    }
  }

  private static String text(
      Localizer localizer, String key, String englishFallback, String chineseFallback) {
    return localizer.text(key, englishFallback, chineseFallback);
  }
}
