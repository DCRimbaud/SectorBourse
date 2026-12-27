/*
 * 职责：声明公司研究左栏的搜索、筛选动作、真实列头、分页、可见行、状态色和空状态。
 * 输入/输出：业务层输出已格式化玩家文案、语义色、稳定选择键与回调；共享视图输出单一 retained 子树。
 * 不变量：过滤动作与行身份唯一；搜索上限固定；行只包含当前页可见预算；视图不重新格式化业务数据。
 * 边界：不读取运行时、不执行搜索/筛选/选择，也不创建原生 Tooltip 或第二套命中。
 * 失败语义：空身份、重复 ID、非法尺寸/文本、缺少搜索规格或超过槽位上限在构造期拒绝。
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
  private static final int MAX_ROWS = 64;

  /** 行状态与动作文字使用的语义色。 */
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

  /** 页码文本和左右翻页动作。 */
  public static final class PagerV1 {
    private final String pageText;
    private final boolean previousEnabled;
    private final boolean nextEnabled;
    private final Runnable previousActivation;
    private final Runnable nextActivation;

    public PagerV1(
        String pageText,
        boolean previousEnabled,
        boolean nextEnabled,
        Runnable previousActivation,
        Runnable nextActivation) {
      this.pageText = optionalText(pageText, "page text", 24);
      this.previousEnabled = previousEnabled;
      this.nextEnabled = nextEnabled;
      this.previousActivation = Objects.requireNonNull(previousActivation, "previous activation");
      this.nextActivation = Objects.requireNonNull(nextActivation, "next activation");
    }

    public String pageText() {
      return pageText;
    }

    public boolean previousEnabled() {
      return previousEnabled;
    }

    public boolean nextEnabled() {
      return nextEnabled;
    }

    public Runnable previousActivation() {
      return previousActivation;
    }

    public Runnable nextActivation() {
      return nextActivation;
    }
  }

  /** 一行具有稳定选择键、玩家名称、生命周期状态和显式选择动作。 */
  public static final class RowV1 {
    private final String id;
    private final String name;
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
      this(id, name, statusText, statusTone, selected, CompanyNameColorV1.UNSET_ARGB, activation);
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
      this.id = requireText(id, "row id", 160);
      this.name = requireText(name, "row name", 240);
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

  /** 受控 builder，默认不创建行、筛选动作或分页。 */
  public static final class BuilderV1 {
    private String title = "";
    private String countText = "";
    private String nameHeader = "";
    private String statusHeader = "";
    private String emptyMessage = "";
    private SearchV1 search;
    private List<ActionV1> filters = Collections.emptyList();
    private ActionV1 clearAction;
    private PagerV1 pager;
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

    public BuilderV1 pager(PagerV1 value) {
      pager = value;
      return this;
    }

    public BuilderV1 rows(List<RowV1> value) {
      List<RowV1> copied = new ArrayList<RowV1>();
      if (value != null) {
        if (value.size() > MAX_ROWS) {
          throw new IllegalArgumentException("company rail supports at most " + MAX_ROWS + " rows");
        }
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
  private final ActionV1 clearAction;
  private final PagerV1 pager;
  private final List<RowV1> rows;

  private CompanyRailContentV1(BuilderV1 builder) {
    search = Objects.requireNonNull(builder.search, "search");
    title = builder.title;
    countText = builder.countText;
    nameHeader = builder.nameHeader;
    statusHeader = builder.statusHeader;
    emptyMessage = builder.emptyMessage;
    filters = builder.filters;
    clearAction = builder.clearAction;
    pager = builder.pager;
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

  public ActionV1 clearAction() {
    return clearAction;
  }

  public PagerV1 pager() {
    return pager;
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
