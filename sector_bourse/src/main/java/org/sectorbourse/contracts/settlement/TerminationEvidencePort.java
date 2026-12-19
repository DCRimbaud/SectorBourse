// 已提交 NPC 终止事件与价格记录的唯一窄读取来源端口，继承共享聚合变更屏障。
// 按稳定标识分别加载终止事件与价格记录，不可用时返回空可选值。

package org.sectorbourse.contracts.settlement;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 已提交 NPC 终止事件和价格记录的唯一窄来源。 */
public interface TerminationEvidencePort extends MutationBarrierAwareV1 {
  /**
   * 加载一条已提交的终止事件。
   *
   * @param eventId 稳定的事件标识
   * @return 已提交的事件，不可用时为空
   */
  Optional<CompanyTerminationEventV1> terminationEvent(String eventId);

  /**
   * 加载一条已提交的终止价格记录。
   *
   * @param recordId 稳定的记录标识
   * @return 已提交的记录，不可用时为空
   */
  Optional<TerminationPriceRecordV1> priceRecord(String recordId);
}
