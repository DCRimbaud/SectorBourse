/*
 * 职责：作为单个 Campaign 会话的诊断 ABI 薄客户端，严格打开、捕获、刷盘并关闭 Rust 诊断句柄。
 * 边界：只持有本会话句柄与 owner 线程，不解析 incident 文本、不计算哈希、不记录跨战役静态状态；
 * 请求由确定性 JSON writer 构造，响应逐字段严格解析，未知字段或类型漂移立即拒绝。
 * 失败语义：磁盘、原生传输或解析失败只返回空结果并保存稳定错误码，不向交易或宿主调用传播。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

/** Campaign 会话独占的 Rust 生产诊断句柄薄客户端。 */
public final class StarsectorDiagnosticIncidentSessionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> ENVELOPE_FIELDS =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList("status", "diagnosticCode", "diagnostic", "handleId", "result")));
  private static final Set<String> CAPTURE_RESULT_FIELDS =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList(
                  "incidentId",
                  "occurrenceCount",
                  "firstSeenUnixMillis",
                  "lastSeenUnixMillis",
                  "storeSequence",
                  "evictedSequences",
                  "storeRecords",
                  "flightAcceptedCount",
                  "flightDroppedCount",
                  "flightRetainedCount",
                  "flightAnomalies",
                  "flightSnapshot",
                  "snapshotErrorCode")));
  private static final Set<String> OPEN_RESULT_FIELDS =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList(
                  "sessionId",
                  "rootPath",
                  "storeMaxFiles",
                  "storeMaxBytes",
                  "flightCapacity",
                  "actionRingCapacity")));
  private static final Set<String> FLUSH_RESULT_FIELDS =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList(
                  "storeHealthy",
                  "storeErrorCode",
                  "storeRecords",
                  "recoveryRequired",
                  "flightSnapshot",
                  "flightSnapshotHex",
                  "snapshotErrorCode")));
  private static final Set<String> SNAPSHOT_FIELDS =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList(
                  "capacity",
                  "retainedCount",
                  "acceptedCount",
                  "droppedCount",
                  "encodedBytes",
                  "sha256")));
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
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(SCHEMA_VERSION));
    request.put("sessionId", sessionId);
    request.put("rootPath", rootPath);
    request.put("gameVersion", gameVersion);
    request.put("locale", locale);
    request.put("modVersion", modVersion);
    request.put("developerMode", Boolean.valueOf(developerMode));
    try {
      EnvelopeV1 envelope = parseEnvelope(transport.open(LiveRuntimeJsonWriteV1.write(request)));
      if (!"OPENED".equals(envelope.status)) {
        return unavailable(transport, envelope.diagnosticCode);
      }
      if (envelope.handleId == null || envelope.handleId.longValue() <= 0L) {
        return unavailable(transport, "SXB-DIAG-RESPONSE");
      }
      long openedHandleId = envelope.handleId.longValue();
      try {
        validateOpenResult(envelope.result);
        if (!sessionId.equals(envelope.result.get("sessionId"))
            || !rootPath.equals(envelope.result.get("rootPath"))) {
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
      EnvelopeV1 envelope =
          parseEnvelope(transport.capture(handleId, LiveRuntimeJsonWriteV1.write(request.toMap())));
      if (!"CAPTURED".equals(envelope.status)) {
        lastErrorCode =
            envelope.diagnosticCode == null ? "SXB-DIAG-REJECTED" : envelope.diagnosticCode;
        return Optional.empty();
      }
      requireResponseHandle(envelope);
      return Optional.of(parseCaptureResult(envelope.result));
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
      EnvelopeV1 envelope = parseEnvelope(transport.flush(handleId, schemaRequestJson()));
      if (!"FLUSHED".equals(envelope.status)) {
        lastErrorCode =
            envelope.diagnosticCode == null ? "SXB-DIAG-REJECTED" : envelope.diagnosticCode;
        return Optional.empty();
      }
      requireResponseHandle(envelope);
      return Optional.of(parseFlushResult(envelope.result));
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
      EnvelopeV1 envelope = parseEnvelope(transport.close(current, schemaRequestJson()));
      if (envelope.handleId == null || envelope.handleId.longValue() != current) {
        throw invalidResponse("close response handle differs from pending close handle");
      }
      if ("CLOSED".equals(envelope.status)) {
        pendingCloseHandleId = 0L;
        return;
      }
      if (!"ERROR".equals(envelope.status)) {
        throw invalidResponse("close response status is invalid");
      }
      String code =
          envelope.diagnosticCode == null || envelope.diagnosticCode.isEmpty()
              ? "SXB-DIAG-CLOSE"
              : envelope.diagnosticCode;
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

  private void requireResponseHandle(EnvelopeV1 envelope) {
    if (envelope.handleId == null || envelope.handleId.longValue() != handleId) {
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
      EnvelopeV1 envelope = parseEnvelope(transport.close(handleId, schemaRequestJson()));
      if (envelope.handleId == null || envelope.handleId.longValue() != handleId) {
        return false;
      }
      if ("CLOSED".equals(envelope.status)) {
        return true;
      }
      return "ERROR".equals(envelope.status)
          && envelope.diagnosticCode != null
          && nativeCloseReleasedHandle(envelope.diagnosticCode);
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

  private static String schemaRequestJson() {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("schemaVersion", Long.valueOf(SCHEMA_VERSION));
    return LiveRuntimeJsonWriteV1.write(request);
  }

  private static EnvelopeV1 parseEnvelope(String source) {
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(source);
    } catch (IllegalArgumentException failure) {
      throw invalidResponse("diagnostic response is not a strict JSON object", failure);
    }
    requireExactFields(root, ENVELOPE_FIELDS, "diagnostic envelope");
    String status = requireString(root, "status");
    String diagnosticCode = optionalString(root, "diagnosticCode");
    String diagnostic = optionalString(root, "diagnostic");
    Long handleId = optionalPositiveLong(root, "handleId");
    Map<String, Object> result = optionalObject(root, "result", "diagnostic envelope");
    boolean success =
        "OPENED".equals(status)
            || "CAPTURED".equals(status)
            || "FLUSHED".equals(status)
            || "CLOSED".equals(status);
    if (success) {
      if (diagnosticCode != null || diagnostic != null || handleId == null) {
        throw invalidResponse("success envelope carries error fields or lacks handleId", null);
      }
      if ("CLOSED".equals(status) && result != null) {
        throw invalidResponse("closed envelope carries a result", null);
      }
      if (!"CLOSED".equals(status) && result == null) {
        throw invalidResponse("success envelope lacks result", null);
      }
      return new EnvelopeV1(status, null, null, handleId, result);
    }
    if (!"ERROR".equals(status)
        || diagnosticCode == null
        || diagnosticCode.isEmpty()
        || diagnostic == null
        || diagnostic.isEmpty()
        || result != null) {
      throw invalidResponse("error envelope shape is invalid", null);
    }
    return new EnvelopeV1(status, diagnosticCode, diagnostic, handleId, null);
  }

  private static CaptureResultV1 parseCaptureResult(Map<String, Object> result) {
    if (result == null) {
      throw invalidResponse("capture result is missing", null);
    }
    requireExactFields(result, CAPTURE_RESULT_FIELDS, "capture result");
    String incidentId = requireString(result, "incidentId");
    long occurrenceCount = requirePositiveLong(result, "occurrenceCount");
    long firstSeen = requireNonNegativeLong(result, "firstSeenUnixMillis");
    long lastSeen = requireNonNegativeLong(result, "lastSeenUnixMillis");
    if (lastSeen < firstSeen) {
      throw invalidResponse("capture result time range is invalid", null);
    }
    long storeSequence = requirePositiveLong(result, "storeSequence");
    requirePositiveLongList(result, "evictedSequences");
    requireNonNegativeLong(result, "storeRecords");
    requireUnsignedDecimalString(result, "flightAcceptedCount");
    requireUnsignedDecimalString(result, "flightDroppedCount");
    requireNonNegativeLong(result, "flightRetainedCount");
    requireNonNegativeLong(result, "flightAnomalies");
    SnapshotV1 snapshot = optionalSnapshot(result, "flightSnapshot");
    String snapshotErrorCode = optionalString(result, "snapshotErrorCode");
    if ((snapshot == null) == (snapshotErrorCode == null)) {
      throw invalidResponse("capture snapshot result must be exactly success or error");
    }
    return new CaptureResultV1(
        incidentId, occurrenceCount, firstSeen, lastSeen, storeSequence, snapshot != null);
  }

  private static void validateOpenResult(Map<String, Object> result) {
    if (result == null) {
      throw invalidResponse("open result is missing");
    }
    requireExactFields(result, OPEN_RESULT_FIELDS, "open result");
    requireString(result, "sessionId");
    requireString(result, "rootPath");
    requirePositiveLong(result, "storeMaxFiles");
    requirePositiveLong(result, "storeMaxBytes");
    requirePositiveLong(result, "flightCapacity");
    requirePositiveLong(result, "actionRingCapacity");
  }

  private static FlushResultV1 parseFlushResult(Map<String, Object> result) {
    if (result == null) {
      throw invalidResponse("flush result is missing", null);
    }
    requireExactFields(result, FLUSH_RESULT_FIELDS, "flush result");
    boolean storeHealthy = requireBoolean(result, "storeHealthy");
    String storeErrorCode = optionalString(result, "storeErrorCode");
    if (storeErrorCode != null && storeErrorCode.isEmpty()) {
      throw invalidResponse("storeErrorCode must be non-empty when present");
    }
    long storeRecords = requireNonNegativeLong(result, "storeRecords");
    boolean recoveryRequired = requireBoolean(result, "recoveryRequired");
    if (storeHealthy != (storeErrorCode == null && !recoveryRequired)) {
      throw invalidResponse("flush store health fields are inconsistent");
    }
    SnapshotV1 snapshot = optionalSnapshot(result, "flightSnapshot");
    String snapshotHex = optionalString(result, "flightSnapshotHex");
    String snapshotErrorCode = optionalString(result, "snapshotErrorCode");
    if (snapshot != null) {
      if (snapshotHex == null || snapshotHex.isEmpty() || snapshotErrorCode != null) {
        throw invalidResponse("flush snapshot success requires hex and no error");
      }
      requireLowerHex(snapshotHex, "flightSnapshotHex");
    } else if (snapshotHex != null || snapshotErrorCode == null || snapshotErrorCode.isEmpty()) {
      throw invalidResponse("flush snapshot failure requires error code and no hex");
    }
    return new FlushResultV1(
        storeHealthy,
        storeErrorCode,
        storeRecords,
        recoveryRequired,
        snapshot != null,
        snapshotHex,
        snapshotErrorCode);
  }

  private static SnapshotV1 optionalSnapshot(Map<String, Object> fields, String key) {
    Map<String, Object> value = optionalObject(fields, key, "result");
    if (value == null) {
      return null;
    }
    requireExactFields(value, SNAPSHOT_FIELDS, "snapshot metadata");
    long capacity = requirePositiveLong(value, "capacity");
    long retained = requireNonNegativeLong(value, "retainedCount");
    if (retained > capacity) {
      throw invalidResponse("snapshot retained count exceeds capacity", null);
    }
    requireUnsignedDecimalString(value, "acceptedCount");
    requireUnsignedDecimalString(value, "droppedCount");
    requireNonNegativeLong(value, "encodedBytes");
    String sha256 = requireString(value, "sha256");
    requireLowerHex(sha256, "snapshot sha256");
    if (sha256.length() != 64) {
      throw invalidResponse("snapshot sha256 length is invalid", null);
    }
    return new SnapshotV1(capacity, retained, sha256);
  }

  private static void requireExactFields(
      Map<String, Object> fields, Set<String> expected, String label) {
    if (!fields.keySet().equals(expected)) {
      throw invalidResponse(label + " field set differs", null);
    }
  }

  private static String requireString(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw invalidResponse(key + " must be a non-empty string", null);
    }
    return (String) value;
  }

  private static String optionalString(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (value == null) {
      return null;
    }
    if (!(value instanceof String)) {
      throw invalidResponse(key + " must be a string or null", null);
    }
    return (String) value;
  }

  private static long requirePositiveLong(Map<String, Object> fields, String key) {
    long value = requireLong(fields, key);
    if (value <= 0L) {
      throw invalidResponse(key + " must be positive", null);
    }
    return value;
  }

  private static long requireNonNegativeLong(Map<String, Object> fields, String key) {
    long value = requireLong(fields, key);
    if (value < 0L) {
      throw invalidResponse(key + " must be non-negative", null);
    }
    return value;
  }

  private static Long optionalPositiveLong(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (value == null) {
      return null;
    }
    if (!(value instanceof Long) || ((Long) value).longValue() <= 0L) {
      throw invalidResponse(key + " must be a positive integer or null", null);
    }
    return (Long) value;
  }

  private static long requireLong(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (!(value instanceof Long)) {
      throw invalidResponse(key + " must be an integer", null);
    }
    return ((Long) value).longValue();
  }

  private static boolean requireBoolean(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (!(value instanceof Boolean)) {
      throw invalidResponse(key + " must be boolean", null);
    }
    return ((Boolean) value).booleanValue();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> optionalObject(
      Map<String, Object> fields, String key, String label) {
    Object value = fields.get(key);
    if (value == null) {
      return null;
    }
    if (!(value instanceof Map)) {
      throw invalidResponse(label + "." + key + " must be an object or null", null);
    }
    return (Map<String, Object>) value;
  }

  private static void requirePositiveLongList(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (!(value instanceof List)) {
      throw invalidResponse(key + " must be an array", null);
    }
    for (Object item : (List<?>) value) {
      if (!(item instanceof Long) || ((Long) item).longValue() <= 0L) {
        throw invalidResponse(key + " contains a non-positive entry", null);
      }
    }
  }

  private static void requireUnsignedDecimalString(Map<String, Object> fields, String key) {
    String value = requireString(fields, key);
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current < '0' || current > '9') {
        throw invalidResponse(key + " must contain decimal digits", null);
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

  private static IllegalStateException invalidResponse(String detail, Throwable cause) {
    return new IllegalStateException("diagnostic ABI response is invalid: " + detail, cause);
  }

  private static IllegalStateException invalidResponse(String detail) {
    return invalidResponse(detail, null);
  }

  /** 四个诊断 ABI 操作的薄传输接口。 */
  interface Transport {
    String open(String requestJson);

    String capture(long handleId, String requestJson);

    String flush(long handleId, String requestJson);

    String close(long handleId, String requestJson);
  }

  private static final class NativeTransport implements Transport {
    @Override
    public String open(String requestJson) {
      return SectorBourseNativeBridge.openDiagnosticSession(requestJson);
    }

    @Override
    public String capture(long handleId, String requestJson) {
      return SectorBourseNativeBridge.captureDiagnosticIncident(handleId, requestJson);
    }

    @Override
    public String flush(long handleId, String requestJson) {
      return SectorBourseNativeBridge.flushDiagnosticSession(handleId, requestJson);
    }

    @Override
    public String close(long handleId, String requestJson) {
      return SectorBourseNativeBridge.closeDiagnosticSession(handleId, requestJson);
    }
  }

  private static final class EnvelopeV1 {
    final String status;
    final String diagnosticCode;
    final String diagnostic;
    final Long handleId;
    final Map<String, Object> result;

    EnvelopeV1(
        String status,
        String diagnosticCode,
        String diagnostic,
        Long handleId,
        Map<String, Object> result) {
      this.status = status;
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
      this.handleId = handleId;
      this.result = result;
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

    Map<String, Object> toMap() {
      Map<String, Object> request = new LinkedHashMap<String, Object>();
      request.put("schemaVersion", Long.valueOf(SCHEMA_VERSION));
      request.put("incidentKey", incidentKey);
      request.put("boundary", boundary);
      request.put("action", action);
      request.put("outcomeCode", outcomeCode);
      request.put("reasonCode", reasonCode);
      request.put("playerMessageKey", playerMessageKey);
      request.put("severity", severity);
      request.put("recoverability", recoverability);
      request.put("businessStateEffect", businessStateEffect);
      request.put("retryable", Boolean.valueOf(retryable));
      request.put("idempotentReplay", Boolean.valueOf(idempotentReplay));
      request.put("sameOperationIdRequired", Boolean.valueOf(sameOperationIdRequired));
      request.put("summary", summary);
      request.put("operationId", operationId);
      request.put("attemptNumber", Long.valueOf(attemptNumber));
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
