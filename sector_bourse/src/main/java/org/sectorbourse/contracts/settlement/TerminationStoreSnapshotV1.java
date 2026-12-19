// NPC 终止执行存储的不可变完整快照，聚合价格记录、执行计划、结算条目、队列、批次、现金流与流动性报价七类列表。
// 构造时对各列表做判空、按稳定键排序并委托 TerminationStoreSnapshotValidatorV1 做严格图校验，随后计算小写 SHA-256 规范哈希 stateHash。
// 不变量：所有访问器返回不可变副本；equals/hashCode 仅基于 stateHash；队列排序按计划标识长度、计划标识、账户标识，批次与现金流再按批次序号。
// 内嵌 SettlementEntryV1 保留一个已提交结算命令与结果的幂等对；构造参数标识重复或状态图未闭合时抛出 IllegalArgumentException。

package org.sectorbourse.contracts.settlement;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 由 NPC 终止执行存储拥有的不可变完整快照。 */
public final class TerminationStoreSnapshotV1 {
  private final List<TerminationPriceRecordV1> priceRecords;
  private final List<TerminationExecutionPlanV1> plans;
  private final List<SettlementEntryV1> settlementEntries;
  private final List<TerminationExecutionQueueV1> queues;
  private final List<TerminationExecutionBatchV1> batches;
  private final List<SettlementCashflowV1> cashflows;
  private final List<TerminationLiquidityQuoteV1> quotes;
  private final String stateHash;

  private static final Comparator<TerminationPriceRecordV1> PRICE_RECORD_ORDER =
      new Comparator<TerminationPriceRecordV1>() {
        @Override
        public int compare(TerminationPriceRecordV1 left, TerminationPriceRecordV1 right) {
          return left.recordId().compareTo(right.recordId());
        }
      };

  private static final Comparator<TerminationExecutionPlanV1> PLAN_ORDER =
      new Comparator<TerminationExecutionPlanV1>() {
        @Override
        public int compare(TerminationExecutionPlanV1 left, TerminationExecutionPlanV1 right) {
          return left.planId().compareTo(right.planId());
        }
      };

  private static final Comparator<SettlementEntryV1> SETTLEMENT_ENTRY_ORDER =
      new Comparator<SettlementEntryV1>() {
        @Override
        public int compare(SettlementEntryV1 left, SettlementEntryV1 right) {
          return left.command().idempotencyKey().compareTo(right.command().idempotencyKey());
        }
      };

  private static final Comparator<TerminationExecutionQueueV1> QUEUE_ORDER =
      new Comparator<TerminationExecutionQueueV1>() {
        @Override
        public int compare(TerminationExecutionQueueV1 left, TerminationExecutionQueueV1 right) {
          return compareQueueOrder(
              left.plan().planId(), left.accountId(), right.plan().planId(), right.accountId());
        }
      };

  private static final Comparator<TerminationExecutionBatchV1> BATCH_ORDER =
      new Comparator<TerminationExecutionBatchV1>() {
        @Override
        public int compare(TerminationExecutionBatchV1 left, TerminationExecutionBatchV1 right) {
          int queue =
              compareQueueOrder(
                  left.plan().planId(), left.accountId(), right.plan().planId(), right.accountId());
          if (queue != 0) {
            return queue;
          }
          int sequence = Integer.compare(left.batchSequence(), right.batchSequence());
          return sequence != 0 ? sequence : left.batchId().compareTo(right.batchId());
        }
      };

  private static final Comparator<SettlementCashflowV1> CASHFLOW_ORDER =
      new Comparator<SettlementCashflowV1>() {
        @Override
        public int compare(SettlementCashflowV1 left, SettlementCashflowV1 right) {
          int queue =
              compareQueueOrder(left.planId(), left.accountId(), right.planId(), right.accountId());
          if (queue != 0) {
            return queue;
          }
          int sequence = Integer.compare(left.batchSequence(), right.batchSequence());
          return sequence != 0 ? sequence : left.cashflowId().compareTo(right.cashflowId());
        }
      };

  private static final Comparator<TerminationLiquidityQuoteV1> QUOTE_ORDER =
      new Comparator<TerminationLiquidityQuoteV1>() {
        @Override
        public int compare(TerminationLiquidityQuoteV1 left, TerminationLiquidityQuoteV1 right) {
          return left.quoteId().compareTo(right.quoteId());
        }
      };

  /**
   * 创建一个完整的终止存储快照。
   *
   * @param priceRecords 只追加的价格记录
   * @param plans 已签发的执行计划
   * @param settlementEntries 已提交的结算命令/结果对
   * @param queues 账户执行队列
   * @param batches 已提交的执行批次
   * @param cashflows 已提交的结算现金流
   * @throws NullPointerException 如果必需的列表或元素为 {@code null}
   * @throws IllegalArgumentException 如果标识重复或状态图未闭合
   */
  public TerminationStoreSnapshotV1(
      List<TerminationPriceRecordV1> priceRecords,
      List<TerminationExecutionPlanV1> plans,
      List<SettlementEntryV1> settlementEntries,
      List<TerminationExecutionQueueV1> queues,
      List<TerminationExecutionBatchV1> batches,
      List<SettlementCashflowV1> cashflows) {
    this(
        priceRecords,
        plans,
        settlementEntries,
        queues,
        batches,
        cashflows,
        Collections.<TerminationLiquidityQuoteV1>emptyList());
  }

  /**
   * 创建一个包含报价的完整终止存储快照。
   *
   * @param priceRecords 只追加的价格记录
   * @param plans 已签发的执行计划
   * @param settlementEntries 已提交的结算命令/结果对
   * @param queues 账户执行队列
   * @param batches 已提交的执行批次
   * @param cashflows 已提交的结算现金流
   * @param quotes 已提交的终止流动性报价
   * @throws NullPointerException 如果必需的列表或元素为 {@code null}
   * @throws IllegalArgumentException 如果标识重复或状态图未闭合
   */
  public TerminationStoreSnapshotV1(
      List<TerminationPriceRecordV1> priceRecords,
      List<TerminationExecutionPlanV1> plans,
      List<SettlementEntryV1> settlementEntries,
      List<TerminationExecutionQueueV1> queues,
      List<TerminationExecutionBatchV1> batches,
      List<SettlementCashflowV1> cashflows,
      List<TerminationLiquidityQuoteV1> quotes) {
    this.priceRecords = sortedCopy(priceRecords, "priceRecords", PRICE_RECORD_ORDER);
    this.plans = sortedCopy(plans, "plans", PLAN_ORDER);
    this.settlementEntries =
        sortedCopy(settlementEntries, "settlementEntries", SETTLEMENT_ENTRY_ORDER);
    this.queues = sortedCopy(queues, "queues", QUEUE_ORDER);
    this.batches = sortedCopy(batches, "batches", BATCH_ORDER);
    this.cashflows = sortedCopy(cashflows, "cashflows", CASHFLOW_ORDER);
    this.quotes = sortedCopy(quotes, "quotes", QUOTE_ORDER);
    TerminationStoreSnapshotValidatorV1.validate(
        this.priceRecords,
        this.plans,
        this.settlementEntries,
        this.queues,
        this.batches,
        this.cashflows,
        this.quotes);
    this.stateHash = computeHash(this);
  }

  /**
   * 返回空的存储快照。
   *
   * @return 空的终止存储快照
   */
  public static TerminationStoreSnapshotV1 empty() {
    return new TerminationStoreSnapshotV1(
        Collections.<TerminationPriceRecordV1>emptyList(),
        Collections.<TerminationExecutionPlanV1>emptyList(),
        Collections.<SettlementEntryV1>emptyList(),
        Collections.<TerminationExecutionQueueV1>emptyList(),
        Collections.<TerminationExecutionBatchV1>emptyList(),
        Collections.<SettlementCashflowV1>emptyList(),
        Collections.<TerminationLiquidityQuoteV1>emptyList());
  }

  /**
   * 返回只追加的价格记录。
   *
   * @return 不可变的价格记录
   */
  public List<TerminationPriceRecordV1> priceRecords() {
    return copy(priceRecords, "priceRecords");
  }

  /**
   * 返回已签发的执行计划。
   *
   * @return 不可变的计划
   */
  public List<TerminationExecutionPlanV1> plans() {
    return copy(plans, "plans");
  }

  /**
   * 返回已提交的结算条目。
   *
   * @return 不可变的命令/结果对
   */
  public List<SettlementEntryV1> settlementEntries() {
    return copy(settlementEntries, "settlementEntries");
  }

  /**
   * 返回已提交的执行队列。
   *
   * @return 不可变的队列
   */
  public List<TerminationExecutionQueueV1> queues() {
    return copy(queues, "queues");
  }

  /**
   * 返回已提交的执行批次。
   *
   * @return 不可变的批次
   */
  public List<TerminationExecutionBatchV1> batches() {
    return copy(batches, "batches");
  }

  /**
   * 返回已提交的结算现金流。
   *
   * @return 不可变的现金流
   */
  public List<SettlementCashflowV1> cashflows() {
    return copy(cashflows, "cashflows");
  }

  /**
   * 返回已提交的终止流动性报价。
   *
   * @return 不可变的报价
   */
  public List<TerminationLiquidityQuoteV1> quotes() {
    return copy(quotes, "quotes");
  }

  /**
   * 返回规范快照哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationStoreSnapshotV1
            && stateHash.equals(((TerminationStoreSnapshotV1) other).stateHash));
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }

  private static <T> List<T> copy(List<T> source, String label) {
    Objects.requireNonNull(source, label);
    List<T> copied = new ArrayList<T>(source.size());
    for (T value : source) {
      copied.add(Objects.requireNonNull(value, label + " entry"));
    }
    return Collections.unmodifiableList(copied);
  }

  private static <T> List<T> sortedCopy(
      List<T> source, String label, Comparator<? super T> comparator) {
    Objects.requireNonNull(source, label);
    List<T> copied = new ArrayList<T>(source.size());
    for (T value : source) {
      copied.add(Objects.requireNonNull(value, label + " entry"));
    }
    Collections.sort(copied, comparator);
    return Collections.unmodifiableList(copied);
  }

  static int compareQueueOrder(
      String leftPlanId, String leftAccountId, String rightPlanId, String rightAccountId) {
    int length = Integer.compare(leftPlanId.length(), rightPlanId.length());
    if (length != 0) {
      return length;
    }
    int plan = leftPlanId.compareTo(rightPlanId);
    return plan != 0 ? plan : leftAccountId.compareTo(rightAccountId);
  }

  private static String computeHash(TerminationStoreSnapshotV1 snapshot) {
    List<String> values = new ArrayList<String>();
    for (TerminationPriceRecordV1 value : snapshot.priceRecords) {
      values.add("record:" + value.recordHash());
    }
    for (TerminationExecutionPlanV1 value : snapshot.plans) {
      values.add("plan:" + value.planHash());
    }
    for (TerminationExecutionQueueV1 value : snapshot.queues) {
      values.add("queue:" + value.queueHash());
    }
    for (TerminationExecutionBatchV1 value : snapshot.batches) {
      values.add("batch:" + value.batchHash());
    }
    for (SettlementCashflowV1 value : snapshot.cashflows) {
      values.add("cashflow:" + value.cashflowPayloadHash());
    }
    for (SettlementEntryV1 value : snapshot.settlementEntries) {
      values.add("command:" + value.command().commandHash());
      values.add("settlement:" + SettlementHashV1.recomputeSettlementResultHash(value.result()));
    }
    for (TerminationLiquidityQuoteV1 value : snapshot.quotes) {
      values.add("quote:" + value.quoteHash());
    }
    return SettlementCanonicalHash.terminationStoreSnapshot(values);
  }

  /** 保留精确结算幂等键的一个命令/结果对。 */
  public static final class SettlementEntryV1 {
    private final TerminationSettlementCommandV1 command;
    private final TerminationSettlementResultV1 result;

    /**
     * 创建一个结算对。
     *
     * @param command 已提交的结算命令
     * @param result 已提交的结算结果
     */
    public SettlementEntryV1(
        TerminationSettlementCommandV1 command, TerminationSettlementResultV1 result) {
      this.command = Objects.requireNonNull(command, "command");
      this.result = Objects.requireNonNull(result, "result");
    }

    /**
     * 返回已提交的命令。
     *
     * @return 结算命令
     */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "TerminationSettlementCommandV1 is an immutable value object.")
    public TerminationSettlementCommandV1 command() {
      return command;
    }

    /**
     * 返回已提交的结果。
     *
     * @return 结算结果
     */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "TerminationSettlementResultV1 is an immutable value object.")
    public TerminationSettlementResultV1 result() {
      return result;
    }
  }
}
