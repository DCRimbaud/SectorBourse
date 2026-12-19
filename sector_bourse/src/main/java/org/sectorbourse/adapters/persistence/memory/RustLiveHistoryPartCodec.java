/*
 * 职责：把 Rust live 运行时 canonical snapshot、可选产品目录和可选商品报价快照封装进六域
 * StateStore 的 HISTORY part。
 * 输入输出：v1 只承载 snapshot；v2 承载 snapshot 与产品目录；v3 再承载商品报价；v4 再承载
 * legacy 基金状态书；v5 将第四载荷升级为基金 runtime；v6 增加可选 NPC 分红 runtime
 * 并分别绑定 SHA-256。
 * 不变量：前缀、长度、摘要、canonical 回编码和 JSON 单行载荷必须全部匹配；旧 v1 继续只读兼容。
 * 边界：只做文档封装和摘要校验，不启动 native，也不解释账户、订单或产品目录业务闭包。
 * 失败语义：任何格式、摘要、版本或载荷不一致都拒绝，不把未知 HISTORY 载荷当默认值；
 * 报价载荷必须与产品目录同时存在。
 * 最近修改：2026-12-09 14:40:00 +08:00。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationDomain;

/** Rust 权威 live 状态的 HISTORY 域过渡封装。 */
public final class RustLiveHistoryPartCodec {
  /** 旧版只含 snapshot 的稳定前缀。 */
  public static final String PREFIX = "SXB-RUST-LIVE-V1";

  /** 同时含 snapshot 与产品目录的稳定前缀。 */
  public static final String PREFIX_V2 = "SXB-RUST-LIVE-V2";

  /** 同时含 snapshot、产品目录与商品报价快照的稳定前缀。 */
  public static final String PREFIX_V3 = "SXB-RUST-LIVE-V3";

  /** 同时含 snapshot、产品目录、商品报价与基金状态书的稳定前缀。 */
  public static final String PREFIX_V4 = "SXB-RUST-LIVE-V4";

  /** 同时含 snapshot、产品目录、商品报价与基金 runtime 的稳定前缀。 */
  public static final String PREFIX_V5 = "SXB-RUST-LIVE-V5";

  /** 同时含基金 runtime 和 NPC 分红 runtime 的稳定前缀。 */
  public static final String PREFIX_V6 = "SXB-RUST-LIVE-V6";

  /** Canonical 摘要文本前缀。 */
  private static final String HASH_PREFIX = "sha256:";

  /** 摘要文本包含算法前缀的固定长度。 */
  private static final int HASH_TEXT_LENGTH = HASH_PREFIX.length() + 64;

  /** 允许嵌入的最大 live snapshot UTF-16 字符数，与 ABI 输入上限一致。 */
  public static final int MAX_PAYLOAD_CHARACTERS = 96 * 1024 * 1024;

  /** 允许嵌入的最大产品目录 UTF-16 字符数，与 ABI 产品目录上限一致。 */
  public static final int MAX_PRODUCT_CATALOG_CHARACTERS = 16 * 1024 * 1024;

  /** 允许嵌入的最大商品报价快照 UTF-16 字符数。 */
  public static final int MAX_PRODUCT_QUOTE_CHARACTERS = 64 * 1024 * 1024;

  /** 允许嵌入的最大基金状态书 UTF-16 字符数。 */
  public static final int MAX_FUND_BOOK_CHARACTERS = 32 * 1024 * 1024;

  /** 允许嵌入的最大基金 runtime UTF-16 字符数。 */
  public static final int MAX_FUND_RUNTIME_CHARACTERS = 64 * 1024 * 1024;

  /** 允许嵌入的最大 NPC 分红 runtime UTF-16 字符数。 */
  public static final int MAX_DIVIDEND_RUNTIME_CHARACTERS = 64 * 1024 * 1024;

  /** v6 可选基金载荷缺失时的固定单行哨兵。 */
  private static final String ABSENT_PAYLOAD = "none";

  private RustLiveHistoryPartCodec() {}

  /**
   * 把已验证 Rust 规范快照包装为旧版 HISTORY part。
   *
   * @param canonicalSnapshotJson Rust 规范 live 快照
   * @return 带版本前缀和 payload 摘要的历史载荷
   */
  public static String encode(String canonicalSnapshotJson) {
    return encode(canonicalSnapshotJson, null);
  }

  /**
   * 把 Rust 规范快照和可选产品目录包装为 HISTORY part。
   *
   * @param canonicalSnapshotJson Rust 规范 live 快照
   * @param canonicalProductCatalogJson 可选 canonical 产品目录
   * @return 无目录时为 v1，有目录时为 v2
   */
  public static String encode(String canonicalSnapshotJson, String canonicalProductCatalogJson) {
    return encode(canonicalSnapshotJson, canonicalProductCatalogJson, null);
  }

  /**
   * 把 Rust 规范快照、可选产品目录和可选商品报价快照包装为 HISTORY part。
   *
   * @param canonicalSnapshotJson Rust 规范 live 快照
   * @param canonicalProductCatalogJson 可选 canonical 产品目录
   * @param canonicalProductQuoteJson 可选 canonical 商品报价快照
   * @return 按载荷选择 v1、v2 或 v3
   */
  public static String encode(
      String canonicalSnapshotJson,
      String canonicalProductCatalogJson,
      String canonicalProductQuoteJson) {
    return encode(
        canonicalSnapshotJson, canonicalProductCatalogJson, canonicalProductQuoteJson, null);
  }

  /**
   * 把 Rust 规范快照、产品状态和可选基金状态书包装为 HISTORY part。
   *
   * @param canonicalSnapshotJson Rust 规范 live 快照
   * @param canonicalProductCatalogJson 可选 canonical 产品目录
   * @param canonicalProductQuoteJson 可选 canonical 商品报价快照
   * @param canonicalFundBookJson 可选 canonical 基金状态书
   * @return 按载荷选择 v1 到 v4
   */
  public static String encode(
      String canonicalSnapshotJson,
      String canonicalProductCatalogJson,
      String canonicalProductQuoteJson,
      String canonicalFundBookJson) {
    return encode(
        canonicalSnapshotJson,
        canonicalProductCatalogJson,
        canonicalProductQuoteJson,
        canonicalFundBookJson,
        null);
  }

  /**
   * 把 Rust 规范快照、产品状态、legacy 基金书或基金 runtime 包装为 HISTORY part。
   *
   * @param canonicalSnapshotJson Rust 规范 live 快照
   * @param canonicalProductCatalogJson 可选 canonical 产品目录
   * @param canonicalProductQuoteJson 可选 canonical 商品报价快照
   * @param canonicalFundBookJson 可选 legacy 基金状态书
   * @param canonicalFundRuntimeJson 可选基金 runtime 快照
   * @return 按载荷选择 v1 到 v5
   */
  public static String encode(
      String canonicalSnapshotJson,
      String canonicalProductCatalogJson,
      String canonicalProductQuoteJson,
      String canonicalFundBookJson,
      String canonicalFundRuntimeJson) {
    return encode(
        canonicalSnapshotJson,
        canonicalProductCatalogJson,
        canonicalProductQuoteJson,
        canonicalFundBookJson,
        canonicalFundRuntimeJson,
        null);
  }

  /**
   * 把 Rust 规范快照、产品状态、可选基金 runtime 和可选 NPC 分红 runtime 包装为 v6。
   *
   * <p>v6 固定保留基金载荷槽位；没有基金快照时使用 {@code none} 哨兵。分红 runtime 不能与 legacy FundBook 同时出现，且必须与产品目录/报价同时存在。
   */
  public static String encode(
      String canonicalSnapshotJson,
      String canonicalProductCatalogJson,
      String canonicalProductQuoteJson,
      String canonicalFundBookJson,
      String canonicalFundRuntimeJson,
      String canonicalDividendRuntimeJson) {
    if (canonicalFundBookJson != null && canonicalFundRuntimeJson != null) {
      throw new IllegalArgumentException(
          "legacy fund book and fund runtime cannot be stored in one HISTORY payload");
    }
    String snapshot =
        requirePayload(canonicalSnapshotJson, MAX_PAYLOAD_CHARACTERS, "Rust live snapshot");
    if ((canonicalFundBookJson != null
            || canonicalFundRuntimeJson != null
            || canonicalDividendRuntimeJson != null)
        && (canonicalProductCatalogJson == null || canonicalProductQuoteJson == null)) {
      throw new IllegalArgumentException(
          "Rust fund state requires product catalog and product quote snapshots");
    }
    if (canonicalProductQuoteJson != null && canonicalProductCatalogJson == null) {
      throw new IllegalArgumentException("Rust product quotes require a product catalog");
    }
    if (canonicalProductCatalogJson == null) {
      return PREFIX + "\n" + CanonicalPersistenceCodec.hashText(snapshot) + "\n" + snapshot;
    }
    String catalog =
        requirePayload(
            canonicalProductCatalogJson, MAX_PRODUCT_CATALOG_CHARACTERS, "Rust product catalog");
    if (canonicalProductQuoteJson != null) {
      String quotes =
          requirePayload(
              canonicalProductQuoteJson,
              MAX_PRODUCT_QUOTE_CHARACTERS,
              "Rust product quote snapshot");
      if (canonicalDividendRuntimeJson != null) {
        if (canonicalFundBookJson != null) {
          throw new IllegalArgumentException(
              "HISTORY v6 cannot contain a legacy fund book and dividend runtime together");
        }
        String fund =
            canonicalFundRuntimeJson == null
                ? ABSENT_PAYLOAD
                : requirePayload(
                    canonicalFundRuntimeJson, MAX_FUND_RUNTIME_CHARACTERS, "Rust fund runtime");
        String dividend =
            requirePayload(
                canonicalDividendRuntimeJson,
                MAX_DIVIDEND_RUNTIME_CHARACTERS,
                "Rust dividend runtime");
        return PREFIX_V6
            + "\n"
            + CanonicalPersistenceCodec.hashText(snapshot)
            + "\n"
            + CanonicalPersistenceCodec.hashText(catalog)
            + "\n"
            + CanonicalPersistenceCodec.hashText(quotes)
            + "\n"
            + (ABSENT_PAYLOAD.equals(fund)
                ? ABSENT_PAYLOAD
                : CanonicalPersistenceCodec.hashText(fund))
            + "\n"
            + CanonicalPersistenceCodec.hashText(dividend)
            + "\n"
            + snapshot
            + "\n"
            + catalog
            + "\n"
            + quotes
            + "\n"
            + fund
            + "\n"
            + dividend;
      }
      if (canonicalFundRuntimeJson != null) {
        String fundRuntime =
            requirePayload(
                canonicalFundRuntimeJson, MAX_FUND_RUNTIME_CHARACTERS, "Rust fund runtime");
        return PREFIX_V5
            + "\n"
            + CanonicalPersistenceCodec.hashText(snapshot)
            + "\n"
            + CanonicalPersistenceCodec.hashText(catalog)
            + "\n"
            + CanonicalPersistenceCodec.hashText(quotes)
            + "\n"
            + CanonicalPersistenceCodec.hashText(fundRuntime)
            + "\n"
            + snapshot
            + "\n"
            + catalog
            + "\n"
            + quotes
            + "\n"
            + fundRuntime;
      }
      if (canonicalFundBookJson != null) {
        String fundBook =
            requirePayload(canonicalFundBookJson, MAX_FUND_BOOK_CHARACTERS, "Rust fund book");
        return PREFIX_V4
            + "\n"
            + CanonicalPersistenceCodec.hashText(snapshot)
            + "\n"
            + CanonicalPersistenceCodec.hashText(catalog)
            + "\n"
            + CanonicalPersistenceCodec.hashText(quotes)
            + "\n"
            + CanonicalPersistenceCodec.hashText(fundBook)
            + "\n"
            + snapshot
            + "\n"
            + catalog
            + "\n"
            + quotes
            + "\n"
            + fundBook;
      }
      return PREFIX_V3
          + "\n"
          + CanonicalPersistenceCodec.hashText(snapshot)
          + "\n"
          + CanonicalPersistenceCodec.hashText(catalog)
          + "\n"
          + CanonicalPersistenceCodec.hashText(quotes)
          + "\n"
          + snapshot
          + "\n"
          + catalog
          + "\n"
          + quotes;
    }
    return PREFIX_V2
        + "\n"
        + CanonicalPersistenceCodec.hashText(snapshot)
        + "\n"
        + CanonicalPersistenceCodec.hashText(catalog)
        + "\n"
        + snapshot
        + "\n"
        + catalog;
  }

  /**
   * 严格读取可识别 HISTORY part，并只返回 snapshot。
   *
   * <p>旧 runtime 占位标记返回空；Rust v1/v2 载体必须通过完整校验。
   *
   * @param source 已选 HISTORY part
   * @return Rust canonical live snapshot；旧占位返回空
   */
  public static String decodeOptional(String source) {
    return decode(source).snapshotText();
  }

  /**
   * 严格读取可识别 HISTORY part，并返回 snapshot 与可选产品目录。
   *
   * @param source 已选 HISTORY part
   * @return 已校验的 HISTORY 载荷；旧占位返回全空结果
   */
  public static Decoded decode(String source) {
    Objects.requireNonNull(source, "source");
    if (source.startsWith(PREFIX_V6 + "\n")) {
      return decodeV6(source);
    }
    if (source.startsWith(PREFIX_V5 + "\n")) {
      return decodeV5(source);
    }
    if (source.startsWith(PREFIX_V4 + "\n")) {
      return decodeV4(source);
    }
    if (source.startsWith(PREFIX_V3 + "\n")) {
      return decodeV3(source);
    }
    if (source.startsWith(PREFIX_V2 + "\n")) {
      return decodeV2(source);
    }
    if (!source.startsWith(PREFIX + "\n")) {
      RuntimeDomainPlaceholderCodec.verify(source, GenerationDomain.HISTORY);
      return new Decoded(null, null, null, null, null, null);
    }
    int hashStart = PREFIX.length() + 1;
    int payloadStart = source.indexOf('\n', hashStart);
    if (payloadStart < 0 || payloadStart != hashStart + HASH_TEXT_LENGTH) {
      throw new IllegalArgumentException("Rust live HISTORY header is malformed");
    }
    String expectedHash = source.substring(hashStart, payloadStart);
    requireLowercaseSha256(expectedHash);
    String payload = source.substring(payloadStart + 1);
    requirePayload(payload, MAX_PAYLOAD_CHARACTERS, "Rust live snapshot");
    String actualHash = CanonicalPersistenceCodec.hashText(payload);
    if (!expectedHash.equals(actualHash)) {
      throw new IllegalArgumentException("Rust live HISTORY payload hash mismatch");
    }
    if (!encode(payload).equals(source)) {
      throw new IllegalArgumentException("Rust live HISTORY is not canonical");
    }
    return new Decoded(payload, null, null, null, null, null);
  }

  /** 严格解析 v2 双载荷格式。 */
  private static Decoded decodeV2(String source) {
    int snapshotHashStart = PREFIX_V2.length() + 1;
    int snapshotHashEnd = source.indexOf('\n', snapshotHashStart);
    if (snapshotHashEnd < 0 || snapshotHashEnd != snapshotHashStart + HASH_TEXT_LENGTH) {
      throw new IllegalArgumentException("Rust live HISTORY v2 snapshot hash is malformed");
    }
    int catalogHashStart = snapshotHashEnd + 1;
    int catalogHashEnd = source.indexOf('\n', catalogHashStart);
    if (catalogHashEnd < 0 || catalogHashEnd != catalogHashStart + HASH_TEXT_LENGTH) {
      throw new IllegalArgumentException("Rust live HISTORY v2 catalog hash is malformed");
    }
    int payloadStart = catalogHashEnd + 1;
    int snapshotEnd = source.indexOf('\n', payloadStart);
    if (snapshotEnd <= payloadStart || snapshotEnd == source.length() - 1) {
      throw new IllegalArgumentException("Rust live HISTORY v2 payload header is malformed");
    }
    String expectedSnapshotHash = source.substring(snapshotHashStart, snapshotHashEnd);
    String expectedCatalogHash = source.substring(catalogHashStart, catalogHashEnd);
    requireLowercaseSha256(expectedSnapshotHash);
    requireLowercaseSha256(expectedCatalogHash);
    String snapshot = source.substring(payloadStart, snapshotEnd);
    String catalog = source.substring(snapshotEnd + 1);
    requirePayload(snapshot, MAX_PAYLOAD_CHARACTERS, "Rust live snapshot");
    requirePayload(catalog, MAX_PRODUCT_CATALOG_CHARACTERS, "Rust product catalog");
    if (!expectedSnapshotHash.equals(CanonicalPersistenceCodec.hashText(snapshot))) {
      throw new IllegalArgumentException("Rust live HISTORY v2 snapshot hash mismatch");
    }
    if (!expectedCatalogHash.equals(CanonicalPersistenceCodec.hashText(catalog))) {
      throw new IllegalArgumentException("Rust live HISTORY v2 catalog hash mismatch");
    }
    if (!encode(snapshot, catalog).equals(source)) {
      throw new IllegalArgumentException("Rust live HISTORY v2 is not canonical");
    }
    return new Decoded(snapshot, catalog, null, null, null, null);
  }

  /** 严格解析 v3 三载荷格式。 */
  private static Decoded decodeV3(String source) {
    int snapshotHashStart = PREFIX_V3.length() + 1;
    int snapshotHashEnd = source.indexOf('\n', snapshotHashStart);
    requireHashBoundary(snapshotHashStart, snapshotHashEnd, "v3 snapshot");
    int catalogHashStart = snapshotHashEnd + 1;
    int catalogHashEnd = source.indexOf('\n', catalogHashStart);
    requireHashBoundary(catalogHashStart, catalogHashEnd, "v3 catalog");
    int quoteHashStart = catalogHashEnd + 1;
    int quoteHashEnd = source.indexOf('\n', quoteHashStart);
    requireHashBoundary(quoteHashStart, quoteHashEnd, "v3 quote");
    int payloadStart = quoteHashEnd + 1;
    int snapshotEnd = source.indexOf('\n', payloadStart);
    if (snapshotEnd <= payloadStart) {
      throw new IllegalArgumentException("Rust live HISTORY v3 snapshot payload is malformed");
    }
    int catalogEnd = source.indexOf('\n', snapshotEnd + 1);
    if (catalogEnd <= snapshotEnd + 1 || catalogEnd == source.length() - 1) {
      throw new IllegalArgumentException("Rust live HISTORY v3 catalog payload is malformed");
    }
    String expectedSnapshotHash = source.substring(snapshotHashStart, snapshotHashEnd);
    String expectedCatalogHash = source.substring(catalogHashStart, catalogHashEnd);
    String expectedQuoteHash = source.substring(quoteHashStart, quoteHashEnd);
    requireLowercaseSha256(expectedSnapshotHash);
    requireLowercaseSha256(expectedCatalogHash);
    requireLowercaseSha256(expectedQuoteHash);
    String snapshot = source.substring(payloadStart, snapshotEnd);
    String catalog = source.substring(snapshotEnd + 1, catalogEnd);
    String quotes = source.substring(catalogEnd + 1);
    requirePayload(snapshot, MAX_PAYLOAD_CHARACTERS, "Rust live snapshot");
    requirePayload(catalog, MAX_PRODUCT_CATALOG_CHARACTERS, "Rust product catalog");
    requirePayload(quotes, MAX_PRODUCT_QUOTE_CHARACTERS, "Rust product quote snapshot");
    if (!expectedSnapshotHash.equals(CanonicalPersistenceCodec.hashText(snapshot))) {
      throw new IllegalArgumentException("Rust live HISTORY v3 snapshot hash mismatch");
    }
    if (!expectedCatalogHash.equals(CanonicalPersistenceCodec.hashText(catalog))) {
      throw new IllegalArgumentException("Rust live HISTORY v3 catalog hash mismatch");
    }
    if (!expectedQuoteHash.equals(CanonicalPersistenceCodec.hashText(quotes))) {
      throw new IllegalArgumentException("Rust live HISTORY v3 quote hash mismatch");
    }
    if (!encode(snapshot, catalog, quotes).equals(source)) {
      throw new IllegalArgumentException("Rust live HISTORY v3 is not canonical");
    }
    return new Decoded(snapshot, catalog, quotes, null, null, null);
  }

  /** 严格解析 v4 四载荷格式，第四载荷保持 legacy FundBook 语义。 */
  private static Decoded decodeV4(String source) {
    return decodeFundStatePayload(
        source, PREFIX_V4, "v4", "Rust fund book", MAX_FUND_BOOK_CHARACTERS, false);
  }

  /** 严格解析 v6 五载荷格式，基金槽位可为 {@code none}。 */
  private static Decoded decodeV6(String source) {
    int snapshotHashStart = PREFIX_V6.length() + 1;
    int snapshotHashEnd = source.indexOf('\n', snapshotHashStart);
    requireHashBoundary(snapshotHashStart, snapshotHashEnd, "v6 snapshot");
    int catalogHashStart = snapshotHashEnd + 1;
    int catalogHashEnd = source.indexOf('\n', catalogHashStart);
    requireHashBoundary(catalogHashStart, catalogHashEnd, "v6 catalog");
    int quoteHashStart = catalogHashEnd + 1;
    int quoteHashEnd = source.indexOf('\n', quoteHashStart);
    requireHashBoundary(quoteHashStart, quoteHashEnd, "v6 quote");
    int fundHashStart = quoteHashEnd + 1;
    int fundHashEnd = source.indexOf('\n', fundHashStart);
    if (fundHashEnd < 0) {
      throw new IllegalArgumentException("Rust live HISTORY v6 fund hash is malformed");
    }
    String expectedFundHash = source.substring(fundHashStart, fundHashEnd);
    boolean hasFund = !ABSENT_PAYLOAD.equals(expectedFundHash);
    if (hasFund) {
      requireLowercaseSha256(expectedFundHash);
    }
    int dividendHashStart = fundHashEnd + 1;
    int dividendHashEnd = source.indexOf('\n', dividendHashStart);
    requireHashBoundary(dividendHashStart, dividendHashEnd, "v6 dividend");
    int payloadStart = dividendHashEnd + 1;
    int snapshotEnd = source.indexOf('\n', payloadStart);
    int catalogEnd = source.indexOf('\n', snapshotEnd + 1);
    int quoteEnd = source.indexOf('\n', catalogEnd + 1);
    int fundEnd = source.indexOf('\n', quoteEnd + 1);
    if (snapshotEnd <= payloadStart
        || catalogEnd <= snapshotEnd + 1
        || quoteEnd <= catalogEnd + 1
        || fundEnd <= quoteEnd + 1
        || fundEnd == source.length() - 1) {
      throw new IllegalArgumentException("Rust live HISTORY v6 payload header is malformed");
    }
    String expectedSnapshotHash = source.substring(snapshotHashStart, snapshotHashEnd);
    String expectedCatalogHash = source.substring(catalogHashStart, catalogHashEnd);
    String expectedQuoteHash = source.substring(quoteHashStart, quoteHashEnd);
    String expectedDividendHash = source.substring(dividendHashStart, dividendHashEnd);
    requireLowercaseSha256(expectedSnapshotHash);
    requireLowercaseSha256(expectedCatalogHash);
    requireLowercaseSha256(expectedQuoteHash);
    requireLowercaseSha256(expectedDividendHash);
    String snapshot = source.substring(payloadStart, snapshotEnd);
    String catalog = source.substring(snapshotEnd + 1, catalogEnd);
    String quotes = source.substring(catalogEnd + 1, quoteEnd);
    String fund = source.substring(quoteEnd + 1, fundEnd);
    String dividend = source.substring(fundEnd + 1);
    if (hasFund != !ABSENT_PAYLOAD.equals(fund)) {
      throw new IllegalArgumentException("Rust live HISTORY v6 fund presence mismatch");
    }
    requirePayload(snapshot, MAX_PAYLOAD_CHARACTERS, "Rust live snapshot");
    requirePayload(catalog, MAX_PRODUCT_CATALOG_CHARACTERS, "Rust product catalog");
    requirePayload(quotes, MAX_PRODUCT_QUOTE_CHARACTERS, "Rust product quote snapshot");
    requirePayload(dividend, MAX_DIVIDEND_RUNTIME_CHARACTERS, "Rust dividend runtime");
    if (hasFund) {
      requirePayload(fund, MAX_FUND_RUNTIME_CHARACTERS, "Rust fund runtime");
    }
    if (!expectedSnapshotHash.equals(CanonicalPersistenceCodec.hashText(snapshot))
        || !expectedCatalogHash.equals(CanonicalPersistenceCodec.hashText(catalog))
        || !expectedQuoteHash.equals(CanonicalPersistenceCodec.hashText(quotes))
        || (hasFund && !expectedFundHash.equals(CanonicalPersistenceCodec.hashText(fund)))
        || !expectedDividendHash.equals(CanonicalPersistenceCodec.hashText(dividend))) {
      throw new IllegalArgumentException("Rust live HISTORY v6 payload hash mismatch");
    }
    String canonical = encode(snapshot, catalog, quotes, null, hasFund ? fund : null, dividend);
    if (!canonical.equals(source)) {
      throw new IllegalArgumentException("Rust live HISTORY v6 is not canonical");
    }
    return new Decoded(snapshot, catalog, quotes, null, hasFund ? fund : null, dividend);
  }

  /** 严格解析 v5 四载荷格式，第四载荷必须是基金 runtime。 */
  private static Decoded decodeV5(String source) {
    return decodeFundStatePayload(
        source, PREFIX_V5, "v5", "Rust fund runtime", MAX_FUND_RUNTIME_CHARACTERS, true);
  }

  private static Decoded decodeFundStatePayload(
      String source,
      String prefix,
      String versionLabel,
      String fundPayloadLabel,
      int fundMaximumCharacters,
      boolean runtime) {
    int snapshotHashStart = prefix.length() + 1;
    int snapshotHashEnd = source.indexOf('\n', snapshotHashStart);
    requireHashBoundary(snapshotHashStart, snapshotHashEnd, versionLabel + " snapshot");
    int catalogHashStart = snapshotHashEnd + 1;
    int catalogHashEnd = source.indexOf('\n', catalogHashStart);
    requireHashBoundary(catalogHashStart, catalogHashEnd, versionLabel + " catalog");
    int quoteHashStart = catalogHashEnd + 1;
    int quoteHashEnd = source.indexOf('\n', quoteHashStart);
    requireHashBoundary(quoteHashStart, quoteHashEnd, versionLabel + " quote");
    int fundHashStart = quoteHashEnd + 1;
    int fundHashEnd = source.indexOf('\n', fundHashStart);
    requireHashBoundary(fundHashStart, fundHashEnd, versionLabel + " fund");
    int payloadStart = fundHashEnd + 1;
    int snapshotEnd = source.indexOf('\n', payloadStart);
    int catalogEnd = source.indexOf('\n', snapshotEnd + 1);
    int quoteEnd = source.indexOf('\n', catalogEnd + 1);
    if (snapshotEnd <= payloadStart
        || catalogEnd <= snapshotEnd + 1
        || quoteEnd <= catalogEnd + 1
        || quoteEnd == source.length() - 1) {
      throw new IllegalArgumentException(
          "Rust live HISTORY " + versionLabel + " payload header is malformed");
    }
    String expectedSnapshotHash = source.substring(snapshotHashStart, snapshotHashEnd);
    String expectedCatalogHash = source.substring(catalogHashStart, catalogHashEnd);
    String expectedQuoteHash = source.substring(quoteHashStart, quoteHashEnd);
    String expectedFundHash = source.substring(fundHashStart, fundHashEnd);
    requireLowercaseSha256(expectedSnapshotHash);
    requireLowercaseSha256(expectedCatalogHash);
    requireLowercaseSha256(expectedQuoteHash);
    requireLowercaseSha256(expectedFundHash);
    String snapshot = source.substring(payloadStart, snapshotEnd);
    String catalog = source.substring(snapshotEnd + 1, catalogEnd);
    String quotes = source.substring(catalogEnd + 1, quoteEnd);
    String fund = source.substring(quoteEnd + 1);
    requirePayload(snapshot, MAX_PAYLOAD_CHARACTERS, "Rust live snapshot");
    requirePayload(catalog, MAX_PRODUCT_CATALOG_CHARACTERS, "Rust product catalog");
    requirePayload(quotes, MAX_PRODUCT_QUOTE_CHARACTERS, "Rust product quote snapshot");
    requirePayload(fund, fundMaximumCharacters, fundPayloadLabel);
    if (!expectedSnapshotHash.equals(CanonicalPersistenceCodec.hashText(snapshot))
        || !expectedCatalogHash.equals(CanonicalPersistenceCodec.hashText(catalog))
        || !expectedQuoteHash.equals(CanonicalPersistenceCodec.hashText(quotes))
        || !expectedFundHash.equals(CanonicalPersistenceCodec.hashText(fund))) {
      throw new IllegalArgumentException(
          "Rust live HISTORY " + versionLabel + " payload hash mismatch");
    }
    String canonical =
        runtime
            ? encode(snapshot, catalog, quotes, null, fund)
            : encode(snapshot, catalog, quotes, fund, null);
    if (!canonical.equals(source)) {
      throw new IllegalArgumentException("Rust live HISTORY " + versionLabel + " is not canonical");
    }
    return runtime
        ? new Decoded(snapshot, catalog, quotes, null, fund, null)
        : new Decoded(snapshot, catalog, quotes, fund, null, null);
  }

  private static void requireHashBoundary(int hashStart, int hashEnd, String label) {
    if (hashEnd < 0 || hashEnd != hashStart + HASH_TEXT_LENGTH) {
      throw new IllegalArgumentException("Rust live HISTORY " + label + " hash is malformed");
    }
  }

  /** 校验 payload 范围、单行性和 HISTORY 前缀隔离。 */
  private static String requirePayload(String value, int maximumCharacters, String label) {
    Objects.requireNonNull(value, "payload");
    if (value.isEmpty() || value.length() > maximumCharacters) {
      throw new IllegalArgumentException(
          label + " payload must contain 1 to " + maximumCharacters + " characters");
    }
    if (ABSENT_PAYLOAD.equals(value)) {
      throw new IllegalArgumentException(
          label + " payload must not use the reserved HISTORY v6 absent sentinel");
    }
    if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
      throw new IllegalArgumentException(label + " payload must be single-line canonical JSON");
    }
    if (value.startsWith(PREFIX + "\n")
        || value.startsWith(PREFIX_V2 + "\n")
        || value.startsWith(PREFIX_V3 + "\n")
        || value.startsWith(PREFIX_V4 + "\n")
        || value.startsWith(PREFIX_V5 + "\n")
        || value.startsWith(PREFIX_V6 + "\n")) {
      throw new IllegalArgumentException(label + " payload contains a HISTORY wrapper");
    }
    return value;
  }

  /** 校验固定长度小写 SHA-256。 */
  private static void requireLowercaseSha256(String value) {
    if (!value.startsWith(HASH_PREFIX) || value.length() != HASH_TEXT_LENGTH) {
      throw new IllegalArgumentException(
          "Rust live HISTORY hash must contain sha256: plus 64 characters");
    }
    for (int index = HASH_PREFIX.length(); index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(
            "Rust live HISTORY hash must contain lowercase hexadecimal");
      }
    }
  }

  /** 已校验的 HISTORY 内容。 */
  public static final class Decoded {
    private final String snapshotText;
    private final String productCatalogText;
    private final String productQuoteText;
    private final String fundBookText;
    private final String fundRuntimeText;
    private final String dividendRuntimeText;

    private Decoded(
        String snapshotText,
        String productCatalogText,
        String productQuoteText,
        String fundBookText,
        String fundRuntimeText,
        String dividendRuntimeText) {
      this.snapshotText = snapshotText;
      this.productCatalogText = productCatalogText;
      this.productQuoteText = productQuoteText;
      this.fundBookText = fundBookText;
      this.fundRuntimeText = fundRuntimeText;
      this.dividendRuntimeText = dividendRuntimeText;
    }

    /** 返回可选 Rust live snapshot。 */
    public String snapshotText() {
      return snapshotText;
    }

    /** 返回可选 canonical 产品目录。 */
    public String productCatalogText() {
      return productCatalogText;
    }

    /** 返回可选 canonical 商品报价快照。 */
    public String productQuoteText() {
      return productQuoteText;
    }

    /** 返回可选 canonical 基金状态书。 */
    public String fundBookText() {
      return fundBookText;
    }

    /** 返回可选 canonical 基金 runtime 快照。 */
    public String fundRuntimeText() {
      return fundRuntimeText;
    }

    /** 返回可选 canonical NPC 分红 runtime 快照。 */
    public String dividendRuntimeText() {
      return dividendRuntimeText;
    }
  }
}
