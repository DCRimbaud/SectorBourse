/*
 * 职责：为离屏重做预览提供中文到英文的显示文案映射。
 * 输入/输出：预览绘制原语传入的固定中文样本输出对应英文样本；不参与正式 UI 本地化。
 * 边界：只覆盖预览样本文案；正式游戏文案仍只来自 en-US / zh-Hans 语言包。
 */
package org.sectorbourse.preview;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 预览专用英文显示副本；只用于检查英文长度和布局。 */
final class PreviewCopyV1 {
  private static final Map<String, String> ENGLISH = build();
  private static final Set<String> REPORTED_MISSING = new HashSet<String>();
  private static final Set<String> REPORTED_TRUNCATIONS = new HashSet<String>();

  private PreviewCopyV1() {}

  static boolean english() {
    String locale = System.getProperty("sxb.preview.locale", "zh-CN");
    return locale != null && locale.toLowerCase(Locale.ROOT).startsWith("en");
  }

  /**
   * 为热力图窄瓦片提供紧凑英文公司短名；非英文环境保持完整中文法定名。
   *
   * <p>完整名仍用于列表、排行与检查器；只有面积紧张的 tile 代表公司标签调用本出口，避免为了塞下 英文全称而把公司身份缩成无法识别的截断片段。
   */
  static String compactLeaderName(String value) {
    if (!english() || value == null) {
      return value == null ? "" : value;
    }
    switch (value) {
      case "天工集团":
        return "Tiangong";
      case "德拉孔舰队系统":
        return "Drakon";
      case "晶格材料集团":
        return "Lattice";
      case "普拉克斯民生供应集团":
        return "Praxis";
      case "辛达安达拉达动力":
        return "Andrada";
      case "奥雷利安工业集团":
        return "Aurelian";
      case "科尔文材料集团":
        return "Corvin";
      case "三相基因集团":
        return "TriArc";
      case "远洋系统集团":
        return "Pelagic";
      case "速子矢量集团":
        return "Tachyon";
      case "哈尔登民生集团":
        return "Halden";
      default:
        return t(value);
    }
  }

  static String t(String text) {
    if (text == null || !english()) {
      return text == null ? "" : text;
    }
    String translated = ENGLISH.get(text);
    if (translated != null) {
      return translated;
    }
    String patterned = translatePattern(text);
    if (patterned != null) {
      return patterned;
    }
    if (containsCjk(text) && REPORTED_MISSING.add(text)) {
      System.err.println(
          "MISSING_PREVIEW_COPY="
              + text.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n"));
    }
    return text;
  }

  /**
   * 把共享顶栏夹具的固定中文标签映射为生产本地化中的紧凑英文。
   *
   * <p>资金栏和五项导航使用较窄的列宽，通用词表里的 “Company”“Cash balance” 与 “Liabilities”
   * 会把布局压成省略号；这里只按顶栏语境替换为正式语言包已经采用的短词， 不改写预览词表中其他页面需要的完整译名。
   */
  static String headerText(String text) {
    if (!english()) {
      return text == null ? "" : text;
    }
    if ("公司".equals(text)) {
      return "Firms";
    }
    if ("净资产".equals(text)) {
      return "Net assets";
    }
    if ("现金余额".equals(text)) {
      return "Cash";
    }
    if ("总负债".equals(text)) {
      return "Debt";
    }
    return t(text);
  }

  private static String translatePattern(String text) {
    Matcher matcher = Pattern.compile("^(\\d+) 笔$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1) + " trades";
    }
    matcher = Pattern.compile("^(\\d+) 月$").matcher(text);
    if (matcher.matches()) {
      String[] months = {
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
      };
      int month = Integer.parseInt(matcher.group(1));
      if (month >= 1 && month <= 12) {
        return months[month - 1];
      }
    }
    matcher = Pattern.compile("^(\\d+) 天$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1) + " days";
    }
    matcher = Pattern.compile("^(\\d+) 盈 / (\\d+) 亏$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1) + "↑ / " + matcher.group(2) + "↓";
    }
    matcher = Pattern.compile("^本月累计 (.+)$").matcher(text);
    if (matcher.matches()) {
      return "Month P&L " + matcher.group(1);
    }
    matcher = Pattern.compile("^年度累计 (.+)$").matcher(text);
    if (matcher.matches()) {
      return "Year P&L " + matcher.group(1);
    }
    matcher = Pattern.compile("^盈利 (\\d+) 天 / 亏损 (\\d+) 天 · 胜率 ([0-9.]+%)$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1)
          + " up days / "
          + matcher.group(2)
          + " down · "
          + matcher.group(3)
          + " win";
    }
    matcher = Pattern.compile("^盈利月 (\\d+) / 亏损月 (\\d+) · 月度胜率 ([0-9.]+%)$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1)
          + " up months / "
          + matcher.group(2)
          + " down · "
          + matcher.group(3)
          + " win";
    }
    matcher = Pattern.compile("^206 年 12 个月 · 已记录 (\\d+) 个交易日$").matcher(text);
    if (matcher.matches()) {
      return "206 · 12 months · " + matcher.group(1) + " recorded sessions";
    }
    matcher = Pattern.compile("^当日收益率 ([+-]?[0-9.]+%)$").matcher(text);
    if (matcher.matches()) {
      return "Daily return " + matcher.group(1);
    }
    matcher = Pattern.compile("^折合 ([+-]?[0-9.]+K cr)$").matcher(text);
    if (matcher.matches()) {
      return "Equals " + matcher.group(1);
    }
    matcher = Pattern.compile("^页 (\\d+)/(\\d+)   (\\d+) 条事件(?:   (\\d+) 条未显示)?$").matcher(text);
    if (matcher.matches()) {
      String result =
          "Page "
              + matcher.group(1)
              + "/"
              + matcher.group(2)
              + " · "
              + matcher.group(3)
              + " events";
      return matcher.group(4) == null ? result : result + " · " + matcher.group(4) + " more";
    }
    matcher = Pattern.compile("^([\\d,]+) 股$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1) + " sh";
    }
    matcher = Pattern.compile("^限价买 ([0-9.]+)$").matcher(text);
    if (matcher.matches()) {
      return "Buy limit " + matcher.group(1);
    }
    matcher = Pattern.compile("^限价卖 ([0-9.]+)$").matcher(text);
    if (matcher.matches()) {
      return "Sell limit " + matcher.group(1);
    }
    matcher = Pattern.compile("^持仓均价 ([0-9.]+)$").matcher(text);
    if (matcher.matches()) {
      return "Avg cost " + matcher.group(1);
    }
    matcher = Pattern.compile("^止损 ([0-9.]+)$").matcher(text);
    if (matcher.matches()) {
      return "Stop " + matcher.group(1);
    }
    matcher = Pattern.compile("^昨收 ([0-9.]+)$").matcher(text);
    if (matcher.matches()) {
      return "Prev " + matcher.group(1);
    }
    matcher = Pattern.compile("^量\\s*(.*)$").matcher(text);
    if (matcher.matches()) {
      return matcher.group(1).isEmpty() ? "Vol" : "Vol " + matcher.group(1);
    }
    matcher = Pattern.compile("^上涨 (\\d+)   下跌 (\\d+)   平盘 (\\d+)$").matcher(text);
    if (matcher.matches()) {
      return "Up "
          + matcher.group(1)
          + " · Down "
          + matcher.group(2)
          + " · Flat "
          + matcher.group(3);
    }
    matcher = Pattern.compile("^领涨 (.+) ([+-]?[0-9.]+%)$").matcher(text);
    if (matcher.matches()) {
      String leader = ENGLISH.get(matcher.group(1));
      return "Leader " + (leader == null ? matcher.group(1) : leader) + " " + matcher.group(2);
    }
    matcher = Pattern.compile("^页 (\\d+)/(\\d+)$").matcher(text);
    if (matcher.matches()) {
      return "Page " + matcher.group(1) + "/" + matcher.group(2);
    }
    matcher = Pattern.compile("^([^·]+) · ([A-Z]{3})$").matcher(text);
    if (matcher.matches()) {
      String faction = ENGLISH.get(matcher.group(1).trim());
      if (faction != null) {
        return faction + " · " + matcher.group(2);
      }
    }
    matcher = Pattern.compile("^装甲观测 · 边框高光 (\\d+)%$").matcher(text);
    if (matcher.matches()) {
      return "Armor Observation · Frame Glow " + matcher.group(1) + "%";
    }
    return null;
  }

  static void reportTruncation(String text, float maxWidth, int measuredWidth) {
    if (!english() || text == null || text.isEmpty()) {
      return;
    }
    String report =
        "TRUNCATED_PREVIEW_TEXT="
            + text.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")
            + " maxWidth="
            + String.format(Locale.ROOT, "%.1f", maxWidth)
            + " measured="
            + measuredWidth;
    if (REPORTED_TRUNCATIONS.add(report)) {
      System.err.println(report);
    }
  }

  /** 记录视图层手动省略后的英文文本，避免仅靠目检漏掉未超出边界的省略号。 */
  static void reportEllipsis(String text) {
    if (!english() || text == null || !text.endsWith("...")) {
      return;
    }
    String report = "TRUNCATED_PREVIEW_TEXT=" + text + " fitted=ellipsis";
    if (REPORTED_TRUNCATIONS.add(report)) {
      System.err.println(report);
    }
  }

  private static boolean containsCjk(String value) {
    for (int index = 0; index < value.length(); index++) {
      Character.UnicodeScript script = Character.UnicodeScript.of(value.charAt(index));
      if (script == Character.UnicodeScript.HAN) {
        return true;
      }
    }
    return false;
  }

  private static Map<String, String> build() {
    Map<String, String> map = new HashMap<String, String>();
    put(map, "交易", "Trade");
    put(map, "行情", "Markets");
    put(map, "订单", "Orders");
    put(map, "账户", "Account");
    put(map, "公司", "Company");
    put(map, "交易总监", "Desk");
    put(map, "舷窗", "Porthole");
    put(map, "关闭  [ESC]", "Close [ESC]");
    put(map, "关闭", "Close");
    put(map, "观景台", "Observation Deck");
    put(map, "观景控制", "Controls");
    put(map, "舷窗模式", "Porthole");
    put(map, "窗框高光", "Frame Glow");
    put(map, "夜间柔光", "Night Soft Light");
    put(map, "环境", "Scene");
    put(map, "星系", "System");
    put(map, "停泊点", "Berth");
    put(map, "窗外面", "Window View");
    put(map, "环境光", "Ambient Light");
    put(map, "冷白", "Cool White");
    put(map, "暖金", "Warm Gold");
    put(map, "靛蓝", "Indigo");
    put(map, "市场状态", "Market Status");
    put(map, "本地市场正常交易", "Local Market Open");
    put(map, "舰桥", "Bridge");
    put(map, "冷白 · 自动", "Cool White · Auto");
    put(map, "选中", "Selected");
    put(map, "预设", "Preset");
    put(map, "玛雅苏拉", "Mayasura");
    put(map, "深锚站", "Deep Anchor");
    put(map, "深空航道", "Deep Space Lane");
    put(map, "深锚站 · 正常交易", "Deep Anchor · Open");
    put(map, "深锚站 · 本地市场正常交易", "Deep Anchor · Local market open");
    put(map, "返回交易终端", "Back to Terminal");
    put(map, "当前星系", "Current System");
    put(map, "本地市场", "Local Market");
    put(map, "游戏时间", "Game Time");
    put(map, "公司研究 · 霸主前沿产业集团", "Company Research · Hegemony Frontier");
    put(map, "霸主前沿产业集团", "Hegemony Frontier");
    put(map, "公司研究 · 科尔文材料集团", "Company Research · Corvin Materials");
    put(map, "最新 1367.70", "Last 1367.70");
    put(
        map,
        "所属势力 霸主   行业 采矿   上市状态 正常   统计周期 12   覆盖市场 6",
        "Faction Hegemony   Industry Mining   Status Listed   Periods 12   Covered Markets 6");
    put(
        map,
        "所属势力 霸主   行业 边疆   目录状态 候选 / 产业未覆盖",
        "Faction Hegemony   Industry Frontier   Catalog Candidate / Uncovered");
    put(map, "当前存档暂无上市标的", "No listed instrument in this save");
    put(map, "数据覆盖率 92.4%", "Data Coverage 92.4%");
    put(map, "科尔文材料集团 - 采矿 - 有机物、矿石", "Corvin Materials - Mining - Organics, Ore");
    put(
        map,
        "买入 1367.10   卖出 1368.30   价差 1.20   现金余额 824.20K cr",
        "Bid 1367.10   Ask 1368.30   Spread 1.20   Cash 824.20K cr");
    put(
        map,
        "持仓 100   持仓均价 1326.00   风险 健康   保证金比例 184.2%",
        "Position 100   Avg Cost 1326.00   Risk Healthy   Margin 184.2%");
    put(map, "移除自选", "Remove Watchlist");
    put(map, "复核迁移", "Review migration");
    put(map, "行情概览", "Market Overview");
    put(map, "82 家上市公司", "82 listed companies");
    put(map, "51 上涨 / 27 下跌 / 4 平盘   待历史 0", "51 Up / 27 Down / 4 Flat · Pending 0");
    put(
        map,
        "观察周期 周涨跌   板块表现  消费品 -2.10%   防务 +1.40%",
        "Period 1W · Sectors: Consumer -2.10% · Defense +1.40%");
    put(
        map,
        "领涨 晶格材料集团 +4.80%   领跌 天工集团 -2.10%",
        "Leader Lattice Materials +4.80% · Laggard Tiangong Group -2.10%");
    put(map, "订单管理", "Order Management");
    put(map, "126 笔订单历史", "126 order history");
    put(map, "已完成 4 / 已撤销 2 / 已过期 1", "Filled 4 / Cancelled 2 / Expired 1");
    put(map, "历史订单只读 · 按创建顺序稳定显示", "Historical orders are read-only and creation-ordered");
    put(map, "风险 健康", "Risk Healthy");
    put(map, "7 笔活动委托", "7 active orders");
    put(
        map,
        "买入 4   卖出 3   订单预占 12.45K cr   现金余额 824.20K cr",
        "Buy 4 / Sell 3 · Reserved 12.45K cr · Cash 824.20K cr");
    put(map, "账户与风险", "Account & Risk");
    put(map, "净资产 1.24M cr", "Net Assets 1.24M cr");
    put(map, "可提取 612.40K cr", "Withdrawable 612.40K cr");
    put(map, "可提 612.40K cr", "Cash out 612.40K");
    put(
        map,
        "现金余额 824.20K cr   订单预占 12.45K cr   持仓价值 415.80K cr",
        "Cash 824.20K cr · Reserved 12.45K cr · Position Value 415.80K cr");
    put(map, "风险 健康   保证金比例 184.2%", "Risk Healthy · Margin Ratio 184.2%");

    put(map, "农业", "Agriculture");
    put(map, "水产", "Aquaculture");
    put(map, "采矿", "Mining");
    put(map, "精炼", "Refining");
    put(map, "能源加工", "Energy");
    put(map, "重工业", "Heavy Ind.");
    put(map, "消费品", "Consumer");
    put(map, "服务", "Services");
    put(map, "生医", "Life Sciences");
    put(map, "制造", "Manufacturing");
    put(map, "物流", "Logistics");
    put(map, "资源", "Resources");
    put(map, "工业", "Industry");
    put(map, "民生", "Consumer");
    put(map, "防务", "Defense");
    put(map, "科研服务", "Research Services");
    put(map, "边疆", "Frontier");
    put(map, "铁矿石", "Iron Ore");
    put(map, "精炼金属", "Refined");
    put(map, "重型机械", "Machinery");

    put(map, "公司列表", "Companies");
    put(map, "搜索公司、行业或势力", "Search name/sector");
    put(map, "搜索公司 / 行业 / 势力", "Search company / sector / faction");
    put(map, "势力", "Faction");
    put(map, "行业", "Industry");
    put(map, "行业筛选", "Industry filter");
    put(map, "状态", "Status");
    put(map, "全部", "All");
    put(map, "报告", "Reports");
    put(map, "全部势力", "All factions");
    put(map, "全部行业", "All industries");
    put(map, "清除", "Clear");
    put(map, "查看全部 →", "View all →");
    put(map, "查看全部公告", "View all news");
    put(map, "概览", "Overview");
    put(map, "经营资产", "Operations & Assets");
    put(map, "财务", "Financials");
    put(map, "股东股本", "Shareholders");
    put(map, "资讯", "News");
    put(map, "公司资讯", "News");
    put(map, "近期资讯", "Recent News");
    put(map, "公司状态", "Status");
    put(map, "公司行动", "Action");
    put(map, "经营", "Ops");
    put(map, "风险", "Risk");
    put(map, "活动", "Active");
    put(map, "历史", "History");
    put(map, "全部 7", "All 7");
    put(map, "本月", "Month");
    put(map, "最近", "Recent");
    put(map, "今天", "Now");
    put(map, "明日", "Next");
    put(map, "上市", "Listed");
    put(map, "停牌", "Halt");
    put(map, "候选", "Cand.");
    put(map, "已恢复", "Restored");
    put(map, "健康", "Healthy");
    put(map, "正常上市", "Listed");
    put(map, "覆盖明细", "Coverage breakdown");
    put(map, "可交易", "Tradable");
    put(map, "活跃", "Active");
    put(map, "通过", "Passed");
    put(map, "正常", "Normal");
    put(map, "警告", "Warning");
    put(map, "冻结", "Frozen");
    put(map, "买入", "Buy");
    put(map, "卖出", "Sell");
    put(map, "做多", "Long");
    put(map, "做空", "Short");
    put(map, "多头", "Long");
    put(map, "空头", "Short");
    put(map, "多", "Long");
    put(map, "空", "Short");
    put(map, "偏多", "Bullish");
    put(map, "偏空", "Bearish");
    put(map, "中性", "Neutral");
    put(map, "待触发", "Pending");
    put(map, "待执行", "Planned");
    put(map, "待", "Pending");
    put(map, "可撤", "Cancelable");
    put(map, "已成交", "Filled");
    put(map, "已结算", "Settled");
    put(map, "已入账", "Posted");
    put(map, "已扣款", "Charged");
    put(map, "已执行", "Executed");
    put(map, "部分成交", "Partial fill");
    put(map, "活动中", "Active");
    put(map, "已实现盈亏", "Realized P&L");
    put(map, "浮盈", "Unrealized P&L");

    put(map, "公司研究 · 科尔文材料集团", "Company Research · Corvin Materials");
    put(map, "科尔文材料集团", "Corvin Materials");
    put(map, "晶格材料集团", "Lattice Materials");
    put(map, "奥雷利安工业集团", "Aurelian Industries");
    put(map, "哈尔登民生集团", "Halden Consumer");
    put(map, "三相基因集团", "Trident Genomics");
    put(map, "速子矢量集团", "Tachyon Vector");
    put(map, "远洋系统集团", "Oceanic Systems");
    put(map, "深锚资源系统", "Deep Anchor Resources");
    put(map, "天工集团", "Tiangong Group");
    put(map, "圣化金属合作社", "Sanctified Metals Co-op");
    put(map, "子午线金属集团", "Meridian Metals");
    put(map, "轨道工厂制造公司", "Orbital Works Manufacturing");
    put(map, "霸主", "Hegemony");
    put(map, "天工联合", "Tiangong Compact");
    put(map, "速子科技", "Tri-Tachyon");
    put(map, "辛达强权", "Sindrian Diktat");
    put(map, "英仙座联盟", "Persean League");
    put(map, "卢德教会", "Luddic Church");
    put(map, "独立", "Independent");
    put(map, "第九战斗群", "Ninth Battlegroup");
    put(map, "人类帝国", "Human Empire");
    put(map, "KMC · 重工业", "KMC · Heavy Industry");
    put(map, "LMC · 资源", "LMC · Resources");
    put(map, "AIG · 工业", "AIG · Industry");
    put(map, "HCL · 民生", "HCL · Consumer");
    put(map, "TGG · 生医", "TGG · Life Sciences");
    put(map, "TVG · 防务", "TVG · Defense");
    put(map, "OSG · 物流", "OSG · Logistics");
    put(map, "DRS · 采矿", "DRS · Mining");
    put(map, "TGG · 制造", "TGG · Manufacturing");
    put(map, "SMC · 精炼", "SMC · Refining");
    put(map, "MMG · 精炼", "MMG · Refining");
    put(map, "OFW · 工业", "OFW · Industry");

    put(map, "账户权益", "Account Equity");
    put(map, "现金余额", "Cash balance");
    put(map, "浮动盈亏", "Unrealized P&L");
    put(map, "持仓市值", "Position Value");
    put(map, "今日盈亏", "Today's P&L");
    put(map, "净资产", "NAV");
    put(map, "总负债", "Liabilities");
    put(map, "可用保证金", "Avail. margin");
    put(map, "可用现金", "Available Cash");
    put(map, "订单预占", "Order Reserve");
    put(map, "订单冻结", "Order Reserve");
    put(map, "冻结资金", "Frozen Funds");
    put(map, "冻结/应付", "Frozen / Payable");
    put(map, "持仓价值", "Position Value");
    put(map, "持仓", "Book");
    put(map, "风险状态", "Risk Status");
    put(map, "风险与保证金", "Risk & Margin");
    put(map, "初始保证金", "Initial Margin");
    put(map, "维持保证金", "Maintenance Margin");
    put(map, "风险缓冲", "Risk Buffer");
    put(map, "保证金率", "Margin ratio");
    put(map, "风险刻度", "Risk Scale");
    put(map, "强平缓冲", "Liq. Buffer");
    put(map, "最大可买", "Max Buy");
    put(map, "强平 23%", "Liq 23%");
    put(map, "维持 30%", "Maint 30%");
    put(map, "预警 35%", "Warn 35%");
    put(map, "保证金检查通过", "Margin check passed");
    put(map, "资产构成", "Asset Mix");
    put(map, "保证金", "Margin");
    put(map, "初始", "Initial");
    put(map, "维持", "Maint.");
    put(map, "可用", "Avail.");
    put(map, "账户动态", "Activity");
    put(map, "账本流水", "Ledger");
    put(map, "成交", "Fills");
    put(map, "风险事件", "Risk Events");
    put(map, "时间", "Time");
    put(map, "类型", "Type");
    put(map, "说明", "Description");
    put(map, "现金影响", "Cash Impact");
    put(map, "方向", "Side");
    put(map, "数量", "Qty");
    put(map, "成本", "Cost");
    put(map, "现价", "Last");
    put(map, "市值", "Value");
    put(map, "盈亏", "P&L");
    put(map, "占比", "Weight");
    put(map, "资金划转", "Transfer");
    put(map, "存入", "Deposit");
    put(map, "取出", "Withdraw");
    put(map, "交易日历", "Calendar");
    put(map, "打开交易日历", "Open calendar");
    put(map, "收市结算", "Close Settlement");
    put(map, "融资利息", "Margin Interest");
    put(map, "月度股息", "Monthly div.");
    put(map, "借券费用", "Borrow Fee");
    put(map, "结算待办", "Settlement");
    put(map, "应付费用", "Payables");
    put(map, "下次扣费", "Next Charge");
    put(map, "偿还负债", "Repay Debt");
    put(map, "融资借款", "Margin Loan");
    put(map, "融资利息计提", "Margin Interest Accrual");
    put(map, "借券费用计提", "Borrow Fee Accrual");
    put(map, "月度股息入账", "Dividend posted");
    put(map, "本月累计", "Month P&L");
    put(map, "年度累计", "Year P&L");
    put(map, "206 年", "Year 206");
    put(map, "206 年 3 月", "Mar 206");
    put(map, "可用 612.40K cr", "Avail 612.4K");
    put(map, "可用 124.00K cr", "Avail 124K cr");
    put(map, "净敞口 +349.40K cr", "Net exposure +349.40K cr");
    put(
        map,
        "已实现盈亏 +11.93K · 分红 +2.40K · 费用 -0.62K",
        "Realized P&L +11.93K · Dividends +2.40K · Fees -0.62K");
    put(map, "206-03-26 · 第 26 个游戏日", "206-03-26 · Day 26");
    put(map, "平仓 天工集团", "Close Tiangong");
    put(map, "减仓 奥雷利安工业", "Trim Aurelian");
    put(map, "股息", "Dividend");
    put(map, "利息", "Interest");
    put(map, "借券", "Borrow");
    put(map, "买入 天工集团 40 股", "Buy Tiangong Group 40 sh");
    put(map, "日", "Sun");
    put(map, "一", "Mon");
    put(map, "二", "Tue");
    put(map, "三", "Wed");
    put(map, "四", "Thu");
    put(map, "五", "Fri");
    put(map, "六", "Sat");

    put(map, "活动委托", "Active orders");
    put(map, "今日成交", "Today's Fills");
    put(map, "需要关注", "Needs Attention");
    put(map, "搜索公司 / 类型", "Search company / type");
    put(map, "全部 7", "All 7");
    put(map, "可撤 5 笔", "5 cancelable");
    put(map, "可撤 5", "5 open");
    put(map, "异常 1", "1 alert");
    put(map, "共 4 笔", "4 orders");
    put(map, "悬停查看详情", "Hover for details");
    put(map, "委托详情", "Order Details");
    put(map, "价格路径", "Price Path");
    put(map, "执行约束", "Constraints");
    put(map, "切片记录", "Slice Log");
    put(map, "撤单", "Cancel");
    put(map, "查看公司", "View Company");
    put(map, "分批执行", "Batching");
    put(map, "今日上限", "Today's Limit");
    put(map, "今日剩余额度", "Remaining Today");
    put(map, "剩余批次", "Remaining Slices");
    put(map, "分批 1/4", "Batch 1/4");
    put(map, "分批 1/5", "Batch 1/5");
    put(map, "分批 2/5", "Batch 2/5");
    put(map, "分批 4", "Batch 4");
    put(map, "今日 20", "Today 20");
    put(map, "今日 20", "Today 20");
    put(map, "40 / 100 股", "40 / 100 sh");
    put(map, "40 / 100 已成交", "40 / 100 filled");
    put(map, "60 剩余", "60 left");
    put(map, "20 股", "20 sh");
    put(map, "120 股", "120 sh");
    put(map, "10.00M 股", "10.00M sh");
    put(map, "4,200 股", "4,200 sh");
    put(map, "3 批", "3 batches");
    put(map, "7 笔", "7 orders");
    put(map, "10 家", "10");
    put(map, "4 笔", "4");
    put(map, "4 项", "4");
    put(map, "1 笔", "1");
    put(map, "天工集团 · 限价买入", "Tiangong Group · Limit Buy");
    put(map, "天工集团 · 剩余 60 / 100 股", "Tiangong Group · 60 / 100 sh left");
    put(map, "限价 91.20", "Limit 91.20");
    put(map, "价格 91.20 · GTC · 自动分批", "Price 91.20 · GTC · Auto batch");
    put(map, "当日有效", "DAY");
    put(map, "价格触发", "Price Trigger");
    put(map, "基础止损", "Base Stop");
    put(map, "止损", "Stop");
    put(map, "市价", "Market");
    put(map, "限价", "Limit");
    put(map, "距限价 -1.60", "vs limit -1.60");
    put(map, "冻结 3.65K cr · 预计费用 1.82", "Frozen 3.65K cr · Fee 1.82");
    put(map, "冻结 3.65K · 费 1.82", "Frozen 3.65K · Fee 1.82");
    put(map, "预计 1.87K · 费 0.93", "Est. 1.87K · Fee 0.93");
    put(map, "预占 6.38K", "Reserved 6.38K");
    put(map, "成交 5.13K", "Filled 5.13K");
    put(map, "冻结 1.50K", "Frozen 1.50K");
    put(map, "成交 1.13K", "Filled 1.13K");
    put(map, "冻结 2.00K", "Frozen 2.00K");
    put(map, "成交额 3.65K", "Filled 3.65K");
    put(map, "撤回 1.87K", "Released 1.87K");
    put(map, "成交额 15.96K", "Filled 15.96K");
    put(map, "成交额 5.13K", "Filled 5.13K");
    put(map, "未成交 1.50K", "Unfilled 1.50K");
    put(map, "已成交 1.13K", "Filled 1.13K");
    put(map, "成交额 2.00K", "Filled 2.00K");
    put(map, "未成交 1.69K", "Unfilled 1.69K");
    put(map, "没有符合当前筛选的活动委托。", "No working orders match this filter.");
    put(map, "没有符合当前筛选的历史委托。", "No historical orders match this filter.");
    put(map, "预计费用", "Est. Fee");
    put(map, "有效期", "TIF");
    put(map, "价格", "Price");
    put(map, "成交额 8.64K", "Notional 8.64K");

    put(map, "最新价", "Last Price");
    put(map, "月营业收入", "Monthly Revenue");
    put(map, "基本面参考", "Fundamental Ref");
    put(map, "总股本 1,000 万股", "Shares 10.00M");
    put(map, "总股本", "Shares");
    put(map, "生命周期", "Lifecycle");
    put(map, "上市日期", "Listed Date");
    put(map, "覆盖市场", "Covered Markets");
    put(map, "观察窗口", "Observation Window");
    put(map, "数据覆盖", "Data Coverage");
    put(map, "当前经营与估值信号", "Operating & Valuation");
    put(map, "经营覆盖", "Coverage");
    put(map, "主要供给", "Primary Supply");
    put(map, "经营估计", "Operating Estimate");
    put(map, "月经营结果（估算） +171.00M", "Est. monthly result +171.00M");
    put(map, "经营快报", "Operating Brief");
    put(map, "估值空间", "Valuation Gap");
    put(map, "经营利润率", "Operating Margin");
    put(map, "总股本", "Shares");
    put(map, "我的持仓", "My Holdings");
    put(map, "交易快照", "Snapshot");
    put(map, "进入交易", "Open Trading");
    put(map, "买价", "Bid");
    put(map, "卖价", "Ask");
    put(map, "价差", "Spread");
    put(map, "市场时点", "Market Time");
    put(map, "占总股本 0.0012%", "0.0012% of shares");
    put(map, "月股息", "Monthly Dividend");
    put(map, "已实现盈亏", "Realized P&L");
    put(map, "风险检查", "Risk Check");
    put(map, "行业供给", "Industry Supply");
    put(map, "阿克斯尼亚", "Acharnia");
    put(map, "奥斯提亚港", "Ostia Port");
    put(map, "奥斯蒂亚港", "Ostia Port");
    put(map, "风蚀中枢", "Wind-Eroded Hub");
    put(map, "深锚站新增产线，季度供给能力上调", "Deep Anchor adds a line; quarterly supply raised");
    put(
        map,
        "深锚站新增产线，季度供给能力上调，模型把年度经营贡献上调 4.8%。",
        "Deep Anchor adds capacity; model raises annual operating contribution by 4.8%.");
    put(map, "奥斯蒂亚港设备维护延期 6 日", "Ostia Port maintenance delayed 6 days");
    put(
        map,
        "奥斯蒂亚港设备维护延期 6 日，相关商品供给缺口扩大，恢复窗口推后。",
        "Ostia Port maintenance delayed 6 days; supply gap widens and recovery is pushed back.");
    put(
        map,
        "科尔文材料集团完成第二轮完整观察，正式进入挂牌交易状态。",
        "Corvin Materials completes its second full review and lists for trading.");
    put(map, "完成两轮完整观察，进入挂牌状态", "Second full review complete; now listed");
    put(
        map,
        "重型机械产线完成升级，单位产出效率提升，下一交易日进入价格锚。",
        "Heavy machinery line upgraded; output efficiency rises and enters the price anchor next"
            + " session.");
    put(
        map,
        "区域护航费率上升，物流成本抬升，市场风险偏好回落。",
        "Regional escort rates rise, lifting logistics costs and weighing on risk appetite.");
    put(
        map,
        "深锚站至阿克斯尼亚航线恢复，运输周期缩短并带动补库。",
        "Deep Anchor–Acharnia route reopens; shorter cycles support restocking.");
    put(
        map,
        "本期股息登记日确定，持有 120 股预计对应 184.00 信用点。",
        "Record date set; 120 sh corresponds to an estimated 184.00 credits.");
    put(
        map,
        "主力精炼设施维护成本增加，季度利润率预测下调 0.7%。",
        "Main refinery maintenance costs rise; quarterly margin forecast cut 0.7%.");
    put(map, "远洋系统集团接近预警线", "Oceanic Systems nears warning line");

    put(map, "↑ 0.09% 当日", "↑ 0.09% today");
    put(map, "↑ 1.51% 当日", "↑ 1.51% today");
    put(map, "近90日", "90D");
    put(map, "↑ 23.4% 空间", "↑ 23.4% upside");
    put(map, "多 84%", "Long 84%");
    put(map, "多 92.5%", "Long 92.5%");
    put(map, "空 7.5%", "Short 7.5%");
    put(map, "强平 23%", "Liq 23%");
    put(map, "74% 可用", "74% available");
    put(map, "可用 612.40K", "Avail 612.40K");
    put(map, "可用 612.40K", "Avail 612.40K");
    put(map, "可用 124.00K", "Avail 124.00K");
    put(map, "可提 612.40K", "Avail 612.40K");
    put(map, "净敞口 +349.40K", "Net Exposure +349.40K");
    put(map, "↑ 0.09% 当日", "↑ 0.09% today");
    put(map, "3月 26日, 206", "Mar 26, 206");
    put(map, "经营利润率 33.3% · 6/6 来源", "Operating margin 33.3% · 6/6 sources");
    put(map, "分批 4", "Batch 4");
    put(map, "待触发 3", "Pending 3");
    put(map, "今日上限 20 股", "Daily limit 20 sh");
    put(map, "今日上限 20 股 · 剩余 3 批", "Daily limit 20 sh · 3 batches left");
    put(map, "已成交 20", "Filled 20");
    put(map, "待执行 20", "Planned 20");
    put(map, "已执行 40%", "40% done");
    put(map, "工业投产", "New Capacity");
    put(map, "设施停产延长", "Outage Extended");
    put(map, "公司上市", "Company Lists");
    put(map, "设施升级", "Facility Upgrade");
    put(map, "势力冲突", "Faction Tension");
    put(map, "贸易恢复", "Trade Resumes");
    put(map, "股权登记", "Record Date");
    put(map, "设备老化", "Equipment Aging");
    put(map, "偏多 +0.0195%", "Bullish +0.0195%");
    put(map, "偏多 +0.0160%", "Bullish +0.0160%");
    put(map, "偏多 +0.0122%", "Bullish +0.0122%");
    put(map, "偏空 -0.0108%", "Bearish -0.0108%");
    put(map, "偏空 -0.0252%", "Bearish -0.0252%");
    put(map, "偏空 -0.0084%", "Bearish -0.0084%");
    put(map, "预估 +2.40K", "Est. +2.40K");
    put(map, "日终", "EOD");
    put(map, "收入、成本与利润率趋势", "Revenue, cost, and margin trend");
    put(map, "产线数量", "Production lines");
    put(map, "设施利用率", "Utilization");
    put(map, "较上月 +3%", "+3% MoM");
    put(map, "6 个来源", "6 sources");
    put(map, "观察窗口 12", "Window 12");
    put(map, "季度趋势", "Quarterly Trend");
    put(map, "供给与覆盖", "Supply & Coverage");
    put(map, "覆盖证据", "Coverage");
    put(map, "主要股东", "Major Holders");
    put(map, "创始团队", "Founders");
    put(map, "机构持股", "Institutions");
    put(map, "自由流通", "Free Float");
    put(map, "我的持股", "My Holding");
    put(map, "创始 52%", "Founders 52%");
    put(map, "机构 28%", "Institutions 28%");
    put(map, "流通 20%", "Float 20%");
    put(map, "收入", "Revenue");
    put(map, "经营维护", "OpEx");
    put(map, "经营利润", "Op Profit");
    put(map, "利润率", "Margin");
    put(map, "本季 +4.8%", "QoQ +4.8%");
    put(map, "近四季稳定", "4Q stable");
    put(map, "覆盖 6/6", "Coverage 6/6");
    put(map, "同比 +4.8%", "YoY +4.8%");
    put(map, "同比 +1.2%", "YoY +1.2%");
    put(map, "利润率 33.3%", "Margin 33.3%");
    put(map, "冻结于上市日", "Frozen at listing");
    put(map, "月股息预估 184.00", "Est. dividend 184.00");
    put(map, "收入覆盖 6/6 · 维护覆盖 6/6", "Revenue 6/6 · OpEx 6/6");
    put(map, "覆盖市场 6 · 观察窗口 12", "Markets 6 · Window 12");
    put(map, "我的持股 120 · 月股息预估 184.00", "My holding 120 · Est. dividend 184.00");
    put(map, "历史委托", "History");
    put(map, "订单历史", "Order History");
    put(map, "已完成", "Filled");
    put(map, "已撤销", "Cancelled");
    put(map, "已过期", "Expired");
    put(map, "126 笔", "126 orders");
    put(map, "2 笔", "2 orders");
    put(map, "只读", "Read-only");
    put(map, "已释放", "Released");
    put(map, "全部 126", "All 126");
    put(map, "已成交 4", "Filled 4");
    put(map, "已撤销 2", "Cancelled 2");
    put(map, "已过期 1", "Expired 1");
    put(map, "0 剩余", "0 left");
    put(map, "40 / 40 已成交", "40 / 40 filled");
    put(map, "股本结构", "Share Structure");
    put(map, "信息", "Info");
    put(map, "融资利息次级扣款", "Interest Sub-charge");
    put(map, "分批 5/5", "Batch 5/5");
    put(map, "产能、设施利用率与供给覆盖", "Capacity, utilization, supply coverage");
    put(map, "采矿设施", "Mining Facilities");
    put(map, "精炼设施", "Refining Facilities");
    put(map, "物流码头", "Logistics Docks");
    put(map, "股本结构、主要股东与我的持股", "Share structure, major holders, my holding");
    put(map, "占比 0.0012%", "0.0012% stake");
    put(map, "预估", "Est.");

    // 以下为预览仪表盘中的紧凑英文文案；财务术语优先使用母语市场常见写法与常用缩写。
    put(map, "现金余额", "Cash balance");
    put(map, "可用保证金", "Avail. margin");
    put(map, "74% 可用", "74% free");
    put(map, "数据覆盖", "Coverage");
    put(map, "主要供给", "Main supply");
    put(map, "经营利润率", "Op. margin");
    put(map, "可交易", "Open");
    put(map, "可交易 · 持仓", "Open · Held");
    put(map, "可交易 · 委托", "Open · Orders");
    put(map, "偏多", "Bull");
    put(map, "偏空", "Bear");
    put(map, "偏多 +0.0195%", "Bull +0.0195%");
    put(map, "偏多 +0.0160%", "Bull +0.0160%");
    put(map, "偏多 +0.0122%", "Bull +0.0122%");
    put(map, "偏空 -0.0108%", "Bear -0.0108%");
    put(map, "偏空 -0.0252%", "Bear -0.0252%");
    put(map, "偏空 -0.0084%", "Bear -0.0084%");

    put(map, "钯金材料集团", "Palladium Materials");
    put(map, "边疆材料集团", "Solidax Materials");
    put(map, "德拉孔舰队系统", "Drakon Fleet Systems");
    put(map, "德墨忒尔农业集团", "Demeter Agriculture");
    put(map, "流光工坊集团", "Lumen Atelier");
    put(map, "普拉克斯民生供应集团", "Praxis Civil Supply");
    put(map, "萨耳珀东工业集团", "Sarpedon Industrial");
    put(map, "辛达安达拉达动力", "Andrada Power");
    put(map, "天佑丰收信托", "Providence Harvest");
    put(map, "自由农户合作社", "Freeholder Co-op");
    put(map, "诺维斯民生集团", "Novus Provision");
    put(map, "维拉工业集团", "Veyra Industrial");
    put(map, "商业服务", "Services");
    put(map, "生命科学", "Life Sciences");
    put(map, "商业服...", "Services");

    put(map, "自选行情", "Watchlist");
    put(map, "最新", "Last");
    put(map, "最新 / 周涨跌", "Last / 1W");
    put(map, "周涨跌 >", "1W >");
    put(map, "列表", "List");
    put(map, "板块热度", "Heatmap");
    put(map, "热力图", "Heatmap");
    put(map, "板块热度 · 周涨跌", "Sector Heat · 1W");
    put(map, "行业热力图 · 周涨跌", "Sector Heat · 1W");
    put(map, "公司热力图 · 周涨跌", "Company Heat · 1W");
    put(map, "板块排行", "Sector Ranking");
    put(map, "公司排行", "Company Ranking");
    put(map, "行情列表 · 周涨跌", "Market List · 1W");
    put(map, "暂无可用代表公司", "No representative");
    put(map, "领涨 ", "Leader ");
    put(
        map,
        "点击板块卡片会切回列表并筛选该行业；颜色只辅助表达方向，数值与家数始终显示。",
        "Select a sector tile to filter the list. Color shows direction; counts stay visible.");
    put(
        map,
        "82 家上市公司   上涨 51   下跌 27   平盘 4   待历史 0",
        "82 listed · Up 51 · Down 27 · Flat 4 · Pending 0");
    put(
        map,
        "观察周期 周涨跌   板块表现  消费品 -2.10%   防务 +1.40%   采矿 +0.70%   商业服务 -0.70%   能源加工 -0.60%   重工业"
            + " -0.59%",
        "1W · Consumer -2.10% · Defense +1.40% · Mining +0.70% · Services -0.70% · Energy -0.60% ·"
            + " Heavy Ind. -0.59%");
    put(map, "市场信息", "Market info");
    put(map, "公司与持仓", "Company & position");
    put(map, "当前市值", "Market cap");
    put(map, "最近更新", "Updated");
    put(map, "当前持仓", "Current position");
    put(map, "加入自选", "Add to Watchlist");
    put(map, "晶格材料集团 - 采矿 - 有机物、矿石", "Lattice Materials - Mining - Organics, Ore");
    put(map, " - 采矿 - 有机物、矿石", " - Mining - Organics, Ore");
    put(map, "今日 +2.10%   周涨跌 +4.80%", "Today +2.10% · 1W +4.80%");
    put(map, "买价 112.72   卖价 112.88   价差 0.16", "Bid 112.72 · Ask 112.88 · Spread 0.16");
    put(
        map,
        "资产规模（估算） 9.15M cr   覆盖市场 6   最近观察 206-03-05",
        "Est. assets 9.15M cr · Markets 6 · Last seen 206-03-05");
    put(map, "当前持仓 0   活动委托 0   市场状态 可交易", "Positions 0 · Active 0 · Market open");

    put(map, "分批 2/3", "Batch 2/3");
    put(map, "买价 1367.10   卖价 1368.30   价差 1.20", "Bid 1367.10 · Ask 1368.30 · Spread 1.20");
    put(map, "订单预占 136.77K cr", "Reserved 136.77K cr");
    put(map, "可用现金 824.20K cr", "Cash 824.20K cr");
    put(map, "预计成交额 136.77K cr", "Est. notional 136.77K cr");
    put(
        map,
        "逐日执行，每日使用不超过 10% 流动性，余额自动跨日。",
        "Runs daily with up to 10% of volume; the remainder rolls over.");
    put(map, "智能 买入", "Auto Buy");
    put(map, "持仓 100   持仓均价 1326.00", "Position 100 · Avg cost 1326.00");
    put(map, "杠杆", "Leverage");
    put(map, "多  数量 100   盈亏 +4.17K cr", "Long 100 · P&L +4.17K cr");
    put(map, "回报率 ", "Return ");
    put(
        map,
        "保证金 68.39K cr   杠杆 2.00x   保证金率 184.20%",
        "Margin 68.39K · Leverage 2.00x · Margin 184.20%");
    put(map, "开仓 1326.00   标记 1367.70   强平 无", "Entry 1326.00 · Mark 1367.70 · Liq. none");
    put(map, "固定止盈 1535.00 (+12.23%)", "Take-profit 1535.00 (+12.23%)");
    put(map, "止盈 1535.00 +12.23%", "TP 1535.00 +12.23%");
    put(map, "平仓比例 100%", "Close 100%");
    put(map, "可平 100 股", "100 sh to close");
    put(map, "100% / 100 股", "100% / 100 sh");
    put(
        map,
        "保证金收益达到 +10%（有效杠杆 2.00x）时触发；预计触发价为 1436.09。",
        "Triggers at +10% margin return (effective leverage 2.00x); est. trigger 1436.09.");
    put(map, "3 笔", "3 trades");
    put(map, "开", "Open");
    put(map, "高", "High");
    put(map, "低", "Low");
    put(map, "收", "Close");
    put(map, "量", "Vol");
    put(map, "量 ", "Vol ");
    put(map, "日K", "1D");
    put(map, "周K", "1W");
    put(map, "月K", "1M");
    put(map, "年K", "1Y");
    put(map, "K线", "Candles");
    put(map, "分时", "Intraday");
    put(map, "1月", "1M");
    put(map, "3月", "3M");
    put(map, "1年", "1Y");
    put(map, "复位", "Reset");
    put(map, "回合泳道", "Trips");
    put(map, "当前区间暂无已平仓回合", "No closed round trips in this range");
    put(map, "止损 1230.00", "Stop 1230.00");
    put(map, "昨收 1355.70", "Prev 1355.70");
    put(map, "持仓均价 1326.00", "Avg cost 1326.00");
    put(map, "限价买 1260.00", "Buy limit 1260.00");
    put(map, "限价卖 1522.50", "Sell limit 1522.50");
    put(
        map,
        "日K  |  Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动",
        "1D | Ctrl+Wheel both axes · Shift+Wheel X · Wheel Y · Drag");

    put(
        map,
        "82 家上市公司   7 笔活动委托   4 持仓批次   风险 健康",
        "82 listed · 7 active orders · 4 lots · Risk healthy");
    put(map, "持仓批次 4   活动委托 7", "Position lots 4 · Active orders 7");
    put(map, "当前风险 健康", "Current risk: healthy");
    put(
        map,
        "会话编号 00000041   日 240  市场时点 0   数据 已提交",
        "Session 00000041 · Day 240 · Market tick 0 · Committed");
    put(map, "最近读取失败 系统正常", "Last read failed · System OK");
    put(map, "状态 ACTIVE  允许写入 可写  映射身份 映射稳定", "State ACTIVE · Writable · Stable identity map");
    put(
        map,
        "上市 51   停牌 27   退市 4   结算 0   其他 0",
        "Listed 51 · Halted 27 · Delisted 4 · Settling 0 · Other 0");
    put(map, "市场点 240   风险   警告   风险预警", "Tick 240 · Risk · Warning · Alert");
    put(map, "市场点 240   订单   信息   活动中", "Tick 240 · Order · Info · Active");
    put(
        map,
        "市场点 240   市场   信息   已暂停 · 暂停交易   深锚资源系统",
        "Tick 240 · Market · Info · Halted · Deep Anchor Resources");
    put(map, "市场点 240   风险   信息   无风险敞口", "Tick 240 · Risk · Info · No exposure");
    put(map, "上下文  日期 206-03-14  活动 3  已显示 3", "Context · 206-03-14 · 3 events · 3 shown");
    put(
        map,
        "模型时点  散户 +0.12%  机构 -0.04%  势力 +0.08%  来源 3  压力 0.02%",
        "Model · Retail +0.12% · Inst. -0.04% · Faction +0.08% · 3 sources · Pressure 0.02%");
    put(
        map,
        "驱动  市场恢复  深锚站 / 食品  206-03-13  来源压力 +0.02%  原值 +0.02%  权重 1x",
        "Driver · Recovery · Deep Anchor / Food · 206-03-13 · Source +0.02% · Raw +0.02% · 1x");
    put(
        map,
        "驱动  市场压力  风蚀中枢 / 燃料  206-03-13  来源压力 -0.014%  原值 -0.014%  权重 1x",
        "Driver · Pressure · Wind-Eroded Hub / Fuel · 206-03-13 · Source -0.014% · Raw -0.014% ·"
            + " 1x");

    put(
        map,
        "待迁移公司 12    已可移植 228    独立市场不变 4    缺少目录条目 0",
        "Migrate 12 · Portable 228 · Standalone 4 · Missing 0");
    put(
        map,
        "待迁移公司 12    已可移植 228    独立市场不变 4    缺少目录条目 3",
        "Migrate 12 · Portable 228 · Standalone 4 · Missing 3");

    // 生产 retained 只读页、账户活动页与公司侧栏的完整句子必须整句映射后再交给字体测量；
    // 否则英文预览会按中文宽度切行，再把半截中文片段当作缺失翻译报告。
    put(map, "浮动盈亏  +15.75K cr  (+3.93%)", "Unrealized P&L +15.75K cr (+3.93%)");
    put(
        map,
        "健康   保证金比例 184.2%   保证金权益 1.24M cr   可用保证金 612.40K cr",
        "Healthy · Margin 184.2% · Equity 1.24M cr · Avail. 612.40K cr");
    put(
        map,
        "总敞口 21.80K cr   净敞口 8.20K cr   初始保证金 4.80K cr   维持保证金 2.70K cr",
        "Gross 21.80K cr · Net 8.20K cr · Initial 4.80K cr · Maint. 2.70K cr");
    put(
        map,
        "融资借款 0.0000 cr   无担保债务 0.0000 cr   已确认应付 0.0000 cr   风险缓冲 967.40K cr",
        "Margin loan 0.0000 cr · Unsecured 0.0000 cr · Payable 0.0000 cr · Buffer 967.40K cr");
    put(
        map,
        "召回 0   强制买券 0   活动风险订单 1   熔断状态 0",
        "Recalled 0 · Buy-in 0 · Risk orders 1 · Breakers 0");
    put(
        map,
        "成交结算  206-01-10  市场点 9  可用现金 +3.65K cr  已实现盈亏 +36.0000 cr  科尔文材料集团 x40",
        "Trade settlement · 206-01-10 · Tick 9 · Cash +3.65K cr · Realized +36.0000 cr · Corvin x40");
    put(
        map,
        "借券费  206-01-09  市场点 8  可用现金 -1.2000 cr  费用 +1.2000 cr",
        "Borrow fee · 206-01-09 · Tick 8 · Cash -1.2000 cr · Fee +1.2000 cr");
    put(
        map,
        "融资利息  206-01-08  市场点 7  可用现金 -18.4000 cr  费用 +18.4000 cr",
        "Margin interest · 206-01-08 · Tick 7 · Cash -18.4000 cr · Fee +18.4000 cr");
    put(
        map,
        "月度股息  206-01-05  市场点 4  可用现金 +24.0000 cr  股息 +24.0000 cr",
        "Monthly dividend · 206-01-05 · Tick 4 · Cash +24.0000 cr · Dividend +24.0000 cr");
    put(map, "市场  206-03-14  市场点 240  警告  风险预警", "Market · 206-03-14 · Tick 240 · Warning · Alert");
    put(map, "订单  206-03-13  市场点 239  信息  活动中", "Order · 206-03-13 · Tick 239 · Info · Active");
    put(
        map,
        "市场  206-03-12  市场点 238  信息  已暂停 · 暂停交易  深锚资源系统",
        "Market · 206-03-12 · Tick 238 · Info · Halted · Deep Anchor");
    put(
        map,
        "风险  206-03-11  市场点 237  信息  无风险敞口",
        "Risk · 206-03-11 · Tick 237 · Info · No exposure");
    put(
        map,
        "参考价 1367.70  买价 1367.10  卖价 1368.30",
        "Reference 1367.70 · Bid 1367.10 · Ask 1368.30");
    put(
        map,
        "账户  现金余额 824.20K cr  订单预占 126.40K cr",
        "Account · Cash 824.20K cr · Reserved 126.40K cr");
    put(
        map,
        "持仓价值 136.77K cr  持仓批次 2  活动订单 2",
        "Position value 136.77K cr · Lots 2 · Active orders 2");
    put(map, "持仓  100  持仓均价 1326.00", "Position 100 · Avg cost 1326.00");
    put(map, "活动中  限价 买入 40", "Active · Limit · Buy 40");
    put(map, "等待触发  止损 卖出 25", "Pending trigger · Stop · Sell 25");
    put(map, "买入 20 @ 1353.00", "Buy 20 @ 1353.00");
    put(map, "视图：活动 >", "View: Active >");
    put(map, "视图：历史 >", "View: History >");
    put(map, "状态：全部  >", "Filter: All >");
    put(
        map,
        "现金余额 824.20K cr   订单预占 12.45K cr\n可提取 612.40K cr",
        "Cash 824.20K cr · Held 12.45K cr\nAvailable 612.40K cr");
    put(map, "现金余额 824.20K cr   订单预占 12.45K cr", "Cash 824.20K cr · Held 12.45K cr");
    put(map, "存入 1.00K cr", "Deposit 1.00K cr");
    put(map, "提取 1.00K cr", "Withdraw 1.00K cr");
    put(map, "持仓价值 318.09K cr   活动订单 7", "Position value 318.09K cr · Active orders 7");
    put(map, "活动委托 7   买入 4   卖出 3", "7 active · 4 buy · 3 sell");
    put(map, "订单预占 12.45K cr   现金余额 824.20K cr", "Reserved 12.45K cr · Cash 824.20K cr");
    put(map, "买入  限价  活动中", "Buy · Limit · Active");
    put(map, "买入  限价  已完成", "Buy · Limit · Filled");
    put(map, "数量 40/100   已成交 60", "Qty 40/100 · Filled 60");
    put(map, "数量 100/100   已成交 100", "Qty 100/100 · Filled 100");
    put(map, "订单历史 126   已完成 4   已撤销 2", "126 historical orders · 4 filled · 2 cancelled");
    put(
        map,
        "终态委托只读，不产生新的撤单或预占。",
        "Terminal orders are read-only and cannot be cancelled or reserve funds.");
    put(map, "触发 91.20   有效期 当日有效", "Trigger 91.20 · Valid today");
    put(map, "订单预占 3.65K cr", "Reserved 3.65K cr");
    put(map, "所属势力 霸主   行业 采矿", "Faction Hegemony · Industry Mining");
    put(map, "上市状态 正常   已上市   覆盖市场 6", "Status Normal · Listed · Markets 6");
    put(map, "当前市值 13.68B cr   公司资产（估算） 8.21B cr", "Market cap 13.68B cr · Est. assets 8.21B cr");
    put(
        map,
        "当前市值 13.68B cr   公司资产（估算） 8.21B cr   月经营收入（估算） 513.00M cr   覆盖市场 6",
        "Market cap 13.68B cr · Assets 8.21B cr · Monthly revenue 513.00M cr · Markets 6");
    put(map, "经营快报 偏多 +171.00M cr   估值空间 偏多 +10.2%", "Ops bull +171.00M cr · Upside bull +10.2%");
    put(
        map,
        "经营快报 偏多 (+171.00M cr)   估值空间 偏多 (+10.2%, 基本面参考价 1,688.00, 单日收敛 +0.51%)",
        "Ops bull +171.00M cr · Upside bull +10.2% · Fair value 1,688.00 · Daily +0.51%");
    put(
        map,
        "公司结构 行业财团   上市状态 已上市   有效观察期 12   数据覆盖率 92.4%",
        "Structure Sector group · Listed · Window 12 · Coverage 92.4%");
    put(
        map,
        "行业 采矿   主要供给商品 铁矿石、精炼金属、重型机械、稀土、精炼燃料、合金、舰船部件、精密仪器",
        "Mining · Main supply: iron ore, refined metal, machinery, rare earths, fuel, alloys, ship parts, precision gear");
    put(
        map,
        "阿斯克尼亚、深锚站、奥斯提亚港、风蚀中枢、晨星港、赫拉特站",
        "Acharnia, Deep Anchor, Ostia Port, Wind-Eroded Hub, Morningstar Port, Herat");
    put(map, "最近观察 206-03-07   数据限制 无", "Last seen 206-03-07 · No data limits");
    put(map, "数据限制 无", "No data limits");
    put(map, "22 条未显示   资讯", "22 more items · News");
    put(
        map,
        "科尔文材料集团  已公告  公告日 206-02-20  记录日 206-03-02  支付日 206-03-12  每股 0.2400 cr",
        "Corvin Materials · Announced · 206-02-20 · Record 206-03-02 · Pay 206-03-12 · 0.2400 cr/sh");
    put(
        map,
        "哈尔登民生集团  已公告  公告日 206-02-14  记录日 206-02-24  支付日 206-03-06  每股 0.1800 cr",
        "Halden Consumer · Announced · 206-02-14 · Record 206-02-24 · Pay 206-03-06 · 0.1800 cr/sh");
    put(
        map,
        "科尔文材料集团  应收  数量 100  24.0000 cr  记录日 206-03-02",
        "Corvin Materials · Receivable · Qty 100 · 24.0000 cr · Record 206-03-02");
    put(
        map,
        "科尔文材料集团  应收  剩余 24.0000 cr  可支付。",
        "Corvin Materials · Receivable · 24.0000 cr left · Payable");
    put(map, "支付 科尔文材料集团 24.0000 cr", "Pay Corvin Materials 24.0000 cr");
    put(map, "206 年 3 月", "Year 206 · Month 3");
    put(
        map,
        "206-03-14  已实现 +2.4K  股息 +0  费用 -120  净额 +2.28K  事件 3",
        "206-03-14 · Realized +2.4K · Dividend +0 · Fees -120 · Net +2.28K · Events 3");
    put(
        map,
        "行业 采矿   主要供给商品 铁矿石、精炼金属、重型机械、稀土、精炼燃料、合金、舰船部件、精密仪器、基础化工、消费品、农产、电子元件",
        "Mining · Supply: iron ore, refined metal, machinery, rare earths, fuel, alloys, ship parts, precision gear, chemicals, consumer goods, crops, electronics");
    put(map, "公司财务", "Company financials");
    put(map, "当前价 × 总股本", "Last price × shares");
    put(map, "公司资产", "Company assets");
    put(map, "市值 60%", "Market cap 60%");
    put(map, "参考价 1,688.00", "Reference 1,688.00");
    put(map, "月经营收入", "Monthly revenue");
    put(map, "6/6 项", "6/6 items");
    put(map, "月经营维护", "Monthly OpEx");
    put(map, "月经营结果", "Monthly result");
    put(map, "完整", "Complete");
    put(map, "9.77M cr (部分覆盖)", "9.77M cr (partial)");
    put(map, "1/2 个设施", "1/2 facilities");
    put(map, "162.86K cr (部分覆盖)", "162.86K cr (partial)");
    put(map, "19.54M cr (部分覆盖)", "19.54M cr (partial)");
    put(map, "暂无", "None");
    put(map, "覆盖市场 6   数据限制 无", "Markets 6 · No data limits");
    put(
        map,
        "经营收入 513.00M cr · 经营维护 342.00M cr · 6/6 个来源",
        "Revenue 513.00M cr · OpEx 342.00M cr · 6/6 sources");
    put(map, "基本面参考价 1,688.00 · 单日收敛 +0.51%", "Fair value 1,688.00 · Daily pull +0.51%");
    put(map, "页 1/2   6 条事件   3 条未显示", "Page 1/2 · 6 events · 3 hidden");
    put(map, "霸主卡西安军医", "Hegemony Cassian Med");
    put(map, "蓝流渔业合作社", "Blue Current Fish");
    put(map, "真知消费集团", "Veritas Consumer");
    put(map, "速子科技前沿产业集团", "Tri-Tach Frontier");
    put(map, "速子三相生医", "Tri-Tach Trident Bio");
    put(map, "英仙萨耳珀东生医", "Persean Sarpedon Bio");
    put(map, "英仙子午线新业", "Persean Meridian Ventures");
    put(map, "辛达普拉克斯新业", "Sindrian Praxis Ventures");
    put(map, "卢德慈誓医疗", "Luddic Mercy Health");
    put(map, "自由医师合作社", "Free Physicians Co-op");
    put(map, "天工螺旋生医", "Tiangong Helix Bio");
    put(map, "结构 目录候选   上市状态 候选", "Structure Catalog candidate · Status Candidate");
    put(map, "上市状态 候选 / 产业未覆盖", "Status Candidate / Industry uncovered");
    put(map, "季度经营利润", "Quarterly Operating Profit");
    put(map, "铁矿石、精炼金属、重型机械", "Iron Ore, Refined Metals, Heavy Machinery");
    put(map, "覆盖来源", "Coverage Sources");
    put(map, "经营记录", "Operations");
    put(map, "市场需求", "Demand");
    put(map, "成本资料", "Cost data");
    put(map, "经营数据", "Operations");
    put(map, "商品价格", "Prices");
    put(map, "市场覆盖", "Market coverage");
    put(map, "设施分布", "Facility Footprint");
    put(map, "4 条产线", "4 lines");
    put(map, "3 条产线", "3 lines");
    put(map, "2 条产线", "2 lines");
    put(map, "其他市场", "Other markets");
    put(map, "6 个市场", "6 markets");
    put(map, "关键摘要", "Key Snapshot");
    put(map, "季度进展", "Quarterly Progress");
    put(map, "滚动四季", "TTM");
    put(map, "持股明细", "Holder Detail");
    put(map, "合计", "Total");
    put(map, "研究覆盖", "Research Coverage");
    put(map, "上市市场证据", "Listed market evidence");
    put(map, "市场证据", "Market evidence");
    put(map, "目录公司", "Catalog company");
    put(map, "未持有", "No position");
    put(map, "当前分类没有可显示的资讯。", "No news matches this category.");
    put(map, "2026 年第一季度", "Q1 2026");
    put(map, "03-26  ·  2026 年第一季度  ·  Profitable", "03-26 · Q1 2026 · Profitable");
    put(map, "科尔文材料集团2026年第一季度经营快报：盈利", "Corvin Materials Q1 2026 operating brief: Profitable");
    put(
        map,
        "公司目前覆盖 6 个市场，整体数据覆盖率 92.4%；经营收入与产能利用率同步改善。",
        "Six markets covered at 92.4% data coverage; operating income and utilization improved.");
    put(
        map,
        "公司目前覆盖 6 个市场，整体数据覆盖率 92.4%。经营收入保持增长，资产基础与总股本数据已更新。",
        "Corvin covers six markets at 92.4% data coverage. Operating income continues to grow;"
            + " asset base and share count are updated.");
    put(
        map,
        "经营收入保持增长，资产基础与总股本数据已更新。",
        "Operating income continues to grow; asset base and share count are updated.");
    put(map, "红条誓言者集结舰队，目标指向阿克斯尼亚", "Red Oath gathers a fleet toward Acharnia");
    put(
        map,
        "远征进入准备阶段，目标市场及其产业链公司风险敞口上升。",
        "The expedition is preparing; risk rises for the target market and its supply chain.");
    put(
        map,
        "远征车队正在准备封锁并尝试占领目标星球，目标市场与当地产业链公司面临风险敞口；行动仍可能被防御力量或谈判中止。",
        "The expedition is preparing a blockade and potential takeover of the target planet."
            + " Local markets and supply chains face risk; defenders or talks may still stop it.");
    put(map, "科尔文材料集团完成第二轮上市观察", "Corvin Materials clears second listing review");
    put(
        map,
        "公司完成两轮完整观察并进入挂牌交易状态，后续交易与披露按上市规则执行。",
        "The company completed two full reviews and entered listed trading under normal rules.");
    put(
        map,
        "公司完成两轮完整观察并进入挂牌交易状态。上市状态变化会先反映到公司新闻与覆盖权重，实际经营影响仍需后续财务数据确认。",
        "The company completed two full reviews and entered listed trading. Coverage and news"
            + " reflect the status change first; financial statements must confirm any operating"
            + " impact.");
    put(map, "阿克斯尼亚重型机械产线完成升级", "Heavy machinery line upgraded in Acharnia");
    put(
        map,
        "产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。",
        "The upgrade raises output efficiency; investors will watch utilization and order delivery.");
    put(
        map,
        "产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。对相关材料公司而言，设备投资能否转化为持续现金流比单日涨幅更重要。",
        "The upgrade raises output efficiency; investors will watch utilization and order"
            + " delivery. For materials companies, recurring cash flow matters more than a one-day"
            + " move.");
    put(map, "风蚀中枢护航费率上升，物流成本承压", "Escort rates rise in Wind-Eroded Hub");
    put(
        map,
        "区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。",
        "Regional conflict is lifting transport and insurance costs and may stretch delivery times.");
    put(
        map,
        "区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。价格和成交会先于财报反映压力，后续仍需核对库存、航线与公司披露。",
        "Regional conflict is lifting transport and insurance costs and may stretch delivery"
            + " times. Prices and trading react before statements; inventories, routes and filings"
            + " still need checking.");
    put(map, "深锚站至阿克斯尼亚航线恢复", "Deep Anchor–Acharnia route resumes");
    put(
        map,
        "航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。",
        "The reopened route shortens delivery and supports restocking along the corridor.");
    put(
        map,
        "航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。市场将观察实际成交能否维持，以及库存回补是否转化为持续订单。",
        "The reopened route shortens delivery and supports restocking. Investors will watch"
            + " whether trading holds and restocking becomes sustained orders.");
    put(map, "科尔文材料集团确定本期股权登记日", "Corvin Materials sets the record date");
    put(
        map,
        "本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。",
        "The record date is set; 120 shares correspond to an estimated 184.00 credits.");
    put(
        map,
        "本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。登记与派息安排会进入公司行动档案，实际金额以结算记录为准。",
        "The record date is set; 120 shares correspond to an estimated 184.00 credits. The event"
            + " enters the corporate-action archive; settled records are authoritative.");
    put(map, "主力精炼设施维护成本上升", "Main refinery maintenance costs climb");
    put(
        map,
        "阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。",
        "Maintenance spending at the Acharnia refinery rose and quarterly margin estimates fell.");
    put(
        map,
        "阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。后续需要关注停工时长、替代供给和公司是否调整产量或售价。",
        "Maintenance spending at the Acharnia refinery rose and quarterly margin estimates fell."
            + " Watch downtime, substitute supply and any output or price changes.");
    // 保留英文标签简短，避免右侧检查器在 320px 左右宽度触发省略号；这些缩写属于常见金融术语。
    put(map, "浮盈", "P&L");
    put(map, "月股息", "Dividend");
    put(map, "市场时点", "Tick");
    put(
        map,
        "后续仍需结合市场成交、产能变化、库存与公司披露继续核验。本页展示的是当前已提交快照，不会替代后续财报与结算记录。",
        "Follow-up checks should cover market trading, capacity changes, inventories and company"
            + " filings. This page shows the current committed snapshot, not a substitute for"
            + " later financial statements or settlement records.");
    put(
        map,
        "阅读这类资讯时，应区分已经兑现的经营结果、正在发生的市场事件和仍停留在计划阶段的安排，避免把单一事件直接等同于长期现金流。",
        "Distinguish realized operating results, active market events and plans that remain"
            + " tentative. Do not equate a single event with long-term cash flow.");
    mergeLocalizationMessages(map);
    return Collections.unmodifiableMap(map);
  }

  private static void put(Map<String, String> map, String zh, String en) {
    map.put(zh, en);
  }

  private static void mergeLocalizationMessages(Map<String, String> map) {
    Path zhPath =
        Paths.get(
            "src",
            "main",
            "resources",
            "data",
            "config",
            "sector_bourse",
            "i18n",
            "zh-Hans",
            "ui.json");
    Path enPath =
        Paths.get(
            "src",
            "main",
            "resources",
            "data",
            "config",
            "sector_bourse",
            "i18n",
            "en-US",
            "ui.json");
    if (!Files.isRegularFile(zhPath) || !Files.isRegularFile(enPath)) {
      return;
    }
    Map<String, String> zh = readMessageTexts(zhPath);
    Map<String, String> en = readMessageTexts(enPath);
    for (Map.Entry<String, String> entry : zh.entrySet()) {
      String translated = en.get(entry.getKey());
      if (translated != null && !translated.isEmpty()) {
        map.putIfAbsent(entry.getValue(), translated);
      }
    }
  }

  private static Map<String, String> readMessageTexts(Path path) {
    try {
      String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
      Pattern pattern =
          Pattern.compile(
              "\"([^\"]+)\"\\s*:\\s*\\{\\s*\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
      Matcher matcher = pattern.matcher(content);
      Map<String, String> result = new HashMap<String, String>();
      while (matcher.find()) {
        result.put(matcher.group(1), unescapeJson(matcher.group(2)));
      }
      return result;
    } catch (IOException ignored) {
      return Collections.emptyMap();
    }
  }

  private static String unescapeJson(String value) {
    StringBuilder result = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current != '\\' || index + 1 >= value.length()) {
        result.append(current);
        continue;
      }
      char escaped = value.charAt(++index);
      switch (escaped) {
        case 'n':
          result.append('\n');
          break;
        case 'r':
          result.append('\r');
          break;
        case 't':
          result.append('\t');
          break;
        case '"':
        case '\\':
        case '/':
          result.append(escaped);
          break;
        case 'u':
          if (index + 4 < value.length()) {
            String hex = value.substring(index + 1, index + 5);
            try {
              result.append((char) Integer.parseInt(hex, 16));
              index += 4;
              break;
            } catch (NumberFormatException ignored) {
              // 非法转义保留原始字符，交给门禁暴露坏数据。
            }
          }
          result.append("\\u");
          break;
        default:
          result.append(escaped);
          break;
      }
    }
    return result.toString();
  }
}
