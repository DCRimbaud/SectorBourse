/*
 * 职责：编排商品目录、报价、指数、官方收盘与商品合约命令及只读 ViewModel。
 * 边界：只做生成 typed DTO 到宿主只读 DTO 的严格映射；业务规则、权威状态与持久化均在 Rust。
 * 线程/生命周期：仅由 LiveRuntimeDomainAdapterV1 的 owner 线程调用，关闭后拒绝新调用。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1.*;
import static org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainTypedMappingV1.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.persistence.GenerationId;
import sxb.protocol.GeneratedLiveOperationBindingsV1;

final class LiveRuntimeDomainMarketV1 {
  private final LiveRuntimeDomainAdapterV1 owner;

  LiveRuntimeDomainMarketV1(LiveRuntimeDomainAdapterV1 owner) {
    this.owner = owner;
  }

  /**
   * 在显式 sequence fence 下安装或替换 canonical 产品目录。
   *
   * @param catalogSnapshot Rust 版本化二进制产品目录快照
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 已安装或未变化的强类型结果
   */
  ProductCatalogMutationResultV1 installProductCatalog(
      byte[] catalogSnapshot, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(catalogSnapshot, "catalogSnapshot");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp029InstallProductCatalogRequestV1T request =
        new sxb.protocol.SxbOp029InstallProductCatalogRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setCatalogSnapshot(toUnsignedInts(catalogSnapshot));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.INSTALL_PRODUCT_CATALOG,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-catalog-install:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductCatalogMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp029(response).getPayload();
    return owner.typedCatalogMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_CATALOG_INSTALLED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /** 以生成 typed ABI031 请求提交主线程产品目录观察。 */
  ProductCatalogMutationResultV1 observeProductCatalog(
      sxb.protocol.SxbOp031ObserveProductCatalogRequestV1T request, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    ObservationV1 before = owner.observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.OBSERVE_PRODUCT_CATALOG,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-catalog-observe:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductCatalogMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp031(response).getPayload();
    return owner.typedCatalogMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_CATALOG_UPDATED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /** 以生成 typed ABI032 请求替换产品目录全部指数定义。 */
  ProductCatalogMutationResultV1 replaceProductIndices(
      sxb.protocol.SxbOp032ReplaceProductIndicesRequestV1T request, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    ObservationV1 before = owner.observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.REPLACE_PRODUCT_INDICES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-indices-replace:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductCatalogMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp032(response).getPayload();
    return owner.typedCatalogMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_INDICES_REPLACED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /**
   * 读取当前商品主力合约派生视图，不推进 sequence。
   *
   * @param policy 强类型商品合约周期策略
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 产品目录存在时的强类型当前合约视图
   */
  Optional<CurrentCommodityContractsViewV1> readCurrentCommodityContracts(
      sxb.protocol.SxbHandleCommodityContractPolicyDtoV1T policy, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(policy, "policy");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp033ReadCurrentCommodityContractsRequestV1T request =
        new sxb.protocol.SxbOp033ReadCurrentCommodityContractsRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setGameDay(before.dayId);
    request.setPolicy(policy);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_CURRENT_COMMODITY_CONTRACTS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-contracts:" + before.generation.value() + ":" + expectedSequence);
    owner.requireTypedReadObservation(response, before, "current commodity contracts");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_CATALOG) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_CONTRACTS) {
      throw envelopeFailure("current commodity contracts returned an unsupported status");
    }
    sxb.protocol.SxbCurrentCommodityContractsResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp033(response).getPayload();
    if (result == null) {
      throw envelopeFailure("current commodity contracts payload is missing");
    }
    return Optional.of(
        new CurrentCommodityContractsViewV1(
            owner.observation,
            requireTypedSha256(result.getCatalogStateHash(), "catalogStateHash"),
            typedCommodityContracts(result.getContracts())));
  }

  /**
   * 读取同一 handle 上当前已提交 product catalog 与 commodity quotes，形成后续商品命令的
   * generation/sequence/day/tick/state-hash 引用。该引用不包含快照正文，不推进 sequence。
   *
   * @return 当前商品市场证据引用
   */
  CommodityMarketReferenceV1 commodityMarketReference() {
    owner.requireOwnerThread();
    owner.requireOpen();
    long expectedSequence = owner.observation.sequence;
    ProductCatalogViewV1 catalog =
        owner
            .readProductCatalog(expectedSequence)
            .orElseThrow(() -> envelopeFailure("commodity product catalog is unavailable"));
    ProductQuotesViewV1 quotes =
        owner
            .readProductQuotes(expectedSequence)
            .orElseThrow(() -> envelopeFailure("commodity quote state is unavailable"));
    if (!owner.observation.equals(catalog.observation())
        || !owner.observation.equals(quotes.observation())) {
      throw stateFenceFailure("commodity market reads crossed the authority observation");
    }
    return new CommodityMarketReferenceV1(
        owner.observation, catalog.catalogStateHash(), quotes.quoteStateHash());
  }

  /** 预览商品 LONG 开仓，不修改 book、账本或 sequence。 */
  CommodityTradePreviewV1 previewCommodityOpen(
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T request =
        new sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T();
    setCommodityPreviewFence(request, market, before);
    request.setAccountId(requireText(accountId, "accountId"));
    request.setAction(sxb.protocol.SxbEnumCommoditiesCommodityOrderActionDtoV1.Open);
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    request.setCommodityKey(typedCommodityKey(sourceModId, commodityId));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.PREVIEW_COMMODITY_ORDER,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-preview-open:"
                + before.generation.value()
                + ":"
                + accountId
                + ":"
                + commodityId
                + ":"
                + quantityUnits);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMMODITY_ORDER_PREVIEWED) {
      throw envelopeFailure("commodity preview returned an unsupported status");
    }
    owner.requireTypedReadObservation(response, before, "commodity preview");
    sxb.protocol.SxbCommodityTradePreviewResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp045(response).getPayload();
    return typedCommodityTradePreview(before, payload, CommodityCashflowKindV1.OPEN);
  }

  /** 预览商品 LONG FIFO 平仓，不修改 book、账本或 sequence。 */
  CommodityTradePreviewV1 previewCommodityClose(
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T request =
        new sxb.protocol.SxbOp045PreviewCommodityOrderRequestV1T();
    setCommodityPreviewFence(request, market, before);
    request.setAccountId(requireText(accountId, "accountId"));
    request.setAction(sxb.protocol.SxbEnumCommoditiesCommodityOrderActionDtoV1.Close);
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    request.setContractInstrumentId(
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.PREVIEW_COMMODITY_ORDER,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-preview-close:"
                + before.generation.value()
                + ":"
                + accountId
                + ":"
                + contractInstrumentId
                + ":"
                + quantityUnits);
    if (response.getStatus() != sxb.protocol.LiveStatus.COMMODITY_ORDER_PREVIEWED) {
      throw envelopeFailure("commodity preview returned an unsupported status");
    }
    owner.requireTypedReadObservation(response, before, "commodity preview");
    sxb.protocol.SxbCommodityTradePreviewResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp045(response).getPayload();
    return typedCommodityTradePreview(before, payload, CommodityCashflowKindV1.CLOSE);
  }

  /** 提交商品 LONG 全额现金开仓。 */
  CommodityTradeResultV1 openCommodityPosition(
      String requestId,
      String accountId,
      String sourceModId,
      String commodityId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp046OpenCommodityPositionRequestV1T request =
        new sxb.protocol.SxbOp046OpenCommodityPositionRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setRequestId(requireVisibleText(requestId, "requestId", 128));
    request.setAccountId(requireText(accountId, "accountId"));
    request.setCommodityKey(typedCommodityKey(sourceModId, commodityId));
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          owner.invokeTyped(
              sxb.protocol.LiveOperation.OPEN_COMMODITY_POSITION,
              request,
              LiveRuntimeOperationContextV1.Origin.UI_CLICK,
              "commodity-open:" + before.generation.value() + ":" + request.getRequestId());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_POSITION_OPENED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity open returned an unsupported status");
      }
      ObservationV1 next =
          owner.typedMutationObservation(response, before, applied, false, "openCommodityPosition");
      owner.observation = next;
      CommodityTradeResultV1 result =
          typedCommodityTradeResult(
              next,
              GeneratedLiveOperationBindingsV1.requireResultOp046(response).getPayload(),
              CommodityCashflowKindV1.OPEN);
      if ((applied && result.status() != MutationStatusV1.APPLIED)
          || (!applied && result.status() != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity open result status differs from envelope");
      }
      return result;
    } catch (RuntimeException failure) {
      owner.resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 提交商品 LONG FIFO 平仓。 */
  CommodityTradeResultV1 closeCommodityPosition(
      String requestId,
      String accountId,
      String contractInstrumentId,
      long quantityUnits,
      CommodityMarketReferenceV1 market) {
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp047CloseCommodityPositionRequestV1T request =
        new sxb.protocol.SxbOp047CloseCommodityPositionRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setRequestId(requireVisibleText(requestId, "requestId", 128));
    request.setAccountId(requireText(accountId, "accountId"));
    request.setContractInstrumentId(
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    request.setSide(sxb.protocol.SxbEnumCommoditiesCommoditySideDtoV1.Long);
    request.setQuantityUnits(requirePositive(quantityUnits, "quantityUnits"));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          owner.invokeTyped(
              sxb.protocol.LiveOperation.CLOSE_COMMODITY_POSITION,
              request,
              LiveRuntimeOperationContextV1.Origin.UI_CLICK,
              "commodity-close:" + before.generation.value() + ":" + request.getRequestId());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_POSITION_CLOSED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity close returned an unsupported status");
      }
      ObservationV1 next =
          owner.typedMutationObservation(
              response, before, applied, false, "closeCommodityPosition");
      owner.observation = next;
      CommodityTradeResultV1 result =
          typedCommodityTradeResult(
              next,
              GeneratedLiveOperationBindingsV1.requireResultOp047(response).getPayload(),
              CommodityCashflowKindV1.CLOSE);
      if ((applied && result.status() != MutationStatusV1.APPLIED)
          || (!applied && result.status() != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity close result status differs from envelope");
      }
      return result;
    } catch (RuntimeException failure) {
      owner.resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 使用 handle 当前认证报价标记一组已持有商品合约。 */
  CommodityMarkResultV1 markCommodityContracts(
      List<String> contractInstrumentIds, CommodityMarketReferenceV1 market) {
    Objects.requireNonNull(contractInstrumentIds, "contractInstrumentIds");
    if (contractInstrumentIds.isEmpty()) {
      throw new IllegalArgumentException("contractInstrumentIds count is invalid");
    }
    List<String> encodedIds = new ArrayList<String>(contractInstrumentIds.size());
    for (String contractInstrumentId : contractInstrumentIds) {
      encodedIds.add(requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    }
    requireSortedUniqueText(encodedIds, "contractInstrumentIds", 160);
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp048MarkCommodityContractsRequestV1T request =
        new sxb.protocol.SxbOp048MarkCommodityContractsRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setContractInstrumentIds(encodedIds.toArray(new String[0]));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          owner.invokeTyped(
              sxb.protocol.LiveOperation.MARK_COMMODITY_CONTRACTS,
              request,
              LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
              "commodity-mark:"
                  + before.generation.value()
                  + ":"
                  + encodedIds.get(0)
                  + ":"
                  + encodedIds.size());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_CONTRACTS_MARKED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity mark returned an unsupported status");
      }
      ObservationV1 next =
          owner.typedMutationObservation(
              response, before, applied, false, "markCommodityContracts");
      owner.observation = next;
      sxb.protocol.SxbCommodityMarkResultV1T payload =
          GeneratedLiveOperationBindingsV1.requireResultOp048(response).getPayload();
      if (payload == null || payload.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
        throw envelopeFailure("commodity mark result schema is unsupported");
      }
      MutationStatusV1 mappedStatus =
          enumValue(
              MutationStatusV1.class,
              requireTypedText(payload.getStatus(), "status"),
              "commodity mark status");
      if ((applied && mappedStatus != MutationStatusV1.APPLIED)
          || (!applied && mappedStatus != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity mark result status differs from envelope");
      }
      List<String> ids =
          typedStringList(payload.getContractInstrumentIds(), "contractInstrumentIds", 160);
      requireSortedUniqueText(ids, "contractInstrumentIds", 160);
      return new CommodityMarkResultV1(next, mappedStatus, ids);
    } catch (RuntimeException failure) {
      owner.resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 使用 handle 当前认证最终报价结算一个到期商品合约的全部账户。 */
  CommodityExpiryResultV1 settleCommodityExpiry(
      String requestId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp049SettleCommodityExpiryRequestV1T request =
        new sxb.protocol.SxbOp049SettleCommodityExpiryRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    request.setRequestId(requireVisibleText(requestId, "requestId", 128));
    request.setContractInstrumentId(
        requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    try {
      sxb.protocol.ResponseEnvelopeV1T response =
          owner.invokeTyped(
              sxb.protocol.LiveOperation.SETTLE_COMMODITY_EXPIRY,
              request,
              LiveRuntimeOperationContextV1.Origin.SETTLEMENT,
              "commodity-expiry:" + before.generation.value() + ":" + request.getRequestId());
      boolean applied = response.getStatus() == sxb.protocol.LiveStatus.COMMODITY_EXPIRY_SETTLED;
      if (!applied && response.getStatus() != sxb.protocol.LiveStatus.REPLAYED) {
        throw envelopeFailure("commodity expiry returned an unsupported status");
      }
      ObservationV1 next =
          owner.typedMutationObservation(response, before, applied, false, "settleCommodityExpiry");
      owner.observation = next;
      sxb.protocol.SxbCommodityExpiryResultV1T payload =
          GeneratedLiveOperationBindingsV1.requireResultOp049(response).getPayload();
      if (payload == null || payload.getSchemaVersion() != COMMODITY_ABI_SCHEMA_VERSION) {
        throw envelopeFailure("commodity expiry result schema is unsupported");
      }
      MutationStatusV1 mappedStatus =
          enumValue(
              MutationStatusV1.class,
              requireTypedText(payload.getStatus(), "status"),
              "commodity expiry status");
      if ((applied && mappedStatus != MutationStatusV1.APPLIED)
          || (!applied && mappedStatus != MutationStatusV1.REPLAYED)) {
        throw envelopeFailure("commodity expiry result status differs from envelope");
      }
      sxb.protocol.SxbCommodityExpirySettlementV1T[] encoded = payload.getSettlements();
      if (encoded == null || encoded.length == 0) {
        throw envelopeFailure("commodity expiry settlement count is invalid");
      }
      List<CommodityExpirySettlementV1> settlements =
          new ArrayList<CommodityExpirySettlementV1>(encoded.length);
      String previousAccount = null;
      for (sxb.protocol.SxbCommodityExpirySettlementV1T value : encoded) {
        CommodityExpirySettlementV1 settlement = typedCommodityExpirySettlement(value);
        if (previousAccount != null && previousAccount.compareTo(settlement.accountId()) >= 0) {
          throw envelopeFailure("commodity expiry settlements are not sorted");
        }
        previousAccount = settlement.accountId();
        settlements.add(settlement);
      }
      return new CommodityExpiryResultV1(next, mappedStatus, settlements);
    } catch (RuntimeException failure) {
      owner.resynchronizeCommodityMutation(failure);
      throw failure;
    }
  }

  /** 读取商品持仓、到期记录和公开 mark；不推进 sequence。 */
  CommodityBookViewV1 readCommodityBook(
      String accountId, String contractInstrumentId, CommodityMarketReferenceV1 market) {
    owner.requireCommodityMarketReference(market);
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp050ReadCommodityBookRequestV1T request =
        new sxb.protocol.SxbOp050ReadCommodityBookRequestV1T();
    request.setSchemaVersion(COMMODITY_ABI_SCHEMA_VERSION);
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setExpectedDayId(before.dayId);
    request.setExpectedTick(before.tick);
    request.setExpectedCatalogStateHash(market.catalogStateHash());
    request.setExpectedQuoteStateHash(market.quoteStateHash());
    if (accountId != null) {
      request.setAccountId(requireText(accountId, "accountId"));
    }
    if (contractInstrumentId != null) {
      request.setContractInstrumentId(
          requireVisibleText(contractInstrumentId, "contractInstrumentId", 160));
    }
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_COMMODITY_BOOK,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "commodity-book:"
                + before.generation.value()
                + ":"
                + (accountId == null ? "" : accountId)
                + ":"
                + (contractInstrumentId == null ? "" : contractInstrumentId));
    if (response.getStatus() != sxb.protocol.LiveStatus.COMMODITY_BOOK) {
      throw envelopeFailure("commodity book returned an unsupported status");
    }
    owner.requireTypedReadObservation(response, before, "commodity book");
    return typedCommodityBook(
        before, GeneratedLiveOperationBindingsV1.requireResultOp050(response).getPayload());
  }

  /** 以生成 typed ABI034 请求提交主线程商品公开报价观测。 */
  ProductQuoteMutationResultV1 observeProductQuotes(
      sxb.protocol.SxbOp034ObserveProductQuotesRequestV1T request, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(request, "request");
    ObservationV1 before = owner.observation;
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.OBSERVE_PRODUCT_QUOTES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-observe:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductQuoteMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp034(response).getPayload();
    return owner.typedQuoteMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_QUOTES_UPDATED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /** 从版本化二进制快照安装商品报价，catalog 哈希保持显式绑定。 */
  ProductQuoteMutationResultV1 installProductQuotes(
      byte[] quoteSnapshot, String catalogStateHash, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    Objects.requireNonNull(quoteSnapshot, "quoteSnapshot");
    String catalogHash = requireSha256Text(catalogStateHash, "catalogStateHash");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp036InstallProductQuotesRequestV1T request =
        new sxb.protocol.SxbOp036InstallProductQuotesRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    request.setCatalogStateHash(catalogHash);
    request.setQuoteSnapshot(toUnsignedInts(quoteSnapshot));
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.INSTALL_PRODUCT_QUOTES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-install:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbProductQuoteMutationResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp036(response).getPayload();
    return owner.typedQuoteMutation(
        response,
        payload,
        before,
        expectedSequence,
        sxb.protocol.LiveStatus.PRODUCT_QUOTES_INSTALLED,
        sxb.protocol.LiveStatus.UNCHANGED);
  }

  /**
   * 读取全部商品最新报价，不推进 sequence。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型视图
   */
  Optional<ProductQuotesViewV1> readProductQuotes(long expectedSequence) {
    return owner.readProductQuotes(null, null, 0, expectedSequence);
  }

  /**
   * 读取单个商品最新报价和指定数量的日线尾部。
   *
   * @param sourceModId 商品来源 Mod
   * @param commodityId 来源内商品 ID
   * @param historyDays 返回的最近日线数量，范围 0 到 8192
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型视图
   */
  Optional<ProductQuotesViewV1> readProductQuotes(
      String sourceModId, String commodityId, int historyDays, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    if ((sourceModId == null) != (commodityId == null)) {
      throw new IllegalArgumentException("product quote key must be present in both fields");
    }
    if (historyDays < 0 || historyDays > 8192) {
      throw new IllegalArgumentException("historyDays must be between 0 and 8192");
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp035ReadProductQuotesRequestV1T request =
        new sxb.protocol.SxbOp035ReadProductQuotesRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    if (sourceModId != null) {
      sxb.protocol.SxbProductQuotesCommodityKeyDtoV1T key =
          new sxb.protocol.SxbProductQuotesCommodityKeyDtoV1T();
      key.setSourceModId(requireText(sourceModId, "sourceModId"));
      key.setCommodityId(requireText(commodityId, "commodityId"));
      request.setKey(key);
    }
    request.setHistoryDays(historyDays);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_QUOTES,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-read:"
                + before.generation.value()
                + ":"
                + expectedSequence
                + ":"
                + Objects.toString(sourceModId, "")
                + ":"
                + Objects.toString(commodityId, "")
                + ":"
                + historyDays);
    owner.requireTypedReadObservation(response, before, "product quote read");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_QUOTES) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_QUOTES) {
      throw envelopeFailure("product quote read returned an unsupported status");
    }
    sxb.protocol.SxbProductQuoteReadResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp035(response).getPayload();
    if (payload == null) {
      throw envelopeFailure("product quote read payload is missing");
    }
    return Optional.of(
        new ProductQuotesViewV1(
            owner.observation,
            requireTypedSha256(payload.getQuoteStateHash(), "quoteStateHash"),
            typedCommodityQuotes(payload.getQuotes(), "product quote read result"),
            typedCommodityDailyBars(payload.getHistory(), "product quote read result")));
  }

  /**
   * 读取完整 canonical 商品报价快照，供 HISTORY owner 保存。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 报价状态存在时的强类型快照
   */
  Optional<ProductQuoteSnapshotViewV1> readProductQuoteSnapshot(long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp037ReadProductQuoteSnapshotRequestV1T request =
        new sxb.protocol.SxbOp037ReadProductQuoteSnapshotRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_QUOTE_SNAPSHOT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-quotes-snapshot:" + before.generation.value() + ":" + expectedSequence);
    sxb.protocol.SxbOp037ReadProductQuoteSnapshotResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp037(response);
    owner.requireTypedReadObservation(response, before, "product quote snapshot");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_QUOTES) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_QUOTE_SNAPSHOT) {
      throw envelopeFailure("product quote snapshot returned an unsupported status");
    }
    return Optional.of(
        new ProductQuoteSnapshotViewV1(
            owner.observation,
            wireBytes(result.getQuoteSnapshot(), "quoteSnapshot"),
            requireTypedSha256(result.getQuoteStateHash(), "quoteStateHash")));
  }

  /**
   * 使用当前已提交股票报价计算产品目录中的全部指数水平。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 指数水平视图；缺少成分时单项返回 UNAVAILABLE
   */
  Optional<ProductIndexLevelsViewV1> readProductIndexLevels(long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp038ReadProductIndexLevelsRequestV1T request =
        new sxb.protocol.SxbOp038ReadProductIndexLevelsRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_INDEX_LEVELS,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-index-levels:" + before.generation.value() + ":" + expectedSequence);
    owner.requireTypedReadObservation(response, before, "product index levels");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_CATALOG) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_INDEX_LEVELS) {
      throw envelopeFailure("product index levels returned an unsupported status");
    }
    sxb.protocol.SxbProductIndexLevelsResultV1T payload =
        GeneratedLiveOperationBindingsV1.requireResultOp038(response).getPayload();
    if (payload == null) {
      throw envelopeFailure("product index levels payload is missing");
    }
    return Optional.of(
        new ProductIndexLevelsViewV1(
            owner.observation,
            requireTypedSha256(payload.getCatalogStateHash(), "catalogStateHash"),
            requireTypedNonNegative(payload.getGameDay(), "gameDay"),
            typedProductIndexLevels(payload.getIndices(), "product index level result")));
  }

  /**
   * 读取指定标的最近一段已认证官方日收盘。
   *
   * @param instrumentId 稳定标的身份
   * @param throughGameDay 包含在内的截止游戏日
   * @param targetWindowDays 任意正整数窗口大小
   * @return 严格排序的认证历史
   */
  OfficialCloseHistoryViewV1 readOfficialCloseHistory(
      String instrumentId, long throughGameDay, int targetWindowDays) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String checkedInstrument = requireVisibleText(instrumentId, "instrumentId", 128);
    requireNonNegative(throughGameDay, "throughGameDay");
    if (targetWindowDays < 1) {
      throw new IllegalArgumentException("targetWindowDays must be positive");
    }
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp051ReadOfficialCloseHistoryRequestV1T request =
        new sxb.protocol.SxbOp051ReadOfficialCloseHistoryRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setInstrumentId(checkedInstrument);
    request.setThroughGameDay(throughGameDay);
    request.setTargetWindowDays(targetWindowDays);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_OFFICIAL_CLOSE_HISTORY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "official-close:" + checkedInstrument + ":" + throughGameDay + ":" + targetWindowDays);
    sxb.protocol.SxbOp051ReadOfficialCloseHistoryResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp051(response);
    owner.requireTypedReadObservation(response, before, "official close history");
    if (!OFFICIAL_CLOSE_POLICY_ID.equals(result.getPolicyId())
        || result.getPolicyVersion() != OFFICIAL_CLOSE_POLICY_VERSION
        || !checkedInstrument.equals(result.getInstrumentId())
        || result.getThroughGameDay() != throughGameDay
        || result.getTargetWindowDays() != targetWindowDays
        || result.getSnapshots() == null) {
      throw envelopeFailure("official close history identity does not match request");
    }
    boolean noSamples = "NO_CERTIFIED_SAMPLES".equals(result.getAvailability());
    if (!noSamples && !"CERTIFIED_SAMPLES".equals(result.getAvailability())) {
      throw envelopeFailure("official close availability is unsupported");
    }
    sxb.protocol.SxbOfficialCloseOfficialCloseSnapshotViewV1T[] encoded = result.getSnapshots();
    if (encoded.length > targetWindowDays
        || result.getAvailableCount() != (long) encoded.length
        || (encoded.length == 0) != noSamples) {
      throw envelopeFailure("official close availability and count do not reconcile");
    }
    List<OfficialCloseSnapshotViewV1> snapshots =
        new ArrayList<OfficialCloseSnapshotViewV1>(encoded.length);
    long previousDay = -1L;
    for (sxb.protocol.SxbOfficialCloseOfficialCloseSnapshotViewV1T value : encoded) {
      if (value == null) {
        throw envelopeFailure("official close snapshot is missing");
      }
      long gameDay = requireTypedNonNegative(value.getGameDay(), "gameDay");
      if (gameDay <= previousDay || gameDay > throughGameDay) {
        throw envelopeFailure("official close snapshots are not strictly ordered");
      }
      previousDay = gameDay;
      long closeRaw = value.getOfficialCloseRaw();
      if (closeRaw <= 0L) {
        throw envelopeFailure("official close price must be positive");
      }
      long rawCount = value.getRawObservationCount();
      long eligibleCount = value.getEligibleObservationCount();
      if (rawCount <= 0L || rawCount != eligibleCount || eligibleCount > Integer.MAX_VALUE) {
        throw envelopeFailure("official close observation counts do not reconcile");
      }
      snapshots.add(
          new OfficialCloseSnapshotViewV1(
              requireTypedText(value.getSnapshotId(), "snapshotId"),
              gameDay,
              Price.ofRaw(closeRaw),
              Math.toIntExact(eligibleCount),
              requireTypedNonNegative(value.getCapturedTick(), "capturedTick"),
              requireTypedNonNegative(value.getSourceStateVersion(), "sourceStateVersion"),
              requireTypedSha256(value.getSourceHash(), "sourceHash")));
    }
    return new OfficialCloseHistoryViewV1(
        owner.observation,
        result.getInstrumentId(),
        result.getThroughGameDay(),
        targetWindowDays,
        Collections.unmodifiableList(snapshots));
  }

  /**
   * 读取各工具当前日消耗，不构造或解析 canonical snapshot。
   *
   * @return 工具身份到已提交日消耗单位的不可变映射
   */
  Map<String, Long> dayConsumedByInstrument() {
    owner.requireOwnerThread();
    owner.requireOpen();
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp052ReadDayConsumedRequestV1T request =
        new sxb.protocol.SxbOp052ReadDayConsumedRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_DAY_CONSUMED,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "day-consumed:" + before.generation.value() + ":" + before.sequence);
    sxb.protocol.SxbOp052ReadDayConsumedResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp052(response);
    sxb.protocol.SxbDayConsumedResultV1T payload = result.getPayload();
    if (payload == null || payload.getDayConsumed() == null) {
      throw envelopeFailure("day-consumed payload is missing");
    }
    owner.requireTypedReadObservation(response, before, "day-consumed read");
    Map<String, Long> consumed = new TreeMap<String, Long>();
    for (sxb.protocol.SxbDayConsumedEntryV1T entry : payload.getDayConsumed()) {
      if (entry == null) {
        throw envelopeFailure("day-consumed entry is missing");
      }
      String instrumentId = requireTypedText(entry.getInstrumentId(), "instrumentId");
      requireTypedNonNegative(entry.getConsumedUnits(), "consumedUnits");
      if (consumed.put(instrumentId, Long.valueOf(entry.getConsumedUnits())) != null) {
        throw envelopeFailure("day-consumed instrument is duplicated");
      }
    }
    return Collections.unmodifiableMap(consumed);
  }

  /**
   * 查询指定账户是否已提交某笔账本交易，不读取完整 canonical snapshot。
   *
   * @param accountId 账户身份
   * @param transactionId 账本交易身份
   * @return 已提交时为 {@code true}
   */
  boolean hasCommittedTransaction(String accountId, String transactionId) {
    owner.requireOwnerThread();
    owner.requireOpen();
    String requiredAccountId = requireText(accountId, "accountId");
    String requiredTransactionId = requireText(transactionId, "transactionId");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp054HasCommittedTransactionRequestV1T request =
        new sxb.protocol.SxbOp054HasCommittedTransactionRequestV1T();
    request.setExpectedGeneration(before.generation.value());
    request.setExpectedSequence(before.sequence);
    request.setAccountId(requiredAccountId);
    request.setTransactionId(requiredTransactionId);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.HAS_COMMITTED_TRANSACTION,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "transaction-status:" + requiredAccountId + ":" + requiredTransactionId);
    sxb.protocol.SxbOp054HasCommittedTransactionResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp054(response);
    sxb.protocol.SxbTransactionStatusResultV1T payload = result.getPayload();
    if (payload == null
        || !requiredAccountId.equals(payload.getAccountId())
        || !requiredTransactionId.equals(payload.getTransactionId())) {
      throw envelopeFailure("transaction status identity differs from request");
    }
    owner.requireTypedReadObservation(response, before, "transaction status read");
    return payload.getCommitted();
  }

  /**
   * 在当前 generation 和显式 sequence fence 下读取产品目录。
   *
   * @param expectedSequence 客户端最后观察到的 sequence
   * @return 目录存在时的强类型视图；不存在时为空
   */
  Optional<ProductCatalogViewV1> readProductCatalog(long expectedSequence) {
    return owner.readProductCatalog(owner.observation.generation, expectedSequence);
  }

  /**
   * 在显式 generation/sequence fence 下读取产品目录。
   *
   * @param expectedGeneration 显式 generation fence
   * @param expectedSequence 显式 sequence fence
   * @return 目录存在时的强类型视图；不存在时为空
   */
  Optional<ProductCatalogViewV1> readProductCatalog(
      GenerationId expectedGeneration, long expectedSequence) {
    owner.requireOwnerThread();
    owner.requireOpen();
    Objects.requireNonNull(expectedGeneration, "expectedGeneration");
    requireNonNegative(expectedSequence, "expectedSequence");
    ObservationV1 before = owner.observation;
    sxb.protocol.SxbOp030ReadProductCatalogRequestV1T request =
        new sxb.protocol.SxbOp030ReadProductCatalogRequestV1T();
    request.setExpectedGeneration(expectedGeneration.value());
    request.setExpectedSequence(expectedSequence);
    sxb.protocol.ResponseEnvelopeV1T response =
        owner.invokeTyped(
            sxb.protocol.LiveOperation.READ_PRODUCT_CATALOG,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "product-catalog-read:" + expectedGeneration.value() + ":" + expectedSequence);
    sxb.protocol.SxbOp030ReadProductCatalogResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp030(response);
    owner.requireTypedReadObservation(response, before, "product catalog read");
    if (response.getStatus() == sxb.protocol.LiveStatus.NO_PRODUCT_CATALOG) {
      return Optional.empty();
    }
    if (response.getStatus() != sxb.protocol.LiveStatus.PRODUCT_CATALOG) {
      throw envelopeFailure("product catalog read returned an unsupported status");
    }
    return Optional.of(
        new ProductCatalogViewV1(
            owner.observation,
            wireBytes(result.getCatalogSnapshot(), "catalogSnapshot"),
            requireTypedSha256(result.getCatalogStateHash(), "catalogStateHash")));
  }
}
