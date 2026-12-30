/*
 * 职责：定义公司研究页五个稳定页签标识和本地化标题键。
 * 边界：不保存选中状态、筛选、滚动位置、页面数据或命令；适配器负责交互状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.ui;

import java.util.List;

/** 公司研究页的稳定内容分层。 */
public enum CompanyResearchSectionV1 implements UiLocalizedTabV1 {
  OVERVIEW("overview", "sxb.ui.company.tab.overview", "Overview"),
  OPERATIONS_ASSETS(
      "operations_assets", "sxb.ui.company.tab.operations_assets", "Operations & assets"),
  FINANCIALS("financials", "sxb.ui.company.tab.financials", "Financials"),
  OWNERSHIP("ownership", "sxb.ui.company.tab.ownership", "Ownership & equity"),
  NEWS("news", "sxb.ui.company.tab.news", "News");

  private static final UiLocalizedTabSetV1<CompanyResearchSectionV1> TABS =
      UiLocalizedTabSetV1.of(values());

  private final String id;
  private final String labelKey;
  private final String fallbackLabel;

  CompanyResearchSectionV1(String id, String labelKey, String fallbackLabel) {
    this.id = id;
    this.labelKey = UiResourceKey.require(labelKey);
    this.fallbackLabel = fallbackLabel;
  }

  @Override
  public String id() {
    return id;
  }

  @Override
  public String labelKey() {
    return labelKey;
  }

  @Override
  public String fallbackLabel() {
    return fallbackLabel;
  }

  /** 返回固定页签顺序。 */
  public static List<CompanyResearchSectionV1> ordered() {
    return TABS.tabs();
  }

  /** 返回稳定索引。 */
  public int index() {
    return TABS.selectedIndex(this);
  }

  /** 从稳定页签索引恢复 section。 */
  public static CompanyResearchSectionV1 fromIndex(int index) {
    List<CompanyResearchSectionV1> sections = TABS.tabs();
    if (index < 0 || index >= sections.size()) {
      throw new IllegalArgumentException("company research tab index is outside range");
    }
    return sections.get(index);
  }

  /** 返回公司研究页签的共享描述集合，Presenter 用它解析标题和当前索引。 */
  public static UiLocalizedTabSetV1<CompanyResearchSectionV1> tabSet() {
    return TABS;
  }
}
