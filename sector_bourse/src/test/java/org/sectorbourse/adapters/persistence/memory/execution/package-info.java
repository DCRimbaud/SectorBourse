/**
 * 测试职责：覆盖内存 fill-staged 持久化适配器的 staging、幂等、快照和补偿边界。
 *
 * <p>边界：只使用丢弃式内存夹具，不执行真实成交、Save 或游戏平台调用。
 */
package org.sectorbourse.adapters.persistence.memory.execution;
