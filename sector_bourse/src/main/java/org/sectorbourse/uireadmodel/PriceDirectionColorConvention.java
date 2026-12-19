/*
 * 职责：解析玩家涨跌配色配置并保留 AUTO 区域默认语义。
 * 边界：颜色约定不改变数值正负、箭头、排序、风险或业务哈希。
 */
package org.sectorbourse.uireadmodel;

/**
 * 玩家可见的涨跌方向配色约定。
 *
 * <p>{@link #AUTO} 跟随已解析 UI 区域：英文使用绿涨红跌，简体中文使用红涨绿跌。显式值只覆盖颜色，不改变正负号、箭头、文字、排序或风险结果。
 */
public enum PriceDirectionColorConvention {
  /** 根据已解析 UI 区域自动选择。 */
  AUTO,

  /** 绿涨红跌。 */
  INTERNATIONAL,

  /** 红涨绿跌。 */
  CHINESE
}
