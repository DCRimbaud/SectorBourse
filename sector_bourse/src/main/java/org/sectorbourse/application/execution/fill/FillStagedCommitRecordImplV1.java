/*
 * 职责：承载经过完整闭包校验的已提交 fill record 具体实现。
 * 边界：包内构造，字段不可变；不得作为跨 owner 发布 token 或绕过协调器校验。
 */
package org.sectorbourse.application.execution.fill;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.execution.fill.FillContractText;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitClosureValidatorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3EvidenceV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 由 fill 协调器拥有的包内具体已提交记录。 */
final class FillStagedCommitRecordImplV1 implements FillStagedCommitRecordV1 {
  private final String fillId;
  private final String accountId;
  private final GenerationId generationId;
  private final FillStagedCommitMarketStateV1 beforeMarketState;
  private final FillStagedCommitMarketStateV1 afterMarketState;
  private final ExecutionIntentV1 intent;
  private final FillProposalV1 proposal;
  private final RemainderInstructionV1 remainderInstruction;
  private final LedgerTransaction ledgerTransaction;
  private final Money fee;
  private final String ledgerStagingTokenId;
  private final FillParticipantImpactRecordV1 attributionRecord;
  private final FillJournalEntryV1 journalEntry;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final FillStagedCommitStage3EvidenceV1 stage3Evidence;

  /**
   * 创建一条已完整校验的 committed record。
   *
   * @param fillId fill 身份
   * @param accountId 所属账户
   * @param generationId 存档 generation
   * @param beforeMarketState 变更前组合状态
   * @param afterMarketState 变更后组合状态
   * @param intent 执行意图
   * @param proposal 成交提案
   * @param remainderInstruction 可选剩余量指令
   * @param ledgerTransaction 已提交 ledger transaction
   * @param fee 结算费用
   * @param ledgerStagingTokenId ledger 候选身份
   * @param attributionRecord 归因记录
   * @param journalEntry journal 条目
   * @param impactTransitionPolicy 本次转移使用的精确 impact 策略
   * @return 包内具体记录
   */
  static FillStagedCommitRecordImplV1 create(
      String fillId,
      String accountId,
      GenerationId generationId,
      FillStagedCommitMarketStateV1 beforeMarketState,
      FillStagedCommitMarketStateV1 afterMarketState,
      ExecutionIntentV1 intent,
      FillProposalV1 proposal,
      RemainderInstructionV1 remainderInstruction,
      LedgerTransaction ledgerTransaction,
      Money fee,
      String ledgerStagingTokenId,
      FillParticipantImpactRecordV1 attributionRecord,
      FillJournalEntryV1 journalEntry,
      FillImpactTransitionPolicyV1 impactTransitionPolicy) {
    return new FillStagedCommitRecordImplV1(
        fillId,
        accountId,
        generationId,
        beforeMarketState,
        afterMarketState,
        intent,
        proposal,
        remainderInstruction,
        ledgerTransaction,
        fee,
        ledgerStagingTokenId,
        attributionRecord,
        journalEntry,
        impactTransitionPolicy,
        null);
  }

  /**
   * 使用可选 Stage 3 lot 证据创建已完整校验的 committed record。
   *
   * @param fillId fill 身份
   * @param accountId 所属账户
   * @param generationId 存档 generation
   * @param beforeMarketState 变更前组合状态
   * @param afterMarketState 变更后组合状态
   * @param intent 执行意图
   * @param proposal 成交提案
   * @param remainderInstruction 可选剩余量指令
   * @param ledgerTransaction 已提交 ledger transaction
   * @param fee 结算费用
   * @param ledgerStagingTokenId ledger 候选身份
   * @param attributionRecord 归因记录
   * @param journalEntry journal 条目
   * @param impactTransitionPolicy 本次转移使用的精确 impact 策略
   * @param stage3Evidence 可选精确 Stage 3 lot 证据
   * @return 包内具体记录
   */
  static FillStagedCommitRecordImplV1 create(
      String fillId,
      String accountId,
      GenerationId generationId,
      FillStagedCommitMarketStateV1 beforeMarketState,
      FillStagedCommitMarketStateV1 afterMarketState,
      ExecutionIntentV1 intent,
      FillProposalV1 proposal,
      RemainderInstructionV1 remainderInstruction,
      LedgerTransaction ledgerTransaction,
      Money fee,
      String ledgerStagingTokenId,
      FillParticipantImpactRecordV1 attributionRecord,
      FillJournalEntryV1 journalEntry,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      FillStagedCommitStage3EvidenceV1 stage3Evidence) {
    return new FillStagedCommitRecordImplV1(
        fillId,
        accountId,
        generationId,
        beforeMarketState,
        afterMarketState,
        intent,
        proposal,
        remainderInstruction,
        ledgerTransaction,
        fee,
        ledgerStagingTokenId,
        attributionRecord,
        journalEntry,
        impactTransitionPolicy,
        stage3Evidence);
  }

  private FillStagedCommitRecordImplV1(
      String fillId,
      String accountId,
      GenerationId generationId,
      FillStagedCommitMarketStateV1 beforeMarketState,
      FillStagedCommitMarketStateV1 afterMarketState,
      ExecutionIntentV1 intent,
      FillProposalV1 proposal,
      RemainderInstructionV1 remainderInstruction,
      LedgerTransaction ledgerTransaction,
      Money fee,
      String ledgerStagingTokenId,
      FillParticipantImpactRecordV1 attributionRecord,
      FillJournalEntryV1 journalEntry,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      FillStagedCommitStage3EvidenceV1 stage3Evidence) {
    this.fillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    this.accountId = FillContractText.requireIdentifier(accountId, "accountId", 64);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.beforeMarketState = Objects.requireNonNull(beforeMarketState, "beforeMarketState");
    this.afterMarketState = Objects.requireNonNull(afterMarketState, "afterMarketState");
    this.intent = Objects.requireNonNull(intent, "intent");
    this.proposal = Objects.requireNonNull(proposal, "proposal");
    this.remainderInstruction = remainderInstruction;
    this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
    this.fee = Objects.requireNonNull(fee, "fee");
    this.ledgerStagingTokenId =
        FillContractText.requireIdentifier(ledgerStagingTokenId, "ledgerStagingTokenId", 128);
    this.attributionRecord = Objects.requireNonNull(attributionRecord, "attributionRecord");
    this.journalEntry = Objects.requireNonNull(journalEntry, "journalEntry");
    this.impactTransitionPolicy =
        Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
    this.stage3Evidence = stage3Evidence;
    FillStagedCommitClosureValidatorV1.validateRecord(this);
  }

  @Override
  public String fillId() {
    return fillId;
  }

  @Override
  public String accountId() {
    return accountId;
  }

  @Override
  public GenerationId generationId() {
    return generationId;
  }

  @Override
  public FillStagedCommitMarketStateV1 beforeMarketState() {
    return beforeMarketState;
  }

  @Override
  public FillStagedCommitMarketStateV1 afterMarketState() {
    return afterMarketState;
  }

  @Override
  public ExecutionIntentV1 intent() {
    return intent;
  }

  @Override
  public FillProposalV1 proposal() {
    return proposal;
  }

  @Override
  public Optional<RemainderInstructionV1> remainderInstruction() {
    return Optional.ofNullable(remainderInstruction);
  }

  @Override
  public LedgerTransaction ledgerTransaction() {
    return copyLedgerTransaction(ledgerTransaction);
  }

  @Override
  public Money fee() {
    return fee;
  }

  @Override
  public String ledgerStagingTokenId() {
    return ledgerStagingTokenId;
  }

  @Override
  public FillParticipantImpactRecordV1 attributionRecord() {
    return attributionRecord;
  }

  @Override
  public FillJournalEntryV1 journalEntry() {
    return journalEntry;
  }

  @Override
  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  @Override
  public String impactTransitionPolicyHash() {
    return impactTransitionPolicy.policyHash();
  }

  @Override
  public Optional<FillStagedCommitStage3EvidenceV1> stage3Evidence() {
    return Optional.ofNullable(stage3Evidence);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillStagedCommitRecordV1)) {
      return false;
    }
    FillStagedCommitRecordV1 that = (FillStagedCommitRecordV1) other;
    return fillId.equals(that.fillId())
        && accountId.equals(that.accountId())
        && generationId.equals(that.generationId())
        && beforeMarketState.equals(that.beforeMarketState())
        && afterMarketState.equals(that.afterMarketState())
        && intent.equals(that.intent())
        && proposal.equals(that.proposal())
        && Objects.equals(remainderInstruction, that.remainderInstruction().orElse(null))
        && ledgerTransaction.equals(that.ledgerTransaction())
        && fee.equals(that.fee())
        && ledgerStagingTokenId.equals(that.ledgerStagingTokenId())
        && attributionRecord.equals(that.attributionRecord())
        && journalEntry.equals(that.journalEntry())
        && impactTransitionPolicy.equals(that.impactTransitionPolicy())
        && Objects.equals(stage3Evidence, that.stage3Evidence().orElse(null));
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        fillId,
        accountId,
        generationId,
        beforeMarketState,
        afterMarketState,
        intent,
        proposal,
        remainderInstruction,
        ledgerTransaction,
        fee,
        ledgerStagingTokenId,
        attributionRecord,
        journalEntry,
        impactTransitionPolicy,
        stage3Evidence);
  }

  private static LedgerTransaction copyLedgerTransaction(LedgerTransaction source) {
    return new LedgerTransaction(
        source.transactionId(),
        source.accountId(),
        source.idempotencyKey(),
        source.tick(),
        source.kind(),
        source.status(),
        source.sourceEventId().orElse(null),
        source.sourceBusinessKey().orElse(null),
        source.terminationBatchIdentityHash().orElse(null),
        source.settlementCashflowVersion().orElse(0),
        source.postings());
  }
}
