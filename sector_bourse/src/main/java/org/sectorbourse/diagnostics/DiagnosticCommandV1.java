/*
 * 职责：作为玩家只读诊断协议的薄 Java 投影，绑定 ABI140 无状态传输并严格解码原生结果。
 * 边界：不解析或规范化命令文本、不生成用法、报告或紧凑失败文本、不计算指纹；只保留命令身份、
 * 稳定枚举映射、请求字段投影和响应形状校验。
 * 失败语义：传输未绑定、响应缺字段/多字段/类型不符、未知状态或未知命令立即失败关闭；原生语法
 * 拒绝映射为 IllegalArgumentException，协议失败映射为 IllegalStateException。
 * 线程与生命周期：传输函数按进程级 volatile 引用读取，调用不缓存响应、句柄或业务状态。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.diagnostics;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

/** 稳定、无副作用的只读诊断命令投影。 */
public enum DiagnosticCommandV1 {
  CHECK("check", "sxb-check.txt", false),
  DUMP("dump", "sxb-dump.txt", true),
  RECOVER_INSPECT("recover-inspect", "sxb-recover-inspect.txt", false),
  RECOVER_EXPORT("recover-export", "sxb-recover-export.txt", true),
  HELP("help", "", false);

  private static final String NATIVE_SCHEMA_VERSION = "1";
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "command",
                  "text",
                  "fingerprint",
                  "diagnosticCode",
                  "errorMessage")));

  private static volatile UnaryOperator<String> nativeCall;

  private final String id;
  private final String fileName;
  private final boolean writesReport;

  DiagnosticCommandV1(String id, String fileName, boolean writesReport) {
    this.id = id;
    this.fileName = fileName;
    this.writesReport = writesReport;
  }

  /** 返回报告和诊断输出使用的稳定短命令标识。 */
  public String id() {
    return id;
  }

  /** 返回写出型命令的稳定宿主文件名；纯查询命令为空字符串。 */
  public String fileName() {
    return fileName;
  }

  /** 返回该命令是否需要宿主把报告原子写入 common 诊断目录。 */
  public boolean writesReport() {
    return writesReport;
  }

  /**
   * 通过无状态原生入口解析一条只读诊断命令。
   *
   * @param commandLine 玩家或外部适配器提交的原始命令文本
   * @return 原生规范化后的稳定命令
   */
  public static DiagnosticCommandV1 parse(String commandLine) {
    Objects.requireNonNull(commandLine, "commandLine");
    String request =
        "{\"schemaVersion\":"
            + NATIVE_SCHEMA_VERSION
            + ",\"operation\":\"PARSE_COMMAND\",\"commandLine\":"
            + encodeJsonString(commandLine)
            + "}";
    return invokeNative(request).requireResolvedCommand();
  }

  /** 返回由原生单源生成的固定单行帮助文本。 */
  public static String usage() {
    String request =
        "{\"schemaVersion\":" + NATIVE_SCHEMA_VERSION + ",\"operation\":\"COMMAND_USAGE\"}";
    return invokeNative(request).requireResolvedText();
  }

  /**
   * 绑定实际执行 ABI140 的无状态原生调用函数。
   *
   * @param call 接受严格请求 JSON 并返回严格响应 JSON 的函数
   */
  public static void bindNativeTransport(UnaryOperator<String> call) {
    nativeCall = Objects.requireNonNull(call, "call");
  }

  static NativeResponseV1 invokeNative(String requestJson) {
    UnaryOperator<String> call = nativeCall;
    if (call == null) {
      throw new IllegalStateException("diagnostic native transport is not bound");
    }
    String responseJson = call.apply(requestJson);
    if (responseJson == null) {
      throw new IllegalStateException("diagnostic native response is null");
    }
    return NativeResponseV1.parse(responseJson);
  }

  static String encodeJsonString(String value) {
    if (value == null) {
      return "null";
    }
    StringBuilder output = new StringBuilder(value.length() + 2);
    output.append('"');
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      switch (current) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (current < 0x20) {
            output.append("\\u");
            for (int shift = 12; shift >= 0; shift -= 4) {
              output.append("0123456789abcdef".charAt((current >> shift) & 0xf));
            }
          } else {
            output.append(current);
          }
      }
    }
    output.append('"');
    return output.toString();
  }

  /** ABI140 的严格响应投影；所有字段必须在场并满足当前状态形状。 */
  static final class NativeResponseV1 {
    private final String status;
    private final String command;
    private final String text;
    private final String fingerprint;
    private final String diagnosticCode;
    private final String errorMessage;

    private NativeResponseV1(
        String status,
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

    static NativeResponseV1 parse(String responseJson) {
      Map<String, Object> fields;
      try {
        fields = StrictJson.parseObject(responseJson);
      } catch (IllegalArgumentException failure) {
        throw invalidResponse("malformed JSON", failure);
      }
      if (!fields.keySet().equals(RESPONSE_FIELDS)) {
        throw invalidResponse("unexpected field set", null);
      }
      long schemaVersion = requireLong(fields, "schemaVersion");
      if (schemaVersion != 1L) {
        throw invalidResponse("unsupported schemaVersion", null);
      }
      String status = requireString(fields, "status");
      String command = optionalString(fields, "command");
      String text = optionalString(fields, "text");
      String fingerprint = optionalString(fields, "fingerprint");
      String diagnosticCode = optionalString(fields, "diagnosticCode");
      String errorMessage = optionalString(fields, "errorMessage");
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
      if ("REJECTED".equals(status)) {
        throw new IllegalArgumentException(errorMessage);
      }
      requireSuccessfulStatus("command");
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
      requireSuccessfulStatus("text");
      if (command != null || text == null || fingerprint != null) {
        throw invalidResponse("unexpected text result shape", null);
      }
      return text;
    }

    FailureDiagnosticV1 requireResolvedFailure() {
      requireSuccessfulStatus("failure");
      if (command != null || text == null || fingerprint == null) {
        throw invalidResponse("unexpected failure result shape", null);
      }
      return new FailureDiagnosticV1(text, fingerprint);
    }

    private void requireSuccessfulStatus(String operation) {
      if (!"RESOLVED".equals(status)) {
        throw new IllegalStateException(
            "diagnostic native "
                + operation
                + " failed: status="
                + status
                + " diagnostic="
                + diagnosticCode);
      }
    }

    private static void validateShape(
        String status,
        String command,
        String text,
        String fingerprint,
        String diagnosticCode,
        String errorMessage) {
      if ("RESOLVED".equals(status)) {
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
      if ("REJECTED".equals(status)) {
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
      if ("INVALID_INPUT".equals(status)) {
        if (command != null
            || text != null
            || fingerprint != null
            || diagnosticCode == null
            || errorMessage != null) {
          throw invalidResponse("invalid-input response has invalid fields", null);
        }
        return;
      }
      throw invalidResponse("unknown status enum", null);
    }

    private static long requireLong(Map<String, Object> fields, String name) {
      Object value = fields.get(name);
      if (!(value instanceof Long)) {
        throw invalidResponse(name + " must be an integer", null);
      }
      return ((Long) value).longValue();
    }

    private static String requireString(Map<String, Object> fields, String name) {
      Object value = fields.get(name);
      if (!(value instanceof String) || ((String) value).isEmpty()) {
        throw invalidResponse(name + " must be a non-empty string", null);
      }
      return (String) value;
    }

    private static String optionalString(Map<String, Object> fields, String name) {
      Object value = fields.get(name);
      if (value == null || value instanceof String) {
        return (String) value;
      }
      throw invalidResponse(name + " must be a string or null", null);
    }

    private static boolean isDiagnosticCode(String value) {
      for (int index = 0; index < value.length(); index++) {
        char current = value.charAt(index);
        if (!((current >= 'A' && current <= 'Z')
            || (current >= '0' && current <= '9')
            || current == '-')) {
          return false;
        }
      }
      return !value.isEmpty();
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
