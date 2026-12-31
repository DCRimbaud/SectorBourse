/*
 * 测试职责：防止新增 UI 内容规格重新复制主题色 switch 或绕过共享方向色调色板。
 * 数据流：扫描整个生产运行时 UI 目录中的领域 Tone 枚举，核对统一主题协议与解析入口。
 * 不变量：除共享 UiSemanticToneV1 外，任何 Tone 枚举都必须实现 UiThemedToneV1。
 * 失败诊断：新增组件若在任何 UI 子包直接写颜色映射或实现第二个 argb()，检查对应枚举是否改为语义映射。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class UiThemeExtensionContractTest {
  private static final Path FRAMEWORK_ROOT =
      Paths.get(
          "src",
          "starsectorAdapter",
          "java",
          "org",
          "sectorbourse",
          "adapters",
          "starsector",
          "ui",
          "framework");
  private static final Path RUNTIME_UI_ROOT = FRAMEWORK_ROOT.getParent();
  private static final Pattern TONE_ENUM =
      Pattern.compile(
          "\\benum\\s+(Ui[A-Za-z0-9_]*ToneV\\d+|[A-Za-z0-9_]*Tone(?:V\\d+)?)\\s*"
              + "(?:implements\\s+([^\\{]+))?\\{",
          Pattern.DOTALL);
  private static final Pattern LOCAL_ARGB_METHOD =
      Pattern.compile("\\b(?:public\\s+|protected\\s+)?int\\s+argb\\s*\\(\\s*\\)");
  private static final Pattern HARDCODED_PALETTE_DIRECTION =
      Pattern.compile("TradingWorkstationPaletteV1\\s*\\.\\s*(?:POSITIVE|NEGATIVE)\\b");
  private static final Pattern LEGACY_AWT_TEXT_COLOR =
      Pattern.compile("\\bColor\\.(?:RED|GREEN|CYAN|ORANGE|YELLOW|LIGHT_GRAY|GRAY)\\b");
  private static final Pattern LITERAL_WHITE_DRAW_TEXT =
      Pattern.compile("drawText\\s*\\([^;]{0,500}0xffffffff", Pattern.DOTALL);

  @Test
  void everyDomainToneDelegatesToTheSingleThemeResolver() throws IOException {
    List<String> failures = new ArrayList<String>();
    for (Path sourcePath : productionRuntimeSources()) {
      String fileName =
          java.util.Objects.requireNonNull(sourcePath.getFileName(), "source file name").toString();
      if ("UiSemanticToneV1.java".equals(fileName) || "UiThemedToneV1.java".equals(fileName)) {
        continue;
      }
      String source = read(sourcePath);
      Matcher matcher = TONE_ENUM.matcher(source);
      boolean containsToneEnum = false;
      while (matcher.find()) {
        containsToneEnum = true;
        String enumName = matcher.group(1);
        String implemented = matcher.group(2);
        if (implemented == null || !implemented.contains("UiThemedToneV1")) {
          failures.add(fileName + ":" + enumName + " must implement UiThemedToneV1");
        }
      }
      if (containsToneEnum && LOCAL_ARGB_METHOD.matcher(source).find()) {
        failures.add(fileName + " must not define a local zero-argument argb() color switch");
      }
    }
    assertTrue(
        failures.isEmpty(),
        "UI components bypass the shared theme resolver: " + String.join("; ", failures));
  }

  @Test
  void runtimeUiNeverBypassesTheActiveDirectionThemeWithPaletteConstants() throws IOException {
    List<String> failures = new ArrayList<String>();
    try (Stream<Path> paths = Files.walk(RUNTIME_UI_ROOT)) {
      List<Path> sources = new ArrayList<Path>();
      paths
          .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
          .sorted()
          .forEach(sources::add);
      for (Path sourcePath : sources) {
        String fileName =
            java.util.Objects.requireNonNull(sourcePath.getFileName(), "source file name")
                .toString();
        if ("UiTheme.java".equals(fileName)) {
          continue;
        }
        if (HARDCODED_PALETTE_DIRECTION.matcher(read(sourcePath)).find()) {
          failures.add(RUNTIME_UI_ROOT.relativize(sourcePath).toString());
        }
      }
    }
    assertTrue(
        failures.isEmpty(),
        "runtime UI must resolve direction colors through UiTheme: " + failures);
  }

  @Test
  void runtimeTextColorsNeverUseLegacyAwtConstantsOrLiteralWhite() throws IOException {
    List<String> failures = new ArrayList<String>();
    try (Stream<Path> paths = Files.walk(RUNTIME_UI_ROOT)) {
      List<Path> sources = new ArrayList<Path>();
      paths
          .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
          .sorted()
          .forEach(sources::add);
      for (Path sourcePath : sources) {
        String source = read(sourcePath);
        if (LEGACY_AWT_TEXT_COLOR.matcher(source).find()) {
          failures.add(RUNTIME_UI_ROOT.relativize(sourcePath) + " uses a fixed AWT text color");
        }
        if (LITERAL_WHITE_DRAW_TEXT.matcher(source).find()) {
          failures.add(RUNTIME_UI_ROOT.relativize(sourcePath) + " draws literal white text");
        }
      }
    }
    assertTrue(failures.isEmpty(), "text colors must be computed from surfaces: " + failures);
  }

  private static List<Path> productionRuntimeSources() throws IOException {
    List<Path> sources = new ArrayList<Path>();
    try (Stream<Path> paths = Files.walk(RUNTIME_UI_ROOT)) {
      paths
          .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
          .sorted()
          .forEach(sources::add);
    }
    assertTrue(sources.size() > 10, "runtime UI source scan did not find production files");
    return sources;
  }

  private static String read(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }
}
