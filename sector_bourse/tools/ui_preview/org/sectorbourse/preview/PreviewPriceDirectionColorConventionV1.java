/*
 * 职责：为离线 Java2D 预览提供独立的配色约定解析 oracle。
 * 边界：仅存在于预览工具，不进入生产 JAR；生产配置必须调用 Rust ABI62。
 */
package org.sectorbourse.preview;

import java.util.Locale;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

/** 离线预览专用配色约定解析器。 */
final class PreviewPriceDirectionColorConventionV1 {
  private PreviewPriceDirectionColorConventionV1() {}

  static PriceDirectionColorConvention fromSetting(String value) {
    if (value == null) {
      return PriceDirectionColorConvention.INTERNATIONAL;
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    if (normalized.isEmpty() || "auto".equals(normalized)) {
      return PriceDirectionColorConvention.AUTO;
    }
    if ("chinese".equals(normalized)
        || "red-up-green-down".equals(normalized)
        || "redupgreendown".equals(normalized)) {
      return PriceDirectionColorConvention.CHINESE;
    }
    return PriceDirectionColorConvention.INTERNATIONAL;
  }
}
