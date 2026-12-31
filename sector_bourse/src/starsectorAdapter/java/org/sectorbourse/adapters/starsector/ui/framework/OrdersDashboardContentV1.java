/*
 * 职责：为订单主工作区声明指标条、筛选条、委托卡、搜索、分批执行与悬停提示的不可变展示内容。
 * 数据流：Presenter 或预览样本把已格式化文本和真实动作写入本对象，View 只负责布局、绘制与输入。
 * 边界：不读取游戏、快照、会话或本地化资源，不计算订单状态，不执行撤单或导航。
 * 失败语义：关键列表数量、空标识或空回调在构造期拒绝，避免半接线控件进入生产树。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 订单页生产 retained 仪表盘的不可变内容。 */
public final class OrdersDashboardContentV1 {
  /** 内容语义色；最终 ARGB 始终由当前主题解析。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    ACCENT(UiSemanticToneV1.ACCENT),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING),
    SUCCESS(UiSemanticToneV1.SUCCESS);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /** 可点击筛选、页签或排序控件。 */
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
      this.id = requireText(id, "action id");
      this.label = requireText(label, "action label");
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

  /** 搜索框的文本与提交事件端口。 */
  public interface SearchListenerV1 {
    void changed(String value);

    void submitted(String value);

    void cancelled();
  }

  /** 订单筛选条中的真实搜索框配置。 */
  public static final class SearchV1 {
    private final String id;
    private final String initialText;
    private final String placeholder;
    private final boolean enabled;
    private final boolean initialFocused;
    private final SearchListenerV1 listener;

    public SearchV1(
        String id,
        String initialText,
        String placeholder,
        boolean enabled,
        boolean initialFocused,
        SearchListenerV1 listener) {
      this.id = requireText(id, "search id");
      this.initialText = initialText == null ? "" : initialText;
      this.placeholder = placeholder == null ? "" : placeholder;
      this.enabled = enabled;
      this.initialFocused = initialFocused;
      this.listener = Objects.requireNonNull(listener, "search listener");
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

    public boolean enabled() {
      return enabled;
    }

    public boolean initialFocused() {
      return initialFocused;
    }

    public SearchListenerV1 listener() {
      return listener;
    }
  }

  /** 顶部指标卡中的单条已格式化读数。 */
  public static final class MetricV1 {
    private final String label;
    private final String value;
    private final String baseline;
    private final ToneV1 valueTone;

    public MetricV1(String label, String value, String baseline, ToneV1 valueTone) {
      this.label = requireText(label, "metric label");
      this.value = requireText(value, "metric value");
      this.baseline = baseline == null ? "" : baseline;
      this.valueTone = Objects.requireNonNull(valueTone, "metric tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public String baseline() {
      return baseline;
    }

    public ToneV1 valueTone() {
      return valueTone;
    }
  }

  /** 悬停委托卡时展示的固定五项详情。 */
  public static final class TooltipV1 {
    private final String title;
    private final String value;
    private final String line1;
    private final String line2;
    private final String line3;

    public TooltipV1(String title, String value, String line1, String line2, String line3) {
      this.title = requireText(title, "tooltip title");
      this.value = requireText(value, "tooltip value");
      this.line1 = requireText(line1, "tooltip line1");
      this.line2 = requireText(line2, "tooltip line2");
      this.line3 = requireText(line3, "tooltip line3");
    }

    public String title() {
      return title;
    }

    public String value() {
      return value;
    }

    public String line1() {
      return line1;
    }

    public String line2() {
      return line2;
    }

    public String line3() {
      return line3;
    }
  }

  /** 双列滚动区中的单张委托卡。 */
  public static final class OrderCardV1 {
    private final String orderId;
    private final String sideLabel;
    private final ToneV1 sideTone;
    private final String companyName;
    private final int companyColorArgb;
    private final String typeLabel;
    private final String progressText;
    private final String priceText;
    private final String statusLabel;
    private final ToneV1 statusTone;
    private final float progressFraction;
    private final ToneV1 progressTone;
    private final String footerLeft;
    private final String footerRight;
    private final boolean selected;
    private final TooltipV1 tooltip;
    private final Runnable selectionAction;

    public OrderCardV1(
        String orderId,
        String sideLabel,
        ToneV1 sideTone,
        String companyName,
        int companyColorArgb,
        String typeLabel,
        String progressText,
        String priceText,
        String statusLabel,
        ToneV1 statusTone,
        float progressFraction,
        ToneV1 progressTone,
        String footerLeft,
        String footerRight,
        boolean selected,
        TooltipV1 tooltip,
        Runnable selectionAction) {
      this.orderId = requireText(orderId, "order id");
      this.sideLabel = requireText(sideLabel, "side label");
      this.sideTone = Objects.requireNonNull(sideTone, "side tone");
      this.companyName = requireText(companyName, "company name");
      this.companyColorArgb = companyColorArgb;
      this.typeLabel = requireText(typeLabel, "type label");
      this.progressText = requireText(progressText, "progress text");
      this.priceText = requireText(priceText, "price text");
      this.statusLabel = requireText(statusLabel, "status label");
      this.statusTone = Objects.requireNonNull(statusTone, "status tone");
      if (!Float.isFinite(progressFraction)) {
        throw new IllegalArgumentException("progress fraction must be finite");
      }
      this.progressFraction = Math.max(0f, Math.min(1f, progressFraction));
      this.progressTone = Objects.requireNonNull(progressTone, "progress tone");
      this.footerLeft = footerLeft == null ? "" : footerLeft;
      this.footerRight = footerRight == null ? "" : footerRight;
      this.selected = selected;
      this.tooltip = Objects.requireNonNull(tooltip, "tooltip");
      this.selectionAction = Objects.requireNonNull(selectionAction, "selection action");
    }

    public String orderId() {
      return orderId;
    }

    public String sideLabel() {
      return sideLabel;
    }

    public ToneV1 sideTone() {
      return sideTone;
    }

    public String companyName() {
      return companyName;
    }

    public int companyColorArgb() {
      return companyColorArgb;
    }

    public String typeLabel() {
      return typeLabel;
    }

    public String progressText() {
      return progressText;
    }

    public String priceText() {
      return priceText;
    }

    public String statusLabel() {
      return statusLabel;
    }

    public ToneV1 statusTone() {
      return statusTone;
    }

    public float progressFraction() {
      return progressFraction;
    }

    public ToneV1 progressTone() {
      return progressTone;
    }

    public String footerLeft() {
      return footerLeft;
    }

    public String footerRight() {
      return footerRight;
    }

    public boolean selected() {
      return selected;
    }

    public TooltipV1 tooltip() {
      return tooltip;
    }

    public void select() {
      selectionAction.run();
    }
  }

  /** 分批执行时间线上的单个日期节点。 */
  public static final class TimelinePointV1 {
    private final String dayLabel;
    private final String stateLabel;
    private final ToneV1 tone;

    public TimelinePointV1(String dayLabel, String stateLabel, ToneV1 tone) {
      this.dayLabel = requireText(dayLabel, "timeline day");
      this.stateLabel = requireText(stateLabel, "timeline state");
      this.tone = Objects.requireNonNull(tone, "timeline tone");
    }

    public String dayLabel() {
      return dayLabel;
    }

    public String stateLabel() {
      return stateLabel;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 底部执行节奏面板；历史页或无可展示订单时可为 null。 */
  public static final class ExecutionV1 {
    private final String title;
    private final String subtitle;
    private final String limitBadge;
    private final List<TimelinePointV1> timeline;
    private final float progressFraction;
    private final String progressLabel;

    public ExecutionV1(
        String title,
        String subtitle,
        String limitBadge,
        List<TimelinePointV1> timeline,
        float progressFraction,
        String progressLabel) {
      this.title = requireText(title, "execution title");
      this.subtitle = subtitle == null ? "" : subtitle;
      this.limitBadge = limitBadge == null ? "" : limitBadge;
      if (!Float.isFinite(progressFraction)) {
        throw new IllegalArgumentException("execution progress must be finite");
      }
      this.progressFraction = Math.max(0f, Math.min(1f, progressFraction));
      this.progressLabel = progressLabel == null ? "" : progressLabel;
      List<TimelinePointV1> copied = new ArrayList<TimelinePointV1>();
      if (timeline != null) {
        for (TimelinePointV1 point : timeline) {
          copied.add(Objects.requireNonNull(point, "timeline point"));
        }
      }
      if (copied.size() > 5) {
        copied = new ArrayList<TimelinePointV1>(copied.subList(copied.size() - 5, copied.size()));
      }
      this.timeline = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public String subtitle() {
      return subtitle;
    }

    public String limitBadge() {
      return limitBadge;
    }

    public List<TimelinePointV1> timeline() {
      return timeline;
    }

    public float progressFraction() {
      return progressFraction;
    }

    public String progressLabel() {
      return progressLabel;
    }
  }

  private final boolean history;
  private final List<MetricV1> metrics;
  private final List<ActionV1> viewTabs;
  private final List<ActionV1> filters;
  private final SearchV1 search;
  private final ActionV1 recentAction;
  private final String listTitle;
  private final String listCountLabel;
  private final String listHint;
  private final List<OrderCardV1> cards;
  private final ExecutionV1 execution;
  private final String emptyMessage;

  public OrdersDashboardContentV1(
      boolean history,
      List<MetricV1> metrics,
      List<ActionV1> viewTabs,
      List<ActionV1> filters,
      SearchV1 search,
      ActionV1 recentAction,
      String listTitle,
      String listCountLabel,
      String listHint,
      List<OrderCardV1> cards,
      ExecutionV1 execution,
      String emptyMessage) {
    this.history = history;
    if (metrics == null || metrics.size() != 4) {
      throw new IllegalArgumentException("orders dashboard requires four metrics");
    }
    if (viewTabs == null || viewTabs.size() != 2) {
      throw new IllegalArgumentException("orders dashboard requires activity and history tabs");
    }
    if (filters == null || filters.size() > 5) {
      throw new IllegalArgumentException("orders dashboard supports at most five filters");
    }
    this.metrics = copy(metrics, "metric");
    this.viewTabs = copy(viewTabs, "view tab");
    this.filters = copy(filters, "filter");
    this.search = Objects.requireNonNull(search, "search");
    this.recentAction = Objects.requireNonNull(recentAction, "recent action");
    this.listTitle = requireText(listTitle, "list title");
    this.listCountLabel = requireText(listCountLabel, "list count");
    this.listHint = listHint == null ? "" : listHint;
    this.cards = copy(cards == null ? Collections.<OrderCardV1>emptyList() : cards, "order card");
    this.execution = execution;
    this.emptyMessage = emptyMessage == null ? "" : emptyMessage;
    if (history && execution != null) {
      throw new IllegalArgumentException("history dashboard must not carry execution rhythm");
    }
  }

  public boolean history() {
    return history;
  }

  public List<MetricV1> metrics() {
    return metrics;
  }

  public List<ActionV1> viewTabs() {
    return viewTabs;
  }

  public List<ActionV1> filters() {
    return filters;
  }

  public SearchV1 search() {
    return search;
  }

  public ActionV1 recentAction() {
    return recentAction;
  }

  public String listTitle() {
    return listTitle;
  }

  public String listCountLabel() {
    return listCountLabel;
  }

  public String listHint() {
    return listHint;
  }

  public List<OrderCardV1> cards() {
    return cards;
  }

  public ExecutionV1 execution() {
    return execution;
  }

  public String emptyMessage() {
    return emptyMessage;
  }

  private static <T> List<T> copy(List<T> values, String label) {
    List<T> copied = new ArrayList<T>(values.size());
    for (T value : values) {
      copied.add(Objects.requireNonNull(value, label));
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
