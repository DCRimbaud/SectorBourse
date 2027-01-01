/*
 * 职责：向可选的 LunaLib 注册精简玩家设置，只暴露通用显示偏好、交易默认值和诊断开关。
 * 输入/输出：无显式输入；向 LunaLib 写入稳定字段并刷新 Mod 设置页。
 * 边界：市场模型、估值、风险阈值、订单内部参数、公司显示名覆盖、测试和兼容字段不进入玩家面板；
 * 开发者模式只进入独立诊断页，并明确用于详细日志与只读训练数据。
 * 失败语义：LunaLib 缺失、版本不兼容或注册失败时只记录日志，JSON 后备配置继续工作。
 * 线程/生命周期：LunaLib 按 (modId, fieldId) 幂等保存字段，因此注册入口不保留进程级注册标志；
 * 重复应用加载会更新同一组字段而不会累积条目。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import java.util.LinkedHashSet;
import java.util.Set;
import lunalib.lunaSettings.LunaSettings;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.ui.TerminalLocalization;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TerminalThemeModeV1;

/** 精简后的 LunaLib 玩家设置。 */
public final class LunaSettingsRegistrar {
  private static final Logger LOG = Global.getLogger(LunaSettingsRegistrar.class);

  private LunaSettingsRegistrar() {}

  /** 注册或幂等刷新玩家设置；不保留跨会话的可变注册状态。 */
  public static synchronized void register() {
    if (!isLunaEnabled()) {
      return;
    }
    LunaSettingsForeignEntryGuardV1.removeForeignEntries();
    LunaApi api = new LunaApi();
    try {
      boolean chinese = TerminalLocalization.load().requestedLocale().startsWith("zh");
      Texts text = new Texts(chinese);
      String general = text.tab("General", "通用");
      String trading = text.tab("Trading", "交易");
      String diagnostics = text.tab("Diagnostics", "诊断");

      api.header("sxb_header_general", text.value("General", "通用"), general);
      api.text(
          "sxb_text_general_scope",
          text.value(
              "Scope: mid-campaign adjustable. Reopen the terminal after changing display options.",
              "作用域：中途可改。修改显示选项后重开终端生效。"),
          general);
      api.text(
          "sxb_text_apply",
          text.value(
              "Display changes apply when reopening the terminal. Trading defaults apply to new tickets.",
              "显示设置重开终端生效；交易默认值对新票据生效。"),
          general);
      api.radio(
          "sxb_directionColorConvention",
          text.value("Direction colors", "涨跌配色"),
          text.value(
              "Chinese uses red up and green down. International uses green up and red down.",
              "中国模式红涨绿跌；国际模式绿涨红跌。"),
          text.value("Chinese", "中国模式"),
          text.value("Chinese,International,Auto", "中国模式,国际模式,自动"),
          general);
      api.radio(
          "sxb_themeMode",
          text.value("Terminal theme", "终端外观"),
          text.value(
              "Dark uses charcoal panels with blue action buttons. Light uses white panels with"
                  + " dark-blue action buttons. Reopen the terminal to apply.",
              "深色使用炭黑面板和蓝色操作按钮；浅色使用白色面板和深蓝操作按钮。重开交易终端生效。"),
          TerminalThemeModeV1.DEFAULT.displayLabel(chinese),
          text.value("Dark,Light", "深色,浅色"),
          general);
      api.radio(
          "sxb_playerFactionColorPreset",
          text.value("Player faction company color", "玩家势力公司颜色"),
          text.value(
              "Color used for company names owned by the player faction. Reopen the terminal to apply.",
              "玩家势力所属公司名的文字颜色；重开交易终端生效。"),
          PlayerFactionColorPresetV1.DEFAULT.displayLabel(chinese),
          PlayerFactionColorPresetV1.options(chinese),
          general);
      api.bool(
          "sxb_abbreviateLargeAmounts",
          text.value("Abbreviate credits", "缩写信用点"),
          text.value("Use K M B T suffixes for large credit amounts.", "大额信用点使用 K M B T 后缀。"),
          true,
          general);
      api.radio(
          "sxb_initialWorkspace",
          text.value("Opening workspace", "初始工作区"),
          text.value("Workspace opened by default.", "默认打开的工作区。"),
          text.value("Instrument", "行情"),
          text.value(
              "Overview,Markets,Instrument,Orders,Account,Company research,Porthole,Diagnostics",
              "总览,市场,行情,订单,账户,公司研究,舷窗,诊断"),
          general);
      api.bool(
          "sxb_reduceMotion",
          text.value("Reduce motion", "减少动态效果"),
          text.value(
              "Skip the opening title crossfade and show the full terminal immediately.",
              "跳过入场标题交叉过渡，直接显示完整交易终端。"),
          false,
          general);
      api.bool(
          "sxb_showParticipantAttribution",
          text.value("Market participants", "市场参与者"),
          text.value(
              "Show NPC pressure, public drivers and competition evidence in detail views.",
              "在详情中显示 NPC 压力、公开驱动和竞争证据。"),
          true,
          general);
      api.bool(
          "sxb_showEconomyPreview",
          text.value("Economy details", "经济详情"),
          text.value("Show campaign economy context in company details.", "在公司详情中显示战役经济背景。"),
          true,
          general);
      api.header("sxb_header_trading", text.value("Trading defaults", "交易默认值"), trading);
      api.text(
          "sxb_text_trading_scope",
          text.value(
              "Scope: mid-campaign adjustable. Reopen the terminal to apply. Leverage cap, "
                  + "switches and defaults affect new tickets only; existing orders and positions "
                  + "keep their original terms.",
              "作用域：中途可改，重开终端生效。最大杠杆、开关和默认值仅影响新建票据；" + "已有订单和持仓保留原条款。"),
          trading);
      api.integer(
          "sxb_walletDepositCredits",
          text.value("Quick deposit", "快捷存入"),
          text.value("Amount used by the standard deposit action.", "标准存入动作使用的金额。"),
          1000,
          1,
          1_000_000_000,
          trading);
      api.integer(
          "sxb_walletWithdrawalCredits",
          text.value("Quick withdrawal", "快捷提取"),
          text.value("Amount used by the standard withdrawal action.", "标准提取动作使用的金额。"),
          1000,
          1,
          1_000_000_000,
          trading);
      api.integer(
          "sxb_primaryOrderQuantity",
          text.value("Primary quantity", "主数量"),
          text.value("First quick-order quantity.", "第一个快捷订单数量。"),
          100,
          1,
          1_000_000_000,
          trading);
      api.integer(
          "sxb_secondaryOrderQuantity",
          text.value("Secondary quantity", "次数量"),
          text.value("Second quick-order quantity.", "第二个快捷订单数量。"),
          1000,
          1,
          1_000_000_000,
          trading);
      api.bool(
          "sxb_marginLongEnabled",
          text.value("Margin long", "保证金多头"),
          text.value("Allow margin-long buy tickets.", "允许保证金多头买入票据。"),
          true,
          trading);
      api.decimal(
          "sxb_maximumLeverage",
          text.value("Maximum leverage", "最大杠杆"),
          text.value(
              "Player-enabled leverage cap from 1.0x to 10.0x.", "玩家可选最大杠杆，范围 1.0x 到 10.0x。"),
          5.0,
          1.0,
          10.0,
          trading);
      api.bool(
          "sxb_shortSellingEnabled",
          text.value("Short selling", "股票做空"),
          text.value(
              "Allow new borrow-backed short positions. Existing shorts can always be covered.",
              "允许新的借券空头；已有空头始终可以回补。"),
          true,
          trading);
      api.radio(
          "sxb_defaultTimeInForce",
          text.value("Default duration", "默认有效期"),
          text.value("Default ticket duration.", "票据默认有效期。"),
          text.value("Good-till-cancelled", "撤单前有效"),
          text.value("Day,Good-till-cancelled", "当日有效,撤单前有效"),
          trading);
      api.decimal(
          "sxb_stopLossPercent",
          text.value("Stop distance", "止损距离"),
          text.value("Trigger distance below the current bid.", "相对当前买价的止损距离。"),
          5.0,
          0.0,
          100.0,
          trading);
      api.decimal(
          "sxb_stopProtectionPercent",
          text.value("Stop protection", "止损保护"),
          text.value("Worst allowed distance after trigger.", "触发后允许的最差保护距离。"),
          5.0,
          0.0,
          100.0,
          trading);

      api.header("sxb_header_diagnostics", text.value("Diagnostics", "诊断"), diagnostics);
      api.text(
          "sxb_text_diagnostics_scope",
          text.value(
              "Scope: mid-campaign adjustable. Reopen the terminal to apply. Changes do not "
                  + "rewrite saved campaign data.",
              "作用域：中途可改，重开终端生效。修改不会改写已保存的战役数据。"),
          diagnostics);
      api.bool(
          "sxb_showDiagnosticsWorkspace",
          text.value("Show diagnostics workspace", "显示诊断工作区"),
          text.value(
              "Show the developer-facing diagnostics workspace in workstation navigation.",
              "在交易工作台导航中显示面向开发者的诊断工作区。"),
          true,
          diagnostics);
      api.bool(
          "sxb_uiLoggingEnabled",
          text.value("UI runtime logging", "界面运行日志"),
          text.value(
              "Write bounded UI runtime diagnostics for troubleshooting.",
              "写入有上限的界面运行诊断日志，便于排查问题。"),
          true,
          diagnostics);
      api.bool(
          "sxb_uiLoggingDetailed",
          text.value("Detailed UI logging", "详细界面日志"),
          text.value(
              "Include detailed UI state transitions; keep off during normal play.",
              "记录详细的界面状态变化；正常游玩时建议关闭。"),
          false,
          diagnostics);
      api.bool(
          "sxb_developerMode",
          text.value("Developer diagnostics", "开发者诊断"),
          text.value(
              "Enable detailed runtime logs and fuller failure stacks.", "启用详细运行日志和更完整的异常堆栈。"),
          false,
          diagnostics);
      api.bool(
          "sxb_marketDatasetRecordingEnabled",
          text.value("Record training datasets", "记录训练数据"),
          text.value(
              "Queue read-only market observations in memory and write them only after a "
                  + "successful game save. Datasets live inside the current save folder and "
                  + "are copied, backed up, or deleted together with that save.",
              "在内存中暂存只读市场观察，游戏保存成功后才写入当前存档目录；训练集随该存档一起复制、备份或删除。"),
          false,
          diagnostics);

      api.refresh();
      // 动态注册完成后清掉本模组旧版本遗留条目。只保留本次真实注册的 ID，
      // 这样 LunaLib 数据文件里的废弃语言与旧显示字段不会继续出现在面板里。
      int removed = LunaSettingsForeignEntryGuardV1.removeObsoleteEntries(api.registeredIds());
      if (removed > 0) {
        api.refresh();
      }
      LOG.info("[SXB][SETTINGS] curated player settings registered.");
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][SETTINGS] external settings registration failed.", failure);
    }
  }

  private static boolean isLunaEnabled() {
    try {
      return Global.getSettings() != null
          && Global.getSettings().getModManager() != null
          && Global.getSettings().getModManager().isModEnabled("lunalib");
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private static final class Texts {
    private final boolean chinese;

    private Texts(boolean chinese) {
      this.chinese = chinese;
    }

    private String value(String english, String simplifiedChinese) {
      return chinese ? simplifiedChinese : english;
    }

    private String tab(String english, String simplifiedChinese) {
      return value(english, simplifiedChinese);
    }
  }

  private static final class LunaApi {
    private final Set<String> registeredIds = new LinkedHashSet<String>();

    private void header(String id, String title, String tab) {
      registeredIds.add(id);
      LunaSettings.SettingsCreator.addHeader(LunaSettingsBridge.MOD_ID, id, title, tab);
    }

    private void text(String id, String text, String tab) {
      registeredIds.add(id);
      LunaSettings.SettingsCreator.addText(LunaSettingsBridge.MOD_ID, id, text, tab);
    }

    private void bool(
        String id, String name, String description, boolean defaultValue, String tab) {
      registeredIds.add(id);
      LunaSettings.SettingsCreator.addBoolean(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, tab);
    }

    private void integer(
        String id,
        String name,
        String description,
        int defaultValue,
        int minimum,
        int maximum,
        String tab) {
      registeredIds.add(id);
      LunaSettings.SettingsCreator.addInt(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, minimum, maximum, tab);
    }

    private void decimal(
        String id,
        String name,
        String description,
        double defaultValue,
        double minimum,
        double maximum,
        String tab) {
      registeredIds.add(id);
      LunaSettings.SettingsCreator.addDouble(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, minimum, maximum, tab);
    }

    private void radio(
        String id,
        String name,
        String description,
        String defaultValue,
        String options,
        String tab) {
      registeredIds.add(id);
      LunaSettings.SettingsCreator.addRadio(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, options, tab);
    }

    private Set<String> registeredIds() {
      return java.util.Collections.unmodifiableSet(registeredIds);
    }

    private void refresh() {
      LunaSettings.SettingsCreator.refresh(LunaSettingsBridge.MOD_ID);
    }
  }
}
