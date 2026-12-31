/*
 * 职责：为源码契约测试拼接已物理拆分的交易终端入口、controller、presenter、layout、paint 与 input 文件。
 * 边界：仅由测试读取 UTF-8 源文件；不参与生产运行，也不放宽任何行为断言。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.integration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class TradingTerminalSourceTestSupportV1 {
  private TradingTerminalSourceTestSupportV1() {}

  static String expand(String relativePath, String source) {
    boolean dialog = relativePath.endsWith("TradingTerminalDialogPlugin.java");
    boolean controller = relativePath.endsWith("TradingTerminalSessionController.java");
    boolean adapter = relativePath.endsWith("LiveRuntimeDomainAdapterV1.java");
    if (!dialog && !controller && !adapter) {
      return source;
    }
    Path directory = Paths.get(relativePath).getParent();
    StringBuilder combined = new StringBuilder(source).append('\n');
    if (dialog) {
      appendPrefix(combined, directory, "TradingTerminalWorkstation");
    }
    if (dialog || controller) {
      appendPrefix(combined, directory, "TradingTerminalSession");
    }
    if (adapter) {
      appendPrefix(combined, directory, "LiveRuntimeDomain");
    }
    return combined.toString();
  }

  private static void appendPrefix(StringBuilder output, Path directory, String prefix) {
    List<Path> files = new ArrayList<Path>();
    try {
      if (directory == null) {
        return;
      }
      try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, prefix + "*.java")) {
        for (Path file : stream) {
          files.add(file);
        }
      }
      Collections.sort(files);
      for (Path file : files) {
        String content =
            new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                .replace("session().", "session.")
                .replace("session()::", "session::");
        content =
            content.replaceAll(
                "(?m)^  (?!public |protected |private |class |interface |enum |final class "
                    + "|static final class |new |return |throw |if |for |while |switch "
                    + "|case |catch |try |else )"
                    + "([A-Za-z_][A-Za-z0-9_<>, ?.\\[\\]]*\\s+"
                    + "[A-Za-z_][A-Za-z0-9_]*\\s*\\()",
                "  private $1");
        output.append('\n').append(content);
      }
    } catch (IOException failure) {
      throw new IllegalStateException("unable to read split UI source", failure);
    }
  }
}
