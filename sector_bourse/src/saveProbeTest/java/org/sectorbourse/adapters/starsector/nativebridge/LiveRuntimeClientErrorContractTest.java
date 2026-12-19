/*
 * 职责：验证 live 响应错误契约的严格解析、拒绝旧残缺 ERROR 包和宿主分类转发。
 * 边界：使用内存 Transport，不加载 native DLL，不启动游戏或修改存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.order.OrderReasonCode;

class LiveRuntimeClientErrorContractTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void parsesRustContractAndExposesDomainMeaningWithoutJavaSwitch() {
    LiveRuntimeClientV1 client =
        client(
            errorResponse(
                "\"severity\":\"ERROR\","
                    + "\"recoverability\":\"RECOVERABLE\","
                    + "\"retryable\":false,"
                    + "\"playerMessageKey\":\"sxb.error.ui.read_failed\","
                    + "\"operationId\":\"sxb-op-test-contract\","
                    + "\"domainReasonCode\":\"INSUFFICIENT_MARGIN\""));
    try {
      LiveRuntimeClientException failure =
          assertThrows(
              LiveRuntimeClientException.class,
              () -> client.readRisk("acct", "stock-risk-retail-2x-v1", 0L));
      assertTrue(failure.isRecoverableCommandFailure());
      assertFalse(failure.retryable());
      assertEquals("ERROR", failure.severity());
      assertEquals("RECOVERABLE", failure.recoverability());
      assertEquals("sxb.error.ui.read_failed", failure.playerMessageKey());
      assertEquals("sxb-op-test-contract", failure.operationId());
      assertEquals(OrderReasonCode.INSUFFICIENT_MARGIN, failure.orderReasonCode().orElseThrow());
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsErrorWithoutContractOrWithContradictoryRecovery() {
    LiveRuntimeClientV1 missing = client(errorResponse(""));
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () -> missing.readRisk("acct", "stock-risk-retail-2x-v1", 0L));
    } finally {
      missing.close();
    }

    LiveRuntimeClientV1 contradictory =
        client(
            errorResponse(
                "\"severity\":\"CRITICAL\","
                    + "\"recoverability\":\"FATAL\","
                    + "\"retryable\":true,"
                    + "\"playerMessageKey\":\"sxb.error.ui.recovery_required\","
                    + "\"operationId\":\"sxb-op-test-invalid\""));
    try {
      assertThrows(
          LiveRuntimeClientException.class,
          () -> contradictory.readRisk("acct", "stock-risk-retail-2x-v1", 0L));
    } finally {
      contradictory.close();
    }
  }

  @Test
  void rejectsErrorContractFieldOnSuccessfulResponse() {
    String invalidInitialized =
        initializedResponse().replaceFirst("}$", ",\"severity\":\"ERROR\"}");
    assertThrows(
        LiveRuntimeClientException.class, () -> client(invalidInitialized, errorResponse("")));
  }

  private static LiveRuntimeClientV1 client(String riskResponse) {
    return client(initializedResponse(), riskResponse);
  }

  private static LiveRuntimeClientV1 client(String initializeResponse, String riskResponse) {
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientErrorContractTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return initializeResponse;
                  }
                  if ("readRisk".equals(name)) {
                    return riskResponse;
                  }
                  if ("close".equals(name)) {
                    return closedResponse();
                  }
                  if ("toString".equals(name)) {
                    return "ErrorContractTransport";
                  }
                  if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == arguments[0]);
                  }
                  throw new UnsupportedOperationException(name);
                });
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static String initializedResponse() {
    return response("INITIALIZED", "null", "null");
  }

  private static String closedResponse() {
    return response("CLOSED", "null", "null");
  }

  private static String errorResponse(String contractFields) {
    String separator = contractFields.isEmpty() ? "" : ",";
    return response("ERROR", "\"SXB-LIVE-INSUFFICIENT-MARGIN\"", "null")
        .replaceFirst("}$", separator + contractFields + "}");
  }

  private static String response(String status, String diagnosticCode, String diagnostic) {
    return "{"
        + "\"status\":\""
        + status
        + "\",\"diagnosticCode\":"
        + diagnosticCode
        + ",\"diagnostic\":"
        + diagnostic
        + ",\"handleId\":1,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":5,\"ledgerTick\":5,\"stateHash\":\""
        + HASH
        + "\",\"result\":null,\"snapshotJson\":null}";
  }
}
