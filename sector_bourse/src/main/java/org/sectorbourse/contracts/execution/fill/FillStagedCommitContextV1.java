// 一次逻辑 FillStagedCommit 的不可变输入上下文值对象。
// 构造时校验标识长度、SHA-256 哈希格式、费用非负，并要求日志幂等键等于 canonicalJournalIdempotencyKey 的规范形式。
// 本地校验强制预算增量等于实际成交数量、成交序列恰好加一、tick 与日标识不变、影响策略数学版本一致。
// 提供 canonicalJournalIdempotencyKey 静态方法生成 fill-journal/代次/成交/账本事务/归因标识的规范键。
// ledgerTransaction 访问器返回不可变值副本，防止外部修改共享事务候选。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.ExecutionIntentV1;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 一次逻辑 FillStagedCommit 的不可变输入上下文。 */
public final class FillStagedCommitContextV1 {
  private final String fillId;
  private final String accountId;
  private final GenerationId generationId;
  private final String participantLiquidityInputHash;
  private final String marketBaseSnapshotHash;
  private final FillStagedCommitBudgetStateV1 beforeBudget;
  private final FillStagedCommitBudgetStateV1 afterBudget;
  private final FillStagedCommitMarketStateV1 beforeMarketState;
  private final ImpactState afterImpactState;
  private final FillImpactTransitionPolicyV1 impactTransitionPolicy;
  private final Quantity actualFillQuantity;
  private final Price actualFillPrice;
  private final Money fee;
  private final ExecutionIntentV1 intent;
  private final FillProposalV1 proposal;
  private final RemainderInstructionV1 remainderInstruction;
  private final LedgerTransaction ledgerTransaction;
  private final LedgerPartitionVersion expectedLedgerVersion;
  private final String participantImpactRecordId;
  private final String journalIdempotencyKey;

  /**
   * 创建一个经过本地校验的暂存成交上下文。
   *
   * @param fillId 稳定的成交标识
   * @param accountId 所属账本账户标识
   * @param generationId 保存代次
   * @param participantLiquidityInputHash 参与者输入哈希
   * @param marketBaseSnapshotHash 市场基础哈希
   * @param beforeBudget 成交前的预算围栏
   * @param afterBudget 成交后的预期预算围栏
   * @param beforeMarketState 当前市场状态复合体
   * @param afterImpactState 成交后的预期影响状态
   * @param impactTransitionPolicy 带版本的影响转换策略
   * @param actualFillQuantity 提供给结算的实际数量
   * @param actualFillPrice 提供给结算的实际价格
   * @param fee 非负结算费用
   * @param intent 执行意图
   * @param proposal 成交提案
   * @param remainderInstruction 可选的余量指令
   * @param ledgerTransaction 完整构建的账本事务候选
   * @param expectedLedgerVersion 预期的账户账本版本
   * @param participantImpactRecordId 稳定的归因标识
   * @param journalIdempotencyKey 稳定的成交日志键
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果本地标识、哈希、数量或围栏不一致
   */
  public FillStagedCommitContextV1(
      String fillId,
      String accountId,
      GenerationId generationId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      FillStagedCommitBudgetStateV1 beforeBudget,
      FillStagedCommitBudgetStateV1 afterBudget,
      FillStagedCommitMarketStateV1 beforeMarketState,
      ImpactState afterImpactState,
      FillImpactTransitionPolicyV1 impactTransitionPolicy,
      Quantity actualFillQuantity,
      Price actualFillPrice,
      Money fee,
      ExecutionIntentV1 intent,
      FillProposalV1 proposal,
      RemainderInstructionV1 remainderInstruction,
      LedgerTransaction ledgerTransaction,
      LedgerPartitionVersion expectedLedgerVersion,
      String participantImpactRecordId,
      String journalIdempotencyKey) {
    this.fillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    this.accountId = FillContractText.requireIdentifier(accountId, "accountId", 64);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.participantLiquidityInputHash =
        FillContractText.requireSha256(
            participantLiquidityInputHash, "participantLiquidityInputHash");
    this.marketBaseSnapshotHash =
        FillContractText.requireSha256(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.beforeBudget = Objects.requireNonNull(beforeBudget, "beforeBudget");
    this.afterBudget = Objects.requireNonNull(afterBudget, "afterBudget");
    this.beforeMarketState = Objects.requireNonNull(beforeMarketState, "beforeMarketState");
    this.afterImpactState = Objects.requireNonNull(afterImpactState, "afterImpactState");
    this.impactTransitionPolicy =
        Objects.requireNonNull(impactTransitionPolicy, "impactTransitionPolicy");
    this.actualFillQuantity = Objects.requireNonNull(actualFillQuantity, "actualFillQuantity");
    this.actualFillPrice = Objects.requireNonNull(actualFillPrice, "actualFillPrice");
    this.fee = Objects.requireNonNull(fee, "fee");
    if (fee.isNegative()) {
      throw new IllegalArgumentException("fee must be non-negative");
    }
    this.intent = Objects.requireNonNull(intent, "intent");
    this.proposal = Objects.requireNonNull(proposal, "proposal");
    this.remainderInstruction = remainderInstruction;
    this.ledgerTransaction = Objects.requireNonNull(ledgerTransaction, "ledgerTransaction");
    this.expectedLedgerVersion =
        Objects.requireNonNull(expectedLedgerVersion, "expectedLedgerVersion");
    this.participantImpactRecordId =
        FillContractText.requireIdentifier(
            participantImpactRecordId, "participantImpactRecordId", 128);
    this.journalIdempotencyKey =
        FillContractText.requireIdentifier(journalIdempotencyKey, "journalIdempotencyKey", 256);
    if (!this.journalIdempotencyKey.equals(
        canonicalJournalIdempotencyKey(
            generationId, fillId, ledgerTransaction.transactionId(), participantImpactRecordId))) {
      throw new IllegalArgumentException("journal idempotency key is not canonical");
    }
    validateLocalIdentity();
  }

  /**
   * 返回规范的 Stage 2 成交日志幂等键。
   *
   * @param generationId 保存代次
   * @param fillId 成交标识
   * @param ledgerTransactionId 账本事务标识
   * @param participantImpactRecordId 归因标识
   * @return 规范日志键
   */
  public static String canonicalJournalIdempotencyKey(
      GenerationId generationId,
      String fillId,
      String ledgerTransactionId,
      String participantImpactRecordId) {
    Objects.requireNonNull(generationId, "generationId");
    return "fill-journal/"
        + generationId.value()
        + "/"
        + FillContractText.requireIdentifier(fillId, "fillId", 128)
        + "/"
        + FillContractText.requireIdentifier(ledgerTransactionId, "ledgerTransactionId", 128)
        + "/"
        + FillContractText.requireIdentifier(
            participantImpactRecordId, "participantImpactRecordId", 128);
  }

  /**
   * 返回成交标识。
   *
   * @return 成交标识
   */
  public String fillId() {
    return fillId;
  }

  /**
   * 返回所属账本账户标识。
   *
   * @return 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回保存代次。
   *
   * @return 保存代次
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回参与者输入哈希。
   *
   * @return 参与者输入哈希
   */
  public String participantLiquidityInputHash() {
    return participantLiquidityInputHash;
  }

  /**
   * 返回市场基础哈希。
   *
   * @return 市场基础哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回成交前的预算围栏。
   *
   * @return 成交前的预算围栏
   */
  public FillStagedCommitBudgetStateV1 beforeBudget() {
    return beforeBudget;
  }

  /**
   * 返回成交后的预期预算围栏。
   *
   * @return 成交后的预期预算围栏
   */
  public FillStagedCommitBudgetStateV1 afterBudget() {
    return afterBudget;
  }

  /**
   * 返回当前市场状态复合体。
   *
   * @return 当前市场状态复合体
   */
  public FillStagedCommitMarketStateV1 beforeMarketState() {
    return beforeMarketState;
  }

  /**
   * 返回成交后的预期影响状态。
   *
   * @return 成交后的预期影响状态
   */
  public ImpactState afterImpactState() {
    return afterImpactState;
  }

  /**
   * 返回带版本的影响转换策略。
   *
   * @return 影响转换策略
   */
  public FillImpactTransitionPolicyV1 impactTransitionPolicy() {
    return impactTransitionPolicy;
  }

  /**
   * 返回实际成交数量。
   *
   * @return 实际成交数量
   */
  public Quantity actualFillQuantity() {
    return actualFillQuantity;
  }

  /**
   * 返回实际成交价格。
   *
   * @return 实际成交价格
   */
  public Price actualFillPrice() {
    return actualFillPrice;
  }

  /**
   * 返回非负结算费用。
   *
   * @return 结算费用
   */
  public Money fee() {
    return fee;
  }

  /**
   * 返回执行意图。
   *
   * @return 执行意图
   */
  public ExecutionIntentV1 intent() {
    return intent;
  }

  /**
   * 从不可变执行意图返回路由工具标识。
   *
   * @return 可见 ASCII 工具标识
   */
  public String instrumentId() {
    return intent.instrumentId();
  }

  /**
   * 返回成交提案。
   *
   * @return 成交提案
   */
  public FillProposalV1 proposal() {
    return proposal;
  }

  /**
   * 返回可选的余量指令。
   *
   * @return 可选的余量指令
   */
  public Optional<RemainderInstructionV1> remainderInstruction() {
    return Optional.ofNullable(remainderInstruction);
  }

  /**
   * 返回账本事务候选。
   *
   * @return 独立的账本事务候选
   */
  public LedgerTransaction ledgerTransaction() {
    return copyLedgerTransaction(ledgerTransaction);
  }

  /**
   * 返回预期的账本分区版本。
   *
   * @return 预期的账本分区版本
   */
  public LedgerPartitionVersion expectedLedgerVersion() {
    return expectedLedgerVersion;
  }

  /**
   * 返回归因记录标识。
   *
   * @return 归因记录标识
   */
  public String participantImpactRecordId() {
    return participantImpactRecordId;
  }

  /**
   * 返回日志幂等键。
   *
   * @return 日志幂等键
   */
  public String journalIdempotencyKey() {
    return journalIdempotencyKey;
  }

  /** 返回一个账本事务的不可变值副本。 */
  static LedgerTransaction copyLedgerTransaction(LedgerTransaction source) {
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

  /** 校验无需公共状态即可检查的标识与增量。 */
  private void validateLocalIdentity() {
    FillStagedCommitClosureValidatorV1.validateContext(this);
    if (actualFillQuantity.units() <= 0L) {
      throw new IllegalArgumentException("actualFillQuantity must be positive");
    }
    if (proposal.temporaryImpactBps().minorUnits() < 0L
        || proposal.requestedPermanentImpactBps().minorUnits() < 0L
        || proposal.realizedPermanentImpactBps().minorUnits() < 0L) {
      throw new IllegalArgumentException("fill impact projections must be non-negative");
    }
    if (!impactTransitionPolicy
            .mathAlgorithmVersion()
            .equals(beforeMarketState.impactState().mathAlgorithmVersion())
        || !impactTransitionPolicy
            .mathAlgorithmVersion()
            .equals(afterImpactState.mathAlgorithmVersion())) {
      throw new IllegalArgumentException("impact policy mathematics version does not match");
    }
    if (beforeBudget.tick() != afterBudget.tick() || beforeBudget.dayId() != afterBudget.dayId()) {
      throw new IllegalArgumentException("fill must not change tick or day identity");
    }
    if (FixedPointMath.checkedSubtract(
                afterBudget.tickConsumed().units(), beforeBudget.tickConsumed().units())
            != actualFillQuantity.units()
        || FixedPointMath.checkedSubtract(
                afterBudget.dayConsumed().units(), beforeBudget.dayConsumed().units())
            != actualFillQuantity.units()
        || FixedPointMath.checkedSubtract(afterBudget.fillSequence(), beforeBudget.fillSequence())
            != 1L) {
      throw new IllegalArgumentException("budget or fill-sequence increments do not match fill");
    }

    if (!generationId.value().equals(beforeMarketState.snapshot().generationId())
        || !generationId.value().equals(beforeMarketState.dayState().generationId())
        || !generationId.equals(intent.generationId())
        || !generationId.equals(proposal.generationId())) {
      throw new IllegalArgumentException("generation identities disagree");
    }
    if (!intent.intentId().equals(proposal.intentId())
        || !intent.instrumentId().equals(beforeMarketState.snapshot().instrumentId())
        || !intent.instrumentId().equals(beforeMarketState.dayState().instrumentId())
        || !intent.instrumentId().equals(beforeMarketState.impactState().instrumentId())
        || !intent.instrumentId().equals(afterImpactState.instrumentId())
        || intent.sortKey().createdMoment() > beforeBudget.tick()
        || proposal.tick() != beforeBudget.tick()
        || beforeMarketState.snapshot().tick() != beforeBudget.tick()
        || beforeMarketState.snapshot().dayId() != beforeBudget.dayId()
        || beforeMarketState.dayState().dayId() != beforeBudget.dayId()
        || !participantLiquidityInputHash.equals(
            beforeMarketState.snapshot().participantLiquidityInputHash())
        || !participantLiquidityInputHash.equals(proposal.participantLiquidityInputHash())
        || !marketBaseSnapshotHash.equals(beforeMarketState.snapshot().marketBaseSnapshotHash())
        || !marketBaseSnapshotHash.equals(proposal.marketBaseSnapshotHash())) {
      throw new IllegalArgumentException("fill identity or hash references disagree");
    }
    if (!actualFillQuantity.equals(proposal.executableQuantity())
        || !actualFillPrice.equals(proposal.fillPrice())) {
      throw new IllegalArgumentException("actual fill does not match the proposal");
    }
    if (proposal.remainderInstructionId().isPresent()) {
      if (remainderInstruction == null
          || !proposal
              .remainderInstructionId()
              .get()
              .equals(remainderInstruction.remainderInstructionId())
          || !intent.intentId().equals(remainderInstruction.intentId())) {
        throw new IllegalArgumentException("proposal remainder reference is not closed");
      }
    } else if (remainderInstruction != null) {
      throw new IllegalArgumentException("full fill must not carry a remainder instruction");
    }
    FillLedgerEconomicsValidator.validate(
        accountId,
        fillId,
        beforeBudget.tick(),
        intent.side(),
        actualFillQuantity,
        actualFillPrice,
        fee,
        ledgerTransaction);
  }
}
