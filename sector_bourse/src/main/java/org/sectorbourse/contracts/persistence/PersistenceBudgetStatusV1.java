/*
 * 职责：统一单代次 canonical StateStore 的 Java 字符预算、告警和超额状态。
 * 边界：只分类容量，不编码、不删历史、不改变保存结果。
 * 失败语义：负数或零预算拒绝，避免产生无法判定正常状态的容量报告。
 */
package org.sectorbourse.contracts.persistence;

/** 单代次持久化容量状态。 */
public enum PersistenceBudgetStatusV1 {
  NORMAL,
  WARNING,
  EXCEEDED;

  public static final long DEFAULT_MAX_TOTAL_JAVA_CHARS = 4_000_000L;
  public static final long DEFAULT_WARNING_PERMILLE = 800L;

  public static PersistenceBudgetStatusV1 classify(long javaChars, long budgetJavaChars) {
    if (javaChars < 0L || budgetJavaChars <= 0L) {
      throw new IllegalArgumentException("capacity values must be non-negative and positive");
    }
    if (javaChars > budgetJavaChars) {
      return EXCEEDED;
    }
    long warningThreshold = budgetJavaChars - budgetJavaChars / 5L;
    return javaChars >= warningThreshold ? WARNING : NORMAL;
  }
}
