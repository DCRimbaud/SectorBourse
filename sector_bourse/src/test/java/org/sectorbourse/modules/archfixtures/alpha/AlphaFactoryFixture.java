/*
 * 职责：公共仅供测试的模块工厂，用于执行包边界组合规则。
 * 边界：Fixture 不进入生产 JAR，提供确定性输入且不得泄漏共享可变状态。
 */
package org.sectorbourse.modules.archfixtures.alpha;

/** 公共仅供测试的模块工厂，用于执行包边界组合规则。 */
public final class AlphaFactoryFixture {
  /** 创建一个名称故意不以 {@code Module} 结尾的装置。 */
  public AlphaFactoryFixture() {}
}
