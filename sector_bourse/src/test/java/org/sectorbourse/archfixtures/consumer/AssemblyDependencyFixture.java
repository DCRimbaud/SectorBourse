/*
 * 职责：提供故意构造具体模块组合类型的架构负例夹具。
 * 边界：只用于验证装配层依赖规则，不承载业务行为或运行路径。
 */
package org.sectorbourse.archfixtures.consumer;

import org.sectorbourse.modules.archfixtures.alpha.AlphaFactoryFixture;

/** 故意构造具体模块组合类型的测试消费者夹具。 */
public final class AssemblyDependencyFixture {
  /** 创建负例对象。 */
  public AssemblyDependencyFixture() {}

  AlphaFactoryFixture factory() {
    return new AlphaFactoryFixture();
  }
}
