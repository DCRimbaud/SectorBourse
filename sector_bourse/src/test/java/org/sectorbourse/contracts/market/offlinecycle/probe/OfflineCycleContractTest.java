// 针对 Stage 2B 基础切片的外部包黄金向量与契约测试。
// 锁定 provenance、身份投影、tick 策略三个对象的冻结哈希值，任何漂移都意味着编码 ABI 变更。
// 同时验证版本字段冻结、哈希引用仅接受裸小写十六进制且禁止创世哈希、
// 以及来源类型、标识符格式、tick 数量与时长上下界的拒绝语义。

package org.sectorbourse.contracts.market.offlinecycle.probe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.offlinecycle.IssuerInstrumentIdentityProjectionV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineFixtureProvenanceV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineFixtureSourceKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketCommandKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketObjectKindV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineMarketPhaseV1;
import org.sectorbourse.contracts.market.offlinecycle.OfflineTickPolicyV1;

/** 针对 Stage 2B 基础切片的外部包黄金向量与契约测试。 */
class OfflineCycleContractTest {
  private static final String FIXTURE_CONTENT_HASH = repeatPair('1', 'a', 32);
  private static final String SOURCE_LINK_HASH = repeatPair('1', '9', 32);
  private static final String ALLOCATION_POLICY_HASH = repeatPair('1', '7', 32);
  private static final String ALLOCATION_CURVE_HASH = repeatPair('1', '8', 32);

  @Test
  void foundationalObjectsMatchTheFrozenGoldenVectors() {
    OfflineFixtureProvenanceV1 provenance = provenance();
    IssuerInstrumentIdentityProjectionV1 projection = identityProjection();
    OfflineTickPolicyV1 policy = tickPolicy();

    assertEquals(
        "32f4f9616b2cb49d9d9bea1ee4b7384ef4c2b2c0ff9ca4d132568277ff8aa6af",
        provenance.provenanceHash().value());
    assertEquals(
        "b43438fa1842b770197c61cda041e153150a9575d2012cdf3179928e0d123775",
        projection.projectionHash().value());
    assertEquals(
        "3ddfdf682ca554d7d69aa66f4c4b67885bc370c9965dffd7888617245fdd2e2d",
        policy.policyHash().value());
  }

  @Test
  void schemaAndCanonicalVersionsAreFrozen() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineFixtureProvenanceV1.create(
                0,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "fixture.alpha.d1",
                1L,
                "fixture.generator.v1",
                1L,
                OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
                false,
                nonGenesis(FIXTURE_CONTENT_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineFixtureProvenanceV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                2,
                "fixture.alpha.d1",
                1L,
                "fixture.generator.v1",
                1L,
                OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
                false,
                nonGenesis(FIXTURE_CONTENT_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            IssuerInstrumentIdentityProjectionV1.create(
                0,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "sxb.issuer.alpha",
                "sxb.listing.alpha",
                "sxb.equity.alpha",
                1L,
                nonGenesis(SOURCE_LINK_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            IssuerInstrumentIdentityProjectionV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                2,
                "sxb.issuer.alpha",
                "sxb.listing.alpha",
                "sxb.equity.alpha",
                1L,
                nonGenesis(SOURCE_LINK_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineTickPolicyV1.create(
                0,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "offline.policy.alpha",
                1L,
                1,
                240,
                1L,
                nonGenesis(ALLOCATION_POLICY_HASH),
                nonGenesis(ALLOCATION_CURVE_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineTickPolicyV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                2,
                "offline.policy.alpha",
                1L,
                1,
                240,
                1L,
                nonGenesis(ALLOCATION_POLICY_HASH),
                nonGenesis(ALLOCATION_CURVE_HASH)));
  }

  @Test
  void hashReferencesRequireBareLowercaseHexAndRejectGenesisWhenProhibited() {
    String lowercase = repeat('a', 64);
    String uppercase = "A" + lowercase.substring(1);

    assertEquals(lowercase, new HashRefV1(lowercase).value());
    assertEquals(lowercase, nonGenesis(lowercase).value());
    assertEquals(
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        new HashRefV1(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH).value());

    assertThrows(IllegalArgumentException.class, () -> new HashRefV1(uppercase));
    assertThrows(IllegalArgumentException.class, () -> new HashRefV1("sha256:" + lowercase));
    assertThrows(IllegalArgumentException.class, () -> new HashRefV1(lowercase.substring(1)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new NonGenesisHashRefV1(MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH));
  }

  @Test
  void provenanceRejectsNonOfflineAndInvalidVersionOrIdentityValues() {
    assertThrows(NullPointerException.class, () -> provenanceWithSourceKind(null));
    assertThrows(IllegalArgumentException.class, () -> provenanceWithProductionEligible(true));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineFixtureProvenanceV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "fixture.alpha.d1",
                -1L,
                "fixture.generator.v1",
                1L,
                OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
                false,
                nonGenesis(FIXTURE_CONTENT_HASH)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OfflineFixtureProvenanceV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "fixture.alpha.d1",
                1L,
                "fixture.generator.v1",
                -1L,
                OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
                false,
                nonGenesis(FIXTURE_CONTENT_HASH)));
    assertThrows(NullPointerException.class, () -> provenanceWithFixtureId(null));
    assertThrows(IllegalArgumentException.class, () -> provenanceWithFixtureId("Fixture.alpha"));
    assertThrows(NullPointerException.class, () -> provenanceWithGeneratorId(null));
    assertThrows(
        IllegalArgumentException.class, () -> provenanceWithGeneratorId("1fixture.generator.v1"));
    assertThrows(
        NullPointerException.class,
        () ->
            OfflineFixtureProvenanceV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "fixture.alpha.d1",
                1L,
                "fixture.generator.v1",
                1L,
                OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
                false,
                null));
  }

  @Test
  void identityProjectionRejectsInvalidVersionIdentityAndHashValues() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            IssuerInstrumentIdentityProjectionV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "sxb.issuer.alpha",
                "sxb.listing.alpha",
                "sxb.equity.alpha",
                -1L,
                nonGenesis(SOURCE_LINK_HASH)));
    assertThrows(NullPointerException.class, () -> identityProjectionWithIssuerId(null));
    assertThrows(
        IllegalArgumentException.class, () -> identityProjectionWithIssuerId("Sxb.issuer.alpha"));
    assertThrows(NullPointerException.class, () -> identityProjectionWithListingSeriesId(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> identityProjectionWithListingSeriesId("9sxb.listing.alpha"));
    assertThrows(NullPointerException.class, () -> identityProjectionWithInstrumentId(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> identityProjectionWithInstrumentId("SXB-EQUITY-ALPHA"));
    assertThrows(
        NullPointerException.class,
        () ->
            IssuerInstrumentIdentityProjectionV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "sxb.issuer.alpha",
                "sxb.listing.alpha",
                "sxb.equity.alpha",
                1L,
                null));
  }

  @Test
  void tickPolicyEnforcesFinalCapacityDurationAndVersionBounds() {
    assertEquals(96, OfflineTickPolicyV1.MAX_TICKS_PER_DAY);
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithTickCount(0));
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithTickCount(97));
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithDuration(0));
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithDuration(-1));
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithPolicyVersion(-1L));
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithAllocationPolicyVersion(-1L));
    assertThrows(NullPointerException.class, () -> tickPolicyWithPolicyId(null));
    assertThrows(IllegalArgumentException.class, () -> tickPolicyWithPolicyId("Offline.policy"));
    assertThrows(NullPointerException.class, () -> tickPolicyWithPolicyHash(null));
    assertThrows(NullPointerException.class, () -> tickPolicyWithCurveHash(null));

    OfflineTickPolicyV1 maximum = tickPolicyWithTickCount(96);
    assertEquals(96, maximum.ticksPerDay());
  }

  @Test
  void enumSetsAreExactAndContainNoProductionOrUnpublishedPhaseValues() {
    assertEquals(
        Arrays.asList(OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE),
        Arrays.asList(OfflineFixtureSourceKindV1.values()));
    assertEquals(
        Arrays.asList(OfflineMarketPhaseV1.DAY_OPEN, OfflineMarketPhaseV1.DAY_CLOSED),
        Arrays.asList(OfflineMarketPhaseV1.values()));
    assertEquals(
        Arrays.asList(
            OfflineMarketCommandKindV1.OPEN_DAY,
            OfflineMarketCommandKindV1.PROCESS_TICK,
            OfflineMarketCommandKindV1.CLOSE_DAY),
        Arrays.asList(OfflineMarketCommandKindV1.values()));
    assertEquals(
        Arrays.asList(
            OfflineMarketObjectKindV1.INSTRUMENT_SPEC,
            OfflineMarketObjectKindV1.MARKET_BASE_SNAPSHOT,
            OfflineMarketObjectKindV1.PARTICIPANT_OPEN_INPUT,
            OfflineMarketObjectKindV1.PARTICIPANT_LIQUIDITY_INPUT,
            OfflineMarketObjectKindV1.IMPACT_STATE,
            OfflineMarketObjectKindV1.LIQUIDITY_SNAPSHOT,
            OfflineMarketObjectKindV1.LIQUIDITY_DAY_STATE,
            OfflineMarketObjectKindV1.OFFLINE_FIXTURE_PROVENANCE,
            OfflineMarketObjectKindV1.ISSUER_INSTRUMENT_IDENTITY_PROJECTION,
            OfflineMarketObjectKindV1.OFFLINE_TICK_POLICY,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_INPUT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_INPUT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_INPUT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_OPEN_COMMAND,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_TICK_COMMAND,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_CLOSE_COMMAND,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_OPEN_CONTEXT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_DAY_SUMMARY,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMIT_HEADER,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_COMMAND_RECEIPT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_ENTRY,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_IDEMPOTENCY_INDEX,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_CANDIDATE,
            OfflineMarketObjectKindV1.OFFLINE_MARKET_ROOT_PUBLISH_REQUEST),
        Arrays.asList(OfflineMarketObjectKindV1.values()));
  }

  @Test
  void foundationalValuesAreFinalDefensiveAndHashStable() throws ReflectiveOperationException {
    List<Class<?>> types =
        Arrays.asList(
            OfflineFixtureProvenanceV1.class,
            IssuerInstrumentIdentityProjectionV1.class,
            OfflineTickPolicyV1.class);
    for (Class<?> type : types) {
      assertTrue(Modifier.isFinal(type.getModifiers()), type.getName());
      for (Field field : type.getDeclaredFields()) {
        assertTrue(Modifier.isFinal(field.getModifiers()), field.toString());
        if (!Modifier.isStatic(field.getModifiers())) {
          assertTrue(Modifier.isPrivate(field.getModifiers()), field.toString());
        }
      }
      for (Method method : type.getMethods()) {
        assertFalse(method.getName().startsWith("set"), method.toString());
      }
    }

    OfflineFixtureProvenanceV1 firstProvenance = provenance();
    OfflineFixtureProvenanceV1 secondProvenance = provenance();
    assertEquals(firstProvenance, secondProvenance);
    assertEquals(firstProvenance.hashCode(), secondProvenance.hashCode());
    assertEquals(
        firstProvenance.provenanceHash().value(), firstProvenance.provenanceHash().value());
    assertEquals(identityProjection(), identityProjection());
    assertEquals(tickPolicy(), tickPolicy());
  }

  private static OfflineFixtureProvenanceV1 provenance() {
    return OfflineFixtureProvenanceV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture.alpha.d1",
        1L,
        "fixture.generator.v1",
        1L,
        OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
        false,
        nonGenesis(FIXTURE_CONTENT_HASH));
  }

  private static IssuerInstrumentIdentityProjectionV1 identityProjection() {
    return IssuerInstrumentIdentityProjectionV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "sxb.issuer.alpha",
        "sxb.listing.alpha",
        "sxb.equity.alpha",
        1L,
        nonGenesis(SOURCE_LINK_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicy() {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        1L,
        1,
        240,
        1L,
        nonGenesis(ALLOCATION_POLICY_HASH),
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineFixtureProvenanceV1 provenanceWithSourceKind(
      OfflineFixtureSourceKindV1 sourceKind) {
    return OfflineFixtureProvenanceV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture.alpha.d1",
        1L,
        "fixture.generator.v1",
        1L,
        sourceKind,
        false,
        nonGenesis(FIXTURE_CONTENT_HASH));
  }

  private static OfflineFixtureProvenanceV1 provenanceWithProductionEligible(
      boolean productionEligible) {
    return OfflineFixtureProvenanceV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture.alpha.d1",
        1L,
        "fixture.generator.v1",
        1L,
        OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
        productionEligible,
        nonGenesis(FIXTURE_CONTENT_HASH));
  }

  private static OfflineFixtureProvenanceV1 provenanceWithFixtureId(String fixtureId) {
    return OfflineFixtureProvenanceV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        fixtureId,
        1L,
        "fixture.generator.v1",
        1L,
        OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
        false,
        nonGenesis(FIXTURE_CONTENT_HASH));
  }

  private static OfflineFixtureProvenanceV1 provenanceWithGeneratorId(String generatorId) {
    return OfflineFixtureProvenanceV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "fixture.alpha.d1",
        1L,
        generatorId,
        1L,
        OfflineFixtureSourceKindV1.NON_PRODUCTION_OFFLINE,
        false,
        nonGenesis(FIXTURE_CONTENT_HASH));
  }

  private static IssuerInstrumentIdentityProjectionV1 identityProjectionWithIssuerId(
      String issuerId) {
    return IssuerInstrumentIdentityProjectionV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        issuerId,
        "sxb.listing.alpha",
        "sxb.equity.alpha",
        1L,
        nonGenesis(SOURCE_LINK_HASH));
  }

  private static IssuerInstrumentIdentityProjectionV1 identityProjectionWithListingSeriesId(
      String listingSeriesId) {
    return IssuerInstrumentIdentityProjectionV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "sxb.issuer.alpha",
        listingSeriesId,
        "sxb.equity.alpha",
        1L,
        nonGenesis(SOURCE_LINK_HASH));
  }

  private static IssuerInstrumentIdentityProjectionV1 identityProjectionWithInstrumentId(
      String instrumentId) {
    return IssuerInstrumentIdentityProjectionV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "sxb.issuer.alpha",
        "sxb.listing.alpha",
        instrumentId,
        1L,
        nonGenesis(SOURCE_LINK_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithTickCount(int ticksPerDay) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        1L,
        ticksPerDay,
        240,
        1L,
        nonGenesis(ALLOCATION_POLICY_HASH),
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithDuration(int duration) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        1L,
        1,
        duration,
        1L,
        nonGenesis(ALLOCATION_POLICY_HASH),
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithPolicyVersion(long policyVersion) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        policyVersion,
        1,
        240,
        1L,
        nonGenesis(ALLOCATION_POLICY_HASH),
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithAllocationPolicyVersion(
      long allocationPolicyVersion) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        1L,
        1,
        240,
        allocationPolicyVersion,
        nonGenesis(ALLOCATION_POLICY_HASH),
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithPolicyId(String policyId) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        policyId,
        1L,
        1,
        240,
        1L,
        nonGenesis(ALLOCATION_POLICY_HASH),
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithPolicyHash(
      NonGenesisHashRefV1 allocationPolicyHash) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        1L,
        1,
        240,
        1L,
        allocationPolicyHash,
        nonGenesis(ALLOCATION_CURVE_HASH));
  }

  private static OfflineTickPolicyV1 tickPolicyWithCurveHash(
      NonGenesisHashRefV1 allocationCurveHash) {
    return OfflineTickPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "offline.policy.alpha",
        1L,
        1,
        240,
        1L,
        nonGenesis(ALLOCATION_POLICY_HASH),
        allocationCurveHash);
  }

  private static NonGenesisHashRefV1 nonGenesis(String value) {
    return new NonGenesisHashRefV1(value);
  }

  private static String repeat(char value, int count) {
    char[] characters = new char[count];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static String repeatPair(char first, char second, int count) {
    char[] characters = new char[count * 2];
    for (int index = 0; index < count; index++) {
      characters[index * 2] = first;
      characters[index * 2 + 1] = second;
    }
    return new String(characters);
  }
}
