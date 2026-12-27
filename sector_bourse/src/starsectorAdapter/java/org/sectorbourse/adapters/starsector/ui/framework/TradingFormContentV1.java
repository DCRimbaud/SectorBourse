/*
 * 职责：声明交易票据、侧栏和卡片共同使用的文字、按钮、内联输入、滑杆、分隔线和间距规格。
 * 输入/输出：已格式化文案、语义色、稳定 ID 和回调输出不可变内容树；不读取业务状态。
 * 不变量：动作和滑杆 ID 非空；权重/最小宽度合法；行内单元数有限；禁用动作仍保留显示。
 * 边界：不测量、不布局、不创建节点，不执行交易、不格式化金额或数量。
 * 失败语义：空文案、非法尺寸、负权重或空回调在构造期拒绝。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TextInputStateV1;

/** 运行时不变量与 Java2D 示意共享的交易表单内容规格。 */
public final class TradingFormContentV1 {
  private static final int MAX_ROW_CELLS = 6;

  /** 冻结主题中的语义色。 */
  public enum ToneV1 {
    TEXT,
    MUTED,
    ACCENT,
    INFO,
    POSITIVE,
    NEGATIVE,
    WARNING,
    SUCCESS,
    CRITICAL;

    public int argb() {
      UiTheme.Colors colors = UiTheme.defaults().colors();
      switch (this) {
        case MUTED:
          return colors.mutedText();
        case ACCENT:
          return colors.focus();
        case INFO:
          return colors.info();
        case POSITIVE:
          return colors.positive();
        case NEGATIVE:
          return colors.negative();
        case WARNING:
          return colors.warning();
        case SUCCESS:
          return colors.success();
        case CRITICAL:
          return colors.critical();
        case TEXT:
        default:
          return colors.text();
      }
    }
  }

  /** 文字层级；由共享视图解析成真实字体和换行预算。 */
  public enum TextRoleV1 {
    TITLE,
    SECTION,
    BODY,
    CAPTION,
    VALUE,
    SMALL
  }

  /** 一个可聚焦、可禁用和可语义选中的稳定动作。 */
  public static final class ActionV1 {
    private final String id;
    private final String label;
    private final boolean enabled;
    private final boolean selected;
    private final ToneV1 tone;
    private final Runnable activation;

    public ActionV1(
        String id,
        String label,
        boolean enabled,
        boolean selected,
        ToneV1 tone,
        Runnable activation) {
      this.id = requireText(id, "action id", 96);
      this.label = requireText(label, "action label", 160);
      this.enabled = enabled;
      this.selected = selected;
      this.tone = Objects.requireNonNull(tone, "tone");
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public boolean enabled() {
      return enabled;
    }

    public boolean selected() {
      return selected;
    }

    public ToneV1 tone() {
      return tone;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 一个离散整数滑杆的稳定 ID、范围、刻度和回调。 */
  public static final class SliderSpecV1 {
    private final String id;
    private final int minimum;
    private final int maximum;
    private final int step;
    private final int value;
    private final int[] markers;
    private final ToneV1 activeTone;
    private final boolean enabled;
    private final TradingSliderV1.ChangeListener listener;

    public SliderSpecV1(
        String id,
        int minimum,
        int maximum,
        int step,
        int value,
        int[] markers,
        ToneV1 activeTone,
        boolean enabled,
        TradingSliderV1.ChangeListener listener) {
      this.id = requireText(id, "slider id", 96);
      if (minimum > maximum) {
        throw new IllegalArgumentException("slider minimum must not exceed maximum");
      }
      if (step <= 0) {
        throw new IllegalArgumentException("slider step must be positive");
      }
      this.minimum = minimum;
      this.maximum = maximum;
      this.step = step;
      this.value = Math.max(minimum, Math.min(maximum, value));
      this.markers = markers == null ? new int[0] : markers.clone();
      this.activeTone = Objects.requireNonNull(activeTone, "activeTone");
      this.enabled = enabled;
      this.listener = Objects.requireNonNull(listener, "listener");
    }

    public String id() {
      return id;
    }

    public int minimum() {
      return minimum;
    }

    public int maximum() {
      return maximum;
    }

    public int step() {
      return step;
    }

    public int value() {
      return value;
    }

    public int[] markers() {
      return markers.clone();
    }

    public ToneV1 activeTone() {
      return activeTone;
    }

    public boolean enabled() {
      return enabled;
    }

    public TradingSliderV1.ChangeListener listener() {
      return listener;
    }
  }

  /** 内联输入框的纯 UI 回调；不解析业务值、不执行命令。 */
  public interface TextInputListenerV1 {
    void changed(String value);

    default void submitted(String value) {
      changed(value);
    }

    default void cancelled() {}
  }

  /** 一个单行输入框的稳定 ID、初始文本、约束模式和宿主回调。 */
  public static final class TextInputSpecV1 {
    private final String id;
    private final String initialValue;
    private final String placeholder;
    private final TextInputStateV1.ModeV1 mode;
    private final boolean enabled;
    private final TextInputListenerV1 listener;
    private final TradingTextFieldV1.ClipboardPort clipboard;

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP2",
        justification =
            "The shared form specification intentionally carries the host clipboard port.")
    public TextInputSpecV1(
        String id,
        String initialValue,
        String placeholder,
        TextInputStateV1.ModeV1 mode,
        boolean enabled,
        TextInputListenerV1 listener,
        TradingTextFieldV1.ClipboardPort clipboard) {
      this.id = requireText(id, "text input id", 96);
      this.initialValue = Objects.requireNonNull(initialValue, "initialValue");
      this.placeholder = Objects.requireNonNull(placeholder, "placeholder");
      this.mode = Objects.requireNonNull(mode, "mode");
      this.enabled = enabled;
      this.listener = Objects.requireNonNull(listener, "listener");
      this.clipboard = clipboard;
    }

    public String id() {
      return id;
    }

    public String initialValue() {
      return initialValue;
    }

    public String placeholder() {
      return placeholder;
    }

    public TextInputStateV1.ModeV1 mode() {
      return mode;
    }

    public boolean enabled() {
      return enabled;
    }

    public TextInputListenerV1 listener() {
      return listener;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "The clipboard port is a host capability consumed by the retained input node.")
    public TradingTextFieldV1.ClipboardPort clipboard() {
      return clipboard;
    }
  }

  /** 单个纵向块基类。 */
  public abstract static class BlockV1 {
    private BlockV1() {}
  }

  /** 一段可换行、可对齐的文本块。 */
  public static final class TextBlockV1 extends BlockV1 {
    private final String id;
    private final TextRoleV1 role;
    private final ToneV1 tone;
    private final String text;
    private final UiTextAlignment alignment;
    private final int colorArgb;
    private final List<UiTextHighlightV1> highlights;

    private TextBlockV1(
        String id,
        TextRoleV1 role,
        ToneV1 tone,
        String text,
        UiTextAlignment alignment,
        int colorArgb,
        List<UiTextHighlightV1> highlights) {
      if (id == null || id.length() > 96) {
        throw new IllegalArgumentException("text id must contain 0 to 96 characters");
      }
      this.id = id;
      this.role = Objects.requireNonNull(role, "role");
      this.tone = Objects.requireNonNull(tone, "tone");
      this.text = Objects.requireNonNull(text, "text");
      this.alignment = Objects.requireNonNull(alignment, "alignment");
      this.colorArgb = colorArgb;
      List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
      if (highlights != null) {
        for (UiTextHighlightV1 highlight : highlights) {
          copied.add(Objects.requireNonNull(highlight, "highlight"));
        }
      }
      this.highlights = Collections.unmodifiableList(copied);
    }

    public String id() {
      return id;
    }

    public TextRoleV1 role() {
      return role;
    }

    public ToneV1 tone() {
      return tone;
    }

    public String text() {
      return text;
    }

    public UiTextAlignment alignment() {
      return alignment;
    }

    /** 返回显式 ARGB 颜色；零值表示沿用语义 tone。 */
    public int colorArgb() {
      return colorArgb;
    }

    public List<UiTextHighlightV1> highlights() {
      return highlights;
    }
  }

  /** 单行富文本中的一段同色文字。 */
  public static final class SpanV1 {
    private final String text;
    private final ToneV1 tone;

    public SpanV1(String text, ToneV1 tone) {
      this.text = Objects.requireNonNull(text, "text");
      this.tone = Objects.requireNonNull(tone, "tone");
    }

    public String text() {
      return text;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 同一行内允许分段语义色的文本块；用于只给数值着涨跌色的紧凑读数。 */
  public static final class InlineTextBlockV1 extends BlockV1 {
    private final String id;
    private final TextRoleV1 role;
    private final UiTextAlignment alignment;
    private final List<SpanV1> spans;

    private InlineTextBlockV1(
        String id, TextRoleV1 role, UiTextAlignment alignment, List<SpanV1> spans) {
      if (id == null || id.length() > 96) {
        throw new IllegalArgumentException("inline text id must contain 0 to 96 characters");
      }
      if (spans == null || spans.isEmpty() || spans.size() > 8) {
        throw new IllegalArgumentException("inline text requires 1 to 8 spans");
      }
      this.id = id;
      this.role = Objects.requireNonNull(role, "role");
      this.alignment = Objects.requireNonNull(alignment, "alignment");
      List<SpanV1> copied = new ArrayList<SpanV1>(spans.size());
      for (SpanV1 span : spans) {
        copied.add(Objects.requireNonNull(span, "span"));
      }
      this.spans = Collections.unmodifiableList(copied);
    }

    public String id() {
      return id;
    }

    public TextRoleV1 role() {
      return role;
    }

    public UiTextAlignment alignment() {
      return alignment;
    }

    public List<SpanV1> spans() {
      return spans;
    }

    public String text() {
      StringBuilder result = new StringBuilder();
      for (SpanV1 span : spans) {
        result.append(span.text());
      }
      return result.toString();
    }
  }

  /** 一行固定高度、按权重分配的单元；单元可为文字、动作、滑杆或空白。 */
  public static final class RowBlockV1 extends BlockV1 {
    private final int height;
    private final int gap;
    private final List<CellV1> cells;

    private RowBlockV1(int height, int gap, List<CellV1> cells) {
      if (height <= 0 || gap < 0) {
        throw new IllegalArgumentException("row height must be positive and gap non-negative");
      }
      if (cells == null || cells.isEmpty() || cells.size() > MAX_ROW_CELLS) {
        throw new IllegalArgumentException("row requires 1 to 6 cells");
      }
      this.height = height;
      this.gap = gap;
      this.cells = Collections.unmodifiableList(new ArrayList<CellV1>(cells));
    }

    public int height() {
      return height;
    }

    public int gap() {
      return gap;
    }

    public List<CellV1> cells() {
      return cells;
    }
  }

  /** 固定纵向空白。 */
  public static final class SpacerBlockV1 extends BlockV1 {
    private final int height;

    private SpacerBlockV1(int height) {
      if (height <= 0) {
        throw new IllegalArgumentException("spacer height must be positive");
      }
      this.height = height;
    }

    public int height() {
      return height;
    }
  }

  /** 一条一像素分隔线。 */
  public static final class DividerBlockV1 extends BlockV1 {
    private DividerBlockV1() {}
  }

  /** 只显示真实权重比例的共享多空 PK 条。 */
  public static final class SignalBalanceBlockV1 extends BlockV1 {
    private final SignalBalanceContentV1 content;

    private SignalBalanceBlockV1(SignalBalanceContentV1 content) {
      this.content = Objects.requireNonNull(content, "content");
    }

    public SignalBalanceContentV1 content() {
      return content;
    }
  }

  /** 一个带语义轮廓的可见分段面板，只承载一层同组表单内容。 */
  public static final class GroupBlockV1 extends BlockV1 {
    private final String id;
    private final ToneV1 tone;
    private final List<BlockV1> blocks;

    private GroupBlockV1(String id, ToneV1 tone, List<BlockV1> blocks) {
      this.id = requireText(id, "group id", 96);
      this.tone = Objects.requireNonNull(tone, "tone");
      if (blocks == null || blocks.isEmpty()) {
        throw new IllegalArgumentException("form group requires at least one block");
      }
      List<BlockV1> copied = new ArrayList<BlockV1>(blocks.size());
      for (BlockV1 block : blocks) {
        BlockV1 checked = Objects.requireNonNull(block, "group block");
        if (checked instanceof GroupBlockV1) {
          throw new IllegalArgumentException("nested trading form groups are not allowed");
        }
        copied.add(checked);
      }
      this.blocks = Collections.unmodifiableList(copied);
    }

    public String id() {
      return id;
    }

    public ToneV1 tone() {
      return tone;
    }

    public List<BlockV1> blocks() {
      return blocks;
    }
  }

  /** 行内单元类别。 */
  public enum CellKindV1 {
    TEXT,
    BUTTON,
    TEXT_FIELD,
    SLIDER,
    SPACER
  }

  /** 行内单元不可变规格。 */
  public static final class CellV1 {
    private final CellKindV1 kind;
    private final float weight;
    private final int minimumWidth;
    private final int fixedWidth;
    private final TextRoleV1 role;
    private final ToneV1 tone;
    private final UiTextAlignment alignment;
    private final String text;
    private final ActionV1 action;
    private final TextInputSpecV1 textInput;
    private final SliderSpecV1 slider;
    private final int colorArgb;

    private CellV1(
        CellKindV1 kind,
        float weight,
        int minimumWidth,
        int fixedWidth,
        TextRoleV1 role,
        ToneV1 tone,
        UiTextAlignment alignment,
        String text,
        ActionV1 action,
        TextInputSpecV1 textInput,
        SliderSpecV1 slider,
        int colorArgb) {
      if (!Float.isFinite(weight) || weight <= 0f || minimumWidth < 0 || fixedWidth < 0) {
        throw new IllegalArgumentException("cell weight must be positive and widths non-negative");
      }
      this.kind = Objects.requireNonNull(kind, "kind");
      this.weight = weight;
      this.minimumWidth = minimumWidth;
      this.fixedWidth = fixedWidth;
      this.role = role;
      this.tone = tone;
      this.alignment = alignment;
      this.text = text;
      this.action = action;
      this.textInput = textInput;
      this.slider = slider;
      this.colorArgb = colorArgb;
    }

    public CellKindV1 kind() {
      return kind;
    }

    public float weight() {
      return weight;
    }

    public int minimumWidth() {
      return minimumWidth;
    }

    public int fixedWidth() {
      return fixedWidth;
    }

    /** 返回锁定像素宽度的副本；零表示继续使用权重分配。 */
    public CellV1 withFixedWidth(int width) {
      return new CellV1(
          kind,
          weight,
          minimumWidth,
          width,
          role,
          tone,
          alignment,
          text,
          action,
          textInput,
          slider,
          colorArgb);
    }

    public TextRoleV1 role() {
      return role;
    }

    public ToneV1 tone() {
      return tone;
    }

    public UiTextAlignment alignment() {
      return alignment;
    }

    public String text() {
      return text;
    }

    public ActionV1 action() {
      return action;
    }

    public TextInputSpecV1 textInput() {
      return textInput;
    }

    public SliderSpecV1 slider() {
      return slider;
    }

    /** 返回显式 ARGB 颜色；零值表示沿用语义 tone。 */
    public int colorArgb() {
      return colorArgb;
    }
  }

  private final List<BlockV1> blocks;
  private final String dataChainSurface;

  public TradingFormContentV1(List<BlockV1> blocks) {
    this(blocks, "");
  }

  private TradingFormContentV1(List<BlockV1> blocks, String dataChainSurface) {
    if (blocks == null || blocks.isEmpty()) {
      throw new IllegalArgumentException("trading form requires at least one block");
    }
    List<BlockV1> copied = new ArrayList<BlockV1>(blocks.size());
    for (BlockV1 block : blocks) {
      copied.add(Objects.requireNonNull(block, "block"));
    }
    this.blocks = Collections.unmodifiableList(copied);
    this.dataChainSurface = dataChainSurface == null ? "" : dataChainSurface;
  }

  public List<BlockV1> blocks() {
    return blocks;
  }

  /** 为共享视图的数据链绑定标注语义区域；返回共享同一不可变块的轻量副本。 */
  public TradingFormContentV1 withDataChainSurface(String surface) {
    return new TradingFormContentV1(blocks, surface);
  }

  /** 返回该表单在数据链契约中的稳定语义区域；空串表示由视图按动作推导。 */
  public String dataChainSurface() {
    return dataChainSurface;
  }

  public static TextBlockV1 text(TextRoleV1 role, ToneV1 tone, String text) {
    return new TextBlockV1(
        "", role, tone, text, UiTextAlignment.LEFT, 0, Collections.<UiTextHighlightV1>emptyList());
  }

  public static TextBlockV1 text(
      TextRoleV1 role, ToneV1 tone, String text, UiTextAlignment alignment) {
    return new TextBlockV1(
        "", role, tone, text, alignment, 0, Collections.<UiTextHighlightV1>emptyList());
  }

  public static TextBlockV1 text(
      String id, TextRoleV1 role, ToneV1 tone, String text, UiTextAlignment alignment) {
    return new TextBlockV1(
        Objects.requireNonNull(id, "id"),
        role,
        tone,
        text,
        alignment,
        0,
        Collections.<UiTextHighlightV1>emptyList());
  }

  /** 创建整段使用显式 ARGB 颜色的文字块。 */
  public static TextBlockV1 text(TextRoleV1 role, ToneV1 tone, String text, int colorArgb) {
    return new TextBlockV1(
        "",
        role,
        tone,
        text,
        UiTextAlignment.LEFT,
        colorArgb,
        Collections.<UiTextHighlightV1>emptyList());
  }

  /** 创建只对多个精确子串分别着色的文字块。 */
  public static TextBlockV1 highlightedText(
      TextRoleV1 role, ToneV1 tone, String text, UiTextHighlightV1... highlights) {
    List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
    if (highlights != null) {
      Collections.addAll(copied, highlights);
    }
    return new TextBlockV1("", role, tone, text, UiTextAlignment.LEFT, 0, copied);
  }

  public static SpanV1 span(String text, ToneV1 tone) {
    return new SpanV1(text, tone);
  }

  public static InlineTextBlockV1 inlineText(
      String id, TextRoleV1 role, UiTextAlignment alignment, SpanV1... spans) {
    List<SpanV1> copied = new ArrayList<SpanV1>();
    if (spans != null) {
      Collections.addAll(copied, spans);
    }
    return new InlineTextBlockV1(Objects.requireNonNull(id, "id"), role, alignment, copied);
  }

  public static RowBlockV1 row(int height, int gap, CellV1... cells) {
    List<CellV1> list = new ArrayList<CellV1>();
    if (cells != null) {
      Collections.addAll(list, cells);
    }
    return new RowBlockV1(height, gap, list);
  }

  public static CellV1 textCell(
      TextRoleV1 role,
      ToneV1 tone,
      String text,
      float weight,
      int minimumWidth,
      UiTextAlignment alignment) {
    return new CellV1(
        CellKindV1.TEXT,
        weight,
        minimumWidth,
        0,
        Objects.requireNonNull(role, "role"),
        Objects.requireNonNull(tone, "tone"),
        Objects.requireNonNull(alignment, "alignment"),
        Objects.requireNonNull(text, "text"),
        null,
        null,
        null,
        0);
  }

  /** 创建整格使用显式 ARGB 颜色的文字单元。 */
  public static CellV1 textCell(
      TextRoleV1 role,
      ToneV1 tone,
      String text,
      float weight,
      int minimumWidth,
      UiTextAlignment alignment,
      int colorArgb) {
    return new CellV1(
        CellKindV1.TEXT,
        weight,
        minimumWidth,
        0,
        Objects.requireNonNull(role, "role"),
        Objects.requireNonNull(tone, "tone"),
        Objects.requireNonNull(alignment, "alignment"),
        Objects.requireNonNull(text, "text"),
        null,
        null,
        null,
        colorArgb);
  }

  public static CellV1 textCell(TextRoleV1 role, ToneV1 tone, String text, float weight) {
    return textCell(role, tone, text, weight, 0, UiTextAlignment.LEFT);
  }

  public static CellV1 buttonCell(ActionV1 action, float weight, int minimumWidth) {
    return new CellV1(
        CellKindV1.BUTTON,
        weight,
        minimumWidth,
        0,
        null,
        null,
        null,
        null,
        Objects.requireNonNull(action, "action"),
        null,
        null,
        0);
  }

  public static CellV1 buttonCell(ActionV1 action, float weight) {
    return buttonCell(action, weight, 24);
  }

  public static CellV1 textFieldCell(TextInputSpecV1 textInput, float weight, int minimumWidth) {
    return new CellV1(
        CellKindV1.TEXT_FIELD,
        weight,
        minimumWidth,
        0,
        null,
        null,
        null,
        null,
        null,
        Objects.requireNonNull(textInput, "textInput"),
        null,
        0);
  }

  public static CellV1 textFieldCell(TextInputSpecV1 textInput, float weight) {
    return textFieldCell(textInput, weight, 64);
  }

  public static CellV1 sliderCell(SliderSpecV1 slider, float weight, int minimumWidth) {
    return new CellV1(
        CellKindV1.SLIDER,
        weight,
        minimumWidth,
        0,
        null,
        null,
        null,
        null,
        null,
        null,
        Objects.requireNonNull(slider, "slider"),
        0);
  }

  public static CellV1 spacerCell(float weight) {
    return new CellV1(CellKindV1.SPACER, weight, 0, 0, null, null, null, null, null, null, null, 0);
  }

  public static SpacerBlockV1 spacer(int height) {
    return new SpacerBlockV1(height);
  }

  public static DividerBlockV1 divider() {
    return new DividerBlockV1();
  }

  public static SignalBalanceBlockV1 signalBalance(long bullishWeight, long bearishWeight) {
    return new SignalBalanceBlockV1(SignalBalanceContentV1.of(bullishWeight, bearishWeight));
  }

  public static GroupBlockV1 group(String id, ToneV1 tone, BlockV1... blocks) {
    List<BlockV1> copied = new ArrayList<BlockV1>();
    if (blocks != null) {
      Collections.addAll(copied, blocks);
    }
    return new GroupBlockV1(id, tone, copied);
  }

  public static GroupBlockV1 group(String id, ToneV1 tone, List<BlockV1> blocks) {
    return new GroupBlockV1(id, tone, blocks);
  }

  private static String requireText(String value, String field, int maximumLength) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain 1 to " + maximumLength + " characters");
    }
    return checked;
  }
}
