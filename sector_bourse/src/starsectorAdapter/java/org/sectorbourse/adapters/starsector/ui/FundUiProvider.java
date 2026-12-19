/*
 * 职责：为交易终端提供不依赖 nativebridge 类型的基金只读视图和命令结果。
 * 输入/输出：活动 Rust 基金视图输出定义、订单、生命周期和权威 NAV 投影。
 * 边界：视图只读；命令通过 TradingCommandProvider，不持有 handle、不直接改余额或账本。
 * 线程/生命周期：实现只在战役主线程调用，失败时返回空而不构造伪数据。
 * 最近修改：2026-12-09 02:01:38 +08:00
 */
package org.sectorbourse.adapters.starsector.ui;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 终端基金窄视图端口。 */
@FunctionalInterface
public interface FundUiProvider {
  /**
   * 读取当前 Stage 5 基金视图。
   *
   * @return 权威基金书存在时的不可变 UI 视图
   */
  Optional<FundUiViewV1> read();

  /** 基金类型。 */
  enum FundKindUiV1 {
    /** 综合指数基金。 */
    COMPOSITE_INDEX,
    /** 货币基金。 */
    MONEY_MARKET,
    /** 未知类型仅作诊断。 */
    UNKNOWN;

    /** 从持久化名称解析。 */
    public static FundKindUiV1 fromPersisted(String value) {
      if ("COMPOSITE_INDEX".equals(value)) {
        return COMPOSITE_INDEX;
      }
      if ("MONEY_MARKET".equals(value)) {
        return MONEY_MARKET;
      }
      return UNKNOWN;
    }
  }

  /** 基金生命周期状态。 */
  enum FundLifecycleUiV1 {
    /** 正常开放。 */
    ACTIVE,
    /** 已进入终止流程。 */
    TERMINATION_PENDING,
    /** 已终止。 */
    TERMINATED,
    /** 未知状态仅作诊断。 */
    UNKNOWN;

    /** 从持久化名称解析。 */
    public static FundLifecycleUiV1 fromPersisted(String value) {
      if ("ACTIVE".equals(value)) {
        return ACTIVE;
      }
      if ("TERMINATION_PENDING".equals(value)) {
        return TERMINATION_PENDING;
      }
      if ("TERMINATED".equals(value)) {
        return TERMINATED;
      }
      return UNKNOWN;
    }
  }

  /** 基金订单方向。 */
  enum FundOrderSideUiV1 {
    /** 申购。 */
    SUBSCRIBE,
    /** 赎回。 */
    REDEEM,
    /** 未知方向仅作诊断。 */
    UNKNOWN;

    /** 从持久化名称解析。 */
    public static FundOrderSideUiV1 fromPersisted(String value) {
      if ("SUBSCRIBE".equals(value)) {
        return SUBSCRIBE;
      }
      if ("REDEEM".equals(value)) {
        return REDEEM;
      }
      return UNKNOWN;
    }
  }

  /** 基金订单状态。 */
  enum FundOrderStatusUiV1 {
    /** 刚提交。 */
    SUBMITTED,
    /** 当前窗口已接收。 */
    WINDOW_ACCEPTED,
    /** 等待 NAV。 */
    NAV_PENDING,
    /** 日额度不足，排队中。 */
    QUEUED,
    /** 已按 NAV 确认。 */
    CONFIRMED,
    /** 等待结算。 */
    SETTLEMENT_PENDING,
    /** 已结算。 */
    SETTLED,
    /** 已取消。 */
    CANCELLED,
    /** 已拒绝。 */
    REJECTED,
    /** 未知状态仅作诊断。 */
    UNKNOWN;

    /** 从持久化名称解析。 */
    public static FundOrderStatusUiV1 fromPersisted(String value) {
      if (value == null) {
        return UNKNOWN;
      }
      for (FundOrderStatusUiV1 status : values()) {
        if (status.name().equals(value)) {
          return status;
        }
      }
      return UNKNOWN;
    }

    /** 判断订单是否仍在队列或处理中。 */
    public boolean inFlight() {
      return this == SUBMITTED
          || this == WINDOW_ACCEPTED
          || this == NAV_PENDING
          || this == QUEUED
          || this == CONFIRMED
          || this == SETTLEMENT_PENDING;
    }
  }

  /** 基金定义摘要。 */
  final class FundDefinitionUiV1 {
    private final String fundId;
    private final FundKindUiV1 fundKind;
    private final String displayNameKey;
    private final String baseCurrency;
    private final String underlyingReference;
    private final long managementFeePpmPerDay;
    private final long subscriptionFeePpm;
    private final long redemptionFeePpm;
    private final long dailySubscriptionAmountMinorUnits;
    private final long dailyRedemptionUnits;
    private final long windowIntervalTicks;
    private final long submissionCutoffOffsetTicks;
    private final long confirmationDelayTicks;
    private final long settlementDelayTicks;

    /** 创建已校验定义摘要。 */
    public FundDefinitionUiV1(
        String fundId,
        FundKindUiV1 fundKind,
        String displayNameKey,
        String baseCurrency,
        String underlyingReference,
        long managementFeePpmPerDay,
        long subscriptionFeePpm,
        long redemptionFeePpm,
        long dailySubscriptionAmountMinorUnits,
        long dailyRedemptionUnits,
        long windowIntervalTicks,
        long submissionCutoffOffsetTicks,
        long confirmationDelayTicks,
        long settlementDelayTicks) {
      this.fundId = requireText(fundId, "fundId");
      this.fundKind = Objects.requireNonNull(fundKind, "fundKind");
      this.displayNameKey = requireText(displayNameKey, "displayNameKey");
      this.baseCurrency = requireText(baseCurrency, "baseCurrency");
      this.underlyingReference = requireText(underlyingReference, "underlyingReference");
      if (managementFeePpmPerDay < 0L
          || subscriptionFeePpm < 0L
          || redemptionFeePpm < 0L
          || dailySubscriptionAmountMinorUnits <= 0L
          || dailyRedemptionUnits <= 0L
          || windowIntervalTicks <= 0L
          || submissionCutoffOffsetTicks < 0L
          || confirmationDelayTicks < 0L
          || settlementDelayTicks < 0L) {
        throw new IllegalArgumentException("fund definition contains invalid fees or quotas");
      }
      this.managementFeePpmPerDay = managementFeePpmPerDay;
      this.subscriptionFeePpm = subscriptionFeePpm;
      this.redemptionFeePpm = redemptionFeePpm;
      this.dailySubscriptionAmountMinorUnits = dailySubscriptionAmountMinorUnits;
      this.dailyRedemptionUnits = dailyRedemptionUnits;
      this.windowIntervalTicks = windowIntervalTicks;
      this.submissionCutoffOffsetTicks = submissionCutoffOffsetTicks;
      this.confirmationDelayTicks = confirmationDelayTicks;
      this.settlementDelayTicks = settlementDelayTicks;
    }

    /** 返回基金身份。 */
    public String fundId() {
      return fundId;
    }

    /** 返回基金类型。 */
    public FundKindUiV1 fundKind() {
      return fundKind;
    }

    /** 返回显示名资源键。 */
    public String displayNameKey() {
      return displayNameKey;
    }

    /** 返回计价货币。 */
    public String baseCurrency() {
      return baseCurrency;
    }

    /** 返回底层指数或估值策略身份。 */
    public String underlyingReference() {
      return underlyingReference;
    }

    /** 返回每日管理费 PPM。 */
    public long managementFeePpmPerDay() {
      return managementFeePpmPerDay;
    }

    /** 返回申购费 PPM。 */
    public long subscriptionFeePpm() {
      return subscriptionFeePpm;
    }

    /** 返回赎回费 PPM。 */
    public long redemptionFeePpm() {
      return redemptionFeePpm;
    }

    /** 返回每日申购额度，单位是 Money 最小单位。 */
    public long dailySubscriptionAmountMinorUnits() {
      return dailySubscriptionAmountMinorUnits;
    }

    /** 返回每日赎回额度，单位是份额。 */
    public long dailyRedemptionUnits() {
      return dailyRedemptionUnits;
    }

    /** 返回申赎窗口长度。 */
    public long windowIntervalTicks() {
      return windowIntervalTicks;
    }

    /** 返回窗口内提交截止偏移。 */
    public long submissionCutoffOffsetTicks() {
      return submissionCutoffOffsetTicks;
    }

    /** 返回确认延迟。 */
    public long confirmationDelayTicks() {
      return confirmationDelayTicks;
    }

    /** 返回结算延迟。 */
    public long settlementDelayTicks() {
      return settlementDelayTicks;
    }
  }

  /** 基金生命周期和 NAV 摘要。 */
  final class FundRuntimeUiV1 {
    private final String fundId;
    private final FundLifecycleUiV1 status;
    private final OptionalLong finalNavRaw;
    private final OptionalLong terminationStartedTick;
    private final OptionalLong terminationCompletedTick;

    /** 创建运行时摘要。 */
    public FundRuntimeUiV1(
        String fundId,
        FundLifecycleUiV1 status,
        OptionalLong finalNavRaw,
        OptionalLong terminationStartedTick,
        OptionalLong terminationCompletedTick) {
      this.fundId = requireText(fundId, "fundId");
      this.status = Objects.requireNonNull(status, "status");
      this.finalNavRaw = Objects.requireNonNull(finalNavRaw, "finalNavRaw");
      this.terminationStartedTick =
          Objects.requireNonNull(terminationStartedTick, "terminationStartedTick");
      this.terminationCompletedTick =
          Objects.requireNonNull(terminationCompletedTick, "terminationCompletedTick");
    }

    /** 返回基金身份。 */
    public String fundId() {
      return fundId;
    }

    /** 返回生命周期。 */
    public FundLifecycleUiV1 status() {
      return status;
    }

    /** 返回终止最终 NAV。 */
    public OptionalLong finalNavRaw() {
      return finalNavRaw;
    }

    /** 返回终止开始 tick。 */
    public OptionalLong terminationStartedTick() {
      return terminationStartedTick;
    }

    /** 返回终止完成 tick。 */
    public OptionalLong terminationCompletedTick() {
      return terminationCompletedTick;
    }
  }

  /** 基金订单的只读摘要。 */
  final class FundOrderUiV1 {
    private final String orderId;
    private final String fundId;
    private final FundOrderSideUiV1 side;
    private final FundOrderStatusUiV1 status;
    private final long submissionSequence;
    private final long submittedTick;
    private final long quotaDay;
    private final OptionalLong requestedAmountMinorUnits;
    private final OptionalLong requestedUnits;
    private final OptionalLong acceptedAmountMinorUnits;
    private final OptionalLong acceptedUnits;
    private final OptionalLong queuedAmountMinorUnits;
    private final OptionalLong queuedUnits;
    private final OptionalLong confirmedNavRaw;
    private final OptionalLong confirmedUnits;
    private final OptionalLong subscriptionFeeMinorUnits;
    private final OptionalLong redemptionFeeMinorUnits;
    private final OptionalLong queuePosition;
    private final OptionalLong settlementTick;
    private final OptionalLong settledTick;
    private final String reasonCode;

    /** 创建订单摘要。 */
    @SuppressWarnings("checkstyle:ParameterNumber")
    public FundOrderUiV1(
        String orderId,
        String fundId,
        FundOrderSideUiV1 side,
        FundOrderStatusUiV1 status,
        long submissionSequence,
        long submittedTick,
        long quotaDay,
        OptionalLong requestedAmountMinorUnits,
        OptionalLong requestedUnits,
        OptionalLong acceptedAmountMinorUnits,
        OptionalLong acceptedUnits,
        OptionalLong queuedAmountMinorUnits,
        OptionalLong queuedUnits,
        OptionalLong confirmedNavRaw,
        OptionalLong confirmedUnits,
        OptionalLong subscriptionFeeMinorUnits,
        OptionalLong redemptionFeeMinorUnits,
        OptionalLong queuePosition,
        OptionalLong settlementTick,
        OptionalLong settledTick,
        String reasonCode) {
      this.orderId = requireText(orderId, "orderId");
      this.fundId = requireText(fundId, "fundId");
      this.side = Objects.requireNonNull(side, "side");
      this.status = Objects.requireNonNull(status, "status");
      if (submissionSequence < 0L || submittedTick < 0L || quotaDay < 0L) {
        throw new IllegalArgumentException("fund order contains invalid ticks or sequence");
      }
      this.submissionSequence = submissionSequence;
      this.submittedTick = submittedTick;
      this.quotaDay = quotaDay;
      this.requestedAmountMinorUnits =
          Objects.requireNonNull(requestedAmountMinorUnits, "requestedAmountMinorUnits");
      this.requestedUnits = Objects.requireNonNull(requestedUnits, "requestedUnits");
      this.acceptedAmountMinorUnits =
          Objects.requireNonNull(acceptedAmountMinorUnits, "acceptedAmountMinorUnits");
      this.acceptedUnits = Objects.requireNonNull(acceptedUnits, "acceptedUnits");
      this.queuedAmountMinorUnits =
          Objects.requireNonNull(queuedAmountMinorUnits, "queuedAmountMinorUnits");
      this.queuedUnits = Objects.requireNonNull(queuedUnits, "queuedUnits");
      this.confirmedNavRaw = Objects.requireNonNull(confirmedNavRaw, "confirmedNavRaw");
      this.confirmedUnits = Objects.requireNonNull(confirmedUnits, "confirmedUnits");
      this.subscriptionFeeMinorUnits =
          Objects.requireNonNull(subscriptionFeeMinorUnits, "subscriptionFeeMinorUnits");
      this.redemptionFeeMinorUnits =
          Objects.requireNonNull(redemptionFeeMinorUnits, "redemptionFeeMinorUnits");
      this.queuePosition = Objects.requireNonNull(queuePosition, "queuePosition");
      this.settlementTick = Objects.requireNonNull(settlementTick, "settlementTick");
      this.settledTick = Objects.requireNonNull(settledTick, "settledTick");
      this.reasonCode = reasonCode == null ? "" : reasonCode;
    }

    /** 返回稳定订单身份；仅在命令载荷中使用，不直接展示完整值。 */
    public String orderId() {
      return orderId;
    }

    /** 返回基金身份。 */
    public String fundId() {
      return fundId;
    }

    /** 返回订单方向。 */
    public FundOrderSideUiV1 side() {
      return side;
    }

    /** 返回订单状态。 */
    public FundOrderStatusUiV1 status() {
      return status;
    }

    /** 返回提交顺序。 */
    public long submissionSequence() {
      return submissionSequence;
    }

    /** 返回提交 tick。 */
    public long submittedTick() {
      return submittedTick;
    }

    /** 返回额度游戏日。 */
    public long quotaDay() {
      return quotaDay;
    }

    /** 返回请求金额。 */
    public OptionalLong requestedAmountMinorUnits() {
      return requestedAmountMinorUnits;
    }

    /** 返回请求份额。 */
    public OptionalLong requestedUnits() {
      return requestedUnits;
    }

    /** 返回已接受金额。 */
    public OptionalLong acceptedAmountMinorUnits() {
      return acceptedAmountMinorUnits;
    }

    /** 返回已接受份额。 */
    public OptionalLong acceptedUnits() {
      return acceptedUnits;
    }

    /** 返回排队金额。 */
    public OptionalLong queuedAmountMinorUnits() {
      return queuedAmountMinorUnits;
    }

    /** 返回排队份额。 */
    public OptionalLong queuedUnits() {
      return queuedUnits;
    }

    /** 返回已确认官方 NAV。 */
    public OptionalLong confirmedNavRaw() {
      return confirmedNavRaw;
    }

    /** 返回已确认份额。 */
    public OptionalLong confirmedUnits() {
      return confirmedUnits;
    }

    /** 返回申购费。 */
    public OptionalLong subscriptionFeeMinorUnits() {
      return subscriptionFeeMinorUnits;
    }

    /** 返回赎回费。 */
    public OptionalLong redemptionFeeMinorUnits() {
      return redemptionFeeMinorUnits;
    }

    /** 返回队列位置。 */
    public OptionalLong queuePosition() {
      return queuePosition;
    }

    /** 返回结算 tick。 */
    public OptionalLong settlementTick() {
      return settlementTick;
    }

    /** 返回已结算 tick。 */
    public OptionalLong settledTick() {
      return settledTick;
    }

    /** 返回拒绝或取消原因。 */
    public String reasonCode() {
      return reasonCode;
    }
  }

  /** 一次基金视图读取的不可变结果。 */
  final class FundUiViewV1 {
    private final long authoritySequence;
    private final List<FundDefinitionUiV1> definitions;
    private final List<FundRuntimeUiV1> runtimes;
    private final List<FundOrderUiV1> orders;

    /** 创建已防御性复制的基金视图。 */
    public FundUiViewV1(
        long authoritySequence,
        List<FundDefinitionUiV1> definitions,
        List<FundRuntimeUiV1> runtimes,
        List<FundOrderUiV1> orders) {
      if (authoritySequence < 0L) {
        throw new IllegalArgumentException("authoritySequence must be non-negative");
      }
      this.authoritySequence = authoritySequence;
      List<FundDefinitionUiV1> definitionCopy =
          new ArrayList<FundDefinitionUiV1>(Objects.requireNonNull(definitions, "definitions"));
      Collections.sort(definitionCopy, (left, right) -> left.fundId().compareTo(right.fundId()));
      this.definitions = Collections.unmodifiableList(definitionCopy);
      this.runtimes =
          Collections.unmodifiableList(
              new ArrayList<FundRuntimeUiV1>(Objects.requireNonNull(runtimes, "runtimes")));
      this.orders =
          Collections.unmodifiableList(
              new ArrayList<FundOrderUiV1>(Objects.requireNonNull(orders, "orders")));
    }

    /** 返回读取时绑定的权威客户端 sequence。 */
    public long authoritySequence() {
      return authoritySequence;
    }

    /** 返回基金定义。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is unmodifiable and its elements are immutable UI values.")
    public List<FundDefinitionUiV1> definitions() {
      return definitions;
    }

    /** 返回基金生命周期。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is unmodifiable and its elements are immutable UI values.")
    public List<FundRuntimeUiV1> runtimes() {
      return runtimes;
    }

    /** 返回最近订单。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is unmodifiable and its elements are immutable UI values.")
    public List<FundOrderUiV1> orders() {
      return orders;
    }
  }

  /** 校验并规范化 UI 内部可见标识。 */
  static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    String checked = value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return checked;
  }
}
