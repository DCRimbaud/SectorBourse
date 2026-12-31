/*
 * 职责：声明公司研究页右侧检查器的交易快照、我的持仓与公司状态三张卡片内容。
 * 输入/输出：Presenter 提供已完成业务计算和本地化的文案、比例与回调；共享视图只排版绘制。
 * 不变量：三张卡固定顺序；进度有限且位于 [0,1]；所有动作可为空但必须显式登记启用状态。
 * 边界：不读取快照、不计算价格或保证金、不修改交易状态；预览与运行时消费同一份内容模型。
 * 失败语义：缺失必需标题/数值或非法进度在构造期拒绝，避免静默生成半张空卡。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司右侧检查器的不可变声明式内容。 */
public final class CompanyInspectorContentV1 {
  /** 检查器内共用的一行“标签 / 数值”。 */
  public static final class KeyValueV1 {
    private final String label;
    private final String value;
    private final UiSemanticToneV1 tone;

    public KeyValueV1(String label, String value) {
      this(label, value, UiSemanticToneV1.TEXT);
    }

    /**
     * 创建带语义色的“标签 / 数值”行。
     *
     * <p>涨跌、盈亏和风险数值必须在内容层显式携带 tone，视图才能在同一主题与 LunaLib 涨跌 约定下计算实际墨色；不传 tone
     * 的普通事实字段保持正文色，避免每个数字都被错误着色。
     */
    public KeyValueV1(String label, String value, UiSemanticToneV1 tone) {
      this.label = requireText(label, "inspector key label");
      this.value = requireText(value, "inspector key value");
      this.tone = Objects.requireNonNull(tone, "inspector key tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  /** 带进度条的证据项，用于状态卡的数据覆盖明细。 */
  public static final class CoverageRowV1 {
    private final String label;
    private final String value;
    private final float progress;
    private final CompanyResearchContentV1.ToneV1 tone;

    public CoverageRowV1(
        String label, String value, float progress, CompanyResearchContentV1.ToneV1 tone) {
      this.label = requireText(label, "coverage row label");
      this.value = requireText(value, "coverage row value");
      if (!Float.isFinite(progress) || progress < 0f || progress > 1f) {
        throw new IllegalArgumentException("coverage row progress must be finite and in [0,1]");
      }
      this.progress = progress;
      this.tone = Objects.requireNonNull(tone, "coverage row tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public float progress() {
      return progress;
    }

    public CompanyResearchContentV1.ToneV1 tone() {
      return tone;
    }
  }

  /** 顶部交易快照卡；不可交易时仍保留价格占位和禁用原因。 */
  public static final class QuoteV1 {
    private final String title;
    private final String statusLabel;
    private final CompanyResearchContentV1.ToneV1 statusTone;
    private final String price;
    private final String change;
    private final CompanyResearchContentV1.ToneV1 changeTone;
    private final List<KeyValueV1> details;
    private final String actionLabel;
    private final boolean actionEnabled;
    private final Runnable action;

    public QuoteV1(
        String title,
        String statusLabel,
        CompanyResearchContentV1.ToneV1 statusTone,
        String price,
        String change,
        CompanyResearchContentV1.ToneV1 changeTone,
        List<KeyValueV1> details,
        String actionLabel,
        boolean actionEnabled,
        Runnable action) {
      this.title = requireText(title, "quote title");
      this.statusLabel = requireText(statusLabel, "quote status");
      this.statusTone = Objects.requireNonNull(statusTone, "quote status tone");
      this.price = requireText(price, "quote price");
      this.change = optionalText(change);
      this.changeTone = Objects.requireNonNull(changeTone, "quote change tone");
      this.details = copied(details, "quote detail");
      this.actionLabel = optionalText(actionLabel);
      this.actionEnabled = actionEnabled && !this.actionLabel.isEmpty();
      this.action =
          action == null
              ? new Runnable() {
                @Override
                public void run() {
                  // 禁用动作不执行任何业务写入；但仍保留空对象避免绘制层分支泄漏。
                }
              }
              : Objects.requireNonNull(action, "quote action");
    }

    public String title() {
      return title;
    }

    public String statusLabel() {
      return statusLabel;
    }

    public CompanyResearchContentV1.ToneV1 statusTone() {
      return statusTone;
    }

    public String price() {
      return price;
    }

    public String change() {
      return change;
    }

    public CompanyResearchContentV1.ToneV1 changeTone() {
      return changeTone;
    }

    public List<KeyValueV1> details() {
      return details;
    }

    public String actionLabel() {
      return actionLabel;
    }

    public boolean actionEnabled() {
      return actionEnabled;
    }

    public Runnable action() {
      return action;
    }
  }

  /** 中部持仓卡；无持仓时使用 0 进度和明确“未持有”文案，不伪装为估值缺失。 */
  public static final class HoldingV1 {
    private final String title;
    private final String quantity;
    private final float progress;
    private final List<KeyValueV1> details;
    private final String footer;

    public HoldingV1(
        String title, String quantity, float progress, List<KeyValueV1> details, String footer) {
      this.title = requireText(title, "holding title");
      this.quantity = requireText(quantity, "holding quantity");
      if (!Float.isFinite(progress) || progress < 0f || progress > 1f) {
        throw new IllegalArgumentException("holding progress must be finite and in [0,1]");
      }
      this.progress = progress;
      this.details = copied(details, "holding detail");
      this.footer = optionalText(footer);
    }

    public String title() {
      return title;
    }

    public String quantity() {
      return quantity;
    }

    public float progress() {
      return progress;
    }

    public List<KeyValueV1> details() {
      return details;
    }

    public String footer() {
      return footer;
    }
  }

  /** 底部公司状态卡；覆盖证据和“查看全部公告”动作沿用同一按钮契约。 */
  public static final class StatusV1 {
    private final String title;
    private final String statusLabel;
    private final CompanyResearchContentV1.ToneV1 statusTone;
    private final List<KeyValueV1> rows;
    private final String coverageLabel;
    private final String coverageValue;
    private final float coverageProgress;
    private final List<CoverageRowV1> coverageRows;
    private final String coverageBreakdownTitle;
    private final String actionLabel;
    private final boolean actionEnabled;
    private final Runnable action;

    /** 兼容无明细标题的目录/不可用状态；这类卡片没有覆盖明细行，不渲染分节标题。 */
    public StatusV1(
        String title,
        String statusLabel,
        CompanyResearchContentV1.ToneV1 statusTone,
        List<KeyValueV1> rows,
        String coverageLabel,
        String coverageValue,
        float coverageProgress,
        List<CoverageRowV1> coverageRows,
        String actionLabel,
        boolean actionEnabled,
        Runnable action) {
      this(
          title,
          statusLabel,
          statusTone,
          rows,
          coverageLabel,
          coverageValue,
          coverageProgress,
          coverageRows,
          "",
          actionLabel,
          actionEnabled,
          action);
    }

    /**
     * 创建带覆盖明细分节标题的状态卡。
     *
     * <p>生产与预览都通过该构造器传入已本地化标题；只有在确实存在覆盖明细行时视图才绘制它， 避免目录候选或不可用页脚出现一个下面没有内容的空标题。
     */
    public StatusV1(
        String title,
        String statusLabel,
        CompanyResearchContentV1.ToneV1 statusTone,
        List<KeyValueV1> rows,
        String coverageLabel,
        String coverageValue,
        float coverageProgress,
        List<CoverageRowV1> coverageRows,
        String coverageBreakdownTitle,
        String actionLabel,
        boolean actionEnabled,
        Runnable action) {
      this.title = requireText(title, "status title");
      this.statusLabel = requireText(statusLabel, "status label");
      this.statusTone = Objects.requireNonNull(statusTone, "status tone");
      this.rows = copied(rows, "status row");
      this.coverageLabel = requireText(coverageLabel, "status coverage label");
      this.coverageValue = requireText(coverageValue, "status coverage value");
      if (!Float.isFinite(coverageProgress) || coverageProgress < 0f || coverageProgress > 1f) {
        throw new IllegalArgumentException("status coverage progress must be finite and in [0,1]");
      }
      this.coverageProgress = coverageProgress;
      this.coverageRows = copied(coverageRows, "status coverage row");
      this.coverageBreakdownTitle = optionalText(coverageBreakdownTitle);
      this.actionLabel = optionalText(actionLabel);
      this.actionEnabled = actionEnabled && !this.actionLabel.isEmpty();
      this.action =
          action == null
              ? new Runnable() {
                @Override
                public void run() {
                  // 无动作状态卡只展示只读摘要，不向业务层发送伪命令。
                }
              }
              : Objects.requireNonNull(action, "status action");
    }

    public String title() {
      return title;
    }

    public String statusLabel() {
      return statusLabel;
    }

    public CompanyResearchContentV1.ToneV1 statusTone() {
      return statusTone;
    }

    public List<KeyValueV1> rows() {
      return rows;
    }

    public String coverageLabel() {
      return coverageLabel;
    }

    public String coverageValue() {
      return coverageValue;
    }

    public float coverageProgress() {
      return coverageProgress;
    }

    public List<CoverageRowV1> coverageRows() {
      return coverageRows;
    }

    public String coverageBreakdownTitle() {
      return coverageBreakdownTitle;
    }

    public String actionLabel() {
      return actionLabel;
    }

    public boolean actionEnabled() {
      return actionEnabled;
    }

    public Runnable action() {
      return action;
    }
  }

  private final QuoteV1 quote;
  private final HoldingV1 holding;
  private final StatusV1 status;

  public CompanyInspectorContentV1(QuoteV1 quote, HoldingV1 holding, StatusV1 status) {
    this.quote = Objects.requireNonNull(quote, "quote");
    this.holding = Objects.requireNonNull(holding, "holding");
    this.status = Objects.requireNonNull(status, "status");
  }

  public QuoteV1 quote() {
    return quote;
  }

  public HoldingV1 holding() {
    return holding;
  }

  public StatusV1 status() {
    return status;
  }

  private static <T> List<T> copied(List<T> values, String label) {
    List<T> result = new ArrayList<T>();
    if (values != null) {
      for (T value : values) {
        result.add(Objects.requireNonNull(value, label));
      }
    }
    return Collections.unmodifiableList(result);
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
