/*
 * 职责：承载 Rust 已提交订单、预占与只追加事件的不可变只读 DTO。
 * 边界：Java 只做列表防御性复制，不排序或校验事件序列与订单归属。
 */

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
   */
  public OrderReadViewV1(OrderV2 order, ReservationV1 reservation, List<OrderEventV1> events) {
    this.order = Objects.requireNonNull(order, "order");
    this.reservation = reservation;
    Objects.requireNonNull(events, "events");
    List<OrderEventV1> copied = new ArrayList<OrderEventV1>(events.size());
    for (OrderEventV1 event : events) {
      copied.add(Objects.requireNonNull(event, "event"));
    }
    this.events = Collections.unmodifiableList(copied);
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
