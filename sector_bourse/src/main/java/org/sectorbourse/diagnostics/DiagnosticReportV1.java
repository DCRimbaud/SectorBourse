/*
 * 职责：从只读持久化观察生成稳定、脱敏的行式诊断报告。
 * 边界：只输出状态、代数、域长度和错误码，不复制业务载荷、正式存档或第三方数据。
 * 失败语义：空命令拒绝；不可用状态仍生成明确报告，不以空白冒充成功。
 */
package org.sectorbourse.diagnostics;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.PersistenceBudgetStatusV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

/** 确定性诊断文本报告。 */
public final class DiagnosticReportV1 {
  public static final int SCHEMA_VERSION = 1;
  public static final long SAVE_BUDGET_JAVA_CHARS =
      PersistenceBudgetStatusV1.DEFAULT_MAX_TOTAL_JAVA_CHARS;

  private DiagnosticReportV1() {}

  /** 生成一份不包含原始域文本和账本明细的报告。 */
  public static String render(
      DiagnosticCommandV1 command, PersistenceStatusSummaryV1 persistence, LoadOutcome load) {
    Objects.requireNonNull(command, "command");
    StringBuilder report =
        new StringBuilder(512)
            .append("schema_version=")
            .append(SCHEMA_VERSION)
            .append('\n')
            .append("command=")
            .append(command.id())
            .append('\n');
    appendPersistence(report, persistence);
    if (load == null) {
      report.append("load_status=UNAVAILABLE\n");
      return report.toString();
    }
    report.append("load_status=").append(load.status().name()).append('\n');
    report.append("write_allowed=").append(load.writeAllowed()).append('\n');
    report.append("diagnostic_code=").append(load.diagnosticCode().orElse("")).append('\n');
    report.append("recovery_present=").append(load.recoveryText().isPresent()).append('\n');
    report
        .append("save_attempt_present=")
        .append(load.saveAttemptRecoveryRecord().isPresent())
        .append('\n');
    Optional<String> generation =
        load.selectedGeneration().map(value -> value.generationId().value());
    report.append("selected_generation=").append(generation.orElse("")).append('\n');
    long totalJavaChars = 0L;
    for (GenerationDomain domain : GenerationDomain.values()) {
      String text = load.selectedPartTexts().get(domain);
      report.append("domain.").append(domain.keySuffix()).append(".present=");
      report.append(text != null).append('\n');
      if (text != null) {
        totalJavaChars += text.length();
        report
            .append("domain.")
            .append(domain.keySuffix())
            .append(".java_chars=")
            .append(text.length())
            .append('\n');
        report
            .append("domain.")
            .append(domain.keySuffix())
            .append(".utf8_bytes=")
            .append(text.getBytes(StandardCharsets.UTF_8).length)
            .append('\n');
      }
    }
    long budgetPermille =
        totalJavaChars >= Long.MAX_VALUE / 1_000L
            ? Long.MAX_VALUE
            : totalJavaChars * 1_000L / SAVE_BUDGET_JAVA_CHARS;
    report.append("save_total_java_chars=").append(totalJavaChars).append('\n');
    report.append("save_budget_java_chars=").append(SAVE_BUDGET_JAVA_CHARS).append('\n');
    report
        .append("save_warning_java_chars=")
        .append(SAVE_BUDGET_JAVA_CHARS - SAVE_BUDGET_JAVA_CHARS / 5L)
        .append('\n');
    report
        .append("save_headroom_java_chars=")
        .append(Math.max(0L, SAVE_BUDGET_JAVA_CHARS - totalJavaChars))
        .append('\n');
    report.append("save_budget_permille=").append(budgetPermille).append('\n');
    report
        .append("save_budget_status=")
        .append(PersistenceBudgetStatusV1.classify(totalJavaChars, SAVE_BUDGET_JAVA_CHARS).name())
        .append('\n');
    return report.toString();
  }

  private static void appendPersistence(
      StringBuilder report, PersistenceStatusSummaryV1 persistence) {
    if (persistence == null) {
      report.append("persistence_status=UNAVAILABLE\n");
      return;
    }
    report.append("persistence_status=").append(persistence.statusCode()).append('\n');
    report.append("persistence_bound=").append(persistence.bound()).append('\n');
    report.append("persistence_write_allowed=").append(persistence.writeAllowed()).append('\n');
    report.append("persistence_save_event=").append(persistence.saveEvent().name()).append('\n');
    report
        .append("persistence_diagnostic=")
        .append(persistence.diagnosticCode().orElse(""))
        .append('\n');
  }
}
