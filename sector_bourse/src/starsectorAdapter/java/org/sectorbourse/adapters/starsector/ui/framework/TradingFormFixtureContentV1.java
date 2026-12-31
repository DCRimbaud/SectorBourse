/*
 * 职责：为交易票据、仓位卡、退出计划与数值输入提供生产证据场景和离线预览共用的唯一 Content 工厂。
 * 数据流：翻译函数只转换展示文案，动作出口只接收真实交易视图 ID 对应的生产动作键；View 与布局由框架持有。
 * 不变量：控件 ID、动作语义、分组顺序和固定列宽与生产 Layout/Presenter 契约一致，禁止出现 preview-* 假动作。
 * 边界：只生成确定性样例，不读取市场、账户、存档或会话；真实页面仍由 Presenter 从 committed 投影动态构造。
 * 失败语义：空翻译函数或动作出口在构造入口拒绝；非法尺寸由 retained View 自身继续 fail-closed。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;

/** 交易输入类页面的生产与预览共享夹具。 */
public final class TradingFormFixtureContentV1 {
  private static final String SAMPLE_COMPANY = "科尔文材料集团";
  private static final String SAMPLE_PRICE = "1367.70";
  private static final int POSITION_CARD_HEIGHT = 208;

  private TradingFormFixtureContentV1() {}

  /**
   * 构造带真实动作口的交易票据与仓位卡组合。
   *
   * <p>票据固定使用限价状态，使生产数据链中的价格输入、步进和最新价按钮都进入同一棵可测试树； {@code marginTicket} 只切换现金/融资分支，两个分支共用同一视图 ID
   * 与真实动作出口。仓位卡保留 208px 内容高度并随可用宽度计算标签列宽，避免窄侧栏与宽证据视口使用两套列公式。
   */
  public static TradingTicketViewV1.Content ticket(
      int width,
      int height,
      boolean marginTicket,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    boolean compact = height < 560;
    List<TradingFormContentV1.BlockV1> form = new ArrayList<TradingFormContentV1.BlockV1>();
    if (!compact) {
      form.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              text.apply("下单票据").toUpperCase(Locale.ROOT)));
    }
    form.add(
        TradingFormContentV1.row(
            28,
            6,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.TEXT,
                text.apply(SAMPLE_COMPANY),
                3f,
                130,
                UiTextAlignment.LEFT,
                PlayerFactionColorPresetV1.PURPLE.displayArgb()),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.VALUE,
                TradingFormContentV1.ToneV1.ACCENT,
                SAMPLE_PRICE,
                1f,
                52,
                UiTextAlignment.RIGHT)));
    form.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply("买价 1367.10   卖价 1368.30   价差 1.20")));
    form.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply(marginTicket ? "初始保证金 68.39K cr  上限 100  强平 996.00" : "订单预占 136.77K cr")));
    int quoteEnd = form.size();
    form.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-buy",
                    "做多",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    "sxb.ticket.side.buy",
                    text,
                    actions),
                1f),
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-sell",
                    "做空",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.NEGATIVE,
                    "sxb.ticket.side.sell",
                    text,
                    actions),
                1f)));
    if (marginTicket) {
      form.add(
          TradingFormContentV1.row(
              28,
              5,
              TradingFormContentV1.buttonCell(
                  action(
                      "ticket-financing",
                      "保证金 2.0x",
                      true,
                      true,
                      TradingFormContentV1.ToneV1.ACCENT,
                      "sxb.ticket.financing.toggle",
                      text,
                      actions),
                  1f,
                  96),
              TradingFormContentV1.sliderCell(
                  new TradingFormContentV1.SliderSpecV1(
                      "ticket-leverage-slider",
                      2,
                      4,
                      1,
                      4,
                      new int[] {2, 3, 4},
                      TradingFormContentV1.ToneV1.ACCENT,
                      true,
                      (value, committed) -> actions.accept("sxb.ticket.financing.leverage")),
                  1.7f,
                  80)));
    } else {
      form.add(
          TradingFormContentV1.row(
              28,
              0,
              TradingFormContentV1.buttonCell(
                  action(
                      "ticket-financing",
                      "现金",
                      true,
                      false,
                      TradingFormContentV1.ToneV1.MUTED,
                      "sxb.ticket.financing.toggle",
                      text,
                      actions),
                  1f,
                  120)));
    }
    int directionEnd = form.size();
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            4,
            labelCell("类型", 36, text),
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-mode-market",
                    "市价",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    "sxb.ticket.mode.market",
                    text,
                    actions),
                1f),
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-mode-limit",
                    "限价",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "sxb.ticket.mode.limit",
                    text,
                    actions),
                1f)));
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            5,
            labelCell("数量", 34, text),
            TradingFormContentV1.buttonCell(
                    action(
                        "ticket-quantity-minus",
                        "-",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED,
                        "sxb.ticket.quantity.minus",
                        text,
                        actions),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
            TradingFormContentV1.textFieldCell(
                textInput(
                    "ticket-quantity-input",
                    "100",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    "sxb.ticket.quantity.input",
                    text,
                    actions),
                3f,
                64),
            TradingFormContentV1.buttonCell(
                    action(
                        "ticket-quantity-plus",
                        "+",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED,
                        "sxb.ticket.quantity.plus",
                        text,
                        actions),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)));
    form.add(
        TradingFormContentV1.row(
            28,
            0,
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-quantity-max",
                    "全部",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    "sxb.ticket.quantity.fill",
                    text,
                    actions),
                1f,
                120)));
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            5,
            labelCell("限价", 48, text),
            TradingFormContentV1.textFieldCell(
                textInput(
                    "ticket-price-input",
                    SAMPLE_PRICE,
                    "0.00",
                    TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                    "sxb.ticket.price.input",
                    text,
                    actions),
                2.7f,
                TradingWorkstationMetricsV1.INPUT_MIN_WIDTH),
            TradingFormContentV1.buttonCell(
                    action(
                        "ticket-price-minus",
                        "-",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED,
                        "sxb.ticket.price.minus",
                        text,
                        actions),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
            TradingFormContentV1.buttonCell(
                    action(
                        "ticket-price-plus",
                        "+",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED,
                        "sxb.ticket.price.plus",
                        text,
                        actions),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)));
    form.add(
        TradingFormContentV1.row(
            28,
            0,
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-price-last",
                    "最新价",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    "sxb.ticket.price.last",
                    text,
                    actions),
                1f,
                120)));
    int orderEnd = form.size();
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            3,
            labelCell("执行", 36, text),
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-execution-auto",
                    "智能执行",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "sxb.ticket.auto_batch",
                    text,
                    actions),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-execution-day",
                    "当日有效",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    "sxb.ticket.tif.day",
                    text,
                    actions),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-execution-gtc",
                    "撤单前有效",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    "sxb.ticket.tif.gtc",
                    text,
                    actions),
                1f,
                42)));
    form.add(
        TradingFormContentV1.row(
            20,
            6,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                text.apply(marginTicket ? "可用保证金 612.40K cr" : "可用现金 824.20K cr"),
                1f,
                80,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.INFO,
                text.apply("预计成交额 136.77K cr"),
                1f,
                80,
                UiTextAlignment.LEFT)));
    if (!compact) {
      form.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              text.apply("逐日执行，每日使用不超过 10% 流动性，余额自动跨日。")));
    }
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.PRIMARY_CONTROL_HEIGHT,
            0,
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-submit",
                    "智能 买入".toUpperCase(Locale.ROOT),
                    true,
                    true,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    "sxb.ticket.preview",
                    text,
                    actions),
                1f)));
    form.add(
        TradingFormContentV1.row(
            28,
            0,
            TradingFormContentV1.buttonCell(
                action(
                    "ticket-sell-all",
                    "一键清仓",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    "sxb.sell_all.limit",
                    text,
                    actions),
                1f)));
    form.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply("持仓 100   持仓均价 1326.00")));
    form.add(TradingFormContentV1.signalBalance(533_500L, 43_200L));
    List<TradingFormContentV1.BlockV1> groupedForm = new ArrayList<TradingFormContentV1.BlockV1>();
    groupedForm.add(
        TradingFormContentV1.group(
            "ticket-quote", TradingFormContentV1.ToneV1.ACCENT, form.subList(0, quoteEnd)));
    groupedForm.add(
        TradingFormContentV1.group(
            "ticket-direction",
            TradingFormContentV1.ToneV1.POSITIVE,
            form.subList(quoteEnd, directionEnd)));
    groupedForm.add(
        TradingFormContentV1.group(
            "ticket-order",
            TradingFormContentV1.ToneV1.INFO,
            form.subList(directionEnd, orderEnd)));
    groupedForm.add(
        TradingFormContentV1.group(
            "ticket-action",
            TradingFormContentV1.ToneV1.ACCENT,
            form.subList(orderEnd, form.size())));
    return new TradingTicketViewV1.Content(
        new TradingFormContentV1(groupedForm),
        positionCard(width, text, actions),
        POSITION_CARD_HEIGHT);
  }

  /**
   * 构造固定止盈或移动止损的退出计划表单。
   *
   * <p>两个分支与生产 Presenter 使用同一组分组 ID、动作 ID 和动作出口。固定分支显示百分比输入与
   * 快捷收益档位，移动分支显示激活价与回撤档位；切换只改变同一组件的可见字段，不建立第二套表单。
   */
  public static TradingFormContentV1 exitPlan(
      boolean trailing, Function<String, String> copy, Consumer<String> actionSink) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            text.apply("仓位退出计划")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply("仅在触发后提交退出订单。")));
    blocks.add(
        TradingFormContentV1.group(
            "exit-plan-mode-group",
            TradingFormContentV1.ToneV1.ACCENT,
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                text.apply("计划类型")),
            TradingFormContentV1.row(
                32,
                4,
                exitModeCell(
                    "exit-plan-mode-TAKE_PROFIT",
                    "固定止盈",
                    !trailing,
                    "sxb.exit.plan.mode.TAKE_PROFIT",
                    text,
                    actions),
                exitModeCell(
                    "exit-plan-mode-STOP_LOSS",
                    "固定止损",
                    false,
                    "sxb.exit.plan.mode.STOP_LOSS",
                    text,
                    actions),
                exitModeCell(
                    "exit-plan-mode-TRAILING_STOP",
                    "移动止损",
                    trailing,
                    "sxb.exit.plan.mode.TRAILING_STOP",
                    text,
                    actions))));
    List<TradingFormContentV1.BlockV1> trigger = new ArrayList<TradingFormContentV1.BlockV1>();
    trigger.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply("触发条件")));
    if (!trailing) {
      trigger.add(
          TradingFormContentV1.row(
              30,
              4,
              wideLabelCell("触发依据", text),
              TradingFormContentV1.buttonCell(
                  action(
                      "exit-plan-basis-percent",
                      "收益 %",
                      true,
                      true,
                      TradingFormContentV1.ToneV1.ACCENT,
                      "sxb.exit.plan.basis.RETURN_PERCENT",
                      text,
                      actions),
                  1f,
                  76),
              TradingFormContentV1.buttonCell(
                  action(
                      "exit-plan-basis-price",
                      "指定价格",
                      true,
                      false,
                      TradingFormContentV1.ToneV1.TEXT,
                      "sxb.exit.plan.basis.ABSOLUTE_PRICE",
                      text,
                      actions),
                  1f,
                  76)));
      trigger.add(
          TradingFormContentV1.row(
              30,
              4,
              wideLabelCell("目标幅度 (%)", text),
              TradingFormContentV1.textFieldCell(
                  textInput(
                      "exit-plan-percent-input",
                      "10",
                      "10",
                      TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                      "sxb.exit.plan.percent.input",
                      text,
                      actions),
                  2.2f,
                  100)));
      trigger.add(
          TradingFormContentV1.row(
              28,
              4,
              wideLabelCell("快捷幅度", text),
              exitPresetCell("exit-plan-percent-preset-500", "5%", false, "500", text, actions),
              exitPresetCell("exit-plan-percent-preset-1000", "10%", true, "1000", text, actions),
              exitPresetCell("exit-plan-percent-preset-2000", "20%", false, "2000", text, actions),
              exitPresetCell(
                  "exit-plan-percent-preset-5000", "50%", false, "5000", text, actions)));
      trigger.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.TEXT,
              text.apply("保证金收益达到 +10%（有效杠杆 2.00x）时触发；预计触发价为 1436.09。")));
    } else {
      trigger.add(
          TradingFormContentV1.row(
              30,
              4,
              wideLabelCell("激活价", text),
              TradingFormContentV1.textFieldCell(
                  textInput(
                      "exit-plan-price-input",
                      "1400.00",
                      "0.00",
                      TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                      "sxb.exit.plan.price.input",
                      text,
                      actions),
                  2.2f,
                  100)));
      trigger.add(
          TradingFormContentV1.row(
              28,
              5,
              wideLabelCell("回撤幅度", text),
              exitDistanceCell("exit-plan-distance-200", "2%", false, "200", text, actions),
              exitDistanceCell("exit-plan-distance-500", "5%", true, "500", text, actions),
              exitDistanceCell("exit-plan-distance-1000", "10%", false, "1000", text, actions)));
      trigger.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.TEXT,
              text.apply("激活价 1400.00；达到后跟踪有利价格，回撤 5.0% 触发卖出。")));
    }
    blocks.add(
        TradingFormContentV1.group(
            "exit-plan-trigger-group", TradingFormContentV1.ToneV1.INFO, trigger));
    blocks.add(
        TradingFormContentV1.group(
            "exit-plan-execution-group",
            TradingFormContentV1.ToneV1.ACCENT,
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                text.apply("执行设置")),
            TradingFormContentV1.row(
                28,
                4,
                wideLabelCell("退出比例", text),
                exitRatioCell("exit-plan-ratio-25", "25%", false, "25", text, actions),
                exitRatioCell("exit-plan-ratio-50", "50%", false, "50", text, actions),
                exitRatioCell("exit-plan-ratio-75", "75%", false, "75", text, actions),
                exitRatioCell("exit-plan-ratio-100", "全部", true, "100", text, actions),
                TradingFormContentV1.buttonCell(
                    action(
                        "exit-plan-quantity-edit",
                        "自定义",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.INFO,
                        "sxb.exit.plan.quantity.edit",
                        text,
                        actions),
                    0.9f,
                    48)),
            TradingFormContentV1.text(
                "exit-plan-quantity",
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.ACCENT,
                text.apply("100% / 100 股"),
                UiTextAlignment.LEFT),
            TradingFormContentV1.row(
                28,
                4,
                wideLabelCell("有效期", text),
                TradingFormContentV1.buttonCell(
                    action(
                        "exit-plan-tif-day",
                        "当日有效",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT,
                        "sxb.exit.plan.tif.day",
                        text,
                        actions),
                    1f,
                    56),
                TradingFormContentV1.buttonCell(
                    action(
                        "exit-plan-tif-gtc",
                        "撤单前有效",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.ACCENT,
                        "sxb.exit.plan.tif.gtc",
                        text,
                        actions),
                    1f,
                    56))));
    blocks.add(
        TradingFormContentV1.row(
            32,
            5,
            TradingFormContentV1.buttonCell(
                action(
                    "exit-plan-cancel",
                    "取消",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    "sxb.exit.plan.cancel",
                    text,
                    actions),
                1f,
                80),
            TradingFormContentV1.buttonCell(
                action(
                    "exit-plan-apply",
                    "创建自动退出计划",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "sxb.exit.plan.apply",
                    text,
                    actions),
                1.4f,
                120)));
    return new TradingFormContentV1(blocks);
  }

  /** 构造与生产资金存入弹窗一致的数值输入内容，按钮和输入回调全部转发到真实动作键。 */
  public static NumericInputModalV1.Content numericInputDeposit(
      Function<String, String> copy, Consumer<String> actionSink) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    return new NumericInputModalV1.Content(
        text.apply("存入金额"),
        "1000",
        TextInputStateV1.ModeV1.POSITIVE_INTEGER,
        text.apply("输入整数信用点。"),
        text.apply("直接键入替换默认值 · Enter 确认 · Esc 取消"),
        text.apply("清空"),
        text.apply("取消"),
        text.apply("提交"),
        ignored -> actions.accept("numeric.input.change"),
        ignored -> actions.accept("numeric.input.confirm"),
        () -> actions.accept("numeric.input.cancel"));
  }

  private static TradingFormContentV1 positionCard(
      int ticketWidth, Function<String, String> text, Consumer<String> actions) {
    int labelWidth = positionLabelWidth(ticketWidth);
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        positionRow(
            labelWidth,
            "当前仓位",
            "多",
            TradingFormContentV1.ToneV1.POSITIVE,
            "数量",
            "100 股",
            TradingFormContentV1.ToneV1.TEXT,
            text));
    blocks.add(
        positionRow(
            labelWidth,
            "盈亏",
            "+4.17K cr",
            TradingFormContentV1.ToneV1.POSITIVE,
            "回报率",
            "+6.29%",
            TradingFormContentV1.ToneV1.POSITIVE,
            text));
    blocks.add(
        positionRow(
            labelWidth,
            "保证金",
            "68.39K cr",
            TradingFormContentV1.ToneV1.TEXT,
            "杠杆",
            "2.00x",
            TradingFormContentV1.ToneV1.TEXT,
            text));
    blocks.add(
        positionRow(
            labelWidth,
            "保证金率",
            "184.20%",
            TradingFormContentV1.ToneV1.TEXT,
            "强平价",
            "无",
            TradingFormContentV1.ToneV1.TEXT,
            text));
    blocks.add(
        positionRow(
            labelWidth,
            "开仓价",
            "1326.00",
            TradingFormContentV1.ToneV1.TEXT,
            "标记价",
            SAMPLE_PRICE,
            TradingFormContentV1.ToneV1.TEXT,
            text));
    blocks.add(
        TradingFormContentV1.row(
            20,
            6,
            positionLabelCell(labelWidth, "自动退出", text),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.INFO,
                text.apply("止盈 1535.00 +12.23%"),
                1f,
                120,
                UiTextAlignment.LEFT)));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.row(
            26,
            4,
            positionLabelCell(labelWidth, "平仓", text),
            positionRatioCell("position-close-ratio-25", "25%", false, "25", text, actions),
            positionRatioCell("position-close-ratio-50", "50%", false, "50", text, actions),
            positionRatioCell("position-close-ratio-75", "75%", false, "75", text, actions),
            positionRatioCell("position-close-ratio-100", "全部", true, "100", text, actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                action(
                    "position-card-left-action",
                    "自动退出",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.WARNING,
                    "sxb.position.exit_plan",
                    text,
                    actions),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                action(
                    "position-card-close",
                    "填入平仓单",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.ACCENT,
                    "sxb.position.close",
                    text,
                    actions),
                1f,
                72)));
    return new TradingFormContentV1(blocks);
  }

  /**
   * 计算仓位卡标签列宽。
   *
   * <p>调用方传入票据容器总宽；扣除左右各 10px 内容边距后，宽卡用 72px、中卡用 64px、窄卡用 56px，与生产 Presenter 的 cardWidth
   * 阈值保持同一档位，避免预览和实机在同一侧栏宽度下换列。
   */
  private static int positionLabelWidth(int ticketWidth) {
    return ticketWidth >= 360 ? 72 : ticketWidth >= 320 ? 64 : 56;
  }

  private static TradingFormContentV1.BlockV1 positionRow(
      int labelWidth,
      String leftLabel,
      String leftValue,
      TradingFormContentV1.ToneV1 leftTone,
      String rightLabel,
      String rightValue,
      TradingFormContentV1.ToneV1 rightTone,
      Function<String, String> text) {
    return TradingFormContentV1.row(
        20,
        6,
        positionLabelCell(labelWidth, leftLabel, text),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            leftTone,
            text.apply(leftValue),
            1f,
            48,
            UiTextAlignment.RIGHT),
        positionLabelCell(labelWidth, rightLabel, text),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            rightTone,
            text.apply(rightValue),
            1f,
            48,
            UiTextAlignment.RIGHT));
  }

  private static TradingFormContentV1.CellV1 positionLabelCell(
      int labelWidth, String value, Function<String, String> text) {
    return TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply(value),
            1f,
            labelWidth,
            UiTextAlignment.LEFT)
        .withFixedWidth(labelWidth);
  }

  private static TradingFormContentV1.CellV1 positionRatioCell(
      String id,
      String label,
      boolean selected,
      String ratio,
      Function<String, String> text,
      Consumer<String> actions) {
    return TradingFormContentV1.buttonCell(
        action(
            id,
            label,
            true,
            selected,
            selected ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            "sxb.position.close.ratio." + ratio,
            text,
            actions),
        1f,
        34);
  }

  private static TradingFormContentV1.CellV1 exitModeCell(
      String id,
      String label,
      boolean selected,
      String actionId,
      Function<String, String> text,
      Consumer<String> actions) {
    return TradingFormContentV1.buttonCell(
        action(
            id,
            label,
            true,
            selected,
            selected ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            actionId,
            text,
            actions),
        1f,
        72);
  }

  private static TradingFormContentV1.CellV1 exitPresetCell(
      String id,
      String label,
      boolean selected,
      String basisPoints,
      Function<String, String> text,
      Consumer<String> actions) {
    return TradingFormContentV1.buttonCell(
        action(
            id,
            label,
            true,
            selected,
            selected ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            "sxb.exit.plan.percent.preset." + basisPoints,
            text,
            actions),
        1f,
        42);
  }

  private static TradingFormContentV1.CellV1 exitDistanceCell(
      String id,
      String label,
      boolean selected,
      String basisPoints,
      Function<String, String> text,
      Consumer<String> actions) {
    return TradingFormContentV1.buttonCell(
        action(
            id,
            label,
            true,
            selected,
            selected ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            "sxb.exit.plan.distance." + basisPoints,
            text,
            actions),
        1f,
        48);
  }

  private static TradingFormContentV1.CellV1 exitRatioCell(
      String id,
      String label,
      boolean selected,
      String ratio,
      Function<String, String> text,
      Consumer<String> actions) {
    return TradingFormContentV1.buttonCell(
        action(
            id,
            label,
            true,
            selected,
            selected ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            "sxb.exit.plan.ratio." + ratio,
            text,
            actions),
        1f,
        42);
  }

  private static TradingFormContentV1.CellV1 labelCell(
      String label, int minimumWidth, Function<String, String> text) {
    return TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply(label),
            1f,
            minimumWidth,
            UiTextAlignment.LEFT)
        .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH);
  }

  private static TradingFormContentV1.CellV1 wideLabelCell(
      String label, Function<String, String> text) {
    return TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text.apply(label),
            0.72f,
            62,
            UiTextAlignment.LEFT)
        .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH);
  }

  /**
   * 构造保留按钮动作。
   *
   * <p>第一个 ID 是 View 查询与自动 inventory 使用的稳定控件身份，最后一个 productionActionId 才是 点击后发往 Presenter
   * 的真实动作键，两者不能混用；离线预览只替换 actionSink，不改变这条映射。
   */
  private static TradingFormContentV1.ActionV1 action(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      TradingFormContentV1.ToneV1 tone,
      String productionActionId,
      Function<String, String> text,
      Consumer<String> actionSink) {
    return new TradingFormContentV1.ActionV1(
        id,
        text.apply(label),
        enabled,
        selected,
        tone,
        () -> actionSink.accept(productionActionId));
  }

  /**
   * 构造带真实数据链出口的文本输入规格。
   *
   * <p>视图只暴露一个输入控件身份；编辑、提交和取消在数据链里都归属同一输入动作，因此回调共享同一个 productionActionId，并通过动作出口记录触发次数，预览端则完全无副作用。
   */
  private static TradingFormContentV1.TextInputSpecV1 textInput(
      String id,
      String initialValue,
      String placeholder,
      TextInputStateV1.ModeV1 mode,
      String productionActionId,
      Function<String, String> text,
      Consumer<String> actionSink) {
    return new TradingFormContentV1.TextInputSpecV1(
        id,
        initialValue,
        text.apply(placeholder),
        mode,
        true,
        new TradingFormContentV1.TextInputListenerV1() {
          @Override
          public void changed(String value) {
            actionSink.accept(productionActionId);
          }

          @Override
          public void submitted(String value) {
            actionSink.accept(productionActionId);
          }

          @Override
          public void cancelled() {
            actionSink.accept(productionActionId);
          }
        },
        null);
  }
}
