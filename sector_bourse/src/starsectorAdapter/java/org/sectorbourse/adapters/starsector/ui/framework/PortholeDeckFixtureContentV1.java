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
    return new PortholeDeckContentV1(
        settings,
        text.apply("观景控制"),
        text.apply("装甲观测"),
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "frame-glow",
                text.apply("边框高光"),
                settings.frameGlowPercent(),
                (value, committed) -> actions.accept("sxb.porthole.frame_glow"))),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1(
                "crosshair",
                text.apply("十字准线"),
                settings.crosshairEnabled(),
                () -> actions.accept("sxb.porthole.crosshair")),
            new PortholeDeckContentV1.ToggleV1(
                "bearing-ticks",
                text.apply("方位刻度"),
                settings.bearingTicksEnabled(),
                () -> actions.accept("sxb.porthole.bearing_ticks")),
            new PortholeDeckContentV1.ToggleV1(
                "reinforced-frame",
                text.apply("强化装甲框"),
                settings.reinforcedFrame(),
                () -> actions.accept("sxb.porthole.reinforced_frame"))),
        text.apply("环境"),
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1(text.apply("星系"), text.apply("玛雅苏拉")),
            new PortholeDeckContentV1.InfoRowV1(text.apply("停泊点"), text.apply("深锚站")),
            new PortholeDeckContentV1.InfoRowV1(text.apply("市场状态"), text.apply("本地市场正常交易")),
            new PortholeDeckContentV1.InfoRowV1(text.apply("观测模式"), text.apply("装甲观测"))),
        text.apply("观测辅助"),
        Arrays.asList(
            text.apply("十字准线提供观察窗中心定位，不遮挡星图主体。"),
            text.apply("方位刻度沿窗缘排列，快速判断观察方向。"),
            text.apply("强化装甲框增加内外结构层次，不改变舰队或市场状态。")),
        Arrays.asList(
            new PortholeDeckContentV1.StatusItemV1(text.apply("当前星系"), text.apply("玛雅苏拉")),
            new PortholeDeckContentV1.StatusItemV1(text.apply("本地市场"), text.apply("深锚站")),
            new PortholeDeckContentV1.StatusItemV1(text.apply("游戏时间"), "206-03-26 12:21")),
        text.apply("返回交易终端"),
        () -> actions.accept("sxb.workspace:instrument"));
  }
}
