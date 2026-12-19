/*
 * 职责：证明第三阶段许可证没有公开出版物或权威表面。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitRuntime;
import org.sectorbourse.application.trading.CashTradingApplicationService;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitExecutionPortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitGuaranteeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedRecoveryEvidenceV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.modules.execution.ExecutionProjectionPlanner;

/** 证明第三阶段许可证没有公开出版物或权威表面。 */
class OpaqueStage3PermitTest {
  @Test
  void maliciousFillPortCannotOpenAuthorityOrPublishAdditionalOwner() throws Exception {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10000L);
    RejectingFillPort fillPort = new RejectingFillPort(fixture.fillRuntime, fixture.barrier);
    CashOrderLifecycleService orders =
        new CashOrderLifecycleService(
            fixture.barrier,
            fixture.staging,
            fixture.accountReadModel,
            fixture.lotStore,
            fillPort,
            fixture.stage3Authority,
            CashOrderTestFixture.GENERATION_ID,
            CashOrderTestFixture.defaultPolicy());
    CashTradingApplicationService application =
        new CashTradingApplicationService(
            fixture.barrier, orders, fixture.quotes, new ExecutionProjectionPlanner());

    org.sectorbourse.contracts.order.OrderV2 order =
        application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "opaque-permit", 1L))
            .orderView()
            .get()
            .order();
    org.sectorbourse.contracts.order.CashTradingTickCommandV1 tick =
        fixture.tick(order, 2L, ExecutionDayTickFenceV1.WITHIN_DAY, 10L, 10L, 1L, "opaque-permit");
    org.sectorbourse.contracts.order.OrderReadViewV1 beforeView =
        orders.read(order.accountId(), order.orderId()).get();
    List<PositionLotV1> beforeLots = fixture.accountReadModel.positions(order.accountId());
    String beforeLedgerHash = fixture.ledger.ledgerHash(order.accountId());
    int beforeTransactionCount = fixture.ledger.snapshot(order.accountId()).transactionCount();
    FillStagedCommitMarketStateV1 beforeMarket = fixture.fillRuntime.currentMarketState().get();

    org.sectorbourse.contracts.order.OrderResultV1 result = application.processTick(tick);

    assertEquals(org.sectorbourse.contracts.order.OrderCommandStatusV1.REJECTED, result.status());
    assertNotNull(fillPort.permit.get());
    assertNoPublicPermitSurface();
    org.sectorbourse.contracts.order.OrderReadViewV1 afterView =
        orders.read(order.accountId(), order.orderId()).get();
    assertEquals(beforeView.order(), afterView.order());
    assertEquals(beforeView.reservation(), afterView.reservation());
    assertEquals(beforeView.events(), afterView.events());
    assertEquals(beforeLots, fixture.accountReadModel.positions(order.accountId()));
    assertEquals(beforeLedgerHash, fixture.ledger.ledgerHash(order.accountId()));
    assertEquals(
        beforeTransactionCount, fixture.ledger.snapshot(order.accountId()).transactionCount());
    assertEquals(beforeMarket, fixture.fillRuntime.currentMarketState().get());
  }

  private static void assertNoPublicPermitSurface() {
    Class<FillStagedCommitStage3PermitV1> type = FillStagedCommitStage3PermitV1.class;
    assertEquals(0, type.getConstructors().length);
    for (String name :
        Arrays.asList("authority", "context", "participant", "evidence", "publish", "rollback")) {
      assertThrows(NoSuchMethodException.class, () -> type.getMethod(name));
    }
  }

  /** 收到真实许可证但无法使用的敌对端口。 */
  private static final class RejectingFillPort implements FillStagedCommitExecutionPortV1 {
    private final InMemoryFillStagedCommitRuntime delegate;
    private final MutationBarrierV1 barrier;
    private final AtomicReference<FillStagedCommitStage3PermitV1> permit =
        new AtomicReference<FillStagedCommitStage3PermitV1>();

    private RejectingFillPort(InMemoryFillStagedCommitRuntime delegate, MutationBarrierV1 barrier) {
      this.delegate = delegate;
      this.barrier = barrier;
    }

    @Override
    public FillStagedCommitResultV1 commit(
        FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant) {
      return rejected();
    }

    @Override
    public FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 value) {
      permit.set(value);
      return rejected();
    }

    @Override
    public Optional<FillStagedCommitMarketStateV1> currentMarketState() {
      return delegate.currentMarketState();
    }

    @Override
    public Optional<FillImpactTransitionPolicyV1> impactTransitionPolicy() {
      return delegate.impactTransitionPolicy();
    }

    @Override
    public org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort.PriceTransitionPortV1
        priceTransitionPort() {
      return delegate.priceTransitionPort();
    }

    @Override
    public Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
      return delegate.findRecord(journalIdempotencyKey);
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }

    private static FillStagedCommitResultV1 rejected() {
      return new RejectedResult();
    }
  }

  /** 敌对端口使用的最小结构化拒绝。 */
  private static final class RejectedResult implements FillStagedCommitResultV1 {
    @Override
    public FillStagedCommitStatusV1 status() {
      return FillStagedCommitStatusV1.REJECTED;
    }

    @Override
    public Optional<FillStagedCommitRecordV1> record() {
      return Optional.empty();
    }

    @Override
    public Optional<FillStagedCommitReasonCodeV1> reasonCode() {
      return Optional.of(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
    }

    @Override
    public FillStagedCommitGuaranteeV1 guarantee() {
      return FillStagedCommitGuaranteeV1.IN_PROCESS_LOGICAL_ONLY;
    }

    @Override
    public Optional<FillStagedRecoveryEvidenceV1> recoveryEvidence() {
      return Optional.empty();
    }
  }
}
