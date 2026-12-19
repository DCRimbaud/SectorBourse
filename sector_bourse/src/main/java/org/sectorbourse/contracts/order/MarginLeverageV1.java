// 逐单股票保证金杠杆值对象，以半倍为最小步进并统一派生初始、维持、预警与强平保证金率。
// 合法范围为 1.0x 到 5.0x；默认 2.0x 保持旧档语义，现金与不支持杠杆的路径固定使用 1.0x。

package org.sectorbourse.contracts.order;

/**
 * 不可变的逐单股票保证金杠杆。
 *
 * <p>数值以半倍单位保存，避免浮点误差。例如 {@code halfUnits=2} 表示 1.0x， {@code halfUnits=4} 表示 2.0x，硬上限为
 * 5.0x。风险率由同一实现派生，UI 不得自行计算。
 */
public final class MarginLeverageV1 implements Comparable<MarginLeverageV1> {
  /** 每个整倍杠杆包含的半倍单位数。 */
  public static final int HALF_UNITS_PER_TURN = 2;

  /** 最小杠杆 1.0x。 */
  public static final int MIN_HALF_UNITS = 2;

  /** 兼容旧档的默认保证金杠杆 2.0x。 */
  public static final int DEFAULT_HALF_UNITS = 4;

  /** 硬上限 5.0x；玩家配置只能在硬上限内进一步收紧。 */
  public static final int MAX_HALF_UNITS = 10;

  /** 维持保证金占初始保证金的比例，单位百分点。 */
  private static final int MAINTENANCE_PERCENT = 60;

  /** 预警保证金占初始保证金的比例，单位百分点。 */
  private static final int WARNING_PERCENT = 70;

  /** 强硬平保证金占初始保证金的比例，单位百分点。 */
  private static final int LIQUIDATION_PERCENT = 46;

  /** 强平后目标保证金占初始保证金的比例，单位百分点。 */
  private static final int LIQUIDATION_TARGET_PERCENT = 80;

  /** 半倍规范值。 */
  private final int halfUnits;

  private MarginLeverageV1(int halfUnits) {
    this.halfUnits = halfUnits;
  }

  /**
   * 从半倍规范值创建杠杆。
   *
   * @param halfUnits 2 到 10 的半倍值
   * @return 不可变杠杆
   * @throws IllegalArgumentException 如果超出 1.0x 到 5.0x
   */
  public static MarginLeverageV1 ofHalfUnits(int halfUnits) {
    if (halfUnits < MIN_HALF_UNITS || halfUnits > MAX_HALF_UNITS) {
      throw new IllegalArgumentException("margin leverage half-units must be in [2, 10]");
    }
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

  /**
   * 从不超过硬上限的玩家最大杠杆夹取当前选择。
   *
   * @param selectedHalfUnits 当前选择
   * @param configuredMaximumHalfUnits 配置最大杠杆
   * @return 夹取后的合法杠杆
   */
  public static MarginLeverageV1 clampToMaximum(
      int selectedHalfUnits, int configuredMaximumHalfUnits) {
    int maximum = Math.max(MIN_HALF_UNITS, Math.min(MAX_HALF_UNITS, configuredMaximumHalfUnits));
    int selected = Math.max(MIN_HALF_UNITS, Math.min(maximum, selectedHalfUnits));
    return ofHalfUnits(selected);
  }

  /** 返回半倍规范值。 */
  public int halfUnits() {
    return halfUnits;
  }

  /** 返回初始保证金 ppm，向上取整。 */
  public long initialMarginPpm() {
    return divideCeiling(2_000_000L, halfUnits);
  }

  /** 返回维持保证金 ppm。 */
  public long maintenanceMarginPpm() {
    return percentageOf(initialMarginPpm(), MAINTENANCE_PERCENT);
  }

  /** 返回预警保证金 ppm。 */
  public long warningMarginPpm() {
    return percentageOf(initialMarginPpm(), WARNING_PERCENT);
  }

  /** 返回强硬平保证金 ppm。 */
  public long liquidationMarginPpm() {
    return percentageOf(initialMarginPpm(), LIQUIDATION_PERCENT);
  }

  /** 返回强平后目标保证金 ppm。 */
  public long liquidationTargetMarginPpm() {
    return percentageOf(initialMarginPpm(), LIQUIDATION_TARGET_PERCENT);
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

  private static long percentageOf(long value, int percent) {
    return Math.floorDiv(Math.multiplyExact(value, percent), 100L);
  }

  private static long divideCeiling(long numerator, long denominator) {
    return Math.floorDiv(Math.addExact(numerator, denominator - 1L), denominator);
  }
}
