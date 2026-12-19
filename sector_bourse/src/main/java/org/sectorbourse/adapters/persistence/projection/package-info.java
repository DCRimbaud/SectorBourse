/**
 * 面向游戏持有持久化 map 的纯 Java 8 String/Object 投影辅助。
 *
 * <p>投影类不强制转换值，只暴露实时 String-only 命名空间视图，且绝不写配置的旧 key 或外部 key。 它们不执行 I/O、不依赖游戏 API，也不宣称物理多键原子性。
 */
package org.sectorbourse.adapters.persistence.projection;
