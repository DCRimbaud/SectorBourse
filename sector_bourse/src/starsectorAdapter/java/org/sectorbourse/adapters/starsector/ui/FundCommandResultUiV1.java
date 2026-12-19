/*
 * 职责：把基金 ABI 命令响应收敛为 UI 可消费的订单、结算意图和失败类别。
 * 边界：不包含 native handle、hash、账本引用或未提交余额；UI 只能用它刷新反馈。
 * 失败语义：空 runtime、拒绝、重放和格式错误均为显式类别，不能伪装成已结算。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;
import java.util.Optional;

/** 基金命令的不可变 UI 结果。 */
public final class FundCommandResultUiV1 {
  /** 命令结果类别。 */
  public enum Status {
    /** 命令已应用。 */
    APPLIED,
    /** 相同请求已由 runtime 幂等重放。 */
    UNCHANGED,
    /** runtime 拒绝命令。 */
    REJECTED,
    /** 没有可写 runtime 或返回无法解析。 */
    UNAVAILABLE
  }

  private final Status status;
  private final long authoritySequence;
  private final Optional<FundUiProvider.FundOrderUiV1> order;
  private final Optional<SettlementIntentUiV1> settlementIntent;
  private final String reasonCode;
  private final String diagnosticCode;

  private FundCommandResultUiV1(
      Status status,
      long authoritySequence,
      Optional<FundUiProvider.FundOrderUiV1> order,
      Optional<SettlementIntentUiV1> settlementIntent,
      String reasonCode,
      String diagnosticCode) {
    this.status = Objects.requireNonNull(status, "status");
    if (authoritySequence < 0L) {
      throw new IllegalArgumentException("authoritySequence must be non-negative");
    }
    this.authoritySequence = authoritySequence;
    this.order = Objects.requireNonNull(order, "order");
    this.settlementIntent = Objects.requireNonNull(settlementIntent, "settlementIntent");
    this.reasonCode = reasonCode == null ? "" : reasonCode;
    this.diagnosticCode = diagnosticCode == null ? "" : diagnosticCode;
    if (status == Status.UNAVAILABLE
        && (this.order.isPresent() || this.settlementIntent.isPresent())) {
      throw new IllegalArgumentException("unavailable result cannot carry mutation data");
    }
  }

  /** 创建已应用结果。 */
  public static FundCommandResultUiV1 applied(
      long authoritySequence,
      Optional<FundUiProvider.FundOrderUiV1> order,
      Optional<SettlementIntentUiV1> settlementIntent,
      String reasonCode) {
    return new FundCommandResultUiV1(
        Status.APPLIED, authoritySequence, order, settlementIntent, reasonCode, "");
  }

  /** 创建幂等重放结果。 */
  public static FundCommandResultUiV1 unchanged(
      long authoritySequence,
      Optional<FundUiProvider.FundOrderUiV1> order,
      Optional<SettlementIntentUiV1> settlementIntent,
      String reasonCode) {
    return new FundCommandResultUiV1(
        Status.UNCHANGED, authoritySequence, order, settlementIntent, reasonCode, "");
  }

  /** 创建 runtime 拒绝结果。 */
  public static FundCommandResultUiV1 rejected(
      long authoritySequence, String reasonCode, String diagnosticCode) {
    return new FundCommandResultUiV1(
        Status.REJECTED,
        authoritySequence,
        Optional.empty(),
        Optional.empty(),
        reasonCode,
        diagnosticCode);
  }

  /** 创建无 runtime 或格式失败结果。 */
  public static FundCommandResultUiV1 unavailable(long authoritySequence, String diagnosticCode) {
    return new FundCommandResultUiV1(
        Status.UNAVAILABLE,
        authoritySequence,
        Optional.empty(),
        Optional.empty(),
        "",
        diagnosticCode);
  }

  /** 返回结果类别。 */
  public Status status() {
    return status;
  }

  /** 返回命令结果绑定的 runtime sequence。 */
  public long authoritySequence() {
    return authoritySequence;
  }

  /** 返回新订单或重放订单摘要。 */
  public Optional<FundUiProvider.FundOrderUiV1> order() {
    return order;
  }

  /** 返回已准备的结算意图；只有 PREPARE_SETTLEMENT 会产生。 */
  public Optional<SettlementIntentUiV1> settlementIntent() {
    return settlementIntent;
  }

  /** 返回可本地化映射的稳定业务原因。 */
  public String reasonCode() {
    return reasonCode;
  }

  /** 返回仅用于内部诊断分类的稳定代码。 */
  public String diagnosticCode() {
    return diagnosticCode;
  }

  /** 结算意图的 UI 摘要；不包含 hash 或账本交易身份。 */
  public static final class SettlementIntentUiV1 {
    private final String orderId;
    private final String fundId;
    private final long cashDeltaMinorUnits;
    private final long unitDelta;

    /** 创建已验证结算意图摘要。 */
    public SettlementIntentUiV1(
        String orderId, String fundId, long cashDeltaMinorUnits, long unitDelta) {
      this.orderId = requireText(orderId, "orderId");
      this.fundId = requireText(fundId, "fundId");
      this.cashDeltaMinorUnits = cashDeltaMinorUnits;
      this.unitDelta = unitDelta;
    }

    /** 返回订单身份。 */
    public String orderId() {
      return orderId;
    }

    /** 返回基金身份。 */
    public String fundId() {
      return fundId;
    }

    /** 返回现金变化 minor units。 */
    public long cashDeltaMinorUnits() {
      return cashDeltaMinorUnits;
    }

    /** 返回份额变化。 */
    public long unitDelta() {
      return unitDelta;
    }
  }

  private static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    String checked = value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return checked;
  }
}
