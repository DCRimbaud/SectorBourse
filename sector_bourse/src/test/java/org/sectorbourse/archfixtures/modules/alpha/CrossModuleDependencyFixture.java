/*
 * 职责：提供故意跨兄弟模块依赖的架构负例夹具。
 * 边界：只验证模块隔离门禁，不承载业务行为。
 */
package org.sectorbourse.archfixtures.modules.alpha;

import org.sectorbourse.archfixtures.modules.beta.BetaCapabilityFixture;

/** 故意读取兄弟模块包的测试能力夹具。 */
public final class CrossModuleDependencyFixture {
  /** 创建负例对象。 */
  public CrossModuleDependencyFixture() {}

  BetaCapabilityFixture siblingFactory() {
    return new BetaCapabilityFixture();
  }
}
