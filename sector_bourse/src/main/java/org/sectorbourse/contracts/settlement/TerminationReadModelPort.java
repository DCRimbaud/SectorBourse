// 只读端口，提供已提交的终止价格记录、执行计划、账户队列、批次与现金流的查询视图。
// 继承 MutationBarrierAwareV1，查询结果仅反映已提交的不可变数据。
// 支持按记录 ID、系列 ID、计划+账户组合及客户端幂等键定位结算结果。
// 返回的列表按版本或批次序列排序且不可变。

package org.sectorbourse.contracts.settlement;

import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 只读的已提交终止价格、计划、队列、批次和现金流视图。 */
public interface TerminationReadModelPort extends MutationBarrierAwareV1 {
  /**
   * 查找一条已提交的价格记录。
   *
   * @param recordId 稳定的记录标识
   * @return 可选的已提交记录
   */
  Optional<TerminationPriceRecordV1> priceRecord(String recordId);

  /**
   * 返回一个价格记录系列中的所有已提交版本。
   *
   * @param recordSeriesId 稳定的系列标识
   * @return 按版本排序的不可变记录
   */
  List<TerminationPriceRecordV1> priceRecordVersions(String recordSeriesId);

  /**
   * 查找一个已发布的计划。
   *
   * @param planId 稳定的计划标识
   * @return 可选的已发布计划
   */
  Optional<TerminationExecutionPlanV1> executionPlan(String planId);

  /**
   * 查找一个账户队列。
   *
   * @param planId 稳定的计划标识
   * @param accountId 稳定的账户标识
   * @return 可选的已提交队列
   */
  Optional<TerminationExecutionQueueV1> executionQueue(String planId, String accountId);

  /**
   * 返回一个账户队列的已提交批次。
   *
   * @param planId 稳定的计划标识
   * @param accountId 稳定的账户标识
   * @return 按序列排序的不可变批次
   */
  List<TerminationExecutionBatchV1> executionBatches(String planId, String accountId);

  /**
   * 返回一个账户队列的已提交现金流。
   *
   * @param planId 稳定的计划标识
   * @param accountId 稳定的账户标识
   * @return 按批次序列排序的不可变现金流
   */
  List<SettlementCashflowV1> cashflows(String planId, String accountId);

  /**
   * 按客户端幂等键查找一条已提交的结算结果。
   *
   * @param idempotencyKey 稳定的客户端幂等键
   * @return 可选的已提交结果
   */
  Optional<TerminationSettlementResultV1> settlementByIdempotencyKey(String idempotencyKey);
}
