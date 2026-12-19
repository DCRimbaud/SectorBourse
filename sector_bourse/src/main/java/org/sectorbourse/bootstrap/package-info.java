/**
 * 显式组合根与模块注册支持。
 *
 * <p>Bootstrap 可构造 contracts 与能力模块，但其他包不得依赖 bootstrap 实现类。注册关系必须在 源码中显式可见，不得使用反射、service loading
 * 或可变全局状态。
 */
package org.sectorbourse.bootstrap;
