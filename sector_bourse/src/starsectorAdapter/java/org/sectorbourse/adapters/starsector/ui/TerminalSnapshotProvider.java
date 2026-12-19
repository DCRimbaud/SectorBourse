/*
 * 职责：把公开游戏经济 API 读取转换为不可变 GameEconomySnapshot。
 * 边界：失败返回空事实快照，不向 UI 泄漏 MarketAPI 等实时对象。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Optional;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;

/** 向终端对话框提供不可变经济快照，不暴露实时游戏类型。 */
@FunctionalInterface
public interface TerminalSnapshotProvider {
  /** 公共游戏 API 读取成功时返回一份快照。 */
  Optional<GameEconomySnapshot> read();
}
