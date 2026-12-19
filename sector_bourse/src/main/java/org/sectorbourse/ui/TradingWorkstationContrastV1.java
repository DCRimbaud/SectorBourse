/*
 * 职责：按最终 alpha 层叠计算交易工作台文字、状态与必要控件的 WCAG 对比度离线门禁。
 * 输入/输出：共享色板和透明度 token 推导不可变审计用例与结果，不读取游戏或正式存档。
 * 不变量：相对亮度按 sRGB 分段线性化；对比度同时覆盖纯黑/纯白最坏 Campaign 背景；
 *          阈值不做四舍五入，普通文字 4.5:1，必要非文字信息 3.0:1。
 * 失败语义：非法颜色/透明度立即拒绝；任一用例低于阈值时审计返回失败和稳定诊断文本。
 * 边界：只做离线静态颜色数学，不替代真实游戏字体、DPI、GL 裁剪或玩家视觉验收。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 交易工作台最终合成对比度门禁。 */
public final class TradingWorkstationContrastV1 {
  public static final double TEXT_MINIMUM = 4.5d;
  public static final double NON_TEXT_MINIMUM = 3.0d;
  private static final List<CaseV1> CASES = Collections.unmodifiableList(createCases());

  private TradingWorkstationContrastV1() {}

  /** 用例最低阈值。 */
  public enum RequirementV1 {
    TEXT(TEXT_MINIMUM),
    NON_TEXT(NON_TEXT_MINIMUM);

    private final double minimum;

    RequirementV1(double minimum) {
      this.minimum = minimum;
    }

    public double minimum() {
      return minimum;
    }
  }

  /** 一层使用指定 rgb 与有效 opacity 的 SrcOver 背景填充。 */
  public static final class LayerV1 {
    private final int rgb;
    private final double opacity;

    public LayerV1(int argb, double opacity) {
      this.rgb = argb & 0x00ffffff;
      double tokenAlpha = ((argb >>> 24) & 0xff) / 255.0d;
      this.opacity = tokenAlpha * requireOpacity(opacity, "layer opacity");
    }

    public int rgb() {
      return rgb;
    }

    public double opacity() {
      return opacity;
    }
  }

  /** 一个最终合成后的文字或非文字对比度用例。 */
  public static final class CaseV1 {
    private final String id;
    private final RequirementV1 requirement;
    private final int foregroundRgb;
    private final double foregroundOpacity;
    private final List<LayerV1> backgroundLayers;

    public CaseV1(
        String id,
        RequirementV1 requirement,
        int foregroundArgb,
        double foregroundOpacity,
        List<LayerV1> backgroundLayers) {
      this.id = requireText(id);
      this.requirement = Objects.requireNonNull(requirement, "requirement");
      this.foregroundRgb = foregroundArgb & 0x00ffffff;
      double tokenAlpha = ((foregroundArgb >>> 24) & 0xff) / 255.0d;
      this.foregroundOpacity = tokenAlpha * requireOpacity(foregroundOpacity, "foreground opacity");
      Objects.requireNonNull(backgroundLayers, "backgroundLayers");
      List<LayerV1> copied = new ArrayList<LayerV1>(backgroundLayers.size());
      for (LayerV1 layer : backgroundLayers) {
        copied.add(Objects.requireNonNull(layer, "background layer"));
      }
      this.backgroundLayers = Collections.unmodifiableList(copied);
    }

    public String id() {
      return id;
    }

    public RequirementV1 requirement() {
      return requirement;
    }

    public List<LayerV1> backgroundLayers() {
      return Collections.unmodifiableList(new ArrayList<LayerV1>(backgroundLayers));
    }

    public double worstCaseContrast() {
      double overBlack =
          contrastOnCampaign(0x000000, foregroundRgb, foregroundOpacity, backgroundLayers);
      double overWhite =
          contrastOnCampaign(0xffffff, foregroundRgb, foregroundOpacity, backgroundLayers);
      return Math.min(overBlack, overWhite);
    }
  }

  /** 单个用例结果。 */
  public static final class ResultV1 {
    private final String id;
    private final RequirementV1 requirement;
    private final double ratio;

    private ResultV1(String id, RequirementV1 requirement, double ratio) {
      this.id = id;
      this.requirement = requirement;
      this.ratio = ratio;
    }

    public String id() {
      return id;
    }

    public RequirementV1 requirement() {
      return requirement;
    }

    public double ratio() {
      return ratio;
    }

    public boolean passed() {
      return passes(ratio, requirement);
    }

    public String diagnostic() {
      return String.format(
          Locale.ROOT,
          "%s %s ratio=%.3f required=%.1f",
          passed() ? "PASS" : "FAIL",
          id,
          ratio,
          requirement.minimum());
    }
  }

  /** 一次完整审计的不可变汇总。 */
  public static final class AuditV1 {
    private final List<ResultV1> results;
    private final List<ResultV1> failures;
    private final double minimumText;
    private final double minimumNonText;

    private AuditV1(List<ResultV1> results) {
      this.results = Collections.unmodifiableList(new ArrayList<ResultV1>(results));
      List<ResultV1> failed = new ArrayList<ResultV1>();
      double text = Double.POSITIVE_INFINITY;
      double nonText = Double.POSITIVE_INFINITY;
      for (ResultV1 result : results) {
        if (!result.passed()) {
          failed.add(result);
        }
        if (result.requirement() == RequirementV1.TEXT) {
          text = Math.min(text, result.ratio());
        } else {
          nonText = Math.min(nonText, result.ratio());
        }
      }
      this.failures = Collections.unmodifiableList(failed);
      this.minimumText = text;
      this.minimumNonText = nonText;
    }

    public List<ResultV1> results() {
      return Collections.unmodifiableList(new ArrayList<ResultV1>(results));
    }

    public List<ResultV1> failures() {
      return Collections.unmodifiableList(new ArrayList<ResultV1>(failures));
    }

    public boolean passed() {
      return failures.isEmpty();
    }

    public double minimumText() {
      return minimumText;
    }

    public double minimumNonText() {
      return minimumNonText;
    }

    /** 稳定单行汇总，供预览日志和测试断言。 */
    public String summary() {
      return String.format(
          Locale.ROOT,
          "contrast-evidence cases=%d passed=%s textMin=%.3f nonTextMin=%.3f",
          results.size(),
          passed() ? "true" : "false",
          minimumText,
          minimumNonText);
    }

    /** 所有失败用例按添加顺序输出。 */
    public String failureReport() {
      StringBuilder report = new StringBuilder();
      for (ResultV1 failure : failures) {
        if (report.length() > 0) {
          report.append('\n');
        }
        report.append(failure.diagnostic());
      }
      return report.toString();
    }
  }

  /** 返回全部不可变审计用例。 */
  public static List<CaseV1> cases() {
    return Collections.unmodifiableList(new ArrayList<CaseV1>(CASES));
  }

  /** 严格无舍入阈值比较，可用于验证边界值。 */
  public static boolean passes(double ratio, RequirementV1 requirement) {
    if (!Double.isFinite(ratio) || ratio < 1.0d || ratio > 21.0d) {
      throw new IllegalArgumentException("contrast ratio must be in [1, 21]");
    }
    return ratio >= Objects.requireNonNull(requirement, "requirement").minimum();
  }

  /** 执行完整审计；不抛出异常，调用方根据 passed/failureReport 决定门禁。 */
  public static AuditV1 audit() {
    List<ResultV1> results = new ArrayList<ResultV1>(CASES.size());
    for (CaseV1 item : CASES) {
      results.add(new ResultV1(item.id(), item.requirement(), item.worstCaseContrast()));
    }
    return new AuditV1(results);
  }

  /** 返回 sRGB 颜色相对亮度；alpha 不参与亮度计算。 */
  public static double relativeLuminance(int argb) {
    double red = linearize((argb >>> 16) & 0xff);
    double green = linearize((argb >>> 8) & 0xff);
    double blue = linearize(argb & 0xff);
    return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
  }

  /** 按前景 alpha 合成到不透明背景，再返回 WCAG 对比度；结果不舍入到阈值比较。 */
  public static double contrastRatio(int foregroundArgb, int backgroundArgb) {
    int opaqueBackground = 0xff000000 | (backgroundArgb & 0x00ffffff);
    int composited = sourceOver(opaqueBackground, foregroundArgb, 1.0d) & 0x00ffffff;
    double lighter = Math.max(relativeLuminance(composited), relativeLuminance(opaqueBackground));
    double darker = Math.min(relativeLuminance(composited), relativeLuminance(opaqueBackground));
    return (lighter + 0.05d) / (darker + 0.05d);
  }

  /** 将前景 SrcOver 到不透明背景，返回不透明 ARGB。 */
  public static int sourceOver(int backgroundArgb, int foregroundArgb, double opacity) {
    double alpha = requireOpacity(opacity, "opacity") * (((foregroundArgb >>> 24) & 0xff) / 255.0d);
    int red = blendChannel((backgroundArgb >>> 16) & 0xff, (foregroundArgb >>> 16) & 0xff, alpha);
    int green = blendChannel((backgroundArgb >>> 8) & 0xff, (foregroundArgb >>> 8) & 0xff, alpha);
    int blue = blendChannel(backgroundArgb & 0xff, foregroundArgb & 0xff, alpha);
    return 0xff000000 | (red << 16) | (green << 8) | blue;
  }

  private static double contrastOnCampaign(
      int campaignRgb, int foregroundRgb, double foregroundOpacity, List<LayerV1> layers) {
    int background = 0xff000000 | (campaignRgb & 0x00ffffff);
    for (LayerV1 layer : layers) {
      background = sourceOver(background, 0xff000000 | layer.rgb(), layer.opacity());
    }
    int foreground = sourceOver(background, 0xff000000 | foregroundRgb, foregroundOpacity);
    double backgroundLuminance = relativeLuminance(background);
    double foregroundLuminance = relativeLuminance(foreground);
    double lighter = Math.max(backgroundLuminance, foregroundLuminance);
    double darker = Math.min(backgroundLuminance, foregroundLuminance);
    return (lighter + 0.05d) / (darker + 0.05d);
  }

  private static List<CaseV1> createCases() {
    List<CaseV1> cases = new ArrayList<CaseV1>();
    addSurfaceTextCases(cases);
    addHeaderCases(cases);
    addButtonCases(cases);
    addTabCases(cases);
    addTableCases(cases);
    addTextFieldCases(cases);
    addAuxiliaryStateCases(cases);
    addNonTextCases(cases);
    return cases;
  }

  private static void addSurfaceTextCases(List<CaseV1> cases) {
    String[] surfaceNames = {"info-strip", "market", "ticket", "chart", "overlay"};
    int[] surfaceColors = {
      TradingWorkstationPaletteV1.PANEL_ALTERNATE,
      TradingWorkstationPaletteV1.PANEL,
      TradingWorkstationPaletteV1.PANEL_ALTERNATE,
      TradingWorkstationPaletteV1.CHART,
      TradingWorkstationPaletteV1.PANEL_ALTERNATE
    };
    float[] alphas = {
      TradingWorkstationSurfaceV1.INFO_STRIP,
      TradingWorkstationSurfaceV1.MARKET,
      TradingWorkstationSurfaceV1.TICKET,
      TradingWorkstationSurfaceV1.CHART,
      TradingWorkstationSurfaceV1.OVERLAY
    };
    String[] toneNames = {"text", "muted", "accent", "info", "positive", "negative", "warning"};
    int[] tones = {
      TradingWorkstationPaletteV1.TEXT,
      TradingWorkstationPaletteV1.MUTED_TEXT,
      TradingWorkstationPaletteV1.ACCENT,
      TradingWorkstationPaletteV1.INFO,
      TradingWorkstationPaletteV1.POSITIVE,
      TradingWorkstationPaletteV1.NEGATIVE,
      TradingWorkstationPaletteV1.WARNING
    };
    for (int surface = 0; surface < surfaceNames.length; surface++) {
      List<LayerV1> base = panel(surfaceColors[surface], alphas[surface]);
      for (int tone = 0; tone < toneNames.length; tone++) {
        addText(
            cases,
            "surface." + surfaceNames[surface] + "." + toneNames[tone],
            tones[tone],
            1.0d,
            base);
      }
    }
  }

  private static void addHeaderCases(List<CaseV1> cases) {
    List<LayerV1> nav =
        header(TradingWorkstationPaletteV1.NAV, TradingWorkstationSurfaceV1.HEADER_NAVIGATION);
    addText(
        cases,
        "header.nav.button.muted",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        append(nav, new LayerV1(TradingWorkstationPaletteV1.NAV, 0.46d)));
    addText(
        cases,
        "header.nav.button.selected",
        TradingWorkstationPaletteV1.TEXT,
        1.0d,
        append(
            nav,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.86d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.20d)));
    addText(
        cases,
        "header.nav.status",
        TradingWorkstationPaletteV1.INFO,
        1.0d,
        append(
            nav,
            new LayerV1(
                TradingWorkstationPaletteV1.PANEL, TradingWorkstationSurfaceV1.HEADER_STATUS_BED)));
    List<LayerV1> time =
        header(TradingWorkstationPaletteV1.HEADER, TradingWorkstationSurfaceV1.HEADER_TIME);
    addText(cases, "header.time.date", TradingWorkstationPaletteV1.TEXT, 1.0d, time);
    addText(cases, "header.time.clock", TradingWorkstationPaletteV1.TEXT, 1.0d, time);
    List<LayerV1> account =
        header(TradingWorkstationPaletteV1.HEADER, TradingWorkstationSurfaceV1.HEADER_ACCOUNT);
    addText(cases, "header.account.summary", TradingWorkstationPaletteV1.TEXT, 1.0d, account);
    addText(cases, "header.account.status", TradingWorkstationPaletteV1.TEXT, 1.0d, account);
    List<LayerV1> close =
        header(
            TradingWorkstationPaletteV1.PANEL_ALTERNATE, TradingWorkstationSurfaceV1.HEADER_CLOSE);
    addText(cases, "header.close.label", TradingWorkstationPaletteV1.TEXT, 1.0d, close);
  }

  private static void addButtonCases(List<CaseV1> cases) {
    List<LayerV1> base =
        panel(TradingWorkstationPaletteV1.PANEL_ALTERNATE, TradingWorkstationSurfaceV1.TICKET);
    addText(
        cases,
        "button.tertiary.muted",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        append(base, new LayerV1(TradingWorkstationPaletteV1.NAV, 0.46d)));
    addText(
        cases,
        "button.neutral.text",
        TradingWorkstationPaletteV1.TEXT,
        1.0d,
        append(base, new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.68d)));
    addText(
        cases,
        "button.selected.text",
        TradingWorkstationPaletteV1.TEXT,
        1.0d,
        append(
            base,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.86d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.20d)));
    String[] toneNames = {"accent", "info", "positive", "negative", "warning"};
    int[] tones = {
      TradingWorkstationPaletteV1.ACCENT,
      TradingWorkstationPaletteV1.INFO,
      TradingWorkstationPaletteV1.POSITIVE,
      TradingWorkstationPaletteV1.NEGATIVE,
      TradingWorkstationPaletteV1.WARNING
    };
    for (int index = 0; index < tones.length; index++) {
      addText(
          cases,
          "button.semantic." + toneNames[index],
          tones[index],
          1.0d,
          append(
              base,
              new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.68d),
              new LayerV1(tones[index], 0.10d)));
    }
  }

  private static void addTabCases(List<CaseV1> cases) {
    List<LayerV1> base =
        panel(TradingWorkstationPaletteV1.CHART, TradingWorkstationSurfaceV1.CHART);
    addText(
        cases,
        "tabs.unselected.label",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        append(base, new LayerV1(TradingWorkstationPaletteV1.NAV, 0.30d)));
    addText(
        cases,
        "tabs.selected.label",
        TradingWorkstationPaletteV1.ACCENT,
        1.0d,
        append(
            base,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.80d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.14d)));
  }

  private static void addTableCases(List<CaseV1> cases) {
    List<LayerV1> base =
        panel(TradingWorkstationPaletteV1.CHART, TradingWorkstationSurfaceV1.CHART);
    addText(
        cases,
        "table.header.label",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        append(base, new LayerV1(TradingWorkstationPaletteV1.NAV, 0.40d)));
    String[] toneNames = {"text", "muted", "accent", "info", "positive", "negative", "warning"};
    int[] tones = {
      TradingWorkstationPaletteV1.TEXT,
      TradingWorkstationPaletteV1.MUTED_TEXT,
      TradingWorkstationPaletteV1.ACCENT,
      TradingWorkstationPaletteV1.INFO,
      TradingWorkstationPaletteV1.POSITIVE,
      TradingWorkstationPaletteV1.NEGATIVE,
      TradingWorkstationPaletteV1.WARNING
    };
    List<LayerV1> selected =
        append(
            base,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.54d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.11d));
    List<LayerV1> alternate =
        append(base, new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.16d));
    List<LayerV1> hover =
        append(
            base,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.42d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.055d));
    for (int index = 0; index < tones.length; index++) {
      addText(cases, "table.selected." + toneNames[index], tones[index], 1.0d, selected);
      addText(cases, "table.alternate." + toneNames[index], tones[index], 1.0d, alternate);
      addText(cases, "table.hover." + toneNames[index], tones[index], 1.0d, hover);
    }
  }

  private static void addTextFieldCases(List<CaseV1> cases) {
    List<LayerV1> base =
        panel(TradingWorkstationPaletteV1.PANEL_ALTERNATE, TradingWorkstationSurfaceV1.TICKET);
    List<LayerV1> unfocused =
        append(base, new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.74d));
    List<LayerV1> focused =
        append(base, new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.96d));
    addText(
        cases,
        "textfield.unfocused.placeholder",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        unfocused);
    addText(cases, "textfield.unfocused.value", TradingWorkstationPaletteV1.TEXT, 1.0d, unfocused);
    addText(
        cases,
        "textfield.focused.placeholder",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        focused);
    addText(cases, "textfield.focused.value", TradingWorkstationPaletteV1.TEXT, 1.0d, focused);
  }

  private static void addAuxiliaryStateCases(List<CaseV1> cases) {
    List<LayerV1> account =
        header(TradingWorkstationPaletteV1.HEADER, TradingWorkstationSurfaceV1.HEADER_ACCOUNT);
    List<LayerV1> time =
        header(TradingWorkstationPaletteV1.HEADER, TradingWorkstationSurfaceV1.HEADER_TIME);
    addText(cases, "header.account.warning", TradingWorkstationPaletteV1.WARNING, 1.0d, account);
    addText(cases, "header.time.muted", TradingWorkstationPaletteV1.MUTED_TEXT, 1.0d, time);
    List<LayerV1> ticket =
        panel(TradingWorkstationPaletteV1.PANEL_ALTERNATE, TradingWorkstationSurfaceV1.TICKET);
    addText(
        cases,
        "button.disabled.muted",
        TradingWorkstationPaletteV1.MUTED_TEXT,
        1.0d,
        append(ticket, new LayerV1(TradingWorkstationPaletteV1.NAV, 0.30d)));
    List<LayerV1> chart =
        panel(TradingWorkstationPaletteV1.CHART, TradingWorkstationSurfaceV1.CHART);
    addText(
        cases,
        "tabs.unselected.accent",
        TradingWorkstationPaletteV1.ACCENT,
        1.0d,
        append(chart, new LayerV1(TradingWorkstationPaletteV1.NAV, 0.30d)));
  }

  private static void addNonTextCases(List<CaseV1> cases) {
    List<LayerV1> ticket =
        panel(TradingWorkstationPaletteV1.PANEL_ALTERNATE, TradingWorkstationSurfaceV1.TICKET);
    List<LayerV1> chart =
        panel(TradingWorkstationPaletteV1.CHART, TradingWorkstationSurfaceV1.CHART);
    List<LayerV1> nav =
        header(TradingWorkstationPaletteV1.NAV, TradingWorkstationSurfaceV1.HEADER_NAVIGATION);

    addNonText(
        cases,
        "header.nav.selected.ridge",
        TradingWorkstationPaletteV1.ACCENT,
        0.88d,
        append(
            nav,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.86d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.20d)));
    addNonText(
        cases,
        "button.selected.ridge",
        TradingWorkstationPaletteV1.ACCENT,
        0.88d,
        append(
            ticket,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.86d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.20d)));
    String[] toneNames = {"accent", "info", "positive", "negative", "warning"};
    int[] tones = {
      TradingWorkstationPaletteV1.ACCENT,
      TradingWorkstationPaletteV1.INFO,
      TradingWorkstationPaletteV1.POSITIVE,
      TradingWorkstationPaletteV1.NEGATIVE,
      TradingWorkstationPaletteV1.WARNING
    };
    for (int index = 0; index < tones.length; index++) {
      addNonText(
          cases,
          "button.semantic.ridge." + toneNames[index],
          tones[index],
          0.80d,
          append(
              ticket,
              new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.68d),
              new LayerV1(tones[index], 0.10d)));
    }
    addNonText(
        cases,
        "tabs.selected.indicator",
        TradingWorkstationPaletteV1.ACCENT,
        0.88d,
        append(
            chart,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.80d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.14d)));
    List<LayerV1> unfocusedField =
        append(ticket, new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.74d));
    List<LayerV1> focusedField =
        append(ticket, new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.96d));
    addNonText(
        cases,
        "textfield.unfocused.boundary",
        TradingWorkstationPaletteV1.EDGE,
        0.86d,
        unfocusedField);
    addNonText(
        cases,
        "textfield.focused.boundary",
        TradingWorkstationPaletteV1.ACCENT,
        0.96d,
        focusedField);
    addNonText(
        cases, "textfield.focused.caret", TradingWorkstationPaletteV1.ACCENT, 0.94d, focusedField);
    addNonText(
        cases,
        "table.selected.indicator",
        TradingWorkstationPaletteV1.ACCENT,
        0.92d,
        append(
            chart,
            new LayerV1(TradingWorkstationPaletteV1.PANEL_ALTERNATE, 0.54d),
            new LayerV1(TradingWorkstationPaletteV1.ACCENT, 0.11d)));
    addNonText(cases, "slider.track", TradingWorkstationPaletteV1.EDGE, 0.82d, ticket);
    addNonText(cases, "slider.handle.outline", TradingWorkstationPaletteV1.TEXT, 0.84d, ticket);
    for (int index = 0; index < tones.length; index++) {
      addNonText(cases, "slider.active." + toneNames[index], tones[index], 0.94d, ticket);
    }
    addNonText(cases, "slider.active.text", TradingWorkstationPaletteV1.TEXT, 0.94d, ticket);
  }

  private static List<LayerV1> panel(int color, float surfaceAlpha) {
    return singleton(new LayerV1(color, TradingWorkstationSurfaceV1.panelTopAlpha(surfaceAlpha)));
  }

  private static List<LayerV1> header(int color, float surfaceAlpha) {
    return singleton(new LayerV1(color, TradingWorkstationSurfaceV1.headerTopAlpha(surfaceAlpha)));
  }

  private static List<LayerV1> singleton(LayerV1 layer) {
    List<LayerV1> layers = new ArrayList<LayerV1>(1);
    layers.add(layer);
    return layers;
  }

  private static List<LayerV1> append(List<LayerV1> base, LayerV1... additions) {
    List<LayerV1> layers = new ArrayList<LayerV1>(base.size() + additions.length);
    layers.addAll(base);
    for (LayerV1 addition : additions) {
      layers.add(Objects.requireNonNull(addition, "additional layer"));
    }
    return layers;
  }

  private static void addText(
      List<CaseV1> cases,
      String id,
      int foregroundArgb,
      double foregroundOpacity,
      List<LayerV1> layers) {
    cases.add(new CaseV1(id, RequirementV1.TEXT, foregroundArgb, foregroundOpacity, layers));
  }

  private static void addNonText(
      List<CaseV1> cases,
      String id,
      int foregroundArgb,
      double foregroundOpacity,
      List<LayerV1> layers) {
    cases.add(new CaseV1(id, RequirementV1.NON_TEXT, foregroundArgb, foregroundOpacity, layers));
  }

  private static double linearize(int channel) {
    double normalized = channel / 255.0d;
    return normalized <= 0.03928d
        ? normalized / 12.92d
        : Math.pow((normalized + 0.055d) / 1.055d, 2.4d);
  }

  private static int blendChannel(int background, int foreground, double alpha) {
    return Math.max(
        0, Math.min(255, (int) Math.round(foreground * alpha + background * (1.0d - alpha))));
  }

  private static double requireOpacity(double opacity, String label) {
    if (!Double.isFinite(opacity) || opacity < 0.0d || opacity > 1.0d) {
      throw new IllegalArgumentException(label + " must be in [0, 1]");
    }
    return opacity;
  }

  private static String requireText(String value) {
    String checked = Objects.requireNonNull(value, "id").trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException("id must not be empty");
    }
    return checked;
  }
}
