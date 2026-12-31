/*
 * 职责：为观景台 retained 页面提供唯一一份确定性夹具 Content。
 * 数据流：本地化函数只翻译展示文案，ActionSink 只转发控件身份；生产证据场景与离线预览共用全部节点规格。
 * 边界：不读取游戏、存档或设置文件，不计算视觉参数，不创建第二套 View 或命中树。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PortholeVisualSettingsV1;

/** 观景台离线夹具唯一 Content 构造入口。 */
public final class PortholeDeckFixtureContentV1 {
  private PortholeDeckFixtureContentV1() {}

  /** 使用当前默认设置构造完整观景台内容；所有控件都走同一内容模型。 */
  public static PortholeDeckContentV1 create(
      Function<String, String> copy, Consumer<String> actionSink) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    String selected = text.apply("选中");
    String preset = text.apply("预设");
    return new PortholeDeckContentV1(
        settings,
        text.apply("观景控制"),
        text.apply("舷窗模式"),
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "glass-reflection",
                text.apply("玻璃反光"),
                settings.glassReflectionPercent(),
                (value, committed) -> actions.accept("sxb.porthole.glass_reflection")),
            new PortholeDeckContentV1.SliderV1(
                "flow-speed",
                text.apply("流光速度"),
                settings.flowSpeedPercent(),
                (value, committed) -> actions.accept("sxb.porthole.flow_speed"))),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1(
                "dynamic-light",
                text.apply("动态光影"),
                settings.dynamicLight(),
                () -> actions.accept("sxb.porthole.dynamic_light")),
            new PortholeDeckContentV1.ToggleV1(
                "frame-highlight",
                text.apply("窗框高光"),
                settings.frameHighlight(),
                () -> actions.accept("sxb.porthole.frame_highlight"))),
        text.apply("环境"),
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1(text.apply("星系"), text.apply("玛雅苏拉")),
            new PortholeDeckContentV1.InfoRowV1(text.apply("停泊点"), text.apply("深锚站")),
            new PortholeDeckContentV1.InfoRowV1(text.apply("市场状态"), text.apply("本地市场正常交易")),
            new PortholeDeckContentV1.InfoRowV1(text.apply("环境光"), text.apply("冷白"))),
        text.apply("玻璃色调"),
        Arrays.asList(
            new PortholeDeckContentV1.TintV1(
                "cool_white",
                text.apply("冷白"),
                selected,
                preset,
                PortholeVisualSettingsV1.GlassTintV1.COOL_WHITE.rgb(),
                true,
                () -> actions.accept("sxb.porthole.glass_tint:cool_white")),
            new PortholeDeckContentV1.TintV1(
                "warm_gold",
                text.apply("暖金"),
                selected,
                preset,
                PortholeVisualSettingsV1.GlassTintV1.WARM_GOLD.rgb(),
                false,
                () -> actions.accept("sxb.porthole.glass_tint:warm_gold")),
            new PortholeDeckContentV1.TintV1(
                "indigo",
                text.apply("靛蓝"),
                selected,
                preset,
                PortholeVisualSettingsV1.GlassTintV1.INDIGO.rgb(),
                false,
                () -> actions.accept("sxb.porthole.glass_tint:indigo"))),
        Arrays.asList(
            new PortholeDeckContentV1.StatusItemV1(text.apply("当前星系"), text.apply("玛雅苏拉")),
            new PortholeDeckContentV1.StatusItemV1(text.apply("本地市场"), text.apply("深锚站")),
            new PortholeDeckContentV1.StatusItemV1(text.apply("游戏时间"), "206-03-26 12:21")),
        text.apply("返回交易终端"),
        () -> actions.accept("sxb.workspace:instrument"));
  }
}
