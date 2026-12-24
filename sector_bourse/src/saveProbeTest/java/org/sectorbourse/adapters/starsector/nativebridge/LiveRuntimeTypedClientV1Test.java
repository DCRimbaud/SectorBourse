/*
 * 测试职责：锁定 typed live 客户端的重试签名、响应 operationContext/incident 校验与错误契约边界。
 * 边界：使用内存 typed transport，不加载 DLL，也不冒充真实 JNI 或游戏进程证据。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import sxb.protocol.ErrorContractV1T;
import sxb.protocol.ErrorRecoverability;
import sxb.protocol.ErrorSeverity;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ObservationV1T;
import sxb.protocol.OperationContextV1T;
import sxb.protocol.OperationOrigin;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp009ReadViewRequestV1T;
import sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T;
import sxb.protocol.SxbOp114BootstrapHostRuntimeResultV1T;

class LiveRuntimeTypedClientV1Test {
  private static final long HANDLE_ID = 7L;

  @Test
  void retryWithoutStableKeyKeepsOperationIdentityAndCarriesResponseIncident() {
    List<LiveRuntimeOperationContextV1> requests = new ArrayList<LiveRuntimeOperationContextV1>();
    LiveRuntimeTypedClientV1.Transport transport =
        (handleId, operation, body, context, diagnosticSessionHandleId) -> {
          if (operation == LiveOperation.BOOTSTRAP_HOST_RUNTIME) {
            return bootstrapResponse(context);
          }
          requests.add(context);
          if (requests.size() == 1) {
            return errorResponse(operation, context, "SXB-LIVE-RETRY", context.operationId());
          }
          return successResponse(operation, context);
        };
    LiveRuntimeTypedClientV1 client =
        LiveRuntimeTypedClientV1.bootstrap(
            new SxbOp114BootstrapHostRuntimeRequestV1T(), transport, 0L);

    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                client.invokeRaw(
                    LiveOperation.READ_VIEW,
                    new SxbOp009ReadViewRequestV1T(),
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    null));

    LiveRuntimeOperationContextV1 first = requests.get(0);
    LiveRuntimeOperationContextV1 expectedResponse = first.forResult("SXB-LIVE-RETRY");
    assertEquals(1L, first.attemptNumber());
    assertTrue(first.incidentId().isEmpty());
    assertEquals(expectedResponse.incidentId(), failure.operationContext().get().incidentId());
    assertTrue(failure.retryable());

    ResponseEnvelopeV1T retried =
        client.invokeRaw(
            LiveOperation.READ_VIEW,
            new SxbOp009ReadViewRequestV1T(),
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            null);
    assertEquals(LiveStatus.APPLIED, retried.getStatus());
    LiveRuntimeOperationContextV1 second = requests.get(1);
    assertEquals(first.operationId(), second.operationId());
    assertEquals(2L, second.attemptNumber());
    assertNotEquals(first.attemptId(), second.attemptId());
  }

  @Test
  void rejectsMissingResponseContextWhenRequestCarriedOne() {
    List<LiveRuntimeOperationContextV1> requests = new ArrayList<LiveRuntimeOperationContextV1>();
    LiveRuntimeTypedClientV1 client =
        bootstrapWithTransport(
            (operation, context) -> {
              requests.add(context);
              ResponseEnvelopeV1T response =
                  envelope(operation, LiveStatus.APPLIED, null, context, false);
              response.setOperationContext(null);
              return response;
            });

    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                client.invokeRaw(
                    LiveOperation.READ_VIEW,
                    new SxbOp009ReadViewRequestV1T(),
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "missing-context"));
    assertEquals("SXB-TYPED-CONTEXT", failure.diagnosticCode());
    assertEquals(requests.get(0).operationId(), failure.operationContext().get().operationId());
  }

  @Test
  void rejectsMismatchedResponseIdentityAndResultIncident() {
    LiveRuntimeTypedClientV1 mismatchedClient =
        bootstrapWithTransport(
            (operation, context) -> {
              LiveRuntimeOperationContextV1 other =
                  LiveRuntimeOperationContextV1.derive(
                      LiveRuntimeOperationContextV1.Origin.OBSERVER, "other-operation");
              return envelope(operation, LiveStatus.APPLIED, null, other, true);
            });
    LiveRuntimeClientException mismatched =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                mismatchedClient.invokeRaw(
                    LiveOperation.READ_VIEW,
                    new SxbOp009ReadViewRequestV1T(),
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "mismatch"));
    assertEquals("SXB-TYPED-CONTEXT", mismatched.diagnosticCode());

    LiveRuntimeTypedClientV1 wrongIncidentClient =
        bootstrapWithTransport(
            (operation, context) -> {
              ResponseEnvelopeV1T response =
                  envelope(operation, LiveStatus.APPLIED, null, context, true);
              response
                  .getOperationContext()
                  .setIncidentId(context.forResult("WRONG-RESULT").incidentId().get());
              return response;
            });
    LiveRuntimeClientException wrongIncident =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                wrongIncidentClient.invokeRaw(
                    LiveOperation.READ_VIEW,
                    new SxbOp009ReadViewRequestV1T(),
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "wrong-incident"));
    assertEquals("SXB-TYPED-CONTEXT", wrongIncident.diagnosticCode());
  }

  @Test
  void rejectsErrorContractWhoseOperationIdDoesNotMatchResponseContext() {
    LiveRuntimeTypedClientV1 client =
        bootstrapWithTransport(
            (operation, context) ->
                errorResponse(operation, context, "SXB-LIVE-RETRY", "sxb-host-mismatch"));

    LiveRuntimeClientException failure =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                client.invokeRaw(
                    LiveOperation.READ_VIEW,
                    new SxbOp009ReadViewRequestV1T(),
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "contract-mismatch"));
    assertEquals("CRITICAL", failure.severity());
    assertEquals("FATAL", failure.recoverability());
    assertFalse(failure.retryable());
    assertEquals("sxb.error.ui.recovery_required", failure.playerMessageKey());
    assertTrue(failure.operationContext().get().incidentId().isPresent());
  }

  private static LiveRuntimeTypedClientV1 bootstrapWithTransport(ResponseFactory factory) {
    LiveRuntimeTypedClientV1.Transport transport =
        (handleId, operation, body, context, diagnosticSessionHandleId) -> {
          if (operation == LiveOperation.BOOTSTRAP_HOST_RUNTIME) {
            return bootstrapResponse(context);
          }
          return factory.respond(operation, context);
        };
    return LiveRuntimeTypedClientV1.bootstrap(
        new SxbOp114BootstrapHostRuntimeRequestV1T(), transport, 0L);
  }

  private static ResponseEnvelopeV1T bootstrapResponse(
      LiveRuntimeOperationContextV1 requestContext) {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.BOOTSTRAP_HOST_RUNTIME,
            LiveStatus.BOOTSTRAPPED,
            responseContextWire(requestContext, "SUCCESS"),
            new SxbOp114BootstrapHostRuntimeResultV1T());
    response.setHasHandleId(true);
    response.setHandleId(HANDLE_ID);
    response.setObservation(observation());
    return response;
  }

  private static ResponseEnvelopeV1T successResponse(
      int operation, LiveRuntimeOperationContextV1 requestContext) {
    return envelope(operation, LiveStatus.APPLIED, null, requestContext, true);
  }

  private static ResponseEnvelopeV1T errorResponse(
      int operation,
      LiveRuntimeOperationContextV1 requestContext,
      String diagnosticCode,
      String contractOperationId) {
    ResponseEnvelopeV1T response =
        envelope(operation, LiveStatus.ERROR, diagnosticCode, requestContext, true);
    response.setDiagnostic("retryable typed failure");
    ErrorContractV1T contract = new ErrorContractV1T();
    contract.setSeverity(ErrorSeverity.ERROR);
    contract.setRecoverability(ErrorRecoverability.RECOVERABLE);
    contract.setRetryable(true);
    contract.setPlayerMessageKey("sxb.error.test.retry");
    contract.setOperationId(contractOperationId);
    response.setErrorContract(contract);
    return response;
  }

  private static ResponseEnvelopeV1T envelope(
      int operation,
      int status,
      String diagnosticCode,
      LiveRuntimeOperationContextV1 contextBase,
      boolean includeContext) {
    String resultCode = diagnosticCode == null ? "SUCCESS" : diagnosticCode;
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(operation);
    response.setStatus(status);
    response.setDiagnosticCode(diagnosticCode);
    response.setHasHandleId(true);
    response.setHandleId(HANDLE_ID);
    response.setObservation(observation());
    if (includeContext) {
      response.setOperationContext(responseContextWire(contextBase, resultCode));
    }
    return response;
  }

  private static OperationContextV1T responseContextWire(
      LiveRuntimeOperationContextV1 requestContext, String resultCode) {
    LiveRuntimeOperationContextV1 responseContext = requestContext.forResult(resultCode);
    OperationContextV1T wire = new OperationContextV1T();
    wire.setSchemaVersion(1L);
    wire.setOrigin(toWireOrigin(responseContext.origin()));
    wire.setOperationId(responseContext.operationId());
    wire.setAttemptNumber(responseContext.attemptNumber());
    wire.setAttemptId(responseContext.attemptId());
    wire.setIncidentId(responseContext.incidentId().get());
    return wire;
  }

  private static ObservationV1T observation() {
    ObservationV1T observation = new ObservationV1T();
    observation.setSequence(1L);
    observation.setGeneration("0000000001");
    observation.setDayId(1L);
    observation.setTick(0L);
    observation.setLedgerTick(0L);
    observation.setStateHash("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
    return observation;
  }

  private static int toWireOrigin(LiveRuntimeOperationContextV1.Origin origin) {
    switch (origin) {
      case LOAD:
        return OperationOrigin.LOAD;
      case UI_CLICK:
        return OperationOrigin.UI_CLICK;
      case TICK:
        return OperationOrigin.TICK;
      case WALLET:
        return OperationOrigin.WALLET;
      case FEE:
        return OperationOrigin.FEE;
      case TIME_RATE_CHANGE:
        return OperationOrigin.TIME_RATE_CHANGE;
      case DIVIDEND:
        return OperationOrigin.DIVIDEND;
      case SETTLEMENT:
        return OperationOrigin.SETTLEMENT;
      case SAVE:
        return OperationOrigin.SAVE;
      case OBSERVER:
        return OperationOrigin.OBSERVER;
      case MONTHLY_REPORT:
        return OperationOrigin.MONTHLY_REPORT;
      case RESTART:
        return OperationOrigin.RESTART;
      default:
        throw new IllegalArgumentException("unsupported origin");
    }
  }

  @FunctionalInterface
  private interface ResponseFactory {
    ResponseEnvelopeV1T respond(int operation, LiveRuntimeOperationContextV1 context);
  }
}
