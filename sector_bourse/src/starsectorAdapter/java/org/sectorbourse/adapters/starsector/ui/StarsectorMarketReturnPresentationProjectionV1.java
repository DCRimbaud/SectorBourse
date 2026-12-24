/*
 * 职责：承载 ABI148 已计算的收益展示状态与只读 ViewV1 容器。
 * 边界：不再发起 ABI74 调用，也不在 Java 重算参考价、涨跌 ppm 或语义色。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;

/** ABI148 收益展示结果的纯展示容器。 */
final class StarsectorMarketReturnPresentationProjectionV1 {
  private StarsectorMarketReturnPresentationProjectionV1() {}

  /** 收益证据状态；值名与 ABI148 返回一致。 */
  enum StatusV1 {
    AVAILABLE,
    INSUFFICIENT_HISTORY,
    HISTORY_UNAVAILABLE
  }

  /** Rust 已经计算完成的不可变收益展示投影。 */
  static final class ViewV1 {
    private final long displayPriceRaw;
    private final long referencePriceRaw;
    private final StatusV1 status;
    private final long changePpm;

    private ViewV1(long displayPriceRaw, long referencePriceRaw, StatusV1 status, long changePpm) {
      if (displayPriceRaw <= 0L) {
        throw new IllegalStateException("displayPriceRaw must be positive");
      }
      this.displayPriceRaw = displayPriceRaw;
      this.referencePriceRaw = referencePriceRaw;
      this.status = Objects.requireNonNull(status, "status");
      this.changePpm = changePpm;
      if (status == StatusV1.AVAILABLE && referencePriceRaw <= 0L) {
        throw new IllegalStateException("available return requires a positive reference");
      }
    }

    static ViewV1 available(long displayPriceRaw, long referencePriceRaw, long changePpm) {
      return new ViewV1(displayPriceRaw, referencePriceRaw, StatusV1.AVAILABLE, changePpm);
    }

    static ViewV1 unavailable(long displayPriceRaw, StatusV1 status) {
      if (status == StatusV1.AVAILABLE) {
        throw new IllegalStateException("available return requires numeric evidence");
      }
      return new ViewV1(displayPriceRaw, Long.MIN_VALUE, status, Long.MIN_VALUE);
    }

    long displayPriceRaw() {
      return displayPriceRaw;
    }

    long referencePriceRaw() {
      return referencePriceRaw;
    }

    StatusV1 status() {
      return status;
    }

    boolean available() {
      return status == StatusV1.AVAILABLE;
    }

    /** 返回 Rust 已计算并随响应缓存的整数 ppm，缺失证据时拒绝读取。 */
    long changePpm() {
      if (!available()) {
        throw new IllegalStateException("period return evidence is unavailable");
      }
      return changePpm;
    }
  }
}
