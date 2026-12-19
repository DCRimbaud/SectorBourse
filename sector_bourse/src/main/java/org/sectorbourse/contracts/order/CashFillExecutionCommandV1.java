// 针对单个持久化订单的不可变现金成交命令，携带预构的账本/订单/预占/批次原子发布所需全部身份字段。
// 关键输入：账户/订单 id、乐观订单版本、保存代次、预期账本版本、已规划提案 FillProposalV1、事务 tick 与幂等键、预占策略 id 与 SHA-256 哈希、执行快照哈希。
// 可选携带剩余量指令 RemainderInstructionV1 与统一命令序列号（零表示按屏障排序分配）。
// 不变量：订单版本严格为正，账本版本与 tick 非负，各 id 为限长可见 ASCII，哈希为小写 SHA-256；构造时全部校验。
// 风险：字段与持久化围栏不一致会导致提交被拒或需恢复，调用方必须保证哈希与提案同源。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.RemainderInstructionV1;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 针对单个持久化订单的不可变窄化现金成交命令。
 *
 * <p>该命令包含一个已规划的提案，以及预构一个原子的账本/订单/预占/批次发布所需的全部账本身份字段。零成交无效。 预构一个原子的账本/订单/预占/批次发布。零成交无效。
 */
public final class CashFillExecutionCommandV1 {
  /** 账户身份。 */
  private final String accountId;

  /** 订单身份。 */
  private final String orderId;

  /** 预期的乐观订单版本。 */
  private final long expectedOrderVersion;

  /** 保存代次。 */
  private final GenerationId generationId;

  /** 成交前预期的账户账本版本。 */
  private final long expectedLedgerVersion;

  /** 已规划的可执行子成交。 */
  private final FillProposalV1 proposal;

  /** 成交事务 tick。 */
  private final long transactionTick;

  /** 稳定的账本事务身份。 */
  private final String transactionId;

  /** 稳定的账本幂等键。 */
  private final String transactionIdempotencyKey;

  /** 稳定的成交身份。 */
  private final String fillId;

  /** 提交时使用的预占策略身份。 */
  private final String riskPolicyId;

  /** 提交时使用的预占策略哈希。 */
  private final String riskPolicyHash;

  /** 成交事件的执行快照哈希。 */
  private final String executionSnapshotHash;

  /** 未成交的 DAY 剩余量是到期失效还是走普通部分撤销。 */
  private final boolean expireRemainder;

  /** 可选的执行剩余量指令。 */
  private final RemainderInstructionV1 remainderInstruction;

  /** 预期的统一命令序列，零表示按屏障排序分配。 */
  private final long globalSequenceNo;

  /**
   * 创建一个已校验的现金成交命令。
   *
   * @param accountId 稳定的账户身份
   * @param orderId 稳定的订单身份
   * @param expectedOrderVersion 严格为正的订单版本
   * @param generationId 十位数字的代次
   * @param expectedLedgerVersion 非负的账户账本版本
   * @param proposal 严格为正的已规划提案
   * @param transactionTick 非负的成交 tick
   * @param transactionId 稳定的账本事务身份
   * @param transactionIdempotencyKey 稳定的账本幂等键
   * @param fillId 稳定的成交身份
   * @param riskPolicyId 稳定的预占策略身份
   * @param riskPolicyHash 小写 SHA-256 策略哈希
   * @param executionSnapshotHash 小写 SHA-256 执行快照哈希
   * @param expireRemainder 未成交的当日有效剩余量是否到期失效
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、费用、tick 或身份无效
   */
  public CashFillExecutionCommandV1(
      String accountId,
      String orderId,
      long expectedOrderVersion,
      GenerationId generationId,
      long expectedLedgerVersion,
      FillProposalV1 proposal,
      long transactionTick,
      String transactionId,
      String transactionIdempotencyKey,
      String fillId,
      String riskPolicyId,
      String riskPolicyHash,
      String executionSnapshotHash,
      boolean expireRemainder) {
    this(
        accountId,
        orderId,
        expectedOrderVersion,
        generationId,
        expectedLedgerVersion,
        proposal,
        transactionTick,
        transactionId,
        transactionIdempotencyKey,
        fillId,
        riskPolicyId,
        riskPolicyHash,
        executionSnapshotHash,
        expireRemainder,
        null,
        0L);
  }

  /**
   * 创建一个带显式统一命令序列的现金成交命令。
   *
   * @param accountId 稳定的账户身份
   * @param orderId 稳定的订单身份
   * @param expectedOrderVersion 严格为正的订单版本
   * @param generationId 十位数字的代次
   * @param expectedLedgerVersion 非负的账户账本版本
   * @param proposal 严格为正的已规划提案
   * @param transactionTick 非负的成交 tick
   * @param transactionId 稳定的账本事务身份
   * @param transactionIdempotencyKey 稳定的账本幂等键
   * @param fillId 稳定的成交身份
   * @param riskPolicyId 稳定的预占策略身份
   * @param riskPolicyHash 小写 SHA-256 策略哈希
   * @param executionSnapshotHash 小写 SHA-256 执行快照哈希
   * @param expireRemainder 未成交的当日有效剩余量是否到期失效
   * @param globalSequenceNo 预期的统一序列，零表示按序分配
   * @throws IllegalArgumentException 如果版本、tick、哈希或身份无效
   */
  public CashFillExecutionCommandV1(
      String accountId,
      String orderId,
      long expectedOrderVersion,
      GenerationId generationId,
      long expectedLedgerVersion,
      FillProposalV1 proposal,
      long transactionTick,
      String transactionId,
      String transactionIdempotencyKey,
      String fillId,
      String riskPolicyId,
      String riskPolicyHash,
      String executionSnapshotHash,
      boolean expireRemainder,
      long globalSequenceNo) {
    this(
        accountId,
        orderId,
        expectedOrderVersion,
        generationId,
        expectedLedgerVersion,
        proposal,
        transactionTick,
        transactionId,
        transactionIdempotencyKey,
        fillId,
        riskPolicyId,
        riskPolicyHash,
        executionSnapshotHash,
        expireRemainder,
        null,
        globalSequenceNo);
  }

  /**
   * 创建一个带执行剩余量和统一序列围栏的现金成交命令。
   *
   * @param accountId 稳定的账户身份
   * @param orderId 稳定的订单身份
   * @param expectedOrderVersion 严格为正的订单版本
   * @param generationId 十位数字的代次
   * @param expectedLedgerVersion 非负的账户账本版本
   * @param proposal 严格为正的已规划提案
   * @param transactionTick 非负的成交 tick
   * @param transactionId 稳定的账本事务身份
   * @param transactionIdempotencyKey 稳定的账本幂等键
   * @param fillId 稳定的成交身份
   * @param riskPolicyId 稳定的预占策略身份
   * @param riskPolicyHash 小写 SHA-256 策略哈希
   * @param executionSnapshotHash 小写 SHA-256 执行快照哈希
   * @param expireRemainder 未成交的当日有效剩余量是否到期失效
   * @param remainderInstruction 可选的已规划剩余量指令
   * @param globalSequenceNo 预期的统一序列，零表示按序分配
   * @throws IllegalArgumentException 如果数值围栏、身份或哈希无效
   */
  public CashFillExecutionCommandV1(
      String accountId,
      String orderId,
      long expectedOrderVersion,
      GenerationId generationId,
      long expectedLedgerVersion,
      FillProposalV1 proposal,
      long transactionTick,
      String transactionId,
      String transactionIdempotencyKey,
      String fillId,
      String riskPolicyId,
      String riskPolicyHash,
      String executionSnapshotHash,
      boolean expireRemainder,
      RemainderInstructionV1 remainderInstruction,
      long globalSequenceNo) {
    this.accountId = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    this.orderId = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    if (expectedOrderVersion <= 0L) {
      throw new IllegalArgumentException("expectedOrderVersion must be strictly positive");
    }
    this.expectedOrderVersion = expectedOrderVersion;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    if (expectedLedgerVersion < 0L) {
      throw new IllegalArgumentException("expectedLedgerVersion must be non-negative");
    }
    this.expectedLedgerVersion = expectedLedgerVersion;
    this.proposal = Objects.requireNonNull(proposal, "proposal");
    if (transactionTick < 0L) {
      throw new IllegalArgumentException("transactionTick must be non-negative");
    }
    this.transactionTick = transactionTick;
    this.transactionId = OrderContractText.requireIdentifier(transactionId, "transactionId", 128);
    this.transactionIdempotencyKey =
        OrderContractText.requireIdentifier(
            transactionIdempotencyKey, "transactionIdempotencyKey", 256);
    this.fillId = OrderContractText.requireIdentifier(fillId, "fillId", 128);
    this.riskPolicyId = OrderContractText.requireIdentifier(riskPolicyId, "riskPolicyId", 128);
    this.riskPolicyHash = OrderContractText.requireSha256(riskPolicyHash, "riskPolicyHash");
    this.executionSnapshotHash =
        OrderContractText.requireSha256(executionSnapshotHash, "executionSnapshotHash");
    this.expireRemainder = expireRemainder;
    this.remainderInstruction = remainderInstruction;
    if (globalSequenceNo < 0L) {
      throw new IllegalArgumentException("globalSequenceNo must be non-negative");
    }
    this.globalSequenceNo = globalSequenceNo;
  }

  /**
   * 返回账户身份。
   *
   * @return 可见 ASCII 账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回订单身份。
   *
   * @return 可见 ASCII 订单 id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回预期的订单版本。
   *
   * @return 严格为正的版本
   */
  public long expectedOrderVersion() {
    return expectedOrderVersion;
  }

  /**
   * 返回保存代次。
   *
   * @return 十位数字的代次
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回预期的账本版本。
   *
   * @return 非负的版本
   */
  public long expectedLedgerVersion() {
    return expectedLedgerVersion;
  }

  /**
   * 返回已规划的成交提案。
   *
   * @return 不可变提案
   */
  public FillProposalV1 proposal() {
    return proposal;
  }

  /**
   * 返回成交事务 tick。
   *
   * @return 非负的 tick
   */
  public long transactionTick() {
    return transactionTick;
  }

  /**
   * 返回账本事务身份。
   *
   * @return 可见 ASCII id
   */
  public String transactionId() {
    return transactionId;
  }

  /**
   * 返回账本幂等键。
   *
   * @return 可见 ASCII 键
   */
  public String transactionIdempotencyKey() {
    return transactionIdempotencyKey;
  }

  /**
   * 返回成交身份。
   *
   * @return 可见 ASCII id
   */
  public String fillId() {
    return fillId;
  }

  /**
   * 返回预占策略身份。
   *
   * @return 可见 ASCII 策略 id
   */
  public String riskPolicyId() {
    return riskPolicyId;
  }

  /**
   * 返回预占策略哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String riskPolicyHash() {
    return riskPolicyHash;
  }

  /**
   * 返回执行快照哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String executionSnapshotHash() {
    return executionSnapshotHash;
  }

  /**
   * 返回未成交剩余量是否在日终到期失效。
   *
   * @return DAY 最终 tick 剩余量时为 {@code true}
   */
  public boolean expireRemainder() {
    return expireRemainder;
  }

  /**
   * 返回可选的已规划剩余量指令。
   *
   * @return 可选的剩余量指令
   */
  public java.util.Optional<RemainderInstructionV1> remainderInstruction() {
    return java.util.Optional.ofNullable(remainderInstruction);
  }

  /**
   * 返回预期的统一命令序列。
   *
   * @return 非负的序列，零表示请求按序分配
   */
  public long globalSequenceNo() {
    return globalSequenceNo;
  }

  /** 比较所有不可变的成交字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CashFillExecutionCommandV1)) {
      return false;
    }
    CashFillExecutionCommandV1 that = (CashFillExecutionCommandV1) other;
    return expectedOrderVersion == that.expectedOrderVersion
        && expectedLedgerVersion == that.expectedLedgerVersion
        && transactionTick == that.transactionTick
        && expireRemainder == that.expireRemainder
        && globalSequenceNo == that.globalSequenceNo
        && accountId.equals(that.accountId)
        && orderId.equals(that.orderId)
        && generationId.equals(that.generationId)
        && proposal.equals(that.proposal)
        && transactionId.equals(that.transactionId)
        && transactionIdempotencyKey.equals(that.transactionIdempotencyKey)
        && fillId.equals(that.fillId)
        && riskPolicyId.equals(that.riskPolicyId)
        && riskPolicyHash.equals(that.riskPolicyHash)
        && executionSnapshotHash.equals(that.executionSnapshotHash)
        && Objects.equals(remainderInstruction, that.remainderInstruction);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        orderId,
        expectedOrderVersion,
        generationId,
        expectedLedgerVersion,
        proposal,
        transactionTick,
        transactionId,
        transactionIdempotencyKey,
        fillId,
        riskPolicyId,
        riskPolicyHash,
        executionSnapshotHash,
        expireRemainder,
        remainderInstruction,
        globalSequenceNo);
  }
}
