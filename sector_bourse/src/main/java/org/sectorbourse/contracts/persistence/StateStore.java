// 接口：规范根、不可变代次与恢复证据的唯一持久化端口，仅提供 load、save 与 settleSaveAttempt。
// 不变量：根只能通过 save 修改，settleSaveAttempt 不得触碰根、恢复或代次键。
// 失败条件：边车 CAS 仅在预期记录版本与哈希匹配时应用，回读未知时写锁必须保持关闭。

package org.sectorbourse.contracts.persistence;

/**
 * 规范根、不可变代次与恢复证据的唯一持久化端口。
 *
 * <p>实现不得暴露第二个状态源，也不得通过 {@link #save(SaveRequest)} 以外的方式修改根。阶段 1B 仅提供离线内存适配器。
 */
public interface StateStore {
  /** 规范根键与唯一活跃指针。 */
  String ROOT_KEY = "sector_bourse.root";

  /** 规范的条件恢复证据键。 */
  String RECOVERY_KEY = "sector_bourse.recovery";

  /** 独立的保存尝试恢复边车，任何根覆盖的对象都不得引用它。 */
  String SAVE_ATTEMPT_KEY = "sector_bourse.save_attempt";

  /** 阶段 1B 从不写入的遗留只读状态键。 */
  String LEGACY_STATE_KEY = "legacy_external_state";

  /**
   * 在不修复或不修改存储的前提下选择并校验当前状态。
   *
   * @return 不可变的加载结果
   */
  LoadOutcome load();

  /**
   * 暂存候选代次，最后写入根，并校验稳定的回读。
   *
   * @param request 不可变的保存请求
   * @return 不可变的尝试结果
   * @throws NullPointerException 如果 {@code request} 为 {@code null}
   */
  SaveAttemptResult save(SaveRequest request);

  /**
   * 对独立的保存尝试边车执行一次显式 CAS 转换。
   *
   * <p>实现不得修改根、恢复或代次键。仅当预期记录版本与哈希仍然匹配时才应用该边车转换， 并且每当回读未知时写锁必须保持 关闭。
   *
   * @param request 不可变的结算请求
   * @return 不可变的结算结果
   * @throws NullPointerException 如果 {@code request} 为 {@code null}
   */
  SaveAttemptSettlementResultV1 settleSaveAttempt(SaveAttemptSettlementRequestV1 request);
}
