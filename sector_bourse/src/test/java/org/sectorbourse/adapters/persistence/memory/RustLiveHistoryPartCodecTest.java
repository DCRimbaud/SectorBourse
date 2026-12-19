/*
 * 测试职责：锁定 Rust live HISTORY v1-v6 载体的前缀、摘要、产品状态和严格读取语义。
 * 关键不变量：篡改 payload 或摘要必须拒绝；旧 runtime 占位仍可作为无 Rust 快照读取。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;

/** 保护 Rust live snapshot 与 StateStore HISTORY 域之间的边界。 */
class RustLiveHistoryPartCodecTest {
  @Test
  void roundTripsCanonicalPayloadAndKeepsLegacyPlaceholderReadable() {
    String payload = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String encoded = RustLiveHistoryPartCodec.encode(payload);
    assertTrue(encoded.startsWith(RustLiveHistoryPartCodec.PREFIX + "\n"));
    assertEquals(payload, RustLiveHistoryPartCodec.decodeOptional(encoded));
    assertNull(
        RustLiveHistoryPartCodec.decodeOptional(
            RuntimeDomainPlaceholderCodec.encode(GenerationDomain.HISTORY)));
  }

  @Test
  void v2RoundTripsSnapshotAndProductCatalogWithIndependentHashes() {
    String snapshot = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    String encoded = RustLiveHistoryPartCodec.encode(snapshot, catalog);
    assertTrue(encoded.startsWith(RustLiveHistoryPartCodec.PREFIX_V2 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(encoded);
    assertEquals(snapshot, decoded.snapshotText());
    assertEquals(catalog, decoded.productCatalogText());
    assertEquals(snapshot, RustLiveHistoryPartCodec.decodeOptional(encoded));

    String catalogTampered = encoded.replace(catalog, catalog.replace("1", "2"));
    assertThrows(
        IllegalArgumentException.class, () -> RustLiveHistoryPartCodec.decode(catalogTampered));
  }

  @Test
  void v3RoundTripsSnapshotCatalogAndProductQuotesWithIndependentHashes() {
    String snapshot = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"product-quotes\"}";
    String encoded = RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes);
    assertTrue(encoded.startsWith(RustLiveHistoryPartCodec.PREFIX_V3 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(encoded);
    assertEquals(snapshot, decoded.snapshotText());
    assertEquals(catalog, decoded.productCatalogText());
    assertEquals(quotes, decoded.productQuoteText());
    assertEquals(snapshot, RustLiveHistoryPartCodec.decodeOptional(encoded));

    String quoteTampered = encoded.replace(quotes, quotes.replace("1", "2"));
    assertThrows(
        IllegalArgumentException.class, () -> RustLiveHistoryPartCodec.decode(quoteTampered));
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.encode(snapshot, null, quotes));
  }

  @Test
  void v4RoundTripsSnapshotCatalogQuotesAndFundBookWithIndependentHashes() {
    String snapshot = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"product-quotes\"}";
    String fund = "{\"schemaVersion\":1,\"stateHash\":\"fund-book\"}";
    String encoded = RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes, fund);
    assertTrue(encoded.startsWith(RustLiveHistoryPartCodec.PREFIX_V4 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(encoded);
    assertEquals(snapshot, decoded.snapshotText());
    assertEquals(catalog, decoded.productCatalogText());
    assertEquals(quotes, decoded.productQuoteText());
    assertEquals(fund, decoded.fundBookText());
    assertNull(decoded.fundRuntimeText());
    String fundTampered = encoded.replace(fund, fund.replace("1", "2"));
    assertThrows(
        IllegalArgumentException.class, () -> RustLiveHistoryPartCodec.decode(fundTampered));
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.encode(snapshot, catalog, null, fund));
  }

  @Test
  void v5RoundTripsFundRuntimeAndRemainsByteStable() {
    String snapshot = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"product-quotes\"}";
    String runtime =
        "{\"schemaVersion\":1,\"runtimeId\":\"runtime-a\",\"serviceTick\":12,\"serviceDay\":6}";
    String encoded = RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes, null, runtime);
    assertTrue(encoded.startsWith(RustLiveHistoryPartCodec.PREFIX_V5 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(encoded);
    assertEquals(snapshot, decoded.snapshotText());
    assertEquals(catalog, decoded.productCatalogText());
    assertEquals(quotes, decoded.productQuoteText());
    assertNull(decoded.fundBookText());
    assertEquals(runtime, decoded.fundRuntimeText());
    assertNull(decoded.dividendRuntimeText());
    assertEquals(
        encoded,
        RustLiveHistoryPartCodec.encode(
            decoded.snapshotText(),
            decoded.productCatalogText(),
            decoded.productQuoteText(),
            decoded.fundBookText(),
            decoded.fundRuntimeText()));

    String runtimeTampered = encoded.replace(runtime, runtime.replace("12", "13"));
    assertThrows(
        IllegalArgumentException.class, () -> RustLiveHistoryPartCodec.decode(runtimeTampered));
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes, "book", runtime));
  }

  @Test
  void v6RoundTripsDividendRuntimeWithAndWithoutFundRuntime() {
    String snapshot = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"product-quotes\"}";
    String fundRuntime =
        "{\"schemaVersion\":1,\"runtimeId\":\"fund-runtime\",\"serviceTick\":12,\"serviceDay\":6}";
    String dividendRuntime =
        "{\"schemaVersion\":1,\"runtimeId\":\"dividend-runtime\",\"serviceDay\":6}";
    String withFund =
        RustLiveHistoryPartCodec.encode(
            snapshot, catalog, quotes, null, fundRuntime, dividendRuntime);
    assertTrue(withFund.startsWith(RustLiveHistoryPartCodec.PREFIX_V6 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(withFund);
    assertEquals(snapshot, decoded.snapshotText());
    assertEquals(catalog, decoded.productCatalogText());
    assertEquals(quotes, decoded.productQuoteText());
    assertNull(decoded.fundBookText());
    assertEquals(fundRuntime, decoded.fundRuntimeText());
    assertEquals(dividendRuntime, decoded.dividendRuntimeText());
    assertEquals(
        withFund,
        RustLiveHistoryPartCodec.encode(
            decoded.snapshotText(),
            decoded.productCatalogText(),
            decoded.productQuoteText(),
            decoded.fundBookText(),
            decoded.fundRuntimeText(),
            decoded.dividendRuntimeText()));

    String withoutFund =
        RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes, null, null, dividendRuntime);
    RustLiveHistoryPartCodec.Decoded noFund = RustLiveHistoryPartCodec.decode(withoutFund);
    assertNull(noFund.fundRuntimeText());
    assertEquals(dividendRuntime, noFund.dividendRuntimeText());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RustLiveHistoryPartCodec.encode(snapshot, catalog, null, null, null, dividendRuntime));

    String dividendTampered =
        withFund.replace(
            dividendRuntime, dividendRuntime.replace("\"serviceDay\":6", "\"serviceDay\":7"));
    assertThrows(
        IllegalArgumentException.class, () -> RustLiveHistoryPartCodec.decode(dividendTampered));
  }

  @Test
  void v6RejectsReservedAbsentSentinelAsFundPayload() {
    String snapshot = "{\"schema_version\":1,\"payload\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"product-quotes\"}";
    String dividend = "{\"schemaVersion\":1,\"stateHash\":\"dividend\"}";
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes, null, "none", dividend));
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.encode(snapshot, catalog, quotes, null, "none"));
  }

  @Test
  void rejectsPayloadAndDigestTampering() {
    String encoded = RustLiveHistoryPartCodec.encode("{\"value\":1}");
    String payloadTampered = encoded.replace("{\"value\":1}", "{\"value\":2}");
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.decodeOptional(payloadTampered));
    int hashStart = RustLiveHistoryPartCodec.PREFIX.length() + 1;
    char replacement = encoded.charAt(hashStart) == '0' ? '1' : '0';
    String digestTampered =
        encoded.substring(0, hashStart) + replacement + encoded.substring(hashStart + 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> RustLiveHistoryPartCodec.decodeOptional(digestTampered));
  }
}
