/*
 * 职责：为离线 Java2D 预览提供独立的信用点格式 oracle。
 * 边界：仅存在于预览工具，不进入生产 JAR；生产 UI 必须调用 Rust ABI63。
 */
package org.sectorbourse.preview;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 离线预览专用信用点格式化器。 */
final class PreviewCreditAmountFormatterV1 {
  private static final BigDecimal THOUSAND = BigDecimal.valueOf(1_000L);
  private static final BigDecimal[] UNIT_THRESHOLDS = {
    BigDecimal.ONE,
    THOUSAND,
    THOUSAND.multiply(THOUSAND),
    THOUSAND.multiply(THOUSAND).multiply(THOUSAND),
    THOUSAND.multiply(THOUSAND).multiply(THOUSAND).multiply(THOUSAND)
  };
  private static final String[] UNIT_SUFFIXES = {"", "K", "M", "B", "T"};

  private final boolean abbreviateLargeAmounts;

  PreviewCreditAmountFormatterV1(boolean abbreviateLargeAmounts) {
    this.abbreviateLargeAmounts = abbreviateLargeAmounts;
  }

  String compactCredits(long minorUnits) {
    return compactMinorUnits(minorUnits) + " cr";
  }

  private String compactMinorUnits(long minorUnits) {
    BigDecimal exact = BigDecimal.valueOf(minorUnits, 4);
    if (!abbreviateLargeAmounts) {
      return exact.setScale(4, RoundingMode.UNNECESSARY).toPlainString();
    }
    BigDecimal magnitude = exact.abs();
    int unitIndex = 0;
    for (int index = 1; index < UNIT_THRESHOLDS.length; index++) {
      if (magnitude.compareTo(UNIT_THRESHOLDS[index]) >= 0) {
        unitIndex = index;
      }
    }
    if (unitIndex == 0) {
      return exact.setScale(4, RoundingMode.UNNECESSARY).toPlainString();
    }
    while (true) {
      BigDecimal scaled = exact.movePointLeft(unitIndex * 3).setScale(2, RoundingMode.HALF_UP);
      if (scaled.abs().compareTo(THOUSAND) < 0 || unitIndex == UNIT_SUFFIXES.length - 1) {
        return scaled.toPlainString() + UNIT_SUFFIXES[unitIndex];
      }
      unitIndex++;
    }
  }
}
