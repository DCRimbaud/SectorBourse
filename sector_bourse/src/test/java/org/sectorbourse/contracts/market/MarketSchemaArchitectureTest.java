// 对 Stage 2A 市场模式包做静态架构检查：文件集合、域字符串数量、编码器标签与导入白名单全部冻结。
// 保护不变量：生产代码恰好拥有七个哈希域与一个创世哈希字面量、无重复曲线哈希、无遗留别名方法。
// 禁止反射编解码、HashMap、浮点、平台默认字符集等被禁路径，确保哈希仅依赖 UTF-8 与 SHA-256。
// 失败诊断方向：先定位违规的源文件与具体禁用符号，再核对版本化类型的 schemaVersion 访问器表面。

package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 针对隔离的 Stage 2A 市场模式实现的静态与 ABI 检查。 */
class MarketSchemaArchitectureTest {
  private static final Path MARKET_PACKAGE =
      Paths.get("src", "main", "java", "org", "sectorbourse", "contracts", "market");
  private static final List<String> MARKET_FILES =
      Arrays.asList(
          "CanonicalMarketHash.java",
          "CashMath.java",
          "DataQuality.java",
          "FixedPointMath.java",
          "FundamentalPriceAnchorPortV1.java",
          "ImpactState.java",
          "InstrumentAvailability.java",
          "InstrumentKind.java",
          "InstrumentSpec.java",
          "InstrumentStatus.java",
          "LiquidityDayState.java",
          "LiquiditySnapshot.java",
          "MarketBaseSnapshot.java",
          "MarketContractText.java",
          "MarketLiquidityPolicyV1.java",
          "MarketLiquidityPolicyPortV1.java",
          "LiquidityImpactCostV1.java",
          "MarketObjectHashVerifier.java",
          "MarketSchemaVersions.java",
          "MarketSnapshotHashes.java",
          "ParticipantLiquidityInput.java",
          "ParticipantOpenInput.java",
          "Price.java",
          "Quantity.java",
          "RateBps.java",
          "RatePpm.java",
          "SettlementMode.java",
          "VolatilityState.java",
          "package-info.java");
  private static final List<String> SCHEMA_FILES =
      Arrays.asList(
          "InstrumentKind.java",
          "InstrumentStatus.java",
          "VolatilityState.java",
          "InstrumentAvailability.java",
          "SettlementMode.java",
          "DataQuality.java",
          "MarketSchemaVersions.java",
          "MarketSnapshotHashes.java",
          "MarketContractText.java",
          "CanonicalMarketHash.java",
          "InstrumentSpec.java",
          "MarketBaseSnapshot.java",
          "ParticipantOpenInput.java",
          "ParticipantLiquidityInput.java",
          "ImpactState.java",
          "LiquiditySnapshot.java",
          "LiquidityDayState.java");

  @Test
  void marketPackageJavaFileSetMatchesTheIntendedCompleteSurface() throws IOException {
    List<String> actual = new ArrayList<String>();
    try (DirectoryStream<Path> files = Files.newDirectoryStream(MARKET_PACKAGE, "*.java")) {
      for (Path file : files) {
        actual.add(file.getFileName().toString());
      }
    }
    List<String> expected = new ArrayList<String>(MARKET_FILES);
    Collections.sort(expected);
    Collections.sort(actual);

    assertEquals(expected, actual);
  }

  @Test
  void productionOwnsExactlySevenDomainsAndOneGenesisLiteral() throws IOException {
    String source = schemaSource();
    List<String> domains =
        Arrays.asList(
            "INSTRUMENT_SPEC_V1",
            "MARKET_BASE_SNAPSHOT_V1",
            "PARTICIPANT_OPEN_INPUT_V1",
            "PARTICIPANT_LIQUIDITY_INPUT_V1",
            "IMPACT_STATE_V1",
            "LIQUIDITY_SNAPSHOT_V1",
            "LIQUIDITY_DAY_STATE_V1");
    for (String domain : domains) {
      assertEquals(1, count(source, "\"" + domain + "\""), domain);
    }
    assertFalse(source.contains("PRIMITIVE_VECTOR_V1"));
    assertFalse(source.contains("TICK_ALLOCATION_POLICY_V1\""));
    assertFalse(source.contains("TICK_ALLOCATION_CURVE_V1\""));
    assertEquals(
        1, count(source, "\"0000000000000000000000000000000000000000000000000000000000000000\""));
  }

  @Test
  void encoderHasLiteralBracketFreeTagsAndNoDuplicateCurveHash() throws IOException {
    String encoder = read(MARKET_PACKAGE.resolve("CanonicalMarketHash.java"));

    assertFalse(encoder.contains("\"eventTags[]\""));
    assertFalse(encoder.contains("\"tickCumulativeBudget[]\""));
    assertFalse(encoder.contains("\"tickBudget[]\""));
    assertFalse(encoder.contains("\"tickConsumed[]\""));
    assertEquals(1, count(encoder, "textList(\"eventTags\""));
    assertEquals(1, count(encoder, "quantityList(\"tickCumulativeBudget\""));
    assertEquals(1, count(encoder, "quantityList(\"tickBudget\""));
    assertEquals(1, count(encoder, "quantityList(\"tickConsumed\""));
    assertEquals(1, count(encoder, "hashRef(\"tickAllocationCurveHash\""));
    assertEquals(1, count(encoder, "optionalHashRef(\"previousDaySummaryHash\""));
    assertEquals(1, count(encoder, "optionalHashRef(\"lastPressureInputHash\""));
    assertFalse(encoder.contains("optionalText(\"previousDaySummaryHash\""));
    assertFalse(encoder.contains("optionalText(\"lastPressureInputHash\""));
  }

  @Test
  void schemaSourceAvoidsForbiddenCodecReflectionAndNumericPaths() throws IOException {
    String source = stripComments(schemaSource());
    String encoder = stripComments(read(MARKET_PACKAGE.resolve("CanonicalMarketHash.java")));

    for (String forbidden :
        Arrays.asList(
            "HashMap",
            "HashSet",
            "java.lang.reflect",
            "ObjectOutputStream",
            "Json",
            "currentMarketSnapshotHash",
            "com.fs.starfarer",
            "org.lwjgl",
            "StrictMath",
            "double",
            "float",
            "Charset.defaultCharset",
            "new String(",
            "System.identityHashCode",
            "toString().getBytes",
            "String.hashCode()",
            "Object.hashCode()")) {
      assertFalse(source.contains(forbidden), forbidden);
    }
    assertFalse(encoder.contains(".hashCode()"));
    assertTrue(encoder.contains("StandardCharsets.UTF_8"));
    assertEquals(1, count(encoder, "MessageDigest.getInstance(\"SHA-256\")"));
  }

  @Test
  void commentStripperRemovesCommentsButPreservesStringLiterals() {
    String source = "// StrictMath\nString value = \"StrictMath\"; /* double */ char quote = '\"';";
    String stripped = stripComments(source);
    assertFalse(stripped.contains("// StrictMath"));
    assertFalse(stripped.contains("double"));
    assertTrue(stripped.contains("\"StrictMath\""));
    assertTrue(stripped.contains("char quote"));
  }

  @Test
  void versionAndAliasSurfaceMatchesTheFrozenSchema() throws Exception {
    assertThrows(
        NoSuchMethodException.class, () -> MarketBaseSnapshot.class.getMethod("schemaVersion"));
    assertThrows(
        NoSuchMethodException.class,
        () -> MarketBaseSnapshot.class.getMethod("canonicalEncodingVersion"));

    List<Class<?>> versioned =
        Arrays.asList(
            InstrumentSpec.class,
            ParticipantOpenInput.class,
            ParticipantLiquidityInput.class,
            ImpactState.class,
            LiquiditySnapshot.class,
            LiquidityDayState.class);
    for (Class<?> type : versioned) {
      assertEquals(1, type.getMethod("schemaVersion").invoke(versionedInstance(type)));
      assertEquals(1, type.getMethod("canonicalEncodingVersion").invoke(versionedInstance(type)));
    }

    List<Class<?>> all =
        Arrays.asList(
            InstrumentSpec.class,
            MarketBaseSnapshot.class,
            ParticipantOpenInput.class,
            ParticipantLiquidityInput.class,
            ImpactState.class,
            LiquiditySnapshot.class,
            LiquidityDayState.class);
    for (Class<?> type : all) {
      for (String alias :
          Arrays.asList("id", "displayName", "symbolId", "lotSize", "currentMarketSnapshotHash")) {
        assertThrows(NoSuchMethodException.class, () -> type.getMethod(alias));
      }
    }
  }

  @Test
  void productionPackageImportsOnlyAllowedStandardAndContractTypes() throws IOException {
    List<String> imports = new ArrayList<String>();
    for (String fileName : SCHEMA_FILES) {
      for (String line : read(MARKET_PACKAGE.resolve(fileName)).split("\\R")) {
        if (line.startsWith("import ")) {
          imports.add(line);
        }
      }
    }

    for (String imported : imports) {
      assertTrue(
          imported.startsWith("import java.") || imported.startsWith("import org.sectorbourse."),
          imported);
      assertFalse(imported.contains("com.fs"), imported);
      assertFalse(imported.contains("org.lwjgl"), imported);
      assertFalse(imported.contains(".ui."), imported);
      assertFalse(imported.contains(".modules."), imported);
      assertFalse(imported.contains(".adapters."), imported);
    }
  }

  private static Object versionedInstance(Class<?> type) {
    MarketSchemaFixtures.Dag dag = MarketSchemaFixtures.defaultDag();
    if (type == InstrumentSpec.class) {
      return dag.spec;
    }
    if (type == ParticipantOpenInput.class) {
      return dag.open;
    }
    if (type == ParticipantLiquidityInput.class) {
      return dag.participant;
    }
    if (type == ImpactState.class) {
      return dag.impact;
    }
    if (type == LiquiditySnapshot.class) {
      return dag.snapshot;
    }
    if (type == LiquidityDayState.class) {
      return dag.day;
    }
    throw new IllegalArgumentException(type.getName());
  }

  private static String schemaSource() throws IOException {
    StringBuilder source = new StringBuilder();
    for (String fileName : SCHEMA_FILES) {
      source.append(read(MARKET_PACKAGE.resolve(fileName))).append('\n');
    }
    return source.toString();
  }

  private static String read(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }

  /** 剥离 Java 注释但保留字符串和字符字面量，避免架构扫描被说明文字误触发。 */
  private static String stripComments(String source) {
    StringBuilder result = new StringBuilder(source.length());
    boolean lineComment = false;
    boolean blockComment = false;
    boolean stringLiteral = false;
    boolean charLiteral = false;
    boolean escaped = false;
    for (int index = 0; index < source.length(); index++) {
      char current = source.charAt(index);
      char next = index + 1 < source.length() ? source.charAt(index + 1) : '\0';
      if (lineComment) {
        if (current == '\n') {
          lineComment = false;
          result.append(current);
        }
        continue;
      }
      if (blockComment) {
        if (current == '*' && next == '/') {
          blockComment = false;
          index++;
        } else if (current == '\n') {
          result.append(current);
        }
        continue;
      }
      if (stringLiteral || charLiteral) {
        result.append(current);
        if (escaped) {
          escaped = false;
        } else if (current == '\\') {
          escaped = true;
        } else if ((stringLiteral && current == '"') || (charLiteral && current == '\'')) {
          stringLiteral = false;
          charLiteral = false;
        }
        continue;
      }
      if (current == '/' && next == '/') {
        lineComment = true;
        index++;
      } else if (current == '/' && next == '*') {
        blockComment = true;
        index++;
      } else if (current == '"') {
        stringLiteral = true;
        result.append(current);
      } else if (current == '\'') {
        charLiteral = true;
        result.append(current);
      } else {
        result.append(current);
      }
    }
    return result.toString();
  }

  private static int count(String value, String needle) {
    int result = 0;
    int cursor = 0;
    while ((cursor = value.indexOf(needle, cursor)) >= 0) {
      result++;
      cursor += needle.length();
    }
    return result;
  }
}
