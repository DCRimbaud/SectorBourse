/*
 * 职责：在显式恢复时重建并校验一条 owner 签发的已提交 fill record。
 * 边界：不是 permit 或发布能力；只接受已校验的周边市场、journal、归因和 ledger 证据。
 */
package org.sectorbourse.application.execution.fill;

import java.util.Objects;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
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

/**
 * 在显式状态恢复期间重建已提交 fill record 的 owner 批准工厂。
 *
 * <p>该工厂不是 permit 或发布能力。它重建 owner 签发的具体记录并执行完整闭包校验，只允许已经 验证周边 market、journal、attribution 与 ledger
 * 状态的 runtime 使用。
 */
public final class FillStagedCommitRecordFactoryV1 {
  private FillStagedCommitRecordFactoryV1() {}

  /**
   * 从已验证 runtime 快照重建一条已提交 fill record。
   *
   * @param fillId fill 身份
   * @param accountId 所属账户身份
   * @param generationId 存档 generation
   * @param beforeMarketState 变更前市场组合
   * @param afterMarketState 变更后市场组合
   * @param intent 执行意图
   * @param proposal 成交提案
   * @param remainderInstruction 可选剩余量指令
   * @param ledgerTransaction 已提交结算 transaction
   * @param fee 结算费用
   * @param ledgerStagingTokenId 保留的 ledger staging 身份
   * @param attributionRecord 已提交归因记录
   * @param journalEntry 已提交 journal entry
   * @param impactTransitionPolicy 精确 impact 转移策略
   * @param stage3Evidence 可选 Stage 3 lot 证据
   * @return 已验证且由 owner 签发的记录
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 记录闭包校验失败时抛出
   */
  public static FillStagedCommitRecordV1 restore(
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
    FillStagedCommitRecordV1 record =
        FillStagedCommitRecordImplV1.create(
            fillId,
            accountId,
            generationId,
            Objects.requireNonNull(beforeMarketState, "beforeMarketState"),
            Objects.requireNonNull(afterMarketState, "afterMarketState"),
            Objects.requireNonNull(intent, "intent"),
            Objects.requireNonNull(proposal, "proposal"),
            remainderInstruction,
            Objects.requireNonNull(ledgerTransaction, "ledgerTransaction"),
            Objects.requireNonNull(fee, "fee"),
            ledgerStagingTokenId,
            Objects.requireNonNull(attributionRecord, "attributionRecord"),
            Objects.requireNonNull(journalEntry, "journalEntry"),
            Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy"),
            stage3Evidence);
    FillStagedCommitClosureValidatorV1.validateRecord(record);
    return record;
  }
}
