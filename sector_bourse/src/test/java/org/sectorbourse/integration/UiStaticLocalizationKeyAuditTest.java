/*
 * 职责：扫描交易终端中的静态 UI 键，确保 en-US 和 zh-Hans 资源同时存在。
 * 边界：只检查直接写出的 label/productLabel 键，不替代动态键、占位符或实机文本验收。
 * 最近修改：2026-12-09 22:45:00 +08:00。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class UiStaticLocalizationKeyAuditTest {
  private static final Pattern STATIC_KEY =
      Pattern.compile("(?:label|productLabel)\\(\\s*\"([^\"]+)\"", Pattern.DOTALL);

  @Test
  void everyStaticTerminalKeyExistsInBothSupportedLocales() throws Exception {
    Set<String> keys = staticKeys();
    String english = messages("en-US");
    String chinese = messages("zh-Hans");
    Set<String> missing = new TreeSet<String>();
    for (String key : keys) {
      if (!containsKey(english, key)) {
        missing.add("en-US:" + key);
      }
      if (!containsKey(chinese, key)) {
        missing.add("zh-Hans:" + key);
      }
    }
    assertTrue(missing.isEmpty(), "missing static UI localization keys: " + missing);
  }

  private static Set<String> staticKeys() throws Exception {
    Path uiRoot =
        Paths.get(
            "src",
            "starsectorAdapter",
            "java",
            "org",
            "sectorbourse",
            "adapters",
            "starsector",
            "ui");
    String dialogPath = uiRoot.resolve("TradingTerminalDialogPlugin.java").toString();
    String source =
        TradingTerminalSourceTestSupportV1.expand(
            dialogPath, read(uiRoot.resolve("TradingTerminalDialogPlugin.java")));
    Matcher matcher = STATIC_KEY.matcher(source);
    Set<String> keys = new TreeSet<String>();
    while (matcher.find()) {
      String key = matcher.group(1);
      if (!key.endsWith(".")) {
        keys.add(key);
      }
    }
    return keys;
  }

  private static String messages(String locale) throws Exception {
    Path path =
        Paths.get(
            "src",
            "main",
            "resources",
            "data",
            "config",
            "sector_bourse",
            "i18n",
            locale,
            "ui.json");
    return read(path);
  }

  private static boolean containsKey(String source, String key) {
    return Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:").matcher(source).find();
  }

  private static String read(Path path) throws Exception {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }
}
