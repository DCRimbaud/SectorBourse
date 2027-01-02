/*
 * 职责：自动发现生产 UI 源码中的静态本地化调用和全部 UiLocalizedTabV1 枚举，并核对目录中的每种语言。
 * 数据流：扫描生产 UI 与设置适配目录及 catalog.json，按语言合并全部 JSON 分片后查找精确键，不维护语言白名单。
 * 边界：只检查源码可静态确定的键；动态拼接键、占位符运行时格式和实机字体仍由对应门禁/实机验收负责。
 * 失败语义：新增页面、页签或语言若漏资源键，或多语言回退文案含中文，测试直接失败并列出缺失项。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.UiLocalizedTabV1;

class UiStaticLocalizationKeyAuditTest {
  private static final Path I18N_ROOT =
      Paths.get("src", "main", "resources", "data", "config", "sector_bourse", "i18n");
  private static final List<Path> UI_SOURCE_ROOTS =
      Collections.unmodifiableList(
          Arrays.asList(
              Paths.get(
                  "src",
                  "starsectorAdapter",
                  "java",
                  "org",
                  "sectorbourse",
                  "adapters",
                  "starsector",
                  "ui"),
              Paths.get(
                  "src",
                  "starsectorAdapter",
                  "java",
                  "org",
                  "sectorbourse",
                  "adapters",
                  "starsector",
                  "settings"),
              Paths.get("src", "main", "java", "org", "sectorbourse", "ui")));
  private static final Path MAIN_JAVA_ROOT = Paths.get("src", "main", "java");
  private static final Pattern STATIC_LOCALIZATION_CALL =
      Pattern.compile(
          "(?:\\b(?:label|productLabel)\\s*\\(\\s*"
              + "|\\b(?:localization|localizer)\\.text\\s*\\(\\s*"
              + "|\\btext\\.(?:value|tab)\\s*\\(\\s*)"
              + "\"(sxb\\.[a-z0-9_]+(?:\\.[a-z0-9_]+)+)\"",
          Pattern.DOTALL);
  private static final Pattern LOCALIZER_TEXT_CALL =
      Pattern.compile(
          "\\btext\\s*\\(\\s*(?:localizer|localization)\\s*,\\s*"
              + "\"(sxb\\.[a-z0-9_]+(?:\\.[a-z0-9_]+)+)\"",
          Pattern.DOTALL);
  private static final Pattern LOCALE_ARRAY =
      Pattern.compile("\"locales\"\\s*:\\s*\\[(.*?)]", Pattern.DOTALL);
  private static final Pattern QUOTED_TAG = Pattern.compile("\"([A-Za-z0-9_-]+)\"");

  @Test
  void everyStaticTerminalKeyExistsInAllCatalogLocales() throws Exception {
    Set<String> keys = staticKeys();
    List<String> locales = catalogLocales();
    Set<String> missing = new TreeSet<String>();
    for (String locale : locales) {
      String messages = messages(locale);
      for (String key : keys) {
        if (!containsKey(messages, key)) {
          missing.add(locale + ":" + key);
        }
      }
    }
    assertTrue(missing.isEmpty(), "missing static UI localization keys: " + missing);
  }

  @Test
  void everyLocalizedTabDescriptorExistsInAllLocalesAndUsesEnglishFallback() throws Exception {
    Set<String> keys = new TreeSet<String>();
    for (Path source : javaFiles(MAIN_JAVA_ROOT)) {
      String content = read(source);
      if (!content.contains("implements UiLocalizedTabV1")) {
        continue;
      }
      String className =
          MAIN_JAVA_ROOT
              .relativize(source)
              .toString()
              .replace('\\', '.')
              .replace('/', '.')
              .replaceAll("\\.java$", "");
      Class<?> type =
          Class.forName(className, false, UiStaticLocalizationKeyAuditTest.class.getClassLoader());
      assertTrue(type.isEnum(), "UiLocalizedTabV1 implementation must be an enum: " + className);
      for (Object constant : type.getEnumConstants()) {
        UiLocalizedTabV1 tab = (UiLocalizedTabV1) constant;
        keys.add(tab.labelKey());
        assertTrue(
            tab.fallbackLabel() != null && !tab.fallbackLabel().trim().isEmpty(),
            "localized tab fallback is blank: " + className + "." + constant);
        assertTrue(
            !containsHan(tab.fallbackLabel()),
            "localized tab fallback must be English: " + className + "." + constant);
      }
    }
    assertTrue(keys.size() >= 9, "localized tab auto-discovery found too few descriptors: " + keys);
    Set<String> missing = new TreeSet<String>();
    for (String locale : catalogLocales()) {
      String messages = messages(locale);
      for (String key : keys) {
        if (!containsKey(messages, key)) {
          missing.add(locale + ":" + key);
        }
      }
    }
    assertTrue(missing.isEmpty(), "missing shared tab localization keys: " + missing);
  }

  private static Set<String> staticKeys() throws Exception {
    Set<String> keys = new TreeSet<String>();
    for (Path root : UI_SOURCE_ROOTS) {
      for (Path source : javaFiles(root)) {
        String content = read(source);
        Matcher direct = STATIC_LOCALIZATION_CALL.matcher(content);
        while (direct.find()) {
          keys.add(direct.group(1));
        }
        Matcher localizerText = LOCALIZER_TEXT_CALL.matcher(content);
        while (localizerText.find()) {
          keys.add(localizerText.group(1));
        }
      }
    }
    assertTrue(keys.size() > 100, "UI static localization scan found too few keys: " + keys.size());
    return keys;
  }

  private static List<String> catalogLocales() throws IOException {
    String catalog = read(I18N_ROOT.resolve("catalog.json"));
    Matcher array = LOCALE_ARRAY.matcher(catalog);
    assertTrue(array.find(), "localization catalog is missing locales array");
    Matcher tag = QUOTED_TAG.matcher(array.group(1));
    List<String> locales = new ArrayList<String>();
    while (tag.find()) {
      locales.add(tag.group(1));
    }
    assertTrue(locales.size() >= 2, "localization catalog must declare at least en-US and zh-Hans");
    return Collections.unmodifiableList(locales);
  }

  private static List<Path> javaFiles(Path root) throws IOException {
    List<Path> files = new ArrayList<Path>();
    try (Stream<Path> stream = Files.walk(root)) {
      stream
          .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
          .forEach(files::add);
    }
    Collections.sort(files);
    return files;
  }

  private static String messages(String locale) throws IOException {
    Path localeRoot = I18N_ROOT.resolve(locale);
    List<Path> fragments = new ArrayList<Path>();
    if (Files.isDirectory(localeRoot)) {
      try (Stream<Path> stream = Files.list(localeRoot)) {
        stream
            .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".json"))
            .filter(
                path -> {
                  Path fileName = path.getFileName();
                  return fileName != null && !"manifest.json".equals(fileName.toString());
                })
            .forEach(fragments::add);
      }
    }
    Collections.sort(fragments);
    StringBuilder combined = new StringBuilder();
    for (Path fragment : fragments) {
      combined.append(read(fragment)).append('\n');
    }
    return combined.toString();
  }

  private static boolean containsKey(String source, String key) {
    return Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:").matcher(source).find();
  }

  private static boolean containsHan(String value) {
    for (int offset = 0; offset < value.length(); ) {
      int codePoint = value.codePointAt(offset);
      if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
        return true;
      }
      offset += Character.charCount(codePoint);
    }
    return false;
  }

  private static String read(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }
}
