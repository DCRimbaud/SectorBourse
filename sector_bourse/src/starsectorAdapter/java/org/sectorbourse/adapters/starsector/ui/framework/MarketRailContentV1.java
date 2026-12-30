/*
 * 职责：声明左侧自选/股票轨道的标题、页签、排序控制、真实列头、滚动窗口、双行信息与动作。
 * 输入/输出：业务层输出已格式化玩家文案、语义色、稳定 ID 与回调；共享视图输出单一 retained 子树。
 * 不变量：动作 ID 与行 ID 唯一；行名、价格、附加信息与涨跌均为玩家文案；视图只持有固定可见行槽。
 * 边界：不测量、不布局、不读取运行时、不执行筛选/排序/交易，也不创建原生 Tooltip 或第二套命中。
 * 失败语义：空身份、非法尺寸/坐标、重复 ID 或空回调在构造期拒绝。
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
import org.sectorbourse.ui.CompanyNameColorV1;

/** 交易和行情页左侧自选/股票轨道共用的不可变内容规格。 */
public final class MarketRailContentV1 {
  private static final int MAX_TABS = 4;
  private static final int MAX_CONTROLS = 4;

  /** 行文字与交互强调色。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    ACCENT(UiSemanticToneV1.ACCENT),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /** 页签、排序动作的稳定身份和回调。 */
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

  /** 一个具有稳定身份、双行行情信息与可选动作的行。 */
  public static final class RowV1 {
    private final String id;
    private final String name;
    private final String priceText;
    private final String metaText;
    private final String changeText;
    private final String assetTag;
    private final ToneV1 assetTone;
    private final ToneV1 tone;
    private final int nameColorArgb;
    private final boolean selected;
    private final boolean watched;
    private final Runnable selectActivation;
    private final Runnable toggleWatchlistActivation;

    public RowV1(
        String id,
        String name,
        String priceText,
        String metaText,
        String changeText,
        ToneV1 tone,
        boolean selected,
        boolean watched,
        Runnable selectActivation,
        Runnable toggleWatchlistActivation) {
      this(
          id,
          name,
          priceText,
          metaText,
          changeText,
          tone,
          "",
          ToneV1.ACCENT,
          selected,
          watched,
          CompanyNameColorV1.UNSET_ARGB,
          selectActivation,
          toggleWatchlistActivation);
    }

    /** 创建带资产类别标签的双行条目，标签与正文分别着色并保持单行。 */
    public RowV1(
        String id,
        String name,
        String priceText,
        String metaText,
        String changeText,
        ToneV1 tone,
        String assetTag,
        ToneV1 assetTone,
        boolean selected,
        boolean watched,
        Runnable selectActivation,
        Runnable toggleWatchlistActivation) {
      this(
          id,
          name,
          priceText,
          metaText,
          changeText,
          tone,
          assetTag,
          assetTone,
          selected,
          watched,
          CompanyNameColorV1.UNSET_ARGB,
          selectActivation,
          toggleWatchlistActivation);
    }

    /** 创建带独立公司名颜色的双行条目；其余字段仍按原语义色和选中态绘制。 */
    public RowV1(
        String id,
        String name,
        String priceText,
        String metaText,
        String changeText,
        ToneV1 tone,
        String assetTag,
        ToneV1 assetTone,
        boolean selected,
        boolean watched,
        int nameColorArgb,
        Runnable selectActivation,
        Runnable toggleWatchlistActivation) {
      this.id = requireText(id, "row id", 120);
      this.name = requireText(name, "row name", 240);
      this.priceText = optionalText(priceText, "row price text", 48);
      this.metaText = optionalText(metaText, "row meta text", 120);
      this.changeText = optionalText(changeText, "row change text", 48);
      if (assetTag != null && assetTag.length() > 16) {
        throw new IllegalArgumentException("row asset tag must contain at most 16 characters");
      }
      this.assetTag = assetTag == null ? "" : assetTag;
      this.assetTone = Objects.requireNonNull(assetTone, "assetTone");
      this.tone = Objects.requireNonNull(tone, "tone");
      this.nameColorArgb = nameColorArgb;
      this.selected = selected;
      this.watched = watched;
      this.selectActivation = Objects.requireNonNull(selectActivation, "select activation");
      this.toggleWatchlistActivation =
          Objects.requireNonNull(toggleWatchlistActivation, "toggle activation");
    }

    public String id() {
      return id;
    }

    public String name() {
      return name;
    }

    public String priceText() {
      return priceText;
    }

    public String metaText() {
      return metaText;
    }

    public String changeText() {
      return changeText;
    }

    public String assetTag() {
      return assetTag;
    }

    public ToneV1 assetTone() {
      return assetTone;
    }

    public ToneV1 tone() {
      return tone;
    }

    /** 返回公司名独立色；零值表示沿用原有选中/正文色规则。 */
    public int nameColorArgb() {
      return nameColorArgb;
    }

    public boolean selected() {
      return selected;
    }

    public boolean watched() {
      return watched;
    }

    public Runnable selectActivation() {
      return selectActivation;
    }

    public Runnable toggleWatchlistActivation() {
      return toggleWatchlistActivation;
    }
  }

  /** 受控 builder，默认不创建页签、控制、滚动窗口或行。 */
  public static final class BuilderV1 {
    private String title = "";
    private String countText = "";
    private String nameHeader = "";
    private String priceHeader = "";
    private String changeHeader = "";
    private String emptyMessage = "";
    private List<ActionV1> tabs = Collections.emptyList();
    private List<ActionV1> controls = Collections.emptyList();
    private RailScrollV1 scroll;
    private List<RowV1> rows = Collections.emptyList();

    public BuilderV1 title(String value) {
      title = optionalText(value, "title", 80);
      return this;
    }

    public BuilderV1 countText(String value) {
      countText = optionalText(value, "count text", 24);
      return this;
    }

    public BuilderV1 columns(String name, String price, String change) {
      nameHeader = optionalText(name, "name header", 32);
      priceHeader = optionalText(price, "price header", 32);
      changeHeader = optionalText(change, "change header", 32);
      return this;
    }

    public BuilderV1 emptyMessage(String value) {
      emptyMessage = optionalText(value, "empty message", 320);
      return this;
    }

    public BuilderV1 tabs(List<ActionV1> value) {
      tabs = copyActions(value, "tab");
      if (tabs.size() > MAX_TABS) {
        throw new IllegalArgumentException("market rail supports at most " + MAX_TABS + " tabs");
      }
      return this;
    }

    public BuilderV1 controls(List<ActionV1> value) {
      controls = copyActions(value, "control");
      if (controls.size() > MAX_CONTROLS) {
        throw new IllegalArgumentException(
            "market rail supports at most " + MAX_CONTROLS + " controls");
      }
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

    public MarketRailContentV1 build() {
      return new MarketRailContentV1(this);
    }
  }

  private final String title;
  private final String countText;
  private final String nameHeader;
  private final String priceHeader;
  private final String changeHeader;
  private final String emptyMessage;
  private final List<ActionV1> tabs;
  private final List<ActionV1> controls;
  private final RailScrollV1 scroll;
  private final List<RowV1> rows;

  private MarketRailContentV1(BuilderV1 builder) {
    title = builder.title;
    countText = builder.countText;
    nameHeader = builder.nameHeader;
    priceHeader = builder.priceHeader;
    changeHeader = builder.changeHeader;
    emptyMessage = builder.emptyMessage;
    tabs = builder.tabs;
    controls = builder.controls;
    scroll = builder.scroll;
    rows = builder.rows;
    validateGeneratedIds();
    if (rows.isEmpty() && emptyMessage.isEmpty()) {
      throw new IllegalArgumentException("empty market rail requires a readable message");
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

  public String priceHeader() {
    return priceHeader;
  }

  public String changeHeader() {
    return changeHeader;
  }

  public String emptyMessage() {
    return emptyMessage;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The content spec owns immutable action lists exposed to retained views.")
  public List<ActionV1> tabs() {
    return tabs;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The content spec owns immutable action lists exposed to retained views.")
  public List<ActionV1> controls() {
    return controls;
  }

  public RailScrollV1 scroll() {
    return scroll;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The content spec owns immutable row lists exposed to retained views.")
  public List<RowV1> rows() {
    return rows;
  }

  private void validateGeneratedIds() {
    Set<String> ids = new HashSet<String>();
    for (ActionV1 tab : tabs) {
      if (!ids.add(tab.id())) {
        throw new IllegalArgumentException("duplicate market rail action id: " + tab.id());
      }
    }
    for (ActionV1 control : controls) {
      if (!ids.add(control.id())) {
        throw new IllegalArgumentException("duplicate market rail action id: " + control.id());
      }
    }
    Set<String> rowIds = new HashSet<String>();
    for (RowV1 row : rows) {
      if (!rowIds.add(row.id())) {
        throw new IllegalArgumentException("duplicate market rail row id: " + row.id());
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
    if (checked.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain at most " + maximumLength + " characters");
    }
    return checked;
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
