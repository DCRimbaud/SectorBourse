/*
 * 职责：向可选的 LunaLib 注册精简玩家设置，只暴露通用显示偏好、交易默认值和诊断开关。
 * 输入/输出：无显式输入；向 LunaLib 写入稳定字段并刷新 Mod 设置页。
 * 边界：市场模型、估值、风险阈值、订单内部参数、公司显示名覆盖、测试和兼容字段不进入玩家面板；
 * 开发者模式只进入独立诊断页，并明确用于详细日志与只读训练数据。
 * 失败语义：LunaLib 缺失、版本不兼容或注册失败时只记录日志，JSON 后备配置继续工作。
 * 线程/生命周期：LunaLib 按 (modId, fieldId) 幂等保存字段，因此注册入口不保留进程级注册标志；
 * 重复应用加载会更新同一组字段而不会累积条目。
 * 最近修改：2027-01-02。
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
      TerminalLocalization localization = TerminalLocalization.load();
      Texts text = new Texts(localization);
      String general = text.tab("sxb.settings.tab.general", "General", "通用");
      String trading = text.tab("sxb.settings.tab.trading", "Trading", "交易");
      String diagnostics = text.tab("sxb.settings.tab.diagnostics", "Diagnostics", "诊断");

      api.header(
          "sxb_header_general", text.value("sxb.settings.tab.general", "General", "通用"), general);
      api.text(
          "sxb_text_general_scope",
          text.value(
              "sxb.settings.general.scope",
              "Scope: mid-campaign adjustable. Reopen the terminal after changing display options.",
              "作用域：中途可改。修改显示选项后重开终端生效。"),
          general);
      api.text(
          "sxb_text_apply",
          text.value(
              "sxb.settings.general.apply_note",
              "Display changes apply when reopening the terminal. Trading defaults apply to new tickets.",
              "显示设置重开终端生效；交易默认值对新票据生效。"),
          general);
      api.radio(
          "sxb_directionColorConvention",
          text.value("sxb.settings.direction.label", "Direction colors", "涨跌配色"),
          text.value(
              "sxb.settings.direction.description",
              "Chinese uses red up and green down. International uses green up and red down.",
              "中国模式红涨绿跌；国际模式绿涨红跌。"),
          LunaSettingsChoiceLabelsV1.label(localization, "sxb_directionColorConvention", "chinese"),
          LunaSettingsChoiceLabelsV1.options(localization, "sxb_directionColorConvention"),
          general);
      api.radio(
          "sxb_themeMode",
          text.value("sxb.settings.theme.label", "Terminal theme", "终端外观"),
          text.value(
              "sxb.settings.theme.description",
              "Dark uses charcoal panels with blue action buttons. Light uses white panels with"
                  + " dark-blue action buttons. Reopen the terminal to apply.",
              "深色使用炭黑面板和蓝色操作按钮；浅色使用白色面板和深蓝操作按钮。重开交易终端生效。"),
          LunaSettingsChoiceLabelsV1.label(
              localization, "sxb_themeMode", TerminalThemeModeV1.DEFAULT.id()),
          LunaSettingsChoiceLabelsV1.options(localization, "sxb_themeMode"),
          general);
      api.radio(
          "sxb_playerFactionColorPreset",
          text.value("sxb.settings.player_color.label", "Player faction company color", "玩家势力公司颜色"),
          text.value(
              "sxb.settings.player_color.description",
              "Color used for company names owned by the player faction. Reopen the terminal to apply.",
              "玩家势力所属公司名的文字颜色；重开交易终端生效。"),
          LunaSettingsChoiceLabelsV1.label(
              localization,
              "sxb_playerFactionColorPreset",
              PlayerFactionColorPresetV1.DEFAULT.id()),
          LunaSettingsChoiceLabelsV1.options(localization, "sxb_playerFactionColorPreset"),
          general);
      api.bool(
          "sxb_abbreviateLargeAmounts",
          text.value("sxb.settings.abbreviate.label", "Abbreviate credits", "缩写信用点"),
          text.value(
              "sxb.settings.abbreviate.description",
              "Use K M B T suffixes for large credit amounts.",
              "大额信用点使用 K M B T 后缀。"),
          true,
          general);
      api.radio(
          "sxb_initialWorkspace",
          text.value("sxb.settings.initial_workspace.label", "Opening workspace", "初始工作区"),
          text.value(
              "sxb.settings.initial_workspace.description",
              "Workspace opened by default.",
              "默认打开的工作区。"),
          LunaSettingsChoiceLabelsV1.label(localization, "sxb_initialWorkspace", "instrument"),
          LunaSettingsChoiceLabelsV1.options(localization, "sxb_initialWorkspace"),
          general);
      api.bool(
          "sxb_reduceMotion",
          text.value("sxb.settings.reduce_motion.label", "Reduce motion", "减少动态效果"),
          text.value(
              "sxb.settings.reduce_motion.description",
              "Skip the opening title crossfade and show the full terminal immediately.",
              "跳过入场标题交叉过渡，直接显示完整交易终端。"),
          false,
          general);
      api.bool(
          "sxb_showParticipantAttribution",
          text.value("sxb.settings.participants.label", "Market participants", "市场参与者"),
          text.value(
              "sxb.settings.participants.description",
              "Show NPC pressure, public drivers and competition evidence in detail views.",
              "在详情中显示 NPC 压力、公开驱动和竞争证据。"),
          true,
          general);
      api.bool(
          "sxb_showEconomyPreview",
          text.value("sxb.settings.economy.label", "Economy details", "经济详情"),
          text.value(
              "sxb.settings.economy.description",
              "Show campaign economy context in company details.",
              "在公司详情中显示战役经济背景。"),
          true,
          general);
      api.header(
          "sxb_header_trading",
          text.value("sxb.settings.trading.header", "Trading defaults", "交易默认值"),
          trading);
      api.text(
          "sxb_text_trading_scope",
          text.value(
              "sxb.settings.trading.scope",
              "Scope: mid-campaign adjustable. Reopen the terminal to apply. Leverage cap, "
                  + "switches and defaults affect new tickets only; existing orders and positions "
                  + "keep their original terms.",
              "作用域：中途可改，重开终端生效。最大杠杆、开关和默认值仅影响新建票据；" + "已有订单和持仓保留原条款。"),
          trading);
      api.integer(
          "sxb_walletDepositCredits",
          text.value("sxb.settings.deposit.label", "Quick deposit", "快捷存入"),
          text.value(
              "sxb.settings.deposit.description",
              "Amount used by the standard deposit action.",
              "标准存入动作使用的金额。"),
          1000,
          1,
          1_000_000_000,
          trading);
      api.integer(
          "sxb_walletWithdrawalCredits",
          text.value("sxb.settings.withdrawal.label", "Quick withdrawal", "快捷提取"),
          text.value(
              "sxb.settings.withdrawal.description",
              "Amount used by the standard withdrawal action.",
              "标准提取动作使用的金额。"),
          1000,
          1,
          1_000_000_000,
          trading);
      api.integer(
          "sxb_primaryOrderQuantity",
          text.value("sxb.settings.primary_quantity.label", "Primary quantity", "主数量"),
          text.value(
              "sxb.settings.primary_quantity.description",
              "First quick-order quantity.",
              "第一个快捷订单数量。"),
          100,
          1,
          1_000_000_000,
          trading);
      api.integer(
          "sxb_secondaryOrderQuantity",
          text.value("sxb.settings.secondary_quantity.label", "Secondary quantity", "次数量"),
          text.value(
              "sxb.settings.secondary_quantity.description",
              "Second quick-order quantity.",
              "第二个快捷订单数量。"),
          1000,
          1,
          1_000_000_000,
          trading);
      api.bool(
          "sxb_marginLongEnabled",
          text.value("sxb.settings.margin_long.label", "Margin long", "保证金多头"),
          text.value(
              "sxb.settings.margin_long.description",
              "Allow margin-long buy tickets.",
              "允许保证金多头买入票据。"),
          true,
          trading);
      api.decimal(
          "sxb_maximumLeverage",
          text.value("sxb.settings.max_leverage.label", "Maximum leverage", "最大杠杆"),
          text.value(
              "sxb.settings.max_leverage.description",
              "Player-enabled leverage cap from 1.0x to 10.0x.",
              "玩家可选最大杠杆，范围 1.0x 到 10.0x。"),
          5.0,
          1.0,
          10.0,
          trading);
      api.bool(
          "sxb_shortSellingEnabled",
          text.value("sxb.settings.short_selling.label", "Short selling", "股票做空"),
          text.value(
              "sxb.settings.short_selling.description",
              "Allow new borrow-backed short positions. Existing shorts can always be covered.",
              "允许新的借券空头；已有空头始终可以回补。"),
          true,
          trading);
      api.radio(
          "sxb_defaultTimeInForce",
          text.value("sxb.settings.time_in_force.label", "Default duration", "默认有效期"),
          text.value(
              "sxb.settings.time_in_force.description", "Default ticket duration.", "票据默认有效期。"),
          LunaSettingsChoiceLabelsV1.label(localization, "sxb_defaultTimeInForce", "GTC"),
          LunaSettingsChoiceLabelsV1.options(localization, "sxb_defaultTimeInForce"),
          trading);
      api.decimal(
          "sxb_stopLossPercent",
          text.value("sxb.settings.stop_distance.label", "Stop distance", "止损距离"),
          text.value(
              "sxb.settings.stop_distance.description",
              "Trigger distance below the current bid.",
              "相对当前买价的止损距离。"),
          5.0,
          0.0,
          100.0,
          trading);
      api.decimal(
          "sxb_stopProtectionPercent",
          text.value("sxb.settings.stop_protection.label", "Stop protection", "止损保护"),
          text.value(
              "sxb.settings.stop_protection.description",
              "Worst allowed distance after trigger.",
              "触发后允许的最差保护距离。"),
          5.0,
          0.0,
          100.0,
          trading);

      api.header(
          "sxb_header_diagnostics",
          text.value("sxb.settings.tab.diagnostics", "Diagnostics", "诊断"),
          diagnostics);
      api.text(
          "sxb_text_diagnostics_scope",
          text.value(
              "sxb.settings.diagnostics.scope",
              "Scope: mid-campaign adjustable. Reopen the terminal to apply. Changes do not "
                  + "rewrite saved campaign data.",
              "作用域：中途可改，重开终端生效。修改不会改写已保存的战役数据。"),
          diagnostics);
      api.bool(
          "sxb_showDiagnosticsWorkspace",
          text.value(
              "sxb.settings.diagnostics.show_workspace.label",
              "Show diagnostics workspace",
              "显示诊断工作区"),
          text.value(
              "sxb.settings.diagnostics.show_workspace.description",
              "Show the developer-facing diagnostics workspace in workstation navigation.",
              "在交易工作台导航中显示面向开发者的诊断工作区。"),
          true,
          diagnostics);
      api.bool(
          "sxb_uiLoggingEnabled",
          text.value("sxb.settings.diagnostics.ui_logging.label", "UI runtime logging", "界面运行日志"),
          text.value(
              "sxb.settings.diagnostics.ui_logging.description",
              "Write bounded UI runtime diagnostics for troubleshooting.",
              "写入有上限的界面运行诊断日志，便于排查问题。"),
          true,
          diagnostics);
      api.bool(
          "sxb_uiLoggingDetailed",
          text.value(
              "sxb.settings.diagnostics.detailed_logging.label", "Detailed UI logging", "详细界面日志"),
          text.value(
              "sxb.settings.diagnostics.detailed_logging.description",
              "Include detailed UI state transitions; keep off during normal play.",
              "记录详细的界面状态变化；正常游玩时建议关闭。"),
          false,
          diagnostics);
      api.bool(
          "sxb_developerMode",
          text.value(
              "sxb.settings.diagnostics.developer_mode.label", "Developer diagnostics", "开发者诊断"),
          text.value(
              "sxb.settings.diagnostics.developer_mode.description",
              "Enable detailed runtime logs and fuller failure stacks.",
              "启用详细运行日志和更完整的异常堆栈。"),
          false,
          diagnostics);
      api.bool(
          "sxb_marketDatasetRecordingEnabled",
          text.value(
              "sxb.settings.diagnostics.record_dataset.label",
              "Record training datasets",
              "记录训练数据"),
          text.value(
              "sxb.settings.diagnostics.record_dataset.description",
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
    private final TerminalLocalization localization;
    private final boolean chinese;

    private Texts(TerminalLocalization localization) {
      this.localization = localization;
      this.chinese = localization.requestedLocale().startsWith("zh");
    }

    private String value(String key, String english, String simplifiedChinese) {
      return localization.text(key, chinese ? simplifiedChinese : english);
    }

    private String tab(String key, String english, String simplifiedChinese) {
      return value(key, english, simplifiedChinese);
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
