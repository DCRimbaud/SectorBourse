/**
 * 用于根最后离线状态管理的不可变规范持久化契约。
 *
 * <p>该包拥有 generation 标识、领域规则、manifest、根提交标识、 恢复引用、加载与保存结果，以及唯一的 {@link
 * org.sectorbourse.contracts.persistence.StateStore} 端口。它不定义别名根、扁平化 manifest、第二活动指针、文件系统
 * API、Starsector API 或适配器行为。
 */
package org.sectorbourse.contracts.persistence;
