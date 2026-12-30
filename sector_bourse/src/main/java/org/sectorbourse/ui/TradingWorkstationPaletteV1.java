/*
 * 职责：提供运行时和离屏预览共享的 ARGB 工作台色板。
 * 边界：只定义颜色，不定义布局、透明度、业务状态或字体。
 * 失败语义：常量不可变，不解析资源，不依赖 locale、游戏 API 或主题加载状态。
 */
package org.sectorbourse.ui;

/** 白色轨道交易工作站共享色板：冷白面板、深蓝结构、冰蓝选中与清晰方向色。 */
public final class TradingWorkstationPaletteV1 {
  public static final int BACKGROUND = 0xffedf3f8;
  public static final int HEADER = 0xfff8fbfe;
  public static final int NAV = 0xffedf4f9;
  public static final int PANEL = 0xfff7fafd;
  public static final int PANEL_ALTERNATE = 0xffeaf2f8;
  public static final int CHART = 0xffffffff;
  public static final int EDGE = 0xff557087;
  public static final int GRID = 0xffd5e1eb;
  public static final int TEXT = 0xff102030;
  public static final int MUTED_TEXT = 0xff415a70;
  public static final int ACCENT = 0xff125d86;
  public static final int INFO = 0xff0f617e;
  // 方向文字色在白色装甲面上保持 4.5:1 对比度；热力图实块由 UiTheme 按同一语义 token
  // 派生出更明亮的离散档位，既不复制语言规则，也不让深色文字色直接压暗大面积色块。
  public static final int POSITIVE = 0xff146b46;
  public static final int NEGATIVE = 0xffa63735;
  public static final int WARNING = 0xff7d4304;
  public static final int CHART_WARM = 0xffb45309;
  public static final int CHART_MA5 = 0xffb45309;
  public static final int CHART_MA10 = 0xff2563eb;
  public static final int CHART_MA20 = 0xff7c3aed;

  /** 白色轨道工作站外壳：深海军蓝结构底、冷白复合装甲与克制的冰蓝迎光边。 */
  public static final int SHELL_CHASSIS = 0xff091725;

  public static final int SHELL_STRUCTURE_EDGE = 0xff223b54;
  public static final int SHELL_EDGE_LIGHT = 0xff72bfd8;
  public static final int SHELL_EDGE_GLOW = 0x3858c6e7;
  public static final int ARMOR_RIM = 0xffdbe7f0;
  public static final int ARMOR_HIGHLIGHT = 0xffffffff;
  public static final int ARMOR_SHADE = 0xff89a2b8;
  public static final int ARMOR_LIGHT = 0xff58c6e7;
  public static final int ARMOR_LIGHT_HALO_OUTER = 0x2058c6e7;
  public static final int ARMOR_LIGHT_HALO_INNER = 0x6658c6e7;
  public static final int HEADER_CARD = 0xffeef5fb;

  private TradingWorkstationPaletteV1() {}
}
