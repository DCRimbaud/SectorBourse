/*
 * 职责：定义公司研究页五个稳定页签标识和本地化标题键。
 * 边界：不保存选中状态、筛选、滚动位置、页面数据或命令；适配器负责交互状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 公司研究页的稳定内容分层。 */
public enum CompanyResearchSectionV1 {
  OVERVIEW("overview", "sxb.ui.company.tab.overview"),
  OPERATIONS_ASSETS("operations_assets", "sxb.ui.company.tab.operations_assets"),
  FINANCIALS("financials", "sxb.ui.company.tab.financials"),
  OWNERSHIP("ownership", "sxb.ui.company.tab.ownership"),
  NEWS("news", "sxb.ui.company.tab.news");

  private final String id;
  private final String labelKey;

  CompanyResearchSectionV1(String id, String labelKey) {
    this.id = id;
    this.labelKey = UiResourceKey.require(labelKey);
  }

  public String id() {
    return id;
  }

  public String labelKey() {
    return labelKey;
  }

  /** 返回固定页签顺序。 */
  public static List<CompanyResearchSectionV1> ordered() {
    return Collections.unmodifiableList(Arrays.asList(values()));
  }

  /** 返回稳定索引。 */
  public int index() {
    return ordinal();
  }

  /** 从稳定页签索引恢复 section。 */
  public static CompanyResearchSectionV1 fromIndex(int index) {
    CompanyResearchSectionV1[] values = values();
    if (index < 0 || index >= values.length) {
      throw new IllegalArgumentException("company research tab index is outside range");
    }
    return values[index];
  }
}
