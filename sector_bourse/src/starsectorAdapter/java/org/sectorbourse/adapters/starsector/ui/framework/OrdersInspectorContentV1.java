/*
 * 职责：声明订单右侧检查器的委托详情、价格路径、执行约束、切片记录和底部动作。
 * 边界：只承载已格式化内容与动作回调，不读取快照、不计算订单状态、不直接撤销委托。
 * 失败语义：有选中委托时缺少任一详情分区即拒绝构造；无选中时返回明确的空提示。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 订单检查器的不可变内容树；活动与历史共用一个结构。 */
public final class OrdersInspectorContentV1 {
  /** 一个标签在左、数值在右的只读字段。 */
  public static final class KeyValueV1 {
    private final String label;
    private final String value;
    private final OrdersDashboardContentV1.ToneV1 valueTone;

    public KeyValueV1(String label, String value, OrdersDashboardContentV1.ToneV1 valueTone) {
      this.label = requireText(label, "field label");
      this.value = requireText(value, "field value");
      this.valueTone = Objects.requireNonNull(valueTone, "field tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public OrdersDashboardContentV1.ToneV1 valueTone() {
      return valueTone;
    }
  }

  /** 顶部委托摘要。 */
  public static final class DetailsV1 {
    private final String title;
    private final String statusLabel;
    private final OrdersDashboardContentV1.ToneV1 statusTone;
    private final String companyName;
    private final int companyColorArgb;
    private final String sideLabel;
    private final OrdersDashboardContentV1.ToneV1 sideTone;
    private final String typeLabel;
    private final String progressLabel;
    private final String remainingLabel;
    private final float progressFraction;
    private final List<KeyValueV1> fields;

    public DetailsV1(
        String title,
        String statusLabel,
        OrdersDashboardContentV1.ToneV1 statusTone,
        String companyName,
        int companyColorArgb,
        String sideLabel,
        OrdersDashboardContentV1.ToneV1 sideTone,
        String typeLabel,
        String progressLabel,
        String remainingLabel,
        float progressFraction,
        List<KeyValueV1> fields) {
      this.title = requireText(title, "details title");
      this.statusLabel = requireText(statusLabel, "status label");
      this.statusTone = Objects.requireNonNull(statusTone, "status tone");
      this.companyName = requireText(companyName, "company name");
      this.companyColorArgb = companyColorArgb;
      this.sideLabel = requireText(sideLabel, "side label");
      this.sideTone = Objects.requireNonNull(sideTone, "side tone");
      this.typeLabel = requireText(typeLabel, "type label");
      this.progressLabel = requireText(progressLabel, "progress label");
      this.remainingLabel = requireText(remainingLabel, "remaining label");
      if (!Float.isFinite(progressFraction)) {
        throw new IllegalArgumentException("progress fraction must be finite");
      }
      this.progressFraction = Math.max(0f, Math.min(1f, progressFraction));
      if (fields == null || fields.size() != 6) {
        throw new IllegalArgumentException("details require six key/value fields");
      }
      this.fields = copy(fields, "detail field");
    }

    public String title() {
      return title;
    }

    public String statusLabel() {
      return statusLabel;
    }

    public OrdersDashboardContentV1.ToneV1 statusTone() {
      return statusTone;
    }

    public String companyName() {
      return companyName;
    }

    public int companyColorArgb() {
      return companyColorArgb;
    }

    public String sideLabel() {
      return sideLabel;
    }

    public OrdersDashboardContentV1.ToneV1 sideTone() {
      return sideTone;
    }

    public String typeLabel() {
      return typeLabel;
    }

    public String progressLabel() {
      return progressLabel;
    }

    public String remainingLabel() {
      return remainingLabel;
    }

    public float progressFraction() {
      return progressFraction;
    }

    public List<KeyValueV1> fields() {
      return fields;
    }
  }

  /** 价格路径图：最近成交路径、可选限价虚线与底部现价/距离文本。 */
  public static final class PricePathV1 {
    private final String title;
    private final String badgeLabel;
    private final List<Float> points;
    private final float markerPrice;
    private final boolean markerVisible;
    private final String currentLabel;
    private final String currentValue;
    private final String distanceText;

    public PricePathV1(
        String title,
        String badgeLabel,
        List<Float> points,
        float markerPrice,
        boolean markerVisible,
        String currentLabel,
        String currentValue,
        String distanceText) {
      this.title = requireText(title, "price path title");
      this.badgeLabel = requireText(badgeLabel, "price path badge");
      if (points == null || points.isEmpty()) {
        throw new IllegalArgumentException("price path requires at least one point");
      }
      List<Float> copied = new ArrayList<Float>(points.size());
      for (Float point : points) {
        if (point == null || !Float.isFinite(point.floatValue())) {
          throw new IllegalArgumentException("price path points must be finite");
        }
        copied.add(point);
      }
      if (!Float.isFinite(markerPrice)) {
        throw new IllegalArgumentException("marker price must be finite");
      }
      this.points = Collections.unmodifiableList(copied);
      this.markerPrice = markerPrice;
      this.markerVisible = markerVisible;
      this.currentLabel = currentLabel == null ? "" : currentLabel;
      this.currentValue = requireText(currentValue, "current price");
      this.distanceText = distanceText == null ? "" : distanceText;
    }

    public String title() {
      return title;
    }

    public String badgeLabel() {
      return badgeLabel;
    }

    public List<Float> points() {
      return points;
    }

    public float markerPrice() {
      return markerPrice;
    }

    public boolean markerVisible() {
      return markerVisible;
    }

    public String currentLabel() {
      return currentLabel;
    }

    public String currentValue() {
      return currentValue;
    }

    public String distanceText() {
      return distanceText;
    }
  }

  /** 执行约束或终态成交结果。 */
  public static final class ConstraintsV1 {
    private final String title;
    private final List<KeyValueV1> rows;
    private final int highlightedRow;

    public ConstraintsV1(String title, List<KeyValueV1> rows, int highlightedRow) {
      this.title = requireText(title, "constraints title");
      if (rows == null || rows.isEmpty()) {
        throw new IllegalArgumentException("constraints require at least one row");
      }
      this.rows = copy(rows, "constraint row");
      this.highlightedRow =
          highlightedRow >= 0 && highlightedRow < this.rows.size() ? highlightedRow : -1;
    }

    public String title() {
      return title;
    }

    public List<KeyValueV1> rows() {
      return rows;
    }

    public int highlightedRow() {
      return highlightedRow;
    }
  }

  /** 切片表中的单行。 */
  public static final class SliceRowV1 {
    private final String date;
    private final String quantity;
    private final String price;
    private final String status;
    private final OrdersDashboardContentV1.ToneV1 statusTone;

    public SliceRowV1(
        String date,
        String quantity,
        String price,
        String status,
        OrdersDashboardContentV1.ToneV1 statusTone) {
      this.date = requireText(date, "slice date");
      this.quantity = requireText(quantity, "slice quantity");
      this.price = requireText(price, "slice price");
      this.status = requireText(status, "slice status");
      this.statusTone = Objects.requireNonNull(statusTone, "slice status tone");
    }

    public String date() {
      return date;
    }

    public String quantity() {
      return quantity;
    }

    public String price() {
      return price;
    }

    public String status() {
      return status;
    }

    public OrdersDashboardContentV1.ToneV1 statusTone() {
      return statusTone;
    }
  }

  /** 切片记录表。 */
  public static final class SlicesV1 {
    private final String title;
    private final List<SliceRowV1> rows;

    public SlicesV1(String title, List<SliceRowV1> rows) {
      this.title = requireText(title, "slices title");
      this.rows = copy(rows == null ? Collections.<SliceRowV1>emptyList() : rows, "slice row");
    }

    public String title() {
      return title;
    }

    public List<SliceRowV1> rows() {
      return rows;
    }
  }

  /** 底部一对动作：活动页撤单/查看公司，历史页只读/查看公司。 */
  public static final class ActionsV1 {
    private final OrdersDashboardContentV1.ActionV1 primary;
    private final OrdersDashboardContentV1.ActionV1 secondary;

    public ActionsV1(
        OrdersDashboardContentV1.ActionV1 primary, OrdersDashboardContentV1.ActionV1 secondary) {
      this.primary = Objects.requireNonNull(primary, "primary action");
      this.secondary = Objects.requireNonNull(secondary, "secondary action");
    }

    public OrdersDashboardContentV1.ActionV1 primary() {
      return primary;
    }

    public OrdersDashboardContentV1.ActionV1 secondary() {
      return secondary;
    }
  }

  private final boolean history;
  private final boolean hasSelection;
  private final DetailsV1 details;
  private final PricePathV1 pricePath;
  private final ConstraintsV1 constraints;
  private final SlicesV1 slices;
  private final ActionsV1 actions;
  private final String emptyMessage;

  public OrdersInspectorContentV1(
      boolean history,
      DetailsV1 details,
      PricePathV1 pricePath,
      ConstraintsV1 constraints,
      SlicesV1 slices,
      ActionsV1 actions,
      String emptyMessage) {
    this.history = history;
    this.hasSelection = details != null;
    if (hasSelection
        && (pricePath == null || constraints == null || slices == null || actions == null)) {
      throw new IllegalArgumentException("selected order inspector sections must be complete");
    }
    this.details = details;
    this.pricePath = pricePath;
    this.constraints = constraints;
    this.slices = slices;
    this.actions = actions;
    this.emptyMessage = requireText(emptyMessage, "empty message");
  }

  public boolean history() {
    return history;
  }

  public boolean hasSelection() {
    return hasSelection;
  }

  public DetailsV1 details() {
    return details;
  }

  public PricePathV1 pricePath() {
    return pricePath;
  }

  public ConstraintsV1 constraints() {
    return constraints;
  }

  public SlicesV1 slices() {
    return slices;
  }

  public ActionsV1 actions() {
    return actions;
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
