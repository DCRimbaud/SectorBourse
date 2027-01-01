/*
 * 职责：根据稳定事件身份选择本地化新闻标题与正文模板，并替换显示占位符。
 * 输入/输出：调用方提供公司、市场、事件、稳定身份与重要程度，输出同一成稿编号的标题、分类、正文与背景解释。
 * 边界：不读取游戏对象、账本、存档或市场状态；不持有中英文正文，所有文案来自统一语言包。
 * 不变量：同一稳定身份与分类始终得到同序号标题/正文/背景；背景段按重要程度追加且不含未经证实事实。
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
   * 普通新闻与周期报告各自拥有的完整成稿数量。
   *
   * <p>每个编号的标题、导语主体和背景解读共同组成一篇完整新闻，绝不做跨编号混搭。
   */
  private static final int STORY_VARIANT_COUNT = 24;

  /** 普通新闻完整成稿数量；与军事新闻共享编号数，但使用独立资源键前缀。 */
  public static final int VARIANT_COUNT = STORY_VARIANT_COUNT;

  /** 周期报告完整成稿数量；财报发布频率低于日常新闻，12 套配对稿已足够避免同公司短期重复。 */
  public static final int REPORT_VARIANT_COUNT = 12;

  /** 军事与势力行动专用完整成稿数量；编号与标题、正文、背景三段一一对应。 */
  public static final int WAR_VARIANT_COUNT = STORY_VARIANT_COUNT;

  /** 通用背景解释段数量；按重要程度追加 0/1/3 段，不能与主稿事实冲突。 */
  private static final int BACKGROUND_VARIANT_COUNT = 12;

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

  /** 新闻重要程度：控制背景解释段数量，不改变事件事实或价格方向。 */
  public enum ImportanceV1 {
    BRIEF,
    NORMAL,
    MAJOR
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
    private final String eventCode;
    private final String actor;
    private final String stage;
    private final ImportanceV1 importance;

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
      this(
          category,
          stableIdentity,
          company,
          market,
          event,
          bias,
          pressure,
          "",
          "",
          "",
          ImportanceV1.NORMAL);
    }

    /**
     * 携带结构化事件代码、发起势力和行动阶段的新闻请求。
     *
     * <p>`eventCode` 只来自 Rust 已归档的 editorial key；旧调用方和普通经营信号继续使用七参数 构造并回退通用模板。`actor` 与 `stage`
     * 是已本地化的展示短句，不参与业务计算。
     */
    public RequestV1(
        CategoryV1 category,
        String stableIdentity,
        String company,
        String market,
        String event,
        String bias,
        String pressure,
        String eventCode,
        String actor,
        String stage) {
      this(
          category,
          stableIdentity,
          company,
          market,
          event,
          bias,
          pressure,
          eventCode,
          actor,
          stage,
          ImportanceV1.NORMAL);
    }

    /** 创建带重要程度分层的事件请求；标题、正文和背景仍取同一成稿编号。 */
    public RequestV1(
        CategoryV1 category,
        String stableIdentity,
        String company,
        String market,
        String event,
        String bias,
        String pressure,
        String eventCode,
        String actor,
        String stage,
        ImportanceV1 importance) {
      this.category = Objects.requireNonNull(category, "category");
      this.stableIdentity = requireText(stableIdentity, "stableIdentity");
      this.company = requireText(company, "company");
      this.market = requireText(market, "market");
      this.event = requireText(event, "event");
      this.bias = requireText(bias, "bias");
      this.pressure = requireText(pressure, "pressure");
      this.eventCode = eventCode == null ? "" : eventCode;
      this.actor = actor == null ? "" : actor;
      this.stage = stage == null ? "" : stage;
      this.importance = Objects.requireNonNull(importance, "importance");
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
   * 解析一条本地化多模板新闻；同一稳定身份只选择一个完整成稿编号。
   *
   * <p>标题、正文和背景必须来自完全相同的编号：过去的三池独立抽槽虽然组合数很大， 却会把不同语气和重点的段落拼在一起，形成不自然的“模板感”。现在由稳定事件身份
   * 计算一个编号，再读取该编号下的三段完整成稿；重绘、读档和切换语言仍保持同一篇新闻， 不依赖语言相关哈希或浮点随机数。
   */
  public static CopyV1 resolve(RequestV1 request, LookupV1 lookup) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(lookup, "lookup");
    String family = militaryFamily(request.eventCode);
    boolean military = !family.isEmpty();
    String digestSeed =
        request.stableIdentity
            + "\u001f"
            + request.category.keySegment()
            + (military ? "\u001f" + family : "");
    byte[] digest = stableDigest(digestSeed);
    // 普通稿与军事稿都按完整成稿池的共享上限取模，具体模板池再由 familyPrefix 分开。
    int variantIndex = Byte.toUnsignedInt(digest[0]) % STORY_VARIANT_COUNT;

    String categoryKey = CATEGORY_PREFIX + request.category.keySegment();
    String category = lookup.text(categoryKey, request.event);
    String familyPrefix = military ? "war." : "";
    String titleKey = TEMPLATE_PREFIX + familyPrefix + "headline." + variantIndex;
    String bodyKey = TEMPLATE_PREFIX + familyPrefix + "body." + variantIndex;
    String titleFallback =
        military
            ? request.actor + " · " + request.event + " · " + request.market
            : request.company + " · " + request.market + " · " + request.event;
    String bodyFallback =
        military
            ? request.actor
                + " · "
                + request.stage
                + " · "
                + request.market
                + " · "
                + request.company
            : request.company
                + " · "
                + request.market
                + " · "
                + request.event
                + " · "
                + request.bias
                + " "
                + request.pressure;
    String title = render(lookup.text(titleKey, titleFallback), request, false);
    String body = render(lookup.text(bodyKey, bodyFallback), request, true);
    String contextFallback =
        request.company
            + " · "
            + request.market
            + " · "
            + request.event
            + (military ? " · " + request.actor + " · " + request.stage : "");
    String context =
        render(
            lookup.text(
                TEMPLATE_PREFIX + familyPrefix + "context." + variantIndex, contextFallback),
            request,
            true);
    String summary = body;
    StringBuilder article = new StringBuilder(summary).append("\n\n").append(context);
    appendBackgroundParagraphs(
        article, request.importance, variantIndex, lookup, request.company, null);
    return new CopyV1(category, title, summary, article.toString());
  }

  /**
   * 解析季度、半年度或年度经营报告模板。
   *
   * <p>同一公司、同一周期和同一报告类型按稳定身份只选择一个完整报告成稿编号，标题、 主体和背景解读同属一套，不能跨编号拼接。这样每日刷新只更新事实占位符，不会随机跳稿。
   */
  public static CopyV1 resolveReport(ReportRequestV1 request, LookupV1 lookup) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(lookup, "lookup");
    byte[] digest =
        stableDigest(
            request.stableIdentity + "\u001freport\u001f" + request.periodType.keySegment());
    int variantIndex = Byte.toUnsignedInt(digest[0]) % REPORT_VARIANT_COUNT;
    String category = lookup.text(CATEGORY_PREFIX + "report", request.periodType.keySegment());
    String titleKey = TEMPLATE_PREFIX + "report.headline." + variantIndex;
    String bodyKey = TEMPLATE_PREFIX + "report.body." + variantIndex;
    String titleFallback = request.company + " · " + request.period + " · " + request.status;
    String bodyFallback = request.operations + " · " + request.scale + " · " + request.markets;
    String title = renderReport(lookup.text(titleKey, titleFallback), request, false);
    String body = renderReport(lookup.text(bodyKey, bodyFallback), request, true);
    String contextFallback = request.period + " · " + request.status + " · " + request.coverage;
    String context =
        renderReport(
            lookup.text(TEMPLATE_PREFIX + "report.context." + variantIndex, contextFallback),
            request,
            true);
    ImportanceV1 importance =
        request.periodType == ReportPeriodV1.ANNUAL ? ImportanceV1.MAJOR : ImportanceV1.NORMAL;
    StringBuilder article = new StringBuilder(body).append("\n\n").append(context);
    appendBackgroundParagraphs(article, importance, variantIndex, lookup, request.company, request);
    return new CopyV1(category, title, body, article.toString());
  }

  /**
   * 按新闻重要程度追加统一背景解释段。
   *
   * <p>主稿的标题、导语和首段解读仍严格取同一编号；这里只追加不依赖具体事件细节的 “如何理解影响”段落，普通新闻 1 段、重大事件 3 段、简讯不加段。背景段与主稿分开
   * 成段，不冒充事实，也不会改变同一事件的稳定事实和方向。
   */
  private static void appendBackgroundParagraphs(
      StringBuilder article,
      ImportanceV1 importance,
      int variantIndex,
      LookupV1 lookup,
      String company,
      ReportRequestV1 reportRequest) {
    int count = importance == ImportanceV1.BRIEF ? 0 : importance == ImportanceV1.MAJOR ? 3 : 1;
    for (int offset = 0; offset < count; offset++) {
      int index = (variantIndex + offset * 5) % BACKGROUND_VARIANT_COUNT;
      String key = TEMPLATE_PREFIX + "background." + index;
      String raw = lookup.text(key, "");
      if (raw == null || raw.isEmpty()) {
        continue;
      }
      String rendered =
          reportRequest == null
              ? raw.replace("{company}", company == null ? "" : company)
              : renderReport(raw, reportRequest, true);
      if (!rendered.isEmpty()) {
        article.append("\n\n").append(rendered);
      }
    }
  }

  private static String render(String template, RequestV1 request, boolean includeDirection) {
    String rendered =
        Objects.requireNonNull(template, "template")
            .replace("{company}", request.company)
            .replace("{market}", request.market)
            .replace("{event}", request.event)
            .replace("{actor}", request.actor)
            .replace("{stage}", request.stage);
    if (includeDirection) {
      rendered = rendered.replace("{bias}", request.bias).replace("{pressure}", request.pressure);
    }
    return rendered;
  }

  private static String militaryFamily(String eventCode) {
    if (eventCode == null || eventCode.isEmpty()) {
      return "";
    }
    String normalized = eventCode.toLowerCase(java.util.Locale.ROOT);
    if (normalized.contains("takeover") || normalized.contains("capture")) {
      return "takeover";
    }
    if (normalized.contains("blockade")) {
      return "blockade";
    }
    if (normalized.contains("raid")) {
      return "raid";
    }
    if (normalized.contains("punitive")) {
      return "punitive";
    }
    if (normalized.contains("expedition") || normalized.contains("invasion")) {
      return "expedition";
    }
    if (normalized.contains("pirate") || normalized.contains("luddic")) {
      return "hostility";
    }
    if (normalized.contains("hostility") || normalized.contains("war")) {
      return "hostility";
    }
    return "";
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
