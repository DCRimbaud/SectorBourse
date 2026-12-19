/*
 * 职责：提供运行时和离屏预览共享的 ARGB 工作台色板。
 * 边界：只定义颜色，不定义布局、透明度、业务状态或字体。
 * 失败语义：常量不可变，不解析资源，不依赖 locale、游戏 API 或主题加载状态。
 */
package org.sectorbourse.ui;

/** 浅色交易终端工作台共享色板：白底、浅灰分隔、深色文字、蓝色选中。 */
public final class TradingWorkstationPaletteV1 {
  public static final int BACKGROUND = 0xfff3f4f6;
  public static final int HEADER = 0xffffffff;
  public static final int NAV = 0xfff7f8fa;
  public static final int PANEL = 0xffffffff;
  public static final int PANEL_ALTERNATE = 0xfff7f8fa;
  public static final int CHART = 0xffffffff;
  public static final int EDGE = 0xff6b7280;
  public static final int GRID = 0xffe5e7eb;
  public static final int TEXT = 0xff1f2329;
  public static final int MUTED_TEXT = 0xff4b5563;
  public static final int ACCENT = 0xff1d4ed8;
  public static final int INFO = 0xff0a5cb0;
  public static final int POSITIVE = 0xff0a6b48;
  public static final int NEGATIVE = 0xffc0261c;
  public static final int WARNING = 0xff9a4a06;

  private TradingWorkstationPaletteV1() {}
}
