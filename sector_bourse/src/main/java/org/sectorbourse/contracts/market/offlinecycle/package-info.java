/**
 * 不可变的 Stage 2B 离线市场契约值与确定性规范编码。
 *
 * <p>本包目前包含基础枚举、fixture 来源、身份投影、 tick 策略、完整的 day-open/tick/day-close 输入、日汇总、不可变命令、开盘
 * 上下文、提交头、回执、幂等条目与索引、已发布根、候选、 根发布请求与结果、单根仓储端口、原因/状态枚举、DAG 验证结果、命令外层结果、确定性时钟与 tick 策略端口、一个公开的
 * 类型化对象本地哈希验证器，以及一个窄范围的公开派生哈希验证器。它不包含 协调器、仓储实现、DAG 验证器实现、持久化、UI、账本或 游戏运行时行为。
 */
package org.sectorbourse.contracts.market.offlinecycle;
