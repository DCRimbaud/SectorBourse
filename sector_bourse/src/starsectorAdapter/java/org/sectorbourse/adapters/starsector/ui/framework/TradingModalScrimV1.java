/*
 * 职责：为共享 Modal 层提供覆盖根视口的半透明输入阻断遮罩。
 * 输入/输出：父级边界输出一块主题背景填充；不创建子节点或持有业务状态。
 * 不变量：只绘制在自身视口内；透明度夹紧到 [0, 1]，不访问宿主窗口或鼠标状态。
 * 边界：不负责面板、按钮、焦点或关闭；这些职责归 UiRoot 层栈和上层视图。
 * 失败语义：负尺寸由父布局直接给出空边界；绘制阶段忽略非正边界。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 运行时与 Java2D 示意共用的全屏 Modal 遮罩节点。 */
public final class TradingModalScrimV1 extends UiNode {
  private static final float DEFAULT_OPACITY = 0.72f;

  private final float opacity;

  /** 使用默认 72% 遮罩透明度创建节点。 */
  public TradingModalScrimV1() {
    this(DEFAULT_OPACITY);
  }

  /** 创建指定透明度的遮罩；非法值立即拒绝。 */
  public TradingModalScrimV1(float opacity) {
    super(UiStyle.of().fillWidth(true).fillHeight(true));
    if (!Float.isFinite(opacity) || opacity < 0f || opacity > 1f) {
      throw new IllegalArgumentException("opacity must be finite and in [0, 1]");
    }
    this.opacity = opacity;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 0 : widthSpec.size(),
        heightSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 0 : heightSpec.size());
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    context.fill(bounds(), context.theme().colors().background(), opacity);
  }
}
