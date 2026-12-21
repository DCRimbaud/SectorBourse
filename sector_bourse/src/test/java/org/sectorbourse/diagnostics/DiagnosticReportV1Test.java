/*
 * 测试职责：验证诊断报告只暴露当前单 key 持久化状态，不恢复旧多域预算字段。
 * 失败不变量：旧域正文、总字符预算或未声明字段不得进入报告。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

class DiagnosticReportV1Test {
  @Test
  void reportUsesSingleKeyPersistenceWithoutLegacyBudgetFields() {
    PersistenceStatusSummaryV1 persistence =
        PersistenceStatusSummaryV1.singleKeyBound("0000000007", 42L, true);

    String report = DiagnosticReportV1.render(DiagnosticCommandV1.DUMP, persistence);

    assertTrue(report.contains("command=dump"));
    assertTrue(report.contains("persistence_status=ACTIVE"));
    assertTrue(report.contains("persistence_bound=true"));
    assertTrue(report.contains("persistence_write_allowed=true"));
    assertTrue(report.contains("persistence_save_event=NOT_OBSERVED"));
    assertFalse(report.contains("save_budget_"));
    assertFalse(report.contains("save_total_java_chars"));
    assertFalse(report.contains("domain."));
  }
}
