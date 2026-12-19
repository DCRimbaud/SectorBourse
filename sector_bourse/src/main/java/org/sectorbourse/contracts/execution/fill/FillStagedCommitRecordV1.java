// 只读接口：一次成功 FillStagedCommit 返回的已提交成交记录。
// 暴露成交/账户标识、保存代次、前后市场状态复合体、意图、提案、余量指令、账簿事务、费用、账本暂存令牌、归属记录、日志分录及带哈希的冲击转换策略。
// 无公开的具体成功构造入口；受支持的日志/运行时只接受所有者签发的持久化记录。
// stage3Evidence 默认为空，仅现金订单成交时返回 Stage 3 已提交手证据。

package org.sectorbourse.contracts.execution.fill;

import java.util.Optional;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 只读的已提交记录，由一次成功的 FillStagedCommit 返回。
 *
 * <p>不暴露任何公开的具体成功构造入口。调用方可以实现此 接口，但受支持的日志/运行时只接受所有者签发的持久化记录。
 */
public interface FillStagedCommitRecordV1 {
  /**
   * 返回成交标识。
   *
   * @return 成交标识
   */
  String fillId();

  /**
   * 返回所属账簿账户标识。
   *
   * @return 账户标识
   */
  String accountId();

  /**
   * 返回保存代次。
   *
   * @return 保存代次
   */
  GenerationId generationId();

  /**
   * 返回先前的市场状态复合体。
   *
   * @return 先前的市场状态复合体
   */
  FillStagedCommitMarketStateV1 beforeMarketState();

  /**
   * 返回已提交的市场状态复合体。
   *
   * @return 已提交的市场状态复合体
   */
  FillStagedCommitMarketStateV1 afterMarketState();

  /**
   * 返回执行意图。
   *
   * @return 执行意图
   */
  ExecutionIntentV1 intent();

  /**
   * 返回成交提案。
   *
   * @return 成交提案
   */
  FillProposalV1 proposal();

  /**
   * 返回可选的余量指令。
   *
   * @return 可选的余量指令
   */
  Optional<RemainderInstructionV1> remainderInstruction();

  /**
   * 返回一个独立的已提交账簿事务。
   *
   * @return 已提交的账簿事务
   */
  LedgerTransaction ledgerTransaction();

  /**
   * 返回非负的结算费用。
   *
   * @return 结算费用
   */
  Money fee();

  /**
   * 返回不透明的账簿暂存令牌标识。
   *
   * @return 不透明的账簿令牌标识
   */
  String ledgerStagingTokenId();

  /**
   * 返回已提交的归属记录。
   *
   * @return 归属记录
   */
  FillParticipantImpactRecordV1 attributionRecord();

  /**
   * 返回已提交的日志分录。
   *
   * @return 日志分录
   */
  FillJournalEntryV1 journalEntry();

  /**
   * 返回此成交所使用的确切冲击转换策略。
   *
   * @return 带版本的冲击策略
   */
  FillImpactTransitionPolicyV1 impactTransitionPolicy();

  /**
   * 返回此记录所审计的确切冲击策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  String impactTransitionPolicyHash();

  /**
   * 当此记录属于现金订单成交时，返回 Stage 3 已提交手证据。
   *
   * @return 可选的 Stage 3 证据
   */
  default Optional<FillStagedCommitStage3EvidenceV1> stage3Evidence() {
    return Optional.empty();
  }
}
