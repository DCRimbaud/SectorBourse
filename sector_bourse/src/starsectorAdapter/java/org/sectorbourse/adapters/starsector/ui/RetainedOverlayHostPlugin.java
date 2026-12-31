/*
 * 职责：把全屏 retained UiRoot 宿主挂到 Starsector CustomPanel 并绘制定位后的层栈。
 * 输入/输出：PositionAPI 让根布局，输出共享 Modal/Popover 遮罩与面板像素。
 * 不变量：渲染只使用 PositionAPI 视口；输入仍由根终端单次转发，不在嵌套插件重复处理。
 * 边界：不拥有业务状态、焦点或关闭策略，不读取运行时快照。
 * 失败语义：position 未就绪时跳过绘制，异常不穿回游戏主循环。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.campaign.BaseCustomUIPanelPlugin;
import com.fs.starfarer.api.ui.PositionAPI;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext;

/** 共享 retained Modal/Popover 根到 CustomPanel 生命周期的最小桥。 */
final class RetainedOverlayHostPlugin extends BaseCustomUIPanelPlugin {
  private final UiRoot root;
  private final float contentScale;
  private PositionAPI position;
  private StarsectorUiRenderContext renderContext;

  RetainedOverlayHostPlugin(UiRoot root) {
    this(root, 1f);
  }

  RetainedOverlayHostPlugin(UiRoot root, float contentScale) {
    this.root = Objects.requireNonNull(root, "root");
    if (!Float.isFinite(contentScale) || contentScale <= 0f) {
      throw new IllegalArgumentException("contentScale must be finite and positive");
    }
    this.contentScale = contentScale;
  }

  @Override
  public void positionChanged(PositionAPI nextPosition) {
    position = nextPosition;
  }

  @Override
  public void render(float alphaMult) {
    if (position == null || position.getWidth() <= 0f || position.getHeight() <= 0f) {
      return;
    }
    float alpha = Math.max(0f, Math.min(1f, alphaMult));
    if (renderContext == null) {
      renderContext =
          new StarsectorUiRenderContext(position, alpha, UiTheme.defaults(), contentScale);
    } else {
      renderContext.resetForFrame(position, alpha, UiTheme.defaults(), contentScale);
    }
    UiRect viewport =
        UiRect.viewport(
            Math.max(1f, position.getWidth() / contentScale),
            Math.max(1f, position.getHeight() / contentScale));
    root.layout(viewport, renderContext);
    root.paint(renderContext);
  }
}
