// 窄化的权威订单摘要只读 DTO，携带显式的缺失字段物化状态。
// 订单归属、代际、范围、预留一致性及数量、限价、版本规则均由 Rust 权威投影校验。
// Java 仅保存 Rust 输出、按已投影状态划分展示桶并映射物化枚举，不重做领域校验。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.TimeInForce;

/** 窄化的权威订单摘要只读视图，带显式的缺失字段状态。 */
public final class CashTradingOrderReadViewV1 {
  private final CashTradingObservationV1 observation;
  private final String accountId;
  private final String instrumentId;
  private final String orderId;
  private final List<SummaryV1> activeOrders;
  private final List<SummaryV1> terminalOrders;
  private final CashTradingOrderScopeV1 scope;
  private final List<OrderReadViewV1> orderViews;
  private final List<OrderReadViewV1> activeOrderViews;
  private final List<OrderReadViewV1> terminalOrderViews;
  private final boolean completeOrderMaterialized;

  /**
   * 创建一个封闭的订单摘要视图。
   *
   * @param observation 权威观察
   * @param accountId 账户身份
   * @param instrumentId 可选的合约过滤器
   * @param orderId 可选的订单过滤器
   * @param activeOrders 活跃摘要
   * @param terminalOrders 终态摘要
   * @throws NullPointerException 如果必需参数或条目为 {@code null}
   */
  public CashTradingOrderReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      String instrumentId,
      String orderId,
      List<SummaryV1> activeOrders,
      List<SummaryV1> terminalOrders) {
    this(
        observation,
        accountId,
        instrumentId,
        orderId,
        CashTradingOrderScopeV1.ALL,
        activeOrders,
        terminalOrders,
        Collections.<OrderReadViewV1>emptyList(),
        false);
  }

  /**
   * 创建一个包含预留和事件历史的完整订单快照。
   *
   * @param observation 权威观察
   * @param accountId 账户身份
   * @param instrumentId 可选的合约过滤器
   * @param orderId 可选的订单过滤器
   * @param scope ALL、ACTIVE 或 TERMINAL
   * @param orderViews 完整订单视图
   * @throws NullPointerException 如果必需参数或条目为 {@code null}
   */
  public CashTradingOrderReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 scope,
      List<OrderReadViewV1> orderViews) {
    this(
        observation,
        accountId,
        instrumentId,
        orderId,
        Objects.requireNonNull(scope, "scope"),
        summariesFrom(orderViews, false),
        summariesFrom(orderViews, true),
        orderViews,
        true);
  }

  private CashTradingOrderReadViewV1(
      CashTradingObservationV1 observation,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 scope,
      List<SummaryV1> activeOrders,
      List<SummaryV1> terminalOrders,
      List<OrderReadViewV1> orderViews,
      boolean completeOrderMaterialized) {
    this.observation = Objects.requireNonNull(observation, "observation");
    this.accountId = requireText(accountId, "accountId");
    this.instrumentId = optionalText(instrumentId, "instrumentId");
    this.orderId = optionalText(orderId, "orderId");
    this.scope = Objects.requireNonNull(scope, "scope");
    this.activeOrders = copyOrders(activeOrders, "activeOrders");
    this.terminalOrders = copyOrders(terminalOrders, "terminalOrders");
    this.orderViews = copyOrderViews(orderViews);
    List<OrderReadViewV1> copiedActive = new ArrayList<OrderReadViewV1>();
    List<OrderReadViewV1> copiedTerminal = new ArrayList<OrderReadViewV1>();
    for (OrderReadViewV1 view : this.orderViews) {
      if (view.order().status().isTerminal()) {
        copiedTerminal.add(view);
      } else {
        copiedActive.add(view);
      }
    }
    this.activeOrderViews = Collections.unmodifiableList(copiedActive);
    this.terminalOrderViews = Collections.unmodifiableList(copiedTerminal);
    this.completeOrderMaterialized = completeOrderMaterialized;
  }

  /**
   * 返回权威观察。
   *
   * @return 权威观察
   */
  public CashTradingObservationV1 observation() {
    return observation;
  }

  /**
   * 返回账户身份。
   *
   * @return 账户身份
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回可选的合约过滤器。
   *
   * @return 可选的合约过滤器
   */
  public Optional<String> instrumentId() {
    return Optional.ofNullable(instrumentId);
  }

  /**
   * 返回可选的订单过滤器。
   *
   * @return 可选的订单过滤器
   */
  public Optional<String> orderId() {
    return Optional.ofNullable(orderId);
  }

  /**
   * 返回不可变的活跃订单摘要。
   *
   * @return 不可变的活跃订单摘要
   */
  public List<SummaryV1> activeOrders() {
    return Collections.unmodifiableList(activeOrders);
  }

  /**
   * 返回不可变的终态订单摘要。
   *
   * @return 不可变的终态订单摘要
   */
  public List<SummaryV1> terminalOrders() {
    return Collections.unmodifiableList(terminalOrders);
  }

  /**
   * 返回请求的范围。
   *
   * @return ALL、ACTIVE 或 TERMINAL
   */
  public CashTradingOrderScopeV1 scope() {
    return scope;
  }

  /**
   * 返回物化的完整订单视图。
   *
   * @return 不可变的完整订单视图
   */
  public List<OrderReadViewV1> orderViews() {
    return Collections.unmodifiableList(orderViews);
  }

  /** 返回非终态订单的完整只读视图。 */
  public List<OrderReadViewV1> activeOrderViews() {
    return activeOrderViews;
  }

  /** 返回终态订单的完整只读视图。 */
  public List<OrderReadViewV1> terminalOrderViews() {
    return terminalOrderViews;
  }

  /**
   * 返回完整订单物化状态。
   *
   * @return 显式的完整订单物化状态
   */
  public CashTradingMaterializationV1 fullOrderStatus() {
    return completeOrderMaterialized
        ? CashTradingMaterializationV1.MATERIALIZED
        : CashTradingMaterializationV1.UNSUPPORTED;
  }

  /**
   * 返回预留物化状态。
   *
   * @return 显式的预留物化状态
   */
  public CashTradingMaterializationV1 reservationStatus() {
    return completeOrderMaterialized
        ? CashTradingMaterializationV1.MATERIALIZED
        : CashTradingMaterializationV1.NOT_MATERIALIZED;
  }

  /**
   * 返回生命周期事件物化状态。
   *
   * @return 显式的生命周期事件物化状态
   */
  public CashTradingMaterializationV1 eventHistoryStatus() {
    return completeOrderMaterialized
        ? CashTradingMaterializationV1.MATERIALIZED
        : CashTradingMaterializationV1.NOT_MATERIALIZED;
  }

  private static List<SummaryV1> summariesFrom(List<OrderReadViewV1> views, boolean terminal) {
    Objects.requireNonNull(views, "orderViews");
    List<SummaryV1> result = new ArrayList<SummaryV1>();
    for (OrderReadViewV1 view : views) {
      OrderReadViewV1 checked = Objects.requireNonNull(view, "orderView");
      if (checked.order().status().isTerminal() == terminal) {
        result.add(
            new SummaryV1(
                checked.order().orderId(),
                checked.order().instrumentId(),
                checked.order().side(),
                checked.order().orderType(),
                checked.order().status(),
                checked.order().requestedQuantity(),
                checked.order().remainingQuantity(),
                checked.order().limitPrice().orElse(null),
                checked.order().timeInForce(),
                checked.order().version(),
                checked.order().globalSequenceNo(),
                checked.order().reasonCode().orElse(null)));
      }
    }
    return result;
  }

  private static List<SummaryV1> copyOrders(List<SummaryV1> values, String label) {
    Objects.requireNonNull(values, label);
    List<SummaryV1> copied = new ArrayList<SummaryV1>(values.size());
    for (SummaryV1 value : values) {
      copied.add(Objects.requireNonNull(value, label + " entry"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static List<OrderReadViewV1> copyOrderViews(List<OrderReadViewV1> values) {
    Objects.requireNonNull(values, "orderViews");
    List<OrderReadViewV1> copied = new ArrayList<OrderReadViewV1>(values.size());
    for (OrderReadViewV1 value : values) {
      copied.add(Objects.requireNonNull(value, "orderView"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requireText(String value, String label) {
    return Objects.requireNonNull(value, label);
  }

  private static String optionalText(String value, String label) {
    return value == null ? null : requireText(value, label);
  }

  /** 一行物化的订单摘要。 */
  public static final class SummaryV1 {
    private final String orderId;
    private final String instrumentId;
    private final OrderSide side;
    private final OrderType orderType;
    private final OrderStatus status;
    private final Quantity requestedQuantity;
    private final Quantity remainingQuantity;
    private final Price limitPrice;
    private final TimeInForce timeInForce;
    private final long version;
    private final long globalSequenceNo;
    private final OrderReasonCode reasonCode;

    /**
     * 创建一个物化的订单摘要。
     *
     * @param orderId 订单身份
     * @param instrumentId 合约身份
     * @param side 现金方向
     * @param orderType 订单类型
     * @param status 生命周期状态
     * @param requestedQuantity 请求数量
     * @param remainingQuantity 剩余数量
     * @param limitPrice 可选的限价
     * @param timeInForce 有效期
     * @param version 正的乐观版本
     * @param globalSequenceNo 非负的全局序列号
     * @param reasonCode 可选的最新原因
     * @throws NullPointerException 如果必需参数为 {@code null}
     */
    public SummaryV1(
        String orderId,
        String instrumentId,
        OrderSide side,
        OrderType orderType,
        OrderStatus status,
        Quantity requestedQuantity,
        Quantity remainingQuantity,
        Price limitPrice,
        TimeInForce timeInForce,
        long version,
        long globalSequenceNo,
        OrderReasonCode reasonCode) {
      this.orderId = requireText(orderId, "orderId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.side = Objects.requireNonNull(side, "side");
      this.orderType = Objects.requireNonNull(orderType, "orderType");
      this.status = Objects.requireNonNull(status, "status");
      this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
      this.remainingQuantity = Objects.requireNonNull(remainingQuantity, "remainingQuantity");
      this.limitPrice = limitPrice;
      this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");
      this.version = version;
      this.globalSequenceNo = globalSequenceNo;
      this.reasonCode = reasonCode;
    }

    /**
     * 返回订单身份。
     *
     * @return 订单身份
     */
    public String orderId() {
      return orderId;
    }

    /**
     * 返回合约身份。
     *
     * @return 合约身份
     */
    public String instrumentId() {
      return instrumentId;
    }

    /**
     * 返回现金方向。
     *
     * @return 现金方向
     */
    public OrderSide side() {
      return side;
    }

    /**
     * 返回订单类型。
     *
     * @return 订单类型
     */
    public OrderType orderType() {
      return orderType;
    }

    /**
     * 返回生命周期状态。
     *
     * @return 生命周期状态
     */
    public OrderStatus status() {
      return status;
    }

    /**
     * 返回请求数量。
     *
     * @return 正的请求数量
     */
    public Quantity requestedQuantity() {
      return requestedQuantity;
    }

    /**
     * 返回剩余数量。
     *
     * @return 非负的剩余数量
     */
    public Quantity remainingQuantity() {
      return remainingQuantity;
    }

    /**
     * 返回可选的限价。
     *
     * @return 可选的限价
     */
    public Optional<Price> limitPrice() {
      return Optional.ofNullable(limitPrice);
    }

    /**
     * 返回有效期。
     *
     * @return 有效期
     */
    public TimeInForce timeInForce() {
      return timeInForce;
    }

    /**
     * 返回正的乐观版本。
     *
     * @return 正的乐观版本
     */
    public long version() {
      return version;
    }

    /**
     * 返回非负的全局序列号。
     *
     * @return 非负的全局序列号
     */
    public long globalSequenceNo() {
      return globalSequenceNo;
    }

    /**
     * 返回可选的最新原因。
     *
     * @return 可选的最新原因
     */
    public Optional<OrderReasonCode> reasonCode() {
      return Optional.ofNullable(reasonCode);
    }
  }
}
