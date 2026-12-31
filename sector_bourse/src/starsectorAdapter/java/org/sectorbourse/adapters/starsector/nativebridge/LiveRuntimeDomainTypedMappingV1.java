/*
 * 职责：集中承载生成 typed 响应的严格字段映射、DTO 重建与 fence 校验。
 * 边界：只做生成 typed DTO 到宿主只读 DTO 的严格映射；业务规则、权威状态与持久化均在 Rust。
 * 线程/生命周期：仅由 LiveRuntimeDomainAdapterV1 的 owner 线程调用，关闭后拒绝新调用。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1.*;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogOriginV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketDayOpenCarryV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.ReservationKind;
import org.sectorbourse.contracts.order.ReservationState;
import org.sectorbourse.contracts.order.ReservationV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;
import org.sectorbourse.contracts.risk.StockBorrowContractStatusV1;
import org.sectorbourse.contracts.risk.StockBorrowContractViewV1;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.AccountDailyHistoryEntryV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementModeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;
import org.sectorbourse.modules.participant.ParticipantMarketContextTypedMappingV1;

final class LiveRuntimeDomainTypedMappingV1 {
  private LiveRuntimeDomainTypedMappingV1() {}

  static byte[] wireBytes(int[] source, String label) {
    Objects.requireNonNull(source, label);
    byte[] output = new byte[source.length];
    for (int index = 0; index < source.length; index++) {
      if (source[index] < 0 || source[index] > 255) {
        throw new IllegalArgumentException(label + " contains a non-byte value");
      }
      output[index] = (byte) source[index];
    }
    return output;
  }

  static String fundLogicalKey(String kind, sxb.protocol.SxbOp039FundCommandRequestV1T request) {
    String stable = request.getClientRequestId();
    if (stable == null || stable.isEmpty()) {
      stable = request.getTerminationId();
    }
    if (stable == null || stable.isEmpty()) {
      stable = request.getOrderId();
    }
    if (stable == null || stable.isEmpty()) {
      stable = request.getFundId();
    }
    if (stable == null || stable.isEmpty()) {
      stable = request.getRuntimeId();
    }
    return "fund:" + kind + ":" + (stable == null ? "" : stable);
  }

  static DividendPaymentItemViewV1 typedDividendPaymentItem(
      sxb.protocol.SxbDividendsDividendPaymentItemViewV1T value) {
    if (value == null) {
      throw envelopeFailure("dividend payment item is null");
    }
    requireTypedSha256(value.getClaimHash(), "claimHash");
    String claimId =
        requireVisibleIdentifierValue(value.getClaimId(), "claimId", 160, "dividend payment item");
    String ledgerSource =
        requireVisibleIdentifierValue(
            value.getLedgerSource(), "ledgerSource", 256, "dividend payment item");
    if (!("sector_bourse.dividend-payment/" + claimId).equals(ledgerSource)) {
      throw envelopeFailure("dividend payment item ledgerSource is invalid");
    }
    return new DividendPaymentItemViewV1(
        claimId,
        requireVisibleIdentifierValue(
            value.getActionId(), "actionId", 128, "dividend payment item"),
        requireVisibleIdentifierValue(
            value.getAccountId(), "accountId", 160, "dividend payment item"),
        requireVisibleIdentifierValue(
            value.getInstrumentId(), "instrumentId", 128, "dividend payment item"),
        enumValue(
            DividendDirectionV1.class,
            requireTypedText(value.getDirection(), "direction"),
            "dividend payment item direction"),
        requireTypedPositive(value.getClaimAmountMinorUnits(), "claimAmountMinorUnits"),
        requireTypedNonNegative(value.getCumulativePaidMinorUnits(), "cumulativePaidMinorUnits"),
        requireTypedPositive(value.getRemainingAmountMinorUnits(), "remainingAmountMinorUnits"));
  }

  static sxb.protocol.SxbDividendPositionSnapshotV1T dividendPositionSnapshot(
      DividendPositionSnapshotV1 positions) {
    TreeMap<String, Map<String, Long>> accounts = new TreeMap<String, Map<String, Long>>();
    for (Map.Entry<String, Map<String, Long>> account : positions.positions().entrySet()) {
      accounts.put(
          Objects.requireNonNull(account.getKey(), "accountId"),
          new TreeMap<String, Long>(Objects.requireNonNull(account.getValue(), "positions")));
    }
    sxb.protocol.SxbDividendPositionAccountV1T[] accountValues =
        new sxb.protocol.SxbDividendPositionAccountV1T[accounts.size()];
    int accountIndex = 0;
    for (Map.Entry<String, Map<String, Long>> account : accounts.entrySet()) {
      sxb.protocol.SxbDividendPositionInstrumentV1T[] instrumentValues =
          new sxb.protocol.SxbDividendPositionInstrumentV1T[account.getValue().size()];
      int instrumentIndex = 0;
      for (Map.Entry<String, Long> instrument : account.getValue().entrySet()) {
        sxb.protocol.SxbDividendPositionInstrumentV1T target =
            new sxb.protocol.SxbDividendPositionInstrumentV1T();
        target.setInstrumentId(
            requireVisibleIdentifierValue(
                instrument.getKey(), "instrumentId", 128, "dividend position snapshot"));
        target.setUnits(Objects.requireNonNull(instrument.getValue(), "units").longValue());
        instrumentValues[instrumentIndex++] = target;
      }
      sxb.protocol.SxbDividendPositionAccountV1T target =
          new sxb.protocol.SxbDividendPositionAccountV1T();
      target.setAccountId(
          requireVisibleIdentifierValue(
              account.getKey(), "accountId", 160, "dividend position snapshot"));
      target.setPositions(instrumentValues);
      accountValues[accountIndex++] = target;
    }
    sxb.protocol.SxbDividendPositionSnapshotV1T result =
        new sxb.protocol.SxbDividendPositionSnapshotV1T();
    result.setAccounts(accountValues);
    return result;
  }

  static OptionalLong optionalTypedDay(boolean present, long value, String label) {
    return present ? OptionalLong.of(requireTypedNonNegative(value, label)) : OptionalLong.empty();
  }

  static long requireTypedPositive(long value, String label) {
    if (value <= 0L) {
      throw envelopeFailure(label + " must be positive");
    }
    return value;
  }

  static List<String> typedStringList(String[] values, String label, int maximumLength) {
    if (values == null) {
      throw envelopeFailure(label + " is missing");
    }
    List<String> output = new ArrayList<String>(values.length);
    for (String value : values) {
      output.add(requireVisibleIdentifierValue(value, label + " element", maximumLength, label));
    }
    return Collections.unmodifiableList(output);
  }

  static sxb.protocol.SxbCommoditiesCommodityKeyDtoV1T typedCommodityKey(
      String sourceModId, String commodityId) {
    sxb.protocol.SxbCommoditiesCommodityKeyDtoV1T key =
        new sxb.protocol.SxbCommoditiesCommodityKeyDtoV1T();
    key.setSourceModId(requireText(sourceModId, "sourceModId"));
    key.setCommodityId(requireText(commodityId, "commodityId"));
    return key;
  }

  static CommodityCashContractViewV1 typedCommodityContract(
      sxb.protocol.SxbCommodityCashContractViewV1T value) {
    if (value == null || value.getCommodity() == null) {
      throw envelopeFailure("commodity cash contract is missing");
    }
    String contractInstrumentId =
        requireVisibleIdentifierValue(
            value.getContractInstrumentId(),
            "contractInstrumentId",
            160,
            "commodity cash contract");
    long lastTrade = requireTypedNonNegative(value.getLastTradeGameDay(), "lastTradeGameDay");
    long expiry = requireTypedNonNegative(value.getExpiryGameDay(), "expiryGameDay");
    if (expiry <= lastTrade) {
      throw envelopeFailure("commodity contract day ordering is invalid");
    }
    return new CommodityCashContractViewV1(
        requireVisibleIdentifierValue(
            value.getCommodity().getSourceModId(), "sourceModId", 128, "commodity cash contract"),
        requireVisibleIdentifierValue(
            value.getCommodity().getCommodityId(), "commodityId", 160, "commodity cash contract"),
        contractInstrumentId,
        lastTrade,
        expiry,
        Quantity.ofUnits(requireTypedPositive(value.getMultiplierUnits(), "multiplierUnits")));
  }

  static CommodityTradePreviewV1 typedCommodityTradePreview(
      ObservationV1 observationValue,
      sxb.protocol.SxbCommodityTradePreviewResultV1T value,
      CommodityCashflowKindV1 expectedKind) {
    if (value == null || value.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
      throw envelopeFailure("commodity preview schema is unsupported");
    }
    CommodityCashflowKindV1 kind =
        enumValue(
            CommodityCashflowKindV1.class,
            requireTypedText(value.getKind(), "kind"),
            "commodity preview kind");
    if (kind != expectedKind) {
      throw envelopeFailure("commodity preview kind differs from the operation");
    }
    CommodityPositionSideV1 side =
        enumValue(
            CommodityPositionSideV1.class,
            requireTypedText(value.getSide(), "side"),
            "commodity preview side");
    if (side != CommodityPositionSideV1.LONG) {
      throw envelopeFailure("commodity preview side must be LONG");
    }
    Quantity quantity =
        Quantity.ofUnits(requireTypedPositive(value.getQuantityUnits(), "quantityUnits"));
    Price price = positivePrice(value.getPriceRaw());
    Money notional =
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getNotionalMinorUnits(), "notionalMinorUnits"));
    Money fee =
        Money.ofMinorUnits(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits"));
    Money marginDelta = Money.ofMinorUnits(value.getMarginDeltaMinorUnits());
    Money realizedPnl = Money.ofMinorUnits(value.getRealizedPnlMinorUnits());
    Money cashDelta = Money.ofMinorUnits(value.getCashDeltaMinorUnits());
    Money availableCash =
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getAvailableCashMinorUnits(), "availableCashMinorUnits"));
    Money requiredCash =
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getRequiredCashMinorUnits(), "requiredCashMinorUnits"));
    Money expectedRequired = commodityPreviewRequiredCash(marginDelta, cashDelta);
    if (!requiredCash.equals(expectedRequired)
        || value.getSufficientCash() != (availableCash.compareTo(requiredCash) >= 0)) {
      throw envelopeFailure("commodity preview cash requirement does not reconcile");
    }
    if (kind == CommodityCashflowKindV1.OPEN) {
      if (!marginDelta.equals(notional)
          || !cashDelta.equals(fee.negated())
          || !realizedPnl.isZero()) {
        throw envelopeFailure("commodity open preview economics do not reconcile");
      }
    } else if (!marginDelta.isNegative()) {
      throw envelopeFailure("commodity close preview must release margin");
    }
    return new CommodityTradePreviewV1(
        observationValue,
        kind,
        requireTypedText(value.getAccountId(), "accountId"),
        typedCommodityContract(value.getContract()),
        quantity,
        price,
        notional,
        fee,
        marginDelta,
        realizedPnl,
        cashDelta,
        availableCash,
        requiredCash,
        value.getSufficientCash());
  }

  static CommodityTradeResultV1 typedCommodityTradeResult(
      ObservationV1 observationValue,
      sxb.protocol.SxbCommodityTradeResultV1T value,
      CommodityCashflowKindV1 expectedKind) {
    if (value == null || value.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
      throw envelopeFailure("commodity trade result schema is unsupported");
    }
    MutationStatusV1 status =
        enumValue(
            MutationStatusV1.class,
            requireTypedText(value.getStatus(), "status"),
            "commodity trade status");
    CommodityCashflowKindV1 kind =
        enumValue(
            CommodityCashflowKindV1.class,
            requireTypedText(value.getKind(), "kind"),
            "commodity trade kind");
    if (kind != expectedKind) {
      throw envelopeFailure("commodity trade kind differs from the operation");
    }
    CommodityPositionSideV1 side =
        enumValue(
            CommodityPositionSideV1.class,
            requireTypedText(value.getSide(), "side"),
            "commodity trade side");
    if (side != CommodityPositionSideV1.LONG) {
      throw envelopeFailure("commodity trade side must be LONG");
    }
    return new CommodityTradeResultV1(
        observationValue,
        status,
        kind,
        requireTypedText(value.getAccountId(), "accountId"),
        typedCommodityContract(value.getContract()),
        Quantity.ofUnits(requireTypedPositive(value.getQuantityUnits(), "quantityUnits")),
        positivePrice(value.getPriceRaw()),
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getNotionalMinorUnits(), "notionalMinorUnits")),
        Money.ofMinorUnits(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits")),
        Money.ofMinorUnits(value.getMarginDeltaMinorUnits()),
        Money.ofMinorUnits(value.getRealizedPnlMinorUnits()),
        Money.ofMinorUnits(value.getCashDeltaMinorUnits()));
  }

  static CommodityFinalMarkV1 typedCommodityFinalMark(sxb.protocol.SxbCommodityFinalMarkV1T value) {
    if (value == null) {
      throw envelopeFailure("commodity final mark is missing");
    }
    return new CommodityFinalMarkV1(
        requireTypedNonNegative(value.getGameDay(), "finalMark.gameDay"),
        positivePrice(value.getPriceRaw()),
        requireTypedNonNegative(value.getCertifiedAtTick(), "finalMark.certifiedAtTick"));
  }

  static CommodityExpirySettlementV1 typedCommodityExpirySettlement(
      sxb.protocol.SxbCommodityExpirySettlementV1T value) {
    if (value == null) {
      throw envelopeFailure("commodity expiry settlement is missing");
    }
    return new CommodityExpirySettlementV1(
        requireVisibleIdentifierValue(
            value.getAccountId(), "accountId", 160, "commodity expiry settlement"),
        typedCommodityContract(value.getContract()),
        requireTypedNonNegative(value.getGameDay(), "expiry gameDay"),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getLongQuantityUnits(), "longQuantityUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getShortQuantityUnits(), "shortQuantityUnits")),
        Money.ofMinorUnits(value.getCashDeltaMinorUnits()),
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getMarginReleaseMinorUnits(), "marginReleaseMinorUnits")),
        Money.ofMinorUnits(value.getRealizedPnlMinorUnits()),
        typedCommodityFinalMark(value.getFinalMark()));
  }

  static CommodityBookPositionV1 typedCommodityBookPosition(
      sxb.protocol.SxbCommodityBookPositionV1T value) {
    if (value == null) {
      throw envelopeFailure("commodity book position is missing");
    }
    CommodityBookPositionMarkV1 lastMark = null;
    if (value.getLastMark() != null) {
      lastMark =
          new CommodityBookPositionMarkV1(
              requireTypedNonNegative(value.getLastMark().getGameDay(), "lastMark.gameDay"),
              positivePrice(value.getLastMark().getPriceRaw()),
              Money.ofMinorUnits(value.getLastMark().getUnrealizedPnlMinorUnits()));
    }
    return new CommodityBookPositionV1(
        requireVisibleIdentifierValue(
            value.getAccountId(), "accountId", 160, "commodity book position"),
        typedCommodityContract(value.getContract()),
        enumValue(
            CommodityPositionSideV1.class,
            requireTypedText(value.getSide(), "side"),
            "commodity book position side"),
        Quantity.ofUnits(requireTypedPositive(value.getQuantityUnits(), "quantityUnits")),
        positivePrice(value.getEntryPriceRaw()),
        requireTypedNonNegative(value.getOpenedGameDay(), "openedGameDay"),
        Money.ofMinorUnits(
            requireTypedNonNegative(value.getInitialMarginMinorUnits(), "initialMarginMinorUnits")),
        Money.ofMinorUnits(
            requireTypedNonNegative(
                value.getMaintenanceMarginMinorUnits(), "maintenanceMarginMinorUnits")),
        lastMark);
  }

  static CommodityBookViewV1 typedCommodityBook(
      ObservationV1 observationValue, sxb.protocol.SxbCommodityBookResultV1T result) {
    if (result == null || result.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
      throw envelopeFailure("commodity book schema is unsupported");
    }
    sxb.protocol.SxbCommodityBookPositionV1T[] encodedPositions = result.getPositions();
    sxb.protocol.SxbCommodityExpirySettlementV1T[] encodedExpiries = result.getExpiries();
    sxb.protocol.SxbCommodityBookMarkV1T[] encodedMarks = result.getMarks();
    if (encodedPositions == null || encodedExpiries == null || encodedMarks == null) {
      throw envelopeFailure("commodity book collections are missing");
    }
    if (result.getPositionCount() != (long) encodedPositions.length
        || result.getExpiryCount() != (long) encodedExpiries.length) {
      throw envelopeFailure("commodity book collection counts are invalid");
    }
    List<CommodityBookPositionV1> positions =
        new ArrayList<CommodityBookPositionV1>(encodedPositions.length);
    TreeMap<String, CommodityBookPositionV1> positionKeys =
        new TreeMap<String, CommodityBookPositionV1>();
    for (sxb.protocol.SxbCommodityBookPositionV1T value : encodedPositions) {
      CommodityBookPositionV1 position = typedCommodityBookPosition(value);
      String key = position.accountId() + "\u0000" + position.contract().contractInstrumentId();
      if (positionKeys.put(key, position) != null) {
        throw envelopeFailure("commodity book position identities are duplicated");
      }
      positions.add(position);
    }
    List<CommodityExpirySettlementV1> expiries =
        new ArrayList<CommodityExpirySettlementV1>(encodedExpiries.length);
    String previousExpiryKey = null;
    for (sxb.protocol.SxbCommodityExpirySettlementV1T value : encodedExpiries) {
      CommodityExpirySettlementV1 settlement = typedCommodityExpirySettlement(value);
      String key = settlement.accountId() + "\u0000" + settlement.contract().contractInstrumentId();
      if (previousExpiryKey != null && previousExpiryKey.compareTo(key) >= 0) {
        throw envelopeFailure("commodity book expiries are not sorted");
      }
      previousExpiryKey = key;
      expiries.add(settlement);
    }
    List<CommodityBookMarkV1> marks = new ArrayList<CommodityBookMarkV1>(encodedMarks.length);
    String previousMarkContract = null;
    for (sxb.protocol.SxbCommodityBookMarkV1T value : encodedMarks) {
      if (value == null) {
        throw envelopeFailure("commodity book mark is missing");
      }
      String contractId =
          requireVisibleIdentifierValue(
              value.getContractInstrumentId(), "contractInstrumentId", 160, "commodity book mark");
      if (previousMarkContract != null && previousMarkContract.compareTo(contractId) >= 0) {
        throw envelopeFailure("commodity book marks are not sorted");
      }
      previousMarkContract = contractId;
      marks.add(
          new CommodityBookMarkV1(
              contractId,
              requireTypedNonNegative(value.getGameDay(), "book mark gameDay"),
              positivePrice(value.getPriceRaw())));
    }
    return new CommodityBookViewV1(observationValue, positions, expiries, marks);
  }

  static void setCommodityPreviewFence(
      sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T request,
      CommodityMarketReferenceV1 market,
      ObservationV1 observationValue) {
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(observationValue.generation.value());
    request.setExpectedSequence(observationValue.sequence);
    request.setExpectedDayId(observationValue.dayId);
    request.setExpectedTick(observationValue.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
  }

  static Money commodityPreviewRequiredCash(Money marginDelta, Money cashDelta) {
    try {
      long netFreeCashChange = Math.subtractExact(cashDelta.minorUnits(), marginDelta.minorUnits());
      return Money.ofMinorUnits(netFreeCashChange < 0L ? Math.negateExact(netFreeCashChange) : 0L);
    } catch (ArithmeticException overflow) {
      throw formatFailure("commodity preview cash requirement overflows", overflow);
    }
  }

  static void requireSortedUniqueText(List<String> values, String field, int maximumLength) {
    String previous = null;
    for (String value : values) {
      if (value == null
          || value.isEmpty()
          || value.length() > maximumLength
          || !value.matches("[\\x21-\\x7e]+")
          || (previous != null && previous.compareTo(value) >= 0)) {
        throw formatFailure(field + " must contain sorted unique visible identifiers");
      }
      previous = value;
    }
  }

  static void validateMarketAdvanceEndpoint(
      AdvanceMarketSessionResultV1.PositionV1 position, ObservationV1 observation, String label) {
    long expectedObservationTick =
        position.closed() ? Math.subtractExact(position.localTick(), 1L) : position.localTick();
    if (position.dayId() != observation.dayId()
        || position.ledgerTick() != observation.ledgerTick()
        || expectedObservationTick != observation.tick()) {
      throw envelopeFailure("market advance " + label + " position differs from observation");
    }
  }

  static int compareAdvancePosition(
      AdvanceMarketSessionResultV1.PositionV1 left, AdvanceMarketSessionResultV1.PositionV1 right) {
    return compareAdvanceTuple(left.dayId(), left.localTick(), right.dayId(), right.localTick());
  }

  static int compareAdvanceTuple(long leftDay, long leftTick, long rightDay, long rightTick) {
    int dayComparison = Long.compare(leftDay, rightDay);
    return dayComparison != 0 ? dayComparison : Long.compare(leftTick, rightTick);
  }

  static AdvanceMarketSessionResultV1.PositionV1 typedAdvancePosition(
      sxb.protocol.SxbMarketAdvanceAdvanceMarketPositionV1T source, String label) {
    if (source == null) {
      throw envelopeFailure(label + " is missing");
    }
    return new AdvanceMarketSessionResultV1.PositionV1(
        requireTypedNonNegative(source.getDayId(), label + " dayId"),
        requireTypedNonNegative(source.getLocalTick(), label + " localTick"),
        requireTypedNonNegative(source.getLedgerTick(), label + " ledgerTick"),
        source.getClosed());
  }

  static void requireSameTypedObservation(ObservationV1 before, ObservationV1 after, String label) {
    if (before == null
        || after == null
        || before.sequence != after.sequence
        || !before.generation.equals(after.generation)
        || before.dayId != after.dayId
        || before.tick != after.tick
        || before.ledgerTick != after.ledgerTick
        || !before.stateHash.equals(after.stateHash)) {
      throw envelopeFailure(label + " changed committed observation");
    }
  }

  static void setNullableLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.LongConsumer valueSetter) {
    if (Objects.requireNonNull(value, "optionalLong").isPresent()) {
      hasSetter.accept(Boolean.TRUE);
      valueSetter.accept(value.getAsLong());
    }
  }

  static int[] toUnsignedInts(byte[] source) {
    Objects.requireNonNull(source, "source");
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }

  static List<CommodityQuoteViewV1> typedCommodityQuotes(
      sxb.protocol.SxbCommodityQuoteViewV1T[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " quotes are missing");
    }
    List<CommodityQuoteViewV1> output = new ArrayList<CommodityQuoteViewV1>(values.length);
    String previousSource = null;
    String previousCommodity = null;
    for (sxb.protocol.SxbCommodityQuoteViewV1T value : values) {
      if (value == null || value.getCommodityKey() == null) {
        throw envelopeFailure(label + " quote is incomplete");
      }
      String source = requireTypedText(value.getCommodityKey().getSourceModId(), "sourceModId");
      String commodity = requireTypedText(value.getCommodityKey().getCommodityId(), "commodityId");
      int order =
          previousSource == null
              ? 1
              : previousSource.equals(source)
                  ? previousCommodity.compareTo(commodity)
                  : previousSource.compareTo(source);
      if (previousSource != null && order >= 0) {
        throw envelopeFailure(label + " quotes must be strictly sorted and unique");
      }
      previousSource = source;
      previousCommodity = commodity;
      long gameDay = requireTypedNonNegative(value.getGameDay(), "gameDay");
      long tick = requireTypedNonNegative(value.getTick(), "tick");
      Long bid = value.getHasBidRaw() ? Long.valueOf(value.getBidRaw()) : null;
      Long ask = value.getHasAskRaw() ? Long.valueOf(value.getAskRaw()) : null;
      if ((bid != null && bid.longValue() <= 0L) || (ask != null && ask.longValue() <= 0L)) {
        throw envelopeFailure(label + " quote bid/ask must be positive");
      }
      if (bid == null && ask == null) {
        throw envelopeFailure(label + " quote must carry bid or ask");
      }
      long expectedMid =
          bid != null && ask != null
              ? Math.floorDiv(Math.addExact(bid.longValue(), ask.longValue()) + 1L, 2L)
              : bid != null ? bid.longValue() : ask.longValue();
      if (value.getMidRaw() <= 0L || value.getMidRaw() != expectedMid) {
        throw envelopeFailure(label + " quote midpoint differs from bid/ask");
      }
      long marketCount = value.getMarketCount();
      if (marketCount <= 0L || marketCount > Integer.MAX_VALUE) {
        throw envelopeFailure(label + " quote market count is invalid");
      }
      output.add(
          new CommodityQuoteViewV1(
              source,
              commodity,
              gameDay,
              tick,
              bid,
              ask,
              value.getMidRaw(),
              requireTypedNonNegative(value.getSupplyUnits(), "supplyUnits"),
              requireTypedNonNegative(value.getDemandUnits(), "demandUnits"),
              (int) marketCount,
              requireTypedSha256(value.getSourceHash(), "sourceHash")));
    }
    return Collections.unmodifiableList(output);
  }

  static List<CommodityDailyBarViewV1> typedCommodityDailyBars(
      sxb.protocol.SxbQuoteHistorySeriesV1T[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " history is missing");
    }
    List<CommodityDailyBarViewV1> output = new ArrayList<CommodityDailyBarViewV1>();
    long previousDay = -1L;
    for (sxb.protocol.SxbQuoteHistorySeriesV1T series : values) {
      if (series == null || series.getBars() == null) {
        throw envelopeFailure(label + " history series is incomplete");
      }
      requireTypedText(series.getInstrumentId(), "history instrumentId");
      for (sxb.protocol.SxbQuoteDailyBarViewV1T value : series.getBars()) {
        if (value == null) {
          throw envelopeFailure(label + " daily bar is missing");
        }
        long day = requireTypedNonNegative(value.getGameDay(), "gameDay");
        if (previousDay >= 0L && day <= previousDay) {
          throw envelopeFailure(label + " daily bars must be strictly ordered");
        }
        previousDay = day;
        long open = value.getOpenRaw();
        long high = value.getHighRaw();
        long low = value.getLowRaw();
        long close = value.getCloseRaw();
        long firstTick = requireTypedNonNegative(value.getFirstTick(), "firstTick");
        long lastTick = requireTypedNonNegative(value.getLastTick(), "lastTick");
        long observationCount = value.getObservationCount();
        if (open <= 0L
            || high <= 0L
            || low <= 0L
            || close <= 0L
            || high < open
            || high < close
            || low > open
            || low > close
            || high < low
            || firstTick > lastTick
            || observationCount <= 0L
            || observationCount > Integer.MAX_VALUE) {
          throw envelopeFailure(label + " daily bar is inconsistent");
        }
        if (output.size() >= 8_192) {
          throw envelopeFailure(label + " daily bar count exceeds 8192");
        }
        output.add(
            new CommodityDailyBarViewV1(
                day, open, high, low, close, firstTick, lastTick, (int) observationCount));
      }
    }
    return Collections.unmodifiableList(output);
  }

  static List<CommodityContractViewV1> typedCommodityContracts(
      sxb.protocol.SxbCommodityContractViewV1T[] values) {
    if (values == null) {
      throw envelopeFailure("commodity contracts are missing");
    }
    List<CommodityContractViewV1> output = new ArrayList<CommodityContractViewV1>(values.length);
    String previousSource = null;
    String previousCommodity = null;
    Set<String> seriesIds = new LinkedHashSet<String>();
    Set<String> instruments = new LinkedHashSet<String>();
    for (sxb.protocol.SxbCommodityContractViewV1T value : values) {
      if (value == null || value.getCommodityKey() == null) {
        throw envelopeFailure("commodity contract is incomplete");
      }
      String source = requireTypedText(value.getCommodityKey().getSourceModId(), "sourceModId");
      String commodity = requireTypedText(value.getCommodityKey().getCommodityId(), "commodityId");
      int order =
          previousSource == null
              ? 1
              : previousSource.equals(source)
                  ? previousCommodity.compareTo(commodity)
                  : previousSource.compareTo(source);
      if (previousSource != null && order >= 0) {
        throw envelopeFailure("commodity contracts must be sorted by unique commodity key");
      }
      previousSource = source;
      previousCommodity = commodity;
      String seriesId = requireTypedText(value.getSeriesId(), "seriesId");
      String instrumentId =
          requireTypedText(value.getContractInstrumentId(), "contractInstrumentId");
      if (!seriesIds.add(seriesId) || !instruments.add(instrumentId)) {
        throw envelopeFailure("commodity contracts contain duplicate identity");
      }
      long lastTrade = requireTypedNonNegative(value.getLastTradeGameDay(), "lastTradeGameDay");
      long expiry = requireTypedNonNegative(value.getExpiryGameDay(), "expiryGameDay");
      if (lastTrade >= expiry || value.getMultiplierUnits() <= 0L) {
        throw envelopeFailure("commodity contract dates or multiplier are invalid");
      }
      output.add(
          new CommodityContractViewV1(
              source,
              commodity,
              seriesId,
              instrumentId,
              lastTrade,
              expiry,
              Quantity.ofUnits(value.getMultiplierUnits()),
              requireTypedText(value.getMarginPolicyId(), "marginPolicyId")));
    }
    return Collections.unmodifiableList(output);
  }

  static List<ProductIndexLevelViewV1> typedProductIndexLevels(
      sxb.protocol.SxbProductIndexLevelViewV1T[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " indices are missing");
    }
    List<ProductIndexLevelViewV1> output = new ArrayList<ProductIndexLevelViewV1>(values.length);
    String previousId = null;
    for (sxb.protocol.SxbProductIndexLevelViewV1T value : values) {
      if (value == null) {
        throw envelopeFailure(label + " index level is missing");
      }
      String indexId = requireTypedText(value.getIndexId(), "indexId");
      if (previousId != null && previousId.compareTo(indexId) >= 0) {
        throw envelopeFailure(label + " indices must be sorted and unique");
      }
      previousId = indexId;
      String kind = requireTypedText(value.getKind(), "kind");
      String definitionHash = requireTypedSha256(value.getDefinitionHash(), "definitionHash");
      String status = requireTypedText(value.getStatus(), "status");
      Long level = value.getHasLevelRaw() ? Long.valueOf(value.getLevelRaw()) : null;
      List<String> missing = typedStringList(value.getMissingComponentIds(), "missingComponentIds");
      String previousMissing = null;
      for (String component : missing) {
        if (previousMissing != null && previousMissing.compareTo(component) >= 0) {
          throw envelopeFailure(label + " missing components must be sorted and unique");
        }
        previousMissing = component;
      }
      if ((status.equals("AVAILABLE")
              && (level == null || level.longValue() <= 0L || !missing.isEmpty()))
          || (status.equals("UNAVAILABLE") && (level != null || missing.isEmpty()))
          || (!status.equals("AVAILABLE") && !status.equals("UNAVAILABLE"))) {
        throw envelopeFailure(label + " index level/status is inconsistent");
      }
      output.add(
          new ProductIndexLevelViewV1(indexId, kind, definitionHash, status, level, missing));
    }
    return Collections.unmodifiableList(output);
  }

  static void setNullableLong(
      OptionalLong value,
      java.util.function.Consumer<Boolean> hasSetter,
      java.util.function.Consumer<Boolean> nullSetter,
      java.util.function.LongConsumer valueSetter) {
    Objects.requireNonNull(value, "optionalLong");
    hasSetter.accept(Boolean.TRUE);
    nullSetter.accept(Boolean.valueOf(!value.isPresent()));
    if (value.isPresent()) {
      valueSetter.accept(value.getAsLong());
    }
  }

  static List<String> typedStringList(String[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " is missing");
    }
    List<String> output = new ArrayList<String>(values.length);
    for (String value : values) {
      output.add(requireTypedText(value, label));
    }
    return output;
  }

  static long requireTypedNonNegative(long value, String label) {
    if (value < 0L) {
      throw envelopeFailure(label + " must be non-negative");
    }
    return value;
  }

  static String requireTypedSha256(String value, String label) {
    String checked = requireTypedText(value, label);
    if (!checked.matches("[0-9a-f]{64}")) {
      throw envelopeFailure(label + " must be a lower-case SHA-256 digest");
    }
    return checked;
  }

  static String requireTypedText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw envelopeFailure(label + " is missing");
    }
    return value;
  }

  static void validateFullOrderReadView(
      OrderReadViewV1 readView, ObservationV1 responseObservation) {
    OrderV2 order = readView.order();
    List<OrderEventV1> events = readView.events();
    if (!order.generationId().equals(responseObservation.generation)) {
      throw envelopeFailure("order generation differs from the response observation");
    }
    if (order.version() > 0L) {
      if (events.isEmpty()) {
        throw envelopeFailure("order version requires a non-empty event history");
      }
      long expectedSequence = 1L;
      OrderStatus previousStatus = null;
      for (OrderEventV1 event : events) {
        if (event.eventSequence() != expectedSequence) {
          throw envelopeFailure("order event sequence has a gap");
        }
        if (expectedSequence == 1L) {
          if (event.fromStatus().isPresent()) {
            throw envelopeFailure("first order event must not have a source status");
          }
        } else if (!event.fromStatus().equals(Optional.ofNullable(previousStatus))) {
          throw envelopeFailure("order event status chain is discontinuous");
        }
        previousStatus = event.toStatus();
        expectedSequence++;
      }
      if (previousStatus != order.status()) {
        throw envelopeFailure("last order event does not match order status");
      }
    }
    if (!order.reservationId().isPresent()) {
      if (readView.reservation().isPresent()) {
        throw envelopeFailure("order has a reservation without its identity");
      }
      return;
    }
    ReservationV1 reservation =
        readView.reservation().orElseThrow(() -> envelopeFailure("order reservation is missing"));
    if (!order.reservationId().get().equals(reservation.reservationId())
        || !order.accountId().equals(reservation.accountId())
        || !order.instrumentId().equals(reservation.instrumentId())
        || !order.generationId().equals(reservation.generationId())
        || !reservation.generationId().equals(responseObservation.generation)
        || (order.side() == OrderSide.BUY
            ? reservation.kind() != ReservationKind.OPEN_CASH_BUY
                && reservation.kind() != ReservationKind.OPEN_MARGIN_LONG
                && reservation.kind() != ReservationKind.CLOSE_SHORT
            : reservation.kind() != ReservationKind.CLOSE_LONG
                && reservation.kind() != ReservationKind.OPEN_SHORT)
        || reservation.state() != reservationStateFor(order.status())) {
      throw envelopeFailure("order reservation does not close with the order");
    }
  }

  static ReservationState reservationStateFor(OrderStatus status) {
    switch (status) {
      case PENDING_TRIGGER:
      case ACTIVE:
      case PARTIALLY_FILLED:
      case PENDING_PROTECTION:
      case SUSPENDED:
        return ReservationState.HELD;
      case COMPLETED:
        return ReservationState.CONSUMED;
      case CANCELLED:
      case PARTIALLY_FILLED_CANCELLED:
      case EXPIRED:
        return ReservationState.RELEASED;
      case REJECTED:
      default:
        throw envelopeFailure("terminal order status cannot carry a reservation");
    }
  }

  static void requireSubmittedOrder(OrderV2 order, OrderSubmissionCommandV1 command) {
    if (command == null
        || !order.accountId().equals(command.accountId())
        || !order.instrumentId().equals(command.instrumentId())
        || order.orderType() != command.orderType()
        || order.side() != command.side()
        || !order.requestedQuantity().equals(command.requestedQuantity())
        || !Objects.equals(order.limitPrice().orElse(null), command.limitPrice().orElse(null))
        || !Objects.equals(order.triggerPrice().orElse(null), command.triggerPrice().orElse(null))
        || !Objects.equals(order.protectionBps().orElse(null), command.protectionBps().orElse(null))
        || order.timeInForce() != command.timeInForce()
        || !order.generationId().equals(command.generationId())
        || !order.idempotencyKey().equals(command.idempotencyKey())
        || order.createdMoment() != command.createdMoment()) {
      throw envelopeFailure("submitted order does not match its command");
    }
  }

  static void requireCancelledOrder(OrderV2 order, OrderCancelCommandV1 command) {
    if (command == null
        || !order.accountId().equals(command.accountId())
        || !order.orderId().equals(command.orderId())
        || !order.generationId().equals(command.generationId())
        || (command.expectedVersion() == Long.MAX_VALUE
            || order.version() != command.expectedVersion() + 1L)
        || !cancelledTargetSatisfied(command.targetStatus(), order.status())) {
      throw envelopeFailure("cancelled order does not match its command");
    }
  }

  static boolean cancelledTargetSatisfied(OrderStatus targetStatus, OrderStatus actualStatus) {
    return targetStatus == OrderStatus.CANCELLED
        ? actualStatus == OrderStatus.CANCELLED
            || actualStatus == OrderStatus.PARTIALLY_FILLED_CANCELLED
        : targetStatus == OrderStatus.EXPIRED && actualStatus == OrderStatus.EXPIRED;
  }

  static CashTradingObservationV1 coreObservation(ObservationV1 observation) {
    return new CashTradingObservationV1(
        observation.generation(),
        observation.sequence(),
        observation.dayId(),
        observation.tick(),
        observation.ledgerTick(),
        observation.stateHash());
  }

  static List<StockBorrowPoolViewV1> typedBorrowPools(
      sxb.protocol.SxbBorrowStockBorrowPoolViewV1T[] encodedPools,
      String accountFilter,
      String instrumentFilter) {
    if (encodedPools == null || encodedPools.length > 1_024) {
      throw envelopeFailure("borrow-pool result exceeds the pool limit");
    }
    List<StockBorrowPoolViewV1> pools = new ArrayList<StockBorrowPoolViewV1>();
    Set<String> poolIds = new LinkedHashSet<String>();
    Set<String> instruments = new LinkedHashSet<String>();
    String previousPoolId = null;
    long visibleContracts = 0L;
    for (sxb.protocol.SxbBorrowStockBorrowPoolViewV1T encodedPool : encodedPools) {
      if (encodedPool == null) {
        throw envelopeFailure("borrow pool is missing");
      }
      StockBorrowPoolViewV1 pool = typedBorrowPool(encodedPool);
      if (!poolIds.add(pool.poolId())
          || !instruments.add(pool.instrumentId())
          || (previousPoolId != null && previousPoolId.compareTo(pool.poolId()) >= 0)
          || (instrumentFilter != null && !instrumentFilter.equals(pool.instrumentId()))) {
        throw envelopeFailure("borrow pools are duplicated, unsorted or outside the filter");
      }
      if (accountFilter != null) {
        for (StockBorrowContractViewV1 contract : pool.contracts()) {
          if (!accountFilter.equals(contract.accountId())) {
            throw envelopeFailure("borrow contract is outside the account filter");
          }
        }
      }
      previousPoolId = pool.poolId();
      pools.add(pool);
      try {
        visibleContracts = Math.addExact(visibleContracts, pool.visibleContractCount());
      } catch (ArithmeticException exception) {
        throw envelopeFailure("borrow-pool contract count overflows long", exception);
      }
      if (visibleContracts > 4_096L) {
        throw envelopeFailure("borrow-pool result exceeds the contract limit");
      }
    }
    return pools;
  }

  static StockBorrowPoolViewV1 typedBorrowPool(sxb.protocol.SxbBorrowStockBorrowPoolViewV1T value) {
    sxb.protocol.SxbBorrowStockBorrowContractViewV1T[] encodedContracts = value.getContracts();
    if (encodedContracts == null) {
      throw envelopeFailure("borrow pool contracts are missing");
    }
    List<StockBorrowContractViewV1> contracts =
        new ArrayList<StockBorrowContractViewV1>(encodedContracts.length);
    String previousBorrowId = null;
    for (sxb.protocol.SxbBorrowStockBorrowContractViewV1T encoded : encodedContracts) {
      if (encoded == null) {
        throw envelopeFailure("borrow contract is missing");
      }
      StockBorrowContractViewV1 contract = typedBorrowContract(encoded);
      if (previousBorrowId != null && previousBorrowId.compareTo(contract.borrowId()) >= 0) {
        throw envelopeFailure("borrow contracts are duplicated or unsorted");
      }
      previousBorrowId = contract.borrowId();
      contracts.add(contract);
    }
    try {
      return new StockBorrowPoolViewV1(
          requireTypedText(value.getPoolId(), "poolId"),
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          requireTypedNonNegative(value.getDailyFeeRateBps(), "dailyFeeRateBps"),
          value.getTotalSupplyUnits(),
          requireTypedNonNegative(
              value.getUnencumberedQuantityUnits(), "unencumberedQuantityUnits"),
          requireTypedNonNegative(value.getReservedQuantityUnits(), "reservedQuantityUnits"),
          requireTypedNonNegative(value.getBorrowedQuantityUnits(), "borrowedQuantityUnits"),
          requireTypedNonNegative(value.getReservationCount(), "reservationCount"),
          requireTypedNonNegative(value.getReleasedRequestCount(), "releasedRequestCount"),
          requireTypedNonNegative(value.getCommittedRequestCount(), "committedRequestCount"),
          requireTypedNonNegative(value.getVisibleContractCount(), "visibleContractCount"),
          requireTypedNonNegative(value.getReleaseRecordCount(), "releaseRecordCount"),
          requireTypedSha256(value.getPoolStateHash(), "poolStateHash"),
          contracts);
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("borrow pool payload is invalid", exception);
    }
  }

  static StockBorrowContractViewV1 typedBorrowContract(
      sxb.protocol.SxbBorrowStockBorrowContractViewV1T value) {
    StockBorrowContractStatusV1 status;
    try {
      status =
          StockBorrowContractStatusV1.valueOf(
              requireTypedText(value.getStatus(), "borrow contract status"));
    } catch (IllegalArgumentException exception) {
      throw envelopeFailure("borrow contract status is unsupported", exception);
    }
    return new StockBorrowContractViewV1(
        requireTypedText(value.getBorrowId(), "borrowId"),
        requireTypedText(value.getAccountId(), "accountId"),
        requireTypedText(value.getInstrumentId(), "instrumentId"),
        requireTypedText(value.getLenderPoolId(), "lenderPoolId"),
        value.getOriginalQuantityUnits(),
        requireTypedNonNegative(value.getRemainingQuantityUnits(), "remainingQuantityUnits"),
        requireTypedNonNegative(value.getDailyFeeRateBps(), "dailyFeeRateBps"),
        requireTypedNonNegative(value.getOpenedTick(), "openedTick"),
        requireTypedNonNegative(value.getRecallEligibleTick(), "recallEligibleTick"),
        status,
        value.getHasRecallTick() ? Long.valueOf(value.getRecallTick()) : null,
        value.getHasBuyInDeadlineTick() ? Long.valueOf(value.getBuyInDeadlineTick()) : null,
        value.getHasBuyInTick() ? Long.valueOf(value.getBuyInTick()) : null,
        value.getBuyInEvidenceHash(),
        requireTypedNonNegative(value.getTotalAccruedFeeMinorUnits(), "totalAccruedFeeMinorUnits"),
        value.getHasLastAccrualDay() ? Long.valueOf(value.getLastAccrualDay()) : null,
        value.getHasLastCloseTick() ? Long.valueOf(value.getLastCloseTick()) : null,
        requireTypedNonNegative(value.getAccrualCount(), "accrualCount"),
        requireTypedNonNegative(value.getCloseRecordCount(), "closeRecordCount"));
  }

  static sxb.protocol.SxbHandleSubmissionCommandDtoV1T typedSubmissionCommand(
      OrderSubmissionCommandV1 command) {
    sxb.protocol.SxbHandleSubmissionCommandDtoV1T output =
        new sxb.protocol.SxbHandleSubmissionCommandDtoV1T();
    output.setAccountId(command.accountId());
    output.setInstrumentId(command.instrumentId());
    output.setOrderType(command.orderType().name());
    output.setSide(command.side().name());
    output.setRequestedQuantityUnits(command.requestedQuantity().units());
    output.setHasLimitPriceRaw(true);
    output.setLimitPriceRawIsNull(!command.limitPrice().isPresent());
    if (command.limitPrice().isPresent()) {
      output.setLimitPriceRaw(command.limitPrice().get().raw());
    }
    output.setHasTriggerPriceRaw(true);
    output.setTriggerPriceRawIsNull(!command.triggerPrice().isPresent());
    if (command.triggerPrice().isPresent()) {
      output.setTriggerPriceRaw(command.triggerPrice().get().raw());
    }
    output.setHasProtectionBps(true);
    output.setProtectionBpsIsNull(!command.protectionBps().isPresent());
    if (command.protectionBps().isPresent()) {
      output.setProtectionBps(command.protectionBps().get().minorUnits());
    }
    output.setTimeInForce(command.timeInForce().name());
    output.setIdempotencyKey(command.idempotencyKey());
    output.setCreatedMoment(command.createdMoment());
    output.setGlobalSequenceNo(command.globalSequenceNo());
    output.setMarginLeverageHalfUnits(command.marginLeverage().halfUnits());
    output.setFillPolicy(command.fillPolicy().name());
    if (command.advancedSpec().isPresent()) {
      sxb.protocol.SxbHandleAdvancedOrderSpecDtoV1T advanced =
          new sxb.protocol.SxbHandleAdvancedOrderSpecDtoV1T();
      org.sectorbourse.contracts.order.AdvancedOrderSpecV1 source = command.advancedSpec().get();
      advanced.setKind(source.kind() == null ? null : source.kind().name());
      advanced.setHasExpiresAtMoment(source.expiresAtMoment() != null);
      if (source.expiresAtMoment() != null) {
        advanced.setExpiresAtMoment(source.expiresAtMoment().longValue());
      }
      advanced.setOcoGroupId(source.ocoGroupId());
      if (source.trailing() != null) {
        sxb.protocol.SxbHandleTrailingStopParametersDtoV1T trailing =
            new sxb.protocol.SxbHandleTrailingStopParametersDtoV1T();
        trailing.setActivationPriceRaw(source.trailing().activationPrice().raw());
        trailing.setTrailingDistanceBps(source.trailing().trailingDistanceBps().minorUnits());
        trailing.setMinimumStepBps(source.trailing().minimumStepBps().minorUnits());
        advanced.setTrailing(trailing);
      }
      output.setAdvancedSpec(advanced);
    }
    return output;
  }

  static sxb.protocol.SxbHandleCancelCommandDtoV1T typedCancelCommand(
      OrderCancelCommandV1 command) {
    sxb.protocol.SxbHandleCancelCommandDtoV1T output =
        new sxb.protocol.SxbHandleCancelCommandDtoV1T();
    output.setAccountId(command.accountId());
    output.setOrderId(command.orderId());
    output.setExpectedVersion(command.expectedVersion());
    output.setTargetStatus(command.targetStatus().name());
    output.setReasonCode(command.reasonCode().name());
    output.setTick(command.tick());
    output.setIdempotencyKey(command.idempotencyKey());
    output.setGlobalSequenceNo(command.globalSequenceNo());
    return output;
  }

  static ReservationV1 typedReservation(sxb.protocol.SxbHandleReservationViewV1T value) {
    if (value == null) {
      throw envelopeFailure("reservation is missing");
    }
    try {
      return ReservationV1.fromAuthoritativeFields(
          requireTypedText(value.getReservationId(), "reservationId"),
          requireTypedText(value.getAccountId(), "accountId"),
          new GenerationId(requireTypedText(value.getGenerationId(), "generationId")),
          requireTypedText(value.getOrderId(), "orderId"),
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          ReservationKind.valueOf(requireTypedText(value.getKind(), "reservation kind")),
          positiveQuantity(
              requireTypedNonNegative(value.getReservedQuantityUnits(), "reservedQuantityUnits")),
          positivePrice(value.getReferencePriceRaw()),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getMarginAmountMinorUnits(), "marginAmountMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getFeeBufferMinorUnits(), "feeBufferMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getImpactBufferMinorUnits(), "impactBufferMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(value.getCashBufferMinorUnits(), "cashBufferMinorUnits")),
          MarginLeverageV1.ofHalfUnits(Math.toIntExact(value.getMarginLeverageHalfUnits())),
          requireTypedText(value.getRiskPolicyId(), "riskPolicyId"),
          requireTypedSha256(value.getRiskPolicyHash(), "riskPolicyHash"),
          value.getReservationVersion(),
          requireTypedNonNegative(value.getCreatedMoment(), "createdMoment"),
          ReservationState.valueOf(requireTypedText(value.getState(), "reservation state")),
          requireTypedNonNegative(
              value.getMarginCapacityAmountMinorUnits(), "marginCapacityAmountMinorUnits"),
          requireTypedNonNegative(
              value.getTotalCashReservationMinorUnits(), "totalCashReservationMinorUnits"));
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed reservation is invalid", failure);
    }
  }

  static OrderV2 typedOrder(sxb.protocol.SxbHandleOrderViewV1T value) {
    if (value == null) {
      throw envelopeFailure("committed order is missing");
    }
    try {
      return new OrderV2(
          requireTypedText(value.getAccountId(), "accountId"),
          new GenerationId(requireTypedText(value.getGenerationId(), "generationId")),
          requireTypedText(value.getOrderId(), "orderId"),
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          OrderType.valueOf(requireTypedText(value.getOrderType(), "order type")),
          OrderSide.valueOf(requireTypedText(value.getSide(), "order side")),
          positiveQuantity(
              requireTypedNonNegative(value.getRequestedQuantityUnits(), "requestedQuantityUnits")),
          nonNegativeQuantity(
              requireTypedNonNegative(value.getRemainingQuantityUnits(), "remainingQuantityUnits")),
          value.getHasLimitPriceRaw() ? Price.ofRaw(value.getLimitPriceRaw()) : null,
          value.getHasTriggerPriceRaw() ? Price.ofRaw(value.getTriggerPriceRaw()) : null,
          value.getHasProtectionBps() ? RateBps.ofMinorUnits(value.getProtectionBps()) : null,
          TimeInForce.valueOf(requireTypedText(value.getTimeInForce(), "timeInForce")),
          OrderStatus.valueOf(requireTypedText(value.getStatus(), "order status")),
          value.getReservationId(),
          OrderFillPolicy.valueOf(requireTypedText(value.getFillPolicy(), "fill policy")),
          value.getVersion(),
          requireTypedText(value.getIdempotencyKey(), "idempotencyKey"),
          requireTypedNonNegative(value.getCreatedMoment(), "createdMoment"),
          requireTypedNonNegative(value.getSequenceNo(), "sequenceNo"),
          requireTypedNonNegative(value.getGlobalSequenceNo(), "globalSequenceNo"),
          typedReason(value.getReasonCode()));
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed committed order is invalid", failure);
    }
  }

  static OrderEventV1 typedOrderEvent(
      sxb.protocol.SxbHandleOrderEventViewV1T value, String orderId) {
    if (value == null) {
      throw envelopeFailure("order event is missing");
    }
    try {
      return new OrderEventV1(
          requireTypedText(value.getEventId(), "eventId"),
          orderId,
          value.getOrderSequence(),
          value.getFromStatus() == null
              ? null
              : OrderStatus.valueOf(requireTypedText(value.getFromStatus(), "fromStatus")),
          OrderStatus.valueOf(requireTypedText(value.getToStatus(), "toStatus")),
          requireTypedNonNegative(value.getTick(), "tick"),
          value.getAttemptId(),
          Money.ofMinorUnits(value.getReservationDeltaMinorUnits()),
          value.getTradeId(),
          typedReason(value.getReasonCode()),
          requireTypedText(value.getCorrelationId(), "correlationId"),
          value.getSnapshotHash());
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed order event is invalid", failure);
    }
  }

  static OrderReasonCode typedReason(String value) {
    if (value == null) {
      return null;
    }
    try {
      return OrderReasonCode.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("typed order reason code is unsupported", failure);
    }
  }

  static MarginLongPreviewV1 typedMarginLongPreview(sxb.protocol.SxbMarginLongPreviewV1T value) {
    if (value == null) {
      return null;
    }
    try {
      return new MarginLongPreviewV1(
          MarginLeverageV1.ofHalfUnits(Math.toIntExact(value.getLeverageHalfUnits())),
          Money.ofMinorUnits(
              requireTypedNonNegative(
                  value.getEstimatedInitialMarginMinorUnits(), "estimatedInitialMarginMinorUnits")),
          Money.ofMinorUnits(
              requireTypedNonNegative(
                  value.getEstimatedMaintenanceMarginMinorUnits(),
                  "estimatedMaintenanceMarginMinorUnits")),
          nonNegativeQuantity(value.getMaxBuyQuantityUnits()),
          value.getHasEstimatedLiquidationPriceRaw()
              ? Price.ofRaw(value.getEstimatedLiquidationPriceRaw())
              : null);
    } catch (LiveRuntimeClientException failure) {
      throw failure;
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed margin-long preview is invalid", failure);
    }
  }

  static OrderPreviewResultV1 typedPreview(
      sxb.protocol.SxbOrderPreviewResultV1T result,
      OrderSubmissionCommandV1 command,
      ObservationV1 responseObservation,
      ReservationKind expectedReservationKind) {
    if (result == null || result.getReservation() == null) {
      throw envelopeFailure("typed preview payload is incomplete");
    }
    String orderId = requireTypedText(result.getOrderId(), "orderId");
    String accountId = requireTypedText(result.getAccountId(), "accountId");
    String instrumentId = requireTypedText(result.getInstrumentId(), "instrumentId");
    OrderSide side = OrderSide.valueOf(requireTypedText(result.getSide(), "side"));
    OrderType orderType = OrderType.valueOf(requireTypedText(result.getOrderType(), "orderType"));
    Quantity quantity = positiveQuantity(result.getRequestedQuantityUnits());
    Price limitPrice = result.getHasLimitPriceRaw() ? Price.ofRaw(result.getLimitPriceRaw()) : null;
    Price referencePrice = positivePrice(result.getReferencePriceRaw());
    Price expectedFillPrice = positivePrice(result.getExpectedFillPriceRaw());
    Price bidPrice = positivePrice(result.getBidPriceRaw());
    Price askPrice = positivePrice(result.getAskPriceRaw());
    long estimatedImpactBpsMinorUnits =
        requireTypedNonNegative(
            result.getEstimatedImpactBpsMinorUnits(), "estimatedImpactBpsMinorUnits");
    Price worstFillPrice = positivePrice(result.getWorstFillPriceRaw());
    ReservationV1 reservation = typedReservation(result.getReservation());
    MarginLongPreviewV1 marginLong = typedMarginLongPreview(result.getMarginLong());
    if (!accountId.equals(command.accountId())
        || !instrumentId.equals(command.instrumentId())
        || side != command.side()
        || orderType != command.orderType()
        || !quantity.equals(command.requestedQuantity())
        || !Objects.equals(limitPrice, command.limitPrice().orElse(null))
        || !reservation.orderId().equals(orderId)
        || !reservation.accountId().equals(accountId)
        || !reservation.instrumentId().equals(instrumentId)
        || !reservation.generationId().equals(command.generationId())
        || reservation.kind()
            != (side == OrderSide.BUY ? expectedReservationKind : ReservationKind.CLOSE_LONG)
        || !reservation.reservedQuantity().equals(quantity)
        || reservation.state() != ReservationState.HELD
        || !reservation
            .marginLeverage()
            .equals(
                expectedReservationKind == ReservationKind.OPEN_MARGIN_LONG
                    ? command.marginLeverage()
                    : MarginLeverageV1.cash())
        || (expectedReservationKind == ReservationKind.OPEN_MARGIN_LONG) != (marginLong != null)
        || (marginLong != null
            && (!marginLong.leverage().equals(command.marginLeverage())
                || !marginLong.estimatedInitialMargin().equals(reservation.marginCapacityAmount())))
        || reservation.totalCashReservation().minorUnits() != result.getReservedCashMinorUnits()) {
      throw envelopeFailure("typed preview reservation does not match its command");
    }
    return new OrderPreviewResultV1(
        responseObservation,
        orderId,
        accountId,
        instrumentId,
        side,
        orderType,
        quantity,
        limitPrice,
        referencePrice,
        expectedFillPrice,
        bidPrice,
        askPrice,
        estimatedImpactBpsMinorUnits,
        worstFillPrice,
        requireTypedNonNegative(
            result.getEstimatedNotionalMinorUnits(), "estimatedNotionalMinorUnits"),
        requireTypedNonNegative(result.getEstimatedFeeMinorUnits(), "estimatedFeeMinorUnits"),
        result.getReservedCashMinorUnits(),
        result.getLimitSatisfied(),
        reservation,
        marginLong);
  }

  static StockShortPreviewV1 typedShortPreview(
      sxb.protocol.SxbOp021PreviewOpenShortResultV1T result,
      OrderSubmissionCommandV1 command,
      ObservationV1 responseObservation) {
    if (result == null) {
      throw envelopeFailure("typed short preview payload is missing");
    }
    String generation = requireTypedText(result.getGenerationId(), "generationId");
    String accountId = requireTypedText(result.getAccountId(), "accountId");
    String instrumentId = requireTypedText(result.getInstrumentId(), "instrumentId");
    long dayId = requireTypedNonNegative(result.getDayId(), "dayId");
    long tick = requireTypedNonNegative(result.getTick(), "tick");
    OrderType orderType = OrderType.valueOf(requireTypedText(result.getOrderType(), "orderType"));
    long quantity = result.getRequestedQuantityUnits();
    Long limitPrice = result.getHasLimitPriceRaw() ? Long.valueOf(result.getLimitPriceRaw()) : null;
    if (!generation.equals(responseObservation.generation.value())
        || !generation.equals(command.generationId().value())
        || !accountId.equals(command.accountId())
        || !instrumentId.equals(command.instrumentId())
        || orderType != command.orderType()
        || dayId != responseObservation.dayId
        || tick != responseObservation.tick
        || quantity != command.requestedQuantity().units()
        || !Objects.equals(
            limitPrice,
            command.limitPrice().isPresent()
                ? Long.valueOf(command.limitPrice().get().raw())
                : null)) {
      throw envelopeFailure("short preview does not match its command or observation");
    }
    String poolId = result.getBorrowPoolId();
    String poolHash = result.getBorrowPoolStateHash();
    Long rate =
        result.getHasBorrowDailyFeeRateBps()
            ? Long.valueOf(result.getBorrowDailyFeeRateBps())
            : null;
    if ((poolId == null) != (poolHash == null) || (poolId == null) != (rate == null)) {
      throw envelopeFailure("short preview borrow fields disagree");
    }
    return new StockShortPreviewV1(
        requireTypedText(result.getOrderId(), "orderId"),
        accountId,
        instrumentId,
        generation,
        dayId,
        tick,
        orderType,
        quantity,
        limitPrice,
        result.getReferencePriceRaw(),
        result.getExpectedFillPriceRaw(),
        result.getLimitSatisfied(),
        requireTypedNonNegative(result.getGrossProceedsMinorUnits(), "grossProceedsMinorUnits"),
        requireTypedNonNegative(
            result.getEstimatedOrderFeeMinorUnits(), "estimatedOrderFeeMinorUnits"),
        poolId,
        poolHash,
        rate,
        requireTypedNonNegative(
            result.getEstimatedDailyBorrowFeeMinorUnits(), "estimatedDailyBorrowFeeMinorUnits"),
        requireTypedNonNegative(result.getAvailableBorrowUnits(), "availableBorrowUnits"),
        requireTypedNonNegative(result.getCashFreeMinorUnits(), "cashFreeMinorUnits"),
        requireTypedNonNegative(
            result.getEstimatedInitialMarginMinorUnits(), "estimatedInitialMarginMinorUnits"),
        requireTypedNonNegative(
            result.getEstimatedMaintenanceMarginMinorUnits(),
            "estimatedMaintenanceMarginMinorUnits"),
        requireTypedText(result.getRiskPolicyId(), "riskPolicyId"),
        requireTypedSha256(result.getRiskPolicyHash(), "riskPolicyHash"),
        result.getRiskStatus(),
        result.getRiskReasonCode(),
        result.getCanOpen(),
        result.getReasonCode());
  }

  static OrderCommandResultV1 typedOrderResult(
      sxb.protocol.SxbOrderCommandResultV1T result, ObservationV1 responseObservation) {
    if (result == null) {
      throw envelopeFailure("typed order command result is missing");
    }
    OrderCommandStatusV1 commandStatus =
        OrderCommandStatusV1.valueOf(requireTypedText(result.getOrderStatus(), "orderStatus"));
    OrderReasonCode reason = typedReason(result.getReasonCode());
    if (commandStatus == OrderCommandStatusV1.REJECTED
        || commandStatus == OrderCommandStatusV1.RECOVERY_REQUIRED) {
      if (reason == null
          || result.getOrder() != null
          || result.getReservation() != null
          || (result.getEvents() != null && result.getEvents().length != 0)) {
        throw envelopeFailure("typed failed order result is not closed");
      }
      return new OrderCommandResultV1(responseObservation, commandStatus, reason, null, null);
    }
    if (result.getOrder() == null || result.getEvents() == null) {
      throw envelopeFailure("typed successful order result is incomplete");
    }
    OrderV2 order = typedOrder(result.getOrder());
    ReservationV1 reservation =
        result.getReservation() == null ? null : typedReservation(result.getReservation());
    List<OrderEventV1> events = new ArrayList<OrderEventV1>(result.getEvents().length);
    for (sxb.protocol.SxbHandleOrderEventViewV1T event : result.getEvents()) {
      events.add(typedOrderEvent(event, order.orderId()));
    }
    OrderReadViewV1 readView;
    try {
      readView = new OrderReadViewV1(order, reservation, events);
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed order read view is inconsistent", failure);
    }
    validateFullOrderReadView(readView, responseObservation);
    return new OrderCommandResultV1(responseObservation, commandStatus, reason, readView, null);
  }

  static ReadViewResultV1 typedReadView(
      sxb.protocol.SxbOp009ReadViewResultV1T result,
      ObservationV1 responseObservation,
      String accountId,
      String instrumentId,
      String orderId) {
    if (result == null
        || !accountId.equals(result.getAccountId())
        || !Objects.equals(instrumentId, result.getInstrumentId())
        || !Objects.equals(orderId, result.getOrderId())
        || result.getCash() == null
        || result.getPositions() == null
        || result.getOrders() == null
        || result.getRecentFills() == null
        || result.getRealizedPnl() == null) {
      throw envelopeFailure("typed read-view result does not match its request filters");
    }
    CashViewV1 cash = typedCashView(result.getCash());
    List<PositionViewV1> positions = new ArrayList<PositionViewV1>(result.getPositions().length);
    for (sxb.protocol.SxbReadViewPositionViewV1T value : result.getPositions()) {
      if (value == null) {
        throw envelopeFailure("read-view position is missing");
      }
      positions.add(
          new PositionViewV1(
              requireTypedText(value.getInstrumentId(), "instrumentId"),
              positiveQuantity(value.getQuantityUnits()),
              requireTypedNonNegative(value.getCostMinorUnits(), "costMinorUnits"),
              value.getLotCount()));
    }
    OrdersViewV1 orders = typedOrdersView(result.getOrders());
    List<FillSummaryV1> recentFills = new ArrayList<FillSummaryV1>(result.getRecentFills().length);
    for (sxb.protocol.SxbReadViewFillSummaryV1T value : result.getRecentFills()) {
      if (value == null) {
        throw envelopeFailure("read-view fill summary is missing");
      }
      recentFills.add(typedFillSummary(value));
    }
    RealizedPnlViewV1 realizedPnl = typedRealizedPnl(result.getRealizedPnl());
    return new ReadViewResultV1(
        responseObservation,
        accountId,
        instrumentId,
        orderId,
        cash,
        positions,
        orders,
        recentFills,
        realizedPnl);
  }

  static CashViewV1 typedCashView(sxb.protocol.SxbReadViewCashViewV1T value) {
    long free = requireTypedNonNegative(value.getFreeMinorUnits(), "freeMinorUnits");
    long reserved = requireTypedNonNegative(value.getReservedMinorUnits(), "reservedMinorUnits");
    long total = requireTypedNonNegative(value.getTotalMinorUnits(), "totalMinorUnits");
    long expected;
    try {
      expected = Math.addExact(free, reserved);
    } catch (ArithmeticException failure) {
      throw formatFailure("cash total overflows long", failure);
    }
    if (expected != total) {
      throw envelopeFailure("cash total differs from free plus reserved");
    }
    return new CashViewV1(
        free,
        reserved,
        total,
        requireTypedNonNegative(value.getLedgerVersion(), "ledgerVersion"),
        requireTypedText(value.getLedgerHash(), "ledgerHash"));
  }

  static OrdersViewV1 typedOrdersView(sxb.protocol.SxbReadViewOrdersViewV1T value) {
    if (value == null || value.getActive() == null || value.getTerminal() == null) {
      throw envelopeFailure("typed orders view is incomplete");
    }
    List<OrderSummaryV1> active = new ArrayList<OrderSummaryV1>(value.getActive().length);
    for (sxb.protocol.SxbReadViewOrderSummaryV1T order : value.getActive()) {
      if (order == null) {
        throw envelopeFailure("active order summary is missing");
      }
      OrderSummaryV1 parsed = typedOrderSummary(order);
      if (parsed.status().isTerminal()) {
        throw envelopeFailure("active order list contains a terminal order");
      }
      active.add(parsed);
    }
    List<OrderSummaryV1> terminal = new ArrayList<OrderSummaryV1>(value.getTerminal().length);
    for (sxb.protocol.SxbReadViewOrderSummaryV1T order : value.getTerminal()) {
      if (order == null) {
        throw envelopeFailure("terminal order summary is missing");
      }
      OrderSummaryV1 parsed = typedOrderSummary(order);
      if (!parsed.status().isTerminal()) {
        throw envelopeFailure("terminal order list contains an active order");
      }
      terminal.add(parsed);
    }
    return new OrdersViewV1(active, terminal);
  }

  static OrderSummaryV1 typedOrderSummary(sxb.protocol.SxbReadViewOrderSummaryV1T value) {
    OrderType orderType = OrderType.valueOf(requireTypedText(value.getOrderType(), "orderType"));
    Price limitPrice = value.getHasLimitPriceRaw() ? Price.ofRaw(value.getLimitPriceRaw()) : null;
    if ((orderType == OrderType.LIMIT) != (limitPrice != null)) {
      throw envelopeFailure("order summary limit presence does not match order type");
    }
    Quantity requested = positiveQuantity(value.getRequestedQuantityUnits());
    Quantity remaining = nonNegativeQuantity(value.getRemainingQuantityUnits());
    if (remaining.units() > requested.units()) {
      throw envelopeFailure("order summary remaining quantity exceeds requested");
    }
    return new OrderSummaryV1(
        requireTypedText(value.getOrderId(), "orderId"),
        requireTypedText(value.getInstrumentId(), "instrumentId"),
        OrderSide.valueOf(requireTypedText(value.getSide(), "side")),
        orderType,
        OrderStatus.valueOf(requireTypedText(value.getStatus(), "status")),
        requested,
        remaining,
        limitPrice,
        TimeInForce.valueOf(requireTypedText(value.getTimeInForce(), "timeInForce")),
        value.getVersion(),
        requireTypedNonNegative(value.getGlobalSequenceNo(), "globalSequenceNo"),
        typedReason(value.getReasonCode()));
  }

  static FillSummaryV1 typedFillSummary(sxb.protocol.SxbReadViewFillSummaryV1T value) {
    return new FillSummaryV1(
        requireTypedText(value.getFillId(), "fillId"),
        requireTypedText(value.getOrderId(), "orderId"),
        requireTypedText(value.getInstrumentId(), "instrumentId"),
        OrderSide.valueOf(requireTypedText(value.getSide(), "side")),
        requireTypedNonNegative(value.getGameDay(), "gameDay"),
        requireTypedNonNegative(value.getTransactionTick(), "transactionTick"),
        positiveQuantity(value.getQuantityUnits()),
        positivePrice(value.getFillPriceRaw()),
        Long.valueOf(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits")),
        Long.valueOf(value.getRealizedPnlMinorUnits()),
        FillPositionEffectV1.valueOf(
            requireTypedText(value.getPositionEffect(), "positionEffect")));
  }

  static RealizedPnlViewV1 typedRealizedPnl(sxb.protocol.SxbReadViewRealizedPnlViewV1T value) {
    boolean available = value.getAvailable();
    Long amount = value.getHasValueMinorUnits() ? Long.valueOf(value.getValueMinorUnits()) : null;
    String source = requireTypedText(value.getSource(), "source");
    String unavailableReason = value.getUnavailableReason();
    if (available != (amount != null) || available == (unavailableReason != null)) {
      throw envelopeFailure("realized PnL availability and payload disagree");
    }
    return new RealizedPnlViewV1(available, amount, source, unavailableReason);
  }

  static RiskReadResultV1 typedRiskRead(
      int envelopeStatus,
      sxb.protocol.SxbOp010ReadRiskResultV1T result,
      ObservationV1 responseObservation,
      String accountId,
      String riskPolicyId,
      boolean includeRiskAccountProjection,
      String borrowInstrumentId) {
    if (result == null) {
      throw envelopeFailure("typed risk result is missing");
    }
    RiskEvaluationStatusV1 evaluationStatus =
        RiskEvaluationStatusV1.valueOf(
            requireTypedText(result.getEvaluationStatus(), "evaluationStatus"));
    String responsePolicyId = requireTypedText(result.getRiskPolicyId(), "riskPolicyId");
    if (!riskPolicyId.equals(responsePolicyId)) {
      throw envelopeFailure("risk result policy id does not match the request");
    }
    String responsePolicyHash = requireTypedSha256(result.getRiskPolicyHash(), "riskPolicyHash");
    RiskStatusV1 riskStatus =
        result.getRiskStatus() == null
            ? null
            : RiskStatusV1.valueOf(requireTypedText(result.getRiskStatus(), "riskStatus"));
    RiskReasonCodeV1 reasonCode =
        result.getReasonCode() == null
            ? null
            : RiskReasonCodeV1.valueOf(requireTypedText(result.getReasonCode(), "reasonCode"));
    RiskSnapshotV1 snapshot =
        result.getSnapshot() == null ? null : typedRiskSnapshot(result.getSnapshot());
    RiskAccountProjectionRawV1 projection =
        includeRiskAccountProjection
            ? typedRiskAccountProjection(
                result.getRiskAccountProjection(), accountId, borrowInstrumentId, snapshot)
            : null;
    List<CircuitBreakerEvidenceV1> circuitBreakers =
        typedCircuitBreakers(result.getCircuitBreakers(), responseObservation);
    if ((envelopeStatus == sxb.protocol.LiveStatus.RISK_AVAILABLE)
        != (evaluationStatus == RiskEvaluationStatusV1.AVAILABLE)) {
      throw envelopeFailure("risk envelope status and evaluation status disagree");
    }
    if (evaluationStatus == RiskEvaluationStatusV1.AVAILABLE) {
      if (riskStatus == null || reasonCode != null || snapshot == null) {
        throw envelopeFailure("available risk result payload is inconsistent");
      }
      if (riskStatus == RiskStatusV1.NO_EXPOSURE
          && (!snapshot.positions().isEmpty() || snapshot.marginRatioPpm() != null)) {
        throw envelopeFailure("no-exposure risk snapshot contains exposure");
      }
      if ((riskStatus == RiskStatusV1.LIQUIDATION_REQUIRED) != snapshot.requiresLiquidation()) {
        throw envelopeFailure("risk status and liquidation flag disagree");
      }
    } else if (riskStatus != null || reasonCode == null || snapshot != null) {
      throw envelopeFailure("unavailable risk result payload is inconsistent");
    }
    return new RiskReadResultV1(
        responseObservation,
        evaluationStatus,
        riskStatus,
        reasonCode,
        responsePolicyId,
        responsePolicyHash,
        snapshot,
        projection,
        circuitBreakers);
  }

  static RiskSnapshotV1 typedRiskSnapshot(sxb.protocol.SxbRiskRiskSnapshotViewV1T value) {
    if (value.getPositions() == null) {
      throw envelopeFailure("risk snapshot positions are missing");
    }
    List<RiskPositionViewV1> positions =
        new ArrayList<RiskPositionViewV1>(value.getPositions().length);
    for (sxb.protocol.SxbRiskRiskPositionViewV1T position : value.getPositions()) {
      if (position == null) {
        throw envelopeFailure("risk position is missing");
      }
      long signedUnits = position.getSignedUnits();
      if (signedUnits == 0L || position.getIsLong() != (signedUnits > 0L)) {
        throw envelopeFailure("risk position direction is inconsistent");
      }
      boolean anyMark =
          position.getHasMarkPriceRaw()
              || position.getHasMarkTick()
              || position.getMarkEvidenceHash() != null;
      boolean completeMark =
          position.getHasMarkPriceRaw()
              && position.getHasMarkTick()
              && position.getMarkEvidenceHash() != null;
      if (anyMark != completeMark
          || (position.getHasMarkPriceRaw() && position.getMarkPriceRaw() <= 0L)
          || (position.getHasMarkTick() && position.getMarkTick() < 0L)
          || (position.getMarkEvidenceHash() != null
              && !position.getMarkEvidenceHash().matches("[0-9a-f]{64}"))) {
        throw envelopeFailure("risk position mark fields are inconsistent");
      }
      positions.add(
          new RiskPositionViewV1(
              requireTypedText(position.getInstrumentId(), "instrumentId"),
              signedUnits,
              position.getIsLong(),
              requireTypedNonNegative(
                  position.getRiskNotionalMinorUnits(), "riskNotionalMinorUnits"),
              requireTypedNonNegative(
                  position.getInitialMarginMinorUnits(), "initialMarginMinorUnits"),
              requireTypedNonNegative(
                  position.getMaintenanceMarginMinorUnits(), "maintenanceMarginMinorUnits"),
              requireTypedNonNegative(
                  position.getWarningMarginMinorUnits(), "warningMarginMinorUnits"),
              requireTypedNonNegative(
                  position.getLiquidationMarginMinorUnits(), "liquidationMarginMinorUnits"),
              position.getHasMarkPriceRaw() ? Price.ofRaw(position.getMarkPriceRaw()) : null,
              position.getHasMarkTick() ? Long.valueOf(position.getMarkTick()) : null,
              position.getMarkEvidenceHash()));
    }
    return new RiskSnapshotV1(
        value.getCashMinorUnits(),
        value.getCashFreeMinorUnits(),
        value.getCashReservedOrderMinorUnits(),
        value.getCashRestrictedShortMinorUnits(),
        value.getCashSettlementHoldbackMinorUnits(),
        value.getCashPayableReserveMinorUnits(),
        value.getLoanMinorUnits(),
        value.getDebtMinorUnits(),
        value.getPayableMinorUnits(),
        value.getLongRiskValueMinorUnits(),
        value.getShortRiskValueMinorUnits(),
        value.getGrossExposureMinorUnits(),
        value.getNetExposureMinorUnits(),
        value.getMarginEquityMinorUnits(),
        value.getInitialMarginMinorUnits(),
        value.getMaintenanceMarginMinorUnits(),
        value.getWarningMarginMinorUnits(),
        value.getLiquidationMarginMinorUnits(),
        value.getExplicitMarginAmounts(),
        value.getReservedMarginCapacityMinorUnits(),
        value.getAvailableMarginMinorUnits(),
        value.getRiskBufferMinorUnits(),
        value.getHasMarginRatioPpm() ? Long.valueOf(value.getMarginRatioPpm()) : null,
        value.getCanOpenRisk(),
        value.getRequiresLiquidation(),
        positions);
  }

  static RiskAccountProjectionRawV1 typedRiskAccountProjection(
      sxb.protocol.SxbRiskRiskAccountProjectionViewV1T value,
      String accountId,
      String borrowInstrumentId,
      RiskSnapshotV1 snapshot) {
    if (value == null || value.getRiskPositionOrder() == null || value.getBorrow() == null) {
      throw envelopeFailure("typed risk account projection is missing");
    }
    List<String> positionOrder = new ArrayList<String>(value.getRiskPositionOrder().length);
    Set<String> orderedInstruments = new LinkedHashSet<String>();
    for (String instrumentId : value.getRiskPositionOrder()) {
      String checked = requireTypedText(instrumentId, "riskPositionOrder");
      if (!orderedInstruments.add(checked)) {
        throw envelopeFailure("risk position order contains duplicate instruments");
      }
      positionOrder.add(checked);
    }
    Set<String> snapshotInstruments = new LinkedHashSet<String>();
    if (snapshot != null) {
      for (RiskPositionViewV1 position : snapshot.positions()) {
        snapshotInstruments.add(position.instrumentId());
      }
    }
    if (!snapshotInstruments.equals(orderedInstruments)) {
      throw envelopeFailure("risk position order differs from the risk snapshot");
    }
    sxb.protocol.SxbBorrowBorrowRiskViewV1T borrow = value.getBorrow();
    List<StockBorrowPoolViewV1> pools =
        typedBorrowPools(borrow.getPools(), accountId, borrowInstrumentId);
    if (borrow.getContracts() == null) {
      throw envelopeFailure("risk borrow contracts are missing");
    }
    Set<String> poolBorrowIds = new LinkedHashSet<String>();
    for (StockBorrowPoolViewV1 pool : pools) {
      for (StockBorrowContractViewV1 contract : pool.contracts()) {
        if (!poolBorrowIds.add(contract.borrowId())) {
          throw envelopeFailure("borrow pools repeat a contract identity");
        }
      }
    }
    List<StockBorrowContractViewV1> contracts =
        new ArrayList<StockBorrowContractViewV1>(borrow.getContracts().length);
    Set<String> contractIds = new LinkedHashSet<String>();
    for (sxb.protocol.SxbBorrowStockBorrowContractViewV1T encoded : borrow.getContracts()) {
      if (encoded == null) {
        throw envelopeFailure("risk borrow contract is missing");
      }
      StockBorrowContractViewV1 contract = typedBorrowContract(encoded);
      if (!contractIds.add(contract.borrowId())) {
        throw envelopeFailure("risk borrow contracts contain duplicate identities");
      }
      contracts.add(contract);
    }
    if (!poolBorrowIds.equals(contractIds)) {
      throw envelopeFailure("risk borrow contracts differ from their pools");
    }
    return new RiskAccountProjectionRawV1(
        positionOrder,
        pools,
        contracts,
        borrow.getBorrowDataUnavailable(),
        requireTypedNonNegative(value.getActiveRiskOrderCount(), "activeRiskOrderCount"),
        requireTypedNonNegative(borrow.getRecalledContractCount(), "recalledContractCount"),
        requireTypedNonNegative(
            borrow.getBuyInRequiredContractCount(), "buyInRequiredContractCount"));
  }

  static List<CircuitBreakerEvidenceV1> typedCircuitBreakers(
      sxb.protocol.SxbRiskRiskCircuitBreakerViewV1T[] values, ObservationV1 observation) {
    if (values == null || values.length > 4_096) {
      throw envelopeFailure("circuit breaker evidence exceeds the response limit");
    }
    List<CircuitBreakerEvidenceV1> parsed = new ArrayList<CircuitBreakerEvidenceV1>(values.length);
    String previousInstrumentId = null;
    for (sxb.protocol.SxbRiskRiskCircuitBreakerViewV1T value : values) {
      if (value == null) {
        throw envelopeFailure("circuit breaker evidence is missing");
      }
      // 可选字段在 DTO 构造边界使用 -1L 哨兵，避免装箱 null 自动拆箱触发空指针。
      CircuitBreakerEvidenceV1 evidence =
          new CircuitBreakerEvidenceV1(
              requireTypedText(value.getInstrumentId(), "instrumentId"),
              requireTypedNonNegative(value.getEvaluationDay(), "evaluationDay"),
              requireTypedNonNegative(value.getEvaluationTick(), "evaluationTick"),
              Math.toIntExact(value.getStateSchemaVersion()),
              requireTypedText(value.getPolicyId(), "policyId"),
              Math.toIntExact(value.getPolicySchemaVersion()),
              value.getAbnormalTickMoveBpsRaw(),
              Math.toIntExact(value.getVolatilityMultiple()),
              Math.toIntExact(value.getVolatilityLookbackTicks()),
              value.getPauseTicks(),
              value.getDailyLimitMoveBpsRaw(),
              value.getMultiDayLimitMoveBpsRaw(),
              value.getCooldownDays(),
              value.getHasLastTick() ? value.getLastTick() : -1L,
              value.getHasLastDay() ? value.getLastDay() : -1L,
              value.getHasLastAcceptedTick() ? value.getLastAcceptedTick() : -1L,
              value.getHasLastAcceptedRiskPriceRaw() ? value.getLastAcceptedRiskPriceRaw() : -1L,
              value.getHasLastAcceptedBidRaw() ? value.getLastAcceptedBidRaw() : -1L,
              value.getHasLastAcceptedAskRaw() ? value.getLastAcceptedAskRaw() : -1L,
              value.getHasLastObservedPriceRaw() ? value.getLastObservedPriceRaw() : -1L,
              value.getHasCurrentDayReferencePriceRaw()
                  ? value.getCurrentDayReferencePriceRaw()
                  : -1L,
              Math.toIntExact(value.getRecentMoveSampleCount()),
              value.getRecentNormalVolatilityBpsRaw(),
              value.getHasLatestRecentMoveBpsRaw() ? value.getLatestRecentMoveBpsRaw() : -1L,
              value.getHasPausedUntilTick() ? value.getPausedUntilTick() : -1L,
              value.getHasDailyLimitDay() ? value.getDailyLimitDay() : -1L,
              value.getHasCooldownUntilDay() ? value.getCooldownUntilDay() : -1L,
              value.getCurrentlyPaused(),
              value.getCurrentlyDailyLimited(),
              value.getCurrentlyInCooldown(),
              CircuitBreakerModeV1.valueOf(
                  requireTypedText(value.getCurrentMode(), "currentMode")));
      if (evidence.evaluationDay() != observation.dayId
          || evidence.evaluationTick() != observation.tick) {
        throw envelopeFailure("circuit breaker evidence is outside its observation");
      }
      if (previousInstrumentId != null
          && previousInstrumentId.compareTo(evidence.instrumentId()) >= 0) {
        throw envelopeFailure("circuit breaker evidence must be sorted and unique");
      }
      previousInstrumentId = evidence.instrumentId();
      parsed.add(evidence);
    }
    return Collections.unmodifiableList(parsed);
  }

  static sxb.protocol.SxbCompanyValuationValuationMetricRequestV1T typedValuationMetricRequest(
      CompanyValuationQueryV1.MetricV1 source) {
    sxb.protocol.SxbCompanyValuationValuationMetricRequestV1T output =
        new sxb.protocol.SxbCompanyValuationValuationMetricRequestV1T();
    output.setKnownSumMinorUnits(source.knownSumMinorUnits());
    output.setSourceCount(source.sourceCount());
    output.setPresentSourceCount(source.presentSourceCount());
    return output;
  }

  static CompanyValuationReadViewV1 typedCompanyValuation(
      sxb.protocol.SxbOp057ReadCompanyValuationResultV1T result, CompanyValuationQueryV1 query) {
    if (result == null
        || !query.instrumentId().equals(result.getInstrumentId())
        || result.getFinancial() == null
        || result.getValuationGap() == null
        || result.getSignalBalance() == null) {
      throw envelopeFailure("typed company valuation payload is incomplete");
    }
    sxb.protocol.SxbCompanyValuationFinancialProjectionViewV1T financialValue =
        result.getFinancial();
    if (financialValue.getIncome() == null || financialValue.getUpkeep() == null) {
      throw envelopeFailure("company financial projection metrics are missing");
    }
    CompanyFinancialProjectionReadViewV1.MetricV1 income =
        typedCompanyFinancialMetric(financialValue.getIncome());
    CompanyFinancialProjectionReadViewV1.MetricV1 upkeep =
        typedCompanyFinancialMetric(financialValue.getUpkeep());
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> quarterlyBars =
        new ArrayList<CompanyFinancialProjectionReadViewV1.QuarterBarV1>();
    sxb.protocol.SxbCompanyValuationQuarterFinancialBarViewV1T[] barValues =
        financialValue.getQuarterlyBars();
    try {
      if (barValues != null) {
        for (sxb.protocol.SxbCompanyValuationQuarterFinancialBarViewV1T barValue : barValues) {
          if (barValue == null) {
            throw envelopeFailure("company quarterly financial bar is missing");
          }
          quarterlyBars.add(
              new CompanyFinancialProjectionReadViewV1.QuarterBarV1(
                  barValue.getQuarterIndex(),
                  barValue.getAsOfGameDay(),
                  barValue.getIncomeCompleteSumMinorUnits(),
                  barValue.getUpkeepCompleteSumMinorUnits(),
                  barValue.getOperatingResultMinorUnits()));
        }
      }
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("company quarterly financial bar is invalid", failure);
    }
    CompanyFinancialProjectionReadViewV1 financial;
    try {
      financial =
          new CompanyFinancialProjectionReadViewV1(
              income,
              upkeep,
              financialValue.getHasOperatingResultMinorUnits()
                  ? Long.valueOf(financialValue.getOperatingResultMinorUnits())
                  : null,
              financialValue.getHasMarketCapMinorUnits()
                  ? Long.valueOf(financialValue.getMarketCapMinorUnits())
                  : null,
              financialValue.getHasAssetBaseMinorUnits()
                  ? Long.valueOf(financialValue.getAssetBaseMinorUnits())
                  : null,
              financialValue.getHasSharesOutstandingUnits()
                  ? Long.valueOf(financialValue.getSharesOutstandingUnits())
                  : null,
              financialValue.getMarketCapScaled(),
              financialValue.getHasScaledCurrentRemainingLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledCurrentRemainingLossMinorUnits())
                  : null,
              financialValue.getHasScaledOneDayIncomeLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledOneDayIncomeLossMinorUnits())
                  : null,
              financialValue.getHasScaledSixtyDayIncomeLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledSixtyDayIncomeLossMinorUnits())
                  : null,
              financialValue.getHasScaledOneHundredTwentyDayIncomeLossMinorUnits()
                  ? Long.valueOf(financialValue.getScaledOneHundredTwentyDayIncomeLossMinorUnits())
                  : null,
              financialValue.getHasScaledPermanentDamageMinorUnits()
                  ? Long.valueOf(financialValue.getScaledPermanentDamageMinorUnits())
                  : null,
              financialValue.getHasScaledRestartCostMinorUnits()
                  ? Long.valueOf(financialValue.getScaledRestartCostMinorUnits())
                  : null,
              quarterlyBars);
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("company financial projection is invalid", failure);
    }
    sxb.protocol.SxbCompanyValuationValuationGapViewV1T gapValue = result.getValuationGap();
    Optional<CompanyValuationGapReadViewV1> gap;
    if (gapValue.getAvailable()) {
      if (gapValue.getUnavailableReason() != null
          || !gapValue.getHasFundamentalReferencePriceRaw()
          || !gapValue.getHasValuationGapPpm()
          || !gapValue.getHasOneDayConvergenceMovePpm()
          || gapValue.getFundamentalReferencePriceRaw() <= 0L) {
        throw envelopeFailure("company valuation gap is inconsistent");
      }
      gap =
          Optional.of(
              new CompanyValuationGapReadViewV1(
                  positivePrice(gapValue.getFundamentalReferencePriceRaw()),
                  gapValue.getValuationGapPpm(),
                  gapValue.getOneDayConvergenceMovePpm()));
    } else {
      if (gapValue.getHasFundamentalReferencePriceRaw()
          || gapValue.getHasValuationGapPpm()
          || gapValue.getHasOneDayConvergenceMovePpm()
          || gapValue.getUnavailableReason() == null) {
        throw envelopeFailure("unavailable company valuation gap is inconsistent");
      }
      gap = Optional.empty();
    }
    sxb.protocol.SxbCompanyValuationSignalBalanceViewV1T signalValue = result.getSignalBalance();
    CompanyValuationReadViewV1.SignalBalanceV1 signals;
    try {
      signals =
          new CompanyValuationReadViewV1.SignalBalanceV1(
              signalValue.getBullishWeightRaw(),
              signalValue.getBearishWeightRaw(),
              Math.toIntExact(signalValue.getBullishSignalCount()),
              Math.toIntExact(signalValue.getBearishSignalCount()),
              Math.toIntExact(signalValue.getNeutralSignalCount()),
              Math.toIntExact(signalValue.getActiveSignalCount()),
              signalValue.getValuationAvailable(),
              signalValue.getValuationContributionRaw());
    } catch (ArithmeticException | IllegalArgumentException failure) {
      throw envelopeFailure("company signal balance is invalid", failure);
    }
    return new CompanyValuationReadViewV1(financial, gap, signals);
  }

  static CompanyFinancialProjectionReadViewV1.MetricV1 typedCompanyFinancialMetric(
      sxb.protocol.SxbCompanyValuationFinancialMetricViewV1T value) {
    try {
      return new CompanyFinancialProjectionReadViewV1.MetricV1(
          value.getKnownSumMinorUnits(),
          Math.toIntExact(value.getSourceCount()),
          Math.toIntExact(value.getPresentSourceCount()),
          value.getHasCompleteSumMinorUnits()
              ? Long.valueOf(value.getCompleteSumMinorUnits())
              : null);
    } catch (ArithmeticException | IllegalArgumentException failure) {
      throw envelopeFailure("company financial metric is invalid", failure);
    }
  }

  static CashTradingOrderReadViewV1 typedOrderSnapshot(
      sxb.protocol.SxbOp012OrderSnapshotResultV1T result,
      ObservationV1 responseObservation,
      String accountId,
      String instrumentId,
      String orderId,
      CashTradingOrderScopeV1 requestedScope) {
    if (result == null
        || !accountId.equals(result.getAccountId())
        || !Objects.equals(instrumentId, result.getInstrumentId())
        || !Objects.equals(orderId, result.getOrderId())
        || !requestedScope.name().equals(result.getScope())
        || result.getOrders() == null) {
      throw envelopeFailure("typed order snapshot result does not match its request");
    }
    List<OrderReadViewV1> views = new ArrayList<OrderReadViewV1>(result.getOrders().length);
    String previousOrder = null;
    for (sxb.protocol.SxbOrderSnapshotOrderSnapshotItemV1T item : result.getOrders()) {
      if (item == null || item.getOrder() == null || item.getEvents() == null) {
        throw envelopeFailure("typed order snapshot item is incomplete");
      }
      OrderV2 order = typedOrder(item.getOrder());
      ReservationV1 reservation =
          item.getReservation() == null ? null : typedReservation(item.getReservation());
      List<OrderEventV1> events = new ArrayList<OrderEventV1>(item.getEvents().length);
      for (sxb.protocol.SxbHandleOrderEventViewV1T event : item.getEvents()) {
        events.add(typedOrderEvent(event, order.orderId()));
      }
      if (!order.accountId().equals(accountId)
          || (instrumentId != null && !order.instrumentId().equals(instrumentId))
          || (orderId != null && !order.orderId().equals(orderId))
          || !typedOrderScopeIncludes(requestedScope, order.status())) {
        throw envelopeFailure("typed order snapshot item is outside the request scope");
      }
      String sortKey = order.instrumentId() + "\u0000" + order.orderId();
      if (previousOrder != null && previousOrder.compareTo(sortKey) >= 0) {
        throw envelopeFailure("typed order snapshot orders are not strictly sorted");
      }
      previousOrder = sortKey;
      OrderReadViewV1 view;
      try {
        view = new OrderReadViewV1(order, reservation, events);
      } catch (RuntimeException failure) {
        throw envelopeFailure("typed order snapshot item is inconsistent", failure);
      }
      validateFullOrderReadView(view, responseObservation);
      views.add(view);
    }
    try {
      return new CashTradingOrderReadViewV1(
          coreObservation(responseObservation),
          accountId,
          instrumentId,
          orderId,
          requestedScope,
          views);
    } catch (RuntimeException failure) {
      throw envelopeFailure("typed order snapshot is inconsistent", failure);
    }
  }

  static boolean typedOrderScopeIncludes(CashTradingOrderScopeV1 scope, OrderStatus status) {
    return scope == CashTradingOrderScopeV1.ALL
        || (scope == CashTradingOrderScopeV1.ACTIVE && !status.isTerminal())
        || (scope == CashTradingOrderScopeV1.TERMINAL && status.isTerminal());
  }

  static CashTradingAccountReadViewV1 typedAccountSnapshot(
      sxb.protocol.SxbOp011AccountSnapshotResultV1T result,
      ObservationV1 responseObservation,
      String accountId) {
    if (result == null
        || !accountId.equals(result.getAccountId())
        || result.getCash() == null
        || result.getPositions() == null
        || result.getOpenReservations() == null
        || result.getRecentFills() == null
        || result.getRecentLedgerEvents() == null
        || result.getDailyHistory() == null
        || result.getRealizedPnl() == null
        || result.getUnrealizedPnlSummary() == null
        || result.getLifecycleTerminalStatuses() == null
        || result.getEvidence() == null) {
      throw envelopeFailure("typed account snapshot payload is incomplete");
    }
    sxb.protocol.SxbAccountSnapshotCashBucketsViewV1T cash = result.getCash();
    long free = requireTypedNonNegative(cash.getFreeMinorUnits(), "freeMinorUnits");
    long reserved =
        requireTypedNonNegative(cash.getReservedOrderMinorUnits(), "reservedOrderMinorUnits");
    long restricted =
        requireTypedNonNegative(cash.getRestrictedShortMinorUnits(), "restrictedShortMinorUnits");
    long holdback =
        requireTypedNonNegative(
            cash.getSettlementHoldbackMinorUnits(), "settlementHoldbackMinorUnits");
    long payable =
        requireTypedNonNegative(cash.getPayableReserveMinorUnits(), "payableReserveMinorUnits");
    long total = requireTypedNonNegative(cash.getTotalMinorUnits(), "totalMinorUnits");
    long expected =
        Math.addExact(
            Math.addExact(Math.addExact(free, reserved), Math.addExact(restricted, holdback)),
            payable);
    if (expected != total) {
      throw envelopeFailure("account cash buckets do not equal their total");
    }
    List<CashTradingAccountReadViewV1.PositionV1> positions =
        new ArrayList<CashTradingAccountReadViewV1.PositionV1>(result.getPositions().length);
    String previousInstrument = null;
    for (sxb.protocol.SxbAccountSnapshotAccountPositionViewV1T value : result.getPositions()) {
      if (value == null || value.getLots() == null || value.getLots().length == 0) {
        throw envelopeFailure("account position must materialize its lots");
      }
      String instrumentId = requireTypedText(value.getInstrumentId(), "instrumentId");
      if (previousInstrument != null && previousInstrument.compareTo(instrumentId) >= 0) {
        throw envelopeFailure("account positions are not strictly sorted by instrument");
      }
      previousInstrument = instrumentId;
      List<CashTradingAccountReadViewV1.LotV1> lots =
          new ArrayList<CashTradingAccountReadViewV1.LotV1>(value.getLots().length);
      String previousLot = null;
      for (sxb.protocol.SxbAccountSnapshotLotViewV1T lotValue : value.getLots()) {
        if (lotValue == null) {
          throw envelopeFailure("account position lot is missing");
        }
        CashTradingAccountReadViewV1.LotV1 lot =
            new CashTradingAccountReadViewV1.LotV1(
                requireTypedText(lotValue.getLotId(), "lotId"),
                requireTypedText(lotValue.getInstrumentId(), "lot instrumentId"),
                lotValue.getSignedQuantityUnits(),
                requireTypedNonNegative(lotValue.getOpenedTick(), "openedTick"),
                Money.ofMinorUnits(
                    requireTypedNonNegative(
                        lotValue.getCostPerUnitMinorUnits(), "costPerUnitMinorUnits")),
                requireTypedText(lotValue.getSourceFillId(), "sourceFillId"));
        if (!instrumentId.equals(lot.instrumentId())) {
          throw envelopeFailure("position lot has another instrument");
        }
        String key = lot.openedTick() + "\u0000" + lot.lotId();
        if (previousLot != null && previousLot.compareTo(key) >= 0) {
          throw envelopeFailure("position lots are not strictly sorted");
        }
        previousLot = key;
        lots.add(lot);
      }
      positions.add(
          new CashTradingAccountReadViewV1.PositionV1(
              instrumentId,
              value.getQuantityUnits(),
              Money.ofMinorUnits(value.getCostMinorUnits()),
              value.getLots().length,
              lots));
    }
    List<ReservationV1> reservations = new ArrayList<ReservationV1>();
    String previousReservation = null;
    for (sxb.protocol.SxbHandleReservationViewV1T value : result.getOpenReservations()) {
      ReservationV1 reservation = typedReservation(value);
      if (!accountId.equals(reservation.accountId())
          || reservation.state() != ReservationState.HELD) {
        throw envelopeFailure("account snapshot contains a non-owned or non-held reservation");
      }
      if (previousReservation != null
          && previousReservation.compareTo(reservation.reservationId()) >= 0) {
        throw envelopeFailure("open reservations are not strictly sorted by identity");
      }
      previousReservation = reservation.reservationId();
      reservations.add(reservation);
    }
    List<CashTradingAccountReadViewV1.FillV1> fills =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>(result.getRecentFills().length);
    String previousFill = null;
    long previousFillTick = Long.MAX_VALUE;
    for (sxb.protocol.SxbReadViewFillSummaryV1T value : result.getRecentFills()) {
      if (value == null) {
        throw envelopeFailure("account fill is missing");
      }
      CashTradingAccountReadViewV1.FillV1 fill =
          new CashTradingAccountReadViewV1.FillV1(
              requireTypedText(value.getFillId(), "fillId"),
              requireTypedText(value.getOrderId(), "orderId"),
              requireTypedText(value.getInstrumentId(), "instrumentId"),
              OrderSide.valueOf(requireTypedText(value.getSide(), "side")),
              requireTypedNonNegative(value.getGameDay(), "gameDay"),
              requireTypedNonNegative(value.getTransactionTick(), "transactionTick"),
              positiveQuantity(value.getQuantityUnits()),
              positivePrice(value.getFillPriceRaw()),
              Long.valueOf(requireTypedNonNegative(value.getFeeMinorUnits(), "feeMinorUnits")),
              Long.valueOf(value.getRealizedPnlMinorUnits()),
              FillPositionEffectV1.valueOf(
                  requireTypedText(value.getPositionEffect(), "positionEffect")));
      if (previousFillTick < fill.transactionTick()
          || (previousFillTick == fill.transactionTick()
              && previousFill != null
              && previousFill.compareTo(fill.fillId()) <= 0)) {
        throw envelopeFailure("account recent fills are not in stable reverse order");
      }
      previousFillTick = fill.transactionTick();
      previousFill = fill.fillId();
      fills.add(fill);
    }
    List<AccountLedgerEventV1> ledgerEvents =
        new ArrayList<AccountLedgerEventV1>(result.getRecentLedgerEvents().length);
    String previousLedgerEvent = null;
    long previousLedgerDay = Long.MAX_VALUE;
    long previousLedgerTick = Long.MAX_VALUE;
    for (sxb.protocol.SxbAccountSnapshotAccountLedgerEventViewV1T value :
        result.getRecentLedgerEvents()) {
      if (value == null) {
        throw envelopeFailure("account ledger event is missing");
      }
      LedgerTransactionKind kind =
          LedgerTransactionKind.valueOf(requireTypedText(value.getKind(), "ledger event kind"));
      AccountLedgerEventV1 event =
          new AccountLedgerEventV1(
              requireTypedText(value.getEventId(), "eventId"),
              kind,
              requireTypedNonNegative(value.getGameDay(), "gameDay"),
              requireTypedNonNegative(value.getTransactionTick(), "transactionTick"),
              value.getInstrumentId(),
              value.getHasQuantityUnits() ? Long.valueOf(value.getQuantityUnits()) : null,
              value.getCashMinorDelta(),
              value.getCashFreeMinorDelta(),
              value.getMarginLoanMinorDelta(),
              value.getDebtMinorDelta(),
              value.getRealizedPnlMinorDelta(),
              value.getDividendIncomeMinorDelta(),
              value.getExpenseMinorDelta());
      if (previousLedgerDay < event.gameDay()
          || (previousLedgerDay == event.gameDay()
              && (previousLedgerTick < event.transactionTick()
                  || (previousLedgerTick == event.transactionTick()
                      && previousLedgerEvent != null
                      && previousLedgerEvent.compareTo(event.eventId()) <= 0)))) {
        throw envelopeFailure("account ledger events are not in stable reverse order");
      }
      previousLedgerDay = event.gameDay();
      previousLedgerTick = event.transactionTick();
      previousLedgerEvent = event.eventId();
      ledgerEvents.add(event);
    }
    List<AccountDailyHistoryEntryV1> dailyHistory =
        new ArrayList<AccountDailyHistoryEntryV1>(result.getDailyHistory().length);
    long previousHistoryDay = -1L;
    for (sxb.protocol.SxbAccountSnapshotAccountDailyHistoryEntryViewV1T value :
        result.getDailyHistory()) {
      if (value == null) {
        throw envelopeFailure("account daily history entry is missing");
      }
      long gameDay = requireTypedNonNegative(value.getGameDay(), "dailyHistory.gameDay");
      long eventCount = requireTypedNonNegative(value.getEventCount(), "dailyHistory.eventCount");
      if (previousHistoryDay >= 0L && gameDay <= previousHistoryDay) {
        throw envelopeFailure("account daily history is not strictly ascending by game day");
      }
      long expectedNet;
      try {
        expectedNet =
            Math.subtractExact(
                Math.addExact(
                    value.getRealizedPnlMinorDelta(), value.getDividendIncomeMinorDelta()),
                value.getExpenseMinorDelta());
      } catch (ArithmeticException overflow) {
        throw envelopeFailure("account daily history net overflowed", overflow);
      }
      if (expectedNet != value.getNetPnlMinorDelta()) {
        throw envelopeFailure("account daily history net does not match its components");
      }
      previousHistoryDay = gameDay;
      dailyHistory.add(
          new AccountDailyHistoryEntryV1(
              gameDay,
              value.getRealizedPnlMinorDelta(),
              value.getDividendIncomeMinorDelta(),
              value.getExpenseMinorDelta(),
              value.getNetPnlMinorDelta(),
              eventCount));
    }
    CashTradingAccountReadViewV1.RealizedPnlV1 realizedPnl =
        typedCoreRealizedPnl(result.getRealizedPnl());
    AccountUnrealizedPnlReadViewV1 unrealized =
        typedUnrealizedPnl(result.getUnrealizedPnlSummary());
    List<CompanyLifecycleTerminalStatusReadViewV1> lifecycleStatuses =
        new ArrayList<CompanyLifecycleTerminalStatusReadViewV1>(
            result.getLifecycleTerminalStatuses().length);
    String previousLifecycle = null;
    for (sxb.protocol.SxbAccountSnapshotLifecycleTerminalStatusViewV1T value :
        result.getLifecycleTerminalStatuses()) {
      if (value == null) {
        throw envelopeFailure("lifecycle terminal status is missing");
      }
      CompanyLifecycleTerminalStatusReadViewV1 status = typedLifecycleTerminalStatus(value);
      if (previousLifecycle != null && previousLifecycle.compareTo(status.instrumentId()) >= 0) {
        throw envelopeFailure("lifecycle terminal statuses are not strictly sorted by instrument");
      }
      previousLifecycle = status.instrumentId();
      lifecycleStatuses.add(status);
    }
    sxb.protocol.SxbAccountSnapshotLiveSnapshotEvidenceV1T evidenceValue = result.getEvidence();
    String evidenceSource = requireTypedText(evidenceValue.getSource(), "evidence source");
    String evidenceHash =
        requireTypedSha256(evidenceValue.getSnapshotStateHash(), "snapshotStateHash");
    if (!"COMMITTED_LIVE_RUNTIME_STATE_HASH".equals(evidenceSource)
        || !evidenceHash.equals(responseObservation.stateHash())) {
      throw envelopeFailure("account evidence identity differs from the response");
    }
    try {
      return new CashTradingAccountReadViewV1(
          coreObservation(responseObservation),
          accountId,
          Money.ofMinorUnits(free),
          Money.ofMinorUnits(reserved),
          Money.ofMinorUnits(restricted),
          Money.ofMinorUnits(holdback),
          Money.ofMinorUnits(payable),
          Money.ofMinorUnits(total),
          positions,
          reservations,
          fills,
          realizedPnl,
          new CashTradingAccountReadViewV1.EvidenceV1(evidenceSource, evidenceHash),
          Long.valueOf(requireTypedNonNegative(cash.getLedgerVersion(), "ledgerVersion")),
          requireTypedText(cash.getLedgerHash(), "ledgerHash"),
          ledgerEvents,
          unrealized,
          lifecycleStatuses,
          dailyHistory);
    } catch (RuntimeException failure) {
      throw envelopeFailure("account snapshot is inconsistent", failure);
    }
  }

  static CashTradingAccountReadViewV1.RealizedPnlV1 typedCoreRealizedPnl(
      sxb.protocol.SxbReadViewRealizedPnlViewV1T value) {
    if (value == null) {
      throw envelopeFailure("account realized PnL is missing");
    }
    boolean available = value.getAvailable();
    boolean hasValue = value.getHasValueMinorUnits();
    String source = requireTypedText(value.getSource(), "source");
    String unavailableReason = value.getUnavailableReason();
    if (available != hasValue || available == (unavailableReason != null)) {
      throw envelopeFailure("account realized PnL availability and payload disagree");
    }
    try {
      return available
          ? CashTradingAccountReadViewV1.RealizedPnlV1.available(value.getValueMinorUnits(), source)
          : CashTradingAccountReadViewV1.RealizedPnlV1.unavailable(
              source, requireTypedText(unavailableReason, "unavailableReason"));
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("account realized PnL is invalid", failure);
    }
  }

  static AccountUnrealizedPnlReadViewV1 typedUnrealizedPnl(
      sxb.protocol.SxbAccountSnapshotUnrealizedPnlSummaryViewV1T value) {
    if (value == null || value.getPositions() == null) {
      throw envelopeFailure("account unrealized PnL summary is missing");
    }
    List<AccountUnrealizedPnlReadViewV1.PositionV1> positions =
        new ArrayList<AccountUnrealizedPnlReadViewV1.PositionV1>(value.getPositions().length);
    String previousInstrument = null;
    for (sxb.protocol.SxbAccountSnapshotUnrealizedPnlPositionViewV1T item : value.getPositions()) {
      if (item == null) {
        throw envelopeFailure("unrealized PnL position is missing");
      }
      String instrumentId = requireTypedText(item.getInstrumentId(), "instrumentId");
      if (previousInstrument != null && previousInstrument.compareTo(instrumentId) >= 0) {
        throw envelopeFailure("unrealized PnL positions are not strictly ordered");
      }
      previousInstrument = instrumentId;
      positions.add(
          new AccountUnrealizedPnlReadViewV1.PositionV1(
              instrumentId,
              item.getHasSignedUnits() ? Long.valueOf(item.getSignedUnits()) : null,
              item.getHasSignedCostMinorUnits()
                  ? Long.valueOf(item.getSignedCostMinorUnits())
                  : null,
              item.getHasLastMarkRaw() ? Long.valueOf(item.getLastMarkRaw()) : null,
              item.getHasMarketValueMinorUnits()
                  ? Long.valueOf(item.getMarketValueMinorUnits())
                  : null,
              item.getHasUnrealizedPnlMinorUnits()
                  ? Long.valueOf(item.getUnrealizedPnlMinorUnits())
                  : null,
              item.getComplete()));
    }
    AccountUnrealizedPnlReadViewV1.DirectionV1 direction =
        AccountUnrealizedPnlReadViewV1.DirectionV1.valueOf(
            requireTypedText(value.getDirection(), "direction"));
    try {
      return new AccountUnrealizedPnlReadViewV1(
          positions,
          value.getHasTotalUnrealizedPnlMinorUnits()
              ? Long.valueOf(value.getTotalUnrealizedPnlMinorUnits())
              : null,
          value.getHasTotalCostBasisMinorUnits()
              ? Long.valueOf(value.getTotalCostBasisMinorUnits())
              : null,
          direction,
          value.getComplete(),
          requireTypedText(value.getReturnPercentText(), "returnPercentText"));
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("account unrealized PnL summary is invalid", failure);
    }
  }

  static CompanyLifecycleTerminalStatusReadViewV1 typedLifecycleTerminalStatus(
      sxb.protocol.SxbAccountSnapshotLifecycleTerminalStatusViewV1T value) {
    try {
      return new CompanyLifecycleTerminalStatusReadViewV1(
          requireTypedText(value.getInstrumentId(), "instrumentId"),
          InstrumentStatus.valueOf(
              requireTypedText(value.getInstrumentStatus(), "instrumentStatus")),
          InstrumentAvailability.valueOf(requireTypedText(value.getAvailability(), "availability")),
          value.getHasPositionUnits() ? Long.valueOf(value.getPositionUnits()) : null,
          requireTypedNonNegative(value.getActiveOrderCount(), "activeOrderCount"),
          value.getNormallyTradable(),
          value.getTerminationPending(),
          value.getHasHasResidualPosition()
              ? Boolean.valueOf(value.getHasResidualPosition())
              : null,
          value.getHasBlockedByActiveOrders()
              ? Boolean.valueOf(value.getBlockedByActiveOrders())
              : null,
          value.getHasCashSettlementReady()
              ? Boolean.valueOf(value.getCashSettlementReady())
              : null,
          value.getHasNoResidualPosition() ? Boolean.valueOf(value.getNoResidualPosition()) : null,
          value.getSettled());
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure("lifecycle terminal status is inconsistent", failure);
    }
  }

  /**
   * 将生成 typed 账本交易映射为领域交易。
   *
   * <p>本方法直接从生成 typed 账本交易表映射，不解析 JSON、不重算哈希，平衡、分录与终止围栏由既有值对象校验。
   */
  static LedgerTransaction typedLedgerTransactionWireV1(
      sxb.protocol.SxbLedgerWireLedgerTransactionWireV1T value, String label) {
    if (value == null) {
      throw formatFailure(label + " is missing");
    }
    try {
      sxb.protocol.SxbLedgerWireLedgerPostingWireV1T[] encodedPostings = value.getPostings();
      if (encodedPostings == null) {
        throw formatFailure(label + " postings are missing");
      }
      List<LedgerPosting> postings = new ArrayList<LedgerPosting>(encodedPostings.length);
      for (sxb.protocol.SxbLedgerWireLedgerPostingWireV1T posting : encodedPostings) {
        if (posting == null) {
          throw formatFailure(label + " posting is missing");
        }
        if (!posting.getHasQuantityUnits() && posting.getQuantityUnits() != 0L) {
          throw formatFailure(label + " posting quantity must be zero when absent");
        }
        if (posting.getHasQuantityUnits() && posting.getQuantityUnits() <= 0L) {
          throw formatFailure(label + " posting quantity must be positive when present");
        }
        if (!posting.getHasSettlementCashflowVersion()
            && posting.getSettlementCashflowVersion() != 0L) {
          throw formatFailure(
              label + " posting settlementCashflowVersion must be zero when absent");
        }
        int postingVersion =
            posting.getHasSettlementCashflowVersion()
                ? Math.toIntExact(posting.getSettlementCashflowVersion())
                : 0;
        if (posting.getHasSettlementCashflowVersion() && postingVersion <= 0) {
          throw formatFailure(label + " posting settlementCashflowVersion must be positive");
        }
        postings.add(
            new LedgerPosting(
                enumValue(
                    AccountCode.class,
                    requireTypedText(posting.getAccountCode(), label + " posting accountCode"),
                    label + " posting accountCode"),
                Money.ofMinorUnits(posting.getDebitMinorUnits()),
                Money.ofMinorUnits(posting.getCreditMinorUnits()),
                posting.getInstrumentId(),
                posting.getHasQuantityUnits() ? posting.getQuantityUnits() : 0L,
                posting.getTerminationBatchIdentityHash(),
                postingVersion,
                posting.getMemoKey()));
      }
      if (!value.getHasSettlementCashflowVersion() && value.getSettlementCashflowVersion() != 0L) {
        throw formatFailure(label + " settlementCashflowVersion must be zero when absent");
      }
      int version =
          value.getHasSettlementCashflowVersion()
              ? Math.toIntExact(value.getSettlementCashflowVersion())
              : 0;
      if (value.getHasSettlementCashflowVersion() && version <= 0) {
        throw formatFailure(label + " settlementCashflowVersion must be positive");
      }
      LedgerTransaction transaction =
          new LedgerTransaction(
              requireTypedText(value.getTransactionId(), label + " transactionId"),
              requireTypedText(value.getAccountId(), label + " accountId"),
              requireTypedText(value.getIdempotencyKey(), label + " idempotencyKey"),
              requireTypedNonNegative(value.getTick(), label + " tick"),
              enumValue(
                  LedgerTransactionKind.class,
                  requireTypedText(value.getKind(), label + " kind"),
                  label + " kind"),
              enumValue(
                  LedgerStatus.class,
                  requireTypedText(value.getStatus(), label + " status"),
                  label + " status"),
              value.getSourceEventId(),
              value.getSourceBusinessKey(),
              value.getTerminationBatchIdentityHash(),
              version,
              postings);
      List<LedgerPosting> canonical = transaction.postings();
      if (canonical.size() != postings.size()) {
        throw formatFailure(label + " posting count changed during canonicalization");
      }
      for (int index = 0; index < postings.size(); index++) {
        if (!canonical.get(index).equals(postings.get(index))) {
          throw formatFailure(label + " postings are not in canonical order");
        }
      }
      return transaction;
    } catch (RuntimeException failure) {
      throw formatFailure(label + " is not a valid ledger transaction", failure);
    }
  }

  static TerminationReceiptViewV1 typedTerminationReceiptView(
      sxb.protocol.SxbTerminationSettlementResultV1T result,
      ObservationV1 responseObservation,
      String expectedAccountId,
      boolean allowReplayed) {
    if (result == null) {
      throw envelopeFailure("termination receipt payload is missing");
    }
    if (!allowReplayed && result.getReplayed()) {
      throw envelopeFailure("persisted termination receipt must not report replay");
    }
    String transactionId = requireTypedText(result.getTransactionId(), "transactionId");
    String auditBatchIdentityHash =
        requireTypedSha256(result.getAuditBatchIdentityHash(), "auditBatchIdentityHash");
    LedgerTransaction transaction =
        typedLedgerTransactionWireV1(
            result.getLedgerTransaction(), "termination receipt ledgerTransaction");
    if (!transaction.transactionId().equals(transactionId)
        || !transaction.accountId().equals(expectedAccountId)
        || transaction.kind() != LedgerTransactionKind.TERMINATION_SETTLEMENT
        || transaction.status() != LedgerStatus.COMMITTED
        || !transaction.terminationBatchIdentityHash().isPresent()
        || !transaction.terminationBatchIdentityHash().get().equals(auditBatchIdentityHash)
        || !transactionId.equals("term-tx-" + auditBatchIdentityHash)
        || !transaction.sourceEventId().orElse("").equals("term-receipt-" + auditBatchIdentityHash)
        || transaction.settlementCashflowVersion().orElse(0) != 1) {
      throw envelopeFailure("termination receipt ledger identity is inconsistent");
    }
    long settledQuantity =
        positiveQuantity(
                requireTypedNonNegative(result.getSettledQuantityUnits(), "settledQuantityUnits"))
            .units();
    Price referencePrice =
        positivePrice(requireTypedPositive(result.getReferencePriceRaw(), "referencePriceRaw"));
    long grossNotional =
        requireTypedNonNegative(result.getGrossNotionalMinorUnits(), "grossNotionalMinorUnits");
    long haircut =
        requireTypedNonNegative(result.getExplicitHaircutMinorUnits(), "explicitHaircutMinorUnits");
    long grossCashflow =
        requireTypedNonNegative(result.getGrossCashflowMinorUnits(), "grossCashflowMinorUnits");
    long carryingAmount =
        requireTypedNonNegative(result.getCarryingAmountMinorUnits(), "carryingAmountMinorUnits");
    long fee =
        requireTypedNonNegative(result.getTerminationFeeMinorUnits(), "terminationFeeMinorUnits");
    long netCashflow = result.getNetCashflowMinorUnits();
    long cashIncrease =
        requireTypedNonNegative(result.getCashIncreaseMinorUnits(), "cashIncreaseMinorUnits");
    long cashDecrease =
        requireTypedNonNegative(result.getCashDecreaseMinorUnits(), "cashDecreaseMinorUnits");
    long debtIncrease =
        requireTypedNonNegative(result.getDebtIncreaseMinorUnits(), "debtIncreaseMinorUnits");
    long realizedPnl = result.getRealizedPnlMinorUnits();
    if (!result.getHasBeforePositionVersion()
        || !result.getHasAfterPositionVersion()
        || result.getBeforePositionHash() == null
        || result.getAfterPositionHash() == null) {
      throw envelopeFailure("termination receipt position evidence is missing");
    }
    long beforeVersion =
        requireTypedPositive(result.getBeforePositionVersion(), "beforePositionVersion");
    long afterVersion =
        requireTypedPositive(result.getAfterPositionVersion(), "afterPositionVersion");
    String beforeHash = requireTypedSha256(result.getBeforePositionHash(), "beforePositionHash");
    String afterHash = requireTypedSha256(result.getAfterPositionHash(), "afterPositionHash");
    try {
      if (afterVersion != Math.addExact(beforeVersion, 1L)
          || grossNotional != Math.multiplyExact(settledQuantity, referencePrice.raw())
          || grossCashflow != Math.subtractExact(grossNotional, haircut)
          || netCashflow != Math.subtractExact(grossCashflow, fee)
          || realizedPnl != Math.subtractExact(grossCashflow, carryingAmount)) {
        throw envelopeFailure("termination receipt economics or position evidence is inconsistent");
      }
      long obligation = netCashflow < 0L ? Math.negateExact(netCashflow) : 0L;
      if (cashIncrease != Math.max(netCashflow, 0L)
          || Math.addExact(cashDecrease, debtIncrease) != obligation) {
        throw envelopeFailure("termination receipt cash waterfall is inconsistent");
      }
    } catch (ArithmeticException overflow) {
      throw envelopeFailure("termination receipt arithmetic overflows", overflow);
    }
    return new TerminationReceiptViewV1(
        responseObservation,
        transactionId,
        auditBatchIdentityHash,
        transaction,
        settledQuantity,
        referencePrice,
        Money.ofMinorUnits(grossNotional),
        Money.ofMinorUnits(haircut),
        Money.ofMinorUnits(grossCashflow),
        Money.ofMinorUnits(carryingAmount),
        Money.ofMinorUnits(fee),
        Money.ofMinorUnits(netCashflow),
        Money.ofMinorUnits(cashIncrease),
        Money.ofMinorUnits(cashDecrease),
        Money.ofMinorUnits(debtIncrease),
        Money.ofMinorUnits(realizedPnl),
        beforeVersion,
        beforeHash,
        afterVersion,
        afterHash);
  }

  static void requireMutationObservationBetween(
      ObservationV1 previous, ObservationV1 next, boolean applied, boolean allowClockAdvance) {
    requireHandleAndObservation(next);
    if (!previous.generation.equals(next.generation)) {
      throw stateFenceFailure("response generation changed");
    }
    if (!allowClockAdvance && (previous.dayId != next.dayId || previous.tick != next.tick)) {
      throw stateFenceFailure("non-advance command changed day or tick");
    }
    if (!allowClockAdvance && previous.ledgerTick != next.ledgerTick) {
      throw stateFenceFailure("non-advance command changed the global ledger tick");
    }
    if (next.ledgerTick < previous.ledgerTick) {
      throw stateFenceFailure("global ledger tick regressed");
    }
    long expectedSequence;
    if (applied) {
      if (previous.sequence == Long.MAX_VALUE) {
        throw stateFenceFailure("sequence exhausted");
      }
      expectedSequence = previous.sequence + 1L;
      if (previous.stateHash.equals(next.stateHash)) {
        throw stateFenceFailure("applied mutation did not change state hash");
      }
    } else {
      expectedSequence = previous.sequence;
      if (!previous.stateHash.equals(next.stateHash)
          || previous.dayId != next.dayId
          || previous.tick != next.tick) {
        throw stateFenceFailure("non-applied command changed authoritative state");
      }
    }
    if (next.sequence != expectedSequence) {
      throw stateFenceFailure("response sequence does not match mutation status");
    }
  }

  static void requireMarketAdvanceReplayObservationBetween(
      ObservationV1 previous, ObservationV1 next) {
    requireHandleAndObservation(next);
    if (!previous.generation.equals(next.generation)
        || next.sequence < previous.sequence
        || next.ledgerTick < previous.ledgerTick
        || next.dayId < previous.dayId
        || (next.dayId == previous.dayId && next.tick < previous.tick)) {
      throw stateFenceFailure("market advance replay observation regressed or changed generation");
    }
    if (next.sequence == previous.sequence
        && (!previous.stateHash.equals(next.stateHash)
            || previous.dayId != next.dayId
            || previous.tick != next.tick
            || previous.ledgerTick != next.ledgerTick)) {
      throw stateFenceFailure("market advance replay changed state without sequence progress");
    }
    if (next.sequence > previous.sequence && previous.stateHash.equals(next.stateHash)) {
      throw stateFenceFailure("market advance replay advanced sequence without a new state hash");
    }
  }

  static void requireHandleAndObservation(ObservationV1 next) {
    if (next == null) {
      throw envelopeFailure("response observation is missing");
    }
  }

  static HostRuntimeSnapshotResultV1 typedHostRuntimeSnapshotResult(
      sxb.protocol.SxbOp122ReadHostRuntimeSnapshotResultV1T result,
      ObservationV1 observation,
      String accountId,
      String riskPolicyId) {
    if (result == null) {
      throw envelopeFailure("host runtime snapshot result is missing");
    }
    String revisionKey = requireTypedText(result.getRevisionKey(), "revisionKey");
    byte[] campaignStartConfigurationSnapshot =
        hasSnapshotPayload(result.getCampaignStartConfigurationSnapshot())
            ? wireBytes(
                result.getCampaignStartConfigurationSnapshot(),
                "campaignStartConfigurationSnapshot")
            : null;
    sxb.protocol.SxbHostSnapshotHostMarketSnapshotViewV1T marketView = result.getMarket();
    if (marketView == null) {
      throw envelopeFailure("host runtime market is missing");
    }
    String marketStateHash =
        requireTypedSha256(marketView.getStateHash(), "host runtime market stateHash");
    String primaryInstrumentId =
        requireTypedText(marketView.getPrimaryInstrumentId(), "host runtime primaryInstrumentId");
    sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T[] laneValues = marketView.getLanes();
    if (laneValues == null) {
      throw envelopeFailure("host runtime market lanes are missing");
    }
    TreeMap<String, FillStagedCommitMarketStateV1> markets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T laneValue : laneValues) {
      HostMarketLaneV1 lane = typedHostMarketLane(laneValue);
      if (markets.put(lane.instrumentId(), lane.state()) != null) {
        throw envelopeFailure("host runtime market contains a duplicate lane");
      }
    }
    FillStagedCommitMarketStateV1 primary = markets.get(primaryInstrumentId);
    if (primary == null) {
      throw envelopeFailure("host runtime primary instrument is absent from markets");
    }
    Map<String, Price> previousMarks =
        typedPriceMap(result.getPreviousCleanMarks(), "host runtime previousCleanMarks");
    Map<String, List<Price>> recentMarks =
        typedPriceListMap(result.getRecentCleanMarks(), "host runtime recentCleanMarks");
    sxb.protocol.SxbOp011AccountSnapshotResultV1T accountResult =
        asOp011AccountSnapshot(result.getAccount());
    CashTradingAccountReadViewV1 account =
        typedAccountSnapshot(accountResult, observation, accountId);
    sxb.protocol.SxbOp012OrderSnapshotResultV1T orderResult =
        asOp012OrderSnapshot(result.getOrders());
    CashTradingOrderReadViewV1 orders =
        typedOrderSnapshot(
            orderResult, observation, accountId, null, null, CashTradingOrderScopeV1.ALL);
    sxb.protocol.SxbHostSnapshotHostRiskEnvelopeV1T riskView = result.getRisk();
    if (riskView == null) {
      throw envelopeFailure("host runtime risk is missing");
    }
    RiskReadResultV1 risk =
        typedRiskRead(
            riskView.getAvailable()
                ? sxb.protocol.LiveStatus.RISK_AVAILABLE
                : sxb.protocol.LiveStatus.RISK_UNAVAILABLE,
            asOp010RiskResult(riskView.getView()),
            observation,
            accountId,
            riskPolicyId,
            true,
            null);
    sxb.protocol.SxbHostSnapshotHostAccountSummaryV1T summary = result.getAccountSummary();
    if (summary == null) {
      throw envelopeFailure("host runtime account summary is missing");
    }
    long positionValueMinorUnits =
        requireTypedNonNegative(summary.getPositionValueMinorUnits(), "positionValueMinorUnits");
    long availableToWithdrawMinorUnits =
        requireTypedNonNegative(
            summary.getAvailableToWithdrawMinorUnits(), "availableToWithdrawMinorUnits");
    ParsedCompanyProjection companies = typedCompanyProjection(result.getCompanies());
    return new HostRuntimeSnapshotResultV1(
        observation,
        revisionKey,
        campaignStartConfigurationSnapshot,
        marketStateHash,
        markets,
        primary,
        previousMarks,
        recentMarks,
        account,
        orders,
        risk,
        positionValueMinorUnits,
        availableToWithdrawMinorUnits,
        companies.states(),
        companies.byInstrument(),
        companies.newsArchive(),
        companies.industryLedger());
  }

  static Map<String, MarketDayOpenCarryV1> typedMarketDayOpenCarry(
      sxb.protocol.SxbOp160ReadMarketDayOpenCarryResultV1T result) {
    if (result == null) {
      throw envelopeFailure("market day-open carry result is missing");
    }
    sxb.protocol.SxbHostSnapshotMarketDayOpenCarryViewV1T[] lanes = result.getLanes();
    if (lanes == null) {
      throw envelopeFailure("market day-open carry lanes are missing");
    }
    TreeMap<String, MarketDayOpenCarryV1> carry = new TreeMap<String, MarketDayOpenCarryV1>();
    for (sxb.protocol.SxbHostSnapshotMarketDayOpenCarryViewV1T lane : lanes) {
      if (lane == null) {
        throw envelopeFailure("market day-open carry lane is null");
      }
      String instrumentId = requireTypedText(lane.getInstrumentId(), "instrumentId");
      String snapshotHash = requireTypedSha256(lane.getSnapshotHash(), "snapshotHash");
      Optional<ParticipantMarketContextV1> participantContext =
          lane.getParticipantContext() == null
              ? Optional.<ParticipantMarketContextV1>empty()
              : Optional.of(
                  ParticipantMarketContextTypedMappingV1.fromTyped(lane.getParticipantContext()));
      MarketDayOpenCarryV1 value =
          new MarketDayOpenCarryV1(instrumentId, snapshotHash, participantContext);
      if (carry.put(instrumentId, value) != null) {
        throw envelopeFailure("market day-open carry contains a duplicate lane");
      }
    }
    return carry;
  }

  static Optional<CompanyNewsArchiveSnapshotV1> typedCompanyNewsArchive(
      sxb.protocol.SxbOp161ReadCompanyNewsArchiveResultV1T result) {
    if (result == null || result.getArchive() == null) {
      throw envelopeFailure("company news archive result is missing");
    }
    sxb.protocol.SxbHostSnapshotCompanyNewsArchiveViewV1T archive = result.getArchive();
    sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T[] sourceEntries =
        archive.getNewsEntries();
    if (sourceEntries == null) {
      throw envelopeFailure("company news archive entries are missing");
    }
    if (!archive.getBound()) {
      return Optional.empty();
    }
    List<CompanyNewsArchiveEntryV1> entries =
        new ArrayList<CompanyNewsArchiveEntryV1>(sourceEntries.length);
    for (sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T source : sourceEntries) {
      if (source == null) {
        throw envelopeFailure("company news archive contains a null entry");
      }
      entries.add(CompanyNewsArchiveEntryV1.fromHostSnapshotEntry(source));
    }
    return Optional.of(
        CompanyNewsArchiveSnapshotV1.fromHostSnapshot(
            entries, requireTypedSha256(archive.getNewsStateHash(), "newsStateHash")));
  }

  static sxb.protocol.SxbOp011AccountSnapshotResultV1T asOp011AccountSnapshot(
      sxb.protocol.SxbAccountSnapshotAccountSnapshotResultV1T source) {
    if (source == null) {
      return null;
    }
    sxb.protocol.SxbOp011AccountSnapshotResultV1T result =
        new sxb.protocol.SxbOp011AccountSnapshotResultV1T();
    result.setAccountId(source.getAccountId());
    result.setCash(source.getCash());
    result.setPositions(source.getPositions());
    result.setOpenReservations(source.getOpenReservations());
    result.setRecentFills(source.getRecentFills());
    result.setRecentLedgerEvents(source.getRecentLedgerEvents());
    result.setRealizedPnl(source.getRealizedPnl());
    result.setUnrealizedPnlSummary(source.getUnrealizedPnlSummary());
    result.setLifecycleTerminalStatuses(source.getLifecycleTerminalStatuses());
    result.setEvidence(source.getEvidence());
    result.setDailyHistory(source.getDailyHistory());
    return result;
  }

  static sxb.protocol.SxbOp012OrderSnapshotResultV1T asOp012OrderSnapshot(
      sxb.protocol.SxbOrderSnapshotOrderSnapshotResultV1T source) {
    if (source == null) {
      return null;
    }
    sxb.protocol.SxbOp012OrderSnapshotResultV1T result =
        new sxb.protocol.SxbOp012OrderSnapshotResultV1T();
    result.setAccountId(source.getAccountId());
    result.setInstrumentId(source.getInstrumentId());
    result.setOrderId(source.getOrderId());
    result.setScope(source.getScope());
    result.setOrders(source.getOrders());
    return result;
  }

  static sxb.protocol.SxbOp010ReadRiskResultV1T asOp010RiskResult(
      sxb.protocol.SxbRiskRiskReadResultV1T source) {
    if (source == null) {
      return null;
    }
    sxb.protocol.SxbOp010ReadRiskResultV1T result = new sxb.protocol.SxbOp010ReadRiskResultV1T();
    result.setEvaluationStatus(source.getEvaluationStatus());
    result.setRiskStatus(source.getRiskStatus());
    result.setReasonCode(source.getReasonCode());
    result.setRiskPolicyId(source.getRiskPolicyId());
    result.setRiskPolicyHash(source.getRiskPolicyHash());
    result.setSnapshot(source.getSnapshot());
    result.setRiskAccountProjection(source.getRiskAccountProjection());
    result.setCircuitBreakers(source.getCircuitBreakers());
    return result;
  }

  static HostMarketLaneV1 typedHostMarketLane(
      sxb.protocol.SxbHostSnapshotHostMarketLaneViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime market lane is missing");
    }
    String instrumentId = requireTypedText(value.getInstrumentId(), "instrumentId");
    InstrumentStatus status =
        InstrumentStatus.valueOf(requireTypedText(value.getInstrumentStatus(), "instrumentStatus"));
    InstrumentAvailability availability =
        InstrumentAvailability.valueOf(requireTypedText(value.getAvailability(), "availability"));
    Price executablePrice =
        Price.ofRaw(requireTypedPositive(value.getExecutablePriceRaw(), "executablePriceRaw"));
    LiquiditySnapshot snapshot = typedLiquiditySnapshot(value.getSnapshot());
    LiquidityDayState dayState = typedLiquidityDayState(value.getDayState());
    ImpactState impactState = typedImpactState(value.getImpactState());
    Optional<ParticipantMarketContextV1> participantContext = Optional.empty();
    if (value.getParticipantContext() != null) {
      try {
        participantContext =
            Optional.of(
                ParticipantMarketContextTypedMappingV1.fromTyped(value.getParticipantContext()));
      } catch (RuntimeException failure) {
        throw envelopeFailure("participant context typed snapshot is invalid", failure);
      }
    }
    FillStagedCommitMarketStateV1 state =
        new FillStagedCommitMarketStateV1(
            snapshot,
            dayState,
            impactState,
            status,
            availability,
            executablePrice,
            participantContext);
    return new HostMarketLaneV1(instrumentId, state);
  }

  static LiquiditySnapshot typedLiquiditySnapshot(
      sxb.protocol.SxbHostSnapshotHostLiquiditySnapshotViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime liquidity snapshot is missing");
    }
    return LiquiditySnapshot.fromAuthoritativeFields(
        preciseInt(
            requireTypedPositive(value.getSchemaVersion(), "liquidity schemaVersion"),
            "schemaVersion"),
        preciseInt(
            requireTypedPositive(
                value.getCanonicalEncodingVersion(), "liquidity canonicalEncodingVersion"),
            "canonicalEncodingVersion"),
        requireTypedText(value.getInstrumentId(), "liquidity instrumentId"),
        requireTypedNonNegative(value.getTick(), "liquidity tick"),
        requireTypedNonNegative(value.getDayId(), "liquidity dayId"),
        requireTypedText(value.getGenerationId(), "liquidity generationId"),
        Price.ofRaw(requireTypedPositive(value.getCleanMarkRaw(), "cleanMarkRaw")),
        Price.ofRaw(requireTypedPositive(value.getBidRaw(), "bidRaw")),
        Price.ofRaw(requireTypedPositive(value.getAskRaw(), "askRaw")),
        RateBps.ofMinorUnits(requireTypedNonNegative(value.getSpreadBps(), "spreadBps")),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getEffectiveSpreadBps(), "effectiveSpreadBps")),
        Quantity.ofUnits(requireTypedPositive(value.getLotSizeUnits(), "lotSizeUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getBaseVolumeAtOpenUnits(), "baseVolumeAtOpenUnits")),
        Quantity.ofUnits(requireTypedNonNegative(value.getTickBudgetUnits(), "tickBudgetUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getDailyPlayerBudgetUnits(), "dailyPlayerBudgetUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(
                value.getDailyPlayerConsumedUnits(), "dailyPlayerConsumedUnits")),
        RateBps.ofMinorUnits(value.getPermanentImpact()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getTemporaryImpactCapBps(), "temporaryImpactCapBps")),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getPermanentImpactCapBps(), "permanentImpactCapBps")),
        RateBps.ofMinorUnits(value.getInventoryPressureBps()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getInventoryPressureCapBps(), "inventoryPressureCapBps")),
        requireTypedNonNegative(value.getImpactStateVersion(), "impactStateVersion"),
        requireTypedText(value.getImpactStateHash(), "impactStateHash"),
        requireTypedNonNegative(value.getLiquidityPolicyVersion(), "liquidityPolicyVersion"),
        requireTypedText(value.getLiquidityPolicyHash(), "liquidityPolicyHash"),
        requireTypedText(value.getMarketBaseSnapshotHash(), "marketBaseSnapshotHash"),
        requireTypedText(value.getParticipantOpenInputId(), "participantOpenInputId"),
        requireTypedText(value.getParticipantOpenInputHash(), "participantOpenInputHash"),
        requireTypedText(value.getParticipantLiquidityInputId(), "participantLiquidityInputId"),
        requireTypedText(value.getParticipantLiquidityInputHash(), "participantLiquidityInputHash"),
        requireTypedNonNegative(value.getStateVersion(), "stateVersion"),
        requireTypedText(value.getSnapshotHash(), "snapshotHash"));
  }

  static LiquidityDayState typedLiquidityDayState(
      sxb.protocol.SxbHostSnapshotHostLiquidityDayStateViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime liquidity day state is missing");
    }
    return LiquidityDayState.fromAuthoritativeFields(
        preciseInt(
            requireTypedPositive(value.getSchemaVersion(), "day state schemaVersion"),
            "schemaVersion"),
        preciseInt(
            requireTypedPositive(
                value.getCanonicalEncodingVersion(), "day state canonicalEncodingVersion"),
            "canonicalEncodingVersion"),
        requireTypedText(value.getInstrumentId(), "day state instrumentId"),
        requireTypedNonNegative(value.getDayId(), "day state dayId"),
        requireTypedText(value.getGenerationId(), "day state generationId"),
        requireTypedNonNegative(value.getLiquidityPolicyVersion(), "liquidityPolicyVersion"),
        requireTypedText(value.getLiquidityPolicyHash(), "liquidityPolicyHash"),
        requireTypedText(value.getParticipantOpenInputId(), "participantOpenInputId"),
        requireTypedText(value.getParticipantOpenInputHash(), "participantOpenInputHash"),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getBaseVolumeAtOpenUnits(), "baseVolumeAtOpenUnits")),
        preciseInt(requireTypedPositive(value.getTicksPerDay(), "ticksPerDay"), "ticksPerDay"),
        requireTypedNonNegative(
            value.getTickAllocationPolicyVersion(), "tickAllocationPolicyVersion"),
        requireTypedText(value.getTickAllocationPolicyHash(), "tickAllocationPolicyHash"),
        typedQuantities(value.getTickCumulativeBudgetUnits(), "tickCumulativeBudgetUnits"),
        typedQuantities(value.getTickBudgetUnits(), "tickBudgetUnits"),
        requireTypedText(value.getTickAllocationCurveHash(), "tickAllocationCurveHash"),
        RatePpm.ofUnitInterval(
            requireTypedNonNegative(
                value.getEffectivePlayerParticipationPpm(), "effectivePlayerParticipationPpm")),
        Quantity.ofUnits(
            requireTypedNonNegative(value.getDailyPlayerBudgetUnits(), "dailyPlayerBudgetUnits")),
        Quantity.ofUnits(
            requireTypedNonNegative(
                value.getDailyPlayerConsumedUnits(), "dailyPlayerConsumedUnits")),
        typedQuantities(value.getTickConsumedUnits(), "tickConsumedUnits"),
        requireTypedNonNegative(value.getTickCursor(), "tickCursor"),
        requireTypedNonNegative(value.getLastCommittedFillSeq(), "lastCommittedFillSeq"),
        requireTypedNonNegative(value.getStateVersion(), "stateVersion"),
        requireTypedText(value.getLiquidityDayStateHash(), "liquidityDayStateHash"));
  }

  static ImpactState typedImpactState(sxb.protocol.SxbHostSnapshotHostImpactStateViewV1T value) {
    if (value == null) {
      throw envelopeFailure("host runtime impact state is missing");
    }
    return ImpactState.fromAuthoritativeFields(
        preciseInt(
            requireTypedPositive(value.getSchemaVersion(), "impact schemaVersion"),
            "schemaVersion"),
        preciseInt(
            requireTypedPositive(
                value.getCanonicalEncodingVersion(), "impact canonicalEncodingVersion"),
            "canonicalEncodingVersion"),
        requireTypedText(value.getInstrumentId(), "impact instrumentId"),
        RateBps.ofMinorUnits(value.getPermanentImpact()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getPermanentImpactCapBps(), "permanentImpactCapBps")),
        RateBps.ofMinorUnits(value.getInventoryPressureBps()),
        RateBps.ofMinorUnits(
            requireTypedNonNegative(value.getInventoryPressureCapBps(), "inventoryPressureCapBps")),
        Optional.ofNullable(
            nullableTypedNonBlank(value.getLastPressureInputHash(), "lastPressureInputHash")),
        Optional.ofNullable(
            nullableTypedNonBlank(value.getLastPressureFillId(), "lastPressureFillId")),
        requireTypedNonNegative(value.getLastDecayTick(), "lastDecayTick"),
        requireTypedNonNegative(value.getLastFillSeq(), "lastFillSeq"),
        requireTypedText(value.getMathAlgorithmVersion(), "mathAlgorithmVersion"),
        requireTypedNonNegative(value.getStateVersion(), "stateVersion"),
        requireTypedText(value.getImpactStateHash(), "impactStateHash"));
  }

  static List<Quantity> typedQuantities(long[] values, String label) {
    if (values == null) {
      throw envelopeFailure(label + " are missing");
    }
    List<Quantity> result = new ArrayList<Quantity>(values.length);
    for (long value : values) {
      result.add(Quantity.ofUnits(requireTypedNonNegative(value, label)));
    }
    return result;
  }

  static Map<String, Price> typedPriceMap(sxb.protocol.SxbMapEntryLongV1T[] entries, String label) {
    if (entries == null) {
      throw envelopeFailure(label + " is missing");
    }
    TreeMap<String, Price> result = new TreeMap<String, Price>();
    for (sxb.protocol.SxbMapEntryLongV1T entry : entries) {
      if (entry == null) {
        throw envelopeFailure(label + " contains a null entry");
      }
      String key = requireTypedText(entry.getKey(), label + " key");
      Price price = Price.ofRaw(requireTypedPositive(entry.getValue(), label + " value"));
      if (result.put(key, price) != null) {
        throw envelopeFailure(label + " contains a duplicate key");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  static Map<String, List<Price>> typedPriceListMap(
      sxb.protocol.SxbMapEntryArrayLongV1T[] entries, String label) {
    if (entries == null) {
      throw envelopeFailure(label + " is missing");
    }
    TreeMap<String, List<Price>> result = new TreeMap<String, List<Price>>();
    for (sxb.protocol.SxbMapEntryArrayLongV1T entry : entries) {
      if (entry == null || entry.getValue() == null) {
        throw envelopeFailure(label + " contains an incomplete entry");
      }
      String key = requireTypedText(entry.getKey(), label + " key");
      List<Price> prices = new ArrayList<Price>(entry.getValue().length);
      for (long value : entry.getValue()) {
        prices.add(Price.ofRaw(requireTypedPositive(value, label + " value")));
      }
      if (result.put(key, Collections.unmodifiableList(prices)) != null) {
        throw envelopeFailure(label + " contains a duplicate key");
      }
    }
    return Collections.unmodifiableMap(result);
  }

  static ParsedCompanyProjection typedCompanyProjection(
      sxb.protocol.SxbHostSnapshotHostCompaniesViewV1T value) {
    if (value == null || value.getStates() == null || value.getNewsEntries() == null) {
      throw envelopeFailure("host runtime companies view is incomplete");
    }
    List<CompanyLifecycleStateV1> states =
        new ArrayList<CompanyLifecycleStateV1>(value.getStates().length);
    TreeMap<String, CompanyLifecycleStateV1> byInstrument =
        new TreeMap<String, CompanyLifecycleStateV1>();
    for (sxb.protocol.SxbHostSnapshotHostCompanyLifecycleStateViewV1T stateValue :
        value.getStates()) {
      ParsedCompanyState parsed = typedCompanyLifecycleState(stateValue);
      states.add(parsed.state());
      if (byInstrument.put(parsed.instrumentId(), parsed.state()) != null) {
        throw envelopeFailure("host runtime companies contain a duplicate instrument");
      }
    }
    List<CompanyNewsArchiveEntryV1> news =
        new ArrayList<CompanyNewsArchiveEntryV1>(value.getNewsEntries().length);
    for (sxb.protocol.SxbHostSnapshotHostCompanyNewsEntryViewV1T newsValue :
        value.getNewsEntries()) {
      news.add(CompanyNewsArchiveEntryV1.fromHostSnapshotEntry(newsValue));
    }
    Optional<IndustryDisruptionLedgerSnapshotV1> ledger =
        value.getIndustryDisruption() == null
            ? Optional.<IndustryDisruptionLedgerSnapshotV1>empty()
            : Optional.of(typedIndustryDisruptionLedger(value.getIndustryDisruption()));
    Optional<CompanyNewsArchiveSnapshotV1> archive =
        value.getBound() && value.getNewsStateHash() != null && !value.getNewsStateHash().isEmpty()
            ? Optional.of(
                CompanyNewsArchiveSnapshotV1.fromHostSnapshot(news, value.getNewsStateHash()))
            : Optional.<CompanyNewsArchiveSnapshotV1>empty();
    return new ParsedCompanyProjection(
        Collections.unmodifiableList(states),
        Collections.unmodifiableMap(byInstrument),
        archive,
        ledger);
  }

  static ParsedCompanyState typedCompanyLifecycleState(
      sxb.protocol.SxbHostSnapshotHostCompanyLifecycleStateViewV1T value) {
    if (value == null || value.getIdentity() == null) {
      throw envelopeFailure("host runtime company lifecycle state is incomplete");
    }
    sxb.protocol.SxbHostSnapshotHostCompanyIdentityViewV1T identityValue = value.getIdentity();
    Optional<CompanyCatalogOriginV1> origin = Optional.empty();
    if (identityValue.getCatalogOrigin() != null) {
      sxb.protocol.SxbHostSnapshotHostCompanyCatalogOriginViewV1T source =
          identityValue.getCatalogOrigin();
      origin =
          Optional.of(
              new CompanyCatalogOriginV1(
                  requireTypedText(source.getSourceModId(), "sourceModId"),
                  requireTypedText(source.getFactionId(), "factionId"),
                  requireTypedText(source.getCategoryId(), "categoryId"),
                  requireTypedText(source.getProfileId(), "profileId")));
    }
    CompanyIdentityV1 identity =
        CompanyIdentityV1.fromCanonicalFields(
            requireTypedText(identityValue.getCompanyId(), "companyId"),
            enumFromSchemaCode(
                CompanyAggregationKindV1.class,
                sxb.protocol.SxbEnumCoreCompanyAggregationKindV1.names,
                identityValue.getAggregationKind(),
                "company aggregationKind"),
            requireTypedText(identityValue.getFactionId(), "factionId"),
            requireTypedText(identityValue.getNormalizedSector(), "normalizedSector"),
            Optional.ofNullable(
                nullableTypedNonBlank(
                    identityValue.getIndependentMarketId(), "independentMarketId")),
            requireTypedNonNegative(identityValue.getGeneration(), "generation"),
            requireTypedText(identityValue.getDisplayNameKey(), "displayNameKey"),
            origin);
    List<String> coveredMarketIds =
        typedStringList(value.getCoveredMarketIds(), "coveredMarketIds");
    List<String> missingMarketIds =
        typedStringList(value.getMissingMarketIds(), "missingMarketIds");
    if (value.getMarketObservations() == null || value.getBlockers() == null) {
      throw envelopeFailure("host runtime company collections are missing");
    }
    List<CompanyMarketObservationV1> observations =
        new ArrayList<CompanyMarketObservationV1>(value.getMarketObservations().length);
    for (sxb.protocol.SxbHostSnapshotHostCompanyMarketObservationViewV1T item :
        value.getMarketObservations()) {
      if (item == null) {
        throw envelopeFailure("host runtime company market observation is missing");
      }
      observations.add(
          CompanyMarketObservationV1.fromAuthoritativeFields(
              requireTypedText(item.getMarketId(), "marketId"),
              requireTypedText(item.getMarketInstanceId(), "marketInstanceId"),
              requireTypedText(item.getMarketFingerprintHash(), "marketFingerprintHash"),
              Optional.ofNullable(
                  nullableTypedNonBlank(item.getOwnerFactionId(), "ownerFactionId")),
              enumFromSchemaCode(
                  CompanyMarketOwnership.class,
                  sxb.protocol.SxbEnumCoreCompanyMarketOwnershipV1.names,
                  item.getOwnership(),
                  "company market ownership"),
              enumFromSchemaCode(
                  CompanyMarketVisibility.class,
                  sxb.protocol.SxbEnumCoreCompanyMarketVisibilityV1.names,
                  item.getVisibility(),
                  "company market visibility"),
              requireTypedText(item.getNormalizedSector(), "normalizedSector"),
              item.getSectorClassified(),
              RatePpm.ofUnitInterval(requireTypedNonNegative(item.getCoveragePpm(), "coveragePpm")),
              requireTypedNonNegative(item.getEconomicFlowProxy(), "economicFlowProxy"),
              requireTypedNonNegative(item.getAssetProxy(), "assetProxy"),
              item.getReadable(),
              item.getActiveEconomy(),
              requireTypedNonNegative(item.getMarketGeneration(), "marketGeneration"),
              item.getReplacementEvidence()));
    }
    Set<CompanyLifecycleBlockerV1> blockers = new LinkedHashSet<CompanyLifecycleBlockerV1>();
    for (int code : value.getBlockers()) {
      blockers.add(
          enumFromSchemaCode(
              CompanyLifecycleBlockerV1.class,
              sxb.protocol.SxbEnumCoreCompanyLifecycleBlockerV1.names,
              code,
              "company lifecycle blocker"));
    }
    CompanyLifecycleStateV1 state =
        CompanyLifecycleStateV1.fromAuthoritativeFieldsWithMobile(
            identity,
            enumFromSchemaCode(
                MarketExistence.class,
                sxb.protocol.SxbEnumCoreMarketExistenceV1.names,
                value.getMarketExistence(),
                "company market existence"),
            enumFromSchemaCode(
                ObservationQuality.class,
                sxb.protocol.SxbEnumCoreObservationQualityV1.names,
                value.getObservationQuality(),
                "company observation quality"),
            enumFromSchemaCode(
                HistoryMaturity.class,
                sxb.protocol.SxbEnumCoreHistoryMaturityV1.names,
                value.getHistoryMaturity(),
                "company history maturity"),
            enumFromSchemaCode(
                OwnershipReview.class,
                sxb.protocol.SxbEnumCoreOwnershipReviewV1.names,
                value.getOwnershipReview(),
                "company ownership review"),
            enumFromSchemaCode(
                InstrumentLifecycle.class,
                sxb.protocol.SxbEnumCoreInstrumentLifecycleV1.names,
                value.getInstrumentLifecycle(),
                "company instrument lifecycle"),
            value.getListed(),
            requireTypedNonNegative(value.getLifecycleVersion(), "lifecycleVersion"),
            preciseInt(value.getValidObservationWindows(), "validObservationWindows"),
            preciseInt(
                value.getConsecutiveCompletePresentScans(), "consecutiveCompletePresentScans"),
            preciseInt(
                value.getConsecutiveCompleteMissingScans(), "consecutiveCompleteMissingScans"),
            preciseInt(value.getConsecutiveRebirthScans(), "consecutiveRebirthScans"),
            preciseInt(
                value.getConsecutiveOwnershipStableScans(), "consecutiveOwnershipStableScans"),
            preciseInt(value.getConsecutiveBelowDelistScans(), "consecutiveBelowDelistScans"),
            value.getLastValidObservationGameDay(),
            Optional.ofNullable(
                nullableTypedNonBlank(
                    value.getLastSourceObservationHash(), "lastSourceObservationHash")),
            requireTypedText(value.getMarketFingerprintSetHash(), "marketFingerprintSetHash"),
            requireTypedText(value.getOwnershipEvidenceHash(), "ownershipEvidenceHash"),
            RatePpm.ofUnitInterval(requireTypedNonNegative(value.getCoveragePpm(), "coveragePpm")),
            requireTypedNonNegative(value.getEconomicFlowProxy(), "economicFlowProxy"),
            requireTypedNonNegative(value.getAssetProxy(), "assetProxy"),
            requireTypedNonNegative(value.getMobileEconomicFlowProxy(), "mobileEconomicFlowProxy"),
            requireTypedNonNegative(value.getMobileAssetProxy(), "mobileAssetProxy"),
            coveredMarketIds,
            observations,
            new TreeSet<String>(missingMarketIds),
            blockers,
            requireTypedText(value.getPolicyHash(), "policyHash"),
            requireTypedText(value.getStateHash(), "stateHash"));
    return new ParsedCompanyState(requireTypedText(value.getInstrumentId(), "instrumentId"), state);
  }

  static IndustryDisruptionLedgerSnapshotV1 typedIndustryDisruptionLedger(
      sxb.protocol.SxbHostSnapshotHostIndustryDisruptionLedgerViewV1T value) {
    if (value == null || value.getFacilities() == null) {
      throw envelopeFailure("host runtime industry disruption ledger is incomplete");
    }
    List<IndustryDisruptionFacilityEvidenceV1> facilities =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(value.getFacilities().length);
    for (sxb.protocol.SxbHostSnapshotHostIndustryDisruptionFacilityViewV1T facility :
        value.getFacilities()) {
      if (facility == null) {
        throw envelopeFailure("host runtime disruption facility is missing");
      }
      facilities.add(
          IndustryDisruptionFacilityEvidenceV1.of(
              requireTypedText(facility.getFacilityId(), "facilityId"),
              facility.getHasMonthlyIncomeMinorUnits()
                  ? OptionalLong.of(facility.getMonthlyIncomeMinorUnits())
                  : OptionalLong.empty(),
              facility.getHasRemainingDisruptedDaysMilli()
                  ? OptionalLong.of(facility.getRemainingDisruptedDaysMilli())
                  : OptionalLong.empty(),
              facility.getHasPermanentDamageMinorUnits()
                  ? OptionalLong.of(facility.getPermanentDamageMinorUnits())
                  : OptionalLong.empty(),
              facility.getHasRestartCostMinorUnits()
                  ? OptionalLong.of(facility.getRestartCostMinorUnits())
                  : OptionalLong.empty(),
              facility.getFunctional(),
              facility.getDisrupted()));
    }
    return IndustryDisruptionLedgerSnapshotV1.fromAuthoritativeFields(
        value.getLastGameDay(),
        requireTypedText(value.getObservationHash(), "observationHash"),
        facilities,
        requireTypedText(value.getStateHash(), "stateHash"));
  }

  static String nullableTypedNonBlank(String value, String label) {
    if (value == null) {
      return null;
    }
    if (value.trim().isEmpty()) {
      throw envelopeFailure(label + " must not be blank");
    }
    return value;
  }

  static <E extends Enum<E>> E enumFromSchemaCode(
      Class<E> type, String[] names, int code, String label) {
    if (names == null || code < 0 || code >= names.length) {
      throw envelopeFailure(label + " code is unsupported: " + code);
    }
    String generated = names[code];
    StringBuilder javaName = new StringBuilder(generated.length() + 4);
    for (int index = 0; index < generated.length(); index++) {
      char current = generated.charAt(index);
      if (index > 0 && Character.isUpperCase(current)) {
        javaName.append('_');
      }
      javaName.append(Character.toUpperCase(current));
    }
    try {
      return Enum.valueOf(type, javaName.toString());
    } catch (IllegalArgumentException failure) {
      throw envelopeFailure(label + " code is unsupported: " + generated, failure);
    }
  }

  static HostRuntimePriceHistoryResultV1 typedHostRuntimePriceHistoryResult(
      sxb.protocol.SxbOp124ReadHostRuntimePriceHistoryResultV1T result,
      ObservationV1 observation,
      String instrumentId,
      int maximumSamples) {
    if (result == null) {
      throw envelopeFailure("host runtime price history result is missing");
    }
    if (!instrumentId.equals(requireTypedText(result.getInstrumentId(), "instrumentId"))) {
      throw envelopeFailure("host runtime price history instrument differs from request");
    }
    sxb.protocol.SxbHostSnapshotHostPriceSampleViewV1T[] values = result.getSamples();
    if (values == null) {
      throw envelopeFailure("host runtime price history samples are missing");
    }
    List<CommittedPriceSampleV1> samples = new ArrayList<CommittedPriceSampleV1>();
    for (sxb.protocol.SxbHostSnapshotHostPriceSampleViewV1T value : values) {
      if (value == null) {
        throw envelopeFailure("host runtime price sample is missing");
      }
      long dayId = requireTypedNonNegative(value.getDayId(), "dayId");
      long tick = requireTypedNonNegative(value.getTick(), "tick");
      long priceRaw = requireTypedPositive(value.getPriceRaw(), "priceRaw");
      long volume =
          requireTypedNonNegative(
              value.getMarketActivityVolumeUnits(), "marketActivityVolumeUnits");
      boolean hasHigh = value.getHasSessionHighRaw();
      boolean hasLow = value.getHasSessionLowRaw();
      boolean hasOpen = value.getHasSessionOpenRaw();
      if (hasHigh != hasLow) {
        throw envelopeFailure(
            "host runtime price sample session high and low must be provided together");
      }
      if (hasOpen && !hasHigh) {
        throw envelopeFailure(
            "host runtime price sample session open requires session high and low");
      }
      long sessionHigh = 0L;
      long sessionLow = 0L;
      long sessionOpen = 0L;
      if (hasHigh) {
        sessionHigh = requireTypedPositive(value.getSessionHighRaw(), "sessionHighRaw");
        sessionLow = requireTypedPositive(value.getSessionLowRaw(), "sessionLowRaw");
        if (hasOpen) {
          sessionOpen = requireTypedPositive(value.getSessionOpenRaw(), "sessionOpenRaw");
        }
      }
      samples.add(
          new CommittedPriceSampleV1(
              dayId, tick, Price.ofRaw(priceRaw), volume, sessionOpen, sessionHigh, sessionLow));
    }
    if (samples.size() > maximumSamples) {
      throw envelopeFailure("host runtime price history returned more than requested");
    }
    return new HostRuntimePriceHistoryResultV1(observation, Collections.unmodifiableList(samples));
  }

  static TerminationSettlementResultV1 typedNpcTerminationReceipt(
      sxb.protocol.SxbOp123ExecuteNpcTerminationResultV1T payload,
      int status,
      String accountId,
      String instrumentId,
      String idempotencyKey) {
    if (payload == null) {
      throw envelopeFailure("NPC termination result is missing");
    }
    if (!accountId.equals(requireTypedText(payload.getAccountId(), "accountId"))
        || !instrumentId.equals(requireTypedText(payload.getInstrumentId(), "instrumentId"))
        || !idempotencyKey.equals(
            requireTypedText(payload.getIdempotencyKey(), "idempotencyKey"))) {
      throw envelopeFailure("NPC termination receipt differs from its request");
    }
    boolean applied = status == sxb.protocol.LiveStatus.APPLIED;
    boolean replayed = status == sxb.protocol.LiveStatus.REPLAYED;
    if (applied || replayed) {
      if (payload.getPriceRecordSnapshot() == null
          || payload.getPlanSnapshot() == null
          || payload.getQuoteSnapshot() == null
          || payload.getBatchSnapshot() == null
          || payload.getCashflowSnapshot() == null
          || payload.getQueueSnapshot() == null
          || payload.getLedgerTransactionSnapshot() == null) {
        throw envelopeFailure("NPC termination success snapshots are incomplete");
      }
      final TerminationPriceRecordV1 record;
      final TerminationExecutionPlanV1 plan;
      final TerminationLiquidityQuoteV1 quote;
      final TerminationExecutionBatchV1 batch;
      final SettlementCashflowV1 cashflow;
      final TerminationExecutionQueueV1 queue;
      final LedgerTransaction ledgerTransaction;
      try {
        record = typedTerminationPriceRecordSnapshot(payload.getPriceRecordSnapshot());
        plan = typedTerminationExecutionPlanSnapshot(payload.getPlanSnapshot(), record);
        quote = typedTerminationLiquidityQuoteSnapshot(payload.getQuoteSnapshot(), plan, record);
        batch = typedTerminationExecutionBatchSnapshot(payload.getBatchSnapshot(), plan, quote);
        cashflow =
            typedTerminationSettlementCashflowSnapshot(
                payload.getCashflowSnapshot(), plan, record, quote);
        queue = typedTerminationExecutionQueueSnapshot(payload.getQueueSnapshot(), plan, record);
        ledgerTransaction =
            typedLedgerTransactionWireV1(
                payload.getLedgerTransactionSnapshot(),
                "termination receipt ledgerTransactionSnapshot");
      } catch (RuntimeException failure) {
        throw envelopeFailure("NPC termination typed snapshot is invalid", failure);
      }
      if (!record.instrumentId().equals(instrumentId)
          || !batch.accountId().equals(accountId)
          || !cashflow.accountId().equals(accountId)
          || !queue.accountId().equals(accountId)
          || !batch.settlementCashflowId().equals(cashflow.cashflowId())
          || !batch.cashflowPayloadHash().equals(cashflow.cashflowPayloadHash())
          || !batch.ledgerTransactionId().equals(ledgerTransaction.transactionId())
          || !cashflow.ledgerTransaction().equals(ledgerTransaction)
          || !cashflow
              .terminationBatchIdentityHash()
              .equals(batch.terminationBatchIdentityHash())) {
        throw envelopeFailure("NPC termination snapshot references do not close");
      }
      sxb.protocol.SxbTerminationTerminationCompanySettlementViewV1T companySettlement =
          payload.getCompanySettlement();
      if (companySettlement != null) {
        if (!cashflow
                .cashflowId()
                .equals(requireTypedText(companySettlement.getCashflowId(), "cashflowId"))
            || !cashflow
                .cashflowPayloadHash()
                .equals(
                    requireTypedSha256(
                        companySettlement.getCashflowPayloadHash(), "cashflowPayloadHash"))
            || cashflow.settlementGameDay() != companySettlement.getSettlementGameDay()
            || !isLowerHex64(
                requireTypedSha256(
                    companySettlement.getExpectedCompanyStateHash(), "expectedCompanyStateHash"))) {
          throw envelopeFailure("NPC termination company settlement is inconsistent");
        }
      }
      validateOptionalTypedSha256(
          payload.getTerminationEventsStateHash(), "terminationEventsStateHash");
      validateOptionalTypedSha256(
          payload.getTerminationStoreStateHash(), "terminationStoreStateHash");
      validateOptionalTypedSha256(payload.getCompanyDayStateHash(), "companyDayStateHash");
      return applied
          ? TerminationSettlementResultV1.applied(batch, cashflow, queue)
          : TerminationSettlementResultV1.replayed(batch, cashflow, queue);
    }
    if (payload.getPriceRecordSnapshot() != null
        || payload.getPlanSnapshot() != null
        || payload.getQuoteSnapshot() != null
        || payload.getBatchSnapshot() != null
        || payload.getCashflowSnapshot() != null
        || payload.getQueueSnapshot() != null
        || payload.getLedgerTransactionSnapshot() != null) {
      throw envelopeFailure("NPC termination failure response contains success snapshots");
    }
    if (status == sxb.protocol.LiveStatus.CONFLICT) {
      return TerminationSettlementResultV1.conflict();
    }
    if (status == sxb.protocol.LiveStatus.RECOVERY_REQUIRED) {
      return TerminationSettlementResultV1.recoveryRequired(
          requireTypedText(payload.getRecoveryEvidence(), "recoveryEvidence"));
    }
    org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1 reason =
        org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1.valueOf(
            requireTypedText(payload.getReasonCode(), "reasonCode"));
    return status == sxb.protocol.LiveStatus.DEFERRED
        ? TerminationSettlementResultV1.deferred(reason)
        : TerminationSettlementResultV1.rejected(reason);
  }

  private static TerminationPriceSampleV1 typedTerminationPriceSampleSnapshot(
      sxb.protocol.SxbTerminationPriceSampleSnapshotV1T value, int index) {
    if (value == null) {
      throw envelopeFailure("termination price sample[" + index + "] is missing");
    }
    String label = "termination price sample[" + index + "]";
    try {
      return new TerminationPriceSampleV1(
          requireTypedText(value.getSnapshotId(), label + ".snapshotId"),
          requireTypedNonNegative(value.getGameDay(), label + ".gameDay"),
          Price.ofRaw(value.getRawValueRaw()),
          Price.ofRaw(value.getAdjustedValueRaw()),
          RatePpm.ofUnitInterval(value.getEffectiveWeightPpm()),
          requireTypedSha256(value.getSourceHash(), label + ".sourceHash"),
          TerminationPriceSampleStatusV1.valueOf(
              requireTypedText(value.getCertificationStatus(), label + ".certificationStatus")));
    } catch (RuntimeException failure) {
      throw envelopeFailure(label + " is invalid", failure);
    }
  }

  private static TerminationPriceRecordV1 typedTerminationPriceRecordSnapshot(
      sxb.protocol.SxbTerminationPriceRecordSnapshotV1T value) {
    if (value == null) {
      throw envelopeFailure("termination price record snapshot is missing");
    }
    try {
      sxb.protocol.SxbTerminationPriceSampleSnapshotV1T[] sampleViews = value.getSamples();
      if (sampleViews == null) {
        throw envelopeFailure("termination price record samples are missing");
      }
      List<TerminationPriceSampleV1> samples =
          new ArrayList<TerminationPriceSampleV1>(sampleViews.length);
      for (int index = 0; index < sampleViews.length; index++) {
        TerminationPriceSampleV1 sample =
            typedTerminationPriceSampleSnapshot(sampleViews[index], index);
        if (!samples.isEmpty()) {
          TerminationPriceSampleV1 previous = samples.get(samples.size() - 1);
          int dayOrder = Long.compare(previous.gameDay(), sample.gameDay());
          if (dayOrder > 0
              || (dayOrder == 0 && previous.snapshotId().compareTo(sample.snapshotId()) >= 0)) {
            throw envelopeFailure("termination price samples are not strictly sorted and unique");
          }
        }
        samples.add(sample);
      }
      if (!value.getHasCertifiedMedianRaw() && value.getCertifiedMedianRaw() != 0L) {
        throw envelopeFailure("termination price certifiedMedianRaw must be zero when absent");
      }
      Price certifiedMedian =
          value.getHasCertifiedMedianRaw() ? Price.ofRaw(value.getCertifiedMedianRaw()) : null;
      String referenceBasisText =
          nullableTypedNonBlank(value.getReferenceBasis(), "termination price referenceBasis");
      TerminationReferenceBasisV1 referenceBasis =
          referenceBasisText == null
              ? null
              : TerminationReferenceBasisV1.valueOf(referenceBasisText);
      if (!value.getHasCertifiedTick() && value.getCertifiedTick() != 0L) {
        throw envelopeFailure("termination price certifiedTick must be zero when absent");
      }
      long certifiedTick =
          value.getHasCertifiedTick()
              ? requireTypedNonNegative(value.getCertifiedTick(), "termination price certifiedTick")
              : -1L;
      TerminationPriceRecordV1 record =
          new TerminationPriceRecordV1(
              requireTypedText(value.getRecordSeriesId(), "termination price recordSeriesId"),
              preciseInt(value.getRecordVersion(), "termination price recordVersion"),
              requireTypedText(value.getRecordId(), "termination price recordId"),
              requireTypedText(value.getIdempotencyKey(), "termination price idempotencyKey"),
              requireTypedText(value.getInstrumentId(), "termination price instrumentId"),
              requireTypedText(
                  value.getTerminationEventId(), "termination price terminationEventId"),
              TerminationKindV1.valueOf(
                  requireTypedText(
                      value.getTerminationKind(), "termination price terminationKind")),
              TerminationValueKindV1.valueOf(
                  requireTypedText(value.getValueKind(), "termination price valueKind")),
              requireTypedNonNegative(value.getGameDay(), "termination price gameDay"),
              requireTypedNonNegative(
                  value.getCollectionEndGameDay(), "termination price collectionEndGameDay"),
              preciseInt(value.getTargetWindowDays(), "termination price targetWindowDays"),
              preciseInt(value.getMinimumCertifiedDays(), "termination price minimumCertifiedDays"),
              preciseInt(
                  value.getMaxLatestSnapshotAgeDays(),
                  "termination price maxLatestSnapshotAgeDays"),
              preciseInt(
                  value.getMaxDeferredCollectionDays(),
                  "termination price maxDeferredCollectionDays"),
              Price.ofRaw(value.getPriceQuantumRaw()),
              requireTypedText(value.getPolicyId(), "termination price policyId"),
              preciseInt(value.getPolicyVersion(), "termination price policyVersion"),
              requireTypedSha256(value.getPolicyHash(), "termination price policyHash"),
              requireTypedText(value.getAlgorithmVersion(), "termination price algorithmVersion"),
              TerminationMedianRuleV1.valueOf(
                  requireTypedText(value.getMedianRule(), "termination price medianRule")),
              samples,
              requireTypedSha256(value.getSampleWindowHash(), "termination price sampleWindowHash"),
              certifiedMedian,
              referenceBasis,
              requireTypedNonNegative(
                  value.getStateGeneration(), "termination price stateGeneration"),
              TerminationPriceStatusV1.valueOf(
                  requireTypedText(value.getStatus(), "termination price status")),
              TerminationPriceReasonCodeV1.valueOf(
                  requireTypedText(value.getReasonCode(), "termination price reasonCode")),
              nullableTypedNonBlank(
                  value.getSupersedesRecordId(), "termination price supersedesRecordId"),
              requireTypedNonNegative(value.getCreatedTick(), "termination price createdTick"),
              certifiedTick);
      if (!record
          .recordHash()
          .equals(requireTypedSha256(value.getRecordHash(), "termination price recordHash"))) {
        throw envelopeFailure("termination price record hash is inconsistent");
      }
      return record;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination price record snapshot is invalid", failure);
    }
  }

  private static TerminationFeePolicyV1 typedTerminationFeePolicySnapshot(
      sxb.protocol.SxbTerminationFeePolicySnapshotV1T value) {
    if (value == null) {
      throw envelopeFailure("termination fee policy snapshot is missing");
    }
    try {
      TerminationFeePolicyV1 policy =
          new TerminationFeePolicyV1(
              requireTypedText(value.getFeePolicyId(), "termination feePolicyId"),
              preciseInt(value.getFeePolicyVersion(), "termination feePolicyVersion"),
              RatePpm.ofUnitInterval(value.getSettlementFeeRatePpm()),
              Money.ofMinorUnits(value.getFixedFeeMinorUnits()),
              RateBps.ofMinorUnits(value.getExplicitHaircutMinorUnits()));
      if (!policy
          .feePolicyHash()
          .equals(requireTypedSha256(value.getFeePolicyHash(), "termination feePolicyHash"))) {
        throw envelopeFailure("termination fee policy hash is inconsistent");
      }
      return policy;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination fee policy snapshot is invalid", failure);
    }
  }

  private static TerminationExecutionPlanV1 typedTerminationExecutionPlanSnapshot(
      sxb.protocol.SxbTerminationExecutionPlanSnapshotV1T value, TerminationPriceRecordV1 record) {
    if (value == null) {
      throw envelopeFailure("termination execution plan snapshot is missing");
    }
    try {
      TerminationFeePolicyV1 feePolicy = typedTerminationFeePolicySnapshot(value.getFeePolicy());
      TerminationExecutionPlanV1 plan =
          new TerminationExecutionPlanV1(
              requireTypedText(value.getPlanId(), "termination planId"),
              requireTypedText(value.getIdempotencyKey(), "termination plan idempotencyKey"),
              preciseInt(value.getPlanPolicyVersion(), "termination planPolicyVersion"),
              record,
              feePolicy,
              requireTypedText(
                  value.getSettlementBudgetPolicyId(), "termination settlementBudgetPolicyId"),
              preciseInt(
                  value.getSettlementQueuePolicyVersion(),
                  "termination settlementQueuePolicyVersion"),
              requireTypedSha256(
                  value.getSettlementBudgetPolicyHash(), "termination settlementBudgetPolicyHash"),
              requireTypedNonNegative(value.getIssuedTick(), "termination plan issuedTick"),
              requireTypedNonNegative(
                  value.getStateGeneration(), "termination plan stateGeneration"));
      if (!plan.terminationPriceRecordId()
              .equals(
                  requireTypedText(
                      value.getTerminationPriceRecordId(), "termination plan priceRecordId"))
          || !plan.planHash()
              .equals(requireTypedSha256(value.getPlanHash(), "termination planHash"))) {
        throw envelopeFailure(
            "termination execution plan hash or record reference is inconsistent");
      }
      return plan;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination execution plan snapshot is invalid", failure);
    }
  }

  private static TerminationLiquidityQuoteV1 typedTerminationLiquidityQuoteSnapshot(
      sxb.protocol.SxbTerminationLiquidityQuoteSnapshotV1T value,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record) {
    if (value == null) {
      throw envelopeFailure("termination liquidity quote snapshot is missing");
    }
    try {
      TerminationLiquidityQuoteV1 quote =
          new TerminationLiquidityQuoteV1(
              requireTypedText(value.getQuoteId(), "termination quoteId"),
              requireTypedText(value.getIdempotencyKey(), "termination quote idempotencyKey"),
              requireTypedText(value.getPlanId(), "termination quote planId"),
              requireTypedSha256(value.getPlanHash(), "termination quote planHash"),
              requireTypedText(value.getAccountId(), "termination quote accountId"),
              requireTypedText(value.getInstrumentId(), "termination quote instrumentId"),
              requireTypedText(
                  value.getTerminationEventId(), "termination quote terminationEventId"),
              requireTypedSha256(
                  value.getTerminationEventHash(), "termination quote terminationEventHash"),
              requireTypedText(
                  value.getTerminationPriceRecordId(), "termination quote priceRecordId"),
              requireTypedText(value.getRecordSeriesId(), "termination quote recordSeriesId"),
              preciseInt(value.getRecordVersion(), "termination quote recordVersion"),
              requireTypedSha256(value.getRecordHash(), "termination quote recordHash"),
              requireTypedNonNegative(value.getGameDay(), "termination quote gameDay"),
              requireTypedNonNegative(
                  value.getCollectionEndGameDay(), "termination quote collectionEndGameDay"),
              requireTypedSha256(value.getSampleWindowHash(), "termination quote sampleWindowHash"),
              requireTypedNonNegative(
                  value.getRecordStateGeneration(), "termination quote recordStateGeneration"),
              requireTypedNonNegative(
                  value.getSettlementGameDay(), "termination quote settlementGameDay"),
              requireTypedNonNegative(
                  value.getStateGeneration(), "termination quote stateGeneration"),
              requireTypedSha256(
                  value.getMarketEvidenceHash(), "termination quote marketEvidenceHash"),
              Money.ofMinorUnits(value.getNotionalBudgetMinorUnits()),
              Money.ofMinorUnits(value.getRemainingDailyNotionalMinorUnits()),
              requireTypedSha256(value.getFeePolicyHash(), "termination quote feePolicyHash"),
              preciseInt(value.getFeePolicyVersion(), "termination quote feePolicyVersion"),
              RatePpm.ofUnitInterval(value.getSettlementFeeRatePpm()),
              Money.ofMinorUnits(value.getFixedFeeMinorUnits()),
              RateBps.ofMinorUnits(value.getExplicitHaircutMinorUnits()),
              TerminationSettlementModeV1.valueOf(
                  requireTypedText(value.getSettlementMode(), "termination quote settlementMode")),
              preciseInt(value.getBudgetPolicyVersion(), "termination quote budgetPolicyVersion"),
              requireTypedSha256(value.getBudgetPolicyHash(), "termination quote budgetPolicyHash"),
              preciseInt(
                  value.getLiquidityPolicyVersion(), "termination quote liquidityPolicyVersion"),
              requireTypedSha256(
                  value.getLiquidityPolicyHash(), "termination quote liquidityPolicyHash"),
              requireTypedNonNegative(value.getExpiresAtTick(), "termination quote expiresAtTick"),
              TerminationLiquidityQuoteStatusV1.valueOf(
                  requireTypedText(value.getStatus(), "termination quote status")),
              requireTypedText(value.getReasonCode(), "termination quote reasonCode"));
      if (!quote
              .quoteHash()
              .equals(requireTypedSha256(value.getQuoteHash(), "termination quoteHash"))
          || !quote.planId().equals(plan.planId())
          || !quote.planHash().equals(plan.planHash())
          || !quote.instrumentId().equals(plan.instrumentId())
          || !quote.terminationEventId().equals(plan.terminationEventId())
          || !quote.terminationPriceRecordId().equals(record.recordId())
          || !quote.recordSeriesId().equals(record.recordSeriesId())
          || quote.recordVersion() != record.recordVersion()
          || !quote.recordHash().equals(record.recordHash())
          || quote.gameDay() != record.gameDay()
          || quote.collectionEndGameDay() != record.collectionEndGameDay()
          || !quote.sampleWindowHash().equals(record.sampleWindowHash())
          || quote.recordStateGeneration() != record.stateGeneration()
          || !quote.feePolicyHash().equals(plan.feePolicyHash())
          || quote.feePolicyVersion() != plan.feePolicyVersion()
          || !quote.settlementFeeRate().equals(plan.settlementFeeRate())
          || !quote.fixedFee().equals(plan.fixedFee())
          || !quote.explicitTerminationHaircut().equals(plan.explicitTerminationHaircut())
          || quote.settlementMode() != plan.settlementMode()
          || quote.budgetPolicyVersion() != plan.settlementQueuePolicyVersion()
          || !quote.budgetPolicyHash().equals(plan.settlementBudgetPolicyHash())) {
        throw envelopeFailure("termination liquidity quote references do not close");
      }
      return quote;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination liquidity quote snapshot is invalid", failure);
    }
  }

  private static TerminationExecutionBatchV1 typedTerminationExecutionBatchSnapshot(
      sxb.protocol.SxbTerminationExecutionBatchSnapshotV1T value,
      TerminationExecutionPlanV1 plan,
      TerminationLiquidityQuoteV1 quote) {
    if (value == null) {
      throw envelopeFailure("termination execution batch snapshot is missing");
    }
    try {
      TerminationExecutionBatchV1 batch =
          new TerminationExecutionBatchV1(
              requireTypedText(value.getBatchId(), "termination batchId"),
              plan.reference(),
              quote,
              requireTypedText(value.getAccountId(), "termination batch accountId"),
              preciseInt(value.getBatchSequence(), "termination batchSequence"),
              requireTypedNonNegative(
                  value.getSettlementGameDay(), "termination batch settlementGameDay"),
              requireTypedNonNegative(
                  value.getStateGeneration(), "termination batch stateGeneration"),
              requireTypedSha256(
                  value.getMarketEvidenceHash(), "termination batch marketEvidenceHash"),
              requireTypedSha256(
                  value.getTerminationBatchIdentityHash(),
                  "termination batch terminationBatchIdentityHash"),
              Quantity.ofUnits(value.getBatchQuantityUnits()),
              Money.ofMinorUnits(value.getBatchNotionalMinorUnits()),
              Price.ofRaw(value.getReferencePriceRaw()),
              preciseInt(value.getCashflowVersion(), "termination batch cashflowVersion"),
              requireTypedSha256(
                  value.getCashflowPayloadHash(), "termination batch cashflowPayloadHash"),
              requireTypedText(
                  value.getSettlementCashflowId(), "termination batch settlementCashflowId"),
              requireTypedText(
                  value.getLedgerTransactionId(), "termination batch ledgerTransactionId"),
              requireTypedText(value.getIdempotencyKey(), "termination batch idempotencyKey"),
              TerminationExecutionBatchStatusV1.valueOf(
                  requireTypedText(value.getStatus(), "termination batch status")));
      if (!batch
              .batchHash()
              .equals(requireTypedSha256(value.getBatchHash(), "termination batchHash"))
          || !batch
              .plan()
              .planId()
              .equals(requireTypedText(value.getPlanId(), "termination batch planId"))
          || !batch
              .quoteId()
              .equals(requireTypedText(value.getQuoteId(), "termination batch quoteId"))
          || !batch
              .quoteHash()
              .equals(requireTypedSha256(value.getQuoteHash(), "termination batch quoteHash"))) {
        throw envelopeFailure("termination execution batch references or hash do not close");
      }
      return batch;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination execution batch snapshot is invalid", failure);
    }
  }

  private static SettlementCashflowV1 typedTerminationSettlementCashflowSnapshot(
      sxb.protocol.SxbTerminationSettlementCashflowSnapshotV1T value,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record,
      TerminationLiquidityQuoteV1 quote) {
    if (value == null) {
      throw envelopeFailure("termination settlement cashflow snapshot is missing");
    }
    try {
      LedgerTransaction ledgerTransaction =
          typedLedgerTransactionWireV1(
              value.getLedgerTransaction(), "termination cashflow ledgerTransaction");
      SettlementCashflowV1 cashflow =
          new SettlementCashflowV1(
              requireTypedText(value.getCashflowId(), "termination cashflowId"),
              requireTypedText(value.getIdempotencyKey(), "termination cashflow idempotencyKey"),
              requireTypedSha256(
                  value.getTerminationBatchIdentityHash(),
                  "termination cashflow terminationBatchIdentityHash"),
              plan.reference(),
              record,
              quote,
              requireTypedText(value.getAccountId(), "termination cashflow accountId"),
              preciseInt(value.getBatchSequence(), "termination cashflow batchSequence"),
              preciseInt(value.getCashflowVersion(), "termination cashflow cashflowVersion"),
              requireTypedNonNegative(
                  value.getSettlementGameDay(), "termination cashflow settlementGameDay"),
              requireTypedNonNegative(
                  value.getStateGeneration(), "termination cashflow stateGeneration"),
              Quantity.ofUnits(value.getSettledQuantityUnits()),
              Price.ofRaw(value.getReferencePriceRaw()),
              Money.ofMinorUnits(value.getGrossNotionalMinorUnits()),
              Money.ofMinorUnits(value.getExplicitHaircutMinorUnits()),
              Money.ofMinorUnits(value.getGrossCashflowMinorUnits()),
              Money.ofMinorUnits(value.getCarryingAmountMinorUnits()),
              Money.ofMinorUnits(value.getTerminationFeeMinorUnits()),
              Money.ofMinorUnits(value.getCashDecreaseMinorUnits()),
              Money.ofMinorUnits(value.getDebtIncreaseMinorUnits()),
              requireTypedNonNegative(
                  value.getBeforePositionVersion(), "termination cashflow beforePositionVersion"),
              requireTypedSha256(
                  value.getBeforePositionHash(), "termination cashflow beforePositionHash"),
              requireTypedNonNegative(
                  value.getAfterPositionVersion(), "termination cashflow afterPositionVersion"),
              requireTypedSha256(
                  value.getAfterPositionHash(), "termination cashflow afterPositionHash"),
              ledgerTransaction);
      if (!cashflow
              .cashflowPayloadHash()
              .equals(
                  requireTypedSha256(
                      value.getCashflowPayloadHash(), "termination cashflowPayloadHash"))
          || !cashflow
              .planId()
              .equals(requireTypedText(value.getPlanId(), "termination cashflow planId"))
          || !cashflow
              .planHash()
              .equals(requireTypedSha256(value.getPlanHash(), "termination cashflow planHash"))
          || !cashflow
              .quoteId()
              .equals(requireTypedText(value.getQuoteId(), "termination cashflow quoteId"))
          || !cashflow
              .quoteHash()
              .equals(requireTypedSha256(value.getQuoteHash(), "termination cashflow quoteHash"))
          || !cashflow
              .terminationPriceRecordId()
              .equals(
                  requireTypedText(
                      value.getTerminationPriceRecordId(), "termination cashflow priceRecordId"))) {
        throw envelopeFailure("termination settlement cashflow references or hash do not close");
      }
      return cashflow;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination settlement cashflow snapshot is invalid", failure);
    }
  }

  private static TerminationExecutionQueueV1 typedTerminationExecutionQueueSnapshot(
      sxb.protocol.SxbTerminationExecutionQueueSnapshotV1T value,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record) {
    if (value == null) {
      throw envelopeFailure("termination execution queue snapshot is missing");
    }
    try {
      TerminationExecutionQueueV1 queue =
          new TerminationExecutionQueueV1(
              requireTypedText(value.getQueueId(), "termination queueId"),
              plan.reference(),
              requireTypedText(value.getAccountId(), "termination queue accountId"),
              record,
              requireTypedNonNegative(
                  value.getLastQuoteStateGeneration(),
                  "termination queue lastQuoteStateGeneration"),
              requireTypedNonNegative(
                  value.getLastCommittedStateGeneration(),
                  "termination queue lastCommittedStateGeneration"),
              Quantity.ofUnits(value.getPreSettlementRemainingUnits()),
              Quantity.ofUnits(value.getSettledQuantityUnits()),
              Quantity.ofUnits(value.getRemainingQuantityUnits()),
              preciseInt(value.getNextBatchSequence(), "termination queue nextBatchSequence"),
              preciseInt(
                  value.getLastCommittedBatchSequence(),
                  "termination queue lastCommittedBatchSequence"),
              nullableTypedNonBlank(value.getLastQuoteId(), "termination queue lastQuoteId"),
              TerminationQueueStatusV1.valueOf(
                  requireTypedText(value.getStatus(), "termination queue status")));
      if (!queue
              .queueHash()
              .equals(requireTypedSha256(value.getQueueHash(), "termination queueHash"))
          || !queue
              .plan()
              .planId()
              .equals(requireTypedText(value.getPlanId(), "termination queue planId"))
          || !queue
              .priceRecordId()
              .equals(
                  requireTypedText(value.getPriceRecordId(), "termination queue priceRecordId"))) {
        throw envelopeFailure("termination execution queue references or hash do not close");
      }
      return queue;
    } catch (RuntimeException failure) {
      throw envelopeFailure("termination execution queue snapshot is invalid", failure);
    }
  }

  static boolean hasSnapshotPayload(int[] value) {
    return value != null && value.length > 0;
  }

  static void validateOptionalTypedSha256(String value, String label) {
    if (value != null) {
      requireTypedSha256(value, label);
    }
  }

  static int preciseInt(long value, String field) {
    try {
      return Math.toIntExact(value);
    } catch (ArithmeticException overflow) {
      throw formatFailure(field + " exceeds int", overflow);
    }
  }

  static PublicEventRecordResultV1 typedPublicEventRecordResult(
      sxb.protocol.SxbOp132RecordPublicEventResultV1T result,
      ObservationV1 observation,
      boolean recorded) {
    if (result == null) {
      throw envelopeFailure("public event record result is missing");
    }
    String outcome = requireTypedText(result.getOutcome(), "outcome");
    boolean changedOutcome =
        "ADDED".equals(outcome) || "UPDATED_FIRST_OBSERVED_DAY".equals(outcome);
    boolean unchangedOutcome = "IGNORED_DIAGNOSTIC".equals(outcome) || "DUPLICATE".equals(outcome);
    if ((!changedOutcome && !unchangedOutcome) || recorded != changedOutcome) {
      throw formatFailure("public event record outcome conflicts with envelope status");
    }
    String sourceHash = requireTypedSha256(result.getSourceHash(), "sourceHash");
    long eventCount = result.getEventCount();
    if (eventCount < 0L || eventCount > 4_294_967_295L) {
      throw envelopeFailure("eventCount exceeds unsigned 32-bit range");
    }
    if ((changedOutcome || "DUPLICATE".equals(outcome)) && eventCount == 0L) {
      throw formatFailure("public event record count is inconsistent with outcome");
    }
    String stateHash =
        requireTypedSha256(result.getPublicEventsStateHash(), "publicEventsStateHash");
    return new PublicEventRecordResultV1(observation, outcome, sourceHash, eventCount, stateHash);
  }

  static PublicEventsReadResultV1 typedPublicEventsReadResult(
      sxb.protocol.SxbOp133ReadPendingPublicEventsResultV1T result,
      ObservationV1 observation,
      long requestedDay) {
    if (result == null) {
      throw envelopeFailure("public events read result is missing");
    }
    long currentDay = requireTypedNonNegative(result.getCurrentDay(), "currentDay");
    if (currentDay != requestedDay) {
      throw formatFailure("public events read currentDay differs from the request");
    }
    long eventCount = result.getEventCount();
    if (eventCount < 0L || eventCount > 4_294_967_295L) {
      throw envelopeFailure("eventCount exceeds unsigned 32-bit range");
    }
    String stateHash =
        requireTypedSha256(result.getPublicEventsStateHash(), "publicEventsStateHash");
    sxb.protocol.SxbPublicEventsPublicEventFactViewV1T[] rawEvents = result.getEvents();
    if (rawEvents == null) {
      throw envelopeFailure("public event facts are missing");
    }
    if ((long) rawEvents.length > eventCount) {
      throw formatFailure("public event result exceeds total stored eventCount");
    }
    List<PublicEventFactV1> events = new ArrayList<PublicEventFactV1>(rawEvents.length);
    Set<String> sourceHashes = new LinkedHashSet<String>();
    long earliestDay = Math.max(0L, requestedDay - 1L);
    for (sxb.protocol.SxbPublicEventsPublicEventFactViewV1T rawEvent : rawEvents) {
      PublicEventFactV1 event = typedPublicEventFact(rawEvent, currentDay, earliestDay);
      if (!sourceHashes.add(event.sourceHash())) {
        throw formatFailure("public event result contains duplicate sourceHash");
      }
      events.add(event);
    }
    return new PublicEventsReadResultV1(
        observation, currentDay, Collections.unmodifiableList(events), eventCount, stateHash);
  }

  static PublicEventFactV1 typedPublicEventFact(
      sxb.protocol.SxbPublicEventsPublicEventFactViewV1T value, long currentDay, long earliestDay) {
    if (value == null) {
      throw envelopeFailure("public event fact is missing");
    }
    String sourceHash = requireTypedSha256(value.getSourceHash(), "public event sourceHash");
    long gameDay = requireTypedNonNegative(value.getGameDay(), "gameDay");
    if (gameDay < earliestDay || gameDay > currentDay) {
      throw formatFailure("public event gameDay is outside the requested signal window");
    }
    if (!value.getSignalEligible()) {
      throw formatFailure("persisted public event fact must be signal eligible");
    }
    String eventType = requireTypedText(value.getEventType(), "eventType");
    String eventId = requireTypedText(value.getEventId(), "eventId");
    String stage = value.getStage();
    String marketId = value.getMarketId();
    String factionId = value.getFactionId();
    if (stage == null || marketId == null || factionId == null) {
      throw formatFailure("public event identity fields must be explicit strings");
    }
    String[] rawRelatedIds = value.getRelatedCommodityIds();
    if (rawRelatedIds == null) {
      throw envelopeFailure("relatedCommodityIds is missing");
    }
    List<String> relatedCommodityIds = new ArrayList<String>(rawRelatedIds.length);
    for (String relatedId : rawRelatedIds) {
      relatedCommodityIds.add(requireTypedText(relatedId, "relatedCommodityId"));
    }
    sxb.protocol.SxbPublicEventsPublicPriceUpdateFactViewV1T[] rawPriceUpdates =
        value.getPriceUpdates();
    if (rawPriceUpdates == null) {
      throw envelopeFailure("public event priceUpdates is missing");
    }
    List<PublicPriceUpdateFactV1> priceUpdates =
        new ArrayList<PublicPriceUpdateFactV1>(rawPriceUpdates.length);
    for (sxb.protocol.SxbPublicEventsPublicPriceUpdateFactViewV1T rawPriceUpdate :
        rawPriceUpdates) {
      priceUpdates.add(typedPublicPriceUpdateFact(rawPriceUpdate));
    }
    return new PublicEventFactV1(
        sourceHash,
        gameDay,
        eventType,
        eventId,
        stage,
        marketId,
        factionId,
        relatedCommodityIds,
        priceUpdates);
  }

  static PublicPriceUpdateFactV1 typedPublicPriceUpdateFact(
      sxb.protocol.SxbPublicEventsPublicPriceUpdateFactViewV1T value) {
    if (value == null) {
      throw envelopeFailure("public price update fact is missing");
    }
    String sourceHash = requireTypedSha256(value.getSourceHash(), "public price update sourceHash");
    String marketId = requireTypedText(value.getMarketId(), "marketId");
    String commodityId = requireTypedText(value.getCommodityId(), "commodityId");
    String state = requireTypedText(value.getState(), "state");
    if (!"CHEAP".equals(state)
        && !"EXPENSIVE".equals(state)
        && !"NORMAL".equals(state)
        && !"UNKNOWN".equals(state)) {
      throw formatFailure("public price update state is unsupported");
    }
    return new PublicPriceUpdateFactV1(
        sourceHash,
        marketId,
        commodityId,
        state,
        value.getHasSupplyPriceRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getSupplyPriceRaw(), "supplyPriceRaw"))
            : OptionalLong.empty(),
        value.getHasDemandPriceRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getDemandPriceRaw(), "demandPriceRaw"))
            : OptionalLong.empty(),
        value.getHasDemandRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getDemandRaw(), "demandRaw"))
            : OptionalLong.empty(),
        value.getHasAvailableRaw()
            ? OptionalLong.of(requireTypedNonNegative(value.getAvailableRaw(), "availableRaw"))
            : OptionalLong.empty(),
        requireTypedNonNegative(value.getTimestamp(), "timestamp"));
  }

  static Price positivePrice(long raw) {
    try {
      return Price.ofRaw(raw);
    } catch (IllegalArgumentException exception) {
      throw formatFailure("price is outside the domain range", exception);
    }
  }

  static long terminationHaircut(long notional, long haircutMinorUnits) {
    if (haircutMinorUnits < 0L) {
      throw envelopeFailure("termination haircut must be non-negative");
    }
    BigInteger product =
        BigInteger.valueOf(notional).multiply(BigInteger.valueOf(haircutMinorUnits));
    BigInteger divisor = BigInteger.valueOf(100_000_000L);
    BigInteger quotient = product.divide(divisor);
    if (product.remainder(divisor).shiftLeft(1).compareTo(divisor) >= 0) {
      quotient = quotient.add(BigInteger.ONE);
    }
    return exactLong(quotient, "termination haircut");
  }

  static long terminationFee(long gross, RatePpm feeRate, Money fixedFee) {
    if (feeRate.ppm() < 0L || fixedFee.isNegative()) {
      throw envelopeFailure("termination fee terms must be non-negative");
    }
    BigInteger product = BigInteger.valueOf(gross).multiply(BigInteger.valueOf(feeRate.ppm()));
    BigInteger divisor = BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR);
    BigInteger proportional =
        product.signum() == 0
            ? BigInteger.ZERO
            : product.add(divisor).subtract(BigInteger.ONE).divide(divisor);
    return exactLong(
        proportional.add(BigInteger.valueOf(fixedFee.minorUnits())), "termination fee");
  }

  static long exactLong(BigInteger value, String label) {
    if (value.bitLength() > 63) {
      throw envelopeFailure(label + " exceeds the signed Java long range");
    }
    return value.longValue();
  }

  static Quantity positiveQuantity(long units) {
    try {
      Quantity result = Quantity.ofUnits(units);
      if (result.units() <= 0L) {
        throw new IllegalArgumentException("quantity must be positive");
      }
      return result;
    } catch (IllegalArgumentException exception) {
      throw formatFailure("quantity is outside the domain range", exception);
    }
  }

  static Quantity nonNegativeQuantity(long units) {
    try {
      return Quantity.ofUnits(units);
    } catch (IllegalArgumentException exception) {
      throw formatFailure("quantity is outside the domain range", exception);
    }
  }

  /** 未知原因码保留可读快照，不让单个扩展字段打断整页订单读取。 */
  static OrderReasonCode parseOrderReasonOrRecovery(String value) {
    try {
      return OrderReasonCode.valueOf(Objects.requireNonNull(value, "value").trim());
    } catch (IllegalArgumentException unknownReason) {
      return OrderReasonCode.RECOVERY_REQUIRED;
    }
  }

  static <T extends Enum<T>> T enumValue(Class<T> type, String value, String label) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException exception) {
      throw formatFailure(label + " has unknown value " + value, exception);
    }
  }

  static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new LiveRuntimeClientException(
          FORMAT_DIAGNOSTIC,
          "",
          label + " must be non-negative",
          null,
          null,
          LiveRuntimeErrorContractV1.hostProtocolFailure());
    }
  }

  static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return value;
  }

  static String requireVisibleIdentifierValue(
      String value, String label, int maximumLength, String owner) {
    String checked = requireText(value, label);
    if (checked.length() > maximumLength) {
      throw formatFailure(owner + " " + label + " exceeds its character limit");
    }
    for (int index = 0; index < checked.length(); index++) {
      char character = checked.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw formatFailure(owner + " " + label + " must be visible ASCII without spaces");
      }
    }
    return checked;
  }

  static String requireVisibleText(String value, String label, int maximumLength) {
    return requireVisibleIdentifierValue(value, label, maximumLength, "commodity request");
  }

  static long requirePositive(long value, String label) {
    if (value <= 0L) {
      throw formatFailure(label + " must be positive");
    }
    return value;
  }

  static String requireSha256Text(String value, String label) {
    String checked = requireText(value, label);
    if (checked.length() != 64 || !checked.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256");
    }
    return checked;
  }

  static void requireOptionalText(String value, String label) {
    if (value != null && value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank when present");
    }
  }

  static LiveRuntimeClientException formatFailure(String message) {
    return new LiveRuntimeClientException(
        FORMAT_DIAGNOSTIC,
        "",
        message,
        null,
        null,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  static LiveRuntimeClientException formatFailure(String message, RuntimeException cause) {
    return new LiveRuntimeClientException(
        FORMAT_DIAGNOSTIC,
        "",
        message,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  static LiveRuntimeClientException envelopeFailure(String message) {
    return new LiveRuntimeClientException(
        ENVELOPE_DIAGNOSTIC,
        "",
        message,
        null,
        null,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  static LiveRuntimeClientException envelopeFailure(String message, RuntimeException cause) {
    return new LiveRuntimeClientException(
        ENVELOPE_DIAGNOSTIC,
        "",
        message,
        null,
        cause,
        LiveRuntimeErrorContractV1.hostProtocolFailure());
  }

  static LiveRuntimeClientException stateFenceFailure(String message) {
    return new LiveRuntimeClientException(
        STATE_FENCE_DIAGNOSTIC,
        "",
        message,
        null,
        null,
        LiveRuntimeErrorContractV1.hostStateFence());
  }
}
