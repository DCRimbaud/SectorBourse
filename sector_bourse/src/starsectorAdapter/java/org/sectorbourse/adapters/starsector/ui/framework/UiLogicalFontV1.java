/*
 * 职责：把共享 retained 文本的字体键解析成运行时与预览一致的逻辑字号和字重。
 * 边界：不加载字体资源、不持有 GL/AWT 对象；只把字体键 token 映射为不可变规格。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Locale;
import java.util.Objects;

/** 运行时 GL 文本与 Java2D 预览共享的逻辑字体规格。 */
public final class UiLogicalFontV1 {
  /** Java logical font 族；各平台由 JDK 负责 CJK 回退。 */
  public static final String FAMILY = "Dialog";

  private UiLogicalFontV1() {}

  /** 解析 fontKey，例如 {@code default}、{@code insignia15LTaa} 或含 bold 的键。 */
  public static SpecV1 resolve(String fontKey) {
    String normalized = fontKey == null ? "" : fontKey.trim().toLowerCase(Locale.ROOT);
    int size = defaultSize(normalized);
    return new SpecV1(size, normalized.contains("bold"));
  }

  private static int defaultSize(String normalized) {
    if ("default".equals(normalized)) {
      return Math.max(8, UiTheme.defaults().typography().bodySize());
    }
    int first = -1;
    int last = -1;
    for (int index = 0; index < normalized.length(); index++) {
      if (Character.isDigit(normalized.charAt(index))) {
        if (first < 0) {
          first = index;
        }
        last = index;
      } else if (first >= 0) {
        break;
      }
    }
    if (first < 0) {
      return 12;
    }
    try {
      return Math.max(8, Math.min(28, Integer.parseInt(normalized.substring(first, last + 1))));
    } catch (NumberFormatException ignored) {
      return 12;
    }
  }

  /** 不可变逻辑字体规格；pixelSize 为逻辑像素，bold 决定字重。 */
  public static final class SpecV1 {
    private final int pixelSize;
    private final boolean bold;

    private SpecV1(int pixelSize, boolean bold) {
      this.pixelSize = pixelSize;
      this.bold = bold;
    }

    public int pixelSize() {
      return pixelSize;
    }

    public boolean bold() {
      return bold;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof SpecV1)) {
        return false;
      }
      SpecV1 that = (SpecV1) other;
      return pixelSize == that.pixelSize && bold == that.bold;
    }

    @Override
    public int hashCode() {
      return Objects.hash(Integer.valueOf(pixelSize), Boolean.valueOf(bold));
    }
  }
}
