/*
 * 职责：向终端提供最新、UI 安全的持久化状态摘要。
 * 边界：不暴露存档 map、文件句柄、重试控制或写操作。
 */
package org.sectorbourse.adapters.starsector.ui;

import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

/** 提供最新 UI 安全持久化状态，不暴露实时游戏状态句柄。 */
@FunctionalInterface
public interface PersistenceStatusProvider {
  /** 读取最新不可变持久化摘要。 */
  PersistenceStatusSummaryV1 read();
}
