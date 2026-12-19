/*
 * 职责：提供所有交易终端弹窗共用的中性深色、边框和强调色。
 * 边界：只定义不透明 ARGB 色值，不包含布局、输入、动画或游戏 API。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

/** 交易平台式弹窗共享色板。 */
public final class TradingModalPaletteV1 {
  // 数据弹窗优先保证长文本和输入值可读；透明只保留为轻微层次提示。
  public static final int SURFACE = 0xdc0d1526;
  public static final int SURFACE_ALTERNATE = 0xe6121d32;
  public static final int FIELD = 0xf21a2942;
  public static final int BORDER = 0xee58b7ff;
  public static final int ACCENT = 0xff73c8ff;
  public static final int TEXT = 0xffedf4ff;
  public static final int MUTED_TEXT = 0xff9caecc;

  private TradingModalPaletteV1() {}
}
