/*
 * 测试职责：验证筛选浮窗的已选项聚焦滚动、唯一 ScrollView 滚动条、轨道跳转与滚轮归一化。
 * 边界：只使用确定性选项和记录绘制上下文，不读取 Presenter 状态或打开真实浮层。
 * 失败诊断：先检查已选项是否落在视口内，再检查槽位命中归属和末项可点击性。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CompanyFilterPopoverV1Test {
  @Test
  void selectedOptionStartsVisibleAndSharedScrollbarReachesLastOption() {
    AtomicInteger activations = new AtomicInteger();
    List<CompanyFilterPopoverV1.OptionV1> options =
        new ArrayList<CompanyFilterPopoverV1.OptionV1>();
    for (int index = 0; index < 14; index++) {
      options.add(
          new CompanyFilterPopoverV1.OptionV1(
              "option-" + index, "势力 " + index, index == 10, activations::incrementAndGet));
    }
    CompanyFilterPopoverV1 view =
        new CompanyFilterPopoverV1(240, 140, "势力", "@test.filter", options);
    UiRoot root = new UiRoot(view);
    for (Button button : view.optionButtons()) {
      root.registerFocusTarget(button);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(240f, 140f), context);
    root.paint(context);

    Button selected = view.initialFocus();
    float viewportTop = view.bounds().y() + 38f;
    float viewportBottom = view.bounds().y() + 130f;
    assertTrue(
        selected.bounds().y() >= viewportTop,
        "selected option starts above popover viewport: " + selected.bounds());
    assertTrue(
        selected.bounds().bottom() <= viewportBottom,
        "selected option ends below popover viewport: " + selected.bounds());

    float scrollbarX = view.bounds().right() - 15f;
    assertTrue(root.hitTest(scrollbarX, 80f) instanceof ScrollView);
    int selectedYBeforeWheel = Math.round(selected.bounds().y());
    assertTrue(root.dispatchInput(UiInputEventV1.wheel(20f, 15f, 120f)));
    assertEquals(selectedYBeforeWheel + 32, Math.round(selected.bounds().y()));

    float trackBottom = view.bounds().y() + 128f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(scrollbarX, trackBottom, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(scrollbarX, trackBottom, 0)));
    Button last = view.optionButtons().get(view.optionButtons().size() - 1);
    assertTrue(last.bounds().y() >= viewportTop);
    assertTrue(last.bounds().bottom() <= viewportBottom);

    float x = last.bounds().x() + last.bounds().width() * 0.5f;
    float y = last.bounds().y() + last.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
    assertEquals(1, activations.get());
  }
}
