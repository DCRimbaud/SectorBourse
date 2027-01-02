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
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
import sxb.protocol.SxbMarketAdvanceAdvanceMarketDividendServiceV1T;
import sxb.protocol.SxbMarketAdvanceAdvanceMarketFundServiceV1T;
import sxb.protocol.SxbMarketAdvanceAdvanceMarketPositionV1T;
import sxb.protocol.SxbMarketAdvanceMarketTargetDtoV1T;
import sxb.protocol.SxbOp009ReadViewRequestV1T;
import sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T;
import sxb.protocol.SxbOp114BootstrapHostRuntimeResultV1T;
import sxb.protocol.SxbOp117AdvanceMarketSessionRequestV1T;
import sxb.protocol.SxbOp117AdvanceMarketSessionResultV1T;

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

  @Test
  void ownerObservationWaitsForLeasedWorkerMergeAndThenRestoresOwnerAccess() throws Exception {
    AtomicReference<Thread> ownerThread = new AtomicReference<Thread>();
    AtomicReference<Thread> leaseWorker = new AtomicReference<Thread>();
    AtomicInteger begins = new AtomicInteger();
    AtomicInteger claims = new AtomicInteger();
    AtomicInteger releases = new AtomicInteger();
    LiveRuntimeTypedClientV1.LeaseTransport leaseTransport =
        new LiveRuntimeTypedClientV1.LeaseTransport() {
          @Override
          public long begin(long handleId) {
            assertEquals(HANDLE_ID, handleId);
            assertEquals(ownerThread.get(), Thread.currentThread());
            begins.incrementAndGet();
            return 91L;
          }

          @Override
          public void claim(long handleId, long leaseToken) {
            assertEquals(HANDLE_ID, handleId);
            assertEquals(91L, leaseToken);
            assertNotEquals(ownerThread.get(), Thread.currentThread());
            leaseWorker.set(Thread.currentThread());
            claims.incrementAndGet();
          }

          @Override
          public void release(long handleId, long leaseToken) {
            assertEquals(HANDLE_ID, handleId);
            assertEquals(91L, leaseToken);
            assertEquals(leaseWorker.get(), Thread.currentThread());
            releases.incrementAndGet();
            leaseWorker.set(null);
          }
        };
    LiveRuntimeTypedClientV1.Transport transport =
        (handleId, operation, body, context, diagnosticSessionHandleId) -> {
          if (operation == LiveOperation.BOOTSTRAP_HOST_RUNTIME) {
            return bootstrapResponse(context);
          }
          assertEquals(leaseWorker.get(), Thread.currentThread());
          assertEquals(LiveOperation.ADVANCE_MARKET_SESSION, operation);
          return advanceResponse(context);
        };
    ownerThread.set(Thread.currentThread());
    LiveRuntimeTypedClientV1 client =
        LiveRuntimeTypedClientV1.bootstrap(
            new SxbOp114BootstrapHostRuntimeRequestV1T(), transport, leaseTransport, 0L);
    LiveRuntimeDomainAdapterV1 adapter = LiveRuntimeDomainAdapterV1.fromTypedCore(client);

    AtomicReference<LiveRuntimeDomainAdapterV1> adapterRef =
        new AtomicReference<LiveRuntimeDomainAdapterV1>(adapter);
    AtomicInteger mergeCallbacks = new AtomicInteger();
    AtomicReference<Thread> mergeCallbackThread = new AtomicReference<Thread>();
    AtomicReference<Long> callbackSequence = new AtomicReference<Long>();
    LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<Integer> lease =
        adapter.beginAsyncMarketAdvanceSession(
            value -> {
              mergeCallbacks.incrementAndGet();
              mergeCallbackThread.set(Thread.currentThread());
              callbackSequence.set(adapterRef.get().observation().sequence());
            });
    CountDownLatch workerEntered = new CountDownLatch(1);
    CountDownLatch allowCommit = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<Integer> worker =
          executor.submit(
              () ->
                  lease.executeOnWorker(
                      shadow -> {
                        workerEntered.countDown();
                        try {
                          if (!allowCommit.await(5L, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("test commit was not released");
                          }
                        } catch (InterruptedException interrupted) {
                          Thread.currentThread().interrupt();
                          throw new IllegalStateException(interrupted);
                        }
                        return shadow.advanceMarketSession(tickAdvanceRequest()).applied() ? 1 : 0;
                      }));
      assertTrue(workerEntered.await(5L, TimeUnit.SECONDS));
      Thread releaser =
          new Thread(
              () -> {
                try {
                  Thread.sleep(60L);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                } finally {
                  allowCommit.countDown();
                }
              });
      releaser.start();
      long startedNanos = System.nanoTime();
      LiveRuntimeDomainAdapterV1.ObservationV1 merged = adapter.observation();
      long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
      releaser.join(5_000L);

      assertEquals(2L, merged.sequence());
      assertEquals(2L, adapter.observation().sequence());
      assertEquals(1, worker.get(5L, TimeUnit.SECONDS).intValue());
      assertTrue(waitedMillis >= 30L, "owner entry must wait for the in-flight lease");
      assertEquals(1, begins.get());
      assertEquals(1, claims.get());
      assertEquals(1, releases.get());
      assertEquals(1, mergeCallbacks.get());
      assertEquals(ownerThread.get(), mergeCallbackThread.get());
      assertEquals(Long.valueOf(2L), callbackSequence.get());
    } finally {
      allowCommit.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void failedWorkerClearsPendingLeaseAndAllowsOwnerReadsAndRetry() throws Exception {
    AtomicReference<Thread> leaseWorker = new AtomicReference<Thread>();
    LiveRuntimeTypedClientV1.LeaseTransport leaseTransport =
        new LiveRuntimeTypedClientV1.LeaseTransport() {
          @Override
          public long begin(long handleId) {
            return 17L;
          }

          @Override
          public void claim(long handleId, long leaseToken) {
            leaseWorker.set(Thread.currentThread());
          }

          @Override
          public void release(long handleId, long leaseToken) {
            assertEquals(leaseWorker.get(), Thread.currentThread());
            leaseWorker.set(null);
          }
        };
    LiveRuntimeTypedClientV1 client =
        bootstrapWithLeaseTransport(
            (operation, context) -> envelope(operation, LiveStatus.APPLIED, null, context, true),
            leaseTransport);
    LiveRuntimeDomainAdapterV1 adapter = LiveRuntimeDomainAdapterV1.fromTypedCore(client);
    LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<Void> failed =
        adapter.beginAsyncMarketAdvanceSession();
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      executor
          .submit(
              () ->
                  failed.executeOnWorker(
                      shadow -> {
                        throw new IllegalStateException("worker projection failed");
                      }))
          .get(5L, TimeUnit.SECONDS);
      IllegalStateException failure =
          assertThrows(IllegalStateException.class, adapter::observation);
      assertEquals("worker projection failed", failure.getMessage());
      assertEquals(1L, adapter.observation().sequence());
      assertTrue(leaseWorker.get() == null);

      LiveRuntimeDomainAdapterV1.AsyncMarketAdvanceLeaseV1<Integer> retry =
          adapter.beginAsyncMarketAdvanceSession();
      Future<Integer> retryFuture = executor.submit(() -> retry.executeOnWorker(shadow -> 7));
      assertEquals(Integer.valueOf(7), retryFuture.get(5L, TimeUnit.SECONDS));
      Optional<Integer> outcome = adapter.pollAsyncMarketAdvanceOnOwnerThread(retry);
      assertEquals(Optional.of(Integer.valueOf(7)), outcome);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void ownerWaitDeadlineReturnsFalseInsteadOfBlockingForever() {
    CountDownLatch neverReleased = new CountDownLatch(1);

    assertFalse(LiveRuntimeDomainAdapterV1.awaitUninterruptibly(neverReleased, 20_000_000L));

    neverReleased.countDown();
    assertTrue(LiveRuntimeDomainAdapterV1.awaitUninterruptibly(neverReleased, 20_000_000L));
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

  private static LiveRuntimeTypedClientV1 bootstrapWithLeaseTransport(
      ResponseFactory factory, LiveRuntimeTypedClientV1.LeaseTransport leaseTransport) {
    LiveRuntimeTypedClientV1.Transport transport =
        (handleId, operation, body, context, diagnosticSessionHandleId) -> {
          if (operation == LiveOperation.BOOTSTRAP_HOST_RUNTIME) {
            return bootstrapResponse(context);
          }
          return factory.respond(operation, context);
        };
    return LiveRuntimeTypedClientV1.bootstrap(
        new SxbOp114BootstrapHostRuntimeRequestV1T(), transport, leaseTransport, 0L);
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

  private static SxbOp117AdvanceMarketSessionRequestV1T tickAdvanceRequest() {
    SxbMarketAdvanceMarketTargetDtoV1T target = new SxbMarketAdvanceMarketTargetDtoV1T();
    target.setDayId(1L);
    target.setLocalTick(1L);
    SxbOp117AdvanceMarketSessionRequestV1T request = new SxbOp117AdvanceMarketSessionRequestV1T();
    request.setSchemaVersion(1L);
    request.setRequestId("leased-tick");
    request.setExpectedGeneration("0000000001");
    request.setExpectedSequence(1L);
    request.setTarget(target);
    request.setDayOpenFacts(new sxb.protocol.SxbMarketAdvanceRawDayOpenObservationDtoV1T[0]);
    request.setCompanyDayObservations(
        new sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T[0]);
    return request;
  }

  private static ResponseEnvelopeV1T advanceResponse(LiveRuntimeOperationContextV1 requestContext) {
    SxbMarketAdvanceAdvanceMarketPositionV1T from = new SxbMarketAdvanceAdvanceMarketPositionV1T();
    from.setDayId(1L);
    from.setLocalTick(0L);
    from.setLedgerTick(0L);
    SxbMarketAdvanceAdvanceMarketPositionV1T to = new SxbMarketAdvanceAdvanceMarketPositionV1T();
    to.setDayId(1L);
    to.setLocalTick(1L);
    to.setLedgerTick(0L);
    SxbMarketAdvanceAdvanceMarketFundServiceV1T fund =
        new SxbMarketAdvanceAdvanceMarketFundServiceV1T();
    SxbMarketAdvanceAdvanceMarketDividendServiceV1T dividend =
        new SxbMarketAdvanceAdvanceMarketDividendServiceV1T();
    SxbOp117AdvanceMarketSessionResultV1T result = new SxbOp117AdvanceMarketSessionResultV1T();
    result.setRequestId("leased-tick");
    result.setFrom(from);
    result.setTo(to);
    result.setTicks(new sxb.protocol.SxbMarketAdvanceAdvanceMarketTickV1T[0]);
    result.setClosedDays(new long[0]);
    result.setOpenedDays(new sxb.protocol.SxbMarketAdvanceAdvanceMarketOpenDayV1T[0]);
    result.setCompanyDays(new sxb.protocol.SxbMarketAdvanceAdvanceMarketCompanyDayV1T[0]);
    result.setFundService(fund);
    result.setDividendService(dividend);
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.ADVANCE_MARKET_SESSION,
            LiveStatus.APPLIED,
            responseContextWire(requestContext, "SUCCESS"),
            result);
    response.setHasHandleId(true);
    response.setHandleId(HANDLE_ID);
    ObservationV1T next = observation(2L);
    next.setTick(1L);
    next.setStateHash("fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210");
    response.setObservation(next);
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
    return observation(1L);
  }

  private static ObservationV1T observation(long sequence) {
    ObservationV1T observation = new ObservationV1T();
    observation.setSequence(sequence);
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
