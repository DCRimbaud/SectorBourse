/*
 * 职责：向可选的 LunaLib 注册精简玩家设置，只暴露交互偏好、交易默认值和少量性能取舍。
 * 输入/输出：无显式输入；向 LunaLib 写入稳定字段并刷新 Mod 设置页。
 * 边界：市场模型、估值、风险阈值、订单内部参数、测试和兼容字段不进入玩家面板；
 * 开发者模式只进入性能页，并明确标注开销。
 * 失败语义：LunaLib 缺失、版本不兼容或注册失败时只记录日志，JSON 后备配置继续工作。
 * 线程/生命周期：只在应用加载主线程注册一次。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.settings;

import com.fs.starfarer.api.Global;
import lunalib.lunaSettings.LunaSettings;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.ui.TerminalLocalization;

/** 精简后的 LunaLib 玩家设置。 */
public final class LunaSettingsRegistrar {
  private static final Logger LOG = Global.getLogger(LunaSettingsRegistrar.class);
  private static volatile boolean registered;

  private LunaSettingsRegistrar() {}

  /** 在当前进程首次调用时注册玩家设置。 */
  public static synchronized void register() {
    if (registered || !isLunaEnabled()) {
      return;
    }
    LunaSettingsForeignEntryGuardV1.removeForeignEntries();
    LunaApi api = new LunaApi();
    try {
      boolean chinese = TerminalLocalization.load().requestedLocale().startsWith("zh");
      Texts text = new Texts(chinese);
      String general = text.tab("General", "通用");
      String companyNames = text.tab("Company names", "公司命名");
      String trading = text.tab("Trading", "交易");
      String performance = text.tab("Performance", "性能");
      String campaignStart = text.tab("New campaign only", "仅新开局");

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
          "sxb_language",
          text.value("Language", "语言"),
          text.value("Auto follows the detected game localization.", "自动跟随检测到的游戏本地化。"),
          text.value("Auto", "自动"),
          text.value("English,简体中文,Auto", "English,简体中文,自动"),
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
              "Overview,Markets,Instrument,Orders,Account,Company research,Diagnostics",
              "总览,市场,行情,订单,账户,公司研究,诊断"),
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
      api.bool(
          "sxb_developerMode",
          text.value("Developer diagnostics", "开发者诊断"),
          text.value(
              "Enable detailed logs and write read-only market datasets to common "
                  + "for offline training. This is heavier; use normal mode for play.",
              "启用详细日志，并把只读市场训练数据写入 common；开销更高，正常游玩请关闭。"),
          false,
          performance);
      api.integer(
          "sxb_visibleMarketLimit",
          text.value("Market rows", "市场行数"),
          text.value("Maximum market rows available to the terminal.", "终端市场行最大数量。"),
          8,
          4,
          64,
          general);

      api.header("sxb_header_company_names", text.value("Company names", "公司命名"), companyNames);
      api.text(
          "sxb_text_company_names_scope",
          text.value(
              "Scope: mid-campaign adjustable. Reopen the terminal to apply. These names change "
                  + "display text only; saved company identities, orders and holdings stay intact. "
                  + "Leave a field blank to use the catalog default.",
              "作用域：中途可改，重开终端生效。这里只修改显示名，不改公司身份、订单或持仓；" + "留空则使用目录默认名。"),
          companyNames);
      api.string(
          "sxb_companyNamePlayerCivil",
          text.value("Player civil company", "玩家势力民生公司"),
          text.value("Display name for the player faction civil company.", "玩家势力民生类公司的显示名。"),
          "",
          companyNames);
      api.string(
          "sxb_companyNamePlayerResources",
          text.value("Player resources company", "玩家势力资源公司"),
          text.value("Display name for the player faction resources company.", "玩家势力资源类公司的显示名。"),
          "",
          companyNames);
      api.string(
          "sxb_companyNamePlayerIndustry",
          text.value("Player industrial company", "玩家势力工业公司"),
          text.value("Display name for the player faction industrial company.", "玩家势力工业类公司的显示名。"),
          "",
          companyNames);
      api.string(
          "sxb_companyNamePlayerMedicalResearch",
          text.value("Player medical company", "玩家势力医疗公司"),
          text.value("Display name for the player faction medical company.", "玩家势力医疗类公司的显示名。"),
          "",
          companyNames);
      api.string(
          "sxb_companyNamePlayerFrontier",
          text.value("Player frontier company", "玩家势力新业公司"),
          text.value("Display name for the player faction frontier company.", "玩家势力新业类公司的显示名。"),
          "",
          companyNames);
      api.string(
          "sxb_companyDisplayNameOverridesZh",
          text.value("Chinese display-name overrides", "中文公司显示名覆盖"),
          text.value(
              "Any company can be renamed at any time after reopening the terminal. Use "
                  + "name:current Chinese name=new Chinese name entries separated by semicolons; "
                  + "stable company IDs are also accepted for advanced compatibility. Only display "
                  + "text changes.",
              "所有公司都可在重开终端后改名。格式为“name:当前中文名=新中文名”，多项用分号分隔；" + "也兼容高级稳定公司编号。只改变显示文字，不改存档公司身份。"),
          "",
          companyNames);
      api.string(
          "sxb_companyDisplayNameOverridesEn",
          text.value("English display-name overrides", "英文公司显示名覆盖"),
          text.value(
              "Same as above using the current English display name; semicolon-separated.",
              "规则同中文覆盖，使用当前英文显示名，多项用分号分隔。"),
          "",
          companyNames);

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
          text.value("Player-enabled leverage cap from 1.0x to 5.0x.", "玩家可选最大杠杆，范围 1.0x 到 5.0x。"),
          2.0,
          1.0,
          5.0,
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

      api.header("sxb_header_performance", text.value("Performance", "性能"), performance);
      api.text(
          "sxb_text_performance_scope",
          text.value(
              "Scope: mid-campaign adjustable. Reopen the terminal to apply. Changes do not "
                  + "rewrite saved campaign data.",
              "作用域：中途可改，重开终端生效。修改不会改写已保存的战役数据。"),
          performance);
      api.integer(
          "sxb_maximumCatchUpTicksPerFrame",
          text.value("Catch-up limit", "单帧追赶"),
          text.value(
              "Maximum market ticks caught up in one frame. Lower values avoid frame spikes.",
              "单帧最多追赶的市场 tick；较低值可减少瞬时掉帧。"),
          4,
          1,
          16,
          performance);
      api.header(
          "sxb_header_campaign_start",
          text.value("Campaign-start settings (fixed per save)", "仅新开局配置（每份存档冻结）"),
          campaignStart);
      api.text(
          "sxb_text_campaign_start",
          text.value(
              "Company bootstrap market cap, shares outstanding and fallback price, market "
                  + "cadence, board lot and universe layout, and risk/accounting model contracts "
                  + "are fixed when a campaign is first saved. They are not editable here after "
                  + "the campaign starts. Current-format saves use their own frozen values; older "
                  + "saves adopt the current startup policy once, then freeze it on the next save.",
              "公司开局市值、总股本与回退价，市场节奏、每手股数与市场范围，以及风险与会计模型合约，"
                  + "会在战役首次保存时冻结。战役开始后不在此面板修改；当前格式存档使用自身冻结值，"
                  + "更早的存档首次加载时补齐当前开局策略，并在下次保存时冻结。"),
          campaignStart);
      api.text(
          "sxb_text_internal",
          text.value(
              "Market model, valuation, risk thresholds and order execution values are fixed internally.",
              "市场模型、公司估值、风险阈值和订单执行参数由模组内部固定，不进入玩家配置。"),
          campaignStart);

      api.refresh();
      registered = true;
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
    private void header(String id, String title, String tab) {
      LunaSettings.SettingsCreator.addHeader(LunaSettingsBridge.MOD_ID, id, title, tab);
    }

    private void text(String id, String text, String tab) {
      LunaSettings.SettingsCreator.addText(LunaSettingsBridge.MOD_ID, id, text, tab);
    }

    private void bool(
        String id, String name, String description, boolean defaultValue, String tab) {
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
      LunaSettings.SettingsCreator.addInt(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, minimum, maximum, tab);
    }

    private void string(
        String id, String name, String description, String defaultValue, String tab) {
      LunaSettings.SettingsCreator.addString(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, tab);
    }

    private void decimal(
        String id,
        String name,
        String description,
        double defaultValue,
        double minimum,
        double maximum,
        String tab) {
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
      LunaSettings.SettingsCreator.addRadio(
          LunaSettingsBridge.MOD_ID, id, name, description, defaultValue, options, tab);
    }

    private void refresh() {
      LunaSettings.SettingsCreator.refresh(LunaSettingsBridge.MOD_ID);
    }
  }
}
