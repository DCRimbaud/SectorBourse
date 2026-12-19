/*
 * 职责：记录终端打开时的暂停状态，并只在玩家显式操作时推进暂停意图。
 * 输入/输出：初始 paused 状态进入，当前 intended paused 状态或切换结果输出。
 * 不变量：构造、观察和关闭不会改变状态；只有 toggle() 会推进一次显式选择。
 * 边界：不访问游戏 API、不推进时钟、不持久化；适配器负责把显式结果同步给 Campaign。
 */
package org.sectorbourse.ui;

/** Campaign 暂停状态的显式 UI 意图，避免打开/关闭终端时偷改游戏时间。 */
public final class CampaignPauseIntentV1 {
  private final boolean initialPaused;
  private boolean paused;

  public CampaignPauseIntentV1(boolean initialPaused) {
    this.initialPaused = initialPaused;
    this.paused = initialPaused;
  }

  /** 返回终端打开时的暂停状态，仅用于诊断，不用于关闭时回滚。 */
  public boolean initialPaused() {
    return initialPaused;
  }

  /** 返回当前玩家意图；没有显式 toggle 时始终等于 initialPaused。 */
  public boolean paused() {
    return paused;
  }

  /** 由玩家显式暂停/继续操作推进一次，并返回新的意图。 */
  public boolean toggle() {
    paused = !paused;
    return paused;
  }
}
