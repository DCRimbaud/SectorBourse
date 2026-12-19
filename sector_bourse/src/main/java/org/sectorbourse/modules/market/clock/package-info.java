/*
 * 职责：从活动时间戳到同步的日内市场报价的纯整数映射。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 */
/** 从活动时间戳到同步的日内市场报价的纯整数映射。 */
package org.sectorbourse.modules.market.clock;
