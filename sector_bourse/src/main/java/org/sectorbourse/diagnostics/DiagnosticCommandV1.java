/*
 * 职责：作为玩家只读诊断协议的薄 Java 投影，绑定 ABI140 typed 传输并还原原生结果。
 * 边界：命令解析、用法文本、报告与紧凑失败指纹均由 Rust 持有；Java 只保留宿主文件元数据与协议传输。
 * 失败语义：传输未绑定、未知状态、缺失结果或未知命令枚举立即 fail closed。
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

  /** 执行诊断命令并返回 ABI140 响应的原生调用。 */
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

  /** ABI140 的生成结果投影。 */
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
        throw invalidResponse("response envelope is null");
      }
      int status = response.getStatus();
      if (status != LiveStatus.RESOLVED
          && status != LiveStatus.REJECTED
          && status != LiveStatus.INVALID_INPUT) {
        throw invalidResponse("unknown status enum");
      }
      SxbOp140ResolveDiagnosticsResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp140(response);
      return new NativeResponseV1(
          status,
          result.getCommand(),
          result.getText(),
          result.getFingerprint(),
          response.getDiagnosticCode(),
          result.getErrorMessage());
    }

    DiagnosticCommandV1 requireResolvedCommand() {
      if (status == LiveStatus.REJECTED) {
        if (errorMessage == null || errorMessage.isEmpty()) {
          throw invalidResponse("rejected response lacks an error message");
        }
        throw new IllegalArgumentException(errorMessage);
      }
      requireSuccessfulStatus();
      if (command == null || command.isEmpty()) {
        throw invalidResponse("command result is missing");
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
          throw invalidResponse("unknown command enum");
      }
    }

    String requireResolvedText() {
      requireSuccessfulStatus();
      if (text == null) {
        throw invalidResponse("text result is missing");
      }
      return text;
    }

    FailureDiagnosticV1 requireResolvedFailure() {
      requireSuccessfulStatus();
      if (text == null || fingerprint == null) {
        throw invalidResponse("failure result is incomplete");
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

    private static IllegalStateException invalidResponse(String detail) {
      return new IllegalStateException("diagnostic native response is invalid: " + detail);
    }
  }

  /** 原生紧凑失败摘要的文本与指纹投影。 */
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
