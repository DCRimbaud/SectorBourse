/*
 * 职责：作为玩家只读诊断协议的薄 Java 投影，绑定 ABI140 typed 传输并严格解码原生结果。
 * 边界：不解析或规范化命令文本，不生成报告或紧凑失败文本，不计算指纹。
 * 失败语义：传输未绑定、响应缺字段、未知状态或命令立即 fail closed；原生语法拒绝映射为 IllegalArgumentException。
 * 线程与生命周期：传输函数按进程级 volatile 引用读取，调用不缓存响应、句柄或业务状态。
 */
package org.sectorbourse.diagnostics;

import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDiagnosticReportRequestV1KindV1;
import sxb.protocol.SxbOp140ResolveDiagnosticsRequestV1T;
import sxb.protocol.SxbOp140ResolveDiagnosticsResultV1T;

/** 稳定、无副作用的只读诊断命令投影。 */
public enum DiagnosticCommandV1 {
  CHECK("check", "sxb-check.txt", false),
  DUMP("dump", "sxb-dump.txt", true),
  RECOVER_INSPECT("recover-inspect", "sxb-recover-inspect.txt", false),
  RECOVER_EXPORT("recover-export", "sxb-recover-export.txt", true),
  HELP("help", "", false);

  private static final long SCHEMA_VERSION = 1L;

  @FunctionalInterface
  public interface NativeTransport {
    ResponseEnvelopeV1T invoke(SxbOp140ResolveDiagnosticsRequestV1T request);
  }

  private static volatile NativeTransport nativeTransport;

  private final String id;
  private final String fileName;
  private final boolean writesReport;

  DiagnosticCommandV1(String id, String fileName, boolean writesReport) {
    this.id = id;
    this.fileName = fileName;
    this.writesReport = writesReport;
  }

  public String id() {
    return id;
  }

  public String fileName() {
    return fileName;
  }

  public boolean writesReport() {
    return writesReport;
  }

  public static DiagnosticCommandV1 parse(String commandLine) {
    Objects.requireNonNull(commandLine, "commandLine");
    SxbOp140ResolveDiagnosticsRequestV1T request = new SxbOp140ResolveDiagnosticsRequestV1T();
    request.setTag(SxbDiagnosticReportRequestV1KindV1.ParseCommand);
    request.setSchemaVersion(SCHEMA_VERSION);
    request.setCommandLine(commandLine);
    return invokeNative(request).requireResolvedCommand();
  }

  public static String usage() {
    SxbOp140ResolveDiagnosticsRequestV1T request = new SxbOp140ResolveDiagnosticsRequestV1T();
    request.setTag(SxbDiagnosticReportRequestV1KindV1.CommandUsage);
    request.setSchemaVersion(SCHEMA_VERSION);
    return invokeNative(request).requireResolvedText();
  }

  /** 绑定实际执行 ABI140 的无状态 typed 原生调用函数。 */
  public static void bindNativeTransport(NativeTransport transport) {
    nativeTransport = Objects.requireNonNull(transport, "transport");
  }

  static NativeResponseV1 invokeNative(SxbOp140ResolveDiagnosticsRequestV1T request) {
    NativeTransport transport = nativeTransport;
    if (transport == null) {
      throw new IllegalStateException("diagnostic native transport is not bound");
    }
    ResponseEnvelopeV1T response;
    try {
      response = transport.invoke(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("diagnostic native call failed", failure);
    }
    return NativeResponseV1.parse(response);
  }

  /** ABI140 的严格响应投影。 */
  static final class NativeResponseV1 {
    private final int status;
    private final String command;
    private final String text;
    private final String fingerprint;
    private final String diagnosticCode;
    private final String errorMessage;

    private NativeResponseV1(
        int status,
        String command,
        String text,
        String fingerprint,
        String diagnosticCode,
        String errorMessage) {
      this.status = status;
      this.command = command;
      this.text = text;
      this.fingerprint = fingerprint;
      this.diagnosticCode = diagnosticCode;
      this.errorMessage = errorMessage;
    }

    static NativeResponseV1 parse(ResponseEnvelopeV1T response) {
      if (response == null) {
        throw invalidResponse("response envelope is null", null);
      }
      int status = response.getStatus();
      if (status != LiveStatus.RESOLVED
          && status != LiveStatus.REJECTED
          && status != LiveStatus.INVALID_INPUT) {
        throw invalidResponse("unknown status enum", null);
      }
      SxbOp140ResolveDiagnosticsResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp140(response);
      String command = optionalString(result.getCommand(), "command");
      String text = optionalString(result.getText(), "text");
      String fingerprint = optionalString(result.getFingerprint(), "fingerprint");
      String diagnosticCode = optionalString(response.getDiagnosticCode(), "diagnosticCode");
      String errorMessage = optionalString(result.getErrorMessage(), "errorMessage");
      if (diagnosticCode != null && !isDiagnosticCode(diagnosticCode)) {
        throw invalidResponse("diagnosticCode is noncanonical", null);
      }
      if (fingerprint != null && !isLowerHex8(fingerprint)) {
        throw invalidResponse("fingerprint is noncanonical", null);
      }
      validateShape(status, command, text, fingerprint, diagnosticCode, errorMessage);
      return new NativeResponseV1(status, command, text, fingerprint, diagnosticCode, errorMessage);
    }

    DiagnosticCommandV1 requireResolvedCommand() {
      if (status == LiveStatus.REJECTED) {
        throw new IllegalArgumentException(errorMessage);
      }
      requireSuccessfulStatus();
      if (command == null || text != null || fingerprint != null) {
        throw invalidResponse("unexpected command result shape", null);
      }
      switch (command) {
        case "CHECK":
          return DiagnosticCommandV1.CHECK;
        case "DUMP":
          return DiagnosticCommandV1.DUMP;
        case "RECOVER_INSPECT":
          return DiagnosticCommandV1.RECOVER_INSPECT;
        case "RECOVER_EXPORT":
          return DiagnosticCommandV1.RECOVER_EXPORT;
        case "HELP":
          return DiagnosticCommandV1.HELP;
        default:
          throw invalidResponse("unknown command enum", null);
      }
    }

    String requireResolvedText() {
      requireSuccessfulStatus();
      if (command != null || text == null || fingerprint != null) {
        throw invalidResponse("unexpected text result shape", null);
      }
      return text;
    }

    FailureDiagnosticV1 requireResolvedFailure() {
      requireSuccessfulStatus();
      if (command != null || text == null || fingerprint == null) {
        throw invalidResponse("unexpected failure result shape", null);
      }
      return new FailureDiagnosticV1(text, fingerprint);
    }

    private void requireSuccessfulStatus() {
      if (status != LiveStatus.RESOLVED) {
        throw new IllegalStateException(
            "diagnostic native operation failed: status="
                + status
                + " diagnostic="
                + diagnosticCode);
      }
    }

    private static void validateShape(
        int status,
        String command,
        String text,
        String fingerprint,
        String diagnosticCode,
        String errorMessage) {
      if (status == LiveStatus.RESOLVED) {
        if (diagnosticCode != null || errorMessage != null) {
          throw invalidResponse("resolved response carries error fields", null);
        }
        boolean commandShape = command != null && text == null && fingerprint == null;
        boolean textShape =
            command == null
                && text != null
                && !text.isEmpty()
                && (fingerprint == null || isLowerHex8(fingerprint));
        if (!commandShape && !textShape) {
          throw invalidResponse("resolved response has ambiguous payload", null);
        }
        return;
      }
      if (status == LiveStatus.REJECTED) {
        if (command != null
            || text != null
            || fingerprint != null
            || diagnosticCode == null
            || errorMessage == null
            || errorMessage.isEmpty()) {
          throw invalidResponse("rejected response has invalid fields", null);
        }
        return;
      }
      if (command != null
          || text != null
          || fingerprint != null
          || diagnosticCode == null
          || errorMessage != null) {
        throw invalidResponse("invalid-input response has invalid fields", null);
      }
    }

    private static String optionalString(String value, String name) {
      if (value == null) {
        return null;
      }
      if (name.equals("command") || name.equals("diagnosticCode")) {
        if (value.isEmpty()) {
          throw invalidResponse(name + " must be a non-empty string", null);
        }
      }
      return value;
    }

    private static boolean isDiagnosticCode(String value) {
      if (value.isEmpty()) {
        return false;
      }
      for (int index = 0; index < value.length(); index++) {
        char current = value.charAt(index);
        if (!((current >= 'A' && current <= 'Z')
            || (current >= '0' && current <= '9')
            || current == '-')) {
          return false;
        }
      }
      return true;
    }

    private static boolean isLowerHex8(String value) {
      if (value.length() != 8) {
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

    private static IllegalStateException invalidResponse(String detail, Throwable cause) {
      return new IllegalStateException("diagnostic native response is invalid: " + detail, cause);
    }
  }

  /** 原生紧凑失败摘要的严格文本与指纹投影。 */
  static final class FailureDiagnosticV1 {
    private final String text;
    private final String fingerprint;

    private FailureDiagnosticV1(String text, String fingerprint) {
      this.text = text;
      this.fingerprint = fingerprint;
    }

    String text() {
      return text;
    }

    String fingerprint() {
      return fingerprint;
    }
  }
}
