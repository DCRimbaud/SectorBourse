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

  // 游戏默认 BMFont 的名义行盒为 17px，而中文字形最高到 18px；共享逻辑行高必须按 18/15
  // 随字号等比放大并向上取整，才能让实机位图字体和预览字体使用同一套垂直布局预算。
  private static final float VISUAL_LINE_HEIGHT_PER_PIXEL = 18f / 15f;

  private UiLogicalFontV1() {}

  /** 解析 fontKey，例如 {@code default}、{@code insignia15LTaa} 或含 bold 的键。 */
  public static SpecV1 resolve(String fontKey) {
    String normalized = fontKey == null ? "" : fontKey.trim().toLowerCase(Locale.ROOT);
    int size = defaultSize(normalized);
    return new SpecV1(size, normalized.contains("bold"));
  }

  /**
   * 返回指定字体键所需的最小逻辑视觉行高。
   *
   * <p>该值用于跨实机 BMFont 与 Java2D 预览统一布局预算：只包住真实字形带，不包含平台字体 的额外行距。调用方若要更大的行间距，应通过 {@link
   * UiTextStyle#lineGap(int)} 或更高的 {@link UiTextStyle#lineHeight()} 表达，不能依赖后端各自补足。
   */
  public static int visualLineHeight(String fontKey) {
    SpecV1 spec = resolve(fontKey);
    return Math.max(1, (int) Math.ceil(spec.pixelSize() * VISUAL_LINE_HEIGHT_PER_PIXEL));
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
