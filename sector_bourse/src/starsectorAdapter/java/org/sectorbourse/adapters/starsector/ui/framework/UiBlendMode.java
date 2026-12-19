/*
 * 职责：声明纹理绘制使用的混合方式。
 * 边界：只描述视觉语义，不直接设置 OpenGL 状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 纹理绘制混合模式。 */
public enum UiBlendMode {
  /** 正常 alpha 混合，用于普通贴图和文字底板。 */
  NORMAL,
  /** 加法混合，用于星光、辉光和高亮。 */
  ADDITIVE
}
