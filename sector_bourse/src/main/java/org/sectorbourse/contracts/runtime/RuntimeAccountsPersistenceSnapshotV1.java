/*
 * 职责：捕获钱包检查点所需的账户身份、账户、持仓、活动订单和账本状态。
 * 边界：不读取成交市场父历史、公司生命周期、终止事件或 Rust live HISTORY。
 * 不变量：所有对象必须属于同一 runtime/generation/composition，列表为只读副本。
 * 失败语义：身份或组件为空、必需对象缺失时拒绝构造。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 钱包类写入所需的轻量 runtime ACCOUNTS 快照。 */
public final class RuntimeAccountsPersistenceSnapshotV1 {
  private final String runtimeId;
  private final GenerationId generationId;
  private final List<String> componentIds;
  private final String compositionHash;
  private final OrderReservationPolicyV1 reservationPolicy;
  private final RuntimePositionSnapshotV1 positions;
  private final RuntimeCashOrderSnapshotV1 orders;
  private final RuntimeLedgerSnapshotV1 ledger;

  /**
   * 创建一份账户持久化快照。
   *
   * @param runtimeId 活动 runtime 身份
   * @param generationId 活动代际
   * @param componentIds 组件身份列表
   * @param compositionHash 组合摘要
   * @param reservationPolicy 订单预占策略
   * @param positions 持仓快照
   * @param orders 订单快照
   * @param ledger 账本快照
   */
  public RuntimeAccountsPersistenceSnapshotV1(
      String runtimeId,
      GenerationId generationId,
      List<String> componentIds,
      String compositionHash,
      OrderReservationPolicyV1 reservationPolicy,
      RuntimePositionSnapshotV1 positions,
      RuntimeCashOrderSnapshotV1 orders,
      RuntimeLedgerSnapshotV1 ledger) {
    this.runtimeId = requireText(runtimeId, "runtimeId");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(componentIds, "componentIds");
    if (componentIds.isEmpty()) {
      throw new IllegalArgumentException("componentIds must not be empty");
    }
    List<String> components = new ArrayList<String>(componentIds.size());
    for (String componentId : componentIds) {
      components.add(requireText(componentId, "componentId"));
    }
    this.componentIds = Collections.unmodifiableList(components);
    this.compositionHash = requireText(compositionHash, "compositionHash");
    this.reservationPolicy = Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    this.positions = Objects.requireNonNull(positions, "positions");
    this.orders = Objects.requireNonNull(orders, "orders");
    this.ledger = Objects.requireNonNull(ledger, "ledger");
  }

  public String runtimeId() {
    return runtimeId;
  }

  public GenerationId generationId() {
    return generationId;
  }

  public List<String> componentIds() {
    return componentIds;
  }

  public String compositionHash() {
    return compositionHash;
  }

  public OrderReservationPolicyV1 reservationPolicy() {
    return reservationPolicy;
  }

  public RuntimePositionSnapshotV1 positions() {
    return positions;
  }

  public RuntimeCashOrderSnapshotV1 orders() {
    return orders;
  }

  public RuntimeLedgerSnapshotV1 ledger() {
    return ledger;
  }

  private static String requireText(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return checked;
  }
}
