/*
 * 职责：解析 Sector Bourse 只读诊断命令并给出稳定输出文件名。
 * 边界：只识别 check、dump、recover inspect、recover export 和 help，不执行修复。
 * 失败语义：未知命令、缺失子命令或额外参数直接拒绝，不做模糊猜测。
 */
package org.sectorbourse.diagnostics;

import java.util.Locale;
import java.util.Objects;

/** 稳定、无副作用的诊断命令。 */
public enum DiagnosticCommandV1 {
  CHECK("check", "sxb-check.txt", false),
  DUMP("dump", "sxb-dump.txt", true),
  RECOVER_INSPECT("recover-inspect", "sxb-recover-inspect.txt", false),
  RECOVER_EXPORT("recover-export", "sxb-recover-export.txt", true),
  HELP("help", "", false);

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
    String value =
        Objects.requireNonNull(commandLine, "commandLine").trim().toLowerCase(Locale.ROOT);
    String[] args = value.isEmpty() ? new String[0] : value.split("\\s+");
    if (args.length < 2 || !"sxb".equals(args[0])) {
      throw new IllegalArgumentException("expected a command beginning with sxb");
    }
    if (args.length == 2 && "check".equals(args[1])) {
      return CHECK;
    }
    if (args.length == 2 && "dump".equals(args[1])) {
      return DUMP;
    }
    if (args.length == 2 && "help".equals(args[1])) {
      return HELP;
    }
    if (args.length == 3 && "recover".equals(args[1])) {
      if ("inspect".equals(args[2])) {
        return RECOVER_INSPECT;
      }
      if ("export".equals(args[2])) {
        return RECOVER_EXPORT;
      }
    }
    throw new IllegalArgumentException("unsupported sxb diagnostic command: " + commandLine);
  }

  public static String usage() {
    return "sxb check | sxb dump | sxb recover inspect | sxb recover export | sxb help";
  }
}
