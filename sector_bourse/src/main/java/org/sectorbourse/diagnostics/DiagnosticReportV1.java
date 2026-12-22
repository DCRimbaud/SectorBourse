/*
 * 职责：把单 key 持久化原始状态投影为 ABI140 请求，并返回原生渲染的只读诊断报告。
 * 边界：不拼接报告行、不推导持久化状态、不读取旧多域正文、正式存档或第三方数据。
 * 失败语义：空命令立即拒绝；原生传输未绑定、响应损坏或协议失败均显式抛出，不以空文本冒充成功。
 * 线程与生命周期：只构造单次不可变值型请求，不缓存报告、句柄或持久化状态。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.diagnostics;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;

/** 由原生单源生成的确定性诊断文本报告入口。 */
public final class DiagnosticReportV1 {
  /** 与原生单 key 持久化摘要报告协议一致的版本号。 */
  public static final int SCHEMA_VERSION = 1;

  private DiagnosticReportV1() {}

  /**
   * 生成一份仅包含当前持久化摘要的报告。
   *
   * @param command 已解析的稳定诊断命令
   * @param persistence 可空持久化摘要；缺失时由原生渲染显式不可用状态
   * @return 原生渲染的完整报告文本
   */
  public static String render(DiagnosticCommandV1 command, PersistenceStatusSummaryV1 persistence) {
    Objects.requireNonNull(command, "command");
    String request =
        "{\"schemaVersion\":"
            + SCHEMA_VERSION
            + ",\"operation\":\"RENDER_REPORT\",\"command\":"
            + DiagnosticCommandV1.encodeJsonString(command.name())
            + ",\"persistence\":"
            + persistenceJson(persistence)
            + "}";
    return DiagnosticCommandV1.invokeNative(request).requireResolvedText();
  }

  private static String persistenceJson(PersistenceStatusSummaryV1 persistence) {
    if (persistence == null) {
      return "null";
    }
    return "{"
        + "\"bound\":"
        + persistence.bound()
        + ",\"writeAllowed\":"
        + persistence.writeAllowed()
        + ",\"saveEvent\":"
        + DiagnosticCommandV1.encodeJsonString(persistence.saveEvent().name())
        + ",\"diagnosticCode\":"
        + DiagnosticCommandV1.encodeJsonString(persistence.diagnosticCode().orElse(null))
        + "}";
  }
}
