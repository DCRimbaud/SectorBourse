/*
 * 测试职责：构造 ABI140 生成 typed 响应，供诊断命令、报告与失败摘要单测使用。
 * 边界：只构造生成 DTO，不解析 JSON、不访问原生库或持久化状态。
 */
package org.sectorbourse.diagnostics;

import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.OperationResultHigh;
import sxb.protocol.OperationResultHighUnion;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp140ResolveDiagnosticsResultV1T;

final class DiagnosticResponseFixturesV1 {
  private DiagnosticResponseFixturesV1() {}

  static ResponseEnvelopeV1T resolvedCommand(String command) {
    return response(LiveStatus.RESOLVED, command, null, null, null, null);
  }

  static ResponseEnvelopeV1T resolvedText(String text) {
    return response(LiveStatus.RESOLVED, null, text, null, null, null);
  }

  static ResponseEnvelopeV1T resolvedFailure(String text, String fingerprint) {
    return response(LiveStatus.RESOLVED, null, text, fingerprint, null, null);
  }

  static ResponseEnvelopeV1T rejected(String diagnosticCode, String errorMessage) {
    return response(LiveStatus.REJECTED, null, null, null, diagnosticCode, errorMessage);
  }

  static ResponseEnvelopeV1T invalidInput(String diagnosticCode) {
    return response(LiveStatus.INVALID_INPUT, null, null, null, diagnosticCode, null);
  }

  static ResponseEnvelopeV1T response(
      int status,
      String command,
      String text,
      String fingerprint,
      String diagnosticCode,
      String errorMessage) {
    SxbOp140ResolveDiagnosticsResultV1T result = new SxbOp140ResolveDiagnosticsResultV1T();
    result.setCommand(command);
    result.setText(text);
    result.setFingerprint(fingerprint);
    result.setErrorMessage(errorMessage);
    OperationResultHighUnion union = new OperationResultHighUnion();
    union.setType(OperationResultHigh.SxbOp140ResolveDiagnosticsResultV1);
    union.setValue(result);
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.RESOLVE_DIAGNOSTICS);
    response.setStatus(status);
    response.setDiagnosticCode(diagnosticCode);
    response.setHighResult(union);
    return response;
  }
}
