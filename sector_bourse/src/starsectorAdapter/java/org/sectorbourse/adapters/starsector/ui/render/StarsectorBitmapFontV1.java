/*
 * 职责：读取游戏自带 BMFont 度量与图集，测量文本宽度并逐字形提交渲染。
 * 输入/输出：字体键和单行文本输出像素宽度、字形绘制区域；资源在首次使用时缓存。
 * 不变量：代理对按完整码点查找；缺字使用问号或空推进；纹理不可用时整个字体禁用。
 * 边界：不创建 Label/Tooltip、不执行本地化、不拥有布局、输入或业务状态。
 * 失败语义：FNT、图集或 Sprite 无法加载时返回 null；渲染路径跳过文本，不让异常逃回主循环。
 * 资源缓存：字体度量按路径进程级复用，不保存战役对象；失败诊断去重属于当前 Campaign。
 * 热路径：字形查询使用一次构建的 primitive 码点开放寻址表，绘制按行批量提交 ARGB 字形。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.graphics.SpriteAPI;
import java.awt.Color;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLogicalFontV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;

/** 游戏自带位图字体的只读度量与绘制适配器。 */
public final class StarsectorBitmapFontV1 {
  private static final Logger LOG = Logger.getLogger(StarsectorBitmapFontV1.class);
  private static final Map<String, StarsectorBitmapFontV1> CACHE =
      new HashMap<String, StarsectorBitmapFontV1>();
  private static final Map<String, Boolean> FAILED = new HashMap<String, Boolean>();
  private static final String DEFAULT_FONT_KEY = "default";
  private static final String FALLBACK_DEFAULT_FONT_PATH = "graphics/fonts/insignia15LTaa.fnt";
  private static final ThreadLocal<ResolutionCacheV1> RESOLUTION_CACHE =
      ThreadLocal.withInitial(ResolutionCacheV1::new);

  private final String fontPath;
  private final String texturePath;
  private final int scaleWidth;
  private final int scaleHeight;
  private final int fontLineHeight;
  private final float renderScale;
  private final int[] glyphCodePoints;
  private final GlyphV1[] glyphBySlot;
  private final int glyphSlotMask;
  private final GlyphV1 fallbackGlyph;
  // 只在战役 UI 主线程顺序读取字形；复用批处理暂存区避免每个文本行都分配新数组。
  private float[] regionScratch = new float[128];

  private StarsectorBitmapFontV1(
      String fontPath,
      String texturePath,
      int scaleWidth,
      int scaleHeight,
      int fontLineHeight,
      float renderScale,
      Map<Integer, GlyphV1> glyphs) {
    this.fontPath = fontPath;
    this.texturePath = texturePath;
    this.scaleWidth = scaleWidth;
    this.scaleHeight = scaleHeight;
    // FNT 的 lineHeight 只是名义行盒；中文字形 yoffset+height 可能多出 1px，
    // 用实际最大字形底边参与垂直居中，避免上下边缘被紧贴的绘制矩形裁掉。
    int visualLineHeight = fontLineHeight;
    for (GlyphV1 glyph : glyphs.values()) {
      visualLineHeight = Math.max(visualLineHeight, glyph.yoffset + glyph.height);
    }
    this.fontLineHeight = Math.max(fontLineHeight, visualLineHeight);
    this.renderScale = renderScale;
    // 开放寻址表按字形数保持半满以内，热路径查询只读 primitive 码点数组，避免 Integer 装箱。
    int capacity = glyphTableCapacity(glyphs.size());
    glyphSlotMask = capacity - 1;
    glyphCodePoints = new int[capacity];
    Arrays.fill(glyphCodePoints, -1);
    glyphBySlot = new GlyphV1[capacity];
    for (Map.Entry<Integer, GlyphV1> entry : glyphs.entrySet()) {
      int codePoint = entry.getKey().intValue();
      int slot = glyphSlot(codePoint, glyphSlotMask);
      while (glyphCodePoints[slot] != -1 && glyphCodePoints[slot] != codePoint) {
        slot = (slot + 1) & glyphSlotMask;
      }
      glyphCodePoints[slot] = codePoint;
      glyphBySlot[slot] = entry.getValue();
    }
    fallbackGlyph = findGlyph('?');
  }

  /** 预加载字体，供页面构建阶段集中完成磁盘读取。 */
  public static boolean prepare(String fontKey) {
    return load(fontKey) != null;
  }

  /** 返回缓存的字体；失败键不会在每个绘制帧重复尝试。 */
  public static StarsectorBitmapFontV1 load(String fontKey) {
    String requested = requireFontKey(fontKey);
    StarsectorBitmapFontV1 cached = CACHE.get(requested);
    if (cached != null) {
      return cached;
    }
    if (FAILED.containsKey(requested)) {
      return null;
    }
    try {
      String normalized = normalizeFontKey(requested);
      String fontPath =
          normalized.indexOf('/') >= 0 ? normalized : "graphics/fonts/" + normalized + ".fnt";
      int targetPixelSize =
          isLogicalDefaultAlias(requested)
              ? Math.max(1, UiLogicalFontV1.resolve(requested).pixelSize())
              : 0;
      StarsectorBitmapFontV1 loaded = parse(fontPath, targetPixelSize);
      CACHE.put(requested, loaded);
      return loaded;
    } catch (IOException | RuntimeException | LinkageError failure) {
      FAILED.put(requested, Boolean.TRUE);
      if (claimLoadFailureLog()) {
        LOG.warn("[SXB][UI] bitmap font unavailable: " + requested, failure);
      }
      return null;
    }
  }

  private static boolean claimLoadFailureLog() {
    StarsectorCampaignDiagnosticsV1 diagnostics =
        SectorBourseModPlugin.currentCampaignDiagnostics();
    return diagnostics == null || diagnostics.claimDiagnosticOnce("ui.font.load.failure");
  }

  /**
   * 按实际文本选择字形完整的字体；拉丁字体缺字时退回游戏默认 CJK 字库。
   *
   * <p>度量与绘制必须共用这个入口，否则缺字的问号替换宽度会与最终字形不一致。
   */
  public static StarsectorBitmapFontV1 loadForText(String fontKey, String text) {
    String requested = requireFontKey(fontKey);
    if (text == null) {
      return resolveTextFont(requested, null);
    }
    return RESOLUTION_CACHE.get().resolve(requested, text);
  }

  private static StarsectorBitmapFontV1 resolveTextFont(String requested, String text) {
    StarsectorBitmapFontV1 preferred = load(requested);
    if (preferred != null && preferred.supportsText(text)) {
      return preferred;
    }
    if (!DEFAULT_FONT_KEY.equals(requested)) {
      StarsectorBitmapFontV1 fallback = load(DEFAULT_FONT_KEY);
      if (fallback != null && fallback.supportsText(text)) {
        return fallback;
      }
    }
    return preferred;
  }

  private static final class ResolutionCacheV1 {
    // 每个 UI 线程只保留固定槽位，减少文本重复字形覆盖判断且不随文本种类增长。
    private static final int SIZE = 64;
    private final String[] fontKeys = new String[SIZE];
    private final String[] texts = new String[SIZE];
    private final StarsectorBitmapFontV1[] fonts = new StarsectorBitmapFontV1[SIZE];

    private StarsectorBitmapFontV1 resolve(String fontKey, String text) {
      int slot = (fontKey.hashCode() * 31 + text.hashCode()) & (SIZE - 1);
      if (fontKey.equals(fontKeys[slot]) && text.equals(texts[slot])) {
        return fonts[slot];
      }
      StarsectorBitmapFontV1 resolved = resolveTextFont(fontKey, text);
      fontKeys[slot] = fontKey;
      texts[slot] = text;
      fonts[slot] = resolved;
      return resolved;
    }
  }

  /** 返回当前字体是否覆盖文本中的全部非空白码点。 */
  public boolean supportsText(String text) {
    if (text == null || text.isEmpty()) {
      return true;
    }
    for (int offset = 0; offset < text.length(); ) {
      int codePoint = text.codePointAt(offset);
      if (!Character.isWhitespace(codePoint) && findGlyph(codePoint) == null) {
        return false;
      }
      offset += Character.charCount(codePoint);
    }
    return true;
  }

  /** 返回文本的累计 xadvance 像素宽度。 */
  public float measureWidth(String text) {
    String checked = Objects.requireNonNull(text, "text");
    float width = 0f;
    for (int offset = 0; offset < checked.length(); ) {
      int codePoint = checked.codePointAt(offset);
      width += glyph(codePoint).xadvance * renderScale;
      offset += Character.charCount(codePoint);
    }
    return width;
  }

  /**
   * 返回包含 CJK 字形上下探出量在内的缩放后安全行高。
   *
   * <p>FNT 的 common lineHeight 与最大字形底边可能不同；构造阶段已经取二者最大值。这里再 乘以逻辑字号缩放并向上取整，使布局分配的高度一定不小于 OpenGL
   * 实际提交的字形带。
   */
  int scaledLineHeight() {
    return Math.max(1, (int) Math.ceil(fontLineHeight * renderScale));
  }

  /** 在逻辑矩形内绘制单行文本，并由真实字形宽度解析水平对齐。 */
  public void drawLine(
      StarsectorUiRenderContext context,
      String text,
      UiRect bounds,
      int argb,
      float opacity,
      UiTextAlignment alignment) {
    if (context == null || text == null || bounds == null || !bounds.isPositive()) {
      return;
    }
    float textWidth = measureWidth(text);
    float x = bounds.x();
    if (alignment == UiTextAlignment.RIGHT) {
      x += Math.max(0f, bounds.width() - textWidth);
    } else if (alignment == UiTextAlignment.CENTER) {
      x += Math.max(0f, (bounds.width() - textWidth) * 0.5f);
    }
    float y = lineTop(bounds, fontLineHeight * renderScale);
    float textureWidthScale = 1f / scaleWidth;
    float textureHeightScale = 1f / scaleHeight;
    int regionCount = 0;
    int regionOffset = 0;
    for (int offset = 0; offset < text.length(); ) {
      int codePoint = text.codePointAt(offset);
      GlyphV1 glyph = glyph(codePoint);
      if (glyph.width > 0 && glyph.height > 0) {
        float textureX = clamp01(glyph.x * textureWidthScale);
        float textureY = textureYForGlyph(glyph.y, glyph.height, scaleHeight);
        float textureWidth =
            Math.min(Math.max(0f, glyph.width * textureWidthScale), Math.max(0f, 1f - textureX));
        float textureHeight =
            Math.min(Math.max(0f, glyph.height * textureHeightScale), Math.max(0f, 1f - textureY));
        if (regionOffset + 8 > regionScratch.length) {
          regionScratch = new float[Math.max(regionOffset + 8, regionScratch.length * 2)];
        }
        regionScratch[regionOffset] = x + glyph.xoffset * renderScale;
        regionScratch[regionOffset + 1] = y + glyph.yoffset * renderScale;
        regionScratch[regionOffset + 2] = glyph.width * renderScale;
        regionScratch[regionOffset + 3] = glyph.height * renderScale;
        regionScratch[regionOffset + 4] = textureX;
        regionScratch[regionOffset + 5] = textureY;
        regionScratch[regionOffset + 6] = textureWidth;
        regionScratch[regionOffset + 7] = textureHeight;
        regionOffset += 8;
        regionCount++;
      }
      x += glyph.xadvance * renderScale;
      offset += Character.charCount(codePoint);
    }
    if (regionCount > 0) {
      // renderScale 是逻辑字号相对原生 BMFont 的缩放；必须连同 contentScale 一起决定最近邻/线性
      // 过滤，否则 default12 的 14/15 缩放会在工作台整数缩放下按最近邻抽样并丢失细笔画。
      context.drawSpriteRegionsAtHost(
          texturePath, regionScratch, regionCount, argb, opacity, renderScale);
    }
  }

  /** 兼容已有宿主 Color 入口；调用方只做颜色传递，字形度量与批量绘制仍走整数 ARGB。 */
  public void drawLine(
      StarsectorUiRenderContext context,
      String text,
      UiRect bounds,
      Color color,
      float opacity,
      UiTextAlignment alignment) {
    if (color == null) {
      return;
    }
    drawLine(context, text, bounds, color.getRGB(), opacity, alignment);
  }

  public String fontPath() {
    return fontPath;
  }

  private GlyphV1 glyph(int codePoint) {
    GlyphV1 glyph = findGlyph(codePoint);
    if (glyph != null) {
      return glyph;
    }
    return fallbackGlyph == null ? GlyphV1.EMPTY : fallbackGlyph;
  }

  private GlyphV1 findGlyph(int codePoint) {
    int slot = glyphSlot(codePoint, glyphSlotMask);
    while (true) {
      int candidate = glyphCodePoints[slot];
      if (candidate == -1) {
        return null;
      }
      if (candidate == codePoint) {
        return glyphBySlot[slot];
      }
      slot = (slot + 1) & glyphSlotMask;
    }
  }

  private static int glyphTableCapacity(int glyphCount) {
    long target = Math.max(16L, (long) glyphCount * 2L);
    int capacity = 16;
    while ((long) capacity < target) {
      if (capacity >= (1 << 30)) {
        throw new IllegalStateException("bitmap font glyph table exceeds addressable size");
      }
      capacity <<= 1;
    }
    return capacity;
  }

  private static int glyphSlot(int codePoint, int mask) {
    int mixed = codePoint ^ (codePoint >>> 16);
    mixed *= 0x45d9f3b;
    mixed ^= mixed >>> 16;
    return mixed & mask;
  }

  /** 将 FNT 行盒居中到调用方分配的单行绘制矩形；与 Java2D 后端语义一致。 */
  static float lineTop(UiRect bounds, int fontLineHeight) {
    return lineTop(bounds, (float) fontLineHeight);
  }

  static float lineTop(UiRect bounds, float fontLineHeight) {
    Objects.requireNonNull(bounds, "bounds");
    float safeLineHeight = Math.max(1f, fontLineHeight);
    return bounds.y() + (bounds.height() - safeLineHeight) * 0.5f;
  }

  /** 将 FNT 左上原点字形框换算为 Starsector Sprite 使用的左下原点归一化纹理 Y。 */
  static float textureYForGlyph(int glyphTop, int glyphHeight, int scaleHeight) {
    if (scaleHeight <= 0 || glyphTop < 0 || glyphHeight <= 0) {
      return 0f;
    }
    return clamp01(1f - (glyphTop + glyphHeight) / (float) scaleHeight);
  }

  private static StarsectorBitmapFontV1 parse(String fontPath, int targetPixelSize)
      throws IOException {
    int directoryEnd = fontPath.lastIndexOf('/');
    String directory = directoryEnd < 0 ? "" : fontPath.substring(0, directoryEnd + 1);
    Map<Integer, GlyphV1> glyphs = new HashMap<Integer, GlyphV1>();
    int scaleWidth = 128;
    int scaleHeight = 128;
    int lineHeight = 0;
    int nativePixelSize = 0;
    String pageFile = null;
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                Objects.requireNonNull(
                    Global.getSettings().openStream(fontPath),
                    "font stream is unavailable: " + fontPath),
                StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        if (line.startsWith("info ")) {
          Map<String, String> fields = fields(line.substring(5));
          nativePixelSize = nonNegativeInt(fields.get("size"), nativePixelSize);
        } else if (line.startsWith("common ")) {
          Map<String, String> fields = fields(line.substring(7));
          scaleWidth = positiveInt(fields.get("scaleW"), scaleWidth);
          scaleHeight = positiveInt(fields.get("scaleH"), scaleHeight);
          lineHeight = positiveInt(fields.get("lineHeight"), lineHeight);
        } else if (line.startsWith("page ")) {
          Map<String, String> fields = fields(line.substring(5));
          String parsedPage = fields.get("file");
          if (parsedPage != null && !parsedPage.isEmpty()) {
            pageFile = parsedPage;
          }
        } else if (line.startsWith("char ")) {
          Map<String, String> fields = fields(line.substring(5));
          int id = nonNegativeInt(fields.get("id"), -1);
          if (id < 0) {
            continue;
          }
          glyphs.put(
              Integer.valueOf(id),
              new GlyphV1(
                  nonNegativeInt(fields.get("x"), 0),
                  nonNegativeInt(fields.get("y"), 0),
                  nonNegativeInt(fields.get("width"), 0),
                  nonNegativeInt(fields.get("height"), 0),
                  nonNegativeInt(fields.get("xoffset"), 0),
                  nonNegativeInt(fields.get("yoffset"), 0),
                  nonNegativeInt(fields.get("xadvance"), 0)));
        }
      }
    }
    if (pageFile == null || glyphs.isEmpty() || lineHeight <= 0) {
      throw new IOException("font metrics are incomplete: " + fontPath);
    }
    float renderScale = renderScale(targetPixelSize > 0, nativePixelSize, targetPixelSize);
    String texturePath = directory + pageFile;
    Global.getSettings().loadTexture(texturePath);
    SpriteAPI sprite = Global.getSettings().getSprite(texturePath);
    if (sprite == null || sprite.getTextureId() <= 0) {
      throw new IOException("font texture is unavailable: " + texturePath);
    }
    sprite.setNormalBlend();
    return new StarsectorBitmapFontV1(
        fontPath, texturePath, scaleWidth, scaleHeight, lineHeight, renderScale, glyphs);
  }

  private static String normalizeFontKey(String fontKey) {
    String normalized = requireFontKey(fontKey);
    if (!isLogicalDefaultAlias(normalized)) {
      return normalized;
    }
    String gameDefaultFont = "";
    try {
      if (Global.getSettings() != null) {
        gameDefaultFont = Global.getSettings().getString("defaultFont");
      }
    } catch (RuntimeException | LinkageError ignored) {
      gameDefaultFont = "";
    }
    return normalizeFontKey(normalized, gameDefaultFont);
  }

  /**
   * 判断字体键是否请求默认字体的逻辑字号别名，例如 default12 或 default12bold。
   *
   * <p>逻辑字号必须加载同一个游戏默认 FNT，再通过统一 renderScale 缩放，不能去磁盘寻找 并不存在的 default12.fnt；这样 Java2D 预览和实机 GL
   * 会得到同一字号。
   */
  static boolean isLogicalDefaultAlias(String fontKey) {
    String normalized = fontKey == null ? "" : fontKey.trim().toLowerCase(Locale.ROOT);
    if (!normalized.startsWith(DEFAULT_FONT_KEY)) {
      return false;
    }
    String suffix = normalized.substring(DEFAULT_FONT_KEY.length());
    if (suffix.isEmpty()) {
      return true;
    }
    int digits = 0;
    while (digits < suffix.length() && Character.isDigit(suffix.charAt(digits))) {
      digits++;
    }
    if (digits == 0) {
      return false;
    }
    return digits == suffix.length() || "bold".equals(suffix.substring(digits));
  }

  private static String requireFontKey(String fontKey) {
    String normalized = Objects.requireNonNull(fontKey, "fontKey").trim();
    if (normalized.isEmpty()) {
      throw new IllegalArgumentException("fontKey must not be blank");
    }
    return normalized;
  }

  /** 纯函数形式供独立测试锁定 `default*` 逻辑字号别名的游戏默认字体解析与安全回退。 */
  static String normalizeFontKey(String fontKey, String gameDefaultFont) {
    String normalized = Objects.requireNonNull(fontKey, "fontKey").trim();
    if (normalized.isEmpty()) {
      throw new IllegalArgumentException("fontKey must not be blank");
    }
    // default12/default13/default20bold 只是逻辑字号，不存在的同名 FNT 绝不能直接交给宿主；
    // 所有这类键都必须指向 gameDefaultFont，再由 renderScale 按目标字号统一缩放。
    if (!isLogicalDefaultAlias(normalized)) {
      return normalized;
    }
    String configured = gameDefaultFont == null ? "" : gameDefaultFont.trim().replace('\\', '/');
    return configured.isEmpty() ? FALLBACK_DEFAULT_FONT_PATH : configured;
  }

  /** `default` 正文别名按主题正文字号等比缩放原生 FNT；显式字体保持原尺寸。 */
  static float renderScale(boolean defaultAlias, int nativePixelSize, int targetPixelSize) {
    if (!defaultAlias || nativePixelSize <= 0 || targetPixelSize <= 0) {
      return 1f;
    }
    return targetPixelSize / (float) nativePixelSize;
  }

  private static Map<String, String> fields(String line) {
    Map<String, String> result = new HashMap<String, String>();
    for (String token : line.trim().split("\\s+")) {
      int separator = token.indexOf('=');
      if (separator > 0 && separator + 1 < token.length()) {
        result.put(token.substring(0, separator), token.substring(separator + 1).replace("\"", ""));
      }
    }
    return result;
  }

  private static int positiveInt(String value, int fallback) {
    int parsed = nonNegativeInt(value, fallback);
    return parsed > 0 ? parsed : fallback;
  }

  private static int nonNegativeInt(String value, int fallback) {
    if (value == null) {
      return fallback;
    }
    try {
      int parsed = Integer.parseInt(value);
      return parsed >= 0 ? parsed : fallback;
    } catch (NumberFormatException ignored) {
      return fallback;
    }
  }

  private static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }

  private static final class GlyphV1 {
    private static final GlyphV1 EMPTY = new GlyphV1(0, 0, 0, 0, 0, 0, 0);

    private final int x;
    private final int y;
    private final int width;
    private final int height;
    private final int xoffset;
    private final int yoffset;
    private final int xadvance;

    private GlyphV1(int x, int y, int width, int height, int xoffset, int yoffset, int xadvance) {
      this.x = x;
      this.y = y;
      this.width = width;
      this.height = height;
      this.xoffset = xoffset;
      this.yoffset = yoffset;
      this.xadvance = xadvance;
    }
  }
}
