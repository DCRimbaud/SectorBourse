/*
 * 职责：为 retained 输入控件提供 AWT 系统剪贴板适配。
 * 输入/输出：字符串输出系统纯文本复制或读取结果；不解析或裁剪业务格式。
 * 不变量：只访问 stringFlavor；宿主剪贴板不可用时返回空串或忽略写入。
 * 边界：不持有 UI 状态、不读取游戏对象；策略与错误封闭由 TradingTextFieldV1 决定。
 * 失败语义：AWT、无头环境或本地链接失败均按无剪贴板处理，不向游戏主循环抛错。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTextFieldV1;

/** 系统剪贴板的最小纯文本端口。 */
final class StarsectorUiClipboardV1 implements TradingTextFieldV1.ClipboardPort {
  static final StarsectorUiClipboardV1 INSTANCE = new StarsectorUiClipboardV1();

  private StarsectorUiClipboardV1() {}

  @Override
  public String readText() {
    try {
      Object value =
          Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
      return value instanceof String ? (String) value : "";
    } catch (Exception | LinkageError failure) {
      return "";
    }
  }

  @Override
  public void writeText(String text) {
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(text == null ? "" : text), null);
    } catch (RuntimeException | LinkageError failure) {
      return;
    }
  }
}
