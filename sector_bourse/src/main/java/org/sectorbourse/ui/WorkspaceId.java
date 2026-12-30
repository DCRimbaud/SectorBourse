/*
 * 职责：定义一级工作区稳定 ID、标签键、空状态键和固定导航顺序。
 * 边界：工作区标识只控制 UI 导航，不代表产品能力授权或持久化状态。
 */
package org.sectorbourse.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** 交易终端信息架构中的稳定一级工作区。 */
public enum WorkspaceId {
  /** 市场与账户总览。 */
  OVERVIEW("overview", "sxb.ui.nav.overview", "sxb.ui.state.empty.overview"),
  /** 可搜索的市场目录。 */
  MARKETS("markets", "sxb.ui.nav.markets", "sxb.ui.state.empty.markets"),
  /** 当前品种报价与图表工作区。 */
  INSTRUMENT("instrument", "sxb.ui.nav.instrument", "sxb.ui.state.empty.instrument"),
  /** 订单与成交工作区。 */
  ORDERS("orders", "sxb.ui.nav.orders", "sxb.ui.state.empty.orders"),
  /** 账户与持仓工作区。 */
  ACCOUNT("account", "sxb.ui.nav.account", "sxb.ui.state.empty.account"),
  /** 公司与研究工作区。 */
  COMPANY_RESEARCH(
      "company_research", "sxb.ui.nav.company_research", "sxb.ui.state.empty.company_research"),
  /** 独立观景台；通过真实 Campaign 场景呈现，不占用业务页面的剩余空间。 */
  PORTHOLE("porthole", "sxb.ui.nav.porthole", "sxb.ui.state.empty.porthole"),
  /** 只读诊断工作区。 */
  DIAGNOSTICS("diagnostics", "sxb.ui.nav.diagnostics", "sxb.ui.state.empty.diagnostics");

  private final String id;
  private final String labelKey;
  private final String emptyStateKey;

  WorkspaceId(String id, String labelKey, String emptyStateKey) {
    this.id = id;
    this.labelKey = UiResourceKey.require(labelKey);
    this.emptyStateKey = UiResourceKey.require(emptyStateKey);
  }

  public String id() {
    return id;
  }

  public String labelKey() {
    return labelKey;
  }

  public String emptyStateKey() {
    return emptyStateKey;
  }

  /** 返回固定的键盘导航顺序。 */
  public static List<WorkspaceId> navigationOrder() {
    return Collections.unmodifiableList(Arrays.asList(values()));
  }

  /** 解析稳定工作区标识；未知标识返回空，大小写不敏感。 */
  public static Optional<WorkspaceId> fromId(String id) {
    Objects.requireNonNull(id, "id");
    String normalized = id.trim().toLowerCase(Locale.ROOT);
    for (WorkspaceId workspace : values()) {
      if (workspace.id.equals(normalized)) {
        return Optional.of(workspace);
      }
    }
    return Optional.empty();
  }

  /** 将历史总览别名折叠到交易页；其余工作区保持不变。 */
  public static WorkspaceId canonicalForNavigation(WorkspaceId workspace) {
    Objects.requireNonNull(workspace, "workspace");
    return workspace == OVERVIEW ? INSTRUMENT : workspace;
  }
}
