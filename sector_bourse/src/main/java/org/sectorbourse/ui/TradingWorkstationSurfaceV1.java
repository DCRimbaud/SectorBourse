/*
 * 职责：集中定义交易工作台各区域最终合成前的填充透明度层级。
 * 边界：只提供透明度 token，不定义颜色、渐变方向、动画或业务状态。
 * 不变量：所有值位于 (0,1]；命令栏最低，数据面较高，图表最高，各区域之间保持可区分层级。
 * 失败语义：常量不可变，不解析资源，不依赖游戏、locale 或运行时快照。
 */
package org.sectorbourse.ui;

/** 工作台运行时与离屏预览共享的面板透明度预算。 */
public final class TradingWorkstationSurfaceV1 {
  public static final float HEADER_NAVIGATION = 0.92f;
  public static final float HEADER_TIME = 0.94f;
  public static final float HEADER_ACCOUNT = 0.95f;
  public static final float HEADER_CLOSE = 0.96f;
  public static final float INFO_STRIP = 0.94f;
  public static final float MARKET = 0.955f;
  public static final float TICKET = 0.975f;
  public static final float CHART = 0.98f;
  public static final float OVERLAY = 0.99f;
  public static final float HEADER_GRADIENT_TOP_FACTOR = 0.94f;
  public static final float PANEL_LOW_ALPHA_TOP_FACTOR = 0.95f;
  public static final float PANEL_TOP_FACTOR = 0.99f;
  public static final float PANEL_BOTTOM_FACTOR = 1.0f;
  public static final float HEADER_STATUS_BED = 0.35f;

  /** 返回圆角玻璃命令栏段顶部（透明度最低）的有效 alpha。 */
  public static float headerTopAlpha(float surfaceAlpha) {
    return surfaceAlpha * HEADER_GRADIENT_TOP_FACTOR;
  }

  /** 返回面板顶部（最坏对比度取样点）的有效 alpha。 */
  public static float panelTopAlpha(float surfaceAlpha) {
    float factor = surfaceAlpha < 0.90f ? PANEL_LOW_ALPHA_TOP_FACTOR : PANEL_TOP_FACTOR;
    return surfaceAlpha * factor;
  }

  private TradingWorkstationSurfaceV1() {}
}
