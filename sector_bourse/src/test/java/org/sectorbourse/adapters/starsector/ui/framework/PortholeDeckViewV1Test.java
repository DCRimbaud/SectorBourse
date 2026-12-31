/*
 * 测试职责：验证观景台生产 retained 页面的透明开口、控制卡布局和全部玩家控件的真实输入行为。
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
    assertTrue(view.tintBounds().isPositive());
    assertTrue(view.statusBounds().isPositive());
    assertEquals(8, view.focusTargets().size());
    assertFalse(view.returnButton().bounds().width() < 200f);
    String painted = String.join("\n", context.texts());
    assertTrue(painted.contains("Glass reflection"));
    assertTrue(painted.contains("Flow speed"));
    assertTrue(painted.contains("Warm Gold"));
  }

  @Test
  void slidersTogglesTintsAndReturnDeliverOneActionEach() {
    AtomicInteger reflection = new AtomicInteger(-1);
    AtomicInteger flow = new AtomicInteger(-1);
    AtomicInteger dynamicLight = new AtomicInteger();
    AtomicInteger frameHighlight = new AtomicInteger();
    AtomicInteger tintChoice = new AtomicInteger();
    AtomicInteger returns = new AtomicInteger();
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    PortholeDeckContentV1 content =
        new PortholeDeckContentV1(
            settings,
            "Controls",
            "Porthole",
            Arrays.asList(
                new PortholeDeckContentV1.SliderV1(
                    "glass-reflection",
                    "Glass reflection",
                    68,
                    (value, committed) -> reflection.set(value)),
                new PortholeDeckContentV1.SliderV1(
                    "flow-speed", "Flow speed", 42, (value, committed) -> flow.set(value))),
            Arrays.asList(
                new PortholeDeckContentV1.ToggleV1(
                    "dynamic-light", "Dynamic light", true, dynamicLight::incrementAndGet),
                new PortholeDeckContentV1.ToggleV1(
                    "frame-highlight", "Frame highlight", true, frameHighlight::incrementAndGet)),
            "Environment",
            Arrays.asList(
                new PortholeDeckContentV1.InfoRowV1("System", "Mayasura"),
                new PortholeDeckContentV1.InfoRowV1("Berth", "Deep Anchor"),
                new PortholeDeckContentV1.InfoRowV1("Market", "Open"),
                new PortholeDeckContentV1.InfoRowV1("Ambient", "Cool White")),
            "Tint",
            Arrays.asList(
                tint("cool_white", "Cool White", true, tintChoice, 0),
                tint("warm_gold", "Warm Gold", false, tintChoice, 1),
                tint("indigo", "Indigo", false, tintChoice, 2)),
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

    TradingSliderV1 reflectionSlider = view.sliderRows().get(0).control();
    root.requestFocus(reflectionSlider);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0)));
    assertEquals(69, reflection.get());
    assertEquals("69%", view.sliderRows().get(0).valueText().text());

    TradingSliderV1 flowSlider = view.sliderRows().get(1).control();
    root.requestFocus(flowSlider);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_LEFT, 0)));
    assertEquals(41, flow.get());

    UiToggleSwitchV1 light = view.toggleRows().get(0).control();
    root.requestFocus(light);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertFalse(light.isOn());
    assertEquals(1, dynamicLight.get());

    UiToggleSwitchV1 frame = view.toggleRows().get(1).control();
    click(root, frame.bounds());
    assertFalse(frame.isOn());
    assertEquals(1, frameHighlight.get());

    Button warm = view.tintTiles().get(1).button();
    click(root, warm.bounds());
    assertEquals(2, tintChoice.get());
    assertTrue(warm.isSelected());
    assertFalse(view.tintTiles().get(0).button().isSelected());

    click(root, view.returnButton().bounds());
    assertEquals(1, returns.get());
  }

  private static PortholeDeckContentV1.TintV1 tint(
      String id, String label, boolean selected, AtomicInteger choice, int index) {
    return new PortholeDeckContentV1.TintV1(
        id,
        label,
        "Selected",
        "Preset",
        PortholeVisualSettingsV1.GlassTintV1.values()[index].rgb(),
        selected,
        () -> choice.set(index + 1));
  }

  private static PortholeDeckContentV1 content() {
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    return new PortholeDeckContentV1(
        settings,
        "Observation controls",
        "Porthole mode",
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "glass-reflection", "Glass reflection", 68, (value, committed) -> {}),
            new PortholeDeckContentV1.SliderV1(
                "flow-speed", "Flow speed", 42, (value, committed) -> {})),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1("dynamic-light", "Dynamic light", true, () -> {}),
            new PortholeDeckContentV1.ToggleV1(
                "frame-highlight", "Frame highlight", true, () -> {})),
        "Environment",
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1("System", "Mayasura"),
            new PortholeDeckContentV1.InfoRowV1("Berth", "Deep Anchor"),
            new PortholeDeckContentV1.InfoRowV1("Market", "Open"),
            new PortholeDeckContentV1.InfoRowV1("Ambient", "Cool White")),
        "Glass tint",
        Arrays.asList(
            new PortholeDeckContentV1.TintV1(
                "cool_white",
                "Cool White",
                "Selected",
                "Preset",
                PortholeVisualSettingsV1.GlassTintV1.COOL_WHITE.rgb(),
                true,
                () -> {}),
            new PortholeDeckContentV1.TintV1(
                "warm_gold",
                "Warm Gold",
                "Selected",
                "Preset",
                PortholeVisualSettingsV1.GlassTintV1.WARM_GOLD.rgb(),
                false,
                () -> {}),
            new PortholeDeckContentV1.TintV1(
                "indigo",
                "Indigo",
                "Selected",
                "Preset",
                PortholeVisualSettingsV1.GlassTintV1.INDIGO.rgb(),
                false,
                () -> {})),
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
