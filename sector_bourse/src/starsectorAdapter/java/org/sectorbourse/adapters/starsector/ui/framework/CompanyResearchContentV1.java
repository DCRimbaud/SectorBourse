/*
 * 职责：描述公司研究页的页签、声明式正文块、表格行和可选分页动作。
 * 输入/输出：业务层提供已格式化文字、列规格和主题语义，输出不可变内容供共享视图构造。
 * 不变量：列规格与行单元格数量一致；页签索引和分页动作在构造期校验。
 * 边界：不读取工作区、市场、存档或本地化资源，不执行命令，不生成财务或新闻数据。
 * 失败语义：空页签、列数不一致、非法权重或空动作立即拒绝。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 运行时和离屏示意共同消费的公司正文声明。 */
public final class CompanyResearchContentV1 {
  /** 主题语义色；组件绘制时再解析为当前主题 ARGB。 */
  public enum ToneV1 implements UiThemedToneV1 {
    TEXT(UiSemanticToneV1.TEXT),
    MUTED(UiSemanticToneV1.MUTED),
    INFO(UiSemanticToneV1.INFO),
    POSITIVE(UiSemanticToneV1.POSITIVE),
    NEGATIVE(UiSemanticToneV1.NEGATIVE),
    WARNING(UiSemanticToneV1.WARNING),
    FOCUS(UiSemanticToneV1.ACCENT);

    private final UiSemanticToneV1 semantic;

    ToneV1(UiSemanticToneV1 semantic) {
      this.semantic = semantic;
    }

    @Override
    public UiSemanticToneV1 semanticTone() {
      return semantic;
    }
  }

  /** 正文文字层级。 */
  public enum TextRoleV1 {
    SECTION,
    BODY,
    CAPTION
  }

  /** 正文块基类；当前允许文字、表格和信号多空 PK 块。 */
  public abstract static class BlockV1 {
    private BlockV1() {}
  }

  /** 一段按共享字体测量规则换行的文字。 */
  public static final class TextBlockV1 extends BlockV1 {
    private final TextRoleV1 role;
    private final ToneV1 tone;
    private final String text;
    private final List<UiTextHighlightV1> highlights;

    private TextBlockV1(
        TextRoleV1 role, ToneV1 tone, String text, List<UiTextHighlightV1> highlights) {
      this.role = Objects.requireNonNull(role, "role");
      this.tone = Objects.requireNonNull(tone, "tone");
      this.text = Objects.requireNonNull(text, "text");
      List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
      if (highlights != null) {
        for (UiTextHighlightV1 highlight : highlights) {
          copied.add(Objects.requireNonNull(highlight, "highlight"));
        }
      }
      this.highlights = Collections.unmodifiableList(copied);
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

    public List<UiTextHighlightV1> highlights() {
      return highlights;
    }
  }

  /** 单个表格列规格。 */
  public static final class ColumnV1 {
    private final String header;
    private final float weight;
    private final int minimumWidth;
    private final UiTextAlignment alignment;
    private final boolean semanticColor;

    public ColumnV1(String header, float weight, int minimumWidth, UiTextAlignment alignment) {
      this(header, weight, minimumWidth, alignment, false);
    }

    public ColumnV1(
        String header,
        float weight,
        int minimumWidth,
        UiTextAlignment alignment,
        boolean semanticColor) {
      this.header = Objects.requireNonNull(header, "header");
      if (!Float.isFinite(weight) || weight < 0f || minimumWidth <= 0) {
        throw new IllegalArgumentException("table column weight/width is invalid");
      }
      this.weight = weight;
      this.minimumWidth = minimumWidth;
      this.alignment = Objects.requireNonNull(alignment, "alignment");
      this.semanticColor = semanticColor;
    }

    public String header() {
      return header;
    }

    public float weight() {
      return weight;
    }

    public int minimumWidth() {
      return minimumWidth;
    }

    public UiTextAlignment alignment() {
      return alignment;
    }

    public boolean semanticColor() {
      return semanticColor;
    }
  }

  /** 一行已格式化表格文字。 */
  public static final class RowV1 {
    private final String rowId;
    private final List<String> cells;
    private final ToneV1 tone;

    public RowV1(String rowId, List<String> cells, ToneV1 tone) {
      String checkedId = Objects.requireNonNull(rowId, "rowId").trim();
      if (checkedId.isEmpty()) {
        throw new IllegalArgumentException("rowId must not be blank");
      }
      if (cells == null) {
        throw new IllegalArgumentException("cells must not be null");
      }
      this.rowId = checkedId;
      this.cells = Collections.unmodifiableList(new ArrayList<String>(cells));
      this.tone = Objects.requireNonNull(tone, "tone");
    }

    public String rowId() {
      return rowId;
    }

    public List<String> cells() {
      return cells;
    }

    public ToneV1 tone() {
      return tone;
    }
  }

  /** 表格块及可选标题。 */
  public static final class TableBlockV1 extends BlockV1 {
    private final String title;
    private final List<ColumnV1> columns;
    private final List<RowV1> rows;

    private TableBlockV1(String title, List<ColumnV1> columns, List<RowV1> rows) {
      this.title = title == null ? "" : title;
      if (columns == null || columns.isEmpty()) {
        throw new IllegalArgumentException("table block requires at least one column");
      }
      List<ColumnV1> copiedColumns = new ArrayList<ColumnV1>(columns.size());
      for (ColumnV1 column : columns) {
        copiedColumns.add(Objects.requireNonNull(column, "column"));
      }
      List<RowV1> copiedRows = new ArrayList<RowV1>();
      if (rows != null) {
        for (RowV1 row : rows) {
          RowV1 checked = Objects.requireNonNull(row, "row");
          if (checked.cells.size() != copiedColumns.size()) {
            throw new IllegalArgumentException("table row cell count must equal column count");
          }
          copiedRows.add(checked);
        }
      }
      this.columns = Collections.unmodifiableList(copiedColumns);
      this.rows = Collections.unmodifiableList(copiedRows);
    }

    public String title() {
      return title;
    }

    public List<ColumnV1> columns() {
      return columns;
    }

    public List<RowV1> rows() {
      return rows;
    }
  }

  /** 一段按真实模型权重绘制的多空 PK 条；颜色由当前主题的涨跌配色约定解析。 */
  public static final class SignalBalanceBlockV1 extends BlockV1 {
    private final SignalBalanceContentV1 content;

    private SignalBalanceBlockV1(SignalBalanceContentV1 content) {
      this.content = Objects.requireNonNull(content, "content");
    }

    public SignalBalanceContentV1 content() {
      return content;
    }
  }

  /** 新闻正文内需要独立着色的精确子串；显式 ARGB 优先，否则在绘制时解析语义主题色。 */
  public static final class NewsHighlightV1 {
    private final String text;
    private final ToneV1 tone;
    private final int colorArgb;

    /** 创建跟随当前主题解析的语义高亮。 */
    public NewsHighlightV1(String text, ToneV1 tone) {
      this(text, tone, 0);
    }

    /** 创建携带公司/势力识别色的显式高亮。 */
    public NewsHighlightV1(String text, int colorArgb) {
      this(text, ToneV1.TEXT, colorArgb);
    }

    private NewsHighlightV1(String text, ToneV1 tone, int colorArgb) {
      String checked = Objects.requireNonNull(text, "text").trim();
      if (checked.isEmpty()) {
        throw new IllegalArgumentException("news highlight text must not be blank");
      }
      this.text = checked;
      this.tone = Objects.requireNonNull(tone, "tone");
      if (colorArgb != 0 && (colorArgb >>> 24) == 0) {
        throw new IllegalArgumentException("news highlight color must be visible");
      }
      this.colorArgb = colorArgb;
    }

    public String text() {
      return text;
    }

    public ToneV1 tone() {
      return tone;
    }

    /** 返回显式 ARGB；零值表示绘制时从 tone 解析。 */
    public int colorArgb() {
      return colorArgb;
    }
  }

  /**
   * 一条已格式化的公司新闻卡片。
   *
   * <p>标题、正文和高亮子串均由调用方结合统一语言包与稳定事件身份生成；本 DTO 不拼接语言、 不在绘制阶段查表，也不修改公司或市场状态。`rowId`
   * 只用于测试和稳定检索，不进入业务哈希。
   */
  public static final class NewsCardV1 {
    private final String rowId;
    private final String date;
    private final String category;
    private final String title;
    private final String body;
    private final String market;
    private final String bias;
    private final ToneV1 tone;
    private final List<NewsHighlightV1> bodyHighlights;

    public NewsCardV1(
        String rowId,
        String date,
        String category,
        String title,
        String body,
        String market,
        String bias,
        ToneV1 tone) {
      this(
          rowId,
          date,
          category,
          title,
          body,
          market,
          bias,
          tone,
          Collections.<NewsHighlightV1>emptyList());
    }

    /** 创建带精确子串高亮的新闻卡片；空列表保持普通纯色正文。 */
    public NewsCardV1(
        String rowId,
        String date,
        String category,
        String title,
        String body,
        String market,
        String bias,
        ToneV1 tone,
        List<NewsHighlightV1> bodyHighlights) {
      String checkedId = Objects.requireNonNull(rowId, "rowId").trim();
      if (checkedId.isEmpty()) {
        throw new IllegalArgumentException("news card rowId must not be blank");
      }
      this.rowId = checkedId;
      this.date = Objects.requireNonNull(date, "date");
      this.category = Objects.requireNonNull(category, "category");
      this.title = requireText(title, "news card title");
      this.body = requireText(body, "news card body");
      this.market = Objects.requireNonNull(market, "market");
      this.bias = Objects.requireNonNull(bias, "bias");
      this.tone = Objects.requireNonNull(tone, "tone");
      List<NewsHighlightV1> copied = new ArrayList<NewsHighlightV1>();
      if (bodyHighlights != null) {
        for (NewsHighlightV1 highlight : bodyHighlights) {
          copied.add(Objects.requireNonNull(highlight, "news highlight"));
        }
      }
      this.bodyHighlights = Collections.unmodifiableList(copied);
    }

    public String rowId() {
      return rowId;
    }

    public String date() {
      return date;
    }

    public String category() {
      return category;
    }

    public String title() {
      return title;
    }

    public String body() {
      return body;
    }

    public String market() {
      return market;
    }

    public String bias() {
      return bias;
    }

    public ToneV1 tone() {
      return tone;
    }

    /** 返回正文和标题可复用的精确子串高亮；未命中的子串不会影响普通绘制。 */
    public List<NewsHighlightV1> bodyHighlights() {
      return bodyHighlights;
    }
  }

  /** 纵向排列的公司新闻卡片组；数量由调用方分页或预算决定，模型本身不设业务行上限。 */
  public static final class NewsFeedBlockV1 extends BlockV1 {
    private final List<NewsCardV1> cards;

    private NewsFeedBlockV1(List<NewsCardV1> cards) {
      if (cards == null) {
        throw new IllegalArgumentException("news feed cards must not be null");
      }
      List<NewsCardV1> copied = new ArrayList<NewsCardV1>(cards.size());
      for (NewsCardV1 card : cards) {
        copied.add(Objects.requireNonNull(card, "news card"));
      }
      this.cards = Collections.unmodifiableList(copied);
    }

    public List<NewsCardV1> cards() {
      return cards;
    }
  }

  /** 固定在正文底部的分页状态与动作。 */
  public static final class PagerV1 {
    private final String status;
    private final String previousLabel;
    private final String nextLabel;
    private final boolean previousEnabled;
    private final boolean nextEnabled;
    private final Runnable previousAction;
    private final Runnable nextAction;

    public PagerV1(
        String status,
        String previousLabel,
        String nextLabel,
        boolean previousEnabled,
        boolean nextEnabled,
        Runnable previousAction,
        Runnable nextAction) {
      this.status = Objects.requireNonNull(status, "status");
      this.previousLabel = Objects.requireNonNull(previousLabel, "previousLabel");
      this.nextLabel = Objects.requireNonNull(nextLabel, "nextLabel");
      this.previousEnabled = previousEnabled;
      this.nextEnabled = nextEnabled;
      this.previousAction = Objects.requireNonNull(previousAction, "previousAction");
      this.nextAction = Objects.requireNonNull(nextAction, "nextAction");
    }

    public String status() {
      return status;
    }

    public String previousLabel() {
      return previousLabel;
    }

    public String nextLabel() {
      return nextLabel;
    }

    public boolean previousEnabled() {
      return previousEnabled;
    }

    public boolean nextEnabled() {
      return nextEnabled;
    }

    public Runnable previousAction() {
      return previousAction;
    }

    public Runnable nextAction() {
      return nextAction;
    }
  }

  private final List<String> tabLabels;
  private final int selectedIndex;
  private final List<BlockV1> blocks;
  private final PagerV1 pager;

  /** 创建一份完整公司正文；分页为空时正文占满剩余高度。 */
  public CompanyResearchContentV1(
      List<String> tabLabels, int selectedIndex, List<BlockV1> blocks, PagerV1 pager) {
    if (tabLabels == null || tabLabels.isEmpty()) {
      throw new IllegalArgumentException("company research requires at least one tab");
    }
    List<String> copiedTabs = new ArrayList<String>(tabLabels.size());
    for (String label : tabLabels) {
      copiedTabs.add(Objects.requireNonNull(label, "tab label"));
    }
    if (selectedIndex < 0 || selectedIndex >= copiedTabs.size()) {
      throw new IllegalArgumentException("selected tab index is outside tab range");
    }
    List<BlockV1> copiedBlocks = new ArrayList<BlockV1>();
    if (blocks != null) {
      for (BlockV1 block : blocks) {
        copiedBlocks.add(Objects.requireNonNull(block, "block"));
      }
    }
    this.tabLabels = Collections.unmodifiableList(copiedTabs);
    this.selectedIndex = selectedIndex;
    this.blocks = Collections.unmodifiableList(copiedBlocks);
    this.pager = pager;
  }

  /** 创建一段文字块。 */
  public static TextBlockV1 text(TextRoleV1 role, ToneV1 tone, String text) {
    return new TextBlockV1(role, tone, text, Collections.<UiTextHighlightV1>emptyList());
  }

  /** 创建只在多个精确子串上使用独立颜色的文字块。 */
  public static TextBlockV1 highlightedText(
      TextRoleV1 role, ToneV1 tone, String text, UiTextHighlightV1... highlights) {
    List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
    if (highlights != null) {
      Collections.addAll(copied, highlights);
    }
    return new TextBlockV1(role, tone, text, copied);
  }

  /** 创建表格块；空行集仍显示带标题和表头的空表。 */
  public static TableBlockV1 table(String title, List<ColumnV1> columns, List<RowV1> rows) {
    return new TableBlockV1(title, columns, rows);
  }

  /** 创建只保留两侧权重的多空 PK 条。 */
  public static SignalBalanceBlockV1 signalBalance(long bullishWeight, long bearishWeight) {
    return new SignalBalanceBlockV1(SignalBalanceContentV1.of(bullishWeight, bearishWeight));
  }

  /** 创建一组公司新闻卡片；空列表渲染为空组而不是伪造新闻。 */
  public static NewsFeedBlockV1 newsFeed(List<NewsCardV1> cards) {
    return new NewsFeedBlockV1(cards);
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }

  public List<String> tabLabels() {
    return tabLabels;
  }

  public int selectedIndex() {
    return selectedIndex;
  }

  public List<BlockV1> blocks() {
    return blocks;
  }

  public PagerV1 pager() {
    return pager;
  }
}
