/*
 * 职责：声明纯业务规则包，约束领域代码只依赖确定性值和显式端口。
 * 边界：不得依赖游戏、UI、文件、日志、应用编排、适配器或 bootstrap；固定时钟和种子下必须可重放。
 */
/**
 * 不依赖游戏、UI、文件或日志的纯业务规则。
 *
 * <p>领域代码在固定时钟和种子下必须确定；不得依赖应用编排、适配器、bootstrap、Starsector、UI 包、{@code java.io} 或 {@code java.nio}。
 */
package org.sectorbourse.domain;
