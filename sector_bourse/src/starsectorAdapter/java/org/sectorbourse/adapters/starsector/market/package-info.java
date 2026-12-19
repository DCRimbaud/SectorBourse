/*
 * 职责：在主线程把战役时钟推进到已提交市场 tick，并构建下一日交易包。
 * 边界：所有游戏 API 读取受主线程约束，缺失 lane、过期 tick 或不可解释经济输入必须失败闭合。
 */
/** 在游戏主线程运行、带有限 tick 追赶上限的 Starsector 战役时钟桥。 */
package org.sectorbourse.adapters.starsector.market;
