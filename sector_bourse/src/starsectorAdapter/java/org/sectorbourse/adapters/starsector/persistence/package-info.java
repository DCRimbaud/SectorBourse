/**
 * 面向 canonical StateStore 的 Starsector persistent-data 适配器。
 *
 * <p>{@code SectorAPI.getPersistentData()} 是唯一游戏持久化 map。适配器在游戏主线程绑定精确 map 对象，只把 String 值 {@code
 * sector_bourse.*} entry 暴露给现有 String-only StateStore，保留旧 key 与外部 key，并以只读 schema 失败永久阻断不支持的 SXB
 * 值类型。所有调用均为同步 owner-thread 操作，不直接使用 file I/O 或 shell。Starsector 的物理多键刷盘与进程崩溃原子性仍未证明。
 */
package org.sectorbourse.adapters.starsector.persistence;
