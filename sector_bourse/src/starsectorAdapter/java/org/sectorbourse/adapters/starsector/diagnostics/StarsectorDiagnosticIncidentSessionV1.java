/*
 * 职责：作为单个 Campaign 会话的诊断 ABI 薄客户端，严格打开、捕获、刷盘并关闭 Rust 诊断句柄。
 * 边界：只持有本会话句柄与 owner 线程，不解析 incident 文本、不计算哈希、不记录跨战役静态状态；
 * 请求与响应只使用生成 typed DTO，未知类型或字段不变量漂移立即拒绝。
 * 失败语义：磁盘、原生传输或解析失败只返回空结果并保存稳定错误码，不向交易或宿主调用传播。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDiagnosticsDiagnosticFlightSnapshotViewV1T;
import sxb.protocol.SxbOp144OpenDiagnosticSessionRequestV1T;
import sxb.protocol.SxbOp144OpenDiagnosticSessionResultV1T;
import sxb.protocol.SxbOp145CaptureDiagnosticIncidentRequestV1T;
import sxb.protocol.SxbOp145CaptureDiagnosticIncidentResultV1T;
import sxb.protocol.SxbOp146FlushDiagnosticSessionRequestV1T;
import sxb.protocol.SxbOp146FlushDiagnosticSessionResultV1T;
import sxb.protocol.SxbOp147CloseDiagnosticSessionRequestV1T;

/** Campaign 会话独占的 Rust 生产诊断句柄薄客户端。 */
public final class StarsectorDiagnosticIncidentSessionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Transport NATIVE_TRANSPORT = new NativeTransport();

  private final Transport transport;
  private final Thread ownerThread;
  private long handleId;
  private long pendingCloseHandleId;
  private boolean closed;
  private String lastErrorCode = "";

  private StarsectorDiagnosticIncidentSessionV1(
      Transport transport, Thread ownerThread, long handleId, boolean closed, String errorCode) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    this.handleId = handleId;
    this.closed = closed;
    this.lastErrorCode = errorCode == null ? "" : errorCode;
  }

  /** 在指定 common 诊断根打开当前 Campaign 的独占句柄；路径或原生不可用时返回关闭句柄。 */
  public static StarsectorDiagnosticIncidentSessionV1 open(
      String sessionId,
      String rootPath,
      String gameVersion,
      String locale,
      String modVersion,
      boolean developerMode) {
    return open(
        sessionId, rootPath, gameVersion, locale, modVersion, developerMode, NATIVE_TRANSPORT);
  }

  static StarsectorDiagnosticIncidentSessionV1 open(
      String sessionId,
      String rootPath,
      String gameVersion,
      String locale,
      String modVersion,
      boolean developerMode,
      Transport transport) {
    Objects.requireNonNull(transport, "transport");
    if (rootPath == null || rootPath.trim().isEmpty()) {
      return unavailable(transport, "SXB-DIAG-PATH");
    }
    SxbOp144OpenDiagnosticSessionRequestV1T request = new SxbOp144OpenDiagnosticSessionRequestV1T();
    request.setSchemaVersion(SCHEMA_VERSION);
    request.setSessionId(sessionId);
    request.setRootPath(rootPath);
    request.setGameVersion(gameVersion);
    request.setLocale(locale);
    request.setModVersion(modVersion);
    request.setDeveloperMode(developerMode);
    try {
      ResponseEnvelopeV1T envelope = transport.open(request);
      if (envelope.getStatus() != LiveStatus.OPENED) {
        return unavailable(transport, diagnosticCode(envelope, "SXB-DIAG-REJECTED"));
      }
      if (!envelope.getHasHandleId() || envelope.getHandleId() <= 0L) {
        return unavailable(transport, "SXB-DIAG-RESPONSE");
      }
      long openedHandleId = envelope.getHandleId();
      try {
        SxbOp144OpenDiagnosticSessionResultV1T result =
            GeneratedLiveOperationBindingsV1.requireResultOp144(envelope);
        validateOpenResult(result);
        if (!sessionId.equals(result.getSessionId()) || !rootPath.equals(result.getRootPath())) {
          throw invalidResponse("open result identity differs");
        }
      } catch (RuntimeException | LinkageError failure) {
        boolean released = cleanupRejectedOpenHandle(transport, openedHandleId);
        StarsectorDiagnosticIncidentSessionV1 rejected =
            unavailable(transport, "SXB-DIAG-RESPONSE");
        if (!released) {
          rejected.pendingCloseHandleId = openedHandleId;
        }
        return rejected;
      }
      return new StarsectorDiagnosticIncidentSessionV1(
          transport, Thread.currentThread(), openedHandleId, false, "");
    } catch (LiveRuntimeClientException failure) {
      return unavailable(transport, failure.diagnosticCode());
    } catch (RuntimeException | LinkageError failure) {
      return unavailable(transport, "SXB-DIAG-TRANSPORT");
    }
  }

  /** 返回当前仍打开的原生句柄；关闭后为零。 */
  public synchronized long handleId() {
    return closed ? 0L : handleId;
  }

  /** 返回当前句柄是否仍打开。 */
  public synchronized boolean isOpen() {
    return !closed && handleId > 0L;
  }

  /** 返回已逻辑关闭但仍保留供同 owner 重试清理的原生句柄。 */
  public synchronized boolean hasPendingClose() {
    return closed && pendingCloseHandleId > 0L;
  }

  /** 返回最近一次诊断失败或拒绝的稳定错误码。 */
  public synchronized String lastErrorCode() {
    return lastErrorCode;
  }

  /** 捕获一条已由调用方归类的故障 incident；失败只保留错误码。 */
  synchronized Optional<CaptureResultV1> capture(CaptureRequestV1 request) {
    if (!availableOnOwnerThread() || request == null) {
      return Optional.empty();
    }
    try {
      ResponseEnvelopeV1T envelope = transport.capture(handleId, request.toTyped());
      if (envelope.getStatus() != LiveStatus.CAPTURED) {
        lastErrorCode = diagnosticCode(envelope, "SXB-DIAG-REJECTED");
        return Optional.empty();
      }
      requireResponseHandle(envelope, handleId);
      return Optional.of(
          validateCaptureResult(GeneratedLiveOperationBindingsV1.requireResultOp145(envelope)));
    } catch (LiveRuntimeClientException failure) {
      lastErrorCode = failure.diagnosticCode();
      return Optional.empty();
    } catch (RuntimeException | LinkageError failure) {
      lastErrorCode = "SXB-DIAG-TRANSPORT";
      return Optional.empty();
    }
  }

  /** 显式恢复 store 并取回可离线解析的 flight 快照。 */
  synchronized Optional<FlushResultV1> flush() {
    if (!availableOnOwnerThread()) {
      return Optional.empty();
    }
    try {
      SxbOp146FlushDiagnosticSessionRequestV1T request =
          new SxbOp146FlushDiagnosticSessionRequestV1T();
      request.setSchemaVersion(SCHEMA_VERSION);
      ResponseEnvelopeV1T envelope = transport.flush(handleId, request);
      if (envelope.getStatus() != LiveStatus.FLUSHED) {
        lastErrorCode = diagnosticCode(envelope, "SXB-DIAG-REJECTED");
        return Optional.empty();
      }
      requireResponseHandle(envelope, handleId);
      return Optional.of(
          validateFlushResult(GeneratedLiveOperationBindingsV1.requireResultOp146(envelope)));
    } catch (LiveRuntimeClientException failure) {
      lastErrorCode = failure.diagnosticCode();
      return Optional.empty();
    } catch (RuntimeException | LinkageError failure) {
      lastErrorCode = "SXB-DIAG-TRANSPORT";
      return Optional.empty();
    }
  }

  /** 关闭当前句柄；重复调用无副作用，旧回调不会复用或复活新会话。 */
  public synchronized void close() {
    if (closed && pendingCloseHandleId <= 0L) {
      return;
    }
    if (Thread.currentThread() != ownerThread) {
      throw new IllegalStateException("diagnostic session must close on its owner thread");
    }
    if (!closed) {
      closed = true;
      pendingCloseHandleId = handleId;
      handleId = 0L;
    }
    long current = pendingCloseHandleId;
    if (current <= 0L) {
      return;
    }
    try {
      SxbOp147CloseDiagnosticSessionRequestV1T request =
          new SxbOp147CloseDiagnosticSessionRequestV1T();
      request.setSchemaVersion(SCHEMA_VERSION);
      ResponseEnvelopeV1T envelope = transport.close(current, request);
      requireResponseHandle(envelope, current);
      if (envelope.getStatus() == LiveStatus.CLOSED) {
        pendingCloseHandleId = 0L;
        return;
      }
      String diagnosticCode = envelope.getDiagnosticCode();
      if (diagnosticCode != null && !diagnosticCode.isEmpty()) {
        lastErrorCode = diagnosticCode;
        if (nativeCloseReleasedHandle(diagnosticCode)) {
          pendingCloseHandleId = 0L;
        }
        return;
      }
      throw invalidResponse("close response status is invalid");
    } catch (LiveRuntimeClientException failure) {
      String code = failure.diagnosticCode();
      lastErrorCode = code;
      if (nativeCloseReleasedHandle(code)) {
        pendingCloseHandleId = 0L;
      }
    } catch (RuntimeException | LinkageError failure) {
      lastErrorCode = "SXB-DIAG-TRANSPORT";
    }
  }

  private boolean availableOnOwnerThread() {
    return !closed && handleId > 0L && Thread.currentThread() == ownerThread;
  }

  private static void requireResponseHandle(ResponseEnvelopeV1T envelope, long expectedHandleId) {
    if (!envelope.getHasHandleId() || envelope.getHandleId() != expectedHandleId) {
      throw invalidResponse("handleId does not match active diagnostic session");
    }
  }

  private static StarsectorDiagnosticIncidentSessionV1 unavailable(
      Transport transport, String code) {
    return new StarsectorDiagnosticIncidentSessionV1(
        transport,
        Thread.currentThread(),
        0L,
        true,
        code == null || code.isEmpty() ? "SXB-DIAG-UNAVAILABLE" : code);
  }

  private static boolean cleanupRejectedOpenHandle(Transport transport, long handleId) {
    try {
      SxbOp147CloseDiagnosticSessionRequestV1T request =
          new SxbOp147CloseDiagnosticSessionRequestV1T();
      request.setSchemaVersion(SCHEMA_VERSION);
      ResponseEnvelopeV1T envelope = transport.close(handleId, request);
      requireResponseHandle(envelope, handleId);
      return envelope.getStatus() == LiveStatus.CLOSED;
    } catch (LiveRuntimeClientException failure) {
      return nativeCloseReleasedHandle(failure.diagnosticCode());
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private static boolean nativeCloseReleasedHandle(String code) {
    return !"SXB-DIAG-REQUEST".equals(code)
        && !"SXB-DIAG-VERSION".equals(code)
        && !"SXB-DIAG-HANDLE-THREAD".equals(code)
        && !"SXB-DIAG-HANDLE-REENTRANT".equals(code);
  }

  private static String diagnosticCode(ResponseEnvelopeV1T envelope, String fallback) {
    String code = envelope.getDiagnosticCode();
    if (code != null && !code.isEmpty()) {
      return code;
    }
    String diagnostic = envelope.getDiagnostic();
    return diagnostic == null || diagnostic.isEmpty() ? fallback : diagnostic;
  }

  private static CaptureResultV1 validateCaptureResult(
      SxbOp145CaptureDiagnosticIncidentResultV1T result) {
    if (result == null) {
      throw invalidResponse("capture result is missing");
    }
    String incidentId = requireText(result.getIncidentId(), "incidentId");
    long occurrenceCount = requirePositive(result.getOccurrenceCount(), "occurrenceCount");
    long firstSeen = requireNonNegative(result.getFirstSeenUnixMillis(), "firstSeenUnixMillis");
    long lastSeen = requireNonNegative(result.getLastSeenUnixMillis(), "lastSeenUnixMillis");
    if (lastSeen < firstSeen) {
      throw invalidResponse("capture result time range is invalid");
    }
    long storeSequence = requirePositive(result.getStoreSequence(), "storeSequence");
    requirePositiveValues(result.getEvictedSequences(), "evictedSequences");
    requireNonNegative(result.getStoreRecords(), "storeRecords");
    requireUnsignedDecimalString(result.getFlightAcceptedCount(), "flightAcceptedCount");
    requireUnsignedDecimalString(result.getFlightDroppedCount(), "flightDroppedCount");
    requireNonNegative(result.getFlightRetainedCount(), "flightRetainedCount");
    requireNonNegative(result.getFlightAnomalies(), "flightAnomalies");
    SnapshotV1 snapshot = validateSnapshot(result.getFlightSnapshot(), "capture flightSnapshot");
    String snapshotErrorCode = result.getSnapshotErrorCode();
    if ((snapshot == null) == (snapshotErrorCode == null)) {
      throw invalidResponse("capture snapshot result must be exactly success or error");
    }
    return new CaptureResultV1(
        incidentId, occurrenceCount, firstSeen, lastSeen, storeSequence, snapshot != null);
  }

  private static void validateOpenResult(SxbOp144OpenDiagnosticSessionResultV1T result) {
    if (result == null) {
      throw invalidResponse("open result is missing");
    }
    requireText(result.getSessionId(), "sessionId");
    requireText(result.getRootPath(), "rootPath");
    requirePositive(result.getStoreMaxFiles(), "storeMaxFiles");
    requirePositive(result.getStoreMaxBytes(), "storeMaxBytes");
    requirePositive(result.getFlightCapacity(), "flightCapacity");
    requirePositive(result.getActionRingCapacity(), "actionRingCapacity");
  }

  private static FlushResultV1 validateFlushResult(SxbOp146FlushDiagnosticSessionResultV1T result) {
    if (result == null) {
      throw invalidResponse("flush result is missing");
    }
    boolean storeHealthy = result.getStoreHealthy();
    String storeErrorCode = result.getStoreErrorCode();
    if (storeErrorCode != null && storeErrorCode.isEmpty()) {
      throw invalidResponse("storeErrorCode must be non-empty when present");
    }
    long storeRecords = requireNonNegative(result.getStoreRecords(), "storeRecords");
    boolean recoveryRequired = result.getRecoveryRequired();
    if (storeHealthy != (storeErrorCode == null && !recoveryRequired)) {
      throw invalidResponse("flush store health fields are inconsistent");
    }
    SnapshotV1 snapshot = validateSnapshot(result.getFlightSnapshot(), "flush flightSnapshot");
    int[] snapshotBinary = result.getFlightSnapshotBinary();
    String snapshotErrorCode = result.getSnapshotErrorCode();
    if (snapshot != null) {
      if (snapshotBinary == null || snapshotBinary.length == 0 || snapshotErrorCode != null) {
        throw invalidResponse("flush snapshot success requires binary payload and no error");
      }
      return new FlushResultV1(
          storeHealthy,
          storeErrorCode,
          storeRecords,
          recoveryRequired,
          true,
          binaryHex(snapshotBinary),
          null);
    }
    if (snapshotBinary != null || snapshotErrorCode == null || snapshotErrorCode.isEmpty()) {
      throw invalidResponse("flush snapshot failure requires error code and no hex");
    }
    return new FlushResultV1(
        storeHealthy,
        storeErrorCode,
        storeRecords,
        recoveryRequired,
        false,
        null,
        snapshotErrorCode);
  }

  private static SnapshotV1 validateSnapshot(
      SxbDiagnosticsDiagnosticFlightSnapshotViewV1T value, String label) {
    if (value == null) {
      return null;
    }
    long capacity = requirePositive(value.getCapacity(), label + ".capacity");
    long retained = requireNonNegative(value.getRetainedCount(), label + ".retainedCount");
    if (retained > capacity) {
      throw invalidResponse("snapshot retained count exceeds capacity");
    }
    requireUnsignedDecimalString(value.getAcceptedCount(), label + ".acceptedCount");
    requireUnsignedDecimalString(value.getDroppedCount(), label + ".droppedCount");
    requireNonNegative(value.getEncodedBytes(), label + ".encodedBytes");
    String sha256 = requireText(value.getSha256(), label + ".sha256");
    requireLowerHex(sha256, label + ".sha256");
    if (sha256.length() != 64) {
      throw invalidResponse("snapshot sha256 length is invalid");
    }
    return new SnapshotV1(capacity, retained, sha256);
  }

  private static String requireText(String value, String label) {
    if (value == null || value.isEmpty()) {
      throw invalidResponse(label + " must be a non-empty string");
    }
    return value;
  }

  private static long requirePositive(long value, String label) {
    if (value <= 0L) {
      throw invalidResponse(label + " must be positive");
    }
    return value;
  }

  private static long requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw invalidResponse(label + " must be non-negative");
    }
    return value;
  }

  private static void requirePositiveValues(long[] values, String label) {
    if (values == null) {
      throw invalidResponse(label + " must be an array");
    }
    for (long item : values) {
      if (item <= 0L) {
        throw invalidResponse(label + " contains a non-positive entry");
      }
    }
  }

  private static void requireUnsignedDecimalString(String value, String label) {
    requireText(value, label);
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current < '0' || current > '9') {
        throw invalidResponse(label + " must contain decimal digits");
      }
    }
  }

  private static void requireLowerHex(String value, String label) {
    if (value == null || (value.length() & 1) != 0) {
      throw invalidResponse(label + " must be even-length lower-case hex", null);
    }
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (!((current >= '0' && current <= '9') || (current >= 'a' && current <= 'f'))) {
        throw invalidResponse(label + " must be lower-case hex", null);
      }
    }
  }

  private static String binaryHex(int[] source) {
    char[] digits = "0123456789abcdef".toCharArray();
    StringBuilder output = new StringBuilder(source.length * 2);
    for (int value : source) {
      if (value < 0 || value > 0xff) {
        throw invalidResponse("snapshot binary contains a non-byte value");
      }
      output.append(digits[value >>> 4]);
      output.append(digits[value & 0xf]);
    }
    return output.toString();
  }

  private static IllegalStateException invalidResponse(String detail, Throwable cause) {
    return new IllegalStateException("diagnostic ABI response is invalid: " + detail, cause);
  }

  private static IllegalStateException invalidResponse(String detail) {
    return invalidResponse(detail, null);
  }

  /** 四个诊断 ABI 操作的薄传输接口。 */
  interface Transport {
    ResponseEnvelopeV1T open(SxbOp144OpenDiagnosticSessionRequestV1T request);

    ResponseEnvelopeV1T capture(long handleId, SxbOp145CaptureDiagnosticIncidentRequestV1T request);

    ResponseEnvelopeV1T flush(long handleId, SxbOp146FlushDiagnosticSessionRequestV1T request);

    ResponseEnvelopeV1T close(long handleId, SxbOp147CloseDiagnosticSessionRequestV1T request);
  }

  private static final class NativeTransport implements Transport {
    @Override
    public ResponseEnvelopeV1T open(SxbOp144OpenDiagnosticSessionRequestV1T request) {
      return LiveRuntimeTypedInvocationV1.invoke(
          LiveOperation.OPEN_DIAGNOSTIC_SESSION,
          request,
          LiveRuntimeOperationContextV1.Origin.LOAD,
          "open-diagnostic:" + request.getSessionId());
    }

    @Override
    public ResponseEnvelopeV1T capture(
        long handleId, SxbOp145CaptureDiagnosticIncidentRequestV1T request) {
      return LiveRuntimeTypedInvocationV1.invokeWithHandle(
          handleId,
          LiveOperation.CAPTURE_DIAGNOSTIC_INCIDENT,
          request,
          LiveRuntimeOperationContextV1.Origin.OBSERVER,
          "capture-diagnostic:" + handleId + ":" + request.getIncidentKey());
    }

    @Override
    public ResponseEnvelopeV1T flush(
        long handleId, SxbOp146FlushDiagnosticSessionRequestV1T request) {
      return LiveRuntimeTypedInvocationV1.invokeWithHandle(
          handleId,
          LiveOperation.FLUSH_DIAGNOSTIC_SESSION,
          request,
          LiveRuntimeOperationContextV1.Origin.OBSERVER,
          "flush-diagnostic:" + handleId);
    }

    @Override
    public ResponseEnvelopeV1T close(
        long handleId, SxbOp147CloseDiagnosticSessionRequestV1T request) {
      return LiveRuntimeTypedInvocationV1.invokeWithHandle(
          handleId,
          LiveOperation.CLOSE_DIAGNOSTIC_SESSION,
          request,
          LiveRuntimeOperationContextV1.Origin.UI_CLICK,
          "close-diagnostic:" + handleId);
    }
  }

  private static final class SnapshotV1 {
    final long capacity;
    final long retainedCount;
    final String sha256;

    SnapshotV1(long capacity, long retainedCount, String sha256) {
      this.capacity = capacity;
      this.retainedCount = retainedCount;
      this.sha256 = sha256;
    }
  }

  /** 一次 Java 宿主故障的严格诊断协议输入。 */
  static final class CaptureRequestV1 {
    final String incidentKey;
    final String boundary;
    final String action;
    final String outcomeCode;
    final String reasonCode;
    final String playerMessageKey;
    final String severity;
    final String recoverability;
    final String businessStateEffect;
    final boolean retryable;
    final boolean idempotentReplay;
    final boolean sameOperationIdRequired;
    final String summary;
    final String operationId;
    final int attemptNumber;

    CaptureRequestV1(
        String incidentKey,
        String boundary,
        String action,
        String outcomeCode,
        String reasonCode,
        String playerMessageKey,
        String severity,
        String recoverability,
        String businessStateEffect,
        boolean retryable,
        boolean idempotentReplay,
        boolean sameOperationIdRequired,
        String summary,
        String operationId,
        int attemptNumber) {
      this.incidentKey = requireVisible(incidentKey, 160, "incidentKey");
      this.boundary = requireVisible(boundary, 48, "boundary");
      this.action = requireVisible(action, 128, "action");
      this.outcomeCode = requireVisible(outcomeCode, 128, "outcomeCode");
      this.reasonCode = requireVisible(reasonCode, 128, "reasonCode");
      this.playerMessageKey = requireVisible(playerMessageKey, 128, "playerMessageKey");
      this.severity = requireVisible(severity, 32, "severity");
      this.recoverability = requireVisible(recoverability, 32, "recoverability");
      this.businessStateEffect = requireVisible(businessStateEffect, 32, "businessStateEffect");
      this.retryable = retryable;
      this.idempotentReplay = idempotentReplay;
      this.sameOperationIdRequired = sameOperationIdRequired;
      this.summary = Objects.requireNonNull(summary, "summary");
      this.operationId =
          operationId == null ? null : requireVisible(operationId, 160, "operationId");
      if (attemptNumber <= 0) {
        throw new IllegalArgumentException("attemptNumber must be positive");
      }
      this.attemptNumber = attemptNumber;
    }

    SxbOp145CaptureDiagnosticIncidentRequestV1T toTyped() {
      SxbOp145CaptureDiagnosticIncidentRequestV1T request =
          new SxbOp145CaptureDiagnosticIncidentRequestV1T();
      request.setSchemaVersion(SCHEMA_VERSION);
      request.setIncidentKey(incidentKey);
      request.setBoundary(boundary);
      request.setAction(action);
      request.setOutcomeCode(outcomeCode);
      request.setReasonCode(reasonCode);
      request.setPlayerMessageKey(playerMessageKey);
      request.setSeverity(severity);
      request.setRecoverability(recoverability);
      request.setBusinessStateEffect(businessStateEffect);
      request.setRetryable(retryable);
      request.setIdempotentReplay(idempotentReplay);
      request.setSameOperationIdRequired(sameOperationIdRequired);
      request.setSummary(summary);
      request.setOperationId(operationId);
      request.setAttemptNumber(attemptNumber);
      return request;
    }

    private static String requireVisible(String value, int maximumBytes, String label) {
      Objects.requireNonNull(value, label);
      byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
      if (bytes.length == 0 || bytes.length > maximumBytes) {
        throw new IllegalArgumentException(label + " length is outside the contract");
      }
      for (byte item : bytes) {
        if ((item & 0xff) < 0x21 || (item & 0xff) > 0x7e) {
          throw new IllegalArgumentException(label + " must be visible ASCII without spaces");
        }
      }
      return value;
    }
  }

  /** 已持久化 incident 的严格不可变结果。 */
  public static final class CaptureResultV1 {
    private final String incidentId;
    private final long occurrenceCount;
    private final long firstSeenUnixMillis;
    private final long lastSeenUnixMillis;
    private final long storeSequence;
    private final boolean flightSnapshotPersisted;

    CaptureResultV1(
        String incidentId,
        long occurrenceCount,
        long firstSeenUnixMillis,
        long lastSeenUnixMillis,
        long storeSequence,
        boolean flightSnapshotPersisted) {
      this.incidentId = incidentId;
      this.occurrenceCount = occurrenceCount;
      this.firstSeenUnixMillis = firstSeenUnixMillis;
      this.lastSeenUnixMillis = lastSeenUnixMillis;
      this.storeSequence = storeSequence;
      this.flightSnapshotPersisted = flightSnapshotPersisted;
    }

    /** 返回稳定 incidentId。 */
    public String incidentId() {
      return incidentId;
    }

    /** 返回累计发生次数。 */
    public long occurrenceCount() {
      return occurrenceCount;
    }

    /** 返回首次观测 Unix 毫秒。 */
    public long firstSeenUnixMillis() {
      return firstSeenUnixMillis;
    }

    /** 返回最近观测 Unix 毫秒。 */
    public long lastSeenUnixMillis() {
      return lastSeenUnixMillis;
    }

    /** 返回 incident store 发布序号。 */
    public long storeSequence() {
      return storeSequence;
    }

    /** 返回同次捕获是否已刷新最后完整 flight 快照。 */
    public boolean flightSnapshotPersisted() {
      return flightSnapshotPersisted;
    }
  }

  /** 显式刷盘与离线 flight 快照读取的严格不可变结果。 */
  public static final class FlushResultV1 {
    private final boolean storeHealthy;
    private final String storeErrorCode;
    private final long storeRecords;
    private final boolean recoveryRequired;
    private final boolean flightSnapshotPersisted;
    private final String flightSnapshotHex;
    private final String snapshotErrorCode;

    FlushResultV1(
        boolean storeHealthy,
        String storeErrorCode,
        long storeRecords,
        boolean recoveryRequired,
        boolean flightSnapshotPersisted,
        String flightSnapshotHex,
        String snapshotErrorCode) {
      this.storeHealthy = storeHealthy;
      this.storeErrorCode = storeErrorCode;
      this.storeRecords = storeRecords;
      this.recoveryRequired = recoveryRequired;
      this.flightSnapshotPersisted = flightSnapshotPersisted;
      this.flightSnapshotHex = flightSnapshotHex;
      this.snapshotErrorCode = snapshotErrorCode;
    }

    /** 返回 incident store 是否恢复健康。 */
    public boolean storeHealthy() {
      return storeHealthy;
    }

    /** 返回 store 恢复错误码；健康时为空。 */
    public Optional<String> storeErrorCode() {
      return Optional.ofNullable(storeErrorCode);
    }

    /** 返回当前已提交 incident 数量。 */
    public long storeRecords() {
      return storeRecords;
    }

    /** 返回是否仍要求显式恢复。 */
    public boolean recoveryRequired() {
      return recoveryRequired;
    }

    /** 返回完整 flight 快照是否已落盘。 */
    public boolean flightSnapshotPersisted() {
      return flightSnapshotPersisted;
    }

    /** 返回稳定 flight 快照十六进制字节，供离线解析。 */
    public Optional<String> flightSnapshotHex() {
      return Optional.ofNullable(flightSnapshotHex);
    }

    /** 返回 flight 快照写入错误码；成功时为空。 */
    public Optional<String> snapshotErrorCode() {
      return Optional.ofNullable(snapshotErrorCode);
    }
  }
}
