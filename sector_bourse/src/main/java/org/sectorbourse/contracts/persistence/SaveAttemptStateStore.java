/*
 * 文件职责：扩展 StateStore，在保存期间生成 save-attempt sidecar，并提供窄控制状态读取。
 * 关键契约：候选尝试必须由同一 generation、manifest、root 与请求派生；控制读取不得解压业务域。
 * 失败边界：缺少、损坏或跨代控制证据时必须拒绝，不得返回部分状态。
 * 最近修改：2026-12-13。
 */

package org.sectorbourse.contracts.persistence;

/**
 * StateStore 变体，在保存期间创建一个保存尝试恢复 sidecar。
 *
 * <p>实现必须从与 {@link StateStore#save(SaveRequest)} 所使用的相同 generation、manifest、root 和请求派生候选尝试。
 * 它不得预读单独计算的 root， 也不得通过第二种算法发布。
 */
public interface SaveAttemptStateStore extends StateStore {
  /**
   * 保存一个 generation，并在状态机内部生成候选特定的 sidecar。
   *
   * @param request 不带调用方提供的保存尝试 sidecar 的不可变保存请求
   * @param sessionNonce 稳定的进程会话 nonce
   * @param ordinal 正的保存尝试序数
   * @return 不可变的状态存储保存结果
   * @throws NullPointerException 如果任一参数为 {@code null}
   * @throws IllegalArgumentException 如果请求已包含 sidecar 或序数无效
   */
  SaveAttemptResult saveWithAttempt(SaveRequest request, String sessionNonce, long ordinal);

  /**
   * 只读取保存回调结算所需的 root 与 save-attempt sidecar。
   *
   * <p>实现不得读取或解压业务 generation 域。root、恢复证据或 sidecar 缺失、损坏或不一致时必须 抛异常，不能返回部分控制状态。
   *
   * @return 已校验的不可变控制状态
   */
  SaveAttemptControlStateV1 loadControlState();
}
