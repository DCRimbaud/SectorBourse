// 不可变的第二阶段执行输入投影，仅支持市价、限价、基本止损的买卖订单。
// 构造时校验：标识符为可见 ASCII 且不超过 128 字符，数量严格为正，并按订单类型强制价格字段组合完全匹配。
// 市价不带任何价格字段；限价仅带限价；基本止损必须带触发价且不得带限价，保护率可选且非负。
// 不暴露卖空、保证金或高级订单状态；携带 GenerationId 代数栅栏与确定性排序键。
// equals/hashCode 覆盖全部字段，可选字段以 null 语义存储并经 Optional 暴露。

package org.sectorbourse.contracts.execution;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的第二阶段执行输入投影。
 *
 * <p>仅市价、限价和基本止损的买入与卖出订单可执行。市价意图不携带 价格约束，限价意图仅携带限价，基本止损意图需要触发价和非负保护率。本契约不暴露 任何卖空、保证金或高级订单状态。
 * 本契约不暴露任何卖空、保证金或高级订单状态。
 */
public final class ExecutionIntentV1 {
  /** 稳定的执行意图标识。 */
  private final String intentId;

  /** 稳定的客户端重试标识。 */
  private final String clientRequestId;

  /** 保存代数栅栏。 */
  private final GenerationId generationId;

  /** 标的标识。 */
  private final String instrumentId;

  /** 买入或卖出方向。 */
  private final OrderSide side;

  /** 严格为正的请求数量。 */
  private final Quantity quantity;

  /** MVP 订单类型。 */
  private final OrderType orderType;

  /** 显式剩余处理策略。 */
  private final OrderFillPolicy fillPolicy;

  /** 可选限价。 */
  private final Price limitPrice;

  /** 可选止损触发价。 */
  private final Price triggerPrice;

  /** 可选的非负止损保护率。 */
  private final RateBps protectionBps;

  /** 确定性的执行排序键。 */
  private final OrderSortKeyV1 sortKey;

  /**
   * 创建经过校验的 MVP 执行意图。
   *
   * @param intentId 稳定的可见 ASCII 意图标识
   * @param clientRequestId 稳定的可见 ASCII 客户端重试标识
   * @param generationId 十位数字的保存代数
   * @param instrumentId 可见 ASCII 标的标识
   * @param side 买入或卖出方向
   * @param quantity 严格为正的请求数量
   * @param orderType MVP 订单类型
   * @param fillPolicy 显式剩余处理策略
   * @param limitPrice 可选限价
   * @param triggerPrice 可选止损触发价
   * @param protectionBps 可选非负止损保护
   * @param sortKey 确定性执行排序键
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、标识符或订单字段组合 无效
   */
  public ExecutionIntentV1(
      String intentId,
      String clientRequestId,
      GenerationId generationId,
      String instrumentId,
      OrderSide side,
      Quantity quantity,
      OrderType orderType,
      OrderFillPolicy fillPolicy,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      OrderSortKeyV1 sortKey) {
    this.intentId = ExecutionContractText.requireIdentifier(intentId, "intentId", 128);
    this.clientRequestId =
        ExecutionContractText.requireIdentifier(clientRequestId, "clientRequestId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.instrumentId = ExecutionContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.side = Objects.requireNonNull(side, "side");
    this.quantity = Objects.requireNonNull(quantity, "quantity");
    if (quantity.units() <= 0L) {
      throw new IllegalArgumentException("execution quantity must be strictly positive");
    }
    this.orderType = Objects.requireNonNull(orderType, "orderType");
    this.fillPolicy = Objects.requireNonNull(fillPolicy, "fillPolicy");
    this.limitPrice = limitPrice;
    this.triggerPrice = triggerPrice;
    this.protectionBps = protectionBps;
    this.sortKey = Objects.requireNonNull(sortKey, "sortKey");
    validateOrderFields();
  }

  /**
   * 返回稳定的意图标识。
   *
   * @return 可见 ASCII 意图 id
   */
  public String intentId() {
    return intentId;
  }

  /**
   * 返回稳定的客户端重试标识。
   *
   * @return 可见 ASCII 客户端请求 id
   */
  public String clientRequestId() {
    return clientRequestId;
  }

  /**
   * 返回保存代数栅栏。
   *
   * @return 十位数字的代数
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回标的标识。
   *
   * @return 可见 ASCII 标的 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回执行方向。
   *
   * @return 买入或卖出
   */
  public OrderSide side() {
    return side;
  }

  /**
   * 返回请求的数量。
   *
   * @return 严格为正的数量
   */
  public Quantity quantity() {
    return quantity;
  }

  /**
   * 返回 MVP 订单类型。
   *
   * @return 订单类型
   */
  public OrderType orderType() {
    return orderType;
  }

  /**
   * 返回剩余处理策略。
   *
   * @return 成交策略
   */
  public OrderFillPolicy fillPolicy() {
    return fillPolicy;
  }

  /**
   * 返回可选限价。
   *
   * @return 可选限价
   */
  public Optional<Price> limitPrice() {
    return Optional.ofNullable(limitPrice);
  }

  /**
   * 返回可选止损触发价。
   *
   * @return 可选触发价
   */
  public Optional<Price> triggerPrice() {
    return Optional.ofNullable(triggerPrice);
  }

  /**
   * 返回可选止损保护率。
   *
   * @return 可选保护率
   */
  public Optional<RateBps> protectionBps() {
    return Optional.ofNullable(protectionBps);
  }

  /**
   * 返回确定性执行排序键。
   *
   * @return 排序键
   */
  public OrderSortKeyV1 sortKey() {
    return sortKey;
  }

  /**
   * 比较每个意图字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ExecutionIntentV1)) {
      return false;
    }
    ExecutionIntentV1 that = (ExecutionIntentV1) other;
    return intentId.equals(that.intentId)
        && clientRequestId.equals(that.clientRequestId)
        && generationId.equals(that.generationId)
        && instrumentId.equals(that.instrumentId)
        && side == that.side
        && quantity.equals(that.quantity)
        && orderType == that.orderType
        && fillPolicy == that.fillPolicy
        && Objects.equals(limitPrice, that.limitPrice)
        && Objects.equals(triggerPrice, that.triggerPrice)
        && Objects.equals(protectionBps, that.protectionBps)
        && sortKey.equals(that.sortKey);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        intentId,
        clientRequestId,
        generationId,
        instrumentId,
        side,
        quantity,
        orderType,
        fillPolicy,
        limitPrice,
        triggerPrice,
        protectionBps,
        sortKey);
  }

  /** 强制执行刻意收窄的 MVP 字段组合。 */
  private void validateOrderFields() {
    switch (orderType) {
      case MARKET:
        requireFields(false, false, false);
        break;
      case LIMIT:
        requireFields(true, false, false);
        break;
      case BASIC_STOP:
        if (protectionBps != null && protectionBps.minorUnits() < 0L) {
          throw new IllegalArgumentException("basic-stop protection must be non-negative");
        }
        requireFields(false, true, true);
        break;
      default:
        throw new AssertionError("unreachable order type");
    }
  }

  /** 要求单一订单类型对应的价格字段存在组合完全匹配。 */
  private void requireFields(boolean hasLimit, boolean hasTrigger, boolean hasProtection) {
    if ((limitPrice != null) != hasLimit
        || (triggerPrice != null) != hasTrigger
        || (protectionBps != null) != hasProtection) {
      throw new IllegalArgumentException("order fields do not match the MVP order type");
    }
  }
}
