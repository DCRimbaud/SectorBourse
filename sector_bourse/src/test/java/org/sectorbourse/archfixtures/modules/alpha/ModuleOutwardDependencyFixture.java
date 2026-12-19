/*
 * 职责：提供故意从模块层依赖 UI 的架构负例夹具。
 * 边界：只用于反向依赖门禁，不得被生产代码引用。
 */
package org.sectorbourse.archfixtures.modules.alpha;

import org.sectorbourse.ui.WorkspaceId;

/** 故意依赖 UI 标识的测试能力夹具。 */
public final class ModuleOutwardDependencyFixture {
  /** 创建负例对象。 */
  public ModuleOutwardDependencyFixture() {}

  WorkspaceId uiWorkspace() {
    return WorkspaceId.MARKETS;
  }
}
