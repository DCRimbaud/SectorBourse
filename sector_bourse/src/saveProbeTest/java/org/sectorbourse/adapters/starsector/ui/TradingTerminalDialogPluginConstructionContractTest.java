/*
 * 职责：锁定交易终端的单一组合根构造器，防止只供旧调用方使用的重载重新出现。
 * 边界：只读取类元数据，不初始化对话框、游戏全局对象或运行时。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TradingTerminalDialogPluginConstructionContractTest {
  @Test
  void exposesSingleCompositionRootConstructor() {
    assertEquals(1, TradingTerminalDialogPlugin.class.getDeclaredConstructors().length);
  }
}
