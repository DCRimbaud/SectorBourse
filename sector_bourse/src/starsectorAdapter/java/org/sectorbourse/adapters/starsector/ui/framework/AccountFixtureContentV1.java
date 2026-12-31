/*
 * 职责：为账户仪表盘、检查器和全屏交易日历提供唯一一份确定性夹具 Content。
 * 数据流：生产 retained 证据场景与离线预览共用同一内容模型；筛选、选择、钱包和日历动作统一经调用方出口路由。
 * 不变量：夹具日历遵循 12 月×30 日游戏历；金额/百分比与月历/年历共享同一组样本盈亏。
 * 边界：不读取游戏、存档或运行时，不代表真实业务数值；预览传空出口，生产证据场景记录动作，真实页面仍由 Presenter 注入 committed 投影。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TextInputStateV1;

/** 账户页 7 个目标状态的生产与预览共享夹具内容。 */
public final class AccountFixtureContentV1 {
  private static final int SAMPLE_YEAR = 206;
  private static final int SAMPLE_MONTH = 3;
  private static final int SAMPLE_TODAY = 26;
  private static final int GAME_MONTHS = 12;
  private static final int GAME_DAYS = 30;
  private static final int DAY_BLOCK_SIZE = 5;
  private static final double RETURN_BASE = 180_000d;
  private static final String[] POSITION_FILTER_IDS = {"all", "long", "short"};

  private AccountFixtureContentV1() {}

  private static String copy(String zhHans, String enUs) {
    Objects.requireNonNull(enUs, "English preview copy");
    return zhHans;
  }

  public static ContextHeaderContentV1 calendarHeader(boolean year, boolean percent) {
    String period = year ? copy("206 年", "Year 206") : copy("206 年 3 月", "Mar 206");
    String total =
        (year ? copy("年度累计", "Year P&L") : copy("本月累计", "Month P&L"))
            + " "
            + (percent
                ? formatPercent(year ? yearTotal() : monthTotal(SAMPLE_MONTH), 2)
                : formatCompact(year ? yearTotal() : monthTotal(SAMPLE_MONTH)) + " cr");
    String detail =
        year
            ? copy(
                "206 年 12 个月 · 已记录 "
                    + (upDaysInYear() + downDaysInYear() + zeroDaysInYear())
                    + " 个交易日",
                "206 · 12 months · "
                    + (upDaysInYear() + downDaysInYear() + zeroDaysInYear())
                    + " recorded sessions")
            : copy(
                "已实现盈亏 +11.93K · 分红 +2.40K · 费用 -0.62K",
                "Realized P&L +11.93K · Dividends +2.40K · Fees -0.62K");
    String right =
        year
            ? copy(
                "盈利月 "
                    + profitableMonthsInYear()
                    + " / 亏损月 "
                    + lossMonthsInYear()
                    + " · 月度胜率 "
                    + formatWinRate(monthWinRate()),
                profitableMonthsInYear()
                    + " up months / "
                    + lossMonthsInYear()
                    + " down · "
                    + formatWinRate(monthWinRate())
                    + " win")
            : copy(
                "盈利 "
                    + upDaysInMonth(SAMPLE_MONTH)
                    + " 天 / 亏损 "
                    + downDaysInMonth(SAMPLE_MONTH)
                    + " 天 · 胜率 "
                    + formatWinRate(dayWinRate()),
                upDaysInMonth(SAMPLE_MONTH)
                    + " up days / "
                    + downDaysInMonth(SAMPLE_MONTH)
                    + " down · "
                    + formatWinRate(dayWinRate())
                    + " win");
    return ContextHeaderContentV1.builder()
        .leading("交易日历", ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(period, total, ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(detail, ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            right,
            year ? ContextHeaderContentV1.ToneV1.INFO : ContextHeaderContentV1.ToneV1.SUCCESS)
        .build();
  }

  public static AccountDashboardContentV1 dashboard(
      AccountActivityModeV1 mode, Consumer<String> actionSink) {
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    AccountActivityModeV1 checked =
        mode == null || mode == AccountActivityModeV1.CALENDAR
            ? AccountActivityModeV1.LEDGER
            : mode;
    UiTheme.Colors colors = UiTheme.defaults().colors();
    List<AccountDashboardContentV1.MetricV1> metrics =
        Arrays.asList(
            new AccountDashboardContentV1.MetricV1(
                "账户权益",
                "1.24M cr",
                copy("近90日", "90D"),
                UiSemanticToneV1.TEXT,
                UiSemanticToneV1.POSITIVE,
                AccountDashboardContentV1.MetricVisualV1.SPARKLINE,
                Collections.<AccountDashboardContentV1.ProgressSegmentV1>emptyList(),
                "",
                accountTrailingEquitySeries()),
            new AccountDashboardContentV1.MetricV1(
                "现金余额",
                "824.20K cr",
                copy("可用 612.40K cr", "Avail 612.4K"),
                UiSemanticToneV1.TEXT,
                UiSemanticToneV1.MUTED,
                AccountDashboardContentV1.MetricVisualV1.SEGMENTS,
                Collections.singletonList(
                    new AccountDashboardContentV1.ProgressSegmentV1(
                        0.743f, UiSemanticToneV1.ACCENT)),
                copy("74% 可用", "74% free"),
                Collections.<Float>emptyList()),
            new AccountDashboardContentV1.MetricV1(
                "持仓市值",
                "415.80K cr",
                "净敞口" + " +349.40K cr",
                UiSemanticToneV1.TEXT,
                UiSemanticToneV1.MUTED,
                AccountDashboardContentV1.MetricVisualV1.SEGMENTS,
                Arrays.asList(
                    new AccountDashboardContentV1.ProgressSegmentV1(
                        0.84f, UiSemanticToneV1.POSITIVE),
                    new AccountDashboardContentV1.ProgressSegmentV1(
                        0.16f, UiSemanticToneV1.NEGATIVE)),
                copy("多 84%", "Long 84%"),
                Collections.<Float>emptyList()),
            new AccountDashboardContentV1.MetricV1(
                "今日盈亏",
                "+18.40K cr",
                "↑ 1.51% " + "当日",
                UiSemanticToneV1.POSITIVE,
                UiSemanticToneV1.POSITIVE,
                // 生产快照没有账户分时净值序列；今日卡与实机一致保持纯数值，不画多日曲线冒充当日走势。
                AccountDashboardContentV1.MetricVisualV1.NONE,
                Collections.<AccountDashboardContentV1.ProgressSegmentV1>emptyList(),
                "",
                Collections.<Float>emptyList()));
    AccountDashboardContentV1.RiskV1 risk =
        new AccountDashboardContentV1.RiskV1(
            "风险状态",
            "健康",
            UiSemanticToneV1.POSITIVE,
            "保证金率",
            "184.2%",
            "风险刻度",
            copy("强平 23%", "Liq 23%"),
            copy("维持 30%", "Maint 30%"),
            copy("预警 35%", "Warn 35%"),
            // 风险刻度右端为 200% 保证金率；23% / 30% / 35% 政策阈值必须除以 2_000_000，
            // 与生产 Presenter 的 riskScaleProgress 完全一致，不能把百分比原值直接当 0..1 位置。
            0.115f,
            0.150f,
            0.175f,
            0.921f,
            "200%",
            "最大可买",
            "4,200 " + "股",
            "强平缓冲",
            "196.00K cr",
            UiSemanticToneV1.POSITIVE);

    String[][] positionsSource = {
      {"天工集团", "多", "100", "1,326.00", "1,367.70", "136.77K", "+4.17K", "32.9%"},
      {"哈尔登民生集团", "多", "80", "1,081.50", "1,122.00", "89.76K", "+3.24K", "21.6%"},
      {"奥雷利安工业集团", "空", "-40", "1,638.00", "1,596.00", "63.84K", "+1.68K", "15.4%"},
      {"远洋系统集团", "多", "120", "970.50", "1,026.00", "123.12K", "+6.66K", "29.6%"},
      {"晶格材料集团", "多", "60", "840.00", "872.00", "52.32K", "+1.92K", "11.2%"},
      {"子午线金属集团", "多", "45", "760.00", "792.00", "35.64K", "+1.44K", "7.8%"}
    };
    float[] shares = {0.329f, 0.216f, 0.154f, 0.296f, 0.112f, 0.078f};
    List<AccountDashboardContentV1.PositionRowV1> positions = new ArrayList<>();
    for (int index = 0; index < positionsSource.length; index++) {
      String[] row = positionsSource[index];
      boolean isLong = "多".equals(row[1]);
      String rowId = "preview-position-" + index;
      positions.add(
          new AccountDashboardContentV1.PositionRowV1(
              rowId,
              row[0],
              row[1],
              isLong ? UiSemanticToneV1.POSITIVE : UiSemanticToneV1.NEGATIVE,
              row[2],
              row[3],
              row[4],
              row[5],
              row[6],
              UiSemanticToneV1.POSITIVE,
              row[7],
              shares[index],
              PlayerFactionColorPresetV1.values()[
                  index % PlayerFactionColorPresetV1.values().length]
                  .displayArgb(),
              () -> actions.accept("sxb.account.position.select:" + rowId)));
    }
    AccountDashboardContentV1.PositionsV1 positionsContent =
        new AccountDashboardContentV1.PositionsV1(
            "持仓",
            copy("4 项", "4"),
            AccountFixtureContentV1.translated(
                Arrays.asList("公司", "方向", "数量", "成本", "现价", "市值", "盈亏", "占比")),
            AccountFixtureContentV1.translated(Arrays.asList("全部", "多头", "空头")),
            0,
            index ->
                actions.accept(
                    "sxb.account.positions.filter:"
                        + POSITION_FILTER_IDS[
                            Math.max(0, Math.min(POSITION_FILTER_IDS.length - 1, index))]),
            positions,
            "preview-position-0",
            "6 / 12",
            "查看全部 →",
            () -> actions.accept("sxb.account.positions.filter:all"));
    List<AccountDashboardContentV1.AllocationSliceV1> slices =
        Arrays.asList(
            new AccountDashboardContentV1.AllocationSliceV1(
                "可用现金", "612.40K", 612.4f / 1240f, colors.focus()),
            new AccountDashboardContentV1.AllocationSliceV1(
                "冻结/应付", "211.80K", 211.8f / 1240f, colors.categorySecondary()),
            new AccountDashboardContentV1.AllocationSliceV1(
                "持仓市值", "415.80K", 415.8f / 1240f, colors.categoryTertiary()));
    AccountDashboardContentV1.AllocationV1 allocation =
        new AccountDashboardContentV1.AllocationV1(
            "资产构成", "1.24M", "1.24M", copy("净资产", "NAV"), slices);
    AccountDashboardContentV1.MarginV1 margin =
        new AccountDashboardContentV1.MarginV1(
            "保证金",
            "可用",
            "124.00K cr",
            Arrays.asList(
                new AccountDashboardContentV1.MarginRowV1(
                    "初始", "180.00K cr", 0.72f, UiSemanticToneV1.ACCENT),
                new AccountDashboardContentV1.MarginRowV1(
                    "维持", "108.00K cr", 0.43f, UiSemanticToneV1.POSITIVE),
                new AccountDashboardContentV1.MarginRowV1(
                    "可用", "124.00K cr", 0.50f, UiSemanticToneV1.INFO),
                new AccountDashboardContentV1.MarginRowV1(
                    "强平缓冲", "196.00K cr", 0.88f, UiSemanticToneV1.INFO)));
    AccountDashboardContentV1.ActivityV1 activity = activity(checked, actions);
    return new AccountDashboardContentV1(
        metrics, risk, positionsContent, allocation, margin, activity);
  }

  private static AccountDashboardContentV1.ActivityV1 activity(
      AccountActivityModeV1 mode, Consumer<String> actions) {
    List<AccountDashboardContentV1.ActivityTabV1> tabs =
        Arrays.asList(
            new AccountDashboardContentV1.ActivityTabV1(
                "账本流水",
                AccountDashboardContentV1.ActivityKindV1.LEDGER,
                mode == AccountActivityModeV1.LEDGER,
                () ->
                    actions.accept(
                        "sxb.account.activity:"
                            + accountActivityModeId(
                                AccountDashboardContentV1.ActivityKindV1.LEDGER))),
            new AccountDashboardContentV1.ActivityTabV1(
                "成交",
                AccountDashboardContentV1.ActivityKindV1.FILLS,
                mode == AccountActivityModeV1.FILLS,
                () ->
                    actions.accept(
                        "sxb.account.activity:"
                            + accountActivityModeId(
                                AccountDashboardContentV1.ActivityKindV1.FILLS))),
            new AccountDashboardContentV1.ActivityTabV1(
                "风险事件",
                AccountDashboardContentV1.ActivityKindV1.RISK,
                mode == AccountActivityModeV1.RISK,
                () ->
                    actions.accept(
                        "sxb.account.activity:"
                            + accountActivityModeId(
                                AccountDashboardContentV1.ActivityKindV1.RISK))));
    AccountDashboardContentV1.ActivityKindV1 selected =
        mode == AccountActivityModeV1.FILLS
            ? AccountDashboardContentV1.ActivityKindV1.FILLS
            : mode == AccountActivityModeV1.RISK
                ? AccountDashboardContentV1.ActivityKindV1.RISK
                : AccountDashboardContentV1.ActivityKindV1.LEDGER;
    List<AccountDashboardContentV1.LedgerRowV1> ledger =
        Arrays.asList(
            new AccountDashboardContentV1.LedgerRowV1(
                "03-26 16:00",
                "成交",
                UiSemanticToneV1.ACCENT,
                "买入 天工集团 40 股",
                "-54.71K",
                UiSemanticToneV1.POSITIVE,
                "已结算"),
            new AccountDashboardContentV1.LedgerRowV1(
                "03-26 15:40",
                "股息",
                UiSemanticToneV1.POSITIVE,
                "月度股息入账",
                "+2.40K",
                UiSemanticToneV1.POSITIVE,
                "已入账"),
            new AccountDashboardContentV1.LedgerRowV1(
                "03-25 23:59",
                "利息",
                UiSemanticToneV1.WARNING,
                "融资利息计提",
                "-18.40",
                UiSemanticToneV1.POSITIVE,
                "已扣款"),
            new AccountDashboardContentV1.LedgerRowV1(
                "03-25 23:59",
                "借券",
                UiSemanticToneV1.WARNING,
                "借券费用计提",
                "-6.20",
                UiSemanticToneV1.POSITIVE,
                "已扣款"));
    List<AccountDashboardContentV1.FillRowV1> fills =
        Arrays.asList(
            new AccountDashboardContentV1.FillRowV1(
                "14:32",
                "买入",
                UiSemanticToneV1.POSITIVE,
                "天工集团",
                "40",
                "1,367.70",
                "-",
                UiSemanticToneV1.TEXT),
            new AccountDashboardContentV1.FillRowV1(
                "11:18",
                "卖出",
                UiSemanticToneV1.NEGATIVE,
                "哈尔登民生集团",
                "25",
                "1,122.00",
                "+1.28K",
                UiSemanticToneV1.POSITIVE),
            new AccountDashboardContentV1.FillRowV1(
                "10:42",
                "买入",
                UiSemanticToneV1.POSITIVE,
                "远洋系统集团",
                "30",
                "1,026.00",
                "-",
                UiSemanticToneV1.TEXT),
            new AccountDashboardContentV1.FillRowV1(
                "09:58",
                "卖出",
                UiSemanticToneV1.NEGATIVE,
                "奥雷利安工业集团",
                "10",
                "1,596.00",
                "+420.00",
                UiSemanticToneV1.POSITIVE));
    List<AccountDashboardContentV1.RiskEventRowV1> risks =
        Arrays.asList(
            new AccountDashboardContentV1.RiskEventRowV1(
                "03-26 16:01", "信息", UiSemanticToneV1.ACCENT, "保证金检查通过", "健康"),
            new AccountDashboardContentV1.RiskEventRowV1(
                "03-25 16:00", "警告", UiSemanticToneV1.WARNING, "远洋系统集团接近预警线", "已恢复"),
            new AccountDashboardContentV1.RiskEventRowV1(
                "03-24 11:20", "信息", UiSemanticToneV1.ACCENT, "融资利息次级扣款", "已扣款"));
    return new AccountDashboardContentV1.ActivityV1(
        "账户动态",
        tabs,
        selected,
        ledger,
        fills,
        risks,
        translated(Arrays.asList("时间", "类型", "说明", "现金影响", "状态")),
        translated(Arrays.asList("时间", "方向", "公司", "数量", "价格", "已实现盈亏")),
        "",
        "成交",
        "风险事件",
        "共 4 笔",
        "暂无记录",
        "本月",
        () -> actions.accept("sxb.account.activity.period.toggle"));
  }

  public static AccountInspectorContentV1 walletInspector(Consumer<String> actionSink) {
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    AccountInspectorContentV1.TransferV1 transfer =
        new AccountInspectorContentV1.TransferV1(
            "资金划转",
            copy("可提", "Avail"),
            "612.40K",
            "cr",
            new TradingFormContentV1.TextInputSpecV1(
                "wallet-amount-input",
                "10,000",
                "0",
                TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                true,
                new TradingFormContentV1.TextInputListenerV1() {
                  @Override
                  public void changed(String value) {
                    actions.accept("sxb.wallet.amount.input");
                  }

                  @Override
                  public void submitted(String value) {
                    actions.accept("sxb.wallet.amount.input");
                  }

                  @Override
                  public void cancelled() {
                    // 取消只结束输入焦点，不提交金额。
                  }
                },
                null),
            Arrays.asList(
                previewInspectorAction(
                    "account-wallet-preset-1k",
                    "1K",
                    true,
                    false,
                    UiSemanticToneV1.MUTED,
                    "sxb.account.wallet.preset:1k",
                    actions),
                previewInspectorAction(
                    "account-wallet-preset-10k",
                    "10K",
                    true,
                    false,
                    UiSemanticToneV1.MUTED,
                    "sxb.account.wallet.preset:10k",
                    actions),
                previewInspectorAction(
                    "account-wallet-preset-all",
                    "全部",
                    true,
                    false,
                    UiSemanticToneV1.MUTED,
                    "sxb.account.wallet.preset:all",
                    actions)),
            previewInspectorAction(
                "wallet-deposit-submit",
                "存入",
                true,
                false,
                UiSemanticToneV1.INFO,
                "sxb.wallet.deposit.inline",
                actions),
            previewInspectorAction(
                "wallet-withdraw-submit",
                "取出",
                true,
                false,
                UiSemanticToneV1.INFO,
                "sxb.wallet.withdraw.inline",
                actions));
    List<ReadOnlyDataContentV1.CalendarDayV1> days = new ArrayList<>();
    for (int day = 1; day <= 30; day++) {
      boolean observed = day <= SAMPLE_TODAY;
      double pnl = sampleDailyPnl(SAMPLE_MONTH, day);
      String value = !observed ? "--" : pnl == 0d ? "0" : formatCompact(pnl);
      String label = day + "\n" + value;
      UiSemanticToneV1 tone =
          !observed
              ? UiSemanticToneV1.MUTED
              : pnl > 0d
                  ? UiSemanticToneV1.POSITIVE
                  : pnl < 0d ? UiSemanticToneV1.NEGATIVE : UiSemanticToneV1.TEXT;
      long gameDay = sampleGameDay(SAMPLE_MONTH, day);
      days.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              day,
              label,
              readOnlyTone(tone),
              observed,
              day == SAMPLE_TODAY,
              () -> actions.accept("sxb.account.calendar.day:" + gameDay)));
    }
    AccountInspectorContentV1.CalendarV1 calendar =
        new AccountInspectorContentV1.CalendarV1(
            "交易日历",
            "206-03",
            UiSemanticToneV1.POSITIVE,
            days,
            Arrays.asList(
                new AccountInspectorContentV1.NoticeV1(
                    "今天", "收市结算", "16:00", UiSemanticToneV1.ACCENT),
                new AccountInspectorContentV1.NoticeV1(
                    "03-31",
                    copy("月度股息", "Monthly div."),
                    "预估" + " +2.40K",
                    UiSemanticToneV1.POSITIVE)),
            previewInspectorAction(
                "open-trading-calendar",
                "打开交易日历",
                true,
                false,
                UiSemanticToneV1.ACCENT,
                "sxb.account.calendar.open",
                actions));
    AccountInspectorContentV1.ObligationsV1 obligations =
        new AccountInspectorContentV1.ObligationsV1(
            "结算待办",
            Arrays.asList(
                new org.sectorbourse.adapters.starsector.ui.framework.UiProgressPanelContentV1
                    .RowV1("订单冻结", "12.45K cr", 0f, UiSemanticToneV1.INFO),
                new org.sectorbourse.adapters.starsector.ui.framework.UiProgressPanelContentV1
                    .RowV1("融资借款", "180.00K cr", 0f, UiSemanticToneV1.WARNING),
                new org.sectorbourse.adapters.starsector.ui.framework.UiProgressPanelContentV1
                    .RowV1("应付费用", "4.20K cr", 0f, UiSemanticToneV1.WARNING),
                new org.sectorbourse.adapters.starsector.ui.framework.UiProgressPanelContentV1
                    .RowV1("下次扣费", "明日", 0f, UiSemanticToneV1.TEXT)),
            previewInspectorAction(
                "account-repay-debt",
                "偿还负债",
                true,
                false,
                UiSemanticToneV1.ACCENT,
                "sxb.account.repay.debt",
                actions));
    return new AccountInspectorContentV1(transfer, calendar, obligations);
  }

  public static AccountCalendarContentV1 calendar(
      boolean year, boolean percent, Consumer<String> actionSink) {
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    AccountCalendarContentV1.ToolbarV1 toolbar =
        new AccountCalendarContentV1.ToolbarV1(
            translated(Arrays.asList("月历", "年历")),
            year ? 1 : 0,
            index ->
                actions.accept("sxb.account.calendar.scope:" + (index == 1 ? "year" : "month")),
            "<",
            true,
            () -> actions.accept("sxb.account.calendar.previous"),
            year ? copy("206 年", "Year 206") : copy("206 年 3 月", "Mar 206"),
            ">",
            false,
            () -> actions.accept("sxb.account.calendar.next"),
            translated(Arrays.asList("金额", "百分比")),
            percent ? 1 : 0,
            index ->
                actions.accept(
                    "sxb.account.calendar.metric:" + (index == 1 ? "percent" : "amount")),
            copy("返回", "Back"),
            () -> actions.accept("sxb.account.calendar.close"));
    if (!year) {
      List<AccountCalendarContentV1.CellV1> cells = new ArrayList<>();
      for (int day = 1; day <= 30; day++) {
        boolean observed = day <= SAMPLE_TODAY;
        double pnl = sampleDailyPnl(SAMPLE_MONTH, day);
        UiSemanticToneV1 tone =
            !observed
                ? UiSemanticToneV1.MUTED
                : pnl > 0d
                    ? UiSemanticToneV1.POSITIVE
                    : pnl < 0d ? UiSemanticToneV1.NEGATIVE : UiSemanticToneV1.TEXT;
        String value =
            !observed ? "" : pnl == 0d ? (percent ? "0%" : "0") : formatCalendarValue(pnl, percent);
        long gameDay = sampleGameDay(SAMPLE_MONTH, day);
        cells.add(
            new AccountCalendarContentV1.CellV1(
                day,
                day == SAMPLE_TODAY ? "今" : String.format(Locale.ROOT, "%02d", day),
                value,
                tone,
                observed,
                day == SAMPLE_TODAY,
                observed,
                () -> actions.accept("sxb.account.calendar.day:" + gameDay)));
      }
      double[] totals = dayBlockTotals();
      double max = 1d;
      for (double total : totals) {
        max = Math.max(max, Math.abs(total));
      }
      int[] up = new int[6];
      int[] down = new int[6];
      for (int day = 1; day <= SAMPLE_TODAY; day++) {
        double pnl = sampleDailyPnl(SAMPLE_MONTH, day);
        int block = (day - 1) / DAY_BLOCK_SIZE;
        if (pnl > 0d) {
          up[block]++;
        } else if (pnl < 0d) {
          down[block]++;
        }
      }
      List<AccountCalendarContentV1.DayBlockV1> blocks = new ArrayList<>();
      for (int block = 0; block < 6; block++) {
        String detail =
            copy(
                String.format(Locale.ROOT, "%d 盈 / %d 亏", up[block], down[block]),
                String.format(Locale.ROOT, "%d↑ / %d↓", up[block], down[block]));
        blocks.add(
            new AccountCalendarContentV1.DayBlockV1(
                dayBlockLabel(block),
                detail,
                formatCompact(totals[block]),
                (float) (Math.abs(totals[block]) / max),
                toneForValue(totals[block])));
      }
      List<Float> cumulative = new ArrayList<>();
      double sum = 0d;
      for (int day = 1; day <= SAMPLE_TODAY; day++) {
        sum += sampleDailyPnl(SAMPLE_MONTH, day);
        cumulative.add(Float.valueOf((float) sum));
      }
      AccountCalendarContentV1.CumulativeChartV1 chart =
          new AccountCalendarContentV1.CumulativeChartV1(
              "月度累计盈亏",
              formatCompact(monthTotal(SAMPLE_MONTH)),
              toneForValue(monthTotal(SAMPLE_MONTH)),
              cumulative,
              "01",
              String.format(Locale.ROOT, "%02d", Math.max(1, cumulative.size() / 2)),
              String.format(Locale.ROOT, "%02d", cumulative.size()));
      int[] bins = new int[8];
      for (int day = 1; day <= SAMPLE_TODAY; day++) {
        double pnl = sampleDailyPnl(SAMPLE_MONTH, day);
        if (pnl == 0d) {
          continue;
        }
        int bin = Math.max(0, Math.min(7, (int) ((pnl + 4500d) / 9000d * 8d)));
        bins[bin]++;
      }
      String[] binLabels = {"-4.5K", "-3.4K", "-2.3K", "-1.1K", "0", "+1.1K", "+2.3K", "+4.5K"};
      List<AccountCalendarContentV1.DistributionBarV1> bars = new ArrayList<>();
      for (int index = 0; index < bins.length; index++) {
        bars.add(
            new AccountCalendarContentV1.DistributionBarV1(
                binLabels[index],
                bins[index],
                index < 4 ? UiSemanticToneV1.NEGATIVE : UiSemanticToneV1.POSITIVE));
      }
      return new AccountCalendarContentV1.MonthV1(
          toolbar,
          percent,
          cells,
          translated(Arrays.asList("01-05", "06-10", "11-15", "16-20", "21-25", "26-30")),
          blocks,
          chart,
          new AccountCalendarContentV1.DistributionV1("日盈亏分布", bars));
    }
    List<AccountCalendarContentV1.YearMetricV1> metrics =
        Arrays.asList(
            new AccountCalendarContentV1.YearMetricV1(
                "年度盈亏", formatCalendarValue(yearTotal(), percent), toneForValue(yearTotal())),
            new AccountCalendarContentV1.YearMetricV1(
                "盈利交易日", Integer.toString(upDaysInYear()), UiSemanticToneV1.POSITIVE),
            new AccountCalendarContentV1.YearMetricV1(
                "亏损交易日", Integer.toString(downDaysInYear()), UiSemanticToneV1.NEGATIVE),
            new AccountCalendarContentV1.YearMetricV1(
                "月度胜率", formatWinRate(monthWinRate()), UiSemanticToneV1.ACCENT));
    List<AccountCalendarContentV1.YearMonthV1> months = new ArrayList<>();
    for (int month = 1; month <= GAME_MONTHS; month++) {
      List<AccountCalendarContentV1.CellV1> days = new ArrayList<>();
      boolean hasMonthData = observedDaysInMonth(month) > 0;
      for (int day = 1; day <= GAME_DAYS; day++) {
        boolean observed = hasObservation(month, day);
        double pnl = observed ? sampleDailyPnl(month, day) : 0d;
        UiSemanticToneV1 tone =
            !observed
                ? UiSemanticToneV1.MUTED
                : pnl > 0d
                    ? UiSemanticToneV1.POSITIVE
                    : pnl < 0d ? UiSemanticToneV1.NEGATIVE : UiSemanticToneV1.TEXT;
        String value =
            !observed ? "" : pnl == 0d ? (percent ? "0%" : "0") : formatYearCellValue(pnl, percent);
        long gameDay = sampleGameDay(month, day);
        days.add(
            new AccountCalendarContentV1.CellV1(
                day,
                Integer.toString(day),
                value,
                tone,
                observed,
                month == SAMPLE_MONTH && day == SAMPLE_TODAY,
                observed,
                () -> actions.accept("sxb.account.calendar.day:" + gameDay)));
      }
      months.add(
          new AccountCalendarContentV1.YearMonthV1(
              month,
              monthTitle(month),
              hasMonthData ? formatCalendarValue(monthTotal(month), percent) : "--",
              hasMonthData ? toneForValue(monthTotal(month)) : UiSemanticToneV1.MUTED,
              month == SAMPLE_MONTH,
              days));
    }
    return new AccountCalendarContentV1.YearV1(toolbar, percent, metrics, months);
  }

  public static AccountCalendarInspectorContentV1 calendarInspector(boolean year, boolean percent) {
    double dayPnl = sampleDailyPnl(SAMPLE_MONTH, SAMPLE_TODAY);
    double monthPnl = monthTotal(SAMPLE_MONTH);
    AccountCalendarInspectorContentV1.SelectedDayV1 selected =
        new AccountCalendarInspectorContentV1.SelectedDayV1(
            "选中日期",
            "盈利",
            UiSemanticToneV1.POSITIVE,
            copy("206-03-26 · 第 26 个游戏日", "206-03-26 · Day 26"),
            formatHeadline(dayPnl, percent),
            UiSemanticToneV1.POSITIVE,
            percent
                ? "折合" + " " + formatCompact(dayPnl) + " cr"
                : "当日收益率" + " " + formatPercent(dayPnl, 2),
            Arrays.asList(
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "已实现盈亏", formatCompact(dayPnl) + " cr", UiSemanticToneV1.POSITIVE),
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "股息收入", "+184.00", UiSemanticToneV1.POSITIVE),
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "费用与借券", "-460.00", UiSemanticToneV1.NEGATIVE),
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "成交笔数", "4 笔", UiSemanticToneV1.TEXT)));
    double best = bestDailyPnlInMonth(SAMPLE_MONTH);
    double worst = worstDailyPnlInMonth(SAMPLE_MONTH);
    AccountCalendarInspectorContentV1.MonthSummaryV1 summary =
        new AccountCalendarInspectorContentV1.MonthSummaryV1(
            "月度摘要",
            formatCalendarValue(monthPnl, percent),
            toneForValue(monthPnl),
            "月度胜率",
            formatWinRate(dayWinRate()),
            (float) dayWinRate(),
            Arrays.asList(
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "盈利日", upDaysInMonth(SAMPLE_MONTH) + " " + "天", UiSemanticToneV1.POSITIVE),
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "亏损日", downDaysInMonth(SAMPLE_MONTH) + " " + "天", UiSemanticToneV1.NEGATIVE),
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "最佳单日", formatCompact(best) + " cr", toneForValue(best)),
                new AccountCalendarInspectorContentV1.KeyValueV1(
                    "最差单日", formatCompact(worst) + " cr", toneForValue(worst))));
    AccountCalendarInspectorContentV1.DayEventsV1 events =
        new AccountCalendarInspectorContentV1.DayEventsV1(
            "当日动态",
            Arrays.asList(
                new AccountCalendarInspectorContentV1.EventV1(
                    "09:40",
                    copy("平仓 天工集团", "Close Tiangong"),
                    "+2.84K",
                    UiSemanticToneV1.POSITIVE),
                new AccountCalendarInspectorContentV1.EventV1(
                    "13:15",
                    copy("减仓 奥雷利安工业", "Trim Aurelian"),
                    "+1.61K",
                    UiSemanticToneV1.POSITIVE),
                new AccountCalendarInspectorContentV1.EventV1(
                    "16:00",
                    copy("月度股息入账", "Dividend posted"),
                    "+184.00",
                    UiSemanticToneV1.POSITIVE),
                new AccountCalendarInspectorContentV1.EventV1(
                    "16:00", "费用与借券", "-460.00", UiSemanticToneV1.NEGATIVE)),
            "盈利",
            "亏损");
    return new AccountCalendarInspectorContentV1(selected, summary, events);
  }

  private static AccountInspectorContentV1.ActionV1 previewInspectorAction(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      UiSemanticToneV1 tone,
      String actionId,
      Consumer<String> actions) {
    return new AccountInspectorContentV1.ActionV1(
        id, label, enabled, selected, readOnlyTone(tone), () -> actions.accept(actionId));
  }

  private static String accountActivityModeId(AccountDashboardContentV1.ActivityKindV1 kind) {
    switch (kind) {
      case FILLS:
        return AccountActivityModeV1.FILLS.id();
      case RISK:
        return AccountActivityModeV1.RISK.id();
      case LEDGER:
      default:
        return AccountActivityModeV1.LEDGER.id();
    }
  }

  private static long sampleGameDay(int month, int day) {
    return SAMPLE_YEAR * 360L + (month - 1L) * 30L + (day - 1L);
  }

  private static ReadOnlyDataContentV1.ToneV1 readOnlyTone(UiSemanticToneV1 tone) {
    switch (tone) {
      case POSITIVE:
        return ReadOnlyDataContentV1.ToneV1.POSITIVE;
      case NEGATIVE:
        return ReadOnlyDataContentV1.ToneV1.NEGATIVE;
      case ACCENT:
        return ReadOnlyDataContentV1.ToneV1.FOCUS;
      case INFO:
        return ReadOnlyDataContentV1.ToneV1.INFO;
      case WARNING:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
      case MUTED:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
      case TEXT:
      default:
        return ReadOnlyDataContentV1.ToneV1.TEXT;
    }
  }

  private static List<String> translated(List<String> source) {
    List<String> copied = new ArrayList<>(source.size());
    for (String value : source) {
      copied.add(value);
    }
    return copied;
  }

  private static boolean hasObservation(int month, int day) {
    if (month < 1 || month > GAME_MONTHS || day < 1 || day > GAME_DAYS) {
      return false;
    }
    if (month < SAMPLE_MONTH) {
      return true;
    }
    return month == SAMPLE_MONTH && day <= SAMPLE_TODAY;
  }

  private static double sampleDailyPnl(int month, int day) {
    if (!hasObservation(month, day)) {
      return 0d;
    }
    if (month == SAMPLE_MONTH && day == SAMPLE_TODAY) {
      return 4_170d;
    }
    long state = (SAMPLE_YEAR * 1_000_003L) ^ (month * 97_409L) ^ (day * 10_007L);
    state ^= state << 13;
    state ^= state >>> 7;
    state ^= state << 17;
    int bucket = positiveModulo(state, 100);
    if (bucket < 7) {
      return 0d;
    }
    long magnitudeSeed = state >>> 11;
    double magnitude = 360d + positiveModulo(magnitudeSeed, 4_300);
    boolean profit = positiveModulo(state >>> 23, 100) < 58;
    return profit ? magnitude : -magnitude;
  }

  // 生产源集按旧版 Java API 编译校验，不能用仅新版本提供的 Math.floorMod(long, int) 重载。
  // 这里保持取模结果始终位于 [0, modulus)，让负数 state 的样本分布与旧预览算法完全一致。
  private static int positiveModulo(long value, int modulus) {
    int remainder = (int) (value % modulus);
    return remainder < 0 ? remainder + modulus : remainder;
  }

  private static double[] dayBlockTotals() {
    double[] totals = new double[6];
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(SAMPLE_MONTH, day)) {
        totals[(day - 1) / DAY_BLOCK_SIZE] += sampleDailyPnl(SAMPLE_MONTH, day);
      }
    }
    return totals;
  }

  private static double monthTotal(int month) {
    double total = 0d;
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(month, day)) {
        total += sampleDailyPnl(month, day);
      }
    }
    return total;
  }

  private static double yearTotal() {
    double total = 0d;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      total += monthTotal(month);
    }
    return total;
  }

  private static int observedDaysInMonth(int month) {
    int count = 0;
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(month, day)) {
        count++;
      }
    }
    return count;
  }

  private static int upDaysInMonth(int month) {
    int count = 0;
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(month, day) && sampleDailyPnl(month, day) > 0d) {
        count++;
      }
    }
    return count;
  }

  private static int downDaysInMonth(int month) {
    int count = 0;
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(month, day) && sampleDailyPnl(month, day) < 0d) {
        count++;
      }
    }
    return count;
  }

  private static int upDaysInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      count += upDaysInMonth(month);
    }
    return count;
  }

  private static int downDaysInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      count += downDaysInMonth(month);
    }
    return count;
  }

  private static int zeroDaysInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      for (int day = 1; day <= GAME_DAYS; day++) {
        if (hasObservation(month, day) && sampleDailyPnl(month, day) == 0d) {
          count++;
        }
      }
    }
    return count;
  }

  private static int profitableMonthsInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      if (monthTotal(month) > 0d) {
        count++;
      }
    }
    return count;
  }

  private static int lossMonthsInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      if (monthTotal(month) < 0d) {
        count++;
      }
    }
    return count;
  }

  private static double dayWinRate() {
    int up = upDaysInMonth(SAMPLE_MONTH);
    int total = up + downDaysInMonth(SAMPLE_MONTH);
    return total <= 0 ? 0d : up / (double) total;
  }

  private static double monthWinRate() {
    int up = 0;
    int loss = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      double total = monthTotal(month);
      if (total > 0d) {
        up++;
      } else if (total < 0d) {
        loss++;
      }
    }
    return up + loss <= 0 ? 0d : up / (double) (up + loss);
  }

  private static double bestDailyPnlInMonth(int month) {
    double best = 0d;
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(month, day)) {
        best = Math.max(best, sampleDailyPnl(month, day));
      }
    }
    return best;
  }

  private static double worstDailyPnlInMonth(int month) {
    double worst = 0d;
    for (int day = 1; day <= GAME_DAYS; day++) {
      if (hasObservation(month, day)) {
        worst = Math.min(worst, sampleDailyPnl(month, day));
      }
    }
    return worst;
  }

  private static String dayBlockLabel(int index) {
    int first = index * DAY_BLOCK_SIZE + 1;
    return String.format(Locale.ROOT, "%02d-%02d", first, first + DAY_BLOCK_SIZE - 1);
  }

  private static String monthTitle(int month) {
    String[] en = {
      "Jan", "Feb", "Mar", "Apr", "May", "Jun",
      "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    };
    return copy(month + " 月", en[Math.max(1, Math.min(12, month)) - 1]);
  }

  private static UiSemanticToneV1 toneForValue(double value) {
    return value > 0d
        ? UiSemanticToneV1.POSITIVE
        : value < 0d ? UiSemanticToneV1.NEGATIVE : UiSemanticToneV1.TEXT;
  }

  private static String formatCompact(double value) {
    if (Math.abs(value) >= 1000d) {
      return String.format(Locale.ROOT, "%+.1fK", value / 1000d);
    }
    return String.format(Locale.ROOT, "%+d", Math.round(value));
  }

  private static String formatPercent(double value, int decimals) {
    String pattern = decimals == 1 ? "%+.1f%%" : "%+.2f%%";
    return String.format(Locale.ROOT, pattern, value / RETURN_BASE * 100d);
  }

  private static String formatCalendarValue(double value, boolean percent) {
    if (percent) {
      return value == 0d ? "0%" : formatPercent(value, 2);
    }
    return formatCompact(value);
  }

  private static String formatHeadline(double value, boolean percent) {
    return percent ? formatPercent(value, 2) : formatCompact(value) + " cr";
  }

  private static String formatYearCellValue(double value, boolean percent) {
    if (percent) {
      return formatPercent(value, 1);
    }
    if (Math.abs(value) >= 1000d) {
      return String.format(Locale.ROOT, "%+.1fK", value / 1000d);
    }
    return String.format(Locale.ROOT, "%+d", Math.round(value));
  }

  private static String formatWinRate(double ratio) {
    return String.format(Locale.ROOT, "%.1f%%", Math.max(0d, Math.min(1d, ratio)) * 100d);
  }

  /**
   * 为账户权益卡生成 90 个确定性日样本，长度与生产滚动窗口一致。
   *
   * <p>只用于离线预览和证据场景；真实 Presenter 从 committed 日线历史计算同样的 90 日 序列并交给同一个 retained
   * 视图。长序列叠加温和周期，用来验证时间桶均值和宽度规则， 不能用短折线冒充长趋势。
   */
  private static List<Float> accountTrailingEquitySeries() {
    List<Float> points = new ArrayList<Float>(90);
    double cumulative = 0d;
    for (int index = 0; index < 90; index++) {
      double dailyWave =
          0.018d
              + 0.030d * Math.sin(index * 0.115d - 0.80d)
              + 0.009d * Math.sin(index * 0.37d + 0.40d);
      cumulative += dailyWave;
      points.add(Float.valueOf((float) cumulative));
    }
    return points;
  }
}
