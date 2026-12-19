/*
 * 职责：组合编码 generation 范围内的期初余额、钱包、目录绑定、历史新闻与停产基线。
 * 边界：所有子载荷必须 canonical 且哈希闭合；本 codec 不写代际，也不读取活动钱包。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;

/** generation 范围内 Sector Bourse journal 的 canonical 组合 codec。 */
public final class SectorBourseJournalCodec {
  private static final String SCHEMA_V1 = "sector_bourse.journal.v1";
  private static final String SCHEMA_V2 = "sector_bourse.journal.v2";
  private static final String SCHEMA_V3 = "sector_bourse.journal.v3";
  private static final String SCHEMA_V4 = "sector_bourse.journal.v4";
  private static final String SCHEMA_V5 = "sector_bourse.journal.v5";
  private static final Set<String> V1_ROOT_KEYS =
      keys("schema", "opening_balance", "snapshot_hash");
  private static final Set<String> V1_WALLET_ROOT_KEYS =
      keys("schema", "opening_balance", "wallet_journal", "snapshot_hash");
  private static final Set<String> V2_ROOT_KEYS =
      keys("schema", "opening_balance", "company_catalog_bindings", "snapshot_hash");
  private static final Set<String> V2_WALLET_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "wallet_journal",
          "company_catalog_bindings",
          "snapshot_hash");
  private static final Set<String> V3_ROOT_KEYS =
      keys("schema", "opening_balance", "company_news_archive", "snapshot_hash");
  private static final Set<String> V3_WALLET_ROOT_KEYS =
      keys("schema", "opening_balance", "wallet_journal", "company_news_archive", "snapshot_hash");
  private static final Set<String> V3_BINDINGS_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "company_catalog_bindings",
          "company_news_archive",
          "snapshot_hash");
  private static final Set<String> V3_WALLET_BINDINGS_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "wallet_journal",
          "company_catalog_bindings",
          "company_news_archive",
          "snapshot_hash");
  private static final Set<String> V4_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "company_news_archive",
          "industry_disruption_ledger",
          "snapshot_hash");
  private static final Set<String> V4_WALLET_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "wallet_journal",
          "company_news_archive",
          "industry_disruption_ledger",
          "snapshot_hash");
  private static final Set<String> V4_BINDINGS_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "company_catalog_bindings",
          "company_news_archive",
          "industry_disruption_ledger",
          "snapshot_hash");
  private static final Set<String> V4_WALLET_BINDINGS_ROOT_KEYS =
      keys(
          "schema",
          "opening_balance",
          "wallet_journal",
          "company_catalog_bindings",
          "company_news_archive",
          "industry_disruption_ledger",
          "snapshot_hash");
  private static final Set<String> ARCHIVE_KEYS = keys("entries", "state_hash");
  private static final Set<String> ENTRY_KEYS =
      keys(
          "company_id",
          "market_id",
          "game_day",
          "tick",
          "kind",
          "source_id",
          "source_hash",
          "signal_kind",
          "effective_pressure_delta_bps",
          "lifecycle_reason");
  private static final Set<String> LEDGER_KEYS =
      keys("last_game_day", "observation_hash", "facilities", "state_hash");
  private static final Set<String> FACILITY_KEYS =
      keys(
          "facility_id",
          "monthly_income_minor_units",
          "remaining_disrupted_days_milli",
          "permanent_damage_minor_units",
          "restart_cost_minor_units",
          "functional",
          "disrupted");
  private static final Set<String> CAMPAIGN_START_CONFIGURATION_KEYS =
      keys(
          "schema_version",
          "ticks_per_day",
          "board_lot_size",
          "bootstrap_shares_outstanding_units",
          "bootstrap_fallback_price_raw",
          "multi_instrument_enabled",
          "maximum_instrument_count",
          "company_projection_policy_version",
          "eligible_roles",
          "eligible_kinds",
          "allow_player_owned",
          "allow_non_functional",
          "allow_building",
          "allow_upgrading",
          "company_projection_policy_hash",
          "valuation_policy_version",
          "minimum_market_cap_credits",
          "maximum_market_cap_credits",
          "valuation_policy_hash",
          "configuration_hash");

  private SectorBourseJournalCodec() {}

  /**
   * 编码一份完整 journal 快照。
   *
   * @param snapshot journal 快照
   * @return canonical JSON 文本
   */
  public static String encode(SectorBourseJournalSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(1024);
    result.append('{');
    boolean hasBindings = !snapshot.companyCatalogBindings().isEmpty();
    boolean hasArchive = !snapshot.companyNewsArchive().isEmpty();
    boolean hasLedger = !snapshot.industryDisruptionLedger().isEmpty();
    boolean hasCampaignStartConfiguration = snapshot.campaignStartConfiguration().isPresent();
    String schema =
        hasCampaignStartConfiguration
            ? SCHEMA_V5
            : hasLedger ? SCHEMA_V4 : hasArchive ? SCHEMA_V3 : hasBindings ? SCHEMA_V2 : SCHEMA_V1;
    appendNamedString(result, "schema", schema, true);
    result
        .append(",\"opening_balance\":")
        .append(OpeningBalanceIntentJournalCodec.encode(snapshot.openingBalance()));
    if (!snapshot.walletJournal().intents().isEmpty()) {
      result
          .append(",\"wallet_journal\":")
          .append(WalletIntentJournalCodec.encode(snapshot.walletJournal()));
    }
    if (hasBindings) {
      result.append(",\"company_catalog_bindings\":");
      appendBindings(result, snapshot.companyCatalogBindings());
    }
    if (hasArchive || hasLedger) {
      result.append(",\"company_news_archive\":");
      appendArchive(result, snapshot.companyNewsArchive());
    }
    if (hasLedger) {
      result.append(",\"industry_disruption_ledger\":");
      appendLedger(result, snapshot.industryDisruptionLedger());
    }
    if (hasCampaignStartConfiguration) {
      result.append(",\"campaign_start_configuration\":");
      appendCampaignStartConfiguration(result, snapshot.campaignStartConfiguration().get());
    }
    appendNamedString(result, "snapshot_hash", snapshot.snapshotHash(), false);
    result.append('}');
    return result.toString();
  }

  /**
   * 解码并验证一份完整 journal 快照。
   *
   * @param source canonical JSON 文本
   * @return 已验证快照
   * @throws IllegalArgumentException 源文本、哈希或嵌套证据非法时抛出
   */
  public static SectorBourseJournalSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    Map<String, Object> root = StrictJson.parseObject(source);
    String schema = requireString(root.get("schema"), "schema");
    boolean hasWalletJournal = root.containsKey("wallet_journal");
    boolean hasBindings = root.containsKey("company_catalog_bindings");
    boolean hasCampaignStartConfiguration = root.containsKey("campaign_start_configuration");
    if (SCHEMA_V1.equals(schema)) {
      requireExactKeys(root, hasWalletJournal ? V1_WALLET_ROOT_KEYS : V1_ROOT_KEYS);
    } else if (SCHEMA_V2.equals(schema)) {
      requireExactKeys(root, hasWalletJournal ? V2_WALLET_ROOT_KEYS : V2_ROOT_KEYS);
    } else if (SCHEMA_V3.equals(schema)) {
      if (hasWalletJournal && hasBindings) {
        requireExactKeys(root, V3_WALLET_BINDINGS_ROOT_KEYS);
      } else if (hasWalletJournal) {
        requireExactKeys(root, V3_WALLET_ROOT_KEYS);
      } else if (hasBindings) {
        requireExactKeys(root, V3_BINDINGS_ROOT_KEYS);
      } else {
        requireExactKeys(root, V3_ROOT_KEYS);
      }
    } else if (SCHEMA_V4.equals(schema)) {
      if (hasWalletJournal && hasBindings) {
        requireExactKeys(root, V4_WALLET_BINDINGS_ROOT_KEYS);
      } else if (hasWalletJournal) {
        requireExactKeys(root, V4_WALLET_ROOT_KEYS);
      } else if (hasBindings) {
        requireExactKeys(root, V4_BINDINGS_ROOT_KEYS);
      } else {
        requireExactKeys(root, V4_ROOT_KEYS);
      }
    } else if (SCHEMA_V5.equals(schema)) {
      if (!hasCampaignStartConfiguration) {
        throw new IllegalArgumentException("journal v5 requires campaign start configuration");
      }
      requireV5RootKeys(root);
    } else {
      throw new IllegalArgumentException("journal schema mismatch");
    }
    OpeningBalanceIntentJournalSnapshotV1 opening =
        OpeningBalanceIntentJournalCodec.decode(
            encodeValue(StrictJson.asObject(root.get("opening_balance"))));
    WalletSagaJournalSnapshotV1 walletJournal =
        hasWalletJournal
            ? WalletIntentJournalCodec.decode(
                encodeValue(StrictJson.asObject(root.get("wallet_journal"))))
            : new WalletSagaJournalSnapshotV1(Collections.<WalletIntent>emptyList());
    CompanyCatalogBindingJournalSnapshotV1 bindings =
        (SCHEMA_V2.equals(schema)
                    || SCHEMA_V3.equals(schema)
                    || SCHEMA_V4.equals(schema)
                    || SCHEMA_V5.equals(schema))
                && hasBindings
            ? decodeBindings(root.get("company_catalog_bindings"))
            : new CompanyCatalogBindingJournalSnapshotV1();
    CompanyNewsArchiveSnapshotV1 archive =
        SCHEMA_V3.equals(schema)
                || SCHEMA_V4.equals(schema)
                || (SCHEMA_V5.equals(schema) && root.containsKey("company_news_archive"))
            ? decodeArchive(root.get("company_news_archive"))
            : new CompanyNewsArchiveSnapshotV1();
    IndustryDisruptionLedgerSnapshotV1 ledger =
        SCHEMA_V4.equals(schema)
                || (SCHEMA_V5.equals(schema) && root.containsKey("industry_disruption_ledger"))
            ? decodeLedger(root.get("industry_disruption_ledger"))
            : IndustryDisruptionLedgerSnapshotV1.empty();
    CampaignStartConfigurationV1 campaignStartConfiguration =
        SCHEMA_V5.equals(schema)
            ? decodeCampaignStartConfiguration(root.get("campaign_start_configuration"))
            : null;
    SectorBourseJournalSnapshotV1 snapshot =
        new SectorBourseJournalSnapshotV1(
            opening, walletJournal, bindings, archive, ledger, campaignStartConfiguration);
    if (!snapshot
        .snapshotHash()
        .equals(requireString(root.get("snapshot_hash"), "snapshot_hash"))) {
      throw new IllegalArgumentException("journal snapshot hash mismatch");
    }
    if (!encode(snapshot).equals(source)) {
      throw new IllegalArgumentException("journal snapshot is not canonical");
    }
    return snapshot;
  }

  private static void appendCampaignStartConfiguration(
      StringBuilder result, CampaignStartConfigurationV1 configuration) {
    result.append('{');
    appendNamedLong(result, "schema_version", CampaignStartConfigurationV1.SCHEMA_VERSION, true);
    appendNamedLong(result, "ticks_per_day", configuration.ticksPerDay(), false);
    appendNamedLong(result, "board_lot_size", configuration.boardLotSize(), false);
    appendNamedLong(
        result,
        "bootstrap_shares_outstanding_units",
        configuration.bootstrapSharesOutstandingUnits(),
        false);
    appendNamedLong(
        result,
        "bootstrap_fallback_price_raw",
        configuration.bootstrapFallbackPrice().raw(),
        false);
    appendNamedBoolean(
        result, "multi_instrument_enabled", configuration.multiInstrumentEnabled(), false);
    appendNamedLong(
        result, "maximum_instrument_count", configuration.maximumInstrumentCount(), false);
    EconomyCompanyProjectionPolicyV1 companyPolicy = configuration.companyProjectionPolicy();
    appendNamedString(
        result, "company_projection_policy_version", companyPolicy.policyVersion(), false);
    appendNamedEnumArray(result, "eligible_roles", companyPolicy.eligibleRoles(), false);
    appendNamedEnumArray(result, "eligible_kinds", companyPolicy.eligibleKinds(), false);
    appendNamedBoolean(result, "allow_player_owned", companyPolicy.allowPlayerOwned(), false);
    appendNamedBoolean(result, "allow_non_functional", companyPolicy.allowNonFunctional(), false);
    appendNamedBoolean(result, "allow_building", companyPolicy.allowBuilding(), false);
    appendNamedBoolean(result, "allow_upgrading", companyPolicy.allowUpgrading(), false);
    appendNamedString(result, "company_projection_policy_hash", companyPolicy.policyHash(), false);
    appendNamedString(
        result, "valuation_policy_version", configuration.valuationPolicyVersion(), false);
    appendNamedLong(
        result, "minimum_market_cap_credits", configuration.minimumMarketCapCredits(), false);
    appendNamedLong(
        result, "maximum_market_cap_credits", configuration.maximumMarketCapCredits(), false);
    appendNamedString(result, "valuation_policy_hash", configuration.valuationPolicyHash(), false);
    appendNamedString(result, "configuration_hash", configuration.configurationHash(), false);
    result.append('}');
  }

  private static CampaignStartConfigurationV1 decodeCampaignStartConfiguration(Object value) {
    Map<String, Object> object = StrictJson.asObject(value);
    requireExactKeys(object, CAMPAIGN_START_CONFIGURATION_KEYS);
    if (requireLong(object.get("schema_version"), "schema_version")
        != CampaignStartConfigurationV1.SCHEMA_VERSION) {
      throw new IllegalArgumentException("campaign start configuration schema mismatch");
    }
    EnumSet<EconomySectorRoleV1> roles =
        decodeEnumSet(object.get("eligible_roles"), EconomySectorRoleV1.class, "eligible_roles");
    EnumSet<EconomyIndustryKindV1> kinds =
        decodeEnumSet(object.get("eligible_kinds"), EconomyIndustryKindV1.class, "eligible_kinds");
    String storedCompanyPolicyHash =
        requireString(
            object.get("company_projection_policy_hash"), "company_projection_policy_hash");
    EconomyCompanyProjectionPolicyV1 companyPolicy =
        new EconomyCompanyProjectionPolicyV1(
            requireString(
                object.get("company_projection_policy_version"),
                "company_projection_policy_version"),
            roles,
            kinds,
            requireBoolean(object.get("allow_player_owned"), "allow_player_owned"),
            requireBoolean(object.get("allow_non_functional"), "allow_non_functional"),
            requireBoolean(object.get("allow_building"), "allow_building"),
            requireBoolean(object.get("allow_upgrading"), "allow_upgrading"),
            storedCompanyPolicyHash);
    CampaignStartConfigurationV1 configuration =
        new CampaignStartConfigurationV1(
            requireInt(object.get("ticks_per_day"), "ticks_per_day"),
            requireLong(object.get("board_lot_size"), "board_lot_size"),
            requireLong(
                object.get("bootstrap_shares_outstanding_units"),
                "bootstrap_shares_outstanding_units"),
            Price.ofRaw(
                requireLong(
                    object.get("bootstrap_fallback_price_raw"), "bootstrap_fallback_price_raw")),
            requireBoolean(object.get("multi_instrument_enabled"), "multi_instrument_enabled"),
            requireInt(object.get("maximum_instrument_count"), "maximum_instrument_count"),
            companyPolicy,
            requireString(object.get("valuation_policy_version"), "valuation_policy_version"),
            requireLong(object.get("minimum_market_cap_credits"), "minimum_market_cap_credits"),
            requireLong(object.get("maximum_market_cap_credits"), "maximum_market_cap_credits"),
            requireString(object.get("valuation_policy_hash"), "valuation_policy_hash"));
    if (!configuration
        .configurationHash()
        .equals(requireString(object.get("configuration_hash"), "configuration_hash"))) {
      throw new IllegalArgumentException("campaign start configuration hash mismatch");
    }
    return configuration;
  }

  private static void requireV5RootKeys(Map<String, Object> root) {
    Set<String> expected =
        new HashSet<String>(
            keys("schema", "opening_balance", "campaign_start_configuration", "snapshot_hash"));
    if (root.containsKey("wallet_journal")) {
      expected.add("wallet_journal");
    }
    if (root.containsKey("company_catalog_bindings")) {
      expected.add("company_catalog_bindings");
    }
    if (root.containsKey("company_news_archive")) {
      expected.add("company_news_archive");
    }
    if (root.containsKey("industry_disruption_ledger")) {
      if (!root.containsKey("company_news_archive")) {
        throw new IllegalArgumentException("journal v5 ledger requires company news archive");
      }
      expected.add("industry_disruption_ledger");
    }
    requireExactKeys(root, expected);
  }

  private static void appendBindings(
      StringBuilder result, CompanyCatalogBindingJournalSnapshotV1 bindings) {
    result.append('[');
    boolean first = true;
    for (CompanyCatalogBindingV1 binding : bindings.bindings()) {
      if (!first) {
        result.append(',');
      }
      result.append('{');
      appendNamedString(result, "legacy_company_id", binding.legacyCompanyId(), true);
      appendNamedString(result, "portable_company_id", binding.portableCompanyId(), false);
      result.append('}');
      first = false;
    }
    result.append(']');
  }

  private static CompanyCatalogBindingJournalSnapshotV1 decodeBindings(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException("company_catalog_bindings must be an array");
    }
    java.util.List<CompanyCatalogBindingV1> bindings =
        new java.util.ArrayList<CompanyCatalogBindingV1>();
    for (Object element : (List<?>) value) {
      Map<String, Object> binding = StrictJson.asObject(element);
      requireExactKeys(binding, keys("legacy_company_id", "portable_company_id"));
      bindings.add(
          new CompanyCatalogBindingV1(
              requireString(binding.get("legacy_company_id"), "legacy_company_id"),
              requireString(binding.get("portable_company_id"), "portable_company_id")));
    }
    if (bindings.isEmpty()) {
      throw new IllegalArgumentException("journal v2 bindings must not be empty");
    }
    return new CompanyCatalogBindingJournalSnapshotV1(bindings);
  }

  private static void appendArchive(StringBuilder result, CompanyNewsArchiveSnapshotV1 archive) {
    result.append('{');
    result.append("\"entries\":[");
    boolean first = true;
    for (CompanyNewsArchiveEntryV1 entry : archive.entries()) {
      if (!first) {
        result.append(',');
      }
      appendArchiveEntry(result, entry);
      first = false;
    }
    result.append(']');
    appendNamedString(result, "state_hash", archive.stateHash(), false);
    result.append('}');
  }

  private static void appendArchiveEntry(StringBuilder result, CompanyNewsArchiveEntryV1 entry) {
    result.append('{');
    appendNamedString(result, "company_id", entry.companyId(), true);
    appendNullableString(
        result, "market_id", entry.marketId().isPresent() ? entry.marketId().get() : null, false);
    appendNamedLong(result, "game_day", entry.gameDay(), false);
    appendNamedLong(result, "tick", entry.tick(), false);
    appendNamedString(result, "kind", entry.kind().name(), false);
    appendNamedString(result, "source_id", entry.sourceId(), false);
    appendNamedString(result, "source_hash", entry.sourceHash(), false);
    appendNullableString(
        result,
        "signal_kind",
        entry.signalKind().isPresent() ? entry.signalKind().get().name() : null,
        false);
    appendNullableLong(
        result,
        "effective_pressure_delta_bps",
        entry.effectivePressureDeltaBps().isPresent()
            ? Long.valueOf(entry.effectivePressureDeltaBps().getAsLong())
            : null,
        false);
    appendNullableString(
        result,
        "lifecycle_reason",
        entry.lifecycleReason().isPresent() ? entry.lifecycleReason().get().name() : null,
        false);
    result.append('}');
  }

  private static CompanyNewsArchiveSnapshotV1 decodeArchive(Object value) {
    Map<String, Object> archive = StrictJson.asObject(value);
    requireExactKeys(archive, ARCHIVE_KEYS);
    Object rawEntries = archive.get("entries");
    if (!(rawEntries instanceof List)) {
      throw new IllegalArgumentException("company_news_archive.entries must be an array");
    }
    List<CompanyNewsArchiveEntryV1> entries = new java.util.ArrayList<CompanyNewsArchiveEntryV1>();
    for (Object rawEntry : (List<?>) rawEntries) {
      entries.add(decodeArchiveEntry(rawEntry));
    }
    CompanyNewsArchiveSnapshotV1 snapshot = new CompanyNewsArchiveSnapshotV1(entries);
    if (!snapshot.stateHash().equals(requireString(archive.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("company news archive hash mismatch");
    }
    return snapshot;
  }

  private static CompanyNewsArchiveEntryV1 decodeArchiveEntry(Object value) {
    Map<String, Object> entry = StrictJson.asObject(value);
    requireExactKeys(entry, ENTRY_KEYS);
    Optional<String> marketId = optionalString(entry.get("market_id"), "market_id");
    CompanyNewsArchiveEntryV1.KindV1 kind =
        CompanyNewsArchiveEntryV1.KindV1.valueOf(requireString(entry.get("kind"), "kind"));
    Optional<String> rawSignalKind = optionalString(entry.get("signal_kind"), "signal_kind");
    Optional<PublicMarketSignalKindV1> signalKind =
        rawSignalKind.isPresent()
            ? Optional.of(PublicMarketSignalKindV1.valueOf(rawSignalKind.get()))
            : Optional.<PublicMarketSignalKindV1>empty();
    Optional<CompanyLifecycleReasonCodeV1> lifecycleReason =
        optionalString(entry.get("lifecycle_reason"), "lifecycle_reason").isPresent()
            ? Optional.of(
                CompanyLifecycleReasonCodeV1.valueOf(
                    optionalString(entry.get("lifecycle_reason"), "lifecycle_reason").get()))
            : Optional.<CompanyLifecycleReasonCodeV1>empty();
    return CompanyNewsArchiveEntryV1.restore(
        requireString(entry.get("company_id"), "company_id"),
        marketId,
        requireLong(entry.get("game_day"), "game_day"),
        requireLong(entry.get("tick"), "tick"),
        kind,
        requireString(entry.get("source_id"), "source_id"),
        requireString(entry.get("source_hash"), "source_hash"),
        signalKind,
        optionalLong(entry.get("effective_pressure_delta_bps"), "effective_pressure_delta_bps"),
        lifecycleReason);
  }

  private static void appendLedger(
      StringBuilder result, IndustryDisruptionLedgerSnapshotV1 ledger) {
    result.append('{');
    appendNamedLong(result, "last_game_day", ledger.lastGameDay(), true);
    appendNamedString(result, "observation_hash", ledger.observationHash(), false);
    result.append(",\"facilities\":[");
    boolean first = true;
    for (IndustryDisruptionFacilityEvidenceV1 facility : ledger.facilities()) {
      if (!first) {
        result.append(',');
      }
      appendFacilityEvidence(result, facility);
      first = false;
    }
    result.append(']');
    appendNamedString(result, "state_hash", ledger.stateHash(), false);
    result.append('}');
  }

  private static void appendFacilityEvidence(
      StringBuilder result, IndustryDisruptionFacilityEvidenceV1 facility) {
    result.append('{');
    appendNamedString(result, "facility_id", facility.facilityId(), true);
    appendNullableLong(
        result,
        "monthly_income_minor_units",
        facility.monthlyIncomeMinorUnits().isPresent()
            ? Long.valueOf(facility.monthlyIncomeMinorUnits().getAsLong())
            : null,
        false);
    appendNullableLong(
        result,
        "remaining_disrupted_days_milli",
        facility.remainingDisruptedDaysMilli().isPresent()
            ? Long.valueOf(facility.remainingDisruptedDaysMilli().getAsLong())
            : null,
        false);
    appendNullableLong(
        result,
        "permanent_damage_minor_units",
        facility.permanentDamageMinorUnits().isPresent()
            ? Long.valueOf(facility.permanentDamageMinorUnits().getAsLong())
            : null,
        false);
    appendNullableLong(
        result,
        "restart_cost_minor_units",
        facility.restartCostMinorUnits().isPresent()
            ? Long.valueOf(facility.restartCostMinorUnits().getAsLong())
            : null,
        false);
    appendNamedBoolean(result, "functional", facility.functional(), false);
    appendNamedBoolean(result, "disrupted", facility.disrupted(), false);
    result.append('}');
  }

  private static IndustryDisruptionLedgerSnapshotV1 decodeLedger(Object value) {
    Map<String, Object> ledger = StrictJson.asObject(value);
    requireExactKeys(ledger, LEDGER_KEYS);
    Object rawFacilities = ledger.get("facilities");
    if (!(rawFacilities instanceof List)) {
      throw new IllegalArgumentException("industry disruption facilities must be an array");
    }
    List<IndustryDisruptionFacilityEvidenceV1> facilities = new ArrayList<>();
    for (Object rawFacility : (List<?>) rawFacilities) {
      Map<String, Object> facility = StrictJson.asObject(rawFacility);
      requireExactKeys(facility, FACILITY_KEYS);
      facilities.add(
          IndustryDisruptionFacilityEvidenceV1.of(
              requireString(facility.get("facility_id"), "facility_id"),
              optionalLong(
                  facility.get("monthly_income_minor_units"), "monthly_income_minor_units"),
              optionalLong(
                  facility.get("remaining_disrupted_days_milli"), "remaining_disrupted_days_milli"),
              optionalLong(
                  facility.get("permanent_damage_minor_units"), "permanent_damage_minor_units"),
              optionalLong(facility.get("restart_cost_minor_units"), "restart_cost_minor_units"),
              requireBoolean(facility.get("functional"), "functional"),
              requireBoolean(facility.get("disrupted"), "disrupted")));
    }
    IndustryDisruptionLedgerSnapshotV1 snapshot =
        new IndustryDisruptionLedgerSnapshotV1(
            requireLong(ledger.get("last_game_day"), "last_game_day"), facilities);
    if (!snapshot
            .observationHash()
            .equals(requireString(ledger.get("observation_hash"), "observation_hash"))
        || !snapshot.stateHash().equals(requireString(ledger.get("state_hash"), "state_hash"))) {
      throw new IllegalArgumentException("industry disruption ledger hash mismatch");
    }
    return snapshot;
  }

  private static String encodeValue(Object value) {
    StringBuilder result = new StringBuilder();
    appendValue(result, value);
    return result.toString();
  }

  private static void appendValue(StringBuilder result, Object value) {
    if (value == null) {
      result.append("null");
      return;
    }
    if (value instanceof Map) {
      result.append('{');
      boolean first = true;
      for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
        if (!(entry.getKey() instanceof String)) {
          throw new IllegalArgumentException("journal object key must be a string");
        }
        if (!first) {
          result.append(',');
        }
        appendString(result, (String) entry.getKey());
        result.append(':');
        appendValue(result, entry.getValue());
        first = false;
      }
      result.append('}');
      return;
    }
    if (value instanceof List) {
      result.append('[');
      boolean first = true;
      for (Object element : (List<?>) value) {
        if (!first) {
          result.append(',');
        }
        appendValue(result, element);
        first = false;
      }
      result.append(']');
      return;
    }
    if (value instanceof String) {
      appendString(result, (String) value);
      return;
    }
    if (value instanceof Long || value instanceof Integer || value instanceof Boolean) {
      result.append(value);
      return;
    }
    throw new IllegalArgumentException("unsupported journal JSON value");
  }

  private static String requireString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(label + " must be a string");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long) && !(value instanceof Integer)) {
      throw new IllegalArgumentException(label + " must be an integer");
    }
    return ((Number) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(label + " must fit in a 32-bit integer");
    }
    return (int) parsed;
  }

  private static <E extends Enum<E>> EnumSet<E> decodeEnumSet(
      Object value, Class<E> enumType, String label) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException(label + " must be an array");
    }
    EnumSet<E> result = EnumSet.noneOf(enumType);
    for (Object element : (List<?>) value) {
      E decoded = Enum.valueOf(enumType, requireString(element, label));
      if (!result.add(decoded)) {
        throw new IllegalArgumentException(label + " contains a duplicate value");
      }
    }
    if (result.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return result;
  }

  private static Optional<String> optionalString(Object value, String label) {
    return value == null ? Optional.<String>empty() : Optional.of(requireString(value, label));
  }

  private static OptionalLong optionalLong(Object value, String label) {
    return value == null ? OptionalLong.empty() : OptionalLong.of(requireLong(value, label));
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static void requireExactKeys(Map<String, Object> object, Set<String> expected) {
    if (!object.keySet().equals(expected)) {
      throw new IllegalArgumentException("journal schema mismatch");
    }
  }

  private static Set<String> keys(String... values) {
    Set<String> result = new HashSet<String>();
    Collections.addAll(result, values);
    return Collections.unmodifiableSet(result);
  }

  private static void appendNamedString(
      StringBuilder result, String key, String value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    appendString(result, value);
  }

  private static void appendNamedLong(StringBuilder result, String key, long value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':').append(value);
  }

  private static void appendNamedBoolean(
      StringBuilder result, String key, boolean value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':').append(value);
  }

  private static void appendNamedEnumArray(
      StringBuilder result, String key, Iterable<? extends Enum<?>> values, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(":[");
    boolean firstElement = true;
    for (Enum<?> value : values) {
      if (!firstElement) {
        result.append(',');
      }
      appendString(result, value.name());
      firstElement = false;
    }
    result.append(']');
  }

  private static void appendNullableString(
      StringBuilder result, String key, String value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    if (value == null) {
      result.append("null");
    } else {
      appendString(result, value);
    }
  }

  private static void appendNullableLong(
      StringBuilder result, String key, Long value, boolean first) {
    if (!first) {
      result.append(',');
    }
    appendString(result, key);
    result.append(':');
    if (value == null) {
      result.append("null");
    } else {
      result.append(value.longValue());
    }
  }

  private static void appendString(StringBuilder result, String value) {
    result.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character > 0x7e || character == '"' || character == '\\') {
        throw new IllegalArgumentException("journal strings must be quote-free visible ASCII");
      }
      result.append(character);
    }
    result.append('"');
  }
}
