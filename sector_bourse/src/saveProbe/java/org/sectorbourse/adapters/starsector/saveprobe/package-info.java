/*
 * 职责：承载可选 Java 17 Save API 探针，只在提供游戏 API JAR 时编译。
 * 边界：源码集不进入发布 JAR 或 Java 8 核心；包存在不等于真实 Save 原子性已经验证。
 */
/**
 * 可选的 Java 17 Save API 探针沙箱。
 *
 * <p>只有通过 {@code -PstarsectorApiJar} 或 {@code STARSECTOR_API_JAR} 提供 {@code starfarer.api.jar}
 * 时才编译。源码集被排除在发布 JAR 和 Java 8 核心类路径之外；包存在 不代表多键 Save 原子性或真实运行行为已经验证。
 */
package org.sectorbourse.adapters.starsector.saveprobe;
