// 单条成交日志条目的不可变幂等与载荷围栏，绑定成交、账本、快照与影响状态哈希。
// 所有标识经 requireIdentifier 校验（幂等键最长 256，其余最长 128），所有哈希经 requireSha256 校验，成交数量必须为正。
// expectedLedgerVersion 为发布前预期的账户账本版本，非负；remainderInstructionId 与 stage3EvidenceHash 可为 null。
// 旧构造器以账本版本 0 兼容 Stage 2 成交代码，新代码应使用携带精确预期版本的重载。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 单条成交日志条目的不可变幂等与载荷围栏。 */
public final class FillJournalEntryV1 {
  private final String journalIdempotencyKey;
  private final String fillId;
  private final GenerationId generationId;
  private final String participantLiquidityInputHash;
  private final String marketBaseSnapshotHash;
  private final String ledgerTransactionId;
  private final long expectedLedgerVersion;
  private final String participantImpactRecordId;
  private final String proposalId;
  private final String remainderInstructionId;
  private final Quantity fillQuantity;
  private final Price fillPrice;
  private final String snapshotBeforeHash;
  private final String snapshotAfterHash;
  private final String dayStateBeforeHash;
  private final String dayStateAfterHash;
  private final String impactStateBeforeHash;
  private final String impactStateAfterHash;
  private final String impactTransitionPolicyHash;
  private final String stage3EvidenceHash;

  /**
   * 使用 Stage 2 兼容的账本版本值创建一条日志条目。
   *
   * <p>新的 Stage 3 成交代码应使用携带精确预期账本版本的重载。 版本。
   *
   * @param journalIdempotencyKey 稳定的日志键
   * @param fillId 成交标识
   * @param generationId 保存代次
   * @param participantLiquidityInputHash 参与者输入哈希
   * @param marketBaseSnapshotHash 市场基础哈希
   * @param ledgerTransactionId 账本事务标识
   * @param participantImpactRecordId 归属记录标识
   * @param proposalId 提案标识
   * @param remainderInstructionId 可选的余量标识
   * @param fillQuantity 成交数量
   * @param fillPrice 成交价格
   * @param snapshotBeforeHash 前一个快照哈希
   * @param snapshotAfterHash 下一个快照哈希
   * @param dayStateBeforeHash 前一个日状态哈希
   * @param dayStateAfterHash 下一个日状态哈希
   * @param impactStateBeforeHash 前一个影响状态哈希
   * @param impactStateAfterHash 下一个影响状态哈希
   * @param impactTransitionPolicyHash 用于该转换的带版本影响策略哈希
   */
  public FillJournalEntryV1(
      String journalIdempotencyKey,
      String fillId,
      GenerationId generationId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      String ledgerTransactionId,
      String participantImpactRecordId,
      String proposalId,
      String remainderInstructionId,
      Quantity fillQuantity,
      Price fillPrice,
      String snapshotBeforeHash,
      String snapshotAfterHash,
      String dayStateBeforeHash,
      String dayStateAfterHash,
      String impactStateBeforeHash,
      String impactStateAfterHash,
      String impactTransitionPolicyHash) {
    this(
        journalIdempotencyKey,
        fillId,
        generationId,
        participantLiquidityInputHash,
        marketBaseSnapshotHash,
        ledgerTransactionId,
        0L,
        participantImpactRecordId,
        proposalId,
        remainderInstructionId,
        fillQuantity,
        fillPrice,
        snapshotBeforeHash,
        snapshotAfterHash,
        dayStateBeforeHash,
        dayStateAfterHash,
        impactStateBeforeHash,
        impactStateAfterHash,
        impactTransitionPolicyHash,
        null);
  }

  /**
   * 创建一条不可变日志条目，并带可选的 Stage 3 批次证据审计绑定。
   *
   * @param journalIdempotencyKey 稳定的日志键
   * @param fillId 成交标识
   * @param generationId 保存代次
   * @param participantLiquidityInputHash 参与者输入哈希
   * @param marketBaseSnapshotHash 市场基础哈希
   * @param ledgerTransactionId 账本事务标识
   * @param expectedLedgerVersion 发布前预期的账户账本版本
   * @param participantImpactRecordId 归属记录标识
   * @param proposalId 提案标识
   * @param remainderInstructionId 可选的余量标识
   * @param fillQuantity 成交数量
   * @param fillPrice 成交价格
   * @param snapshotBeforeHash 前一个快照哈希
   * @param snapshotAfterHash 下一个快照哈希
   * @param dayStateBeforeHash 前一个日状态哈希
   * @param dayStateAfterHash 下一个日状态哈希
   * @param impactStateBeforeHash 前一个影响状态哈希
   * @param impactStateAfterHash 下一个影响状态哈希
   * @param impactTransitionPolicyHash 用于该转换的带版本影响策略哈希
   * @param stage3EvidenceHash 可选的 Stage 3 批次证据哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、哈希、版本或数量无效
   */
  public FillJournalEntryV1(
      String journalIdempotencyKey,
      String fillId,
      GenerationId generationId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      String ledgerTransactionId,
      long expectedLedgerVersion,
      String participantImpactRecordId,
      String proposalId,
      String remainderInstructionId,
      Quantity fillQuantity,
      Price fillPrice,
      String snapshotBeforeHash,
      String snapshotAfterHash,
      String dayStateBeforeHash,
      String dayStateAfterHash,
      String impactStateBeforeHash,
      String impactStateAfterHash,
      String impactTransitionPolicyHash,
      String stage3EvidenceHash) {
    this.journalIdempotencyKey =
        FillContractText.requireIdentifier(journalIdempotencyKey, "journalIdempotencyKey", 256);
    this.fillId = FillContractText.requireIdentifier(fillId, "fillId", 128);
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.participantLiquidityInputHash =
        FillContractText.requireSha256(
            participantLiquidityInputHash, "participantLiquidityInputHash");
    this.marketBaseSnapshotHash =
        FillContractText.requireSha256(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.ledgerTransactionId =
        FillContractText.requireIdentifier(ledgerTransactionId, "ledgerTransactionId", 128);
    if (expectedLedgerVersion < 0L) {
      throw new IllegalArgumentException("expectedLedgerVersion must be non-negative");
    }
    this.expectedLedgerVersion = expectedLedgerVersion;
    this.participantImpactRecordId =
        FillContractText.requireIdentifier(
            participantImpactRecordId, "participantImpactRecordId", 128);
    this.proposalId = FillContractText.requireIdentifier(proposalId, "proposalId", 128);
    this.remainderInstructionId =
        remainderInstructionId == null
            ? null
            : FillContractText.requireIdentifier(
                remainderInstructionId, "remainderInstructionId", 128);
    this.fillQuantity = Objects.requireNonNull(fillQuantity, "fillQuantity");
    if (fillQuantity.units() <= 0L) {
      throw new IllegalArgumentException("fillQuantity must be positive");
    }
    this.fillPrice = Objects.requireNonNull(fillPrice, "fillPrice");
    this.snapshotBeforeHash =
        FillContractText.requireSha256(snapshotBeforeHash, "snapshotBeforeHash");
    this.snapshotAfterHash = FillContractText.requireSha256(snapshotAfterHash, "snapshotAfterHash");
    this.dayStateBeforeHash =
        FillContractText.requireSha256(dayStateBeforeHash, "dayStateBeforeHash");
    this.dayStateAfterHash = FillContractText.requireSha256(dayStateAfterHash, "dayStateAfterHash");
    this.impactStateBeforeHash =
        FillContractText.requireSha256(impactStateBeforeHash, "impactStateBeforeHash");
    this.impactStateAfterHash =
        FillContractText.requireSha256(impactStateAfterHash, "impactStateAfterHash");
    this.impactTransitionPolicyHash =
        FillContractText.requireSha256(impactTransitionPolicyHash, "impactTransitionPolicyHash");
    this.stage3EvidenceHash =
        stage3EvidenceHash == null
            ? null
            : FillContractText.requireSha256(stage3EvidenceHash, "stage3EvidenceHash");
  }

  /**
   * 创建一条不可变的日志条目围栏。
   *
   * @param journalIdempotencyKey 稳定的日志键
   * @param fillId 成交标识
   * @param generationId 保存代次
   * @param participantLiquidityInputHash 参与者输入哈希
   * @param marketBaseSnapshotHash 市场基础哈希
   * @param ledgerTransactionId 账本事务标识
   * @param expectedLedgerVersion 发布前预期的账户账本版本
   * @param participantImpactRecordId 归属记录标识
   * @param proposalId 提案标识
   * @param remainderInstructionId 可选的余量标识
   * @param fillQuantity 成交数量
   * @param fillPrice 成交价格
   * @param snapshotBeforeHash 前一个快照哈希
   * @param snapshotAfterHash 下一个快照哈希
   * @param dayStateBeforeHash 前一个日状态哈希
   * @param dayStateAfterHash 下一个日状态哈希
   * @param impactStateBeforeHash 前一个影响状态哈希
   * @param impactStateAfterHash 下一个影响状态哈希
   * @param impactTransitionPolicyHash 用于该转换的带版本影响策略哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识或哈希格式错误
   */
  public FillJournalEntryV1(
      String journalIdempotencyKey,
      String fillId,
      GenerationId generationId,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      String ledgerTransactionId,
      long expectedLedgerVersion,
      String participantImpactRecordId,
      String proposalId,
      String remainderInstructionId,
      Quantity fillQuantity,
      Price fillPrice,
      String snapshotBeforeHash,
      String snapshotAfterHash,
      String dayStateBeforeHash,
      String dayStateAfterHash,
      String impactStateBeforeHash,
      String impactStateAfterHash,
      String impactTransitionPolicyHash) {
    this(
        journalIdempotencyKey,
        fillId,
        generationId,
        participantLiquidityInputHash,
        marketBaseSnapshotHash,
        ledgerTransactionId,
        expectedLedgerVersion,
        participantImpactRecordId,
        proposalId,
        remainderInstructionId,
        fillQuantity,
        fillPrice,
        snapshotBeforeHash,
        snapshotAfterHash,
        dayStateBeforeHash,
        dayStateAfterHash,
        impactStateBeforeHash,
        impactStateAfterHash,
        impactTransitionPolicyHash,
        null);
  }

  /**
   * 返回稳定的日志键。
   *
   * @return 稳定的日志键
   */
  public String journalIdempotencyKey() {
    return journalIdempotencyKey;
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
   * 返回账本事务标识。
   *
   * @return 账本事务标识
   */
  public String ledgerTransactionId() {
    return ledgerTransactionId;
  }

  /**
   * 返回发布前预期的账户账本版本。
   *
   * @return 非负的账本版本
   */
  public long expectedLedgerVersion() {
    return expectedLedgerVersion;
  }

  /**
   * 返回归属记录标识。
   *
   * @return 归属记录标识
   */
  public String participantImpactRecordId() {
    return participantImpactRecordId;
  }

  /**
   * 返回提案标识。
   *
   * @return 提案标识
   */
  public String proposalId() {
    return proposalId;
  }

  /**
   * 返回可选的余量标识。
   *
   * @return 可选的余量标识
   */
  public Optional<String> remainderInstructionId() {
    return Optional.ofNullable(remainderInstructionId);
  }

  /**
   * 返回成交数量。
   *
   * @return 成交数量
   */
  public Quantity fillQuantity() {
    return fillQuantity;
  }

  /**
   * 返回成交价格。
   *
   * @return 成交价格
   */
  public Price fillPrice() {
    return fillPrice;
  }

  /**
   * 返回前一个快照哈希。
   *
   * @return 前一个快照哈希
   */
  public String snapshotBeforeHash() {
    return snapshotBeforeHash;
  }

  /**
   * 返回下一个快照哈希。
   *
   * @return 下一个快照哈希
   */
  public String snapshotAfterHash() {
    return snapshotAfterHash;
  }

  /**
   * 返回前一个日状态哈希。
   *
   * @return 前一个日状态哈希
   */
  public String dayStateBeforeHash() {
    return dayStateBeforeHash;
  }

  /**
   * 返回下一个日状态哈希。
   *
   * @return 下一个日状态哈希
   */
  public String dayStateAfterHash() {
    return dayStateAfterHash;
  }

  /**
   * 返回前一个影响状态哈希。
   *
   * @return 前一个影响状态哈希
   */
  public String impactStateBeforeHash() {
    return impactStateBeforeHash;
  }

  /**
   * 返回下一个影响状态哈希。
   *
   * @return 下一个影响状态哈希
   */
  public String impactStateAfterHash() {
    return impactStateAfterHash;
  }

  /**
   * 返回用于此成交的影响转换策略哈希。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String impactTransitionPolicyHash() {
    return impactTransitionPolicyHash;
  }

  /**
   * 返回可选的 Stage 3 批次证据哈希。
   *
   * @return 可选的小写 SHA-256 证据哈希
   */
  public java.util.Optional<String> stage3EvidenceHash() {
    return java.util.Optional.ofNullable(stage3EvidenceHash);
  }

  /**
   * 比较每个不可变日志字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillJournalEntryV1)) {
      return false;
    }
    FillJournalEntryV1 that = (FillJournalEntryV1) other;
    return journalIdempotencyKey.equals(that.journalIdempotencyKey)
        && fillId.equals(that.fillId)
        && generationId.equals(that.generationId)
        && participantLiquidityInputHash.equals(that.participantLiquidityInputHash)
        && marketBaseSnapshotHash.equals(that.marketBaseSnapshotHash)
        && ledgerTransactionId.equals(that.ledgerTransactionId)
        && expectedLedgerVersion == that.expectedLedgerVersion
        && participantImpactRecordId.equals(that.participantImpactRecordId)
        && proposalId.equals(that.proposalId)
        && Objects.equals(remainderInstructionId, that.remainderInstructionId)
        && fillQuantity.equals(that.fillQuantity)
        && fillPrice.equals(that.fillPrice)
        && snapshotBeforeHash.equals(that.snapshotBeforeHash)
        && snapshotAfterHash.equals(that.snapshotAfterHash)
        && dayStateBeforeHash.equals(that.dayStateBeforeHash)
        && dayStateAfterHash.equals(that.dayStateAfterHash)
        && impactStateBeforeHash.equals(that.impactStateBeforeHash)
        && impactStateAfterHash.equals(that.impactStateAfterHash)
        && impactTransitionPolicyHash.equals(that.impactTransitionPolicyHash)
        && Objects.equals(stage3EvidenceHash, that.stage3EvidenceHash);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        journalIdempotencyKey,
        fillId,
        generationId,
        participantLiquidityInputHash,
        marketBaseSnapshotHash,
        ledgerTransactionId,
        expectedLedgerVersion,
        participantImpactRecordId,
        proposalId,
        remainderInstructionId,
        fillQuantity,
        fillPrice,
        snapshotBeforeHash,
        snapshotAfterHash,
        dayStateBeforeHash,
        dayStateAfterHash,
        impactStateBeforeHash,
        impactStateAfterHash,
        impactTransitionPolicyHash,
        stage3EvidenceHash);
  }
}
