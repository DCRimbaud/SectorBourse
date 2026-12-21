/**
 * 单 key committed runtime 的不可变持久化状态契约。
 *
 * <p>该包只保留 generation 标识、文本校验、保存回调事件和 UI 安全状态摘要。旧多域 StateStore、generation、manifest、root envelope 与
 * save-attempt 契约不再属于发布源集。
 */
package org.sectorbourse.contracts.persistence;
