/*
 * 测试职责：验证已提交 fill record 工厂闭包和结果构造边界。
 * 边界：不发布 owner 状态；非法证据或跨对象身份不一致必须拒绝。
 */
package org.sectorbourse.application.execution.fill;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;

/** 已提交 fill record 的校验工厂与封闭结果测试。 */
class FillStagedCommitRecordV1Test {
  @Test
  void recordFactoryRejectsJournalEntryThatIsNotItsOwnChild() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record =
        scenario.coordinator().commit(scenario.context).record().get();
    FillJournalEntryV1 original = record.journalEntry();
    FillJournalEntryV1 mismatched =
        new FillJournalEntryV1(
            original.journalIdempotencyKey(),
            "different-fill",
            original.generationId(),
            original.participantLiquidityInputHash(),
            original.marketBaseSnapshotHash(),
            original.ledgerTransactionId(),
            original.participantImpactRecordId(),
            original.proposalId(),
            original.remainderInstructionId().orElse(null),
            original.fillQuantity(),
            original.fillPrice(),
            original.snapshotBeforeHash(),
            original.snapshotAfterHash(),
            original.dayStateBeforeHash(),
            original.dayStateAfterHash(),
            original.impactStateBeforeHash(),
            original.impactStateAfterHash(),
            original.impactTransitionPolicyHash());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            FillStagedCommitRecordImplV1.create(
                record.fillId(),
                record.accountId(),
                record.generationId(),
                record.beforeMarketState(),
                record.afterMarketState(),
                record.intent(),
                record.proposal(),
                record.remainderInstruction().orElse(null),
                record.ledgerTransaction(),
                record.fee(),
                record.ledgerStagingTokenId(),
                record.attributionRecord(),
                mismatched,
                record.impactTransitionPolicy()));
  }

  @Test
  void committedAndReplayResultsExposeNoPublicArbitraryRecordConstructor() {
    assertTrue(FillStagedCommitRecordV1.class.isInterface());
    assertTrue(FillStagedCommitResultV1.class.isInterface());
    assertFalse(Modifier.isPublic(FillStagedCommitRecordImplV1.class.getModifiers()));
    assertFalse(Modifier.isPublic(FillStagedCommitResultImplV1.class.getModifiers()));
    for (java.lang.reflect.Method method : FillStagedCommitRecordV1.class.getDeclaredMethods()) {
      assertFalse(
          Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers()));
    }
    for (java.lang.reflect.Method method : FillStagedCommitResultV1.class.getDeclaredMethods()) {
      assertFalse(
          Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers()));
    }
    for (Constructor<?> constructor : FillStagedCommitResultV1.class.getDeclaredConstructors()) {
      assertTrue(Modifier.isPrivate(constructor.getModifiers()));
    }
  }

  @Test
  void publicContractsExposeNoSuccessOrRecordFactory() {
    assertThrows(
        NoSuchMethodException.class,
        () ->
            FillStagedCommitResultV1.class.getMethod("committed", FillStagedCommitRecordV1.class));
    assertThrows(
        NoSuchMethodException.class,
        () -> FillStagedCommitResultV1.class.getMethod("replayed", FillStagedCommitRecordV1.class));
    assertThrows(
        NoSuchMethodException.class, () -> FillStagedCommitRecordV1.class.getMethod("create"));
  }

  @Test
  void recordFactoryRejectsProposalParticipantHashTampering() {
    FillStagedCommitRecordV1 record = committedRecord();
    org.sectorbourse.contracts.execution.FillProposalV1 original = record.proposal();
    org.sectorbourse.contracts.execution.FillProposalV1 tampered =
        new org.sectorbourse.contracts.execution.FillProposalV1(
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

    assertThrows(
        IllegalArgumentException.class,
        () ->
            FillStagedCommitRecordImplV1.create(
                record.fillId(),
                record.accountId(),
                record.generationId(),
                record.beforeMarketState(),
                record.afterMarketState(),
                record.intent(),
                tampered,
                record.remainderInstruction().orElse(null),
                record.ledgerTransaction(),
                record.fee(),
                record.ledgerStagingTokenId(),
                record.attributionRecord(),
                record.journalEntry(),
                record.impactTransitionPolicy()));
  }

  @Test
  void recordFactoryRejectsJournalMarketBaseHashTampering() {
    FillStagedCommitRecordV1 record = committedRecord();
    FillJournalEntryV1 original = record.journalEntry();
    FillJournalEntryV1 tampered =
        journalWith(
            original, FillStagedCommitTestFixture.hash('9'), original.impactTransitionPolicyHash());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            FillStagedCommitRecordImplV1.create(
                record.fillId(),
                record.accountId(),
                record.generationId(),
                record.beforeMarketState(),
                record.afterMarketState(),
                record.intent(),
                record.proposal(),
                record.remainderInstruction().orElse(null),
                record.ledgerTransaction(),
                record.fee(),
                record.ledgerStagingTokenId(),
                record.attributionRecord(),
                tampered,
                record.impactTransitionPolicy()));
  }

  @Test
  void recordFactoryRejectsJournalPolicyHashTampering() {
    FillStagedCommitRecordV1 record = committedRecord();
    FillJournalEntryV1 original = record.journalEntry();
    FillJournalEntryV1 tampered =
        journalWith(
            original, original.marketBaseSnapshotHash(), FillStagedCommitTestFixture.hash('8'));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            FillStagedCommitRecordImplV1.create(
                record.fillId(),
                record.accountId(),
                record.generationId(),
                record.beforeMarketState(),
                record.afterMarketState(),
                record.intent(),
                record.proposal(),
                record.remainderInstruction().orElse(null),
                record.ledgerTransaction(),
                record.fee(),
                record.ledgerStagingTokenId(),
                record.attributionRecord(),
                tampered,
                record.impactTransitionPolicy()));
  }

  @Test
  void recordFactoryRejectsWrongPostingAmount() {
    FillStagedCommitRecordV1 record = committedRecord();
    LedgerTransaction wrongAmount =
        settlement(
            Arrays.asList(
                LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofMinorUnits(99_999L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofMinorUnits(99_999L))));

    assertThrows(
        IllegalArgumentException.class,
        () -> create(record, record.accountId(), wrongAmount, record.fee()));
  }

  @Test
  void recordFactoryRejectsWrongDirection() {
    FillStagedCommitRecordV1 record = committedRecord();
    LedgerTransaction wrongDirection =
        settlement(
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.LONG_POSITION, Money.ofCredits(10L))));

    assertThrows(
        IllegalArgumentException.class,
        () -> create(record, record.accountId(), wrongDirection, record.fee()));
  }

  @Test
  void recordFactoryRejectsWrongAccount() {
    FillStagedCommitRecordV1 record = committedRecord();

    assertThrows(
        IllegalArgumentException.class,
        () -> create(record, "other-account", record.ledgerTransaction(), record.fee()));
  }

  @Test
  void recordFactoryRejectsWrongFee() {
    FillStagedCommitRecordV1 record = committedRecord();

    assertThrows(
        IllegalArgumentException.class,
        () -> create(record, record.accountId(), record.ledgerTransaction(), Money.ofCredits(1L)));
  }

  private static FillStagedCommitRecordV1 committedRecord() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    return scenario.coordinator().commit(scenario.context).record().get();
  }

  private static LedgerTransaction settlement(java.util.List<LedgerPosting> postings) {
    return new LedgerTransaction(
        FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
        FillStagedCommitTestFixture.ACCOUNT_ID,
        "idem/" + FillStagedCommitTestFixture.FILL_ID,
        0L,
        LedgerTransactionKind.TRADE_SETTLEMENT,
        LedgerStatus.COMMITTED,
        FillStagedCommitTestFixture.FILL_ID,
        "sector_bourse.fill/" + FillStagedCommitTestFixture.FILL_ID,
        postings);
  }

  private static FillStagedCommitRecordV1 create(
      FillStagedCommitRecordV1 record,
      String accountId,
      LedgerTransaction ledgerTransaction,
      Money fee) {
    return FillStagedCommitRecordImplV1.create(
        record.fillId(),
        accountId,
        record.generationId(),
        record.beforeMarketState(),
        record.afterMarketState(),
        record.intent(),
        record.proposal(),
        record.remainderInstruction().orElse(null),
        ledgerTransaction,
        fee,
        record.ledgerStagingTokenId(),
        record.attributionRecord(),
        record.journalEntry(),
        record.impactTransitionPolicy());
  }

  private static FillJournalEntryV1 journalWith(
      FillJournalEntryV1 source, String marketBaseHash, String policyHash) {
    return new FillJournalEntryV1(
        source.journalIdempotencyKey(),
        source.fillId(),
        source.generationId(),
        source.participantLiquidityInputHash(),
        marketBaseHash,
        source.ledgerTransactionId(),
        source.participantImpactRecordId(),
        source.proposalId(),
        source.remainderInstructionId().orElse(null),
        source.fillQuantity(),
        source.fillPrice(),
        source.snapshotBeforeHash(),
        source.snapshotAfterHash(),
        source.dayStateBeforeHash(),
        source.dayStateAfterHash(),
        source.impactStateBeforeHash(),
        source.impactStateAfterHash(),
        policyHash);
  }
}
