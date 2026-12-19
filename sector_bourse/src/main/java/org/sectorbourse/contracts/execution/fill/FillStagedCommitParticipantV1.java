// 单次合并成交发布中附加所有者参与者的窄化接口。
// publish() 仅在账本原子回调内调用，只能执行不失败的引用切换与配置的故障钩子；实现须预先构造全部所有者引用。
// rollback() 必须尝试恢复部分发布更改的每一个所有者，失败证据经 recoveryEvidence() 暴露。
// matchesCommittedEvidence 用于重放时校验每个附加所有者记录与已提交成交上下文一致。

package org.sectorbourse.contracts.execution.fill;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 用于单次合并成交发布的附加所有者参与者的窄化接口。
 *
 * <p>实现类在发布前预先构造每一个所有者引用。{@link #publish()} 仅在 账本原子回调内部被调用，且只能执行不会失败的引用切换以及配置的故障钩子。 {@link
 * #rollback()} 必须尝试恢复由部分完成的发布所更改的每一个所有者。
 */
public interface FillStagedCommitParticipantV1 extends MutationBarrierAwareV1 {
  /** 发布所有预先构造的附加所有者引用。 */
  void publish();

  /** 尝试恢复由此参与者更改的每一个附加所有者引用。 */
  void rollback();

  /**
   * 验证所提供成交上下文的完整已提交重放证据。
   *
   * @param context 正在重放的确切成交上下文
   * @return 仅当每个附加所有者记录都匹配时才为 {@code true}
   */
  boolean matchesCommittedEvidence(FillStagedCommitContextV1 context);

  /**
   * 返回由失败的回滚收集到的恢复证据。
   *
   * @return 可选的非空白恢复证据
   */
  Optional<String> recoveryEvidence();
}
