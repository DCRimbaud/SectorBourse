/*
 * 职责：把异常类型链映射给 ABI140 typed 请求，并返回原生生成的紧凑诊断文本与去重指纹。
 * 边界：不读取异常消息或堆栈，不规范化输入，不计算截断或指纹。
 * 失败语义：原生传输失败或响应非规范立即抛出，由调用点决定是否记录兜底日志。
 * 线程与生命周期：只以固定 5 槽临时数组收集当前调用内的异常类型节点，最多读取 4 条 cause 边。
 */
package org.sectorbourse.diagnostics;

import sxb.protocol.SxbDiagnosticReportFailureChainRequestV1T;
import sxb.protocol.SxbDiagnosticReportRequestV1KindV1;
import sxb.protocol.SxbOp140ResolveDiagnosticsRequestV1T;

/** 紧凑失败诊断文本与去重指纹的稳定入口。 */
public final class CompactFailureDiagnosticV1 {
  public static final int MAX_FORMAT_CHARS = 96;

  private static final int MAX_FAILURE_TYPE_NODES = 5;

  private CompactFailureDiagnosticV1() {}

  public static String format(String code, String context, Throwable failure) {
    return invokeFailure(code, context, failure).text();
  }

  public static String fingerprint(String code, String context, Throwable failure) {
    return invokeFailure(code, context, failure).fingerprint();
  }

  private static DiagnosticCommandV1.FailureDiagnosticV1 invokeFailure(
      String code, String context, Throwable failure) {
    SxbOp140ResolveDiagnosticsRequestV1T request = new SxbOp140ResolveDiagnosticsRequestV1T();
    request.setTag(SxbDiagnosticReportRequestV1KindV1.FormatFailure);
    request.setSchemaVersion(DiagnosticReportV1.SCHEMA_VERSION);
    request.setHasCode(true);
    request.setCodeIsNull(code == null);
    if (code != null) {
      request.setCode(code);
    }
    request.setHasContext(true);
    request.setContextIsNull(context == null);
    if (context != null) {
      request.setContext(context);
    }
    request.setHasFailure(true);
    request.setFailureIsNull(failure == null);
    if (failure != null) {
      request.setFailure(failureRequest(failure));
    }
    return DiagnosticCommandV1.invokeNative(request).requireResolvedFailure();
  }

  private static SxbDiagnosticReportFailureChainRequestV1T failureRequest(Throwable failure) {
    Throwable[] trail = new Throwable[MAX_FAILURE_TYPE_NODES];
    trail[0] = failure;
    int nodeCount = 1;
    int cycleStart = -1;
    while (nodeCount < MAX_FAILURE_TYPE_NODES) {
      Throwable current = trail[nodeCount - 1];
      Throwable cause = current.getCause();
      if (cause == current || cause == null) {
        break;
      }
      int prior = -1;
      for (int index = 0; index < nodeCount; index++) {
        if (trail[index] == cause) {
          prior = index;
          break;
        }
      }
      if (prior >= 0) {
        cycleStart = prior;
        break;
      }
      trail[nodeCount] = cause;
      nodeCount++;
    }
    String[] types = new String[nodeCount];
    for (int index = 0; index < nodeCount; index++) {
      types[index] = trail[index].getClass().getName();
    }
    SxbDiagnosticReportFailureChainRequestV1T output =
        new SxbDiagnosticReportFailureChainRequestV1T();
    output.setTypes(types);
    output.setHasCycleStart(true);
    output.setCycleStartIsNull(cycleStart < 0);
    if (cycleStart >= 0) {
      output.setCycleStart(cycleStart);
    }
    return output;
  }
}
