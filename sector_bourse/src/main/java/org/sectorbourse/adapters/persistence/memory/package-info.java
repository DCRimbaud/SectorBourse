/**
 * canonical offline 持久化端口的可丢弃内存实现。
 *
 * <p>适配器只使用调用方提供的 {@code Map<String,String>}，按 generation key、可选 recovery、 root 的顺序写入，并两次校验稳定 root
 * 回读；绝不访问文件系统或 Starsector。它不包含静态可变 状态、反射、线程池或第二业务状态源。
 */
package org.sectorbourse.adapters.persistence.memory;
