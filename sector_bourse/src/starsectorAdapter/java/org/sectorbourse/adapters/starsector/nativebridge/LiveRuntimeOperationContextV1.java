/*
 * 文件职责：保存一次 live runtime 逻辑操作及单次尝试的不可变身份。
 * 边界与不变量：operationId 重试不变；attemptNumber 只允许正 u32，attemptId 按 Rust 同源规范派生。
 * 失败语义：非法来源、标识、逻辑键或尝试号立即拒绝，不生成部分上下文。
 * 线程与生命周期：纯值对象；请求传输在 owner 线程内读取并通过 JSON 传给 Rust。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.Optional;

/** 生产 live 请求的 operationId/attemptId 不可变上下文。 */
public final class LiveRuntimeOperationContextV1 {
  private static final ThreadLocal<LiveRuntimeOperationContextV1> CURRENT =
      new ThreadLocal<LiveRuntimeOperationContextV1>();
  private static final String OPERATION_DOMAIN = "SXB_OPERATION_ID_V1";
  private static final String ATTEMPT_DOMAIN = "SXB_ATTEMPT_ID_V1";
  private static final String INCIDENT_DOMAIN = "SXB_INCIDENT_ID_V1";
  private static final String OPERATION_PREFIX = "sxb-op-v1-";
  private static final String ATTEMPT_PREFIX = "sxb-attempt-v1-";
  private static final String INCIDENT_PREFIX = "sxb-incident-v1-";
  private static final long MAX_U32 = 0xffff_ffffL;
  private static final int MAX_OPERATION_BYTES = 160;
  private static final int MAX_ATTEMPT_BYTES = 128;
  private static final int MAX_INCIDENT_BYTES = 160;
  private static final int MAX_LOGICAL_KEY_BYTES = 256;
  private static final int MAX_FAILURE_CODE_BYTES = 96;

  static void setCurrent(LiveRuntimeOperationContextV1 context) {
    CURRENT.set(Objects.requireNonNull(context, "context"));
  }

  static void clearCurrent() {
    CURRENT.remove();
  }

  static LiveRuntimeOperationContextV1 current() {
    return CURRENT.get();
  }

  /** 稳定协议来源名称。 */
  public enum Origin {
    UI_CLICK,
    TICK,
    TIME_RATE_CHANGE,
    SAVE,
    LOAD,
    RESTART,
    MONTHLY_REPORT,
    OBSERVER,
    WALLET,
    DIVIDEND,
    FEE,
    SETTLEMENT
  }

  private final Origin origin;
  private final String operationId;
  private final long attemptNumber;
  private final String attemptId;
  private final String incidentId;

  private LiveRuntimeOperationContextV1(
      Origin origin, String operationId, long attemptNumber, String attemptId, String incidentId) {
    this.origin = Objects.requireNonNull(origin, "origin");
    this.operationId = requireVisible(operationId, MAX_OPERATION_BYTES, "operationId");
    if (attemptNumber <= 0L || attemptNumber > MAX_U32) {
      throw new IllegalArgumentException("attemptNumber must be in 1..u32::MAX");
    }
    this.attemptNumber = attemptNumber;
    this.attemptId = requireVisible(attemptId, MAX_ATTEMPT_BYTES, "attemptId");
    this.incidentId =
        incidentId == null ? null : requireVisible(incidentId, MAX_INCIDENT_BYTES, "incidentId");
  }

  /** 从来源与显式稳定逻辑键派生首次尝试。 */
  public static LiveRuntimeOperationContextV1 derive(Origin origin, String logicalKey) {
    Objects.requireNonNull(origin, "origin");
    String key = requireVisible(logicalKey, MAX_LOGICAL_KEY_BYTES, "logicalKey");
    String operationId = OPERATION_PREFIX + hashText(OPERATION_DOMAIN, origin.name(), key);
    return forAttempt(origin, operationId, 1L);
  }

  /** 为已有 operationId 构造指定尝试；首版只接受规范派生格式。 */
  public static LiveRuntimeOperationContextV1 forAttempt(
      Origin origin, String operationId, long attemptNumber) {
    Objects.requireNonNull(origin, "origin");
    String checked = requireVisible(operationId, MAX_OPERATION_BYTES, "operationId");
    if (!isV1Derived(checked, OPERATION_PREFIX)) {
      throw new IllegalArgumentException("operationId must use the v1 derived format");
    }
    String attemptId = deriveAttemptId(checked, attemptNumber);
    return new LiveRuntimeOperationContextV1(origin, checked, attemptNumber, attemptId, null);
  }

  static LiveRuntimeOperationContextV1 response(
      Origin origin, String operationId, long attemptNumber, String attemptId, String incidentId) {
    if (!isV1Derived(operationId, OPERATION_PREFIX)
        || !isV1Derived(attemptId, ATTEMPT_PREFIX)
        || incidentId == null
        || !isV1Derived(incidentId, INCIDENT_PREFIX)) {
      throw new IllegalArgumentException("operation context response prefixes are invalid");
    }
    return new LiveRuntimeOperationContextV1(
        origin, operationId, attemptNumber, attemptId, incidentId);
  }

  /** 按响应结果码复核 attempt 与 incident 的确定性派生关系。 */
  void validateResponse(String resultCode) {
    if (!forResult(resultCode).incidentId.equals(incidentId)) {
      throw new IllegalArgumentException("incidentId does not match operation result");
    }
  }

  /** 为当前操作与稳定结果码构造带派生 incidentId 的响应上下文。 */
  LiveRuntimeOperationContextV1 forResult(String resultCode) {
    String checkedResultCode = requireVisible(resultCode, MAX_FAILURE_CODE_BYTES, "resultCode");
    String derivedAttempt = deriveAttemptId(operationId, attemptNumber);
    if (!attemptId.equals(derivedAttempt)) {
      throw new IllegalArgumentException("attemptId does not match operation identity");
    }
    String derivedIncident =
        INCIDENT_PREFIX + hashText(INCIDENT_DOMAIN, operationId, checkedResultCode);
    return response(origin, operationId, attemptNumber, attemptId, derivedIncident);
  }

  /** 返回同一逻辑操作的下一次尝试。 */
  public LiveRuntimeOperationContextV1 retry() {
    if (attemptNumber >= MAX_U32) {
      throw new IllegalStateException("attemptNumber cannot be incremented beyond u32::MAX");
    }
    return forAttempt(origin, operationId, attemptNumber + 1L);
  }

  public Origin origin() {
    return origin;
  }

  public String operationId() {
    return operationId;
  }

  public long attemptNumber() {
    return attemptNumber;
  }

  public String attemptId() {
    return attemptId;
  }

  /** 响应或异常携带的稳定 incident 身份；请求侧为空。 */
  public Optional<String> incidentId() {
    return Optional.ofNullable(incidentId);
  }

  boolean matchesRequest(LiveRuntimeOperationContextV1 expected) {
    return origin == expected.origin
        && operationId.equals(expected.operationId)
        && attemptNumber == expected.attemptNumber
        && attemptId.equals(expected.attemptId);
  }

  private static String deriveAttemptId(String operationId, long attemptNumber) {
    if (attemptNumber <= 0L || attemptNumber > MAX_U32) {
      throw new IllegalArgumentException("attemptNumber must be in 1..u32::MAX");
    }
    CanonicalBytes output = new CanonicalBytes();
    output.text(ATTEMPT_DOMAIN);
    output.text(operationId);
    output.text("attemptNumber");
    output.u32(attemptNumber);
    return ATTEMPT_PREFIX + output.sha256Hex();
  }

  private static String hashText(String domain, String first, String second) {
    CanonicalBytes output = new CanonicalBytes();
    output.text(domain);
    output.text(first);
    output.text(second);
    return output.sha256Hex();
  }

  static String requireVisible(String value, int maximumBytes, String label) {
    Objects.requireNonNull(value, label);
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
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

  private static boolean isLowerHex64(String value) {
    if (value.length() != 64) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (!((current >= '0' && current <= '9') || (current >= 'a' && current <= 'f'))) {
        return false;
      }
    }
    return true;
  }

  private static boolean isV1Derived(String value, String prefix) {
    return value != null
        && value.startsWith(prefix)
        && isLowerHex64(value.substring(prefix.length()));
  }

  private static final class CanonicalBytes {
    private byte[] bytes = new byte[384];
    private int size;

    void text(String value) {
      byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
      u32(encoded.length);
      ensure(encoded.length);
      System.arraycopy(encoded, 0, bytes, size, encoded.length);
      size += encoded.length;
    }

    void u32(long value) {
      ensure(4);
      bytes[size++] = (byte) ((value >>> 24) & 0xffL);
      bytes[size++] = (byte) ((value >>> 16) & 0xffL);
      bytes[size++] = (byte) ((value >>> 8) & 0xffL);
      bytes[size++] = (byte) (value & 0xffL);
    }

    private void ensure(int extra) {
      int required = size + extra;
      if (required > bytes.length) {
        int next = Math.max(required, bytes.length * 2);
        bytes = java.util.Arrays.copyOf(bytes, next);
      }
    }

    String sha256Hex() {
      try {
        byte[] digest =
            MessageDigest.getInstance("SHA-256").digest(java.util.Arrays.copyOf(bytes, size));
        StringBuilder output = new StringBuilder(digest.length * 2);
        for (byte item : digest) {
          output.append(Character.forDigit((item >>> 4) & 0x0f, 16));
          output.append(Character.forDigit(item & 0x0f, 16));
        }
        return output.toString();
      } catch (NoSuchAlgorithmException failure) {
        throw new IllegalStateException("SHA-256 is unavailable", failure);
      }
    }
  }
}
