// 在下次加载裁决期间丢弃未确认运行时候选的窄回调接口，携带共享变更屏障。
// 实现必须幂等，禁止读取游戏 API、文件 I/O、重试保存、释放其他屏障或修改已提交状态；由协调器持屏障时调用。

package org.sectorbourse.contracts.save;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 在下一加载裁决期间丢弃未确认运行时候选的窄回调。
 *
 * <p>实现必须是幂等的，且不得读取游戏 API、执行文件 I/O、重试一次 保存、释放另一个变更屏障或修改已提交状态。协调器在持有确切的共享变更屏障时调用此 端口。
 */
public interface SaveAttemptCandidateDisposalPortV1 extends MutationBarrierAwareV1 {
  /**
   * 丢弃与单次尝试关联的所有未确认运行时状态。
   *
   * @param attempt 不可变尝试，其候选必须被丢弃
   */
  void discardCandidate(SaveAttemptV1 attempt);
}
