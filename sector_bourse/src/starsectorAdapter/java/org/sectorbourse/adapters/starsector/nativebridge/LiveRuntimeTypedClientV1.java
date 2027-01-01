/*
 * 职责：通过生成 typed FlatBuffers DTO 调用协议分派，并维护 owner-thread handle、观察与上下文。
 * 边界：不解析 JSON、不遍历字符串键、不猜测业务字段；响应只使用生成 union 类型。
 * 失败语义：JNI、握手、错误契约、handle 绑定或错误状态均 fail-closed，不静默回退旧边界。
 * 线程与租约：常规客户端严格限定 owner 线程；只有市场日切可由 owner 签发一次性租约，
 * 让 worker 影子在 pending 栅栏保护下完成同一 handle 的提交，随后归还原 owner。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.sectorbourse.contracts.persistence.GenerationId;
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

/** typed FlatBuffers 小帧/分片的生产 Java 客户端核心。 */
final class LiveRuntimeTypedClientV1 implements AutoCloseable {
  private static final int MAX_STATUS = LiveStatus.ADAPTED_DEGRADED;
  private static final ThreadLocal<ExplicitContextScopeV1> EXPLICIT_CONTEXT =
      new ThreadLocal<ExplicitContextScopeV1>();

  @FunctionalInterface
  interface Transport {
    ResponseEnvelopeV1T invoke(
        long handleId,
        int operation,
        Object typedBody,
        LiveRuntimeOperationContextV1 context,
        long diagnosticSessionHandleId);
  }

  /** 仅负责临时线程租约的控制端口；与业务帧传输分离，便于离线测试注入。 */
  interface LeaseTransport {
    long begin(long handleId);

    void claim(long handleId, long leaseToken);

    void release(long handleId, long leaseToken);
  }

  private static final Transport NATIVE_TRANSPORT =
      new Transport() {
        @Override
        public ResponseEnvelopeV1T invoke(
            long handleId,
            int operation,
            Object typedBody,
            LiveRuntimeOperationContextV1 context,
            long diagnosticSessionHandleId) {
          return LiveProtocolFrameTransportV1.invoke(
              handleId, operation, typedBody, context, diagnosticSessionHandleId);
        }
      };

  private static final LeaseTransport NATIVE_LEASE_TRANSPORT =
      new LeaseTransport() {
        @Override
        public long begin(long handleId) {
          return SectorBourseNativeBridge.beginLiveHandleLease(handleId);
        }

        @Override
        public void claim(long handleId, long leaseToken) {
          SectorBourseNativeBridge.claimLiveHandleLease(handleId, leaseToken);
        }

        @Override
        public void release(long handleId, long leaseToken) {
          SectorBourseNativeBridge.releaseLiveHandleLease(handleId, leaseToken);
        }
      };

  private final long handleId;
  private final Thread ownerThread;
  private final Transport transport;
  private final LeaseTransport leaseTransport;
  private final long diagnosticSessionHandleId;
  private volatile boolean closed;
  private LiveRuntimeDomainAdapterV1.ObservationV1 observation;
  private RetryCandidateV1 retryCandidate;

  private LiveRuntimeTypedClientV1(
      long handleId,
      Thread ownerThread,
      Transport transport,
      LeaseTransport leaseTransport,
      long diagnosticSessionHandleId) {
    if (handleId < 0L) {
      throw new IllegalArgumentException("handleId must be non-negative");
    }
    this.handleId = handleId;
    this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    this.transport = Objects.requireNonNull(transport, "transport");
    this.leaseTransport = Objects.requireNonNull(leaseTransport, "leaseTransport");
    if (diagnosticSessionHandleId < 0L) {
      throw new IllegalArgumentException("diagnosticSessionHandleId must be non-negative");
    }
    this.diagnosticSessionHandleId = diagnosticSessionHandleId;
  }

  static LiveRuntimeTypedClientV1 bootstrap(
      sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T request, long diagnosticSessionHandleId) {
    return bootstrap(request, NATIVE_TRANSPORT, NATIVE_LEASE_TRANSPORT, diagnosticSessionHandleId);
  }

  static LiveRuntimeTypedClientV1 bootstrap(
      sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T request,
      Transport transport,
      long diagnosticSessionHandleId) {
    return bootstrap(request, transport, NATIVE_LEASE_TRANSPORT, diagnosticSessionHandleId);
  }

  static LiveRuntimeTypedClientV1 bootstrap(
      sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T request,
      Transport transport,
      LeaseTransport leaseTransport,
      long diagnosticSessionHandleId) {
    LiveRuntimeTypedClientV1 stateless =
        new LiveRuntimeTypedClientV1(
            0L, Thread.currentThread(), transport, leaseTransport, diagnosticSessionHandleId);
    ResponseEnvelopeV1T response =
        stateless.invokeRaw(
            LiveOperation.BOOTSTRAP_HOST_RUNTIME,
            request,
            LiveRuntimeOperationContextV1.Origin.LOAD,
            "bootstrap");
    sxb.protocol.SxbOp114BootstrapHostRuntimeResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp114(response);
    if (!response.getHasHandleId() || response.getHandleId() <= 0L) {
      throw new IllegalStateException("bootstrap response did not carry a positive handleId");
    }
    LiveRuntimeTypedClientV1 client =
        new LiveRuntimeTypedClientV1(
            response.getHandleId(),
            Thread.currentThread(),
            transport,
            leaseTransport,
            diagnosticSessionHandleId);
    client.applyResponseObservation(response, null);
    if (client.observation == null) {
      throw new IllegalStateException("bootstrap response did not carry an observation");
    }
    if (result == null) {
      throw new IllegalStateException("bootstrap result is missing");
    }
    return client;
  }

  static LiveRuntimeTypedClientV1 restore(
      sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T request,
      long diagnosticSessionHandleId) {
    return restore(request, NATIVE_TRANSPORT, NATIVE_LEASE_TRANSPORT, diagnosticSessionHandleId);
  }

  static LiveRuntimeTypedClientV1 restore(
      sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T request,
      Transport transport,
      long diagnosticSessionHandleId) {
    return restore(request, transport, NATIVE_LEASE_TRANSPORT, diagnosticSessionHandleId);
  }

  static LiveRuntimeTypedClientV1 restore(
      sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T request,
      Transport transport,
      LeaseTransport leaseTransport,
      long diagnosticSessionHandleId) {
    LiveRuntimeTypedClientV1 stateless =
        new LiveRuntimeTypedClientV1(
            0L, Thread.currentThread(), transport, leaseTransport, diagnosticSessionHandleId);
    ResponseEnvelopeV1T response =
        stateless.invokeRaw(
            LiveOperation.RESTORE_COMMITTED_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.LOAD,
            "restore");
    GeneratedLiveOperationBindingsV1.requireResultOp121(response);
    if (!response.getHasHandleId() || response.getHandleId() <= 0L) {
      throw new IllegalStateException("restore response did not carry a positive handleId");
    }
    LiveRuntimeTypedClientV1 client =
        new LiveRuntimeTypedClientV1(
            response.getHandleId(),
            Thread.currentThread(),
            transport,
            leaseTransport,
            diagnosticSessionHandleId);
    client.applyResponseObservation(response, null);
    if (client.observation == null) {
      throw new IllegalStateException("restore response did not carry an observation");
    }
    return client;
  }

  /** 以 handle 0 执行无状态 typed 操作，沿用同一响应上下文、错误契约与传输校验。 */
  static ResponseEnvelopeV1T invokeStateless(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey,
      long diagnosticSessionHandleId) {
    return invokeStatelessWithHandle(
        0L, operation, typedBody, origin, logicalKey, diagnosticSessionHandleId);
  }

  /** 以显式原生 handle 执行无状态 typed 操作，供诊断句柄等非交易句柄使用。 */
  static ResponseEnvelopeV1T invokeStatelessWithHandle(
      long handleId,
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin origin,
      String logicalKey,
      long diagnosticSessionHandleId) {
    LiveRuntimeTypedClientV1 stateless =
        new LiveRuntimeTypedClientV1(
            handleId,
            Thread.currentThread(),
            NATIVE_TRANSPORT,
            NATIVE_LEASE_TRANSPORT,
            diagnosticSessionHandleId);
    return stateless.invokeRaw(operation, typedBody, origin, logicalKey);
  }

  long handleId() {
    return handleId;
  }

  boolean isClosed() {
    return closed;
  }

  LiveRuntimeDomainAdapterV1.ObservationV1 observation() {
    return observation;
  }

  /**
   * 为一次受控后台市场提交创建同 handle 的工作线程影子客户端。
   *
   * <p>必须在 worker 线程调用；影子只复制不可变 observation、重试上下文、handle 与传输引用， 不修改原客户端。原客户端在提交期间由 pending lease
   * 栅栏冻结，所有主线程使用会先等待归并。
   */
  static LiveRuntimeTypedClientV1 shadowForWorker(LiveRuntimeTypedClientV1 owner) {
    Objects.requireNonNull(owner, "owner");
    if (owner.closed) {
      throw new IllegalStateException("live runtime handle is closed");
    }
    if (Thread.currentThread() == owner.ownerThread) {
      throw new IllegalStateException("worker shadow must not run on the handle owner thread");
    }
    LiveRuntimeTypedClientV1 shadow =
        new LiveRuntimeTypedClientV1(
            owner.handleId,
            Thread.currentThread(),
            owner.transport,
            owner.leaseTransport,
            owner.diagnosticSessionHandleId);
    shadow.observation = owner.observation;
    shadow.retryCandidate = owner.retryCandidate;
    shadow.closed = owner.closed;
    return shadow;
  }

  /** 由 owner 线程签发一次性 worker 租约令牌。 */
  long beginWorkerLeaseOnOwnerThread() {
    requireOwnerThread();
    if (closed) {
      throw lifecycleFailure("live runtime handle is closed");
    }
    return leaseTransport.begin(handleId);
  }

  /** 由 worker 认领已经签发的租约；失败表示线程或令牌边界失配。 */
  void claimWorkerLeaseOnWorkerThread(long leaseToken) {
    if (Thread.currentThread() == ownerThread) {
      throw lifecycleFailure("worker lease must be claimed off the handle owner thread");
    }
    leaseTransport.claim(handleId, leaseToken);
  }

  /** 由认领租约的 worker 在退出作用域时归还原 owner。 */
  void releaseWorkerLeaseOnWorkerThread(long leaseToken) {
    if (Thread.currentThread() == ownerThread) {
      throw lifecycleFailure("worker lease must be released off the handle owner thread");
    }
    leaseTransport.release(handleId, leaseToken);
  }

  /** 原 owner 在 worker 尚未认领前撤销租约；若 worker 已认领则由 worker 负责归还。 */
  void cancelUnclaimedWorkerLeaseOnOwnerThread(long leaseToken) {
    requireOwnerThread();
    leaseTransport.release(handleId, leaseToken);
  }

  /** 在 owner 线程将已完成的影子客户端 observation 原子归并回原客户端。 */
  void adoptShadowOnOwnerThread(LiveRuntimeTypedClientV1 shadow) {
    if (Thread.currentThread() != ownerThread) {
      throw lifecycleFailure("worker shadow must be merged by the live runtime owner thread");
    }
    Objects.requireNonNull(shadow, "shadow");
    if (shadow.handleId != handleId) {
      throw lifecycleFailure("worker shadow handle identity differs from the owner");
    }
    if (shadow.closed != closed) {
      throw lifecycleFailure("worker shadow close state differs from the owner");
    }
    observation = Objects.requireNonNull(shadow.observation, "shadow observation");
    retryCandidate = shadow.retryCandidate;
    closed = shadow.closed;
  }

  ResponseEnvelopeV1T invoke(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin defaultOrigin,
      String stableLogicalKey) {
    return invokeRaw(operation, typedBody, defaultOrigin, stableLogicalKey);
  }

  ResponseEnvelopeV1T invokeRaw(
      int operation,
      Object typedBody,
      LiveRuntimeOperationContextV1.Origin defaultOrigin,
      String stableLogicalKey) {
    requireOwnerThread();
    if (closed && operation != LiveOperation.CLOSE) {
      throw lifecycleFailure("live runtime handle is closed");
    }
    Objects.requireNonNull(typedBody, "typedBody");
    Objects.requireNonNull(defaultOrigin, "defaultOrigin");
    String stableKey = stableLogicalKey == null ? "" : stableLogicalKey;
    String logicalKey =
        stableKey.isEmpty()
            ? "auto:" + operation + ":" + UUID.randomUUID()
            : "stable:" + operation + ":" + stableKey;
    String retrySignature = operation + "|" + stableKey;
    LiveRuntimeOperationContextV1 context = nextContext(retrySignature, defaultOrigin, logicalKey);
    LiveRuntimeOperationContextV1.setCurrent(context);
    try {
      ResponseEnvelopeV1T response;
      try {
        response =
            transport.invoke(handleId, operation, typedBody, context, diagnosticSessionHandleId);
      } catch (RuntimeException failure) {
        throw new LiveRuntimeClientException(
            "SXB-TRANSPORT-FAILED",
            "ERROR",
            failure.getMessage(),
            observation,
            failure,
            LiveRuntimeErrorContractV1.hostTransportFailure(context),
            context);
      }
      LiveRuntimeOperationContextV1 responseContext =
          validateResponse(response, operation, context);
      if (response.getStatus() == LiveStatus.ERROR) {
        LiveRuntimeErrorContractV1 contract = mapContract(response, responseContext);
        if (!contract.operationId().equals(responseContext.operationId())) {
          contract = LiveRuntimeErrorContractV1.hostProtocolFailure(responseContext);
        }
        recordOutcome(retrySignature, context, contract.retryable());
        throw new LiveRuntimeClientException(
            response.getDiagnosticCode(),
            statusName(response.getStatus()),
            response.getDiagnostic(),
            mapObservation(response.getObservation(), responseContext),
            null,
            contract,
            responseContext);
      }
      applyResponseObservation(response, responseContext);
      recordOutcome(retrySignature, context, false);
      return response;
    } finally {
      LiveRuntimeOperationContextV1.clearCurrent();
    }
  }

  <T> T withOperationContext(LiveRuntimeOperationContextV1 context, Supplier<T> invocation) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(invocation, "invocation");
    if (EXPLICIT_CONTEXT.get() != null) {
      throw new IllegalStateException("nested explicit operation context scope is unsupported");
    }
    ExplicitContextScopeV1 scope = new ExplicitContextScopeV1(context);
    EXPLICIT_CONTEXT.set(scope);
    try {
      return invocation.get();
    } finally {
      if (EXPLICIT_CONTEXT.get() == scope) {
        EXPLICIT_CONTEXT.remove();
      }
    }
  }

  @Override
  public void close() {
    if (closed) {
      return;
    }
    ResponseEnvelopeV1T response =
        invokeRaw(
            LiveOperation.CLOSE,
            new sxb.protocol.SxbOp008CloseRequestV1T(),
            LiveRuntimeOperationContextV1.Origin.UI_CLICK,
            "close");
    GeneratedLiveOperationBindingsV1.requireResultOp008(response);
    closed = true;
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw lifecycleFailure("live runtime handle must be used by its owner thread");
    }
  }

  private LiveRuntimeOperationContextV1 nextContext(
      String signature, LiveRuntimeOperationContextV1.Origin origin, String logicalKey) {
    ExplicitContextScopeV1 explicit = EXPLICIT_CONTEXT.get();
    if (explicit != null) {
      if (explicit.consumed) {
        throw new IllegalStateException(
            "explicit operation context may cover exactly one live request");
      }
      explicit.consumed = true;
      return explicit.context;
    }
    if (retryCandidate != null && retryCandidate.signature.equals(signature)) {
      LiveRuntimeOperationContextV1 retry = retryCandidate.context.retry();
      retryCandidate = null;
      return retry;
    }
    return LiveRuntimeOperationContextV1.derive(origin, logicalKey);
  }

  private void recordOutcome(
      String signature, LiveRuntimeOperationContextV1 context, boolean retryable) {
    if (retryable) {
      retryCandidate = new RetryCandidateV1(signature, context);
    } else if (retryCandidate != null && retryCandidate.signature.equals(signature)) {
      retryCandidate = null;
    }
  }

  private LiveRuntimeOperationContextV1 validateResponse(
      ResponseEnvelopeV1T response,
      int expectedOperation,
      LiveRuntimeOperationContextV1 requestContext) {
    if (response == null) {
      throw new LiveRuntimeClientException(
          "SXB-TYPED-ENVELOPE",
          "",
          "typed response envelope is missing",
          observation,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure(requestContext),
          requestContext);
    }
    if (response.getSchemaVersion() != 1L
        || response.getOperation() != expectedOperation
        || response.getStatus() < 0
        || response.getStatus() > MAX_STATUS
        || (handleId > 0L && (!response.getHasHandleId() || response.getHandleId() != handleId))) {
      LiveRuntimeOperationContextV1 failureContext =
          responseOperationContext(response, requestContext, "SXB-TYPED-ENVELOPE");
      throw new LiveRuntimeClientException(
          "SXB-TYPED-ENVELOPE",
          statusName(response.getStatus()),
          "typed response identity is invalid",
          mapObservation(response.getObservation(), failureContext),
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure(failureContext),
          failureContext);
    }
    return responseOperationContext(response, requestContext, responseResultCode(response));
  }

  private void applyResponseObservation(
      ResponseEnvelopeV1T response, LiveRuntimeOperationContextV1 responseContext) {
    if (response.getObservation() == null) {
      return;
    }
    observation = mapObservation(response.getObservation(), responseContext);
  }

  private static LiveRuntimeDomainAdapterV1.ObservationV1 mapObservation(
      ObservationV1T source, LiveRuntimeOperationContextV1 context) {
    if (source == null) {
      return null;
    }
    String generation = source.getGeneration();
    String stateHash = source.getStateHash();
    if (generation == null || stateHash == null) {
      throw new LiveRuntimeClientException(
          "SXB-TYPED-OBSERVATION",
          "",
          "typed observation generation or state hash is missing",
          null,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure(context),
          context);
    }
    try {
      return new LiveRuntimeDomainAdapterV1.ObservationV1(
          source.getSequence(),
          new GenerationId(generation),
          source.getDayId(),
          source.getTick(),
          source.getLedgerTick(),
          stateHash,
          context);
    } catch (RuntimeException failure) {
      throw new LiveRuntimeClientException(
          "SXB-TYPED-OBSERVATION",
          "",
          failure.getMessage(),
          null,
          failure,
          LiveRuntimeErrorContractV1.hostProtocolFailure(context),
          context);
    }
  }

  private static LiveRuntimeOperationContextV1 responseOperationContext(
      ResponseEnvelopeV1T response,
      LiveRuntimeOperationContextV1 requestContext,
      String resultCode) {
    OperationContextV1T wire = response.getOperationContext();
    if (wire == null) {
      if (requestContext != null) {
        throw new LiveRuntimeClientException(
            "SXB-TYPED-CONTEXT",
            statusName(response.getStatus()),
            "typed response operationContext is missing",
            null,
            null,
            LiveRuntimeErrorContractV1.hostProtocolFailure(requestContext),
            requestContext);
      }
      return null;
    }
    try {
      if (wire.getSchemaVersion() != 1L || wire.getIncidentId() == null) {
        throw new IllegalArgumentException("typed response operationContext is incomplete");
      }
      LiveRuntimeOperationContextV1 responseContext =
          LiveRuntimeOperationContextV1.response(
              mapOrigin(wire.getOrigin()),
              wire.getOperationId(),
              wire.getAttemptNumber(),
              wire.getAttemptId(),
              wire.getIncidentId());
      if (requestContext != null && !responseContext.matchesRequest(requestContext)) {
        throw new IllegalArgumentException(
            "typed response operationContext does not match the request");
      }
      responseContext.validateResponse(resultCode);
      return responseContext;
    } catch (RuntimeException failure) {
      LiveRuntimeOperationContextV1 failureContext =
          requestContext == null
              ? LiveRuntimeOperationContextV1.derive(
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "auto:response-context:" + UUID.randomUUID())
              : requestContext;
      LiveRuntimeErrorContractV1 contract =
          LiveRuntimeErrorContractV1.hostProtocolFailure(failureContext);
      throw new LiveRuntimeClientException(
          "SXB-TYPED-CONTEXT",
          statusName(response.getStatus()),
          failure.getMessage(),
          null,
          failure,
          contract,
          failureContext);
    }
  }

  private static String responseResultCode(ResponseEnvelopeV1T response) {
    String diagnosticCode = response.getDiagnosticCode();
    return diagnosticCode == null || diagnosticCode.isEmpty() ? "SUCCESS" : diagnosticCode;
  }

  private static LiveRuntimeOperationContextV1.Origin mapOrigin(int origin) {
    switch (origin) {
      case OperationOrigin.LOAD:
        return LiveRuntimeOperationContextV1.Origin.LOAD;
      case OperationOrigin.UI_CLICK:
        return LiveRuntimeOperationContextV1.Origin.UI_CLICK;
      case OperationOrigin.TICK:
        return LiveRuntimeOperationContextV1.Origin.TICK;
      case OperationOrigin.WALLET:
        return LiveRuntimeOperationContextV1.Origin.WALLET;
      case OperationOrigin.FEE:
        return LiveRuntimeOperationContextV1.Origin.FEE;
      case OperationOrigin.TIME_RATE_CHANGE:
        return LiveRuntimeOperationContextV1.Origin.TIME_RATE_CHANGE;
      case OperationOrigin.DIVIDEND:
        return LiveRuntimeOperationContextV1.Origin.DIVIDEND;
      case OperationOrigin.SETTLEMENT:
        return LiveRuntimeOperationContextV1.Origin.SETTLEMENT;
      case OperationOrigin.SAVE:
        return LiveRuntimeOperationContextV1.Origin.SAVE;
      case OperationOrigin.OBSERVER:
        return LiveRuntimeOperationContextV1.Origin.OBSERVER;
      case OperationOrigin.MONTHLY_REPORT:
        return LiveRuntimeOperationContextV1.Origin.MONTHLY_REPORT;
      case OperationOrigin.RESTART:
        return LiveRuntimeOperationContextV1.Origin.RESTART;
      default:
        throw new IllegalArgumentException("unknown typed operation origin: " + origin);
    }
  }

  private static LiveRuntimeErrorContractV1 mapContract(
      ResponseEnvelopeV1T response, LiveRuntimeOperationContextV1 context) {
    ErrorContractV1T wire = response.getErrorContract();
    if (wire == null
        || (wire.getSeverity() != ErrorSeverity.ERROR
            && wire.getSeverity() != ErrorSeverity.CRITICAL)
        || (wire.getRecoverability() != ErrorRecoverability.RECOVERABLE
            && wire.getRecoverability() != ErrorRecoverability.RECOVERY_REQUIRED
            && wire.getRecoverability() != ErrorRecoverability.FATAL)) {
      return LiveRuntimeErrorContractV1.hostProtocolFailure(context);
    }
    try {
      return LiveRuntimeErrorContractV1.fromWire(wire);
    } catch (RuntimeException failure) {
      return LiveRuntimeErrorContractV1.hostProtocolFailure(context);
    }
  }

  private static String statusName(int status) {
    if (status < 0 || status > MAX_STATUS) {
      return "UNKNOWN";
    }
    return LiveStatus.name(status);
  }

  private static LiveRuntimeClientException lifecycleFailure(String detail) {
    return new LiveRuntimeClientException(
        "SXB-LIVE-HANDLE",
        "",
        detail,
        null,
        null,
        LiveRuntimeErrorContractV1.hostLifecycleFailure(),
        null);
  }

  private static final class RetryCandidateV1 {
    final String signature;
    final LiveRuntimeOperationContextV1 context;

    RetryCandidateV1(String signature, LiveRuntimeOperationContextV1 context) {
      this.signature = signature;
      this.context = context;
    }
  }

  private static final class ExplicitContextScopeV1 {
    final LiveRuntimeOperationContextV1 context;
    boolean consumed;

    ExplicitContextScopeV1(LiveRuntimeOperationContextV1 context) {
      this.context = context;
    }
  }
}
