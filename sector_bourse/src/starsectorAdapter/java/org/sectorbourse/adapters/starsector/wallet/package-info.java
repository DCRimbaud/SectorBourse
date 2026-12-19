/*
 * 职责：承载 Starsector 主线程钱包观察、精确写入和玩家额度设置。
 * 边界：钱包 saga 与账本拥有持久化/补偿权威，适配器不得先改钱包后落意图或重复执行动作。
 */
/**
 * 游戏主线程上的 Starsector 钱包适配层。
 *
 * <p>{@link org.sectorbourse.adapters.starsector.wallet.StarsectorWalletPort} 通过公共 API 观察玩家舰队，
 * 并以整信用点和 action-id 幂等方式移动资金；持久化意图和账本交易仍由钱包 saga 与核心应用组合负责。
 */
package org.sectorbourse.adapters.starsector.wallet;
