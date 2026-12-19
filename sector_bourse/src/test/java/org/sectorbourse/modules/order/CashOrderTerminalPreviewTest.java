/*
 * 职责：已完成、已取消、已过期、已消耗和已发布状态的终端订单预览测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.TimeInForce;

/** 已完成、已取消、已过期、已消耗和已发布状态的终端订单预览测试。 */
class CashOrderTerminalPreviewTest {
  @Test
  void completedConsumedOrderPreviewIsUnavailable() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command =
        fixture.marketCommand(OrderSide.BUY, 10L, "preview-complete", 1L);
    OrderV2 order = fixture.application.submit(command).orderView().get().order();
    fixture.application.processTick(
        fixture.tick(
            order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "preview-complete"));

    OrderPreviewV1 preview = fixture.application.preview(command);
    OrderResultV1 read =
        new OrderResultV1(
            OrderCommandStatusV1.REPLAYED,
            fixture.orders.read(CashOrderTestFixture.ACCOUNT_ID, order.orderId()).get(),
            null);

    assertFalse(preview.available());
    assertEquals(ReservationState.CONSUMED, read.orderView().get().reservation().get().state());
    assertEquals(OrderStatus.COMPLETED, read.orderView().get().order().status());
  }

  @Test
  void cancelledReleasedOrderPreviewIsUnavailable() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command =
        fixture.marketCommand(OrderSide.BUY, 10L, "preview-cancel", 1L);
    OrderV2 order = fixture.application.submit(command).orderView().get().order();
    fixture.application.cancel(
        fixture.cancel(
            order, OrderStatus.CANCELLED, OrderReasonCode.USER_CANCELLED, 2L, "preview-cancel"));

    OrderPreviewV1 preview = fixture.application.preview(command);

    assertFalse(preview.available());
    assertEquals(
        ReservationState.RELEASED,
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
            .get()
            .reservation()
            .get()
            .state());
    assertEquals(OrderStatus.CANCELLED, fixture.order(order.orderId()).status());
  }

  @Test
  void expiredReleasedOrderPreviewIsUnavailable() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    OrderSubmissionCommandV1 command =
        fixture.command(
            OrderType.MARKET,
            OrderSide.BUY,
            10L,
            null,
            null,
            null,
            TimeInForce.DAY,
            "preview-expire",
            1L);
    OrderV2 order = fixture.application.submit(command).orderView().get().order();
    fixture.application.processTick(
        fixture.tick(
            order, 2L, ExecutionDayTickFenceV1.FINAL_TICK_OF_DAY, 0L, 10L, 1L, "preview-expire"));

    OrderPreviewV1 preview = fixture.application.preview(command);

    assertFalse(preview.available());
    assertEquals(OrderStatus.EXPIRED, fixture.order(order.orderId()).status());
    assertEquals(
        ReservationState.RELEASED,
        fixture
            .orders
            .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
            .get()
            .reservation()
            .get()
            .state());
  }
}
