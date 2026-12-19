/*
 * 职责：DAG 离线市场模块的完整性和成分测试。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 */
/** DAG 离线市场模块的完整性和成分测试。 */
package org.sectorbourse.modules.market.offlinecycle;
