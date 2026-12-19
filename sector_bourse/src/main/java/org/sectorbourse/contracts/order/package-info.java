/**
 * Stage 3 现金订单、预约与应用端口契约。
 *
 * <p>该包在不改变 Stage 2 投影的情况下，提供持久化风格的 Stage 3 订单状态与预约。 它仅暴露现金买入/卖出订单、市价/限价/基本止损订单类型、 DAY/GTC
 * 有效期，以及保守的 PARTIAL_CANCEL 剩余量策略。保证金、借贷、卖空、 高级订单、UI、持久化适配器与游戏 API 均不在本契约范围内。
 */
package org.sectorbourse.contracts.order;
