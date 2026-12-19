/*
 * 职责：承载 Java 17 native bridge 的隔离契约测试，不加载游戏战役或生产存档。
 * 边界：只使用注入 transport、值型 JSON 和 Rust ABI fixture。
 */

/** Java 17 native bridge 契约测试包。 */
package org.sectorbourse.adapters.starsector.nativebridge;
