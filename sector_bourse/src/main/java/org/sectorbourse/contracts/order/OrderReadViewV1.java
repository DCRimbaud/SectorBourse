// 不可变的已提交订单只读视图，对订单、预占和事件列表做防御性复制。
// 不变量：事件序列严格递增、均属于同一订单，且末尾事件序列必须等于订单版本；
// 预占若存在必须指向同一订单，否则构造器抛出 IllegalArgumentException。

package org.sectorbourse.contracts.order;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 不可变的已提交订单只读视图。
 *
 * <p>订单、预占和只追加事件列表均进行防御性复制。事件序列 必须严格递增，且每个事件必须指向同一订单。
 */
public final class OrderReadViewV1 {
  /** 已提交订单状态。 */
  private final OrderV2 order;

  /** 可选的已提交预占。 */
  private final ReservationV1 reservation;

  /** 不可变的事件历史。 */
  private final List<OrderEventV1> events;

  /**
   * 创建一个完整的已提交订单只读视图。
   *
   * @param order 已提交订单
   * @param reservation 可选预占
   * @param events 只追加事件历史
   * @throws NullPointerException 如果必需参数或事件为 {@code null}
   * @throws IllegalArgumentException 如果标识或事件序列无法闭合
   */
  public OrderReadViewV1(OrderV2 order, ReservationV1 reservation, List<OrderEventV1> events) {
    this.order = Objects.requireNonNull(order, "order");
    this.reservation = reservation;
    if (reservation != null && !order.orderId().equals(reservation.orderId())) {
      throw new IllegalArgumentException("reservation must belong to the order");
    }
    Objects.requireNonNull(events, "events");
    List<OrderEventV1> copied = new ArrayList<OrderEventV1>(events.size());
    long previousSequence = 0L;
    for (OrderEventV1 event : events) {
      Objects.requireNonNull(event, "event");
      if (!order.orderId().equals(event.orderId()) || event.eventSequence() <= previousSequence) {
        throw new IllegalArgumentException("order event history is not monotonic");
      }
      previousSequence = event.eventSequence();
      copied.add(event);
    }
    this.events = Collections.unmodifiableList(copied);
    if (!copied.isEmpty() && copied.get(copied.size() - 1).eventSequence() != order.version()) {
      throw new IllegalArgumentException("last event sequence must equal the order version");
    }
  }

  /**
   * 返回已提交订单。
   *
   * @return 不可变订单
   */
  public OrderV2 order() {
    return order;
  }

  /**
   * 返回可选预占。
   *
   * @return 可选预占
   */
  public Optional<ReservationV1> reservation() {
    return Optional.ofNullable(reservation);
  }

  /**
   * 返回不可变事件历史。
   *
   * @return 不可修改的事件列表
   */
  public List<OrderEventV1> events() {
    return events;
  }
}
