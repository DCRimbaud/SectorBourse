/*
 * 职责：把异常在输出点直接编码成固定长度的稳定错误码，不构造完整日志文本。
 * 输入/输出：调用点错误码、阶段和异常类型链，输出短 ASCII 记录。
 * 边界：不读取异常消息、不调用 getStackTrace、不复制完整堆栈、不运行压缩器。
 * 失败语义：异常为空时仍输出调用点错误码；任何不可识别类型使用稳定哈希码。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.diagnostics;

import java.util.Locale;

/**
 * 源头预编码异常记录。
 *
 * <p>错误现场由调用点错误码和阶段码定位；异常只保留类型链，因此每条日志固定几十字节。错误码是压缩后的信息索引， 对应代码中的明确失败分支，不在错误路径生成完整消息或堆栈。
 */
public final class CompactFailureDiagnosticV1 {
  /** 单条预编码记录的安全上限。 */
  public static final int MAX_FORMAT_CHARS = 96;

  private static final int MAX_CAUSE_DEPTH = 4;

  private CompactFailureDiagnosticV1() {}

  /**
   * 直接生成短诊断，不触发异常文本或堆栈遍历。
   *
   * @param code 稳定调用点错误码
   * @param context 阶段或操作码
   * @param failure 可空异常
   * @return 短 ASCII 单行记录
   */
  public static String format(String code, String context, Throwable failure) {
    StringBuilder result = new StringBuilder(MAX_FORMAT_CHARS);
    result
        .append("SXB1|E=")
        .append(token(code, "SXB-UNKNOWN", 36))
        .append("|C=")
        .append(token(context, "na", 22));
    if (failure == null) {
      return result.append("|X=0").toString();
    }
    result.append("|X=").append(exceptionCode(failure));
    Throwable current = failure;
    int depth = 0;
    while (current.getCause() != null && current.getCause() != current && depth < MAX_CAUSE_DEPTH) {
      current = current.getCause();
      depth++;
      result.append('>').append(exceptionCode(current));
    }
    result.append("|D=").append(depth);
    return result.toString();
  }

  /** 返回由错误码、阶段和异常类型链构成的短去重指纹。 */
  public static String fingerprint(String code, String context, Throwable failure) {
    String source = format(code, context, failure);
    long hash = 0xcbf29ce484222325L;
    for (int index = 0; index < source.length(); index++) {
      hash ^= source.charAt(index);
      hash *= 0x100000001b3L;
    }
    return String.format(Locale.ROOT, "%08x", hash & 0xffffffffL);
  }

  private static String exceptionCode(Throwable failure) {
    String name = failure.getClass().getName();
    if (name.endsWith("SecurityException")) {
      return "SE";
    }
    if (name.endsWith("IllegalStateException")) {
      return "ISE";
    }
    if (name.endsWith("IllegalArgumentException")) {
      return "IAE";
    }
    if (name.endsWith("NullPointerException")) {
      return "NPE";
    }
    if (name.endsWith("IOException")) {
      return "IOE";
    }
    if (name.endsWith("LinkageError")) {
      return "LE";
    }
    if (name.endsWith("OutOfMemoryError")) {
      return "OOM";
    }
    if (name.endsWith("RuntimeException")) {
      return "RE";
    }
    if (name.endsWith("Exception")) {
      return "EX";
    }
    if (name.endsWith("Error")) {
      return "ER";
    }
    int hash = name.hashCode() & 0xffff;
    return "U" + String.format(Locale.ROOT, "%04x", hash);
  }

  private static String token(String value, String fallback, int maximum) {
    if (value == null || value.isEmpty()) {
      return fallback;
    }
    StringBuilder result = new StringBuilder(Math.min(value.length(), maximum));
    boolean separator = false;
    for (int index = 0; index < value.length() && result.length() < maximum; index++) {
      char character = value.charAt(index);
      if (Character.isLetterOrDigit(character) || character == '.' || character == '-') {
        result.append(Character.toUpperCase(character));
        separator = false;
      } else if (!separator && result.length() > 0) {
        result.append('-');
        separator = true;
      }
    }
    int end = result.length();
    while (end > 0 && result.charAt(end - 1) == '-') {
      end--;
    }
    result.setLength(end);
    return result.length() == 0 ? fallback : result.toString();
  }
}
