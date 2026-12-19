/*
 * 职责：FillStagedCommitContextV1 的当地经济封闭测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture.ContextBuilder;

/** FillStagedCommitContextV1 的当地经济封闭测试。 */
class FillStagedCommitContextV1Test {
  @Test
  void rejectsWrongNotional() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.ledgerTransaction =
        transaction(
            FillStagedCommitTestFixture.ACCOUNT_ID,
            FillStagedCommitTestFixture.FILL_ID,
            Arrays.asList(
                LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofMinorUnits(99_999L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofMinorUnits(99_999L))));
    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsWrongSide() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.ledgerTransaction =
        transaction(
            FillStagedCommitTestFixture.ACCOUNT_ID,
            FillStagedCommitTestFixture.FILL_ID,
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.LONG_POSITION, Money.ofCredits(10L))));
    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsWrongPositionAccount() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.ledgerTransaction =
        transaction(
            FillStagedCommitTestFixture.ACCOUNT_ID,
            FillStagedCommitTestFixture.FILL_ID,
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_RESERVED_ORDER, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(10L))));
    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsWrongAccount() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.accountId = "different-account";
    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsExtraBalancedPosting() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.ledgerTransaction =
        transaction(
            FillStagedCommitTestFixture.ACCOUNT_ID,
            FillStagedCommitTestFixture.FILL_ID,
            Arrays.asList(
                LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(10L)),
                LedgerPosting.debit(AccountCode.REALIZED_PNL, Money.ofMinorUnits(1L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofMinorUnits(1L))));
    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsFeeAboveNotional() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.fee = Money.ofCredits(11L);
    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsImpactPolicyMathematicsVersionMismatch() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState original = builder.afterImpact;
    builder.afterImpact =
        FillStagedCommitTestFixture.impactVariant(
            original,
            original.permanentImpact(),
            original.inventoryPressureBps(),
            original.lastDecayTick(),
            "market-math-v2");

    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsProposalParticipantHashTampering() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    FillProposalV1 original = builder.proposal;
    builder.proposal =
        new FillProposalV1(
            original.proposalId(),
            original.intentId(),
            original.generationId(),
            original.tick(),
            original.executableQuantity(),
            original.referencePrice(),
            original.fillPrice(),
            original.temporaryImpactBps(),
            original.requestedPermanentImpactBps(),
            original.realizedPermanentImpactBps(),
            original.remainderInstructionId().orElse(null),
            FillStagedCommitTestFixture.hash('9'),
            original.marketBaseSnapshotHash());

    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void rejectsImpactPolicyVariationThatDoesNotMatchTheProjectedState() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.impactPolicy =
        FillImpactTransitionPolicyV1.create(
            org.sectorbourse.contracts.market.RatePpm.ofUnitInterval(1_000_000L),
            RateBps.ofMinorUnits(40L),
            RateBps.ofMinorUnits(99L),
            RateBps.ofMinorUnits(0L),
            "market-math-v1");

    FillStagedCommitResultV1 result = scenario.coordinator().commit(builder.build());

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.IMPACT_MISMATCH, result.reasonCode().get());
  }

  @Test
  void rejectsDecayTickAfterTheFillTick() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState before = builder.beforeMarket.impactState();
    ImpactState changed =
        FillStagedCommitTestFixture.impactVariant(
            before,
            before.permanentImpact(),
            before.inventoryPressureBps(),
            1L,
            before.mathAlgorithmVersion());
    builder.beforeMarket =
        new org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1(
            FillStagedCommitTestFixture.snapshot(changed, 0L, 1L),
            builder.beforeMarket.dayState(),
            changed);

    assertThrows(IllegalArgumentException.class, builder::build);
  }

  private static LedgerTransaction transaction(
      String accountId, String fillId, java.util.List<LedgerPosting> postings) {
    return new LedgerTransaction(
        FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
        accountId,
        "idem/" + fillId,
        0L,
        LedgerTransactionKind.TRADE_SETTLEMENT,
        LedgerStatus.COMMITTED,
        fillId,
        "sector_bourse.fill/" + fillId,
        postings);
  }
}
