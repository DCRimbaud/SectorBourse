/*
 * 职责：声明 v0.10.0 账户仪表盘的完整不可变内容，包括指标、风险、持仓、资产构成、保证金与活动区。
 * 数据流：Presenter 将 committed 快照格式化为字符串、比例和稳定动作，账户 retained 视图与离线预览消费同一份规格。
 * 不变量：四项指标固定；所有比例有限且位于 [0,1]；每个页签、筛选、链接动作均非空。
 * 边界：不读取业务模型、不计算金额、不执行命令、不绘制像素，也不直接依赖本地化实现。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户主工作区唯一的生产声明式内容模型。 */
public final class AccountDashboardContentV1 {
  /** 指标卡上的小型可视化类型。 */
  public enum MetricVisualV1 {
    NONE,
    SPARKLINE,
    SEGMENTS
  }

  /** 指标分段进度；同一指标内的分段比例总和不得超过 1。 */
  public static final class ProgressSegmentV1 {
    private final float fraction;
    private final UiSemanticToneV1 tone;

    public ProgressSegmentV1(float fraction, UiSemanticToneV1 tone) {
      if (!Float.isFinite(fraction) || fraction < 0f || fraction > 1f) {
        throw new IllegalArgumentException("metric segment fraction must be in [0,1]");
      }
      this.fraction = fraction;
      this.tone = Objects.requireNonNull(tone, "segment tone");
    }

    public float fraction() {
      return fraction;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 顶部单张指标卡；第一张由视图使用强调边框表达当前概览入口。 */
  public static final class MetricV1 {
    private final String label;
    private final String value;
    private final String caption;
    private final UiSemanticToneV1 valueTone;
    private final UiSemanticToneV1 captionTone;
    private final MetricVisualV1 visual;
    private final List<ProgressSegmentV1> segments;
    private final String visualNote;
    private final float[] sparkline;

    public MetricV1(
        String label,
        String value,
        String caption,
        UiSemanticToneV1 valueTone,
        UiSemanticToneV1 captionTone,
        MetricVisualV1 visual,
        List<ProgressSegmentV1> segments,
        String visualNote,
        float[] sparkline) {
      this.label = requireText(label, "metric label");
      this.value = requireText(value, "metric value");
      this.caption = optionalText(caption);
      this.valueTone = Objects.requireNonNull(valueTone, "metric value tone");
      this.captionTone = Objects.requireNonNull(captionTone, "metric caption tone");
      this.visual = Objects.requireNonNull(visual, "metric visual");
      List<ProgressSegmentV1> copiedSegments = new ArrayList<ProgressSegmentV1>();
      float total = 0f;
      if (segments != null) {
        for (ProgressSegmentV1 segment : segments) {
          ProgressSegmentV1 checked = Objects.requireNonNull(segment, "segment");
          total += checked.fraction();
          copiedSegments.add(checked);
        }
      }
      if (total > 1.0001f) {
        throw new IllegalArgumentException("metric segments must sum to at most 1");
      }
      this.segments = Collections.unmodifiableList(copiedSegments);
      this.visualNote = optionalText(visualNote);
      // 账户权益趋势最多覆盖两年日样本；使用原始 float[] 避免把 720 个日点装箱成 Float 列表。
      // 数组仍由共享输入工具深复制和校验，调用方之后修改原数组不会污染 retained 内容。
      this.sparkline = UiSparklineDataV1.copy(sparkline, "account metric sparkline");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public String caption() {
      return caption;
    }

    public UiSemanticToneV1 valueTone() {
      return valueTone;
    }

    public UiSemanticToneV1 captionTone() {
      return captionTone;
    }

    public MetricVisualV1 visual() {
      return visual;
    }

    public List<ProgressSegmentV1> segments() {
      return segments;
    }

    public String visualNote() {
      return visualNote;
    }

    public float[] sparkline() {
      return sparkline.length == 0 ? new float[0] : sparkline.clone();
    }
  }

  /** 风险条：左状态、中间分段刻度、右购买力与缓冲。 */
  public static final class RiskV1 {
    private final String statusLabel;
    private final String statusValue;
    private final UiSemanticToneV1 statusTone;
    private final String marginLabel;
    private final String marginValue;
    private final String gaugeLabel;
    private final String liquidationLabel;
    private final String maintenanceLabel;
    private final String warningLabel;
    private final float liquidationProgress;
    private final float maintenanceProgress;
    private final float warningProgress;
    private final float gaugeProgress;
    private final String gaugeMaximumLabel;
    private final String maxBuyLabel;
    private final String maxBuyValue;
    private final String bufferLabel;
    private final String bufferValue;
    private final UiSemanticToneV1 bufferTone;

    public RiskV1(
        String statusLabel,
        String statusValue,
        UiSemanticToneV1 statusTone,
        String marginLabel,
        String marginValue,
        String gaugeLabel,
        String liquidationLabel,
        String maintenanceLabel,
        String warningLabel,
        float liquidationProgress,
        float maintenanceProgress,
        float warningProgress,
        float gaugeProgress,
        String gaugeMaximumLabel,
        String maxBuyLabel,
        String maxBuyValue,
        String bufferLabel,
        String bufferValue,
        UiSemanticToneV1 bufferTone) {
      this.statusLabel = requireText(statusLabel, "risk status label");
      this.statusValue = requireText(statusValue, "risk status value");
      this.statusTone = Objects.requireNonNull(statusTone, "risk status tone");
      this.marginLabel = requireText(marginLabel, "margin label");
      this.marginValue = requireText(marginValue, "margin value");
      this.gaugeLabel = requireText(gaugeLabel, "gauge label");
      this.liquidationLabel = requireText(liquidationLabel, "liquidation threshold");
      this.maintenanceLabel = requireText(maintenanceLabel, "maintenance threshold");
      this.warningLabel = requireText(warningLabel, "warning threshold");
      this.liquidationProgress = requireUnit(liquidationProgress, "liquidation progress");
      this.maintenanceProgress = requireUnit(maintenanceProgress, "maintenance progress");
      this.warningProgress = requireUnit(warningProgress, "warning progress");
      if (liquidationProgress > maintenanceProgress || maintenanceProgress > warningProgress) {
        throw new IllegalArgumentException(
            "risk thresholds must satisfy liquidation <= maintenance <= warning");
      }
      this.gaugeProgress = requireUnit(gaugeProgress, "gauge progress");
      this.gaugeMaximumLabel = requireText(gaugeMaximumLabel, "gauge maximum");
      this.maxBuyLabel = requireText(maxBuyLabel, "max buy label");
      this.maxBuyValue = requireText(maxBuyValue, "max buy value");
      this.bufferLabel = requireText(bufferLabel, "buffer label");
      this.bufferValue = requireText(bufferValue, "buffer value");
      this.bufferTone = Objects.requireNonNull(bufferTone, "buffer tone");
    }

    public String statusLabel() {
      return statusLabel;
    }

    public String statusValue() {
      return statusValue;
    }

    public UiSemanticToneV1 statusTone() {
      return statusTone;
    }

    public String marginLabel() {
      return marginLabel;
    }

    public String marginValue() {
      return marginValue;
    }

    public String gaugeLabel() {
      return gaugeLabel;
    }

    public String liquidationLabel() {
      return liquidationLabel;
    }

    public String maintenanceLabel() {
      return maintenanceLabel;
    }

    public String warningLabel() {
      return warningLabel;
    }

    /**
     * 强平线在 0..200% 风险刻度中的归一化位置。
     *
     * <p>视图使用该数值把刻度点对齐到真实政策阈值；字符串只负责显示，不能靠固定百分比或文本 顺序猜测位置，否则政策变化后刻度线与图例会错位。
     */
    public float liquidationProgress() {
      return liquidationProgress;
    }

    /** 维持保证金线在 0..200% 风险刻度中的归一化位置。 */
    public float maintenanceProgress() {
      return maintenanceProgress;
    }

    /** 预警保证金线在 0..200% 风险刻度中的归一化位置。 */
    public float warningProgress() {
      return warningProgress;
    }

    public float gaugeProgress() {
      return gaugeProgress;
    }

    public String gaugeMaximumLabel() {
      return gaugeMaximumLabel;
    }

    public String maxBuyLabel() {
      return maxBuyLabel;
    }

    public String maxBuyValue() {
      return maxBuyValue;
    }

    public String bufferLabel() {
      return bufferLabel;
    }

    public String bufferValue() {
      return bufferValue;
    }

    public UiSemanticToneV1 bufferTone() {
      return bufferTone;
    }
  }

  /** 单条持仓；所有数值均已完成金额/数量格式化和仓位方向判定。 */
  public static final class PositionRowV1 {
    private final String rowId;
    private final String companyName;
    private final String directionLabel;
    private final UiSemanticToneV1 directionTone;
    private final String quantity;
    private final String averageCost;
    private final String lastPrice;
    private final String marketValue;
    private final String pnl;
    private final UiSemanticToneV1 pnlTone;
    private final String shareLabel;
    private final float shareFraction;
    private final int companyColorArgb;
    private final Runnable selectionAction;

    public PositionRowV1(
        String rowId,
        String companyName,
        String directionLabel,
        UiSemanticToneV1 directionTone,
        String quantity,
        String averageCost,
        String lastPrice,
        String marketValue,
        String pnl,
        UiSemanticToneV1 pnlTone,
        String shareLabel,
        float shareFraction,
        int companyColorArgb,
        Runnable selectionAction) {
      this.rowId = requireText(rowId, "position row id");
      this.companyName = requireText(companyName, "position company");
      this.directionLabel = requireText(directionLabel, "position direction");
      this.directionTone = Objects.requireNonNull(directionTone, "direction tone");
      this.quantity = requireText(quantity, "position quantity");
      this.averageCost = requireText(averageCost, "position average cost");
      this.lastPrice = requireText(lastPrice, "position last price");
      this.marketValue = requireText(marketValue, "position market value");
      this.pnl = requireText(pnl, "position pnl");
      this.pnlTone = Objects.requireNonNull(pnlTone, "pnl tone");
      this.shareLabel = requireText(shareLabel, "position share label");
      this.shareFraction = requireUnit(shareFraction, "position share");
      this.companyColorArgb = companyColorArgb;
      this.selectionAction = selectionAction == null ? () -> {} : selectionAction;
    }

    public String rowId() {
      return rowId;
    }

    public String companyName() {
      return companyName;
    }

    public String directionLabel() {
      return directionLabel;
    }

    public UiSemanticToneV1 directionTone() {
      return directionTone;
    }

    public String quantity() {
      return quantity;
    }

    public String averageCost() {
      return averageCost;
    }

    public String lastPrice() {
      return lastPrice;
    }

    public String marketValue() {
      return marketValue;
    }

    public String pnl() {
      return pnl;
    }

    public UiSemanticToneV1 pnlTone() {
      return pnlTone;
    }

    public String shareLabel() {
      return shareLabel;
    }

    public float shareFraction() {
      return shareFraction;
    }

    public int companyColorArgb() {
      return companyColorArgb;
    }

    public Runnable selectionAction() {
      return selectionAction;
    }
  }

  /** 持仓卡：筛选分段、可滚动行、当前选中行和底部查看入口。 */
  public static final class PositionsV1 {
    private final String title;
    private final String countChip;
    private final List<String> columnHeaders;
    private final List<String> filterLabels;
    private final int selectedFilter;
    private final Tabs.SelectionListener filterListener;
    private final List<PositionRowV1> rows;
    private final String selectedRowId;
    private final String footerStatus;
    private final String footerActionLabel;
    private final Runnable footerAction;

    public PositionsV1(
        String title,
        String countChip,
        List<String> columnHeaders,
        List<String> filterLabels,
        int selectedFilter,
        Tabs.SelectionListener filterListener,
        List<PositionRowV1> rows,
        String selectedRowId,
        String footerStatus,
        String footerActionLabel,
        Runnable footerAction) {
      this.title = requireText(title, "positions title");
      this.countChip = optionalText(countChip);
      if (columnHeaders == null || columnHeaders.size() != 8) {
        throw new IllegalArgumentException("positions requires eight column headers");
      }
      List<String> copiedHeaders = new ArrayList<String>(8);
      for (String header : columnHeaders) {
        copiedHeaders.add(requireText(header, "position column header"));
      }
      this.columnHeaders = Collections.unmodifiableList(copiedHeaders);
      if (filterLabels == null || filterLabels.isEmpty()) {
        throw new IllegalArgumentException("positions filters must not be empty");
      }
      List<String> copiedFilters = new ArrayList<String>(filterLabels.size());
      for (String label : filterLabels) {
        copiedFilters.add(requireText(label, "position filter"));
      }
      if (selectedFilter < 0 || selectedFilter >= copiedFilters.size()) {
        throw new IllegalArgumentException("selected position filter is outside range");
      }
      if (copiedFilters.size() > 1 && filterListener == null) {
        throw new IllegalArgumentException("multiple filters require a listener");
      }
      this.filterLabels = Collections.unmodifiableList(copiedFilters);
      this.selectedFilter = selectedFilter;
      this.filterListener = filterListener;
      List<PositionRowV1> copiedRows = new ArrayList<PositionRowV1>();
      if (rows != null) {
        for (PositionRowV1 row : rows) {
          copiedRows.add(Objects.requireNonNull(row, "position row"));
        }
      }
      this.rows = Collections.unmodifiableList(copiedRows);
      this.selectedRowId = optionalText(selectedRowId);
      this.footerStatus = optionalText(footerStatus);
      this.footerActionLabel = optionalText(footerActionLabel);
      this.footerAction = footerAction == null ? () -> {} : footerAction;
    }

    public String title() {
      return title;
    }

    public String countChip() {
      return countChip;
    }

    public List<String> columnHeaders() {
      return columnHeaders;
    }

    public List<String> filterLabels() {
      return filterLabels;
    }

    public int selectedFilter() {
      return selectedFilter;
    }

    public Tabs.SelectionListener filterListener() {
      return filterListener;
    }

    public List<PositionRowV1> rows() {
      return rows;
    }

    public String selectedRowId() {
      return selectedRowId;
    }

    public String footerStatus() {
      return footerStatus;
    }

    public String footerActionLabel() {
      return footerActionLabel;
    }

    public Runnable footerAction() {
      return footerAction;
    }
  }

  /** 资产构成切片；颜色在构造内容时已由当前主题解析。 */
  public static final class AllocationSliceV1 {
    private final String label;
    private final String value;
    private final float fraction;
    private final int colorArgb;

    public AllocationSliceV1(String label, String value, float fraction, int colorArgb) {
      this.label = requireText(label, "allocation label");
      this.value = requireText(value, "allocation value");
      this.fraction = requireUnit(fraction, "allocation fraction");
      this.colorArgb = colorArgb;
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public float fraction() {
      return fraction;
    }

    public int colorArgb() {
      return colorArgb;
    }
  }

  /** 环形资产构成卡。 */
  public static final class AllocationV1 {
    private final String title;
    private final String totalValue;
    private final String centerValue;
    private final String centerLabel;
    private final List<AllocationSliceV1> slices;

    public AllocationV1(
        String title,
        String totalValue,
        String centerValue,
        String centerLabel,
        List<AllocationSliceV1> slices) {
      this.title = requireText(title, "allocation title");
      this.totalValue = requireText(totalValue, "allocation total");
      this.centerValue = requireText(centerValue, "allocation center value");
      this.centerLabel = requireText(centerLabel, "allocation center label");
      if (slices == null || slices.isEmpty()) {
        throw new IllegalArgumentException("allocation requires at least one slice");
      }
      List<AllocationSliceV1> copied = new ArrayList<AllocationSliceV1>(slices.size());
      float total = 0f;
      for (AllocationSliceV1 slice : slices) {
        AllocationSliceV1 checked = Objects.requireNonNull(slice, "allocation slice");
        total += checked.fraction();
        copied.add(checked);
      }
      if (total > 1.0001f) {
        throw new IllegalArgumentException("allocation slices must sum to at most 1");
      }
      this.slices = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public String totalValue() {
      return totalValue;
    }

    public String centerValue() {
      return centerValue;
    }

    public String centerLabel() {
      return centerLabel;
    }

    public List<AllocationSliceV1> slices() {
      return slices;
    }
  }

  /** 单行保证金进度。 */
  public static final class MarginRowV1 {
    private final String label;
    private final String value;
    private final float fraction;
    private final UiSemanticToneV1 tone;

    public MarginRowV1(String label, String value, float fraction, UiSemanticToneV1 tone) {
      this.label = requireText(label, "margin row label");
      this.value = requireText(value, "margin row value");
      this.fraction = requireUnit(fraction, "margin row fraction");
      this.tone = Objects.requireNonNull(tone, "margin row tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public float fraction() {
      return fraction;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 保证金卡。 */
  public static final class MarginV1 {
    private final String title;
    private final String availableLabel;
    private final String availableValue;
    private final List<MarginRowV1> rows;

    public MarginV1(
        String title, String availableLabel, String availableValue, List<MarginRowV1> rows) {
      this.title = requireText(title, "margin title");
      this.availableLabel = requireText(availableLabel, "margin available label");
      this.availableValue = requireText(availableValue, "margin available value");
      if (rows == null || rows.isEmpty()) {
        throw new IllegalArgumentException("margin panel requires at least one row");
      }
      List<MarginRowV1> copied = new ArrayList<MarginRowV1>(rows.size());
      for (MarginRowV1 row : rows) {
        copied.add(Objects.requireNonNull(row, "margin row"));
      }
      this.rows = Collections.unmodifiableList(copied);
    }

    public String title() {
      return title;
    }

    public String availableLabel() {
      return availableLabel;
    }

    public String availableValue() {
      return availableValue;
    }

    public List<MarginRowV1> rows() {
      return rows;
    }
  }

  /** 账户动态的三种互斥正文。 */
  public enum ActivityKindV1 {
    LEDGER,
    FILLS,
    RISK
  }

  /** 活动区页签。 */
  public static final class ActivityTabV1 {
    private final String label;
    private final ActivityKindV1 kind;
    private final boolean selected;
    private final Runnable activation;

    public ActivityTabV1(String label, ActivityKindV1 kind, boolean selected, Runnable activation) {
      this.label = requireText(label, "activity tab");
      this.kind = Objects.requireNonNull(kind, "activity tab kind");
      this.selected = selected;
      this.activation = Objects.requireNonNull(activation, "activity tab activation");
    }

    public String label() {
      return label;
    }

    public ActivityKindV1 kind() {
      return kind;
    }

    public boolean selected() {
      return selected;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 账本流水行。 */
  public static final class LedgerRowV1 {
    private final String time;
    private final String typeLabel;
    private final UiSemanticToneV1 typeTone;
    private final String description;
    private final String cashImpact;
    private final UiSemanticToneV1 cashTone;
    private final String status;

    public LedgerRowV1(
        String time,
        String typeLabel,
        UiSemanticToneV1 typeTone,
        String description,
        String cashImpact,
        UiSemanticToneV1 cashTone,
        String status) {
      this.time = requireText(time, "ledger time");
      this.typeLabel = requireText(typeLabel, "ledger type");
      this.typeTone = Objects.requireNonNull(typeTone, "ledger type tone");
      this.description = requireText(description, "ledger description");
      this.cashImpact = requireText(cashImpact, "ledger cash impact");
      this.cashTone = Objects.requireNonNull(cashTone, "ledger cash tone");
      this.status = requireText(status, "ledger status");
    }

    public String time() {
      return time;
    }

    public String typeLabel() {
      return typeLabel;
    }

    public UiSemanticToneV1 typeTone() {
      return typeTone;
    }

    public String description() {
      return description;
    }

    public String cashImpact() {
      return cashImpact;
    }

    public UiSemanticToneV1 cashTone() {
      return cashTone;
    }

    public String status() {
      return status;
    }
  }

  /** 成交行；方向颜色由调用方映射为语义 tone。 */
  public static final class FillRowV1 {
    private final String time;
    private final String sideLabel;
    private final UiSemanticToneV1 sideTone;
    private final String companyName;
    private final String quantity;
    private final String price;
    private final String realizedPnl;
    private final UiSemanticToneV1 realizedTone;

    public FillRowV1(
        String time,
        String sideLabel,
        UiSemanticToneV1 sideTone,
        String companyName,
        String quantity,
        String price,
        String realizedPnl,
        UiSemanticToneV1 realizedTone) {
      this.time = requireText(time, "fill time");
      this.sideLabel = requireText(sideLabel, "fill side");
      this.sideTone = Objects.requireNonNull(sideTone, "fill side tone");
      this.companyName = requireText(companyName, "fill company");
      this.quantity = requireText(quantity, "fill quantity");
      this.price = requireText(price, "fill price");
      this.realizedPnl = requireText(realizedPnl, "fill realized pnl");
      this.realizedTone = Objects.requireNonNull(realizedTone, "fill realized tone");
    }

    public String time() {
      return time;
    }

    public String sideLabel() {
      return sideLabel;
    }

    public UiSemanticToneV1 sideTone() {
      return sideTone;
    }

    public String companyName() {
      return companyName;
    }

    public String quantity() {
      return quantity;
    }

    public String price() {
      return price;
    }

    public String realizedPnl() {
      return realizedPnl;
    }

    public UiSemanticToneV1 realizedTone() {
      return realizedTone;
    }
  }

  /** 时间线风险事件行。 */
  public static final class RiskEventRowV1 {
    private final String time;
    private final String levelLabel;
    private final UiSemanticToneV1 levelTone;
    private final String description;
    private final String status;

    public RiskEventRowV1(
        String time,
        String levelLabel,
        UiSemanticToneV1 levelTone,
        String description,
        String status) {
      this.time = requireText(time, "risk event time");
      this.levelLabel = requireText(levelLabel, "risk event level");
      this.levelTone = Objects.requireNonNull(levelTone, "risk event tone");
      this.description = requireText(description, "risk event description");
      this.status = requireText(status, "risk event status");
    }

    public String time() {
      return time;
    }

    public String levelLabel() {
      return levelLabel;
    }

    public UiSemanticToneV1 levelTone() {
      return levelTone;
    }

    public String description() {
      return description;
    }

    public String status() {
      return status;
    }
  }

  /** 底部账户动态卡；未选中的集合保持空，视图只读取当前活动类型。 */
  public static final class ActivityV1 {
    /**
     * 三个动态页签各自独立的上限；超出的旧记录只退出 UI 动态流，不删除账本或风险事实。
     *
     * <p>账本流水比成交和风险事件更密集，保留 200 条可覆盖更长的交易活动；成交与风险各保留 100 条，配合现有滚动正文既能快速回看近期行为，也把 retained
     * 子节点数量限制在可控范围。 三个上限必须分别执行，不能共享“总数 400”预算，否则某一类高频事件会挤掉其他页签。
     */
    public static final int LEDGER_LIMIT = 200;

    public static final int FILL_LIMIT = 100;
    public static final int RISK_LIMIT = 100;

    private final String title;
    private final List<ActivityTabV1> tabs;
    private final ActivityKindV1 selectedKind;
    private final List<LedgerRowV1> ledgerRows;
    private final List<FillRowV1> fillRows;
    private final List<RiskEventRowV1> riskRows;
    private final List<String> ledgerHeaders;
    private final List<String> fillHeaders;
    private final String ledgerCaption;
    private final String fillCaption;
    private final String riskCaption;
    private final String countCaption;
    private final String emptyMessage;
    private final String feedLimitLabel;

    public ActivityV1(
        String title,
        List<ActivityTabV1> tabs,
        ActivityKindV1 selectedKind,
        List<LedgerRowV1> ledgerRows,
        List<FillRowV1> fillRows,
        List<RiskEventRowV1> riskRows,
        List<String> ledgerHeaders,
        List<String> fillHeaders,
        String ledgerCaption,
        String fillCaption,
        String riskCaption,
        String countCaption,
        String emptyMessage,
        String feedLimitLabel) {
      this.title = requireText(title, "activity title");
      if (tabs == null || tabs.size() != 3) {
        throw new IllegalArgumentException("account activity requires three tabs");
      }
      List<ActivityTabV1> copiedTabs = new ArrayList<ActivityTabV1>(tabs.size());
      int selected = 0;
      for (ActivityTabV1 tab : tabs) {
        ActivityTabV1 checked = Objects.requireNonNull(tab, "activity tab");
        if (checked.selected()) {
          selected++;
        }
        copiedTabs.add(checked);
      }
      if (selected != 1) {
        throw new IllegalArgumentException("account activity requires exactly one selected tab");
      }
      this.tabs = Collections.unmodifiableList(copiedTabs);
      this.selectedKind = Objects.requireNonNull(selectedKind, "selected activity kind");
      // 内容模型也执行相同的独立上限，防止未来新增 Presenter 或夹具绕过生产者裁剪，
      // 把无界历史直接塞进 retained 视图；越界属于契约错误，不能静默丢行后掩盖调用方 bug。
      this.ledgerRows = immutableBounded(ledgerRows, LEDGER_LIMIT, "ledger rows");
      this.fillRows = immutableBounded(fillRows, FILL_LIMIT, "fill rows");
      this.riskRows = immutableBounded(riskRows, RISK_LIMIT, "risk rows");
      if (ledgerHeaders == null || ledgerHeaders.size() != 5) {
        throw new IllegalArgumentException("ledger activity requires five headers");
      }
      List<String> copiedLedgerHeaders = new ArrayList<String>(5);
      for (String header : ledgerHeaders) {
        copiedLedgerHeaders.add(requireText(header, "ledger header"));
      }
      this.ledgerHeaders = Collections.unmodifiableList(copiedLedgerHeaders);
      if (fillHeaders == null || fillHeaders.size() != 6) {
        throw new IllegalArgumentException("fill activity requires six headers");
      }
      List<String> copiedFillHeaders = new ArrayList<String>(6);
      for (String header : fillHeaders) {
        copiedFillHeaders.add(requireText(header, "fill header"));
      }
      this.fillHeaders = Collections.unmodifiableList(copiedFillHeaders);
      this.ledgerCaption = optionalText(ledgerCaption);
      this.fillCaption = optionalText(fillCaption);
      this.riskCaption = requireText(riskCaption, "risk activity caption");
      this.countCaption = optionalText(countCaption);
      this.emptyMessage = requireText(emptyMessage, "activity empty message");
      // 这是不可点击的上限说明，不是筛选按钮。文案必须明确告诉玩家只展示最近多少条，
      // 避免滚动到末尾后误以为更早的记录已经丢失或还需要另一个“全部”开关。
      this.feedLimitLabel = requireText(feedLimitLabel, "activity feed limit label");
    }

    public String title() {
      return title;
    }

    public List<ActivityTabV1> tabs() {
      return tabs;
    }

    public ActivityKindV1 selectedKind() {
      return selectedKind;
    }

    public List<LedgerRowV1> ledgerRows() {
      return ledgerRows;
    }

    public List<FillRowV1> fillRows() {
      return fillRows;
    }

    public List<RiskEventRowV1> riskRows() {
      return riskRows;
    }

    public List<String> ledgerHeaders() {
      return ledgerHeaders;
    }

    public List<String> fillHeaders() {
      return fillHeaders;
    }

    public String ledgerCaption() {
      return ledgerCaption;
    }

    public String fillCaption() {
      return fillCaption;
    }

    public String riskCaption() {
      return riskCaption;
    }

    public String countCaption() {
      return countCaption;
    }

    public String emptyMessage() {
      return emptyMessage;
    }

    public String feedLimitLabel() {
      return feedLimitLabel;
    }
  }

  private final List<MetricV1> metrics;
  private final RiskV1 risk;
  private final PositionsV1 positions;
  private final AllocationV1 allocation;
  private final MarginV1 margin;
  private final ActivityV1 activity;

  public AccountDashboardContentV1(
      List<MetricV1> metrics,
      RiskV1 risk,
      PositionsV1 positions,
      AllocationV1 allocation,
      MarginV1 margin,
      ActivityV1 activity) {
    if (metrics == null || metrics.size() != 4) {
      throw new IllegalArgumentException("account dashboard requires exactly four metrics");
    }
    List<MetricV1> copiedMetrics = new ArrayList<MetricV1>(4);
    for (MetricV1 metric : metrics) {
      copiedMetrics.add(Objects.requireNonNull(metric, "metric"));
    }
    this.metrics = Collections.unmodifiableList(copiedMetrics);
    this.risk = Objects.requireNonNull(risk, "risk");
    this.positions = Objects.requireNonNull(positions, "positions");
    this.allocation = Objects.requireNonNull(allocation, "allocation");
    this.margin = Objects.requireNonNull(margin, "margin");
    this.activity = Objects.requireNonNull(activity, "activity");
  }

  public List<MetricV1> metrics() {
    return metrics;
  }

  public RiskV1 risk() {
    return risk;
  }

  public PositionsV1 positions() {
    return positions;
  }

  public AllocationV1 allocation() {
    return allocation;
  }

  public MarginV1 margin() {
    return margin;
  }

  public ActivityV1 activity() {
    return activity;
  }

  private static <T> List<T> immutable(List<T> values, String label) {
    List<T> copied = new ArrayList<T>();
    if (values != null) {
      for (T value : values) {
        copied.add(Objects.requireNonNull(value, label));
      }
    }
    return Collections.unmodifiableList(copied);
  }

  /** 深复制有界展示集合；超过约定上限直接拒绝，不留下半截可渲染内容。 */
  private static <T> List<T> immutableBounded(List<T> values, int maximumSize, String label) {
    if (maximumSize <= 0) {
      throw new IllegalArgumentException("immutable collection maximum must be positive");
    }
    List<T> copied = new ArrayList<T>(Math.min(values == null ? 0 : values.size(), maximumSize));
    if (values == null) {
      return Collections.unmodifiableList(copied);
    }
    for (T value : values) {
      if (copied.size() >= maximumSize) {
        throw new IllegalArgumentException(label + " exceeds limit " + maximumSize);
      }
      copied.add(Objects.requireNonNull(value, label));
    }
    return Collections.unmodifiableList(copied);
  }

  private static float requireUnit(float value, String label) {
    if (!Float.isFinite(value) || value < 0f || value > 1f) {
      throw new IllegalArgumentException(label + " must be in [0,1]");
    }
    return value;
  }

  private static String optionalText(String value) {
    return value == null ? "" : value.trim();
  }

  private static String requireText(String value, String label) {
    String checked = optionalText(value);
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
