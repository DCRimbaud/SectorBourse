/*
 * 职责：保存观景台与各页面嵌入舷窗共享的玻璃视觉设置，并提供预览与运行时一致的强度/时间换算。
 * 数据流：会话状态持有不可变设置；Presenter 生成控制面板内容，壳层绘制器与离线预览消费同一换算结果。
 * 不变量：百分比始终夹紧到 0..100；设置对象不可变；画面效果只由本对象和动画时钟决定，不读取存档。
 * 边界：不访问游戏运行时、不修改账务，也不渲染像素；它只表达玩家可调的视觉参数。
 * 失败语义：非法百分比或空贴图色调在构造期拒绝，避免静默回退到另一套默认画面。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 舷窗玻璃反光、流光和色调的不可变设置快照。 */
public final class PortholeVisualSettingsV1 {
  /** 玻璃色调预设；RGB 用于半透明染色层，labelKey/fallbackLabel 供控制面板本地化。 */
  public enum GlassTintV1 {
    COOL_WHITE("cool_white", 0xFFA9C9E4, "sxb.ui.porthole.tint.cool", "Cool white"),
    WARM_GOLD("warm_gold", 0xFFE6BC73, "sxb.ui.porthole.tint.warm", "Warm gold"),
    INDIGO("indigo", 0xFF8794E0, "sxb.ui.porthole.tint.indigo", "Indigo");

    private final String id;
    private final int rgb;
    private final String labelKey;
    private final String fallbackLabel;

    GlassTintV1(String id, int rgb, String labelKey, String fallbackLabel) {
      this.id = id;
      this.rgb = rgb;
      this.labelKey = labelKey;
      this.fallbackLabel = fallbackLabel;
    }

    public String id() {
      return id;
    }

    /** 返回不透明 RGB；调用方再按当前反光强度和透明度合成到玻璃上。 */
    public int rgb() {
      return rgb;
    }

    public String labelKey() {
      return labelKey;
    }

    public String fallbackLabel() {
      return fallbackLabel;
    }

    public static GlassTintV1 fromId(String id) {
      if (id == null) {
        return COOL_WHITE;
      }
      String checked = id.trim();
      for (GlassTintV1 value : values()) {
        if (value.id.equals(checked)) {
          return value;
        }
      }
      return COOL_WHITE;
    }
  }

  /** 默认玻璃反光 68%，与旧版状态条和预览显示值保持一致。 */
  public static final int DEFAULT_GLASS_REFLECTION_PERCENT = 68;

  /** 默认流光速度 42%，让 5.6 秒的反光周期呈现为更舒缓的实际移动。 */
  public static final int DEFAULT_FLOW_SPEED_PERCENT = 42;

  private final int glassReflectionPercent;
  private final int flowSpeedPercent;
  private final boolean dynamicLight;
  private final boolean frameHighlight;
  private final GlassTintV1 glassTint;

  public PortholeVisualSettingsV1(
      int glassReflectionPercent,
      int flowSpeedPercent,
      boolean dynamicLight,
      boolean frameHighlight,
      GlassTintV1 glassTint) {
    this.glassReflectionPercent = requirePercent(glassReflectionPercent, "glass reflection");
    this.flowSpeedPercent = requirePercent(flowSpeedPercent, "flow speed");
    this.dynamicLight = dynamicLight;
    this.frameHighlight = frameHighlight;
    this.glassTint = Objects.requireNonNull(glassTint, "glass tint");
  }

  public static PortholeVisualSettingsV1 defaults() {
    return new PortholeVisualSettingsV1(
        DEFAULT_GLASS_REFLECTION_PERCENT,
        DEFAULT_FLOW_SPEED_PERCENT,
        true,
        true,
        GlassTintV1.COOL_WHITE);
  }

  public int glassReflectionPercent() {
    return glassReflectionPercent;
  }

  public int flowSpeedPercent() {
    return flowSpeedPercent;
  }

  public boolean dynamicLight() {
    return dynamicLight;
  }

  public boolean frameHighlight() {
    return frameHighlight;
  }

  public GlassTintV1 glassTint() {
    return glassTint;
  }

  public PortholeVisualSettingsV1 withGlassReflectionPercent(int value) {
    return new PortholeVisualSettingsV1(
        value, flowSpeedPercent, dynamicLight, frameHighlight, glassTint);
  }

  public PortholeVisualSettingsV1 withFlowSpeedPercent(int value) {
    return new PortholeVisualSettingsV1(
        glassReflectionPercent, value, dynamicLight, frameHighlight, glassTint);
  }

  public PortholeVisualSettingsV1 withDynamicLight(boolean value) {
    return new PortholeVisualSettingsV1(
        glassReflectionPercent, flowSpeedPercent, value, frameHighlight, glassTint);
  }

  public PortholeVisualSettingsV1 withFrameHighlight(boolean value) {
    return new PortholeVisualSettingsV1(
        glassReflectionPercent, flowSpeedPercent, dynamicLight, value, glassTint);
  }

  public PortholeVisualSettingsV1 withGlassTint(GlassTintV1 value) {
    return new PortholeVisualSettingsV1(
        glassReflectionPercent, flowSpeedPercent, dynamicLight, frameHighlight, value);
  }

  /**
   * 换算用于玻璃呼吸和反光带位置的动画时间。
   *
   * <p>动态光影关闭时固定到 0，画面保持静止；开启时按流光速度百分比缩放单调时钟。 运行时 GL 与 Java2D 预览都调用该方法，确保同一设置产生同一相位和反光位置。
   */
  public long effectiveAnimationTimeNanos(long rawAnimationTimeNanos) {
    if (!dynamicLight || flowSpeedPercent <= 0) {
      return 0L;
    }
    return Math.round(rawAnimationTimeNanos * (flowSpeedPercent / 100d));
  }

  /**
   * 返回玻璃反光带的透明度倍率。
   *
   * <p>以默认 68% 为 1.0，0% 完全隐藏反光带，100% 约 1.47 倍；动态光影关闭时反光带 一并关闭，因为该开关控制的就是会流动的光影层。玻璃底色仍由色调与呼吸白层决定。
   */
  public float reflectionMultiplier() {
    if (!dynamicLight || glassReflectionPercent <= 0) {
      return 0f;
    }
    return glassReflectionPercent / (float) DEFAULT_GLASS_REFLECTION_PERCENT;
  }

  /** 返回染色层透明度倍率，随动态光影开关降为较安静的静态玻璃。 */
  public float tintAlphaMultiplier() {
    return dynamicLight ? 1f : 0.72f;
  }

  /** 返回白色玻璃呼吸层的透明度倍率。 */
  public float whiteAlphaMultiplier() {
    return dynamicLight ? 1f : 0.80f;
  }

  /** 返回是否绘制流动内缘高光；窗框高光开关关闭时只保留金属框本体。 */
  public boolean glassRimEnabled() {
    return frameHighlight;
  }

  private static int requirePercent(int value, String label) {
    if (value < 0 || value > 100) {
      throw new IllegalArgumentException(label + " must be in [0,100]: " + value);
    }
    return value;
  }
}
