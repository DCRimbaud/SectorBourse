/*
 * 职责：按语言清单从 classpath 或宿主读取器严格加载 UI 本地化包。
 * 输入/输出：catalog.json 与各语言 UTF-8 JSON 片段输出不可变本地化目录。
 * 关键不变量：清单是运行期语言集合的唯一入口，canonical 必须在清单中；清单与目录不一致时失败关闭。
 * 边界：不访问业务状态、游戏对象或持久化代际；locale 资源不参与业务哈希。
 * 失败语义：缺少清单、语言重复、非法 locale、缺失资源、重复键或缺失 canonical 文本均显式失败。
 */
package org.sectorbourse.ui.localization;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 从 classpath 或宿主资源读取器严格加载 canonical 与翻译 UI 消息片段。 */
public final class UiLocalizationLoader {
  private static final String ROOT = "data/config/sector_bourse/i18n/";
  private static final String CATALOG_PATH = ROOT + "catalog.json";
  private static final String CATALOG_SCHEMA = "sector_bourse.i18n.catalog.v1";
  private static final String FRAGMENT_SCHEMA = "sector_bourse.i18n.v1";
  private static final String MANIFEST_SCHEMA = "sector_bourse.i18n.manifest.v1";
  private static final int DEFAULT_MAX_LENGTH = 512;

  /** 提供一份 UTF-8 本地化文档，不暴露存储实现。 */
  @FunctionalInterface
  public interface ResourceReader {
    /** 读取一个逻辑资源路径。 */
    String read(String path) throws IOException;
  }

  private UiLocalizationLoader() {}

  /** 从 classpath 加载默认 UI 本地化包。 */
  public static UiLocalizationCatalog loadDefault() {
    ClassLoader loader = UiLocalizationLoader.class.getClassLoader();
    if (loader == null) {
      loader = ClassLoader.getSystemClassLoader();
    }
    return load(loader);
  }

  /** 从显式 classloader 加载默认 UI 本地化包。 */
  public static UiLocalizationCatalog load(final ClassLoader classLoader) {
    Objects.requireNonNull(classLoader, "classLoader");
    return load(
        new ResourceReader() {
          @Override
          public String read(String path) throws IOException {
            return readUtf8(classLoader, path);
          }
        });
  }

  /**
   * 通过注入的资源读取器加载 UI 本地化包。
   *
   * <p>Starsector 脚本 classloader 会拒绝直接访问 classpath 资源，因此由适配器提供受控读取器；核心层不依赖游戏 API。
   */
  public static UiLocalizationCatalog load(ResourceReader resourceReader) {
    Objects.requireNonNull(resourceReader, "resourceReader");
    UiLocalizationCatalog.Builder builder = UiLocalizationCatalog.builder();
    // 清单集中决定加载哪些语言；新增语言包不改加载器分支，也不把 locale 写入业务状态。
    for (String locale : loadCatalogLocales(resourceReader)) {
      loadLocale(resourceReader, locale, builder);
    }
    return builder.build();
  }

  private static List<String> loadCatalogLocales(ResourceReader resourceReader) {
    Map<String, Object> catalog = parseObject(resourceReader, CATALOG_PATH);
    if (!CATALOG_SCHEMA.equals(catalog.get("schema"))) {
      throw new UiLocalizationException("unsupported localization catalog schema");
    }
    if (!UiLocale.CANONICAL.equals(catalog.get("fallbackLocale"))) {
      throw new UiLocalizationException("localization catalog fallback locale must be canonical");
    }
    Object rawLocales = catalog.get("locales");
    if (!(rawLocales instanceof List)) {
      throw new UiLocalizationException("localization catalog locales must be an array");
    }
    List<?> localeValues = (List<?>) rawLocales;
    if (localeValues.isEmpty()) {
      throw new UiLocalizationException("localization catalog locales must not be empty");
    }
    Set<String> locales = new LinkedHashSet<String>();
    for (Object rawLocale : localeValues) {
      if (!(rawLocale instanceof String)) {
        throw new UiLocalizationException("localization catalog locale must be a string");
      }
      String locale = (String) rawLocale;
      String normalized = UiLocale.normalizeOrNull(locale);
      if (normalized == null || !normalized.equals(locale)) {
        throw new UiLocalizationException(
            "localization catalog locale must use canonical tag: " + locale);
      }
      if (!locales.add(locale)) {
        throw new UiLocalizationException("duplicate localization catalog locale: " + locale);
      }
    }
    if (!locales.contains(UiLocale.CANONICAL)) {
      throw new UiLocalizationException("localization catalog must include canonical locale");
    }
    return new ArrayList<String>(locales);
  }

  private static void loadLocale(
      ResourceReader resourceReader, String locale, UiLocalizationCatalog.Builder builder) {
    String localeRoot = ROOT + locale + "/";
    Map<String, Object> manifest = parseObject(resourceReader, localeRoot + "manifest.json");
    if (!MANIFEST_SCHEMA.equals(manifest.get("schema"))) {
      throw new UiLocalizationException("unsupported manifest schema for " + locale);
    }
    if (!locale.equals(manifest.get("locale"))) {
      throw new UiLocalizationException("manifest locale mismatch for " + locale);
    }
    if (!UiLocale.CANONICAL.equals(manifest.get("fallbackLocale"))) {
      throw new UiLocalizationException("fallback locale must be canonical for " + locale);
    }
    Object fragmentsValue = manifest.get("fragments");
    if (!(fragmentsValue instanceof List)) {
      throw new UiLocalizationException("manifest fragments must be an array for " + locale);
    }
    List<?> fragments = (List<?>) fragmentsValue;
    if (fragments.isEmpty()) {
      throw new UiLocalizationException("manifest fragments must not be empty for " + locale);
    }
    for (Object rawFragment : fragments) {
      // 片段名只允许仓库内的 ASCII 小写文件名；连字符用于 company-names.json 这类
      // 多词分片，同时仍拒绝路径分隔符、点号和首尾空白，防止越出语言目录。
      if (!(rawFragment instanceof String)
          || !((String) rawFragment).matches("[a-z0-9][a-z0-9-]*\\.json")) {
        throw new UiLocalizationException("invalid fragment name for " + locale);
      }
      loadFragment(resourceReader, locale, localeRoot + rawFragment, builder);
    }
  }

  private static void loadFragment(
      ResourceReader resourceReader,
      String locale,
      String path,
      UiLocalizationCatalog.Builder builder) {
    Map<String, Object> fragment = parseObject(resourceReader, path);
    if (!FRAGMENT_SCHEMA.equals(fragment.get("schema"))) {
      throw new UiLocalizationException("unsupported fragment schema at " + path);
    }
    if (!locale.equals(fragment.get("locale"))) {
      throw new UiLocalizationException("fragment locale mismatch at " + path);
    }
    if (!UiLocale.CANONICAL.equals(fragment.get("fallbackLocale"))) {
      throw new UiLocalizationException("invalid fragment fallback locale at " + path);
    }
    Object messagesValue = fragment.get("messages");
    if (!(messagesValue instanceof Map)) {
      throw new UiLocalizationException("fragment messages must be an object at " + path);
    }
    Map<?, ?> messages = (Map<?, ?>) messagesValue;
    for (Map.Entry<?, ?> entry : messages.entrySet()) {
      if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof Map)) {
        throw new UiLocalizationException("invalid message entry at " + path);
      }
      String key = (String) entry.getKey();
      Map<?, ?> rawMessage = (Map<?, ?>) entry.getValue();
      UiMessage message = parseMessage(rawMessage, path + ":" + key);
      builder.add(locale, key, message);
    }
  }

  private static UiMessage parseMessage(Map<?, ?> rawMessage, String label) {
    Object textValue = rawMessage.get("text");
    Map<String, String> variants = new LinkedHashMap<String, String>();
    if (textValue instanceof String) {
      variants.put("other", (String) textValue);
    } else if (textValue instanceof Map) {
      Map<?, ?> pluralText = (Map<?, ?>) textValue;
      for (Map.Entry<?, ?> entry : pluralText.entrySet()) {
        if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof String)) {
          throw new UiLocalizationException("invalid plural text at " + label);
        }
        variants.put((String) entry.getKey(), (String) entry.getValue());
      }
    } else {
      throw new UiLocalizationException("message text is missing at " + label);
    }
    int maxLength = DEFAULT_MAX_LENGTH;
    Object maxLengthValue = rawMessage.get("maxLength");
    if (maxLengthValue != null) {
      if (!(maxLengthValue instanceof BigDecimal)) {
        throw new UiLocalizationException("maxLength must be an integer at " + label);
      }
      try {
        maxLength = ((BigDecimal) maxLengthValue).intValueExact();
      } catch (ArithmeticException exception) {
        throw new UiLocalizationException("maxLength must be an integer at " + label, exception);
      }
    }
    return new UiMessage(variants, maxLength);
  }

  private static Map<String, Object> parseObject(ResourceReader resourceReader, String path) {
    String text;
    try {
      text = resourceReader.read(path);
    } catch (IOException exception) {
      throw new UiLocalizationException("failed to read localization resource: " + path, exception);
    }
    if (text == null) {
      throw new UiLocalizationException("missing localization resource: " + path);
    }
    if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
      throw new UiLocalizationException("UTF-8 BOM is forbidden: " + path);
    }
    Object value = new JsonParser(text).parse();
    if (!(value instanceof Map)) {
      throw new UiLocalizationException("JSON root must be an object at " + path);
    }
    Map<?, ?> raw = (Map<?, ?>) value;
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new UiLocalizationException("JSON object keys must be strings at " + path);
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static String readUtf8(ClassLoader classLoader, String path) {
    InputStream stream = classLoader.getResourceAsStream(path);
    if (stream == null) {
      throw new UiLocalizationException("missing localization resource: " + path);
    }
    try {
      byte[] buffer = new byte[4096];
      byte[] bytes = new byte[8192];
      int length = 0;
      int read;
      while ((read = stream.read(buffer)) >= 0) {
        if (read == 0) {
          continue;
        }
        int required = length + read;
        if (required > bytes.length) {
          int grown = bytes.length <= Integer.MAX_VALUE / 2 ? bytes.length * 2 : required;
          bytes = Arrays.copyOf(bytes, Math.max(required, grown));
        }
        System.arraycopy(buffer, 0, bytes, length, read);
        length = required;
      }
      if (length != bytes.length) {
        bytes = Arrays.copyOf(bytes, length);
      }
      if (bytes.length >= 3
          && (bytes[0] & 0xff) == 0xef
          && (bytes[1] & 0xff) == 0xbb
          && (bytes[2] & 0xff) == 0xbf) {
        throw new UiLocalizationException("UTF-8 BOM is forbidden: " + path);
      }
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException exception) {
      throw new UiLocalizationException("invalid UTF-8 localization resource: " + path, exception);
    } catch (IOException exception) {
      throw new UiLocalizationException("failed to read localization resource: " + path, exception);
    } finally {
      try {
        stream.close();
      } catch (IOException ignored) {
        // 输入流由 classpath 持有且只读；关闭失败不会使已解码文本失效，因此不覆盖原始本地化结果。
      }
    }
  }

  /** 拒绝重复对象键的严格 JSON 解析器。 */
  private static final class JsonParser {
    private final String text;
    private int position;

    JsonParser(String text) {
      this.text = Objects.requireNonNull(text, "text");
    }

    Object parse() {
      Object value = readValue("$");
      skipWhitespace();
      if (position != text.length()) {
        throw error("unexpected trailing JSON content");
      }
      return value;
    }

    private Object readValue(String path) {
      skipWhitespace();
      if (position >= text.length()) {
        throw error("unexpected end of JSON");
      }
      char current = text.charAt(position);
      if (current == '{') {
        return readObject(path);
      }
      if (current == '[') {
        return readArray(path);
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
      return readNumber();
    }

    private Map<String, Object> readObject(String path) {
      expect('{');
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      skipWhitespace();
      if (consume('}')) {
        return result;
      }
      while (true) {
        skipWhitespace();
        if (position >= text.length() || text.charAt(position) != '"') {
          throw error("object key must be a string");
        }
        String key = readString();
        if (result.containsKey(key)) {
          throw error("duplicate JSON key at " + path + "." + key);
        }
        skipWhitespace();
        expect(':');
        result.put(key, readValue(path + "." + key));
        skipWhitespace();
        if (consume('}')) {
          return result;
        }
        expect(',');
      }
    }

    private List<Object> readArray(String path) {
      expect('[');
      List<Object> result = new ArrayList<Object>();
      skipWhitespace();
      if (consume(']')) {
        return result;
      }
      while (true) {
        result.add(readValue(path + "[" + result.size() + "]"));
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
      while (position < text.length()) {
        char current = text.charAt(position++);
        if (current == '"') {
          return result.toString();
        }
        if (current == '\\') {
          if (position >= text.length()) {
            throw error("unterminated escape");
          }
          char escaped = text.charAt(position++);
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
              throw error("invalid JSON escape");
          }
        } else {
          if (current < 0x20) {
            throw error("unescaped control character");
          }
          result.append(current);
        }
      }
      throw error("unterminated string");
    }

    private char readUnicodeEscape() {
      if (position + 4 > text.length()) {
        throw error("incomplete unicode escape");
      }
      int value = 0;
      for (int index = 0; index < 4; index++) {
        char digit = text.charAt(position++);
        int parsed = Character.digit(digit, 16);
        if (parsed < 0) {
          throw error("invalid unicode escape");
        }
        value = value * 16 + parsed;
      }
      return (char) value;
    }

    private BigDecimal readNumber() {
      int start = position;
      while (position < text.length()) {
        char current = text.charAt(position);
        if ((current >= '0' && current <= '9')
            || current == '-'
            || current == '+'
            || current == '.'
            || current == 'e'
            || current == 'E') {
          position++;
        } else {
          break;
        }
      }
      if (position == start) {
        throw error("invalid JSON value");
      }
      try {
        return new BigDecimal(text.substring(start, position));
      } catch (NumberFormatException exception) {
        throw error("invalid JSON number");
      }
    }

    private void expectLiteral(String literal) {
      if (!text.startsWith(literal, position)) {
        throw error("invalid JSON literal");
      }
      position += literal.length();
    }

    private void expect(char expected) {
      skipWhitespace();
      if (position >= text.length() || text.charAt(position) != expected) {
        throw error("expected '" + expected + "'");
      }
      position++;
    }

    private boolean consume(char expected) {
      if (position < text.length() && text.charAt(position) == expected) {
        position++;
        return true;
      }
      return false;
    }

    private void skipWhitespace() {
      while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
        position++;
      }
    }

    private UiLocalizationException error(String message) {
      return new UiLocalizationException(message + " at offset " + position);
    }
  }
}
