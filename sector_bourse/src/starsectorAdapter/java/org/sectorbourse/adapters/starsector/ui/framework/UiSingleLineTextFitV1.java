/*
 * 职责：为 retained 单行文本提供唯一的宽度裁剪入口，先取得最终显示文本再按像素宽度省略。
 * 边界：只调用 UiRenderContext.displayText/textWidth，不读取业务状态或创建节点。
 * 不变量：省略裁剪只在最终显示文本的 code point 边界进行；宽度不足时返回空串或省略号。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 共享单行文本裁剪器，避免各视图复制容易分叉的 code point 截断逻辑。 */
final class UiSingleLineTextFitV1 {
  private UiSingleLineTextFitV1() {}

  /** 返回可放入指定像素宽度的最终显示文本；必要时以 ASCII 三个点省略。 */
  static String fit(
      UiRenderContext context, String text, String fontKey, float maximumWidth) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(fontKey, "fontKey");
    // 预览后端可能把中文样本映射为英文；测量、回退和 substring 必须全部使用同一份显示文本。
    String source = context.displayText(text == null ? "" : text);
    if (maximumWidth <= 0f || source.isEmpty()) {
      return "";
    }
    if (context.textWidth(source, fontKey) <= maximumWidth) {
      return source;
    }
    String ellipsis = "...";
    if (context.textWidth(ellipsis, fontKey) >= maximumWidth) {
      return "";
    }
    int end = source.length();
    while (end > 0) {
      end = source.offsetByCodePoints(end, -1);
      String candidate = source.substring(0, end) + ellipsis;
      if (context.textWidth(candidate, fontKey) <= maximumWidth) {
        return candidate;
      }
    }
    return ellipsis;
  }
}
