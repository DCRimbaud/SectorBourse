/*
 * 职责：把单 key 持久化原始状态映射为 ABI140 typed 请求，并返回原生渲染的只读诊断报告。
 * 边界：不拼接报告行、不推导持久化状态、不读取旧多域正文、正式存档或第三方数据。
 * 失败语义：空命令立即拒绝；原生传输未绑定、响应损坏或协议失败均显式抛出。
 * 线程与生命周期：只构造单次不可变值型请求，不缓存报告、句柄或持久化状态。
 */
package org.sectorbourse.diagnostics;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import sxb.protocol.SxbDiagnosticReportPersistenceRequestV1T;
import sxb.protocol.SxbDiagnosticReportRequestV1KindV1;
import sxb.protocol.SxbOp140ResolveDiagnosticsRequestV1T;

/** 由原生单源生成的确定性诊断文本报告入口。 */
public final class DiagnosticReportV1 {
  public static final int SCHEMA_VERSION = 1;

  private DiagnosticReportV1() {}

  public static String render(DiagnosticCommandV1 command, PersistenceStatusSummaryV1 persistence) {
    Objects.requireNonNull(command, "command");
    SxbOp140ResolveDiagnosticsRequestV1T request = new SxbOp140ResolveDiagnosticsRequestV1T();
    request.setTag(SxbDiagnosticReportRequestV1KindV1.RenderReport);
    request.setSchemaVersion(SCHEMA_VERSION);
    request.setCommand(command.name());
    request.setHasPersistence(true);
    request.setPersistenceIsNull(persistence == null);
    if (persistence != null) {
      SxbDiagnosticReportPersistenceRequestV1T value =
          new SxbDiagnosticReportPersistenceRequestV1T();
      value.setBound(persistence.bound());
      value.setWriteAllowed(persistence.writeAllowed());
      value.setSaveEvent(persistence.saveEvent().name());
      value.setHasDiagnosticCode(true);
      value.setDiagnosticCodeIsNull(!persistence.diagnosticCode().isPresent());
      if (persistence.diagnosticCode().isPresent()) {
        value.setDiagnosticCode(persistence.diagnosticCode().get());
      }
      request.setPersistence(value);
    }
    return DiagnosticCommandV1.invokeNative(request).requireResolvedText();
  }
}
