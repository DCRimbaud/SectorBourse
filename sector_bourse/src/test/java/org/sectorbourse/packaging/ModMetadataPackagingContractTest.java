/*
 * 测试职责：验证多语言 Mod 元数据来源、语言清单对齐、版本注入、扩展字段保留与受保护身份键隔离。
 * 边界：只读取源码元数据和 Gradle 生成物，不加载游戏、不修改安装目录或发布归档。
 */
package org.sectorbourse.packaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ModMetadataPackagingContractTest {
  private static final Path PROJECT_ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final Path BASE_METADATA = PROJECT_ROOT.resolve("mod/metadata/base.json");
  private static final Path EN_US_LOCALE = PROJECT_ROOT.resolve("mod/metadata/locales/en-US.json");
  private static final Path ZH_HANS_LOCALE =
      PROJECT_ROOT.resolve("mod/metadata/locales/zh-Hans.json");
  private static final Path SOURCE_MOD_INFO =
      PROJECT_ROOT.resolve("mod/sector_bourse/mod_info.json");
  private static final Path LOCALIZATION_CATALOG =
      PROJECT_ROOT.resolve("src/main/resources/data/config/sector_bourse/i18n/catalog.json");
  private static final Path GENERATED_EN_US =
      PROJECT_ROOT.resolve("build/generated/mod-metadata/en-US/mod_info.json");
  private static final Path GENERATED_ZH_HANS =
      PROJECT_ROOT.resolve("build/generated/mod-metadata/zh-Hans/mod_info.json");
  private static final String[] SHARED_IDENTITY_KEYS = {
    "schemaVersion", "id", "author", "gameVersion", "dependencies", "modPlugin", "jars"
  };

  @Test
  void generatedMetadataSeparatesLocalizedTextAndPreservesSharedIdentity() throws IOException {
    Map<String, Object> base = parseObject(BASE_METADATA);
    Map<String, Object> enLocale = parseObject(EN_US_LOCALE);
    Map<String, Object> zhLocale = parseObject(ZH_HANS_LOCALE);
    Map<String, Object> source = parseObject(SOURCE_MOD_INFO);
    Map<String, Object> enGenerated = parseObject(GENERATED_EN_US);
    Map<String, Object> zhGenerated = parseObject(GENERATED_ZH_HANS);

    assertNonEmptyString(enGenerated.get("name"), "en-US name");
    assertNonEmptyString(enGenerated.get("description"), "en-US description");
    assertNonEmptyString(zhGenerated.get("name"), "zh-Hans name");
    assertNonEmptyString(zhGenerated.get("description"), "zh-Hans description");
    assertNotEquals(enGenerated.get("name"), zhGenerated.get("name"));
    assertNotEquals(enGenerated.get("description"), zhGenerated.get("description"));
    assertFalse(((String) enGenerated.get("name")).contains("星区交易所"));
    assertFalse(((String) zhGenerated.get("name")).contains("Sector Bourse"));

    for (String key : SHARED_IDENTITY_KEYS) {
      assertTrue(base.containsKey(key), "base metadata missing " + key);
      assertEquals(base.get(key), enGenerated.get(key), "en-US identity " + key);
      assertEquals(base.get(key), zhGenerated.get(key), "zh-Hans identity " + key);
      assertEquals(base.get(key), source.get(key), "source identity " + key);
    }
    assertEquals(enLocale.get("name"), enGenerated.get("name"));
    assertEquals(enLocale.get("description"), enGenerated.get("description"));
    assertEquals(zhLocale.get("name"), zhGenerated.get("name"));
    assertEquals(zhLocale.get("description"), zhGenerated.get("description"));
    assertEquals(source, enGenerated, "source mod_info must equal generated en-US fallback");
    assertAllLocaleFieldsPreserved(enLocale, enGenerated, "en-US");
    assertAllLocaleFieldsPreserved(zhLocale, zhGenerated, "zh-Hans");
    assertTrue(enGenerated.containsKey("shortDescription"));
    assertTrue(enGenerated.containsKey("tagline"));
    assertTrue(enGenerated.containsKey("features"));
    assertTrue(enGenerated.containsKey("links"));
    assertTrue(enGenerated.containsKey("credits"));
    assertTrue(enGenerated.containsKey("keywords"));
  }

  @Test
  void versionComesFromBuildAndLocalesCannotOverrideProtectedKeys() throws IOException {
    Map<String, Object> base = parseObject(BASE_METADATA);
    Map<String, Object> enLocale = parseObject(EN_US_LOCALE);
    Map<String, Object> zhLocale = parseObject(ZH_HANS_LOCALE);
    Map<String, Object> source = parseObject(SOURCE_MOD_INFO);
    Map<String, Object> enGenerated = parseObject(GENERATED_EN_US);
    Map<String, Object> zhGenerated = parseObject(GENERATED_ZH_HANS);

    Matcher buildVersion =
        Pattern.compile("(?m)^version\\s*=\\s*'([^']+)'$")
            .matcher(readText(PROJECT_ROOT.resolve("build.gradle")));
    assertTrue(buildVersion.find(), "build.gradle version declaration missing");
    String version = buildVersion.group(1);
    assertFalse(base.containsKey("version"), "base metadata must not duplicate build version");
    assertEquals(version, source.get("version"));
    assertEquals(version, enGenerated.get("version"));
    assertEquals(version, zhGenerated.get("version"));

    Set<String> protectedKeys = new LinkedHashSet<String>(base.keySet());
    protectedKeys.add("version");
    assertNoProtectedKeys(enLocale, protectedKeys, "en-US");
    assertNoProtectedKeys(zhLocale, protectedKeys, "zh-Hans");
    assertEquals(2L, ((Number) base.get("schemaVersion")).longValue());
  }

  @Test
  void generatedMetadataIsUtf8WithoutTemplatePlaceholders() throws IOException {
    String enText = readText(GENERATED_EN_US);
    String zhText = readText(GENERATED_ZH_HANS);
    assertTrue(enText.contains("\"name\": \"Sector Bourse\""));
    assertTrue(zhText.contains("\"name\": \"星区交易所\""));
    assertFalse(enText.contains("${"));
    assertFalse(zhText.contains("${"));
    assertFalse(enText.contains("{{"));
    assertFalse(zhText.contains("{{"));
  }

  @Test
  void runtimeCatalogAndMetadataLocalesAreTheSameReleaseSet() throws IOException {
    Map<String, Object> catalog = parseObject(LOCALIZATION_CATALOG);
    assertEquals("sector_bourse.i18n.catalog.v1", catalog.get("schema"));
    assertEquals("en-US", catalog.get("fallbackLocale"));
    assertTrue(catalog.get("locales") instanceof List);
    Set<String> runtimeLocales = new LinkedHashSet<String>();
    for (Object rawLocale : (List<?>) catalog.get("locales")) {
      assertTrue(rawLocale instanceof String, "runtime locale must be a string");
      assertTrue(runtimeLocales.add((String) rawLocale), "duplicate runtime locale");
    }
    assertTrue(runtimeLocales.contains("en-US"));
    assertTrue(runtimeLocales.contains("zh-Hans"));

    Set<String> metadataLocales = new LinkedHashSet<String>();
    try (DirectoryStream<Path> stream =
        Files.newDirectoryStream(PROJECT_ROOT.resolve("mod/metadata/locales"), "*.json")) {
      for (Path path : stream) {
        String fileName =
            java.util.Objects.requireNonNull(path.getFileName(), "metadata locale file name")
                .toString();
        metadataLocales.add(fileName.substring(0, fileName.length() - 5));
      }
    }
    assertEquals(runtimeLocales, metadataLocales);

    for (String locale : runtimeLocales) {
      assertTrue(
          Files.isRegularFile(
              PROJECT_ROOT.resolve("build/generated/mod-metadata/" + locale + "/mod_info.json")),
          "missing generated metadata for " + locale);
    }
  }

  private static void assertAllLocaleFieldsPreserved(
      Map<String, Object> locale, Map<String, Object> generated, String localeName) {
    for (Map.Entry<String, Object> entry : locale.entrySet()) {
      assertTrue(
          generated.containsKey(entry.getKey()),
          localeName + " generated metadata dropped field " + entry.getKey());
      assertEquals(
          entry.getValue(),
          generated.get(entry.getKey()),
          localeName + " generated metadata changed field " + entry.getKey());
    }
  }

  private static void assertNoProtectedKeys(
      Map<String, Object> locale, Set<String> protectedKeys, String localeName) {
    for (String key : protectedKeys) {
      assertFalse(
          locale.containsKey(key),
          localeName + " locale must not define protected metadata key " + key);
    }
  }

  private static void assertNonEmptyString(Object value, String label) {
    assertTrue(value instanceof String, label + " must be a string");
    assertFalse(((String) value).trim().isEmpty(), label + " must be non-empty");
  }

  private static String readText(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> parseObject(Path path) throws IOException {
    Object value = new JsonReader(readText(path)).readDocument();
    assertNotNull(value, path + " must contain a JSON object");
    assertTrue(value instanceof Map, path + " must contain a JSON object");
    return (Map<String, Object>) value;
  }

  /** 测试专用的最小严格 JSON 读取器，避免为元数据契约引入运行依赖。 */
  private static final class JsonReader {
    private final String source;
    private int index;

    JsonReader(String source) {
      this.source = source;
    }

    Object readDocument() {
      skipWhitespace();
      Object value = readValue();
      skipWhitespace();
      if (index != source.length()) {
        throw failure("trailing content");
      }
      return value;
    }

    private Object readValue() {
      skipWhitespace();
      if (index >= source.length()) {
        throw failure("unexpected end of JSON");
      }
      char current = source.charAt(index);
      if (current == '{') {
        return readObject();
      }
      if (current == '[') {
        return readArray();
      }
      if (current == '"') {
        return readString();
      }
      if (current == 't') {
        expectLiteral("true");
        return Boolean.TRUE;
      }
      if (current == 'f') {
        expectLiteral("false");
        return Boolean.FALSE;
      }
      if (current == 'n') {
        expectLiteral("null");
        return null;
      }
      if (current == '-' || (current >= '0' && current <= '9')) {
        return readNumber();
      }
      throw failure("unexpected value");
    }

    private Map<String, Object> readObject() {
      expect('{');
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      skipWhitespace();
      if (consume('}')) {
        return result;
      }
      while (true) {
        skipWhitespace();
        if (index >= source.length() || source.charAt(index) != '"') {
          throw failure("expected object key");
        }
        String key = readString();
        if (result.containsKey(key)) {
          throw failure("duplicate object key: " + key);
        }
        skipWhitespace();
        expect(':');
        result.put(key, readValue());
        skipWhitespace();
        if (consume('}')) {
          return result;
        }
        expect(',');
      }
    }

    private List<Object> readArray() {
      expect('[');
      List<Object> result = new ArrayList<Object>();
      skipWhitespace();
      if (consume(']')) {
        return result;
      }
      while (true) {
        result.add(readValue());
        skipWhitespace();
        if (consume(']')) {
          return result;
        }
        expect(',');
      }
    }

    private String readString() {
      expect('"');
      StringBuilder result = new StringBuilder();
      while (index < source.length()) {
        char current = source.charAt(index++);
        if (current == '"') {
          return result.toString();
        }
        if (current == '\\') {
          if (index >= source.length()) {
            throw failure("unterminated escape");
          }
          char escaped = source.charAt(index++);
          switch (escaped) {
            case '"':
            case '\\':
            case '/':
              result.append(escaped);
              break;
            case 'b':
              result.append('\b');
              break;
            case 'f':
              result.append('\f');
              break;
            case 'n':
              result.append('\n');
              break;
            case 'r':
              result.append('\r');
              break;
            case 't':
              result.append('\t');
              break;
            case 'u':
              result.append(readUnicodeEscape());
              break;
            default:
              throw failure("invalid escape");
          }
        } else {
          if (current < 0x20) {
            throw failure("unescaped control character");
          }
          result.append(current);
        }
      }
      throw failure("unterminated string");
    }

    private char readUnicodeEscape() {
      if (index + 4 > source.length()) {
        throw failure("truncated unicode escape");
      }
      int value = 0;
      for (int digit = 0; digit < 4; digit++) {
        char current = source.charAt(index++);
        int hex;
        if (current >= '0' && current <= '9') {
          hex = current - '0';
        } else if (current >= 'a' && current <= 'f') {
          hex = current - 'a' + 10;
        } else if (current >= 'A' && current <= 'F') {
          hex = current - 'A' + 10;
        } else {
          throw failure("invalid unicode escape");
        }
        value = (value << 4) | hex;
      }
      return (char) value;
    }

    private Number readNumber() {
      int start = index;
      if (consume('-') && index >= source.length()) {
        throw failure("truncated number");
      }
      if (consume('0')) {
        if (index < source.length() && Character.isDigit(source.charAt(index))) {
          throw failure("leading zero");
        }
      } else {
        if (index >= source.length() || source.charAt(index) < '1' || source.charAt(index) > '9') {
          throw failure("invalid number");
        }
        while (index < source.length() && Character.isDigit(source.charAt(index))) {
          index++;
        }
      }
      boolean decimal = false;
      if (consume('.')) {
        decimal = true;
        int fractionStart = index;
        while (index < source.length() && Character.isDigit(source.charAt(index))) {
          index++;
        }
        if (index == fractionStart) {
          throw failure("missing fraction digits");
        }
      }
      if (index < source.length() && (source.charAt(index) == 'e' || source.charAt(index) == 'E')) {
        decimal = true;
        index++;
        if (index < source.length()
            && (source.charAt(index) == '+' || source.charAt(index) == '-')) {
          index++;
        }
        int exponentStart = index;
        while (index < source.length() && Character.isDigit(source.charAt(index))) {
          index++;
        }
        if (index == exponentStart) {
          throw failure("missing exponent digits");
        }
      }
      String token = source.substring(start, index);
      if (decimal) {
        return new BigDecimal(token);
      }
      return Long.valueOf(token);
    }

    private void expectLiteral(String literal) {
      if (!source.startsWith(literal, index)) {
        throw failure("expected " + literal);
      }
      index += literal.length();
    }

    private void expect(char expected) {
      skipWhitespace();
      if (!consume(expected)) {
        throw failure("expected '" + expected + "'");
      }
    }

    private boolean consume(char expected) {
      if (index < source.length() && source.charAt(index) == expected) {
        index++;
        return true;
      }
      return false;
    }

    private void skipWhitespace() {
      while (index < source.length()) {
        char current = source.charAt(index);
        if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
          break;
        }
        index++;
      }
    }

    private IllegalArgumentException failure(String message) {
      return new IllegalArgumentException(message + " at JSON index " + index);
    }
  }
}
