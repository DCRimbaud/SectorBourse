/*
 * 职责：声明工作区焦点顺序、键盘导航令牌和语义状态需要的非颜色通道。
 * 边界：纯设计约束，不实现输入路由、焦点引擎或具体渲染。
 */
package org.sectorbourse.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 纯值形式的键盘、焦点和非颜色可访问性约束。 */
public final class UiAccessibilitySpec {
  /** 语义状态必须同时使用的非颜色通道。 */
  public enum Encoding {
    /** 本地化文本标签。 */
    TEXT,
    /** 可区分符号。 */
    SYMBOL,
    /** 可区分形状。 */
    SHAPE,
    /** 可区分纹理或图案。 */
    PATTERN
  }

  private UiAccessibilitySpec() {}

  /** 返回固定工作区焦点顺序。 */
  public static List<WorkspaceId> workspaceFocusOrder() {
    return WorkspaceId.navigationOrder();
  }

  /** 返回稳定键盘导航令牌。 */
  public static List<String> keyboardNavigation() {
    return Collections.unmodifiableList(
        Arrays.asList(
            "/", "CTRL+F", "TAB", "SHIFT+TAB", "UP", "DOWN", "ENTER", "ESC", "ALT+1", "ALT+2"));
  }

  /** 返回语义状态要求的非颜色编码。 */
  public static List<Encoding> nonColorEncodings() {
    return Collections.unmodifiableList(Arrays.asList(Encoding.values()));
  }
}
