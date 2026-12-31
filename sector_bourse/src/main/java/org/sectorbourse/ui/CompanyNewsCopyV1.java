/*
 * 职责：根据稳定事件身份选择本地化新闻标题与正文模板，并替换显示占位符。
 * 输入/输出：调用方提供公司、市场、事件、方向、压力和稳定身份，输出可直接展示的标题、分类与正文。
 * 边界：不读取游戏对象、账本、存档或市场状态；不持有中英文正文，所有文案来自统一语言包。
 * 不变量：同一稳定身份与分类始终得到同一标题/正文槽位；选号哈希不进入业务状态或持久化。
 * 失败语义：缺失必要输入或 SHA-256 不可用时显式失败，不使用浮点随机数或语言相关哈希。
 */
package org.sectorbourse.ui;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/** 公司公开资讯的本地化多模板选择器。 */
public final class CompanyNewsCopyV1 {
  /**
   * 标题、导语主体和背景解读各自拥有的模板数量。
   *
   * <p>三段独立选槽可形成 12 × 12 × 12 种组合；各槽位只改变措辞，事实始终来自同一组占位符。
   */
  public static final int VARIANT_COUNT = 12;

  private static final String TEMPLATE_PREFIX = "sxb.ui.company.news_template.";
  private static final String CATEGORY_PREFIX = "sxb.ui.company.news_category.";

  private CompanyNewsCopyV1() {}

  /** 新闻事件大类；只用于选择资源键与视觉语义，不改变业务数据。 */
  public enum CategoryV1 {
    OPERATIONS("operations"),
    RISK("risk"),
    MARKET("market"),
    CORPORATE("corporate"),
    REPORT("report");

    private final String keySegment;

    CategoryV1(String keySegment) {
      this.keySegment = keySegment;
    }

    /** 返回资源键中使用的稳定小写片段。 */
    public String keySegment() {
      return keySegment;
    }
  }

  /** 调用方提供的本地化模板解析入口；缺失键时由语言门面返回安全回退文本。 */
  @FunctionalInterface
  public interface LookupV1 {
    /** 解析稳定键并返回当前语言模板。 */
    String text(String key, String fallback);
  }

  /** 单条新闻模板解析所需的最小事实。 */
  public static final class RequestV1 {
    private final CategoryV1 category;
    private final String stableIdentity;
    private final String company;
    private final String market;
    private final String event;
    private final String bias;
    private final String pressure;

    /**
     * 创建一次只读模板请求。
     *
     * <p>`stableIdentity` 必须来自事件或信号自身身份，且不得包含当前语言文本；这样切换语言只改变 模板资源，不会改变同一事件选中的槽位。
     */
    public RequestV1(
        CategoryV1 category,
        String stableIdentity,
        String company,
        String market,
        String event,
        String bias,
        String pressure) {
      this.category = Objects.requireNonNull(category, "category");
      this.stableIdentity = requireText(stableIdentity, "stableIdentity");
      this.company = requireText(company, "company");
      this.market = requireText(market, "market");
      this.event = requireText(event, "event");
      this.bias = requireText(bias, "bias");
      this.pressure = requireText(pressure, "pressure");
    }
  }

  /** 一条已经完成本地化占位符替换的新闻展示文本。 */
  public static final class CopyV1 {
    private final String category;
    private final String title;
    private final String summary;
    private final String body;

    private CopyV1(String category, String title, String summary, String body) {
      this.category = category;
      this.title = title;
      this.summary = summary;
      this.body = body;
    }

    public String category() {
      return category;
    }

    public String title() {
      return title;
    }

    /**
     * 返回首段导语，供新闻列表卡片显示摘要。
     *
     * <p>全文由“导语段 + 背景解读段”组成；列表只需要导语，详情弹窗会先显示同一导语作为 摘要，再通过 {@code remainingAfterSummary}
     * 去掉重复前缀后展示完整正文。
     */
    public String summary() {
      return summary;
    }

    public String body() {
      return body;
    }
  }

  /** 周期经营报告使用的报告类型。 */
  public enum ReportPeriodV1 {
    QUARTER("quarter"),
    HALF_YEAR("half"),
    ANNUAL("year");

    private final String keySegment;

    ReportPeriodV1(String keySegment) {
      this.keySegment = keySegment;
    }

    /** 返回资源键中使用的报告周期片段。 */
    public String keySegment() {
      return keySegment;
    }
  }

  /** 季度/半年度/年度经营报告的最小展示事实；数值均由 Rust 投影或已本地化标签组成。 */
  public static final class ReportRequestV1 {
    private final ReportPeriodV1 periodType;
    private final String stableIdentity;
    private final String company;
    private final String period;
    private final String status;
    private final String markets;
    private final String coverage;
    private final String scale;
    private final String operations;
    private final String note;

    public ReportRequestV1(
        ReportPeriodV1 periodType,
        String stableIdentity,
        String company,
        String period,
        String status,
        String markets,
        String coverage,
        String scale,
        String operations,
        String note) {
      this.periodType = Objects.requireNonNull(periodType, "periodType");
      this.stableIdentity = requireText(stableIdentity, "stableIdentity");
      this.company = requireText(company, "company");
      this.period = requireText(period, "period");
      this.status = requireText(status, "status");
      this.markets = requireText(markets, "markets");
      this.coverage = requireText(coverage, "coverage");
      this.scale = requireText(scale, "scale");
      this.operations = requireText(operations, "operations");
      this.note = requireText(note, "note");
    }
  }

  /**
   * 解析一条本地化多模板新闻；标题、正文和背景使用独立哈希字节选择槽位。
   *
   * <p>12 套标题、12 套主体和 12 套背景组合后可得到 1728 种不同成稿，同一稳定事件身份在重绘、 读档和切换语言时仍保持完全相同的槽位，不依赖语言相关哈希或浮点随机数。
   */
  public static CopyV1 resolve(RequestV1 request, LookupV1 lookup) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(lookup, "lookup");
    byte[] digest = stableDigest(request.stableIdentity + "\u001f" + request.category.keySegment());
    int titleIndex = Byte.toUnsignedInt(digest[0]) % VARIANT_COUNT;
    int bodyIndex = Byte.toUnsignedInt(digest[1]) % VARIANT_COUNT;

    String categoryKey = CATEGORY_PREFIX + request.category.keySegment();
    String category = lookup.text(categoryKey, request.event);
    String titleKey = TEMPLATE_PREFIX + "headline." + titleIndex;
    String bodyKey = TEMPLATE_PREFIX + "body." + bodyIndex;
    String titleFallback = request.company + " · " + request.market + " · " + request.event;
    String bodyFallback =
        request.company
            + " · "
            + request.market
            + " · "
            + request.event
            + " · "
            + request.bias
            + " "
            + request.pressure;
    String title = render(lookup.text(titleKey, titleFallback), request, false);
    int contextIndex = Byte.toUnsignedInt(digest[2]) % VARIANT_COUNT;
    String body = render(lookup.text(bodyKey, bodyFallback), request, true);
    String contextFallback = request.company + " · " + request.market + " · " + request.event;
    String context =
        render(
            lookup.text(TEMPLATE_PREFIX + "context." + contextIndex, contextFallback),
            request,
            true);
    String summary = body;
    return new CopyV1(category, title, summary, summary + "\n\n" + context);
  }

  /**
   * 解析季度、半年度或年度经营报告模板。
   *
   * <p>报告卡片是当前已提交投影的只读快照，不写入历史档案；同一公司、同一周期和同一报告类型 使用稳定身份选槽，因此每日刷新只更新事实占位符，不会让标题模板随机跳动。
   * 标题、主体和背景解读同样使用独立槽位，使季度、半年和年度报告在保持事实一致的同时拥有更完整的新闻写法。
   */
  public static CopyV1 resolveReport(ReportRequestV1 request, LookupV1 lookup) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(lookup, "lookup");
    byte[] digest =
        stableDigest(
            request.stableIdentity + "\u001freport\u001f" + request.periodType.keySegment());
    int titleIndex = Byte.toUnsignedInt(digest[0]) % VARIANT_COUNT;
    int bodyIndex = Byte.toUnsignedInt(digest[1]) % VARIANT_COUNT;
    String category = lookup.text(CATEGORY_PREFIX + "report", request.periodType.keySegment());
    String titleKey = TEMPLATE_PREFIX + "report.headline." + titleIndex;
    String bodyKey = TEMPLATE_PREFIX + "report.body." + bodyIndex;
    String titleFallback = request.company + " · " + request.period + " · " + request.status;
    String bodyFallback = request.operations + " · " + request.scale + " · " + request.markets;
    String title = renderReport(lookup.text(titleKey, titleFallback), request, false);
    String body = renderReport(lookup.text(bodyKey, bodyFallback), request, true);
    int contextIndex = Byte.toUnsignedInt(digest[2]) % VARIANT_COUNT;
    String contextFallback = request.period + " · " + request.status + " · " + request.coverage;
    String context =
        renderReport(
            lookup.text(TEMPLATE_PREFIX + "report.context." + contextIndex, contextFallback),
            request,
            true);
    return new CopyV1(category, title, body, body + "\n\n" + context);
  }

  private static String render(String template, RequestV1 request, boolean includeDirection) {
    String rendered =
        Objects.requireNonNull(template, "template")
            .replace("{company}", request.company)
            .replace("{market}", request.market)
            .replace("{event}", request.event);
    if (includeDirection) {
      rendered = rendered.replace("{bias}", request.bias).replace("{pressure}", request.pressure);
    }
    return rendered;
  }

  private static String renderReport(
      String template, ReportRequestV1 request, boolean includeDetails) {
    String rendered =
        Objects.requireNonNull(template, "template")
            .replace("{company}", request.company)
            .replace("{period}", request.period)
            .replace("{status}", request.status);
    if (includeDetails) {
      rendered =
          rendered
              .replace("{markets}", request.markets)
              .replace("{coverage}", request.coverage)
              .replace("{scale}", request.scale)
              .replace("{operations}", request.operations)
              .replace("{note}", request.note);
    }
    return rendered;
  }

  private static byte[] stableDigest(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return digest.digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException(
          "SHA-256 is required for company news template selection", failure);
    }
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
