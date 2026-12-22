/*
 * 文件职责：在共享 native 传输边界向 live 请求注入 operationContext 和可选会话诊断句柄。
 * 边界与不变量：只附加顶层协议字段，不改写业务载荷；无诊断句柄的旧 request JSON 保持原字段。
 * 失败语义：非严格对象、重复上下文/诊断键或非法上下文立即拒绝，不让畸形请求跨 JNI。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;

/** live runtime 请求上下文协议与线程观测边界。 */
final class LiveOperationProtocolV1 {
  private static final ThreadLocal<LiveRuntimeOperationContextV1> CURRENT =
      new ThreadLocal<LiveRuntimeOperationContextV1>();

  private LiveOperationProtocolV1() {}

  static void setCurrent(LiveRuntimeOperationContextV1 context) {
    CURRENT.set(Objects.requireNonNull(context, "context"));
  }

  static void clearCurrent() {
    CURRENT.remove();
  }

  static LiveRuntimeOperationContextV1 current() {
    return CURRENT.get();
  }

  static String attachContext(String requestJson, LiveRuntimeOperationContextV1 context) {
    return attachContext(requestJson, context, 0L);
  }

  static String attachContext(
      String requestJson, LiveRuntimeOperationContextV1 context, long diagnosticSessionHandleId) {
    Objects.requireNonNull(context, "context");
    if (diagnosticSessionHandleId < 0L) {
      throw new IllegalArgumentException("diagnosticSessionHandleId must be non-negative");
    }
    if (requestJson == null || requestJson.length() < 2) {
      throw new IllegalArgumentException("live request must be a JSON object");
    }
    if (requestJson.charAt(0) != '{' || requestJson.charAt(requestJson.length() - 1) != '}') {
      throw new IllegalArgumentException("live request must be a strict JSON object");
    }
    if (requestJson.contains("\"operationContext\"")) {
      throw new IllegalArgumentException("live request already carries operationContext");
    }
    if (diagnosticSessionHandleId > 0L && requestJson.contains("\"diagnosticSessionHandleId\"")) {
      throw new IllegalArgumentException("live request already carries diagnosticSessionHandleId");
    }
    String member =
        "\"operationContext\":"
            + contextJson(context)
            + (diagnosticSessionHandleId > 0L
                ? ",\"diagnosticSessionHandleId\":" + diagnosticSessionHandleId
                : "");
    if (requestJson.equals("{}")) {
      return "{" + member + "}";
    }
    return requestJson.substring(0, requestJson.length() - 1) + "," + member + "}";
  }

  static String restoreCommittedSnapshotRequest(
      String singleKeySnapshot, LiveRuntimeOperationContextV1 context) {
    return restoreCommittedSnapshotRequest(singleKeySnapshot, context, 0L);
  }

  static String restoreCommittedSnapshotRequest(
      String singleKeySnapshot,
      LiveRuntimeOperationContextV1 context,
      long diagnosticSessionHandleId) {
    Objects.requireNonNull(singleKeySnapshot, "singleKeySnapshot");
    if (diagnosticSessionHandleId < 0L) {
      throw new IllegalArgumentException("diagnosticSessionHandleId must be non-negative");
    }
    return "{\"singleKeySnapshot\":"
        + LiveRuntimeClientV1.JsonWrite.write(singleKeySnapshot)
        + ",\"operationContext\":"
        + contextJson(context)
        + (diagnosticSessionHandleId > 0L
            ? ",\"diagnosticSessionHandleId\":" + diagnosticSessionHandleId
            : "")
        + "}";
  }

  static String contextJson(LiveRuntimeOperationContextV1 context) {
    StringBuilder output = new StringBuilder(320);
    output
        .append("{\"schemaVersion\":1,\"origin\":")
        .append(LiveRuntimeClientV1.JsonWrite.write(context.origin().name()))
        .append(",\"operationId\":")
        .append(LiveRuntimeClientV1.JsonWrite.write(context.operationId()))
        .append(",\"attemptNumber\":")
        .append(context.attemptNumber())
        .append(",\"attemptId\":")
        .append(LiveRuntimeClientV1.JsonWrite.write(context.attemptId()))
        .append('}');
    return output.toString();
  }
}
