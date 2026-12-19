// 引擎保存回调事件的四态枚举：NOT_OBSERVED、BEFORE_SAVE、AFTER_SAVE_CALLBACK、SAVE_FAILED。
// AFTER_SAVE_CALLBACK 仅表示回调已发生，持久化提交仍未确认；SAVE_FAILED 表示引擎报告保存失败。

package org.sectorbourse.contracts.persistence;

/** 持久化适配器观察到的最新引擎保存回调。 */
public enum PersistenceSaveEventV1 {
  /** 当前游戏会话中尚未观察到任何保存回调。 */
  NOT_OBSERVED,

  /** 引擎已进入保存前回调。 */
  BEFORE_SAVE,

  /** 引擎已报告保存后回调；持久化提交仍未确认。 */
  AFTER_SAVE_CALLBACK,

  /** 引擎报告了一次保存失败。 */
  SAVE_FAILED
}
