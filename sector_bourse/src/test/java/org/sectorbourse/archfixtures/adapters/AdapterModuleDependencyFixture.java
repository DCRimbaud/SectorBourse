/*
 * 职责：提供故意依赖具体业务模块的架构负例夹具。
 * 边界：只用于验证依赖方向门禁，任何生产代码不得依赖本类。
 */
package org.sectorbourse.archfixtures.adapters;

import org.sectorbourse.modules.archfixtures.alpha.AlphaFactoryFixture;

/** 故意依赖具体模块的测试适配器夹具。 */
public final class AdapterModuleDependencyFixture {
  /** 创建负例对象。 */
  public AdapterModuleDependencyFixture() {}

  AlphaFactoryFixture concreteModule() {
    return new AlphaFactoryFixture();
  }
}
