/*
 * 职责：承载交易终端只读 ViewModel、导航、呈现规格和 UI 端口。
 * 边界：不依赖可变领域对象、适配器实现、存档或渲染后端。
 */
/**
 * UI 对外包边界。
 *
 * <p>UI 只消费已提交只读 ViewModel，并通过应用端口提交意图；不得依赖可变领域状态、适配器或 bootstrap 实现。
 */
package org.sectorbourse.ui;
