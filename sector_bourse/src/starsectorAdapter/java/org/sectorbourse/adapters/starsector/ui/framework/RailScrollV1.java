/*
 * 职责：声明左侧轨道当前可见行窗口、总行数与滚动回调的不可变契约。
 * 边界：只描述滚动几何和请求，不读取业务数据、不直接修改会话；真实行列切片由调用方完成。
 * 不变量：可见窗口始终位于总行数范围内；越界偏移在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.function.IntConsumer;

/** 共享左侧轨道滚动窗口，供公司和行情轨道共同复用。 */
public final class RailScrollV1 {
  private final int firstVisibleRow;
  private final int visibleRowCount;
  private final int totalRowCount;
  private final IntConsumer scrollByRows;

  /** 创建当前可见窗口；窗口之外的行由回调按有符号行数滚动。 */
  public RailScrollV1(
      int firstVisibleRow,
      int visibleRowCount,
      int totalRowCount,
      IntConsumer scrollByRows) {
    if (firstVisibleRow < 0 || visibleRowCount < 0 || totalRowCount < 0) {
      throw new IllegalArgumentException("rail scroll counts must be non-negative");
    }
    if (visibleRowCount > totalRowCount) {
      throw new IllegalArgumentException("visible row count exceeds total row count");
    }
    if (firstVisibleRow > totalRowCount - visibleRowCount) {
      throw new IllegalArgumentException("rail scroll window exceeds total row count");
    }
    this.firstVisibleRow = firstVisibleRow;
    this.visibleRowCount = visibleRowCount;
    this.totalRowCount = totalRowCount;
    this.scrollByRows = Objects.requireNonNull(scrollByRows, "scrollByRows");
  }

  public int firstVisibleRow() {
    return firstVisibleRow;
  }

  public int visibleRowCount() {
    return visibleRowCount;
  }

  public int totalRowCount() {
    return totalRowCount;
  }

  /** 是否还有窗口外的行可以滚动。 */
  public boolean scrollable() {
    return visibleRowCount > 0 && totalRowCount > visibleRowCount;
  }

  /** 仅在有方向性可滚动空间时请求调用方更新窗口，避免边界空转刷新。 */
  public void scrollByRows(int deltaRows) {
    if (deltaRows == 0 || !scrollable()) {
      return;
    }
    if (deltaRows < 0 && firstVisibleRow <= 0) {
      return;
    }
    if (deltaRows > 0 && firstVisibleRow + visibleRowCount >= totalRowCount) {
      return;
    }
    scrollByRows.accept(deltaRows);
  }

  /** 归一化后的滚动条滑块比例；调用方用同一契约绘制可见滚动条。 */
  public float visibleFraction() {
    return totalRowCount <= 0
        ? 1f
        : Math.max(0f, Math.min(1f, visibleRowCount / (float) totalRowCount));
  }

  /** 当前首行在可滚动余量中的比例，范围 0..1。 */
  public float scrollFraction() {
    int maximum = totalRowCount - visibleRowCount;
    return maximum <= 0 ? 0f : Math.max(0f, Math.min(1f, firstVisibleRow / (float) maximum));
  }
}
