/*
 * 测试职责：验证诊断报告只暴露状态和长度，不泄露原始状态载荷。
 * 失败不变量：域正文、账户 ID 或未声明字段不得进入报告。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.PersistenceBudgetStatusV1;

class DiagnosticReportV1Test {
  @Test
  void diagnosticBudgetMatchesDefaultPersistenceLimit() {
    assertEquals(
        PersistenceBudgetStatusV1.DEFAULT_MAX_TOTAL_JAVA_CHARS,
        DiagnosticReportV1.SAVE_BUDGET_JAVA_CHARS);
  }

  @Test
  void reportContainsLengthsButNotRawDomainPayload() {
    Map<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    parts.put(GenerationDomain.MARKET, "{\"secret\":\"market-payload\"}");
    parts.put(GenerationDomain.ACCOUNTS, "{\"secret\":\"account-payload\"}");
    LoadOutcome load =
        new LoadOutcome(
            LoadStatus.READ_ONLY_PREVIOUS, null, null, parts, "recovery-secret", "SXB-TEST");

    String report = DiagnosticReportV1.render(DiagnosticCommandV1.DUMP, null, load);

    assertTrue(report.contains("command=dump"));
    assertTrue(report.contains("domain.market.java_chars=27"));
    assertTrue(report.contains("domain.accounts.java_chars=28"));
    assertTrue(report.contains("save_total_java_chars=55"));
    assertTrue(report.contains("save_warning_java_chars=3200000"));
    assertTrue(report.contains("save_headroom_java_chars=3999945"));
    assertTrue(report.contains("save_budget_status=NORMAL"));
    assertTrue(report.contains("recovery_present=true"));
    assertFalse(report.contains("market-payload"));
    assertFalse(report.contains("account-payload"));
    assertFalse(report.contains("recovery-secret"));
  }
}
