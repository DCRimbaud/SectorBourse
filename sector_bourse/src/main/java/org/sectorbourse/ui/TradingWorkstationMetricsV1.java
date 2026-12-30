/*
 * 职责：集中定义 1920×1080 母版的固定间距、行高、表单列宽和数字步进控件尺寸。
 * 边界：只提供结构化数值约束，不读取配置或业务状态，不替代 UiTheme token。
 * 不变量：所有间距和控件高度落在 4px 网格上；运行时不按分辨率切换紧凑尺寸。
 */
package org.sectorbourse.ui;

/** 保留控件与预览共用的固定视觉节奏。 */
public final class TradingWorkstationMetricsV1 {
  /** 所有间距与尺寸的固定步进。 */
  public static final int GRID = 4;

  /** 控件内部微间距。 */
  public static final int SPACE_IN_CONTROL = 4;

  /** 同组控件间距。 */
  public static final int SPACE_IN_GROUP = 8;

  /** 组间间距。 */
  public static final int SPACE_BETWEEN_GROUPS = 12;

  /** 页面与面板正文边距。 */
  public static final int PAGE_INSET = 16;

  /** 紧凑工具控件高度。 */
  public static final int CONTROL_HEIGHT = 28;

  /** 主操作控件高度。 */
  public static final int PRIMARY_CONTROL_HEIGHT = 36;

  /** 表头行高。 */
  public static final int TABLE_HEADER_HEIGHT = 28;

  /** 普通数据行高。 */
  public static final int TABLE_ROW_HEIGHT = 32;

  /** 交易表单普通标签列宽。 */
  public static final int FORM_LABEL_WIDTH = 48;

  /** 钱包和退出计划较长标签列宽。 */
  public static final int FORM_LONG_LABEL_WIDTH = 72;

  /** 模态面板中英文长标签列宽；容纳简明英文与完整中文标签而不换行。 */
  public static final int FORM_WIDE_LABEL_WIDTH = 104;

  /** 数量加减步进按钮宽度。 */
  public static final int STEP_BUTTON_WIDTH = 28;

  /** 行内数值输入框最小宽度。 */
  public static final int INPUT_MIN_WIDTH = 64;

  /** 主操作按钮最小宽度。 */
  public static final int PRIMARY_BUTTON_MIN_WIDTH = 96;

  private TradingWorkstationMetricsV1() {}

  /** 将数值吸附到固定 4px 步进；零保持为零。 */
  public static int snap(int value) {
    if (value <= 0) {
      return 0;
    }
    return Math.max(GRID, Math.round(value / (float) GRID) * GRID);
  }
}
