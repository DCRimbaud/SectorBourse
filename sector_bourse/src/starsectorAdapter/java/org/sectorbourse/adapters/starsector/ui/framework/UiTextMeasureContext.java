/*
 * 职责：在 retained tree 测量阶段提供字体无关的文本宽度和行高度量。
 * 输入/输出：文本与字体键产生有限像素宽度、行高，不创建宿主控件。
 * 边界：不读取业务状态、不加载纹理、不执行本地化；后端可在自己的实现中缓存字体。
 * 失败语义：非有限结果回退到保守的 ASCII 宽度，防止布局写入非法尺寸。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** retained 组件测量文本所需的最小文本度量契约。 */
public interface UiTextMeasureContext {
  /** 无宿主字体时的保守回退，只供兼容旧测试和纯布局测试使用。 */
  UiTextMeasureContext FALLBACK =
      new UiTextMeasureContext() {
        @Override
        public float textWidth(String text, String fontKey) {
          Objects.requireNonNull(text, "text");
          Objects.requireNonNull(fontKey, "fontKey");
          return Math.max(0, text.codePointCount(0, text.length())) * 7f;
        }
      };

  /** 返回指定字体键下文本的像素宽度。 */
  float textWidth(String text, String fontKey);

  /**
   * 返回进入换行计算前的显示文本。
   *
   * <p>生产后端保持原文；离线预览后端可在此切换语言样本，使宽度计算、换行和最终绘制使用同一份文本。
   */
  default String displayText(String text) {
    return Objects.requireNonNull(text, "text");
  }

  /** 返回单行文本的建议行高；默认值只用于无宿主字体的兼容路径。 */
  default int lineHeight(String fontKey) {
    Objects.requireNonNull(fontKey, "fontKey");
    return 16;
  }
}
