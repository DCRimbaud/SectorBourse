/**
 * Stage 3 现金交易应用边界。
 *
 * <p>应用服务是 preview、submit、cancel 与逐订单 tick 处理的唯一产品用例入口。它只依赖 contracts， 绝不依赖 UI、adapters、游戏 API、具体
 * modules 或 save state。
 */
package org.sectorbourse.application.trading;
