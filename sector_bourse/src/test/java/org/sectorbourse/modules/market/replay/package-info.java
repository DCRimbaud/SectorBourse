/*
 * 职责：测试确定性的无人市场重播。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 */
/** 测试确定性的无人市场重播。 */
package org.sectorbourse.modules.market.replay;
