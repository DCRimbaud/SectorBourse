/**
 * 基于注入 String/Object map 的通用持久化适配器。
 *
 * <p>本包不依赖游戏 API。外层适配器提供唯一物理 map 与 owner-thread 策略；canonical generation、
 * root-last、回读、回滚和写锁行为仍由共享持久化状态机负责。
 */
package org.sectorbourse.adapters.persistence;
