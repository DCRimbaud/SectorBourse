/*
 * 职责：承载 Rust 已判定的 live runtime 错误严重度、恢复动作、重试语义和订单原因。
 * 边界：只校验并转发 wire 值；不得按 diagnosticCode 重新猜测错误含义。
 * 失败语义：未知枚举、非可恢复错误却声明可重试或非法订单原因时拒绝构造。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.io.Serializable;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.sectorbourse.contracts.order.OrderReasonCode;
import sxb.protocol.ErrorContractV1T;
import sxb.protocol.ErrorRecoverability;
import sxb.protocol.ErrorSeverity;

/** Rust 返回给宿主的统一错误契约。 */
final class LiveRuntimeErrorContractV1 implements Serializable {
  private static final long serialVersionUID = 1L;

  /** 错误严重度；与 Rust wire 字符串一一对应。 */
  enum Severity {
    ERROR,
    CRITICAL
  }

  /** 宿主在失败后允许采取的最高恢复动作。 */
  enum Recoverability {
    RECOVERABLE,
    RECOVERY_REQUIRED,
    FATAL
  }

  private final Severity severity;
  private final Recoverability recoverability;
  private final boolean retryable;
  private final String playerMessageKey;
  private final String operationId;
  private final OrderReasonCode orderReasonCode;

  /**
   * 创建经一致性校验的 Rust 错误契约。
   *
   * @param severity wire 严重度
   * @param recoverability wire 恢复级别
   * @param retryable 同一业务操作是否可刷新观察后重试
   * @param playerMessageKey 稳定玩家文案键
   * @param operationId 错误响应操作标识
   * @param orderReasonCode 可选订单域原因码
   */
  LiveRuntimeErrorContractV1(
      Severity severity,
      Recoverability recoverability,
      boolean retryable,
      String playerMessageKey,
      String operationId,
      String orderReasonCode) {
    this.severity = Objects.requireNonNull(severity, "severity");
    this.recoverability = Objects.requireNonNull(recoverability, "recoverability");
    if (recoverability == Recoverability.RECOVERABLE && severity != Severity.ERROR) {
      throw new IllegalArgumentException("recoverable failure must use ERROR severity");
    }
    if (recoverability != Recoverability.RECOVERABLE && severity != Severity.CRITICAL) {
      throw new IllegalArgumentException("non-recoverable failure must use CRITICAL severity");
    }
    if (retryable && recoverability != Recoverability.RECOVERABLE) {
      throw new IllegalArgumentException("only recoverable failures may be retryable");
    }
    if (playerMessageKey == null || !playerMessageKey.matches("sxb\\.error\\.[a-z0-9_.]+")) {
      throw new IllegalArgumentException("invalid playerMessageKey");
    }
    if (operationId == null
        || !(operationId.startsWith("sxb-op-") || operationId.startsWith("sxb-host-"))
        || !operationId.matches("[A-Za-z0-9._:-]+")) {
      throw new IllegalArgumentException("invalid operationId");
    }
    this.retryable = retryable;
    this.playerMessageKey = playerMessageKey;
    this.operationId = operationId;
    if (orderReasonCode == null) {
      this.orderReasonCode = null;
    } else {
      if (recoverability != Recoverability.RECOVERABLE) {
        throw new IllegalArgumentException("non-recoverable failure must not carry order reason");
      }
      try {
        this.orderReasonCode = OrderReasonCode.valueOf(orderReasonCode);
      } catch (IllegalArgumentException failure) {
        throw new IllegalArgumentException("unknown order reason code", failure);
      }
    }
  }

  /** 从生成协议错误契约无损映射到宿主稳定错误枚举。 */
  static LiveRuntimeErrorContractV1 fromWire(ErrorContractV1T source) {
    if (source == null) {
      throw new IllegalArgumentException("typed error contract is missing");
    }
    Severity severity;
    if (source.getSeverity() == ErrorSeverity.ERROR) {
      severity = Severity.ERROR;
    } else if (source.getSeverity() == ErrorSeverity.CRITICAL) {
      severity = Severity.CRITICAL;
    } else {
      throw new IllegalArgumentException("unknown typed error severity");
    }
    Recoverability recoverability;
    if (source.getRecoverability() == ErrorRecoverability.RECOVERABLE) {
      recoverability = Recoverability.RECOVERABLE;
    } else if (source.getRecoverability() == ErrorRecoverability.RECOVERY_REQUIRED) {
      recoverability = Recoverability.RECOVERY_REQUIRED;
    } else if (source.getRecoverability() == ErrorRecoverability.FATAL) {
      recoverability = Recoverability.FATAL;
    } else {
      throw new IllegalArgumentException("unknown typed error recoverability");
    }
    return new LiveRuntimeErrorContractV1(
        severity,
        recoverability,
        source.getRetryable(),
        source.getPlayerMessageKey(),
        source.getOperationId(),
        source.getDomainReasonCode());
  }

  /** 返回 Rust 判定的错误严重度。 */
  Severity severity() {
    return severity;
  }

  /** 返回 Rust 判定的恢复级别。 */
  Recoverability recoverability() {
    return recoverability;
  }

  /** 返回相同业务操作是否可在刷新观察后重试。 */
  boolean retryable() {
    return retryable;
  }

  /** 返回稳定玩家文案键。 */
  String playerMessageKey() {
    return playerMessageKey;
  }

  /** 返回贯穿本次错误响应的操作标识。 */
  String operationId() {
    return operationId;
  }

  /** 返回可选订单域原因；非订单可恢复错误为空。 */
  Optional<OrderReasonCode> orderReasonCode() {
    return Optional.ofNullable(orderReasonCode);
  }

  /** 只有 Rust 明确标记为 RECOVERABLE 时才允许继续使用 authority。 */
  boolean isRecoverableCommandFailure() {
    return recoverability == Recoverability.RECOVERABLE;
  }

  /** Java 宿主状态 fence 在调用 Rust 前失败时使用；语义与 Rust 保持同一组稳定值。 */
  static LiveRuntimeErrorContractV1 hostStateFence() {
    return hostStateFence(LiveRuntimeOperationContextV1.current());
  }

  static LiveRuntimeErrorContractV1 hostStateFence(LiveRuntimeOperationContextV1 context) {
    return new LiveRuntimeErrorContractV1(
        Severity.ERROR,
        Recoverability.RECOVERABLE,
        true,
        "sxb.error.ui.stale_snapshot",
        operationId(context),
        OrderReasonCode.STALE_VERSION.name());
  }

  /** Java 宿主协议解析失败时使用；不得把半解析响应视为可继续 runtime。 */
  static LiveRuntimeErrorContractV1 hostProtocolFailure() {
    return hostProtocolFailure(LiveRuntimeOperationContextV1.current());
  }

  static LiveRuntimeErrorContractV1 hostProtocolFailure(LiveRuntimeOperationContextV1 context) {
    return hostFatal("sxb.error.ui.recovery_required", context);
  }

  /** Java 传输调用失败时使用；底层连接状态未知，必须 fail-closed。 */
  static LiveRuntimeErrorContractV1 hostTransportFailure() {
    return hostFatal("sxb.error.ui.recovery_required", null);
  }

  static LiveRuntimeErrorContractV1 hostTransportFailure(LiveRuntimeOperationContextV1 context) {
    return hostFatal("sxb.error.ui.recovery_required", context);
  }

  /** Java owner 线程或关闭状态检查失败时使用。 */
  static LiveRuntimeErrorContractV1 hostLifecycleFailure() {
    return hostFatal("sxb.error.ui.recovery_required", null);
  }

  /** Rust 结果无法无损映射到既有 DTO 时使用。 */
  static LiveRuntimeErrorContractV1 hostDomainMappingFailure() {
    return hostFatal("sxb.error.ui.inconsistent_snapshot", LiveRuntimeOperationContextV1.current());
  }

  private static LiveRuntimeErrorContractV1 hostFatal(
      String playerMessageKey, LiveRuntimeOperationContextV1 context) {
    return new LiveRuntimeErrorContractV1(
        Severity.CRITICAL,
        Recoverability.FATAL,
        false,
        playerMessageKey,
        operationId(context),
        null);
  }

  private static String operationId(LiveRuntimeOperationContextV1 context) {
    return context == null ? nextHostOperationId() : context.operationId();
  }

  private static String nextHostOperationId() {
    return "sxb-host-" + UUID.randomUUID();
  }
}
