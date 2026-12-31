/*
 * 职责：声明公司研究左栏的搜索、筛选按钮、选中筛选摘要、真实列头、滚动窗口、可见行和空状态。
 * 输入/输出：业务层输出已格式化玩家文案、语义色、稳定选择键与回调；共享视图输出单一 retained 子树。
 * 不变量：过滤动作与行身份唯一；按钮标签保持稳定；选中值由独立摘要组件承载；行只包含当前可见窗口。
 * 边界：不读取运行时、不执行搜索/筛选/选择，也不创建原生 Tooltip 或第二套命中。
 * 失败语义：空身份、重复 ID、非法尺寸/文本或缺少搜索规格在构造期拒绝。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.sectorbourse.ui.CompanyNameColorV1;

/** 公司研究左栏与 Java2D 示意共用的不可变内容规格。 */
public final class CompanyRailContentV1 {
  public static final int MAXIMUM_SEARCH_CODE_POINTS = 48;
  private static final int MAX_FILTERS = 3;

  /** 行状态与动作文字使用的语义色。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    ACCENT(UiSemanticToneV1.ACCENT),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING),
    SUCCESS(UiSemanticToneV1.SUCCESS),
    CRITICAL(UiSemanticToneV1.CRITICAL);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /** 势力、行业、状态或清除筛选的稳定身份和回调。 */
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
      this.label = requireText(label, "action label", 80);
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

  /** 搜索框占位、稳定回调身份、初始文本和应用动作。 */
  public static final class SearchV1 {
    private final String id;
    private final String initialText;
    private final String placeholder;
    private final String applyLabel;
    private final boolean applyEnabled;
    private final Runnable applyActivation;
    private final Consumer<String> changed;
    private final Consumer<String> submitted;
    private final Runnable cancelled;

    public SearchV1(
        String id,
        String initialText,
        String placeholder,
        String applyLabel,
        boolean applyEnabled,
        Runnable applyActivation,
        Consumer<String> changed,
        Consumer<String> submitted,
        Runnable cancelled) {
      this.id = requireText(id, "search id", 64);
      this.initialText = optionalText(initialText, "search text", MAXIMUM_SEARCH_CODE_POINTS);
      this.placeholder = requireText(placeholder, "search placeholder", 120);
      this.applyLabel = requireText(applyLabel, "search apply label", 40);
      this.applyEnabled = applyEnabled;
      this.applyActivation = Objects.requireNonNull(applyActivation, "search apply activation");
      this.changed = Objects.requireNonNull(changed, "search changed callback");
      this.submitted = Objects.requireNonNull(submitted, "search submitted callback");
      this.cancelled = Objects.requireNonNull(cancelled, "search cancelled callback");
    }

    public String id() {
      return id;
    }

    public String initialText() {
      return initialText;
    }

    public String placeholder() {
      return placeholder;
    }

    public String applyLabel() {
      return applyLabel;
    }

    public boolean applyEnabled() {
      return applyEnabled;
    }

    public Runnable applyActivation() {
      return applyActivation;
    }

    public Consumer<String> changed() {
      return changed;
    }

    public Consumer<String> submitted() {
      return submitted;
    }

    public Runnable cancelled() {
      return cancelled;
    }
  }

  /** 一条不可点击的当前筛选摘要，整行显示固定标签与已选值。 */
  public static final class SelectionV1 {
    private final String id;
    private final String label;
    private final String value;
    private final ToneV1 tone;

    public SelectionV1(String id, String label, String value, ToneV1 tone) {
      this.id = requireText(id, "selection id", 64);
      this.label = requireText(label, "selection label", 64);
      this.value = requireText(value, "selection value", 160);
      this.tone = Objects.requireNonNull(tone, "tone");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 一行具有稳定选择键、玩家名称、生命周期状态和显式选择动作。 */
  public static final class RowV1 {
    private final String id;
    private final String name;
    private final String subtitle;
    private final String statusText;
    private final ToneV1 statusTone;
    private final int nameColorArgb;
    private final boolean selected;
    private final Runnable activation;

    public RowV1(
        String id,
        String name,
        String statusText,
        ToneV1 statusTone,
        boolean selected,
        Runnable activation) {
      this(
          id,
          name,
          "",
          statusText,
          statusTone,
          selected,
          CompanyNameColorV1.UNSET_ARGB,
          activation);
    }

    /** 创建带独立公司名颜色的行；状态列与选中背景保持原有规则。 */
    public RowV1(
        String id,
        String name,
        String statusText,
        ToneV1 statusTone,
        boolean selected,
        int nameColorArgb,
        Runnable activation) {
      this(id, name, "", statusText, statusTone, selected, nameColorArgb, activation);
    }

    /** 创建带次行摘要（代码、行业或势力）的双行公司条目。 */
    public RowV1(
        String id,
        String name,
        String subtitle,
        String statusText,
        ToneV1 statusTone,
        boolean selected,
        int nameColorArgb,
        Runnable activation) {
      this.id = requireText(id, "row id", 160);
      this.name = requireText(name, "row name", 240);
      this.subtitle = optionalText(subtitle == null ? "" : subtitle, "row subtitle", 160);
      this.statusText = requireText(statusText, "row status", 48);
      this.statusTone = Objects.requireNonNull(statusTone, "status tone");
      this.nameColorArgb = nameColorArgb;
      this.selected = selected;
      this.activation = Objects.requireNonNull(activation, "row activation");
    }

    public String id() {
      return id;
    }

    public String name() {
      return name;
    }

    public String subtitle() {
      return subtitle;
    }

    public String statusText() {
      return statusText;
    }

    public ToneV1 statusTone() {
      return statusTone;
    }

    /** 返回公司名独立色；零值表示沿用原有选中/正文色规则。 */
    public int nameColorArgb() {
      return nameColorArgb;
    }

    public boolean selected() {
      return selected;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 受控 builder，默认不创建行、筛选动作、摘要或滚动窗口。 */
  public static final class BuilderV1 {
    private String title = "";
    private String countText = "";
    private String nameHeader = "";
    private String statusHeader = "";
    private String emptyMessage = "";
    private SearchV1 search;
    private List<ActionV1> filters = Collections.emptyList();
    private List<SelectionV1> selections = Collections.emptyList();
    private ActionV1 clearAction;
    private RailScrollV1 scroll;
    private List<RowV1> rows = Collections.emptyList();

    public BuilderV1 title(String value) {
      title = optionalText(value, "title", 80);
      return this;
    }

    public BuilderV1 countText(String value) {
      countText = optionalText(value, "count text", 32);
      return this;
    }

    public BuilderV1 columns(String name, String status) {
      nameHeader = optionalText(name, "name header", 32);
      statusHeader = optionalText(status, "status header", 32);
      return this;
    }

    public BuilderV1 emptyMessage(String value) {
      emptyMessage = optionalText(value, "empty message", 360);
      return this;
    }

    public BuilderV1 search(SearchV1 value) {
      search = Objects.requireNonNull(value, "search");
      return this;
    }

    public BuilderV1 filters(List<ActionV1> value) {
      List<ActionV1> copied = copyActions(value, "filter");
      if (copied.size() > MAX_FILTERS) {
        throw new IllegalArgumentException(
            "company rail supports at most " + MAX_FILTERS + " filters");
      }
      filters = copied;
      return this;
    }

    public BuilderV1 clearAction(ActionV1 value) {
      clearAction = value;
      return this;
    }

    public BuilderV1 selections(List<SelectionV1> value) {
      List<SelectionV1> copied = new ArrayList<SelectionV1>();
      if (value != null) {
        for (SelectionV1 selection : value) {
          copied.add(Objects.requireNonNull(selection, "selection"));
        }
      }
      selections = Collections.unmodifiableList(copied);
      return this;
    }

    public BuilderV1 scroll(RailScrollV1 value) {
      scroll = value;
      return this;
    }

    public BuilderV1 rows(List<RowV1> value) {
      List<RowV1> copied = new ArrayList<RowV1>();
      if (value != null) {
        for (RowV1 row : value) {
          copied.add(Objects.requireNonNull(row, "row"));
        }
      }
      rows = Collections.unmodifiableList(copied);
      return this;
    }

    public CompanyRailContentV1 build() {
      return new CompanyRailContentV1(this);
    }
  }

  private final String title;
  private final String countText;
  private final String nameHeader;
  private final String statusHeader;
  private final String emptyMessage;
  private final SearchV1 search;
  private final List<ActionV1> filters;
  private final List<SelectionV1> selections;
  private final ActionV1 clearAction;
  private final RailScrollV1 scroll;
  private final List<RowV1> rows;

  private CompanyRailContentV1(BuilderV1 builder) {
    search = Objects.requireNonNull(builder.search, "search");
    title = builder.title;
    countText = builder.countText;
    nameHeader = builder.nameHeader;
    statusHeader = builder.statusHeader;
    emptyMessage = builder.emptyMessage;
    filters = builder.filters;
    selections = builder.selections;
    clearAction = builder.clearAction;
    scroll = builder.scroll;
    rows = builder.rows;
    validateIds();
    if (rows.isEmpty() && emptyMessage.isEmpty()) {
      throw new IllegalArgumentException("empty company rail requires a readable message");
    }
  }

  public static BuilderV1 builder() {
    return new BuilderV1();
  }

  public String title() {
    return title;
  }

  public String countText() {
    return countText;
  }

  public String nameHeader() {
    return nameHeader;
  }

  public String statusHeader() {
    return statusHeader;
  }

  public String emptyMessage() {
    return emptyMessage;
  }

  public SearchV1 search() {
    return search;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The content spec owns immutable filter actions exposed to retained views.")
  public List<ActionV1> filters() {
    return filters;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The content spec owns immutable active filter summaries for retained views.")
  public List<SelectionV1> selections() {
    return selections;
  }

  public ActionV1 clearAction() {
    return clearAction;
  }

  public RailScrollV1 scroll() {
    return scroll;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The content spec owns immutable rows exposed to retained views.")
  public List<RowV1> rows() {
    return rows;
  }

  private void validateIds() {
    Set<String> actionIds = new HashSet<String>();
    for (ActionV1 filter : filters) {
      if (!actionIds.add(filter.id())) {
        throw new IllegalArgumentException("duplicate company rail action id: " + filter.id());
      }
    }
    if (clearAction != null && !actionIds.add(clearAction.id())) {
      throw new IllegalArgumentException("duplicate company rail action id: " + clearAction.id());
    }
    Set<String> selectionIds = new HashSet<String>();
    for (SelectionV1 selection : selections) {
      if (!selectionIds.add(selection.id())) {
        throw new IllegalArgumentException(
            "duplicate company rail selection id: " + selection.id());
      }
    }
    Set<String> rowIds = new HashSet<String>();
    for (RowV1 row : rows) {
      if (!rowIds.add(row.id())) {
        throw new IllegalArgumentException("duplicate company rail row id: " + row.id());
      }
    }
  }

  private static List<ActionV1> copyActions(List<ActionV1> values, String kind) {
    if (values == null) {
      return Collections.emptyList();
    }
    List<ActionV1> copied = new ArrayList<ActionV1>(values.size());
    for (ActionV1 value : values) {
      copied.add(Objects.requireNonNull(value, kind));
    }
    return Collections.unmodifiableList(copied);
  }

  private static String optionalText(String value, String field, int maximumLength) {
    String checked = value == null ? "" : value;
    for (int offset = 0; offset < checked.length(); ) {
      int codePoint = checked.codePointAt(offset);
      if (Character.isISOControl(codePoint) || codePoint < ' ') {
        throw new IllegalArgumentException(field + " must not contain control characters");
      }
      offset += Character.charCount(codePoint);
    }
    if (checked.codePointCount(0, checked.length()) > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain at most " + maximumLength + " code points");
    }
    return checked;
  }

  private static String requireText(String value, String field, int maximumLength) {
    String checked = Objects.requireNonNull(value, field).trim();
    optionalText(checked, field, maximumLength);
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(field + " must contain at least 1 code point");
    }
    return checked;
  }
}
