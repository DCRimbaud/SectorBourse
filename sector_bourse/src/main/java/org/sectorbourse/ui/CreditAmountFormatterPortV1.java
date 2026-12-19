/*
 * 职责：声明由 Rust 统一执行的信用点展示格式化端口。
 * 边界：返回值仅用于显示；审计、tooltip 和写回必须使用 full 方法。
 */
package org.sectorbourse.ui;

/** 信用点定点金额格式化端口。 */
public interface CreditAmountFormatterPortV1 {
  /** 格式化定点金额；启用缩写时附加 K/M/B/T 后缀。 */
  String compact(long minorUnits);

  /** 格式化定点金额并附加 ` cr` 单位。 */
  String compactCredits(long minorUnits);

  /** 返回不做数量级缩写的完整四位小数金额。 */
  String full(long minorUnits);
}
