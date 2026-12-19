/*
 * 职责：模拟一个可被兄弟模块包错误引用的独立测试能力。
 * 边界：无状态、无副作用，只服务架构依赖测试。
 */
package org.sectorbourse.archfixtures.modules.beta;

/** 用于模拟独立能力模块的测试目标。 */
public final class BetaCapabilityFixture {
  /** 创建无状态、无副作用的夹具对象。 */
  public BetaCapabilityFixture() {}
}
