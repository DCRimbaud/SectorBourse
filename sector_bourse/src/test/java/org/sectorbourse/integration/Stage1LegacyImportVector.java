/*
 * 职责：读取并校验由 Rust sxb-legacy-import 冻结的 Stage 1 预检属性向量。
 * 边界：只提供测试证据读取，不解析 v3 文本、不推导字段、不连接持久化或命令路径。
 * 最近修改：2026-12-19
 */
package org.sectorbourse.integration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.Properties;

/**
 * Stage 1 集成测试使用的只读预检冻结向量。
 *
 * <p>值来自 `sxb-legacy-import` 对固定 v3 恢复输入的实际输出；本类只读取属性文件并检查必需字段存在，不承担第二套解析或映射。
 */
final class Stage1LegacyImportVector {
  /** 向量固定属性路径。 */
  private static final String PREVIEW_PATH =
      "rust/fixtures/legacy/legacy-v3-stage1-preview-v1.properties";

  private final int schemaVersion;
  private final String fixture;
  private final String status;
  private final String sourceKey;
  private final int sourceVersion;
  private final String sourceHash;
  private final long sourceJavaChars;
  private final long sourceUtf8Bytes;
  private final int blockerCount;
  private final int warningCount;
  private final int itemCount;
  private final int differenceCount;
  private final long seed;
  private final int day;
  private final long moment;
  private final int listedCount;
  private final int delistedCount;
  private final int newsCount;
  private final int companyCount;
  private final int positionCount;
  private final int orderCount;
  private final int tradeCount;
  private final int historyPointCount;
  private final int founderPendingCount;
  private final String accountCash;
  private final String accountDebt;
  private final String accountFees;

  /** 读取并验证冻结预检向量。 */
  static Stage1LegacyImportVector load() throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(PREVIEW_PATH))) {
      properties.load(input);
    }
    int schemaVersion = integer(properties, "schemaVersion");
    if (schemaVersion != 1) {
      throw new IllegalArgumentException("Unsupported Stage 1 legacy preview vector schema");
    }
    return new Stage1LegacyImportVector(
        schemaVersion,
        required(properties, "fixture"),
        required(properties, "status"),
        required(properties, "sourceKey"),
        integer(properties, "sourceVersion"),
        required(properties, "sourceHash"),
        longValue(properties, "sourceJavaChars"),
        longValue(properties, "sourceUtf8Bytes"),
        integer(properties, "blockerCount"),
        integer(properties, "warningCount"),
        integer(properties, "itemCount"),
        integer(properties, "differenceCount"),
        longValue(properties, "seed"),
        integer(properties, "day"),
        longValue(properties, "moment"),
        integer(properties, "listedCount"),
        integer(properties, "delistedCount"),
        integer(properties, "newsCount"),
        integer(properties, "companyCount"),
        integer(properties, "positionCount"),
        integer(properties, "orderCount"),
        integer(properties, "tradeCount"),
        integer(properties, "historyPointCount"),
        integer(properties, "founderPendingCount"),
        required(properties, "accountCash"),
        required(properties, "accountDebt"),
        required(properties, "accountFees"));
  }

  private Stage1LegacyImportVector(
      int schemaVersion,
      String fixture,
      String status,
      String sourceKey,
      int sourceVersion,
      String sourceHash,
      long sourceJavaChars,
      long sourceUtf8Bytes,
      int blockerCount,
      int warningCount,
      int itemCount,
      int differenceCount,
      long seed,
      int day,
      long moment,
      int listedCount,
      int delistedCount,
      int newsCount,
      int companyCount,
      int positionCount,
      int orderCount,
      int tradeCount,
      int historyPointCount,
      int founderPendingCount,
      String accountCash,
      String accountDebt,
      String accountFees) {
    this.schemaVersion = schemaVersion;
    this.fixture = fixture;
    this.status = status;
    this.sourceKey = sourceKey;
    this.sourceVersion = sourceVersion;
    this.sourceHash = sourceHash;
    this.sourceJavaChars = sourceJavaChars;
    this.sourceUtf8Bytes = sourceUtf8Bytes;
    this.blockerCount = blockerCount;
    this.warningCount = warningCount;
    this.itemCount = itemCount;
    this.differenceCount = differenceCount;
    this.seed = seed;
    this.day = day;
    this.moment = moment;
    this.listedCount = listedCount;
    this.delistedCount = delistedCount;
    this.newsCount = newsCount;
    this.companyCount = companyCount;
    this.positionCount = positionCount;
    this.orderCount = orderCount;
    this.tradeCount = tradeCount;
    this.historyPointCount = historyPointCount;
    this.founderPendingCount = founderPendingCount;
    this.accountCash = accountCash;
    this.accountDebt = accountDebt;
    this.accountFees = accountFees;
  }

  int schemaVersion() {
    return schemaVersion;
  }

  String fixture() {
    return fixture;
  }

  String status() {
    return status;
  }

  boolean isBlocked() {
    return "BLOCKED".equals(status);
  }

  String sourceKey() {
    return sourceKey;
  }

  int sourceVersion() {
    return sourceVersion;
  }

  String sourceHash() {
    return sourceHash;
  }

  long sourceJavaChars() {
    return sourceJavaChars;
  }

  long sourceUtf8Bytes() {
    return sourceUtf8Bytes;
  }

  int blockerCount() {
    return blockerCount;
  }

  int warningCount() {
    return warningCount;
  }

  int itemCount() {
    return itemCount;
  }

  int differenceCount() {
    return differenceCount;
  }

  long seed() {
    return seed;
  }

  int day() {
    return day;
  }

  long moment() {
    return moment;
  }

  int listedCount() {
    return listedCount;
  }

  int delistedCount() {
    return delistedCount;
  }

  int newsCount() {
    return newsCount;
  }

  int companyCount() {
    return companyCount;
  }

  int positionCount() {
    return positionCount;
  }

  int orderCount() {
    return orderCount;
  }

  int tradeCount() {
    return tradeCount;
  }

  int historyPointCount() {
    return historyPointCount;
  }

  int founderPendingCount() {
    return founderPendingCount;
  }

  String accountCash() {
    return accountCash;
  }

  String accountDebt() {
    return accountDebt;
  }

  String accountFees() {
    return accountFees;
  }

  private static String required(Properties properties, String key) {
    String value = properties.getProperty(key);
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalArgumentException("Missing Stage 1 legacy preview vector field: " + key);
    }
    return Objects.requireNonNull(value, key);
  }

  private static int integer(Properties properties, String key) {
    return Integer.parseInt(required(properties, key));
  }

  private static long longValue(Properties properties, String key) {
    return Long.parseLong(required(properties, key));
  }
}
