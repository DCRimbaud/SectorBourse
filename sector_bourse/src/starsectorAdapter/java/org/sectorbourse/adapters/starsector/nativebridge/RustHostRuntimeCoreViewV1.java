/*
 * 职责：从同一所有者线程的实时句柄读取宿主提交视图与规范快照，
 * 严格校验观察值、市场、侧域、公司生命周期、停产基线和新闻投影闭包。
 * 边界：只解析 Rust 已提交 DTO，不创建账本、市场或 Java 权威状态。
 * 失败语义：缺失、过期、跨观察值或哈希不一致均立即关闭失败。
 * 线程/生命周期：所有读取通过所有者线程现金会话执行；返回对象不可变且不持有句柄所有权。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.adapters.persistence.memory.CompanyLifecycleSnapshotCodec;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;

final class RustHostRuntimeCoreViewV1 {
  private RustHostRuntimeCoreViewV1() {}

  static SnapshotV1 read(
      RustAuthoritativeCashSessionV1 cashSession,
      String accountId,
      SessionRuntimeIdentityV1 identity) {
    Objects.requireNonNull(cashSession, "cashSession");
    String requiredAccountId = requireText(accountId, "accountId");
    Objects.requireNonNull(identity, "identity");
    LiveRuntimeClientV1 client = cashSession.liveRuntimeClient();
    LiveRuntimeClientV1.ObservationV1 before = client.observation();
    LiveRuntimeClientV1.CommittedHostViewResultV1 hostView =
        client.readCommittedHostView(requiredAccountId, before.sequence());
    LiveRuntimeClientV1.SnapshotResultV1 snapshot = client.snapshot();
    LiveRuntimeClientV1.ObservationV1 after = client.observation();
    if (!before.equals(hostView.observation())
        || !before.equals(snapshot.observation())
        || !before.equals(after)) {
      throw failure("committed host view and snapshot do not share one observation");
    }
    if (!identity.generationId().equals(before.generation())) {
      throw failure("host view generation differs from the immutable runtime identity");
    }
    if (!requiredAccountId.equals(hostView.account().accountId())
        || !requiredAccountId.equals(hostView.orders().accountId())) {
      throw failure("committed host view account differs from its request");
    }
    if (!snapshot.hasMarketMetadata()) {
      throw failure("committed snapshot does not bind the market owner");
    }
    if (!snapshot.runtimeStateHash().equals(hostView.runtimeStateHash())) {
      throw failure("host view runtime state hash differs from the committed snapshot");
    }
    String marketStateJson =
        snapshot
            .marketStateJson()
            .orElseThrow(() -> failure("committed snapshot marketStateJson is missing"));
    RustMarketStateDecoderV1.DecodedMarketStateV1 marketState =
        RustMarketStateDecoderV1.decode(
            marketStateJson, before.generation().value(), before.ledgerTick());
    if (marketState.dayId != before.dayId()
        || marketState.localTick != before.tick()
        || marketState.ledgerTick != before.ledgerTick()) {
      throw failure("decoded market owner clock differs from the observation");
    }
    validateHostMarket(hostView.market(), snapshot, marketState, before);
    CompanyProjectionV1 companies = decodeCompanies(snapshot, hostView.sideDomains());
    CashTradingObservationV1 observation =
        new CashTradingObservationV1(
            before.generation(),
            before.sequence(),
            before.dayId(),
            before.tick(),
            before.ledgerTick(),
            before.stateHash());
    return new SnapshotV1(observation, hostView, snapshot, marketState, companies);
  }

  private static void validateHostMarket(
      LiveRuntimeClientV1.HostMarketViewV1 hostMarket,
      LiveRuntimeClientV1.SnapshotResultV1 snapshot,
      RustMarketStateDecoderV1.DecodedMarketStateV1 decoded,
      LiveRuntimeClientV1.ObservationV1 observation) {
    if (hostMarket.dayId() != observation.dayId()
        || hostMarket.tick() != observation.tick()
        || hostMarket.ledgerTick() != observation.ledgerTick()) {
      throw failure("host market cursor differs from the observation");
    }
    String primary =
        snapshot
            .primaryInstrumentId()
            .orElseThrow(() -> failure("committed snapshot primary instrument is missing"));
    if (!hostMarket.primaryInstrumentId().isPresent()
        || !primary.equals(hostMarket.primaryInstrumentId().get())
        || !decoded.markets.containsKey(primary)) {
      throw failure("host market primary instrument differs from the committed snapshot");
    }
    if (hostMarket.quotes().size() != decoded.markets.size()) {
      throw failure("host market quote set differs from the committed market owner");
    }
    if (observation.tick() > Integer.MAX_VALUE) {
      throw failure("market tick exceeds the addressable display range");
    }
    int tickIndex = (int) observation.tick();
    for (LiveRuntimeClientV1.HostMarketQuoteViewV1 quote : hostMarket.quotes()) {
      FillStagedCommitMarketStateV1 state = decoded.markets.get(quote.instrumentId());
      if (state == null) {
        throw failure("host market quote is absent from the committed market owner");
      }
      validateQuote(quote, state, observation);
      Long tickConsumed = hostMarket.tickConsumed().get(quote.instrumentId());
      Long dayConsumed = hostMarket.dayConsumed().get(quote.instrumentId());
      if (tickConsumed == null
          || dayConsumed == null
          || tickConsumed.longValue() != state.dayState().tickConsumed().get(tickIndex).units()
          || dayConsumed.longValue() != state.dayState().dailyPlayerConsumed().units()) {
        throw failure("host market consumed units differ from the committed market owner");
      }
    }
    if (!hostMarket.tickConsumed().keySet().equals(decoded.markets.keySet())
        || !hostMarket.dayConsumed().keySet().equals(decoded.markets.keySet())) {
      throw failure("host market consumed maps do not close over the committed lanes");
    }
  }

  private static void validateQuote(
      LiveRuntimeClientV1.HostMarketQuoteViewV1 quote,
      FillStagedCommitMarketStateV1 state,
      LiveRuntimeClientV1.ObservationV1 observation) {
    Map<String, Object> value = StrictJson.parseObject(quote.json());
    requireExactKeys(
        value,
        "schemaVersion",
        "canonicalEncodingVersion",
        "instrumentId",
        "tick",
        "dayId",
        "generationId",
        "cleanMarkRaw",
        "bidRaw",
        "askRaw",
        "spreadBps",
        "effectiveSpreadBps",
        "lotSizeUnits",
        "baseVolumeAtOpenUnits",
        "tickBudgetUnits",
        "dailyPlayerBudgetUnits",
        "dailyPlayerConsumedUnits",
        "permanentImpact",
        "temporaryImpactCapBps",
        "permanentImpactCapBps",
        "inventoryPressureBps",
        "inventoryPressureCapBps",
        "impactStateVersion",
        "impactStateHash",
        "liquidityPolicyVersion",
        "liquidityPolicyHash",
        "marketBaseSnapshotHash",
        "participantOpenInputId",
        "participantOpenInputHash",
        "participantLiquidityInputId",
        "participantLiquidityInputHash",
        "stateVersion",
        "snapshotHash");
    org.sectorbourse.contracts.market.LiquiditySnapshot snapshot = state.snapshot();
    if (!quote.instrumentId().equals(snapshot.instrumentId())
        || quote.tick() != snapshot.tick()
        || quote.dayId() != snapshot.dayId()
        || !quote.generationId().equals(observation.generation().value())
        || !quote.generationId().equals(snapshot.generationId())
        || !quote.snapshotHash().equals(snapshot.snapshotHash())
        || longValue(value, "schemaVersion") != snapshot.schemaVersion()
        || longValue(value, "canonicalEncodingVersion") != snapshot.canonicalEncodingVersion()
        || !stringValue(value, "instrumentId").equals(snapshot.instrumentId())
        || longValue(value, "tick") != snapshot.tick()
        || longValue(value, "dayId") != snapshot.dayId()
        || !stringValue(value, "generationId").equals(snapshot.generationId())
        || longValue(value, "cleanMarkRaw") != snapshot.cleanMark().raw()
        || longValue(value, "bidRaw") != snapshot.bid().raw()
        || longValue(value, "askRaw") != snapshot.ask().raw()
        || longValue(value, "spreadBps") != snapshot.spreadBps().minorUnits()
        || longValue(value, "effectiveSpreadBps") != snapshot.effectiveSpreadBps().minorUnits()
        || longValue(value, "lotSizeUnits") != snapshot.lotSizeUnits().units()
        || longValue(value, "baseVolumeAtOpenUnits") != snapshot.baseVolumeAtOpen().units()
        || longValue(value, "tickBudgetUnits") != snapshot.tickBudget().units()
        || longValue(value, "dailyPlayerBudgetUnits") != snapshot.dailyPlayerBudget().units()
        || longValue(value, "dailyPlayerConsumedUnits") != snapshot.dailyPlayerConsumed().units()
        || longValue(value, "permanentImpact") != snapshot.permanentImpact().minorUnits()
        || longValue(value, "temporaryImpactCapBps")
            != snapshot.temporaryImpactCapBps().minorUnits()
        || longValue(value, "permanentImpactCapBps")
            != snapshot.permanentImpactCapBps().minorUnits()
        || longValue(value, "inventoryPressureBps") != snapshot.inventoryPressureBps().minorUnits()
        || longValue(value, "inventoryPressureCapBps")
            != snapshot.inventoryPressureCapBps().minorUnits()
        || longValue(value, "impactStateVersion") != snapshot.impactStateVersion()
        || !stringValue(value, "impactStateHash").equals(snapshot.impactStateHash())
        || longValue(value, "liquidityPolicyVersion") != snapshot.liquidityPolicyVersion()
        || !stringValue(value, "liquidityPolicyHash").equals(snapshot.liquidityPolicyHash())
        || !stringValue(value, "marketBaseSnapshotHash").equals(snapshot.marketBaseSnapshotHash())
        || !stringValue(value, "participantOpenInputId").equals(snapshot.participantOpenInputId())
        || !stringValue(value, "participantOpenInputHash")
            .equals(snapshot.participantOpenInputHash())
        || !stringValue(value, "participantLiquidityInputId")
            .equals(snapshot.participantLiquidityInputId())
        || !stringValue(value, "participantLiquidityInputHash")
            .equals(snapshot.participantLiquidityInputHash())
        || longValue(value, "stateVersion") != snapshot.stateVersion()
        || !stringValue(value, "snapshotHash").equals(snapshot.snapshotHash())) {
      throw failure("host market quote differs from the committed market lane");
    }
  }

  private static CompanyProjectionV1 decodeCompanies(
      LiveRuntimeClientV1.SnapshotResultV1 snapshot,
      LiveRuntimeClientV1.HostSideDomainsViewV1 sideDomains) {
    boolean bound =
        snapshot.companyLifecycleJson().isPresent() || snapshot.companyDayJson().isPresent();
    if (!bound) {
      requireUnbound(sideDomains.companyLifecycle(), "companyLifecycle");
      requireUnbound(sideDomains.companyDay(), "companyDay");
      requireUnbound(sideDomains.industryDisruption(), "industryDisruption");
      return CompanyProjectionV1.empty();
    }
    String snapshotLifecycle =
        snapshot
            .companyLifecycleJson()
            .orElseThrow(() -> failure("committed companyLifecycleJson is missing"));
    String snapshotCompanyDay =
        snapshot.companyDayJson().orElseThrow(() -> failure("committed companyDayJson is missing"));
    LiveRuntimeClientV1.HostSideDomainViewV1 lifecycleSide =
        requireBoundDomain(sideDomains.companyLifecycle(), "companyLifecycle");
    LiveRuntimeClientV1.HostSideDomainViewV1 companyDaySide =
        requireBoundDomain(sideDomains.companyDay(), "companyDay");
    LiveRuntimeClientV1.HostSideDomainViewV1 industrySide =
        requireBoundDomain(sideDomains.industryDisruption(), "industryDisruption");
    if (!snapshotLifecycle.equals(lifecycleSide.snapshotJson().get())
        || !snapshotCompanyDay.equals(companyDaySide.snapshotJson().get())) {
      throw failure("ABI115 company side domains differ from the committed snapshot");
    }
    CompanyLifecycleSnapshotV1 lifecycle = CompanyLifecycleSnapshotCodec.decode(snapshotLifecycle);
    if (!lifecycle.stateHash().equals(lifecycleSide.stateHash().get())) {
      throw failure("company lifecycle side domain hash differs from its snapshot");
    }
    Map<String, Object> companyDay = StrictJson.parseObject(snapshotCompanyDay);
    requireExactKeys(
        companyDay,
        "schema_version",
        "canonical_encoding_version",
        "lifecycle_snapshot",
        "shutdown_baseline",
        "last_lifecycle_game_day",
        "last_capture_sequence",
        "state_hash");
    if (!LiveRuntimeJsonWriteV1.write(companyDay).equals(snapshotCompanyDay)
        || longValue(companyDay, "schema_version") != 1L
        || longValue(companyDay, "canonical_encoding_version") != 1L
        || !stringValue(companyDay, "lifecycle_snapshot").equals(snapshotLifecycle)
        || !stringValue(companyDay, "state_hash").equals(companyDaySide.stateHash().get())) {
      throw failure("company day side domain closure is invalid");
    }
    Object rawBaseline = companyDay.get("shutdown_baseline");
    if (!(rawBaseline instanceof Map)) {
      throw failure("company day snapshot shutdown_baseline must be an object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> baseline = (Map<String, Object>) rawBaseline;
    String baselineJson = LiveRuntimeJsonWriteV1.write(baseline);
    if (!baselineJson.equals(industrySide.snapshotJson().get())) {
      throw failure("industry disruption side domain differs from the company day snapshot");
    }
    IndustryDisruptionLedgerSnapshotV1 ledger = decodeIndustryLedger(baseline, baselineJson);
    if (!ledger.stateHash().equals(industrySide.stateHash().get())) {
      throw failure("industry disruption side domain hash differs from its snapshot");
    }
    OptionalLong lastDay = optionalLong(companyDay, "last_lifecycle_game_day");
    OptionalLong lastSequence = optionalLong(companyDay, "last_capture_sequence");
    WatermarkV1 watermark = watermark(lifecycle);
    if (lastDay.isPresent() != watermark.day.isPresent()
        || lastSequence.isPresent() != watermark.sequence.isPresent()
        || lastDay.isPresent()
            && (lastDay.getAsLong() != watermark.day.getAsLong()
                || lastSequence.getAsLong() != watermark.sequence.getAsLong())) {
      throw failure("company day snapshot watermark differs from its lifecycle batches");
    }
    boolean lifecycleEmpty =
        lifecycle.states().isEmpty()
            && lifecycle.events().isEmpty()
            && lifecycle.batches().isEmpty();
    String expectedLifecycleStatus = lifecycleEmpty ? "EMPTY" : "AVAILABLE";
    String expectedIndustryStatus = ledger.isEmpty() ? "EMPTY" : "AVAILABLE";
    String expectedCompanyDayStatus = lifecycleEmpty && ledger.isEmpty() ? "EMPTY" : "AVAILABLE";
    if (!expectedLifecycleStatus.equals(lifecycleSide.status().name())
        || !expectedIndustryStatus.equals(industrySide.status().name())
        || !expectedCompanyDayStatus.equals(companyDaySide.status().name())
        || lifecycleSide.itemCount().getAsLong() != lifecycle.states().size()
        || industrySide.itemCount().getAsLong() != ledger.facilities().size()
        || companyDaySide.itemCount().getAsLong()
            != lifecycle.states().size() + ledger.facilities().size()) {
      throw failure("company side domain status or item count is inconsistent");
    }
    List<CompanyNewsArchiveEntryV1> news = new ArrayList<CompanyNewsArchiveEntryV1>();
    for (CompanyLifecycleEventV1 event : lifecycle.events()) {
      news.add(CompanyNewsArchiveEntryV1.fromLifecycleEvent(event));
    }
    return CompanyProjectionV1.of(
        lifecycle.states(),
        new CompanyNewsArchiveSnapshotV1(news),
        ledger.isEmpty()
            ? Optional.<IndustryDisruptionLedgerSnapshotV1>empty()
            : Optional.of(ledger));
  }

  private static IndustryDisruptionLedgerSnapshotV1 decodeIndustryLedger(
      Map<String, Object> value, String source) {
    requireExactKeys(value, "last_game_day", "observation_hash", "facilities", "state_hash");
    if (!LiveRuntimeJsonWriteV1.write(value).equals(source)) {
      throw failure("industry disruption ledger is not canonical");
    }
    long lastGameDay = longValue(value, "last_game_day");
    Object rawFacilities = value.get("facilities");
    if (!(rawFacilities instanceof List)) {
      throw failure("industry disruption facilities must be an array");
    }
    List<IndustryDisruptionFacilityEvidenceV1> facilities =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>();
    for (Object item : (List<?>) rawFacilities) {
      if (!(item instanceof Map)) {
        throw failure("industry disruption facility must be an object");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> facility = (Map<String, Object>) item;
      requireExactKeys(
          facility,
          "facility_id",
          "monthly_income_minor_units",
          "remaining_disrupted_days_milli",
          "permanent_damage_minor_units",
          "restart_cost_minor_units",
          "functional",
          "disrupted");
      facilities.add(
          IndustryDisruptionFacilityEvidenceV1.of(
              stringValue(facility, "facility_id"),
              optionalLong(facility, "monthly_income_minor_units"),
              optionalLong(facility, "remaining_disrupted_days_milli"),
              optionalLong(facility, "permanent_damage_minor_units"),
              optionalLong(facility, "restart_cost_minor_units"),
              booleanValue(facility, "functional"),
              booleanValue(facility, "disrupted")));
    }
    String observationHash = stringValue(value, "observation_hash");
    String stateHash = stringValue(value, "state_hash");
    if (lastGameDay < 0L) {
      if (lastGameDay != -1L || !facilities.isEmpty() || !observationHash.isEmpty()) {
        throw failure("empty industry disruption ledger contains observations");
      }
      IndustryDisruptionLedgerSnapshotV1 empty = IndustryDisruptionLedgerSnapshotV1.empty();
      if (!empty.stateHash().equals(stateHash)) {
        throw failure("empty industry disruption ledger hash is invalid");
      }
      return empty;
    }
    IndustryDisruptionLedgerSnapshotV1 ledger =
        new IndustryDisruptionLedgerSnapshotV1(lastGameDay, facilities);
    if (!ledger.observationHash().equals(observationHash)
        || !ledger.stateHash().equals(stateHash)) {
      throw failure("industry disruption ledger hash differs from its payload");
    }
    return ledger;
  }

  private static LiveRuntimeClientV1.HostSideDomainViewV1 requireBoundDomain(
      LiveRuntimeClientV1.HostSideDomainViewV1 domain, String label) {
    if (domain.status() != LiveRuntimeClientV1.SideDomainStatusV1.AVAILABLE
        && domain.status() != LiveRuntimeClientV1.SideDomainStatusV1.EMPTY) {
      throw failure(label + " side domain is stale, unavailable, or unbound");
    }
    if (!domain.stateHash().isPresent()
        || !domain.snapshotJson().isPresent()
        || !domain.itemCount().isPresent()) {
      throw failure(label + " side domain payload is incomplete");
    }
    return domain;
  }

  private static void requireUnbound(
      LiveRuntimeClientV1.HostSideDomainViewV1 domain, String label) {
    if (domain.status() != LiveRuntimeClientV1.SideDomainStatusV1.UNBOUND) {
      throw failure(label + " side domain is bound without a committed snapshot");
    }
  }

  private static WatermarkV1 watermark(CompanyLifecycleSnapshotV1 lifecycle) {
    long day = -1L;
    long sequence = -1L;
    for (org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1 record :
        lifecycle.batches()) {
      long candidateDay = record.batch().gameDay();
      long candidateSequence = record.batch().captureSequence();
      if (candidateDay > day || candidateDay == day && candidateSequence > sequence) {
        day = candidateDay;
        sequence = candidateSequence;
      }
    }
    return new WatermarkV1(
        day < 0L ? OptionalLong.empty() : OptionalLong.of(day),
        day < 0L ? OptionalLong.empty() : OptionalLong.of(sequence));
  }

  private static long longValue(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (!(raw instanceof Long)) {
      throw failure(field + " must be an integer");
    }
    return ((Long) raw).longValue();
  }

  private static String stringValue(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (!(raw instanceof String) || ((String) raw).isEmpty()) {
      throw failure(field + " must be a non-empty string");
    }
    return (String) raw;
  }

  private static boolean booleanValue(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (!(raw instanceof Boolean)) {
      throw failure(field + " must be a boolean");
    }
    return ((Boolean) raw).booleanValue();
  }

  private static OptionalLong optionalLong(Map<String, Object> value, String field) {
    Object raw = value.get(field);
    if (raw == null) {
      return OptionalLong.empty();
    }
    if (!(raw instanceof Long) || ((Long) raw).longValue() < 0L) {
      throw failure(field + " must be null or a non-negative integer");
    }
    return OptionalLong.of(((Long) raw).longValue());
  }

  private static void requireExactKeys(Map<String, Object> value, String... keys) {
    if (value.size() != keys.length) {
      throw failure("object fields are not exact");
    }
    for (String key : keys) {
      if (!value.containsKey(key)) {
        throw failure("object is missing field " + key);
      }
    }
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }

  private static IllegalStateException failure(String message) {
    return new IllegalStateException(message);
  }

  static final class SnapshotV1 {
    private final CashTradingObservationV1 observation;
    private final LiveRuntimeClientV1.CommittedHostViewResultV1 hostView;
    private final LiveRuntimeClientV1.SnapshotResultV1 committedSnapshot;
    private final RustMarketStateDecoderV1.DecodedMarketStateV1 marketState;
    private final CompanyProjectionV1 companies;

    private SnapshotV1(
        CashTradingObservationV1 observation,
        LiveRuntimeClientV1.CommittedHostViewResultV1 hostView,
        LiveRuntimeClientV1.SnapshotResultV1 committedSnapshot,
        RustMarketStateDecoderV1.DecodedMarketStateV1 marketState,
        CompanyProjectionV1 companies) {
      this.observation = observation;
      this.hostView = hostView;
      this.committedSnapshot = committedSnapshot;
      this.marketState = marketState;
      this.companies = companies;
    }

    CashTradingObservationV1 observation() {
      return observation;
    }

    LiveRuntimeClientV1.ObservationV1 rawObservation() {
      return hostView.observation();
    }

    LiveRuntimeClientV1.CommittedHostViewResultV1 hostView() {
      return hostView;
    }

    LiveRuntimeClientV1.SnapshotResultV1 committedSnapshot() {
      return committedSnapshot;
    }

    RustMarketStateDecoderV1.DecodedMarketStateV1 marketState() {
      return marketState;
    }

    Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
      return companies.companyForInstrument(instrumentId);
    }

    Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
      return companies.newsArchive();
    }

    Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
      return companies.industryLedger();
    }

    String revisionKey() {
      return committedSnapshot.committedStateHash()
          + ":"
          + committedSnapshot.marketStateHash().orElse("missing");
    }
  }

  private static final class CompanyProjectionV1 {
    private final List<CompanyLifecycleStateV1> states;
    private final Optional<CompanyNewsArchiveSnapshotV1> newsArchive;
    private final Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger;

    private CompanyProjectionV1(
        List<CompanyLifecycleStateV1> states,
        Optional<CompanyNewsArchiveSnapshotV1> newsArchive,
        Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger) {
      List<CompanyLifecycleStateV1> copied = new ArrayList<CompanyLifecycleStateV1>(states.size());
      for (CompanyLifecycleStateV1 state : states) {
        copied.add(Objects.requireNonNull(state, "state"));
      }
      this.states = Collections.unmodifiableList(copied);
      this.newsArchive = Objects.requireNonNull(newsArchive, "newsArchive");
      this.industryLedger = Objects.requireNonNull(industryLedger, "industryLedger");
    }

    static CompanyProjectionV1 empty() {
      return new CompanyProjectionV1(
          Collections.<CompanyLifecycleStateV1>emptyList(),
          Optional.<CompanyNewsArchiveSnapshotV1>empty(),
          Optional.<IndustryDisruptionLedgerSnapshotV1>empty());
    }

    static CompanyProjectionV1 of(
        List<CompanyLifecycleStateV1> states,
        CompanyNewsArchiveSnapshotV1 newsArchive,
        Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger) {
      return new CompanyProjectionV1(states, Optional.of(newsArchive), industryLedger);
    }

    Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
      String required = Objects.requireNonNull(instrumentId, "instrumentId");
      for (CompanyLifecycleStateV1 state : states) {
        if (EquityInstrumentIdentityV1.forCompany(state.identity()).equals(required)) {
          return Optional.of(state);
        }
      }
      return Optional.empty();
    }

    Optional<CompanyNewsArchiveSnapshotV1> newsArchive() {
      return newsArchive;
    }

    Optional<IndustryDisruptionLedgerSnapshotV1> industryLedger() {
      return industryLedger;
    }
  }

  private static final class WatermarkV1 {
    private final OptionalLong day;
    private final OptionalLong sequence;

    private WatermarkV1(OptionalLong day, OptionalLong sequence) {
      this.day = day;
      this.sequence = sequence;
    }
  }
}
