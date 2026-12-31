/*
 * 测试职责：验证观景台生产 retained 页面的透明开口、装甲边框控制和观测辅助输入行为。
 * 边界：只使用确定性内容和记录上下文，不读取游戏、存档或真实 Campaign 星图。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.PortholeVisualSettingsV1;

class PortholeDeckViewV1Test {
  @Test
  void layoutReservesLargeTransparentOpeningAndSeparatesControlColumn() {
    PortholeDeckViewV1 view = new PortholeDeckViewV1(1760, 860, content());
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1760, 860), context);
    root.paint(context);

    UiRect opening = view.portholeBounds();
    assertTrue(opening.isPositive());
    assertTrue(opening.width() > 900f, opening.toString());
    assertTrue(opening.height() > 600f, opening.toString());
    assertTrue(opening.right() < view.controlsBounds().x(), "controls must not overlap opening");
    assertTrue(view.controlsBounds().isPositive());
    assertTrue(view.environmentBounds().isPositive());
    assertTrue(view.assistBounds().isPositive());
    assertTrue(view.statusBounds().isPositive());
    // 一个边框滑杆、三个观测辅助开关和返回按钮。
    assertEquals(5, view.focusTargets().size());
    assertFalse(view.returnButton().bounds().width() < 200f);
    String painted = String.join("\n", context.texts());
    assertTrue(painted.contains("Frame glow"));
    assertTrue(painted.contains("Crosshair"));
    assertTrue(painted.contains("Bearing ticks"));
    assertTrue(painted.contains("Reinforced frame"));
    assertTrue(painted.contains("Observation aids"));
    assertFalse(painted.contains("Glass reflection"));
    assertFalse(painted.contains("Flow speed"));
  }

  @Test
  void frameSliderAssistTogglesAndReturnDeliverOneActionEach() {
    AtomicInteger frameGlow = new AtomicInteger(-1);
    AtomicInteger crosshair = new AtomicInteger();
    AtomicInteger bearingTicks = new AtomicInteger();
    AtomicInteger reinforcedFrame = new AtomicInteger();
    AtomicInteger returns = new AtomicInteger();
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    PortholeDeckContentV1 content =
        new PortholeDeckContentV1(
            settings,
            "Controls",
            "Armored observation",
            Arrays.asList(
                new PortholeDeckContentV1.SliderV1(
                    "frame-glow", "Frame glow", 55, (value, committed) -> frameGlow.set(value))),
            Arrays.asList(
                new PortholeDeckContentV1.ToggleV1(
                    "crosshair", "Crosshair", true, crosshair::incrementAndGet),
                new PortholeDeckContentV1.ToggleV1(
                    "bearing-ticks", "Bearing ticks", true, bearingTicks::incrementAndGet),
                new PortholeDeckContentV1.ToggleV1(
                    "reinforced-frame",
                    "Reinforced frame",
                    true,
                    reinforcedFrame::incrementAndGet)),
            "Environment",
            Arrays.asList(
                new PortholeDeckContentV1.InfoRowV1("System", "Mayasura"),
                new PortholeDeckContentV1.InfoRowV1("Berth", "Deep Anchor"),
                new PortholeDeckContentV1.InfoRowV1("Market", "Open"),
                new PortholeDeckContentV1.InfoRowV1("Observation", "Reinforced armor")),
            "Observation aids",
            Arrays.asList("Crosshair note", "Bearing note", "Frame note"),
            Arrays.asList(
                new PortholeDeckContentV1.StatusItemV1("System", "Mayasura"),
                new PortholeDeckContentV1.StatusItemV1("Market", "Deep Anchor"),
                new PortholeDeckContentV1.StatusItemV1("Time", "206-03-26 12:21")),
            "Back",
            returns::incrementAndGet);
    PortholeDeckViewV1 view = new PortholeDeckViewV1(1200, 720, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1200, 720), context);
    root.paint(context);

    TradingSliderV1 glowSlider = view.sliderRows().get(0).control();
    root.requestFocus(glowSlider);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
    assertEquals(56, frameGlow.get());
    assertEquals("56%", view.sliderRows().get(0).valueText().text());

    UiToggleSwitchV1 crosshairSwitch = view.toggleRows().get(0).control();
    root.requestFocus(crosshairSwitch);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertFalse(crosshairSwitch.isOn());
    assertEquals(1, crosshair.get());

    click(root, view.toggleRows().get(1).control().bounds());
    assertEquals(1, bearingTicks.get());
    click(root, view.toggleRows().get(2).control().bounds());
    assertEquals(1, reinforcedFrame.get());

    click(root, view.returnButton().bounds());
    assertEquals(1, returns.get());
  }

  @Test
  void pointerReleaseFrameMoveDoesNotSwallowToggleClickBeforePointerUp() {
    AtomicInteger toggles = new AtomicInteger();
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    PortholeDeckContentV1 content =
        new PortholeDeckContentV1(
            settings,
            "Controls",
            "Armored observation",
            Arrays.asList(
                new PortholeDeckContentV1.SliderV1(
                    "frame-glow", "Frame glow", 55, (value, committed) -> {})),
            Arrays.asList(
                new PortholeDeckContentV1.ToggleV1(
                    "crosshair", "Crosshair", true, toggles::incrementAndGet),
                new PortholeDeckContentV1.ToggleV1(
                    "bearing-ticks", "Bearing ticks", true, () -> {}),
                new PortholeDeckContentV1.ToggleV1(
                    "reinforced-frame", "Reinforced frame", true, () -> {})),
            "Environment",
            Arrays.asList(
                new PortholeDeckContentV1.InfoRowV1("System", "Mayasura"),
                new PortholeDeckContentV1.InfoRowV1("Berth", "Deep Anchor"),
                new PortholeDeckContentV1.InfoRowV1("Market", "Open"),
                new PortholeDeckContentV1.InfoRowV1("Observation", "Reinforced armor")),
            "Observation aids",
            Arrays.asList("Crosshair note", "Bearing note", "Frame note"),
            Arrays.asList(
                new PortholeDeckContentV1.StatusItemV1("System", "Mayasura"),
                new PortholeDeckContentV1.StatusItemV1("Market", "Deep Anchor"),
                new PortholeDeckContentV1.StatusItemV1("Time", "206-03-26 12:21")),
            "Back",
            () -> {});
    PortholeDeckViewV1 view = new PortholeDeckViewV1(1200, 720, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1200, 720), context);

    UiToggleSwitchV1 crosshair = view.toggleRows().get(0).control();
    float x = crosshair.bounds().x() + crosshair.bounds().width() * 0.5f;
    float y = crosshair.bounds().y() + crosshair.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    // 宿主在同一帧可先给出主键已抬起的移动事件，再给出显式抬起；两者都必须在范围内完成点击。
    root.dispatchInput(UiInputEventV1.pointerMove(x, y, 0, false));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
    assertEquals(1, toggles.get(), "move-before-up click must toggle exactly once");
    assertFalse(crosshair.isOn());
  }

  private static PortholeDeckContentV1 content() {
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    return new PortholeDeckContentV1(
        settings,
        "Observation controls",
        "Armored observation",
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "frame-glow", "Frame glow", 55, (value, committed) -> {})),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1("crosshair", "Crosshair", true, () -> {}),
            new PortholeDeckContentV1.ToggleV1("bearing-ticks", "Bearing ticks", true, () -> {}),
            new PortholeDeckContentV1.ToggleV1(
                "reinforced-frame", "Reinforced frame", true, () -> {})),
        "Environment",
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1("System", "Mayasura"),
            new PortholeDeckContentV1.InfoRowV1("Berth", "Deep Anchor"),
            new PortholeDeckContentV1.InfoRowV1("Market", "Open"),
            new PortholeDeckContentV1.InfoRowV1("Observation", "Reinforced armor")),
        "Observation aids",
        Arrays.asList("Crosshair note", "Bearing note", "Frame note"),
        Arrays.asList(
            new PortholeDeckContentV1.StatusItemV1("System", "Mayasura"),
            new PortholeDeckContentV1.StatusItemV1("Market", "Deep Anchor"),
            new PortholeDeckContentV1.StatusItemV1("Time", "206-03-26 12:21")),
        "Back to terminal",
        () -> {});
  }

  private static void click(UiRoot root, UiRect bounds) {
    float x = bounds.x() + bounds.width() * 0.5f;
    float y = bounds.y() + bounds.height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
  }
}
