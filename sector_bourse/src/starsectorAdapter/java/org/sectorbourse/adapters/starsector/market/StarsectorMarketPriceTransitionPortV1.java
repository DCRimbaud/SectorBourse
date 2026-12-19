/*
 * 职责：把市场价格转移、单 lane/多 lane 推进与闭市、成交冲击与成交后市场状态输入转发给 Rust ABI103/107/108/109/111，并严格解析闭合结果。
 * 边界：只序列化不可变市场值、校验协议字段并复制 Rust 返回的派生标量，不计算公式、版本或日游标。
 * 失败语义：畸形协议、非法价格、状态不一致或 Rust 拒绝全部 fail closed，禁止回退到 Java 算法。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;

/** 市场 tick 价格转移与 lane 状态推进的 Starsector Rust 端口。 */
public final class StarsectorMarketPriceTransitionPortV1
    implements FillStagedMarketStatePort.PriceTransitionPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      fields("schemaVersion", "status", "cleanMarkRaw", "bidRaw", "askRaw", "diagnosticCode");
  private static final Set<String> LANE_RESULT_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "snapshotTick",
          "dayTickCursor",
          "snapshotStateVersion",
          "dayStateVersion",
          "tickBudgetUnits",
          "cleanMarkRaw",
          "bidRaw",
          "askRaw",
          "executablePriceRaw",
          "diagnosticCode");
  private static final Set<String> IMPACT_RESULT_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "impactSchemaVersion",
          "canonicalEncodingVersion",
          "instrumentId",
          "permanentImpact",
          "permanentImpactCapBps",
          "inventoryPressureBps",
          "inventoryPressureCapBps",
          "lastPressureInputHash",
          "lastPressureFillId",
          "lastDecayTick",
          "lastFillSeq",
          "mathAlgorithmVersion",
          "stateVersion",
          "impactStateHash",
          "diagnosticCode");
  private static final Set<String> FILL_STATE_RESULT_FIELDS =
      fields(
          "schemaVersion",
          "status",
          "snapshotStateVersion",
          "snapshotHash",
          "dayStateVersion",
          "dayTickCursor",
          "liquidityDayStateHash",
          "tickConsumedUnits",
          "diagnosticCode");
  private static final Set<String> LANE_SET_RESULT_FIELDS =
      fields("schemaVersion", "status", "states", "bundleHash", "diagnosticCode");
  private static final Set<String> LANE_SET_STATE_FIELDS =
      fields(
          "instrumentId",
          "snapshotTick",
          "dayTickCursor",
          "snapshotStateVersion",
          "dayStateVersion",
          "tickBudgetUnits",
          "cleanMarkRaw",
          "bidRaw",
          "askRaw",
          "executablePriceRaw",
          "snapshotHash",
          "liquidityDayStateHash",
          "impactStateHash");

  /** 生产原生化实例。 */
  public static final StarsectorMarketPriceTransitionPortV1 INSTANCE =
      new StarsectorMarketPriceTransitionPortV1(
          SectorBourseNativeBridge::transitionMarketPrice,
          SectorBourseNativeBridge::transitionMarketLane,
          SectorBourseNativeBridge::transitionFillImpact,
          SectorBourseNativeBridge::transitionFillMarketState,
          SectorBourseNativeBridge::transitionMarketLaneSet);

  private final UnaryOperator<String> nativeCall;
  private final UnaryOperator<String> laneTransitionCall;
  private final UnaryOperator<String> impactTransitionCall;
  private final UnaryOperator<String> fillStateTransitionCall;
  private final UnaryOperator<String> laneSetTransitionCall;

  /**
   * 使用单个调用函数创建端口，供不加载 DLL 的 ABI103/107 协议测试使用。
   *
   * @param nativeCall 只接收严格请求 JSON 的无状态原生调用
   */
  StarsectorMarketPriceTransitionPortV1(UnaryOperator<String> nativeCall) {
    this(nativeCall, nativeCall, nativeCall, nativeCall, unboundLaneSetTransitionCall());
  }

  /**
   * 使用两个显式原生调用函数创建端口。
   *
   * @param nativeCall ABI103 价格转移调用
   * @param laneTransitionCall ABI107 lane 推进/闭市调用
   */
  StarsectorMarketPriceTransitionPortV1(
      UnaryOperator<String> nativeCall, UnaryOperator<String> laneTransitionCall) {
    this(nativeCall, laneTransitionCall, nativeCall, nativeCall, unboundLaneSetTransitionCall());
  }

  /**
   * 使用三个显式原生调用函数创建端口。
   *
   * @param nativeCall ABI103 价格转移调用
   * @param laneTransitionCall ABI107 lane 推进/闭市调用
   * @param impactTransitionCall ABI108 成交冲击状态转移调用
   */
  StarsectorMarketPriceTransitionPortV1(
      UnaryOperator<String> nativeCall,
      UnaryOperator<String> laneTransitionCall,
      UnaryOperator<String> impactTransitionCall) {
    this(
        nativeCall,
        laneTransitionCall,
        impactTransitionCall,
        impactTransitionCall,
        unboundLaneSetTransitionCall());
  }

  /**
   * 使用四个显式原生调用函数创建端口。
   *
   * @param nativeCall ABI103 价格转移调用
   * @param laneTransitionCall ABI107 lane 推进/闭市调用
   * @param impactTransitionCall ABI108 成交冲击状态转移调用
   * @param fillStateTransitionCall ABI109 成交后市场状态转移调用
   */
  StarsectorMarketPriceTransitionPortV1(
      UnaryOperator<String> nativeCall,
      UnaryOperator<String> laneTransitionCall,
      UnaryOperator<String> impactTransitionCall,
      UnaryOperator<String> fillStateTransitionCall) {
    this(
        nativeCall,
        laneTransitionCall,
        impactTransitionCall,
        fillStateTransitionCall,
        unboundLaneSetTransitionCall());
  }

  /**
   * 使用五个显式原生调用函数创建端口。
   *
   * @param nativeCall ABI103 价格转移调用
   * @param laneTransitionCall ABI107 单 lane 推进/闭市调用
   * @param impactTransitionCall ABI108 成交冲击状态转移调用
   * @param fillStateTransitionCall ABI109 成交后市场状态转移调用
   * @param laneSetTransitionCall ABI111 多 lane 集合推进、闭市与次日开盘调用
   */
  StarsectorMarketPriceTransitionPortV1(
      UnaryOperator<String> nativeCall,
      UnaryOperator<String> laneTransitionCall,
      UnaryOperator<String> impactTransitionCall,
      UnaryOperator<String> fillStateTransitionCall,
      UnaryOperator<String> laneSetTransitionCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
    this.laneTransitionCall = Objects.requireNonNull(laneTransitionCall, "laneTransitionCall");
    this.impactTransitionCall =
        Objects.requireNonNull(impactTransitionCall, "impactTransitionCall");
    this.fillStateTransitionCall =
        Objects.requireNonNull(fillStateTransitionCall, "fillStateTransitionCall");
    this.laneSetTransitionCall =
        Objects.requireNonNull(laneSetTransitionCall, "laneSetTransitionCall");
  }

  private static UnaryOperator<String> unboundLaneSetTransitionCall() {
    return request -> {
      throw new IllegalStateException("market lane-set transition call is unbound");
    };
  }

  @Override
  public FillStagedMarketStatePort.PriceTransitionV1 transition(
      String instrumentId,
      String generationId,
      long dayId,
      long nextTick,
      long currentCleanMarkRaw,
      long tickBudgetUnits,
      long spreadBps,
      long effectiveSpreadBps) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(generationId, "generationId");
    String request =
        "{\"instrumentId\":"
            + LiveRuntimeJsonWriteV1.write(instrumentId)
            + ",\"generationId\":"
            + LiveRuntimeJsonWriteV1.write(generationId)
            + ",\"dayId\":"
            + dayId
            + ",\"nextTick\":"
            + nextTick
            + ",\"currentCleanMarkRaw\":"
            + currentCleanMarkRaw
            + ",\"tickBudgetUnits\":"
            + tickBudgetUnits
            + ",\"spreadBps\":"
            + spreadBps
            + ",\"effectiveSpreadBps\":"
            + effectiveSpreadBps
            + "}";
    return parseResponse(invoke(nativeCall, request));
  }

  @Override
  public Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick(
      FillStagedCommitMarketStateV1 before) {
    return transitionLane(before, "ADVANCE_TICK");
  }

  @Override
  public Optional<FillStagedCommitMarketStateV1> closeDay(FillStagedCommitMarketStateV1 before) {
    return transitionLane(before, "CLOSE_DAY");
  }

  @Override
  public ImpactState transitionImpact(
      FillImpactTransitionPolicyV1 policy,
      ImpactState beforeState,
      OrderSide side,
      Quantity fillQuantity,
      Quantity baseVolumeAtOpen,
      String participantInputHash,
      String fillId,
      long tick,
      long fillSequence,
      RateBps realizedPermanentImpact,
      long nextStateVersion) {
    Objects.requireNonNull(policy, "policy");
    Objects.requireNonNull(beforeState, "beforeState");
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(fillQuantity, "fillQuantity");
    Objects.requireNonNull(baseVolumeAtOpen, "baseVolumeAtOpen");
    Objects.requireNonNull(participantInputHash, "participantInputHash");
    Objects.requireNonNull(fillId, "fillId");
    Objects.requireNonNull(realizedPermanentImpact, "realizedPermanentImpact");
    String request =
        impactRequest(
            policy,
            beforeState,
            side,
            fillQuantity,
            baseVolumeAtOpen,
            participantInputHash,
            fillId,
            tick,
            fillSequence,
            realizedPermanentImpact,
            nextStateVersion);
    return parseImpactResponse(invoke(impactTransitionCall, request));
  }

  @Override
  public FillStagedCommitMarketStateV1 transitionFillState(
      FillStagedCommitMarketStateV1 before,
      long beforeBudgetTick,
      Quantity afterTickConsumed,
      Quantity afterDayConsumed,
      long fillSequence,
      ImpactState afterImpactState) {
    Objects.requireNonNull(before, "before");
    Objects.requireNonNull(afterTickConsumed, "afterTickConsumed");
    Objects.requireNonNull(afterDayConsumed, "afterDayConsumed");
    Objects.requireNonNull(afterImpactState, "afterImpactState");
    String request =
        fillStateRequest(
            before,
            beforeBudgetTick,
            afterTickConsumed,
            afterDayConsumed,
            fillSequence,
            afterImpactState);
    return parseFillStateResponse(
        invoke(fillStateTransitionCall, request),
        before,
        afterDayConsumed,
        fillSequence,
        afterImpactState);
  }

  @Override
  public Optional<Map<String, FillStagedCommitMarketStateV1>> advanceAllSnapshotsToNextTick(
      Map<String, FillStagedCommitMarketStateV1> current) {
    Map<String, FillStagedCommitMarketStateV1> before = immutableSortedMarkets(current);
    String response =
        invoke(laneSetTransitionCall, laneSetRequest(before, "ADVANCE_ALL_TICK", null));
    return parseLaneSetTransitionResponse(response, before);
  }

  @Override
  public Optional<Map<String, FillStagedCommitMarketStateV1>> closeAllSnapshotsToDayEnd(
      Map<String, FillStagedCommitMarketStateV1> current) {
    Map<String, FillStagedCommitMarketStateV1> before = immutableSortedMarkets(current);
    String response = invoke(laneSetTransitionCall, laneSetRequest(before, "CLOSE_ALL_DAY", null));
    return parseLaneSetTransitionResponse(response, before);
  }

  @Override
  public Map<String, FillStagedCommitMarketStateV1> applyNextDayOpen(
      Map<String, FillStagedCommitMarketStateV1> current, MarketDayOpenBundleV1 bundle) {
    Map<String, FillStagedCommitMarketStateV1> before = immutableSortedMarkets(current);
    Objects.requireNonNull(bundle, "bundle");
    String response =
        invoke(laneSetTransitionCall, laneSetRequest(before, "APPLY_NEXT_DAY_OPEN", bundle));
    Map<String, FillStagedCommitMarketStateV1> opened = parseNextDayOpenResponse(response, bundle);
    return opened;
  }

  private Optional<FillStagedCommitMarketStateV1> transitionLane(
      FillStagedCommitMarketStateV1 before, String operation) {
    Objects.requireNonNull(before, "before");
    String response =
        invoke(
            laneTransitionCall,
            laneRequest(before, Objects.requireNonNull(operation, "operation")));
    return parseLaneResponse(response, before);
  }

  static String laneSetRequest(
      Map<String, FillStagedCommitMarketStateV1> current,
      String operation,
      MarketDayOpenBundleV1 bundle) {
    Objects.requireNonNull(current, "current");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", Objects.requireNonNull(operation, "operation"));
    root.put("markets", marketStatesMap(current));
    if (bundle != null) {
      root.put("dayId", Long.valueOf(bundle.dayId()));
      root.put("bundleMarkets", marketStatesMap(bundle.markets()));
    }
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static Map<String, Object> marketStatesMap(
      Map<String, FillStagedCommitMarketStateV1> markets) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
        immutableSortedMarkets(markets).entrySet()) {
      out.put(entry.getKey(), marketStateMap(entry.getValue()));
    }
    return out;
  }

  private static Map<String, FillStagedCommitMarketStateV1> immutableSortedMarkets(
      Map<String, FillStagedCommitMarketStateV1> markets) {
    Objects.requireNonNull(markets, "markets");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("market lane set must not be empty");
    }
    TreeMap<String, FillStagedCommitMarketStateV1> sorted =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "instrumentId");
      FillStagedCommitMarketStateV1 state = Objects.requireNonNull(entry.getValue(), "marketState");
      if (!instrumentId.equals(state.snapshot().instrumentId())) {
        throw new IllegalArgumentException("market lane key differs from state instrument");
      }
      sorted.put(instrumentId, state);
    }
    return Collections.unmodifiableMap(sorted);
  }

  static String laneRequest(FillStagedCommitMarketStateV1 before, String operation) {
    Objects.requireNonNull(before, "before");
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("operation", Objects.requireNonNull(operation, "operation"));
    root.put("state", marketStateMap(before));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static String fillStateRequest(
      FillStagedCommitMarketStateV1 before,
      long beforeBudgetTick,
      Quantity afterTickConsumed,
      Quantity afterDayConsumed,
      long fillSequence,
      ImpactState afterImpactState) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(SCHEMA_VERSION));
    root.put("state", marketStateMap(before));
    root.put("beforeBudgetTick", Long.valueOf(beforeBudgetTick));
    root.put("afterTickConsumedUnits", Long.valueOf(afterTickConsumed.units()));
    root.put("afterDayConsumedUnits", Long.valueOf(afterDayConsumed.units()));
    root.put("fillSequence", Long.valueOf(fillSequence));
    root.put("afterImpactState", impactStateMap(afterImpactState));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static Map<String, Object> marketStateMap(FillStagedCommitMarketStateV1 before) {
    Map<String, Object> state = new LinkedHashMap<String, Object>();
    state.put("snapshot", snapshotMap(before.snapshot()));
    state.put("dayState", dayStateMap(before.dayState()));
    state.put("impactState", impactStateMap(before.impactState()));
    state.put("instrumentStatus", before.instrumentStatus().name());
    state.put("availability", before.availability().name());
    state.put("executablePriceRaw", Long.valueOf(before.executablePrice().raw()));
    return state;
  }

  static String impactRequest(
      FillImpactTransitionPolicyV1 policy,
      ImpactState beforeState,
      OrderSide side,
      Quantity fillQuantity,
      Quantity baseVolumeAtOpen,
      String participantInputHash,
      String fillId,
      long tick,
      long fillSequence,
      RateBps realizedPermanentImpact,
      long nextStateVersion) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(SCHEMA_VERSION));
    Map<String, Object> policyMap = new LinkedHashMap<String, Object>();
    policyMap.put("pressureRetentionPpm", Long.valueOf(policy.pressureRetentionPpm().ppm()));
    policyMap.put(
        "pressurePerTurnoverBps", Long.valueOf(policy.pressurePerTurnoverBps().minorUnits()));
    policyMap.put("playerPressureCapBps", Long.valueOf(policy.playerPressureCapBps().minorUnits()));
    policyMap.put(
        "regimePressureTargetBps", Long.valueOf(policy.regimePressureTargetBps().minorUnits()));
    policyMap.put("mathAlgorithmVersion", policy.mathAlgorithmVersion());
    policyMap.put("policyHash", policy.policyHash());
    root.put("policy", policyMap);
    root.put("beforeState", impactStateMap(beforeState));
    root.put("side", side.name());
    root.put("fillQuantityUnits", Long.valueOf(fillQuantity.units()));
    root.put("baseVolumeAtOpenUnits", Long.valueOf(baseVolumeAtOpen.units()));
    root.put("participantInputHash", participantInputHash);
    root.put("fillId", fillId);
    root.put("tick", Long.valueOf(tick));
    root.put("fillSequence", Long.valueOf(fillSequence));
    root.put("realizedPermanentImpactBps", Long.valueOf(realizedPermanentImpact.minorUnits()));
    root.put("nextStateVersion", Long.valueOf(nextStateVersion));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  static FillStagedMarketStatePort.PriceTransitionV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market price transition response is null");
    }
    Map<String, Object> root = parseObject(response, "market price transition");
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("market price transition response fields are not canonical");
    }
    requireSchema(root, "market price transition");
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("cleanMarkRaw") != null
          || root.get("bidRaw") != null
          || root.get("askRaw") != null) {
        throw new IllegalStateException("market price transition failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("market price transition success payload is inconsistent");
    }
    long cleanMarkRaw = requiredLong(root, "cleanMarkRaw");
    long bidRaw = requiredLong(root, "bidRaw");
    long askRaw = requiredLong(root, "askRaw");
    try {
      Price cleanMark = Price.ofRaw(cleanMarkRaw);
      Price bid = Price.ofRaw(bidRaw);
      Price ask = Price.ofRaw(askRaw);
      if (bid.compareTo(cleanMark) > 0 || cleanMark.compareTo(ask) > 0) {
        throw new IllegalStateException(
            "market price transition returned inconsistent quote ordering");
      }
      return new FillStagedMarketStatePort.PriceTransitionV1(cleanMark.raw(), bid.raw(), ask.raw());
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("market price transition returned invalid prices", failure);
    }
  }

  static Optional<FillStagedCommitMarketStateV1> parseLaneResponse(
      String response, FillStagedCommitMarketStateV1 before) {
    Objects.requireNonNull(before, "before");
    if (response == null) {
      throw new IllegalStateException("market lane transition response is null");
    }
    Map<String, Object> root = parseObject(response, "market lane transition");
    if (!root.keySet().equals(LANE_RESULT_FIELDS)) {
      throw new IllegalStateException("market lane transition response fields are not canonical");
    }
    requireSchema(root, "market lane transition");
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      requireTransitionPayloadAbsent(root);
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty()) {
        throw new IllegalStateException("market lane transition failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if ("NO_TRANSITION".equals(status)) {
      if (diagnostic != null) {
        throw new IllegalStateException("market lane no-transition payload is inconsistent");
      }
      requireTransitionPayloadAbsent(root);
      return Optional.empty();
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("market lane transition success payload is inconsistent");
    }
    long snapshotTick = requiredLong(root, "snapshotTick");
    long dayTickCursor = requiredLong(root, "dayTickCursor");
    long snapshotStateVersion = requiredLong(root, "snapshotStateVersion");
    long dayStateVersion = requiredLong(root, "dayStateVersion");
    long tickBudgetUnits = requiredLong(root, "tickBudgetUnits");
    long cleanMarkRaw = requiredLong(root, "cleanMarkRaw");
    long bidRaw = requiredLong(root, "bidRaw");
    long askRaw = requiredLong(root, "askRaw");
    long executablePriceRaw = requiredLong(root, "executablePriceRaw");
    try {
      LiquiditySnapshot oldSnapshot = before.snapshot();
      LiquiditySnapshot nextSnapshot =
          LiquiditySnapshot.create(
              oldSnapshot.schemaVersion(),
              oldSnapshot.canonicalEncodingVersion(),
              oldSnapshot.instrumentId(),
              snapshotTick,
              oldSnapshot.dayId(),
              oldSnapshot.generationId(),
              Price.ofRaw(cleanMarkRaw),
              Price.ofRaw(bidRaw),
              Price.ofRaw(askRaw),
              oldSnapshot.spreadBps(),
              oldSnapshot.effectiveSpreadBps(),
              oldSnapshot.lotSizeUnits(),
              oldSnapshot.baseVolumeAtOpen(),
              Quantity.ofUnits(tickBudgetUnits),
              oldSnapshot.dailyPlayerBudget(),
              oldSnapshot.dailyPlayerConsumed(),
              oldSnapshot.permanentImpact(),
              oldSnapshot.temporaryImpactCapBps(),
              oldSnapshot.permanentImpactCapBps(),
              oldSnapshot.inventoryPressureBps(),
              oldSnapshot.inventoryPressureCapBps(),
              oldSnapshot.impactStateVersion(),
              oldSnapshot.impactStateHash(),
              oldSnapshot.liquidityPolicyVersion(),
              oldSnapshot.liquidityPolicyHash(),
              oldSnapshot.marketBaseSnapshotHash(),
              oldSnapshot.participantOpenInputId(),
              oldSnapshot.participantOpenInputHash(),
              oldSnapshot.participantLiquidityInputId(),
              oldSnapshot.participantLiquidityInputHash(),
              snapshotStateVersion);
      LiquidityDayState oldDay = before.dayState();
      LiquidityDayState nextDay =
          oldDay.withProgress(
              oldDay.dailyPlayerConsumed(),
              dayTickCursor,
              oldDay.lastCommittedFillSeq(),
              dayStateVersion);
      return Optional.of(
          new FillStagedCommitMarketStateV1(
              nextSnapshot,
              nextDay,
              before.impactState(),
              before.instrumentStatus(),
              before.availability(),
              Price.ofRaw(executablePriceRaw),
              before.participantContext()));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("market lane transition returned invalid state", failure);
    }
  }

  static ImpactState parseImpactResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("fill impact transition response is null");
    }
    Map<String, Object> root = parseObject(response, "fill impact transition");
    if (!root.keySet().equals(IMPACT_RESULT_FIELDS)) {
      throw new IllegalStateException("fill impact transition response fields are not canonical");
    }
    requireSchema(root, "fill impact transition");
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      requireImpactPayloadAbsent(root);
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty()) {
        throw new IllegalStateException("fill impact transition failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("fill impact transition success payload is inconsistent");
    }
    try {
      int impactSchemaVersion = Math.toIntExact(requiredLong(root, "impactSchemaVersion"));
      int canonicalEncodingVersion =
          Math.toIntExact(requiredLong(root, "canonicalEncodingVersion"));
      ImpactState state =
          ImpactState.create(
              impactSchemaVersion,
              canonicalEncodingVersion,
              requiredString(root, "instrumentId"),
              RateBps.ofMinorUnits(requiredLong(root, "permanentImpact")),
              RateBps.ofMinorUnits(requiredLong(root, "permanentImpactCapBps")),
              RateBps.ofMinorUnits(requiredLong(root, "inventoryPressureBps")),
              RateBps.ofMinorUnits(requiredLong(root, "inventoryPressureCapBps")),
              Optional.ofNullable(optionalString(root, "lastPressureInputHash")),
              Optional.ofNullable(optionalString(root, "lastPressureFillId")),
              requiredLong(root, "lastDecayTick"),
              requiredLong(root, "lastFillSeq"),
              requiredString(root, "mathAlgorithmVersion"),
              requiredLong(root, "stateVersion"));
      if (!state.impactStateHash().equals(requiredString(root, "impactStateHash"))) {
        throw new IllegalStateException("fill impact transition returned inconsistent state hash");
      }
      return state;
    } catch (ArithmeticException | IllegalArgumentException failure) {
      throw new IllegalStateException("fill impact transition returned invalid state", failure);
    }
  }

  private static void requireImpactPayloadAbsent(Map<String, Object> root) {
    for (String field :
        Arrays.asList(
            "impactSchemaVersion",
            "canonicalEncodingVersion",
            "instrumentId",
            "permanentImpact",
            "permanentImpactCapBps",
            "inventoryPressureBps",
            "inventoryPressureCapBps",
            "lastPressureInputHash",
            "lastPressureFillId",
            "lastDecayTick",
            "lastFillSeq",
            "mathAlgorithmVersion",
            "stateVersion",
            "impactStateHash")) {
      if (root.get(field) != null) {
        throw new IllegalStateException("fill impact transition failure contains data: " + field);
      }
    }
  }

  static FillStagedCommitMarketStateV1 parseFillStateResponse(
      String response,
      FillStagedCommitMarketStateV1 before,
      Quantity afterDayConsumed,
      long fillSequence,
      ImpactState afterImpactState) {
    Objects.requireNonNull(before, "before");
    Objects.requireNonNull(afterDayConsumed, "afterDayConsumed");
    Objects.requireNonNull(afterImpactState, "afterImpactState");
    if (response == null) {
      throw new IllegalStateException("fill state transition response is null");
    }
    Map<String, Object> root = parseObject(response, "fill state transition");
    if (!root.keySet().equals(FILL_STATE_RESULT_FIELDS)) {
      throw new IllegalStateException("fill state transition response fields are not canonical");
    }
    requireSchema(root, "fill state transition");
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      requireFillStatePayloadAbsent(root);
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty()) {
        throw new IllegalStateException("fill state transition failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("fill state transition success payload is inconsistent");
    }
    long snapshotStateVersion = requiredLong(root, "snapshotStateVersion");
    String snapshotHash = requiredString(root, "snapshotHash");
    long dayStateVersion = requiredLong(root, "dayStateVersion");
    long dayTickCursor = requiredLong(root, "dayTickCursor");
    String dayStateHash = requiredString(root, "liquidityDayStateHash");
    List<Long> tickConsumedUnits = requiredLongArray(root, "tickConsumedUnits");
    try {
      List<Quantity> tickConsumed = new ArrayList<Quantity>(tickConsumedUnits.size());
      for (Long units : tickConsumedUnits) {
        tickConsumed.add(Quantity.ofUnits(units.longValue()));
      }
      LiquidityDayState oldDay = before.dayState();
      LiquidityDayState nextDay =
          oldDay.withProgress(
              afterDayConsumed, tickConsumed, dayTickCursor, fillSequence, dayStateVersion);
      if (!nextDay.liquidityDayStateHash().equals(dayStateHash)) {
        throw new IllegalStateException(
            "fill state transition returned inconsistent day-state hash");
      }
      LiquiditySnapshot oldSnapshot = before.snapshot();
      LiquiditySnapshot nextSnapshot =
          LiquiditySnapshot.create(
              oldSnapshot.schemaVersion(),
              oldSnapshot.canonicalEncodingVersion(),
              oldSnapshot.instrumentId(),
              oldSnapshot.tick(),
              oldSnapshot.dayId(),
              oldSnapshot.generationId(),
              oldSnapshot.cleanMark(),
              oldSnapshot.bid(),
              oldSnapshot.ask(),
              oldSnapshot.spreadBps(),
              oldSnapshot.effectiveSpreadBps(),
              oldSnapshot.lotSizeUnits(),
              oldSnapshot.baseVolumeAtOpen(),
              oldSnapshot.tickBudget(),
              oldSnapshot.dailyPlayerBudget(),
              afterDayConsumed,
              afterImpactState.permanentImpact(),
              oldSnapshot.temporaryImpactCapBps(),
              afterImpactState.permanentImpactCapBps(),
              afterImpactState.inventoryPressureBps(),
              afterImpactState.inventoryPressureCapBps(),
              afterImpactState.stateVersion(),
              afterImpactState.impactStateHash(),
              oldSnapshot.liquidityPolicyVersion(),
              oldSnapshot.liquidityPolicyHash(),
              oldSnapshot.marketBaseSnapshotHash(),
              oldSnapshot.participantOpenInputId(),
              oldSnapshot.participantOpenInputHash(),
              oldSnapshot.participantLiquidityInputId(),
              oldSnapshot.participantLiquidityInputHash(),
              snapshotStateVersion);
      if (!nextSnapshot.snapshotHash().equals(snapshotHash)) {
        throw new IllegalStateException(
            "fill state transition returned inconsistent snapshot hash");
      }
      return new FillStagedCommitMarketStateV1(
          nextSnapshot,
          nextDay,
          afterImpactState,
          before.instrumentStatus(),
          before.availability(),
          before.executablePrice(),
          before.participantContext());
    } catch (IllegalStateException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw new IllegalStateException("fill state transition returned invalid state", failure);
    }
  }

  static Optional<Map<String, FillStagedCommitMarketStateV1>> parseLaneSetTransitionResponse(
      String response, Map<String, FillStagedCommitMarketStateV1> before) {
    Objects.requireNonNull(before, "before");
    Map<String, Object> root = parseLaneSetEnvelope(response, "market lane-set transition");
    String status = laneSetStatus(root, "market lane-set transition");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      throw laneSetRejection(root, diagnostic, "market lane-set transition");
    }
    if ("NO_TRANSITION".equals(status)) {
      if (diagnostic != null || root.get("states") != null || root.get("bundleHash") != null) {
        throw new IllegalStateException("market lane-set no-transition payload is inconsistent");
      }
      return Optional.empty();
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null || root.get("bundleHash") != null) {
      throw new IllegalStateException("market lane-set transition payload is inconsistent");
    }
    List<Map<String, Object>> stateMaps = requiredStateList(root, "market lane-set transition");
    if (stateMaps.size() != before.size()) {
      throw new IllegalStateException("market lane-set transition returned a different lane count");
    }
    Map<String, FillStagedCommitMarketStateV1> parsed =
        parseReturnedLaneStates(stateMaps, before, "market lane-set transition", true);
    return Optional.of(Collections.unmodifiableMap(parsed));
  }

  static Map<String, FillStagedCommitMarketStateV1> parseNextDayOpenResponse(
      String response, MarketDayOpenBundleV1 bundle) {
    Objects.requireNonNull(bundle, "bundle");
    Map<String, Object> root = parseLaneSetEnvelope(response, "market day-open transition");
    String status = laneSetStatus(root, "market day-open transition");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      throw laneSetRejection(root, diagnostic, "market day-open transition");
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("market day-open transition payload is inconsistent");
    }
    String bundleHash = requiredString(root, "bundleHash");
    if (!bundle.bundleHash().equals(bundleHash)) {
      throw new IllegalStateException(
          "market day-open transition returned an inconsistent bundle hash");
    }
    List<Map<String, Object>> stateMaps = requiredStateList(root, "market day-open transition");
    if (stateMaps.size() != bundle.markets().size()) {
      throw new IllegalStateException("market day-open transition returned a different lane count");
    }
    Map<String, FillStagedCommitMarketStateV1> parsed =
        parseReturnedLaneStates(stateMaps, bundle.markets(), "market day-open transition", false);
    if (!parsed.equals(bundle.markets())) {
      throw new IllegalStateException("market day-open transition returned inconsistent states");
    }
    return Collections.unmodifiableMap(parsed);
  }

  private static Map<String, Object> parseLaneSetEnvelope(String response, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " response is null");
    }
    Map<String, Object> root = parseObject(response, label);
    if (!root.keySet().equals(LANE_SET_RESULT_FIELDS)) {
      throw new IllegalStateException(label + " response fields are not canonical");
    }
    requireSchema(root, label);
    return root;
  }

  private static String laneSetStatus(Map<String, Object> root, String label) {
    Object status = root.get("status");
    if (!(status instanceof String) || ((String) status).isEmpty()) {
      throw new IllegalStateException(label + " response status is invalid");
    }
    return (String) status;
  }

  private static IllegalArgumentException laneSetRejection(
      Map<String, Object> root, Object diagnostic, String label) {
    if (!(diagnostic instanceof String)
        || ((String) diagnostic).isEmpty()
        || root.get("states") != null
        || root.get("bundleHash") != null) {
      throw new IllegalStateException(label + " failure payload is inconsistent");
    }
    return new IllegalArgumentException((String) diagnostic);
  }

  private static List<Map<String, Object>> requiredStateList(
      Map<String, Object> root, String label) {
    Object value = root.get("states");
    if (!(value instanceof List<?>)) {
      throw new IllegalStateException(label + " states are not an array");
    }
    List<?> source = (List<?>) value;
    List<Map<String, Object>> result = new ArrayList<Map<String, Object>>(source.size());
    for (Object item : source) {
      result.add(requiredStateObject(item, label));
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> requiredStateObject(Object value, String label) {
    if (!(value instanceof Map<?, ?>)) {
      throw new IllegalStateException(label + " state is not an object");
    }
    return (Map<String, Object>) value;
  }

  private static Map<String, FillStagedCommitMarketStateV1> parseReturnedLaneStates(
      List<Map<String, Object>> stateMaps,
      Map<String, FillStagedCommitMarketStateV1> before,
      String label,
      boolean requireChanged) {
    Map<String, FillStagedCommitMarketStateV1> parsed =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map<String, Object> stateMap : stateMaps) {
      if (!stateMap.keySet().equals(LANE_SET_STATE_FIELDS)) {
        throw new IllegalStateException(label + " state fields are not canonical");
      }
      String instrumentId = requiredString(stateMap, "instrumentId");
      FillStagedCommitMarketStateV1 prior = before.get(instrumentId);
      if (prior == null || parsed.containsKey(instrumentId)) {
        throw new IllegalStateException(label + " returned an unexpected or duplicate lane");
      }
      parsed.put(instrumentId, parseLaneSetState(stateMap, prior, requireChanged));
    }
    if (!parsed.keySet().equals(before.keySet())) {
      throw new IllegalStateException(label + " returned an incomplete lane set");
    }
    return parsed;
  }

  private static FillStagedCommitMarketStateV1 parseLaneSetState(
      Map<String, Object> stateMap, FillStagedCommitMarketStateV1 before, boolean requireChanged) {
    String instrumentId = requiredString(stateMap, "instrumentId");
    if (!before.snapshot().instrumentId().equals(instrumentId)) {
      throw new IllegalStateException("market lane-set transition changed the lane identity");
    }
    long snapshotTick = requiredLong(stateMap, "snapshotTick");
    long dayTickCursor = requiredLong(stateMap, "dayTickCursor");
    long snapshotStateVersion = requiredLong(stateMap, "snapshotStateVersion");
    long dayStateVersion = requiredLong(stateMap, "dayStateVersion");
    long tickBudgetUnits = requiredLong(stateMap, "tickBudgetUnits");
    long cleanMarkRaw = requiredLong(stateMap, "cleanMarkRaw");
    long bidRaw = requiredLong(stateMap, "bidRaw");
    long askRaw = requiredLong(stateMap, "askRaw");
    long executablePriceRaw = requiredLong(stateMap, "executablePriceRaw");
    String snapshotHash = requiredString(stateMap, "snapshotHash");
    String dayStateHash = requiredString(stateMap, "liquidityDayStateHash");
    String impactStateHash = requiredString(stateMap, "impactStateHash");
    try {
      LiquiditySnapshot oldSnapshot = before.snapshot();
      LiquiditySnapshot nextSnapshot =
          LiquiditySnapshot.create(
              oldSnapshot.schemaVersion(),
              oldSnapshot.canonicalEncodingVersion(),
              oldSnapshot.instrumentId(),
              snapshotTick,
              oldSnapshot.dayId(),
              oldSnapshot.generationId(),
              Price.ofRaw(cleanMarkRaw),
              Price.ofRaw(bidRaw),
              Price.ofRaw(askRaw),
              oldSnapshot.spreadBps(),
              oldSnapshot.effectiveSpreadBps(),
              oldSnapshot.lotSizeUnits(),
              oldSnapshot.baseVolumeAtOpen(),
              Quantity.ofUnits(tickBudgetUnits),
              oldSnapshot.dailyPlayerBudget(),
              oldSnapshot.dailyPlayerConsumed(),
              oldSnapshot.permanentImpact(),
              oldSnapshot.temporaryImpactCapBps(),
              oldSnapshot.permanentImpactCapBps(),
              oldSnapshot.inventoryPressureBps(),
              oldSnapshot.inventoryPressureCapBps(),
              oldSnapshot.impactStateVersion(),
              oldSnapshot.impactStateHash(),
              oldSnapshot.liquidityPolicyVersion(),
              oldSnapshot.liquidityPolicyHash(),
              oldSnapshot.marketBaseSnapshotHash(),
              oldSnapshot.participantOpenInputId(),
              oldSnapshot.participantOpenInputHash(),
              oldSnapshot.participantLiquidityInputId(),
              oldSnapshot.participantLiquidityInputHash(),
              snapshotStateVersion);
      if (!nextSnapshot.snapshotHash().equals(snapshotHash)) {
        throw new IllegalStateException(
            "market lane-set transition returned an inconsistent snapshot hash");
      }
      LiquidityDayState oldDay = before.dayState();
      LiquidityDayState nextDay =
          oldDay.withProgress(
              oldDay.dailyPlayerConsumed(),
              dayTickCursor,
              oldDay.lastCommittedFillSeq(),
              dayStateVersion);
      if (!nextDay.liquidityDayStateHash().equals(dayStateHash)) {
        throw new IllegalStateException(
            "market lane-set transition returned an inconsistent day-state hash");
      }
      if (!before.impactState().impactStateHash().equals(impactStateHash)) {
        throw new IllegalStateException(
            "market lane-set transition changed the committed impact state");
      }
      FillStagedCommitMarketStateV1 next =
          new FillStagedCommitMarketStateV1(
              nextSnapshot,
              nextDay,
              before.impactState(),
              before.instrumentStatus(),
              before.availability(),
              Price.ofRaw(executablePriceRaw),
              before.participantContext());
      if (requireChanged && next.equals(before)) {
        throw new IllegalStateException("market lane-set transition did not change the lane state");
      }
      return next;
    } catch (IllegalStateException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market lane-set transition returned invalid state", failure);
    }
  }

  private static void requireFillStatePayloadAbsent(Map<String, Object> root) {
    for (String field :
        Arrays.asList(
            "snapshotStateVersion",
            "snapshotHash",
            "dayStateVersion",
            "dayTickCursor",
            "liquidityDayStateHash",
            "tickConsumedUnits")) {
      if (root.get(field) != null) {
        throw new IllegalStateException("fill state transition failure contains data: " + field);
      }
    }
  }

  private static void requireTransitionPayloadAbsent(Map<String, Object> root) {
    for (String field :
        Arrays.asList(
            "snapshotTick",
            "dayTickCursor",
            "snapshotStateVersion",
            "dayStateVersion",
            "tickBudgetUnits",
            "cleanMarkRaw",
            "bidRaw",
            "askRaw",
            "executablePriceRaw")) {
      if (root.get(field) != null) {
        throw new IllegalStateException("market lane transition failure contains data: " + field);
      }
    }
  }

  private static Map<String, Object> snapshotMap(LiquiditySnapshot snapshot) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("schemaVersion", Long.valueOf(snapshot.schemaVersion()));
    out.put("canonicalEncodingVersion", Long.valueOf(snapshot.canonicalEncodingVersion()));
    out.put("instrumentId", snapshot.instrumentId());
    out.put("tick", Long.valueOf(snapshot.tick()));
    out.put("dayId", Long.valueOf(snapshot.dayId()));
    out.put("generationId", snapshot.generationId());
    out.put("cleanMarkRaw", Long.valueOf(snapshot.cleanMark().raw()));
    out.put("bidRaw", Long.valueOf(snapshot.bid().raw()));
    out.put("askRaw", Long.valueOf(snapshot.ask().raw()));
    out.put("spreadBps", Long.valueOf(snapshot.spreadBps().minorUnits()));
    out.put("effectiveSpreadBps", Long.valueOf(snapshot.effectiveSpreadBps().minorUnits()));
    out.put("lotSizeUnits", Long.valueOf(snapshot.lotSizeUnits().units()));
    out.put("baseVolumeAtOpenUnits", Long.valueOf(snapshot.baseVolumeAtOpen().units()));
    out.put("tickBudgetUnits", Long.valueOf(snapshot.tickBudget().units()));
    out.put("dailyPlayerBudgetUnits", Long.valueOf(snapshot.dailyPlayerBudget().units()));
    out.put("dailyPlayerConsumedUnits", Long.valueOf(snapshot.dailyPlayerConsumed().units()));
    out.put("permanentImpact", Long.valueOf(snapshot.permanentImpact().minorUnits()));
    out.put("temporaryImpactCapBps", Long.valueOf(snapshot.temporaryImpactCapBps().minorUnits()));
    out.put("permanentImpactCapBps", Long.valueOf(snapshot.permanentImpactCapBps().minorUnits()));
    out.put("inventoryPressureBps", Long.valueOf(snapshot.inventoryPressureBps().minorUnits()));
    out.put(
        "inventoryPressureCapBps", Long.valueOf(snapshot.inventoryPressureCapBps().minorUnits()));
    out.put("impactStateVersion", Long.valueOf(snapshot.impactStateVersion()));
    out.put("impactStateHash", snapshot.impactStateHash());
    out.put("liquidityPolicyVersion", Long.valueOf(snapshot.liquidityPolicyVersion()));
    out.put("liquidityPolicyHash", snapshot.liquidityPolicyHash());
    out.put("marketBaseSnapshotHash", snapshot.marketBaseSnapshotHash());
    out.put("participantOpenInputId", snapshot.participantOpenInputId());
    out.put("participantOpenInputHash", snapshot.participantOpenInputHash());
    out.put("participantLiquidityInputId", snapshot.participantLiquidityInputId());
    out.put("participantLiquidityInputHash", snapshot.participantLiquidityInputHash());
    out.put("stateVersion", Long.valueOf(snapshot.stateVersion()));
    out.put("snapshotHash", snapshot.snapshotHash());
    return out;
  }

  private static Map<String, Object> dayStateMap(LiquidityDayState day) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("schemaVersion", Long.valueOf(day.schemaVersion()));
    out.put("canonicalEncodingVersion", Long.valueOf(day.canonicalEncodingVersion()));
    out.put("instrumentId", day.instrumentId());
    out.put("dayId", Long.valueOf(day.dayId()));
    out.put("generationId", day.generationId());
    out.put("liquidityPolicyVersion", Long.valueOf(day.liquidityPolicyVersion()));
    out.put("liquidityPolicyHash", day.liquidityPolicyHash());
    out.put("participantOpenInputId", day.participantOpenInputId());
    out.put("participantOpenInputHash", day.participantOpenInputHash());
    out.put("baseVolumeAtOpenUnits", Long.valueOf(day.baseVolumeAtOpen().units()));
    out.put("ticksPerDay", Long.valueOf(day.ticksPerDay()));
    out.put("tickAllocationPolicyVersion", Long.valueOf(day.tickAllocationPolicyVersion()));
    out.put("tickAllocationPolicyHash", day.tickAllocationPolicyHash());
    out.put("tickCumulativeBudgetUnits", quantityUnits(day.tickCumulativeBudget()));
    out.put("tickBudgetUnits", quantityUnits(day.tickBudget()));
    out.put("tickAllocationCurveHash", day.tickAllocationCurveHash());
    out.put(
        "effectivePlayerParticipationPpm",
        Long.valueOf(day.effectivePlayerParticipationPpm().ppm()));
    out.put("dailyPlayerBudgetUnits", Long.valueOf(day.dailyPlayerBudget().units()));
    out.put("dailyPlayerConsumedUnits", Long.valueOf(day.dailyPlayerConsumed().units()));
    out.put("tickConsumedUnits", quantityUnits(day.tickConsumed()));
    out.put("tickCursor", Long.valueOf(day.tickCursor()));
    out.put("lastCommittedFillSeq", Long.valueOf(day.lastCommittedFillSeq()));
    out.put("stateVersion", Long.valueOf(day.stateVersion()));
    out.put("liquidityDayStateHash", day.liquidityDayStateHash());
    return out;
  }

  private static Map<String, Object> impactStateMap(ImpactState impact) {
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("schemaVersion", Long.valueOf(impact.schemaVersion()));
    out.put("canonicalEncodingVersion", Long.valueOf(impact.canonicalEncodingVersion()));
    out.put("instrumentId", impact.instrumentId());
    out.put("permanentImpact", Long.valueOf(impact.permanentImpact().minorUnits()));
    out.put("permanentImpactCapBps", Long.valueOf(impact.permanentImpactCapBps().minorUnits()));
    out.put("inventoryPressureBps", Long.valueOf(impact.inventoryPressureBps().minorUnits()));
    out.put("inventoryPressureCapBps", Long.valueOf(impact.inventoryPressureCapBps().minorUnits()));
    out.put(
        "lastPressureInputHash",
        impact.lastPressureInputHash().isPresent() ? impact.lastPressureInputHash().get() : null);
    out.put(
        "lastPressureFillId",
        impact.lastPressureFillId().isPresent() ? impact.lastPressureFillId().get() : null);
    out.put("lastDecayTick", Long.valueOf(impact.lastDecayTick()));
    out.put("lastFillSeq", Long.valueOf(impact.lastFillSeq()));
    out.put("mathAlgorithmVersion", impact.mathAlgorithmVersion());
    out.put("stateVersion", Long.valueOf(impact.stateVersion()));
    out.put("impactStateHash", impact.impactStateHash());
    return out;
  }

  private static List<Long> quantityUnits(List<Quantity> values) {
    List<Long> out = new ArrayList<Long>(values.size());
    for (Quantity value : values) {
      out.add(Long.valueOf(value.units()));
    }
    return out;
  }

  private static Map<String, Object> parseObject(String response, String label) {
    try {
      return StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " response is not strict JSON", failure);
    }
  }

  private static void requireSchema(Map<String, Object> root, String label) {
    long schema = requiredLong(root, "schemaVersion");
    if (schema != SCHEMA_VERSION) {
      throw new IllegalStateException(label + " response schema is unsupported");
    }
  }

  private static long requiredLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("market transition field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }

  private static List<Long> requiredLongArray(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof List<?>)) {
      throw new IllegalStateException("market transition field is not an array: " + field);
    }
    List<?> source = (List<?>) value;
    List<Long> result = new ArrayList<Long>(source.size());
    for (Object item : source) {
      if (!(item instanceof Long)) {
        throw new IllegalStateException("market transition array item is not a long: " + field);
      }
      result.add((Long) item);
    }
    return result;
  }

  private static String requiredString(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof String) || ((String) value).isEmpty()) {
      throw new IllegalStateException(
          "market transition field is not a non-empty string: " + field);
    }
    return (String) value;
  }

  private static String optionalString(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (value == null) {
      return null;
    }
    if (!(value instanceof String)) {
      throw new IllegalStateException("market transition field is not a string: " + field);
    }
    return (String) value;
  }

  private static String invoke(UnaryOperator<String> call, String request) {
    try {
      return call.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market transition native call failed", failure);
    }
  }

  private static Set<String> fields(String... values) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(values)));
  }
}
