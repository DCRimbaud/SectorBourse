/*
 * 职责：携带 native live client 的稳定诊断码、消息和可选 observation。
 * 边界：只表示边界/协议/fence 失败；不得用异常文本替代机器可读诊断。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1.ObservationV1;
import org.sectorbourse.contracts.order.OrderReasonCode;

/** 强类型 live-runtime 客户端抛出的 fail-closed 错误。 */
public final class LiveRuntimeClientException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /** 稳定的本地或原生诊断码。 */
  private final String diagnosticCode;

  /** 解析后的原生命令状态；本地失败时为空字符串。 */
  private final String nativeStatus;

  /** 可选原生诊断文本。 */
  private final String diagnostic;

  /** 原生错误携带时解析出的权威 observation。 */
  private final transient ObservationV1 observation;

  /** Rust 单源错误契约；宿主不得按诊断码重新分类。 */
  private final LiveRuntimeErrorContractV1 errorContract;

  /** 请求级 operationId/attemptId 上下文；旧兼容路径可能为空。 */
  private final transient LiveRuntimeOperationContextV1 operationContext;

  /**
   * 创建一个 fail-closed 客户端错误。
   *
   * @param diagnosticCode 稳定诊断码
   * @param nativeStatus 解析后的原生状态或空字符串
   * @param diagnostic 可选诊断文本
   * @param observation 可选已解析 observation
   * @param cause 可选原因
   * @param errorContract Rust 返回或宿主边界显式声明的错误契约
   */
  LiveRuntimeClientException(
      String diagnosticCode,
      String nativeStatus,
      String diagnostic,
      ObservationV1 observation,
      Throwable cause,
      LiveRuntimeErrorContractV1 errorContract) {
    this(
        diagnosticCode,
        nativeStatus,
        diagnostic,
        observation,
        cause,
        errorContract,
        inferContext(errorContract));
  }

  LiveRuntimeClientException(
      String diagnosticCode,
      String nativeStatus,
      String diagnostic,
      ObservationV1 observation,
      Throwable cause,
      LiveRuntimeErrorContractV1 errorContract,
      LiveRuntimeOperationContextV1 operationContext) {
    this(
        compactMessage(
            diagnosticCode,
            nativeStatus,
            diagnostic,
            resolveOperationContext(operationContext, diagnosticCode)),
        diagnosticCode,
        nativeStatus,
        diagnostic,
        observation,
        cause,
        errorContract,
        resolveOperationContext(operationContext, diagnosticCode));
  }

  private LiveRuntimeClientException(
      String message,
      String diagnosticCode,
      String nativeStatus,
      String diagnostic,
      ObservationV1 observation,
      Throwable cause,
      LiveRuntimeErrorContractV1 errorContract,
      LiveRuntimeOperationContextV1 operationContext) {
    super(message, cause);
    this.diagnosticCode = Objects.requireNonNull(diagnosticCode, "diagnosticCode");
    this.nativeStatus = nativeStatus == null ? "" : nativeStatus;
    this.diagnostic = diagnostic;
    this.observation = observation;
    this.errorContract = Objects.requireNonNull(errorContract, "errorContract");
    this.operationContext = operationContext;
  }

  private static String compactMessage(
      String diagnosticCode,
      String nativeStatus,
      String diagnostic,
      LiveRuntimeOperationContextV1 context) {
    StringBuilder message =
        new StringBuilder(Objects.requireNonNull(diagnosticCode, "diagnosticCode"));
    if (nativeStatus != null && !nativeStatus.trim().isEmpty()) {
      message.append(':').append(nativeStatus.trim());
    }
    if (diagnostic != null && !diagnostic.trim().isEmpty()) {
      message.append(':').append(diagnostic.trim());
    }
    if (context != null) {
      message
          .append(" [operationId=")
          .append(context.operationId())
          .append(" attemptId=")
          .append(context.attemptId())
          .append(" attempt=")
          .append(context.attemptNumber());
      if (context.incidentId().isPresent()) {
        message.append(" incidentId=").append(context.incidentId().get());
      }
      message.append(']');
    }
    return message.toString();
  }

  private static LiveRuntimeOperationContextV1 inferContext(LiveRuntimeErrorContractV1 contract) {
    LiveRuntimeOperationContextV1 current = LiveRuntimeOperationContextV1.current();
    if (current != null && current.operationId().equals(contract.operationId())) {
      return current;
    }
    return null;
  }

  private static LiveRuntimeOperationContextV1 resolveOperationContext(
      LiveRuntimeOperationContextV1 context, String diagnosticCode) {
    if (context == null || context.incidentId().isPresent()) {
      return context;
    }
    return context.forResult(diagnosticCode);
  }

  /**
   * 返回稳定诊断码。
   *
   * @return 稳定诊断码
   */
  public String diagnosticCode() {
    return diagnosticCode;
  }

  /**
   * 返回解析后的原生状态；本地失败时为空字符串。
   *
   * @return 解析后的原生状态或空字符串
   */
  public String nativeStatus() {
    return nativeStatus;
  }

  /**
   * 返回可选原生诊断文本。
   *
   * @return 可选诊断文本
   */
  public Optional<String> diagnostic() {
    return Optional.ofNullable(diagnostic);
  }

  /**
   * 返回失败携带的可选权威 observation。
   *
   * @return 可选已解析 observation
   */
  public Optional<ObservationV1> observation() {
    return Optional.ofNullable(observation);
  }

  /** 返回 Rust 判定的错误严重度名称。 */
  public String severity() {
    return errorContract.severity().name();
  }

  /** 返回 Rust 判定的恢复级别名称。 */
  public String recoverability() {
    return errorContract.recoverability().name();
  }

  /** 返回 Rust 判定是否允许刷新观察后重试。 */
  public boolean retryable() {
    return errorContract.retryable();
  }

  /** 返回稳定玩家文案键。 */
  public String playerMessageKey() {
    return errorContract.playerMessageKey();
  }

  /** 返回贯穿本次错误响应的操作标识。 */
  public String operationId() {
    return errorContract.operationId();
  }

  /** 返回请求级不可变操作上下文；旧兼容路径为空。 */
  public Optional<LiveRuntimeOperationContextV1> operationContext() {
    return Optional.ofNullable(operationContext);
  }

  /** 返回单次尝试标识；旧兼容路径为空。 */
  public Optional<String> attemptId() {
    return operationContext == null
        ? Optional.<String>empty()
        : Optional.of(operationContext.attemptId());
  }

  /** 返回单次尝试号；旧兼容路径为空。 */
  public OptionalLong attemptNumber() {
    return operationContext == null
        ? OptionalLong.empty()
        : OptionalLong.of(operationContext.attemptNumber());
  }

  /** 返回操作来源；旧兼容路径为空。 */
  public Optional<LiveRuntimeOperationContextV1.Origin> operationOrigin() {
    return operationContext == null
        ? Optional.<LiveRuntimeOperationContextV1.Origin>empty()
        : Optional.of(operationContext.origin());
  }

  /** 返回 Rust 响应派生的 incidentId；旧兼容路径为空。 */
  public Optional<String> incidentId() {
    return operationContext == null ? Optional.<String>empty() : operationContext.incidentId();
  }

  /** 返回 Rust 已判定的订单域原因码；非订单可恢复错误为空。 */
  public Optional<OrderReasonCode> orderReasonCode() {
    return errorContract.orderReasonCode();
  }

  /**
   * 判断当前失败是否只是命令级拒绝。
   *
   * @return true 表示 runtime 本身仍可继续使用，调用方不得关闭整个 authority
   */
  public boolean isRecoverableCommandFailure() {
    return errorContract.isRecoverableCommandFailure();
  }
}
