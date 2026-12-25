/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：MarginCapacityEntryStatusV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：MarginCapacityEntryStatusV1
 *
 * 职责：
 *   标识影子保证金容量条目的活动或终态生命周期。状态名称直接进入规范哈希和持久化 JSON，
 *   因此不得重命名既有枚举值。
 *
 * 边界与不变量：
 *   该枚举不计算金额，也不判断状态是否合法；状态、金额和 nullable 字段耦合由 Rust journal 边界校验。
 *
 * 最近修改：2026-12-07 20:39:37 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

/** 影子保证金容量条目的稳定生命周期。 */
public enum MarginCapacityEntryStatusV1 {
  /** 容量仍被一个活动预占持有。 */
  HELD,

  /** 预占未消费任何容量并已全部释放。 */
  RELEASED,

  /** 预占消费了部分或全部容量，剩余部分已释放。 */
  CONSUMED
}
