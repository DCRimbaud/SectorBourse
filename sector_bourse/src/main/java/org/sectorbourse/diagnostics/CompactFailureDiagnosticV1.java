/*
 * 职责：把异常类型链投影给 ABI140，并返回原生生成的紧凑诊断文本与去重指纹。
 * 边界：不读取异常消息或堆栈、不规范化输入、不计算截断或指纹；只遍历 JVM 异常类型链并严格投影结果。
 * 失败语义：空指针异常对象按可空边界编码；原生传输失败或响应非规范立即抛出，由调用点决定是否记录兜底日志。
 * 线程与生命周期：只以固定 5 槽临时数组收集当前调用内的异常类型节点，最多读取 4 条 cause 边，
 * 不缓存 Throwable、类型链或诊断文本。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.diagnostics;

/** 紧凑失败诊断文本与去重指纹的稳定入口。 */
public final class CompactFailureDiagnosticV1 {
  /** 对外保留的紧凑记录长度预算；最终编码与截断规则由原生单源决定。 */
  public static final int MAX_FORMAT_CHARS = 96;

  private static final int MAX_FAILURE_TYPE_NODES = 5;

  private CompactFailureDiagnosticV1() {}

  /**
   * 返回由原生单源生成的短诊断文本。
   *
   * @param code 可空调用点错误码
   * @param context 可空阶段或操作码
   * @param failure 可空异常
   * @return 单行预编码诊断文本
   */
  public static String format(String code, String context, Throwable failure) {
    return invokeFailure(code, context, failure).text();
  }

  /**
   * 返回由原生单源生成的稳定去重指纹。
   *
   * @param code 可空调用点错误码
   * @param context 可空阶段或操作码
   * @param failure 可空异常
   * @return 8 位小写十六进制指纹
   */
  public static String fingerprint(String code, String context, Throwable failure) {
    return invokeFailure(code, context, failure).fingerprint();
  }

  private static DiagnosticCommandV1.FailureDiagnosticV1 invokeFailure(
      String code, String context, Throwable failure) {
    String request =
        "{"
            + "\"schemaVersion\":"
            + DiagnosticReportV1.SCHEMA_VERSION
            + ",\"operation\":\"FORMAT_FAILURE\",\"code\":"
            + DiagnosticCommandV1.encodeJsonString(code)
            + ",\"context\":"
            + DiagnosticCommandV1.encodeJsonString(context)
            + ",\"failure\":"
            + failureJson(failure)
            + "}";
    return DiagnosticCommandV1.invokeNative(request).requireResolvedFailure();
  }

  private static String failureJson(Throwable failure) {
    if (failure == null) {
      return "null";
    }
    Throwable[] trail = new Throwable[MAX_FAILURE_TYPE_NODES];
    trail[0] = failure;
    int nodeCount = 1;
    int cycleStart = -1;
    while (nodeCount < MAX_FAILURE_TYPE_NODES) {
      Throwable current = trail[nodeCount - 1];
      Throwable cause = current.getCause();
      if (cause == current) {
        break;
      }
      if (cause == null) {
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
    StringBuilder encodedTypes = new StringBuilder(192);
    encodedTypes.append('[');
    for (int index = 0; index < nodeCount; index++) {
      if (index > 0) {
        encodedTypes.append(',');
      }
      encodedTypes.append(
          DiagnosticCommandV1.encodeJsonString(trail[index].getClass().getName()));
    }
    encodedTypes.append(']');
    return "{"
        + "\"types\":"
        + encodedTypes
        + ",\"cycleStart\":"
        + (cycleStart < 0 ? "null" : Integer.toString(cycleStart))
        + "}";
  }
}
