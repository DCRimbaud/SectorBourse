/*
 * 职责：提供故意从契约层依赖具体模块的架构负例夹具。
 * 边界：只用于依赖方向门禁，不得进入生产或测试事实源。
 */
package org.sectorbourse.archfixtures.contracts;

import org.sectorbourse.modules.archfixtures.alpha.AlphaFactoryFixture;

/** 故意依赖具体模块的契约层测试夹具。 */
public final class ContractOutwardDependencyFixture {
  /** 创建负例对象。 */
  public ContractOutwardDependencyFixture() {}

  AlphaFactoryFixture concreteModule() {
    return new AlphaFactoryFixture();
  }
}
