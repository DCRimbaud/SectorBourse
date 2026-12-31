/*
 * 职责：承载训练数据采集器的离线探针测试。
 * 边界：只使用临时目录和测试时钟，不接触正式存档。
 * 失败语义：写入、恢复或关闭边界不符预期时直接失败。
 */
/** Starsector 训练数据遥测离线探针测试。 */
package org.sectorbourse.adapters.starsector.telemetry;
