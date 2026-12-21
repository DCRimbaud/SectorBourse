/*
 * 职责：从只读单 key 持久化状态生成稳定、脱敏的行式诊断报告。
 * 边界：只输出持久化状态、保存事件与错误码，不读取旧多域正文、正式存档或第三方数据。
 * 失败语义：空命令拒绝；不可用状态仍生成明确报告，不以空白冒充成功。
 */
package org.sectorbourse.diagnostics;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

/** 确定性诊断文本报告。 */
public final class DiagnosticReportV1 {
  public static final int SCHEMA_VERSION = 1;

  private DiagnosticReportV1() {}

  /** 生成一份只包含当前持久化摘要的诊断报告。 */
  public static String render(DiagnosticCommandV1 command, PersistenceStatusSummaryV1 persistence) {
    Objects.requireNonNull(command, "command");
    StringBuilder report =
        new StringBuilder(256)
            .append("schema_version=")
            .append(SCHEMA_VERSION)
            .append('\n')
            .append("command=")
            .append(command.id())
            .append('\n');
    appendPersistence(report, persistence);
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
