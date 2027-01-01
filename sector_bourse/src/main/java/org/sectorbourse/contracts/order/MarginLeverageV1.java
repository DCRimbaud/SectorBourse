/*
 * 职责：承载逐单股票保证金杠杆半倍规范值。
 * 边界：只做不可变值对象存储与展示文本映射，不计算保证金率、夹取策略或风险阈值。
 */

package org.sectorbourse.contracts.order;

/**
 * 不可变的逐单股票保证金杠杆。
 *
 * <p>数值以半倍单位保存。例如 {@code halfUnits=2} 表示 1.0x，{@code halfUnits=4} 表示 2.0x， 默认配置上限为 5.0x，硬上限为 10.0x。
 */
public final class MarginLeverageV1 implements Comparable<MarginLeverageV1> {
  /** 每个整倍杠杆包含的半倍单位数。 */
  public static final int HALF_UNITS_PER_TURN = 2;

  /** 最小杠杆 1.0x。 */
  public static final int MIN_HALF_UNITS = 2;

  /** 兼容旧档的默认保证金杠杆 2.0x。 */
  public static final int DEFAULT_HALF_UNITS = 4;

  /**
   * 新安装配置默认允许的最大杠杆 5.0x。
   *
   * <p>这与单笔订单兼容默认值 {@link #DEFAULT_HALF_UNITS}=2.0x 不同：前者决定玩家可通过 LunaLib
   * 选择的上限，后者只是尚未调整逐单杠杆时的旧档兼容标记，不能因默认上限提高而悄悄改写旧订单。
   */
  public static final int DEFAULT_MAXIMUM_HALF_UNITS = 10;

  /** 硬上限 10.0x；玩家配置只能在硬上限内进一步收紧。 */
  public static final int MAX_HALF_UNITS = 20;

  /** 半倍规范值。 */
  private final int halfUnits;

  private MarginLeverageV1(int halfUnits) {
    this.halfUnits = halfUnits;
  }

  /**
   * 承载半倍规范值杠杆。
   *
   * @param halfUnits 2 到 20 的半倍值
   * @return 不可变杠杆 DTO
   */
  public static MarginLeverageV1 ofHalfUnits(int halfUnits) {
    return new MarginLeverageV1(halfUnits);
  }

  /** 返回兼容旧档的 2.0x。 */
  public static MarginLeverageV1 defaults() {
    return new MarginLeverageV1(DEFAULT_HALF_UNITS);
  }

  /** 返回现金与无杠杆路径使用的 1.0x。 */
  public static MarginLeverageV1 cash() {
    return new MarginLeverageV1(MIN_HALF_UNITS);
  }

  /** 返回半倍规范值。 */
  public int halfUnits() {
    return halfUnits;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的稳定顺序。
   *
   * @param other 另一杠杆
   * @return 按半倍值比较
   */
  @Override
  public int compareTo(MarginLeverageV1 other) {
    return Integer.compare(halfUnits, other.halfUnits);
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof MarginLeverageV1 && halfUnits == ((MarginLeverageV1) other).halfUnits);
  }

  @Override
  public int hashCode() {
    return Integer.hashCode(halfUnits);
  }

  @Override
  public String toString() {
    int tenths = halfUnits * 5;
    return tenths % 10 == 0
        ? Integer.toString(tenths / 10) + "x"
        : Integer.toString(tenths / 10) + "." + Integer.toString(tenths % 10) + "x";
  }
}
