/*
 * 职责：在每个可达 fault point 验证订单、预占、账本和持仓发布的完整回滚。
 * 边界：测试使用内存 owner 与可丢弃夹具，不访问正式存档；任何 cleanup 失败都不能被报告成普通拒绝。
 */

package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.application.trading.CashTradingApplicationService;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.modules.execution.ExecutionProjectionPlanner;

/** 一个原子第 3 阶段订单/账本/批次发布的故障边界证明。 */
class CashOrderAtomicPublicationTest {
  @Test
  void submitFaultsAfterEveryReachablePublicationRestoreAllCommittedViews() {
    for (CashOrderPublicationFaultPointV1 point :
        new CashOrderPublicationFaultPointV1[] {
          CashOrderPublicationFaultPointV1.AFTER_ORDER_PUBLISH,
          CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT,
          CashOrderPublicationFaultPointV1.BEFORE_FINALIZE
        }) {
      Scenario scenario = new Scenario();
      scenario.fixture.seedCash(10000L);
      VisibleState before = scenario.visibleState();
      scenario.injector.arm(point);

      OrderResultV1 result =
          scenario.application.submit(
              scenario.fixture.marketCommand(OrderSide.BUY, 10L, "submit-" + point, 1L));

      assertEquals(OrderCommandStatusV1.REJECTED, result.status());
      assertEquals(OrderReasonCode.RESERVATION_REJECTED, result.reasonCode().get());
      assertFalse(result.recoveryEvidence().isPresent());
      before.assertUnchanged(scenario.visibleState());
      assertTrue(scenario.orders.activeOrders(CashOrderTestFixture.ACCOUNT_ID).isEmpty());
    }
  }

  @Test
  void cancelFaultsAfterEveryReachablePublicationRestoreOrderReservationAndLedger() {
    for (CashOrderPublicationFaultPointV1 point :
        new CashOrderPublicationFaultPointV1[] {
          CashOrderPublicationFaultPointV1.AFTER_ORDER_PUBLISH,
          CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT,
          CashOrderPublicationFaultPointV1.BEFORE_FINALIZE
        }) {
      Scenario scenario = new Scenario();
      scenario.fixture.seedCash(10000L);
      OrderV2 order =
          scenario
              .application
              .submit(scenario.fixture.marketCommand(OrderSide.BUY, 10L, "cancel-" + point, 1L))
              .orderView()
              .get()
              .order();
      VisibleState before = scenario.visibleState(order.orderId());
      scenario.injector.arm(point);

      OrderResultV1 result =
          scenario.application.cancel(
              scenario.fixture.cancel(
                  order,
                  OrderStatus.CANCELLED,
                  OrderReasonCode.USER_CANCELLED,
                  2L,
                  "cancel-" + point));

      assertEquals(OrderCommandStatusV1.REJECTED, result.status());
      assertFalse(result.recoveryEvidence().isPresent());
      before.assertUnchanged(scenario.visibleState(order.orderId()));
      assertEquals(
          OrderStatus.ACTIVE,
          scenario
              .orders
              .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
              .get()
              .order()
              .status());
    }
  }

  @Test
  void fillFaultsAfterEveryOwnerAndAfterLedgerCommitRestoreEveryCommittedView() {
    for (CashOrderPublicationFaultPointV1 point : CashOrderPublicationFaultPointV1.values()) {
      Scenario scenario = new Scenario();
      scenario.fixture.seedCash(10000L);
      OrderV2 order =
          scenario
              .application
              .submit(scenario.fixture.marketCommand(OrderSide.BUY, 10L, "fill-" + point, 1L))
              .orderView()
              .get()
              .order();
      VisibleState before = scenario.visibleState(order.orderId());
      scenario.injector.arm(point);
      String fillSuffix = "fill-" + point.name().toLowerCase(java.util.Locale.ROOT);

      OrderResultV1 result =
          scenario.application.processTick(
              scenario.fixture.tick(
                  order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, fillSuffix));

      assertEquals(OrderCommandStatusV1.REJECTED, result.status());
      assertFalse(result.recoveryEvidence().isPresent());
      before.assertUnchanged(scenario.visibleState(order.orderId()));
      assertEquals(
          OrderStatus.ACTIVE,
          scenario
              .orders
              .read(CashOrderTestFixture.ACCOUNT_ID, order.orderId())
              .get()
              .order()
              .status());
      assertTrue(
          scenario.fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID).isEmpty());
    }
  }

  @Test
  void noCleanupFailureIsReportedAsOrdinaryRejected() {
    Scenario scenario = new Scenario();
    scenario.fixture.seedCash(10000L);
    scenario.injector.arm(CashOrderPublicationFaultPointV1.AFTER_LEDGER_COMMIT);

    OrderResultV1 result =
        scenario.application.submit(
            scenario.fixture.marketCommand(OrderSide.BUY, 10L, "not-rejected", 1L));

    assertEquals(OrderCommandStatusV1.REJECTED, result.status());
    assertFalse(result.recoveryEvidence().isPresent());
    assertFalse(result.orderView().isPresent());
    assertEquals(
        1, scenario.fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount());
  }

  /** 一种带有可变故障注入器的测试组件。 */
  private static final class Scenario {
    /** 共享夹具组件。 */
    private final CashOrderTestFixture fixture = new CashOrderTestFixture();

    /** 可变注射器。 */
    private final MutableFaultInjector injector = new MutableFaultInjector();

    /** 故障感知服务。 */
    private final CashOrderLifecycleService orders =
        new CashOrderLifecycleService(
            fixture.barrier,
            fixture.staging,
            fixture.accountReadModel,
            fixture.lotStore,
            fixture.fillRuntime,
            fixture.stage3Authority,
            CashOrderTestFixture.GENERATION_ID,
            CashOrderTestFixture.defaultPolicy(),
            injector);

    /** 故障感知服务上的应用程序。 */
    private final CashTradingApplicationService application =
        new CashTradingApplicationService(
            fixture.barrier, orders, fixture.quotes, new ExecutionProjectionPlanner());

    /** 返回所有提交的可见值。 */
    private VisibleState visibleState() {
      return new VisibleState(
          fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID),
          fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount(),
          fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID),
          fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID),
          null);
    }

    /** 返回所有提交的可见值以及一个可选顺序。 */
    private VisibleState visibleState(String orderId) {
      return new VisibleState(
          fixture.ledger.ledgerHash(CashOrderTestFixture.ACCOUNT_ID),
          fixture.ledger.snapshot(CashOrderTestFixture.ACCOUNT_ID).transactionCount(),
          fixture.accountReadModel.snapshot(CashOrderTestFixture.ACCOUNT_ID),
          fixture.accountReadModel.positions(CashOrderTestFixture.ACCOUNT_ID),
          orders.read(CashOrderTestFixture.ACCOUNT_ID, orderId).orElse(null));
    }
  }

  /** 断言使用的每个提交值的不可变投影。 */
  private static final class VisibleState {
    /** 账本哈希。 */
    private final String ledgerHash;

    /** 分类账交易计数。 */
    private final int transactionCount;

    /** 账户快照。 */
    private final CashAccountSnapshotV1 account;

    /** 位置很多。 */
    private final List<PositionLotV1> lots;

    /** 可选订单视图。 */
    private final OrderReadViewV1 order;

    /** 创建一个可见状态投影。 */
    private VisibleState(
        String ledgerHash,
        int transactionCount,
        CashAccountSnapshotV1 account,
        List<PositionLotV1> lots,
        OrderReadViewV1 order) {
      this.ledgerHash = ledgerHash;
      this.transactionCount = transactionCount;
      this.account = account;
      this.lots = lots;
      this.order = order;
    }

    /** 断言与另一个国家完全平等。 */
    private void assertUnchanged(VisibleState other) {
      assertEquals(ledgerHash, other.ledgerHash);
      assertEquals(transactionCount, other.transactionCount);
      assertEquals(account, other.account);
      assertEquals(lots, other.lots);
      if (order == null) {
        assertTrue(other.order == null);
      } else {
        assertEquals(order.order(), other.order.order());
        assertEquals(order.reservation(), other.order.reservation());
        assertEquals(order.events(), other.order.events());
      }
    }
  }

  /** 可变包私有故障注入器。 */
  private static final class MutableFaultInjector implements CashOrderPublicationFaultInjectorV1 {
    /** 武装点或{@code null}。 */
    private CashOrderPublicationFaultPointV1 point;

    /** 武装一次确定性失败。 */
    private void arm(CashOrderPublicationFaultPointV1 nextPoint) {
      point = nextPoint;
    }

    /** {@inheritDoc} */
    @Override
    public void check(CashOrderPublicationFaultPointV1 reached) {
      if (reached == point) {
        throw new IllegalStateException("injected publication failure at " + reached);
      }
    }
  }
}
