/*
 * 职责：标记 nativeui 包为 Starsector 原生呈现适配边界。
 * 边界：不得直接读取领域状态、持久化内部或遗留对话框实现。
 */
/**
 * `ui-native` 概念边界的 Starsector 原生 UI 适配包。
 *
 * <p>{@code native} 是 Java 关键字，因此合法包名使用 {@code nativeui}。本包只负责呈现，不得直接读取领域状态或持久化内部。
 */
package org.sectorbourse.ui.nativeui;
