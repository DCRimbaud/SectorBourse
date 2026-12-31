/*
 * 职责：为生产证据场景与离线预览构造公司目录人工迁移的共享 Content。
 * 数据流：调用方提供迁移状态、本地化函数与动作路由出口；本类只输出不可变 TradingFormContentV1。
 * 不变量：READY/BLOCKED/FAILED 三态共享同一动作 ID 与文案契约，不生成伪成功按钮。
 * 边界：不读取存档、目录、会话或实际迁移令牌；动作回调只转交调用方提供的路由 ID。
 * 失败语义：状态或回调为空时立即拒绝，避免预览制造不存在的迁移路径。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 公司目录迁移 Modal 的共享三态夹具。 */
public final class CompanyMigrationFixtureContentV1 {
  /** 与生产迁移状态机对应的三种可展示样例。 */
  public enum StateV1 {
    READY,
    BLOCKED,
    FAILED
  }

  private static final String ROUTE_CONFIRM = "sxb.company.migration.confirm";
  private static final String ROUTE_REFRESH = "sxb.company.migration.refresh";
  private static final String ROUTE_CLOSE = "sxb.company.migration.close";

  private final Function<String, String> localizer;
  private final Consumer<String> actionSink;

  private CompanyMigrationFixtureContentV1(
      Function<String, String> localizer, Consumer<String> actionSink) {
    this.localizer = Objects.requireNonNull(localizer, "localizer");
    this.actionSink = Objects.requireNonNull(actionSink, "actionSink");
  }

  /**
   * 返回指定状态的迁移 Modal 内容。
   *
   * <p>状态只改变说明、计数和按钮可用性，按钮控制 ID 始终使用生产契约 {@code company-migration-*}；点击时通过 {@code actionSink}
   * 转发到真实路由，预览侧可注入无副作用出口。
   */
  public static TradingFormContentV1 content(
      StateV1 state, Function<String, String> localizer, Consumer<String> actionSink) {
    return new CompanyMigrationFixtureContentV1(localizer, actionSink).content(state);
  }

  /** 生产证据场景默认使用简体中文与 READY 状态。 */
  public static TradingFormContentV1 content(Consumer<String> actionSink) {
    return content(StateV1.READY, value -> value, actionSink);
  }

  private TradingFormContentV1 content(StateV1 requestedState) {
    StateV1 state = Objects.requireNonNull(requestedState, "state");
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            t("公司身份迁移")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            t("核对后才会写入新存档代次；现金、持仓、订单和历史目标身份按同一映射保留。")));
    if (state == StateV1.READY) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.ACCENT,
              t("可确认迁移")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              t("旧公司身份可映射到可移植目录身份；确认前交易与保存保持不可用。")));
      addCounts(blocks, 0);
      addTargets(blocks);
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              button(
                  "company-migration-confirm",
                  t("确认迁移"),
                  true,
                  true,
                  TradingFormContentV1.ToneV1.ACCENT,
                  ROUTE_CONFIRM),
              button(
                  "company-migration-cancel",
                  t("稍后处理"),
                  true,
                  false,
                  TradingFormContentV1.ToneV1.TEXT,
                  ROUTE_CLOSE)));
    } else if (state == StateV1.BLOCKED) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.WARNING,
              t("公司目录缺少条目")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.WARNING,
              t("未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。")));
      addCounts(blocks, 3);
      addTargets(blocks);
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              button(
                  "company-migration-confirm",
                  t("确认迁移"),
                  false,
                  false,
                  TradingFormContentV1.ToneV1.TEXT,
                  ROUTE_CONFIRM),
              button(
                  "company-migration-refresh",
                  t("重新检查"),
                  true,
                  false,
                  TradingFormContentV1.ToneV1.INFO,
                  ROUTE_REFRESH),
              button(
                  "company-migration-close",
                  t("关闭"),
                  true,
                  false,
                  TradingFormContentV1.ToneV1.TEXT,
                  ROUTE_CLOSE)));
    } else {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.WARNING,
              t("迁移未确认")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.WARNING,
              t("保存契约未确认，本次迁移未发布；旧代次保持不变。请重新检查或读档后重试。")));
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              button(
                  "company-migration-refresh",
                  t("重新检查"),
                  true,
                  false,
                  TradingFormContentV1.ToneV1.INFO,
                  ROUTE_REFRESH),
              button(
                  "company-migration-close",
                  t("关闭"),
                  true,
                  false,
                  TradingFormContentV1.ToneV1.TEXT,
                  ROUTE_CLOSE)));
    }
    return new TradingFormContentV1(blocks);
  }

  private void addCounts(List<TradingFormContentV1.BlockV1> blocks, int missing) {
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            t("待迁移公司 12    已可移植 228    独立市场不变 4    缺少目录条目 " + missing)));
  }

  private void addTargets(List<TradingFormContentV1.BlockV1> blocks) {
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, t("目标公司")));
    // 先拼完整目标串，再交给高亮视图拆分，避免翻译后的公司名被拆成无法翻译的碎片。
    String corvin = t("科尔文材料集团");
    String aurelian = t("奥雷利安工业集团");
    String halden = t("哈尔登民生集团");
    boolean localized = !"科尔文材料集团".equals(corvin);
    String targetText =
        localized
            ? corvin + " (CMG) · " + aurelian + " (AIG) · " + halden + " (HPG) · +9 more"
            : "科尔文材料集团 (CMG) · 奥雷利安工业集团 (AIG) · 哈尔登民生集团 (HPG) · 另有 9";
    blocks.add(
        TradingFormContentV1.highlightedText(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            targetText,
            new UiTextHighlightV1(corvin, PlayerFactionColorPresetV1.PURPLE.displayArgb()),
            new UiTextHighlightV1(aurelian, PlayerFactionColorPresetV1.CYAN.displayArgb()),
            new UiTextHighlightV1(halden, PlayerFactionColorPresetV1.BLUE.displayArgb())));
  }

  private TradingFormContentV1.CellV1 button(
      String controlId,
      String label,
      boolean enabled,
      boolean selected,
      TradingFormContentV1.ToneV1 tone,
      String route) {
    return TradingFormContentV1.buttonCell(
        new TradingFormContentV1.ActionV1(
            controlId, label, enabled, selected, tone, () -> actionSink.accept(route)),
        1f,
        120);
  }

  private String t(String value) {
    String localized = localizer.apply(value);
    return localized == null || localized.isEmpty() ? value : localized;
  }
}
