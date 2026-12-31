/*
 * 职责：保存观景台与内嵌舷窗共用的观测辅助和装甲边框设置。
 * 数据流：会话状态持有不可变快照；Presenter 生成控件内容，壳层与 Java2D 预览读取同一设置。
 * 不变量：只表达稳定、可验证的边框强度与静态观测标记，不保存假流体光效或颜色滤镜。
 * 边界：不访问游戏对象、不计算布局、不执行账务；纯值对象可在实机与离线预览共用。
 * 失败语义：非法百分比在构造期拒绝，避免界面显示 120% 而绘制器静默夹断。
 */
package org.sectorbourse.ui;

/** 舷窗装甲边框与静态观测辅助设置。 */
public final class PortholeVisualSettingsV1 {
  /** 默认边框高光强度，与三层装甲框的基准轮廓亮度对应。 */
  public static final int DEFAULT_FRAME_GLOW_PERCENT = 55;

  private final int frameGlowPercent;
  private final boolean crosshairEnabled;
  private final boolean bearingTicksEnabled;
  private final boolean reinforcedFrame;

  public PortholeVisualSettingsV1(
      int frameGlowPercent,
      boolean crosshairEnabled,
      boolean bearingTicksEnabled,
      boolean reinforcedFrame) {
    this.frameGlowPercent = requirePercent(frameGlowPercent, "frame glow");
    this.crosshairEnabled = crosshairEnabled;
    this.bearingTicksEnabled = bearingTicksEnabled;
    this.reinforcedFrame = reinforcedFrame;
  }

  public static PortholeVisualSettingsV1 defaults() {
    return new PortholeVisualSettingsV1(DEFAULT_FRAME_GLOW_PERCENT, true, true, true);
  }

  public int frameGlowPercent() {
    return frameGlowPercent;
  }

  public boolean crosshairEnabled() {
    return crosshairEnabled;
  }

  public boolean bearingTicksEnabled() {
    return bearingTicksEnabled;
  }

  public boolean reinforcedFrame() {
    return reinforcedFrame;
  }

  public PortholeVisualSettingsV1 withFrameGlowPercent(int value) {
    return new PortholeVisualSettingsV1(
        value, crosshairEnabled, bearingTicksEnabled, reinforcedFrame);
  }

  public PortholeVisualSettingsV1 withCrosshairEnabled(boolean value) {
    return new PortholeVisualSettingsV1(
        frameGlowPercent, value, bearingTicksEnabled, reinforcedFrame);
  }

  public PortholeVisualSettingsV1 withBearingTicksEnabled(boolean value) {
    return new PortholeVisualSettingsV1(frameGlowPercent, crosshairEnabled, value, reinforcedFrame);
  }

  public PortholeVisualSettingsV1 withReinforcedFrame(boolean value) {
    return new PortholeVisualSettingsV1(
        frameGlowPercent, crosshairEnabled, bearingTicksEnabled, value);
  }

  /**
   * 返回边框高光倍率。
   *
   * <p>55% 为 1.0，0% 仍保留结构边框但去掉附加高光，100% 约为 1.82 倍；该值只作用于 边框轮廓透明度，不改变玻璃后面的星图亮度。
   */
  public float frameGlowMultiplier() {
    return frameGlowPercent / (float) DEFAULT_FRAME_GLOW_PERCENT;
  }

  private static int requirePercent(int value, String label) {
    if (value < 0 || value > 100) {
      throw new IllegalArgumentException(label + " must be in [0,100]: " + value);
    }
    return value;
  }
}
