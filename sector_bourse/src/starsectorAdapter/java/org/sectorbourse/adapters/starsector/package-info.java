/*
 * 职责：承载 Starsector Java 17 适配层的生命周期组合、战役观察和只读设置读取。
 * 边界：本 source set 不进入 Java 8 核心 JAR；游戏对象只在战役主线程访问。
 */
/**
 * Starsector 战役 API 的 Java 17 适配层。
 *
 * <p>该包使用独立 source set，不进入 Java 8 核心 JAR。适配器只在游戏主线程读取战役对象，转换为项目自有的 不可变快照，并把所有与 UI 无关的决策交给核心模块。
 */
package org.sectorbourse.adapters.starsector;
