/*
 * 职责：集中声明终端逻辑尺寸、表格行高、列宽、命中目标和文本膨胀上限。
 * 边界：这些是纯布局常量，不随屏幕物理像素、locale 或业务状态变化。
 */
package org.sectorbourse.ui;

/** 供渲染器消费的纯逻辑布局约束。 */
public final class UiLayoutSpec {
  /** 全局命令栏固定高度。 */
  public static final int COMMAND_BAR_HEIGHT = 48;

  /** 底部状态栏固定高度。 */
  public static final int STATUS_BAR_HEIGHT = 24;

  /** 标准导航轨道宽度。 */
  public static final int NAV_RAIL_WIDTH = 56;

  /** 固定表头高度。 */
  public static final int TABLE_HEADER_HEIGHT = 28;

  /** 标准数据行高度。 */
  public static final int ROW_HEIGHT = 28;

  /** 紧凑模式数据行高度。 */
  public static final int COMPACT_ROW_HEIGHT = 24;

  /** 宽屏舒适模式数据行高度。 */
  public static final int COMFORTABLE_ROW_HEIGHT = 32;

  /** 支持的最小逻辑终端宽度。 */
  public static final int MIN_TERMINAL_WIDTH = 1180;

  /** 支持的最小逻辑终端高度。 */
  public static final int MIN_TERMINAL_HEIGHT = 680;

  /** 带外框终端的最大逻辑宽度。 */
  public static final int MAX_TERMINAL_WIDTH = 2240;

  /** 带外框终端的最大逻辑高度。 */
  public static final int MAX_TERMINAL_HEIGHT = 1320;

  /** 表格列最小逻辑宽度。 */
  public static final int MIN_COLUMN_WIDTH = 32;

  /** 表格列最大逻辑宽度。 */
  public static final int MAX_COLUMN_WIDTH = 640;

  /** 文本按钮最小逻辑宽度。 */
  public static final int MIN_BUTTON_WIDTH = 88;

  /** 主操作按钮偏好宽度。 */
  public static final int PRIMARY_BUTTON_WIDTH = 120;

  /** 指针和键盘命中目标最小值。 */
  public static final int MIN_HIT_TARGET = 24;

  /** 辅助文字最小字号。 */
  public static final int MIN_FONT_SIZE = 10;

  /** 正文字体最小字号。 */
  public static final int MIN_BODY_FONT_SIZE = 12;

  /** 组件允许的最大圆角。 */
  public static final int MAX_CORNER_RADIUS = 4;

  /** 翻译文本布局膨胀预算百分比。 */
  public static final int TEXT_EXPANSION_PERCENT = 160;

  /** 标准布局网格间隔。 */
  public static final int GRID_GAP = 8;

  private UiLayoutSpec() {}
}
