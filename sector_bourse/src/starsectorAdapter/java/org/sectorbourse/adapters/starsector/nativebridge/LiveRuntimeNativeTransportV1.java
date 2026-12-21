/*
 * 职责：把 LiveRuntimeClientV1 的原生直通操作实现为可注入的 package-private Transport。
 * 输入输出：handleId 与严格 JSON 请求进入 SectorBourseNativeBridge，返回原生 UTF-16 响应。
 * 边界：不解析响应、不拥有 observation 或业务状态；只负责 JNI 直通和调用顺序。
 * 失败语义：底层 bridge 异常原样交给客户端统一恢复边界，本类不吞错或降级。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

final class LiveRuntimeNativeTransportV1 implements LiveRuntimeClientV1.Transport {
  @Override
  public String initialize(String requestJson) {
    return SectorBourseNativeBridge.initializeLiveCashStockBuffered(requestJson);
  }

  @Override
  public String restore(String requestJson) {
    return SectorBourseNativeBridge.restoreLiveCashStockBuffered(requestJson);
  }

  @Override
  public String preview(long handleId, String requestJson) {
    return SectorBourseNativeBridge.previewLiveCashStock(handleId, requestJson);
  }

  @Override
  public String submit(long handleId, String requestJson) {
    return SectorBourseNativeBridge.submitLiveCashStock(handleId, requestJson);
  }

  @Override
  public String previewMarginLong(long handleId, String requestJson) {
    return SectorBourseNativeBridge.previewMarginLongLiveCashStock(handleId, requestJson);
  }

  @Override
  public String submitMarginLong(long handleId, String requestJson) {
    return SectorBourseNativeBridge.submitMarginLongLiveCashStock(handleId, requestJson);
  }

  @Override
  public String previewOpenShort(long handleId, String requestJson) {
    return SectorBourseNativeBridge.previewOpenShortLiveCashStock(handleId, requestJson);
  }

  @Override
  public String submitOpenShort(long handleId, String requestJson) {
    return SectorBourseNativeBridge.submitOpenShortLiveCashStock(handleId, requestJson);
  }

  @Override
  public String previewCloseShort(long handleId, String requestJson) {
    return SectorBourseNativeBridge.previewCloseShortLiveCashStock(handleId, requestJson);
  }

  @Override
  public String submitCloseShort(long handleId, String requestJson) {
    return SectorBourseNativeBridge.submitCloseShortLiveCashStock(handleId, requestJson);
  }

  @Override
  public String recallBorrow(long handleId, String requestJson) {
    return SectorBourseNativeBridge.recallBorrowLiveCashStock(handleId, requestJson);
  }

  @Override
  public String executeBuyIn(long handleId, String requestJson) {
    return SectorBourseNativeBridge.executeBuyInLiveCashStock(handleId, requestJson);
  }

  @Override
  public String accrueBorrowFee(long handleId, String requestJson) {
    return SectorBourseNativeBridge.accrueBorrowFeeLiveCashStock(handleId, requestJson);
  }

  @Override
  public String repayDebt(long handleId, String requestJson) {
    return SectorBourseNativeBridge.repayDebtLiveCashStock(handleId, requestJson);
  }

  @Override
  public String installProductCatalog(long handleId, String requestJson) {
    return SectorBourseNativeBridge.installProductCatalogLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readProductCatalog(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readProductCatalogLiveCashStock(handleId, requestJson);
  }

  @Override
  public String observeProductCatalog(long handleId, String requestJson) {
    return SectorBourseNativeBridge.observeProductCatalogLiveCashStock(handleId, requestJson);
  }

  @Override
  public String replaceProductIndices(long handleId, String requestJson) {
    return SectorBourseNativeBridge.replaceProductIndicesLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readCurrentCommodityContracts(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readCurrentCommodityContractsLiveCashStock(
        handleId, requestJson);
  }

  @Override
  public String observeProductQuotes(long handleId, String requestJson) {
    return SectorBourseNativeBridge.observeProductQuotesLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readProductQuotes(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readProductQuotesLiveCashStock(handleId, requestJson);
  }

  @Override
  public String installProductQuotes(long handleId, String requestJson) {
    return SectorBourseNativeBridge.installProductQuotesLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readProductQuoteSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readProductQuoteSnapshotLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readProductIndexLevels(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readProductIndexLevelsLiveCashStock(handleId, requestJson);
  }

  @Override
  public String fundCommand(long handleId, String requestJson) {
    return SectorBourseNativeBridge.fundCommandLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readFundSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readFundSnapshotLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readFundView(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readFundViewLiveCashStock(handleId, requestJson);
  }

  @Override
  public String dividendCommand(long handleId, String requestJson) {
    return SectorBourseNativeBridge.dividendCommandLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readDividendSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readDividendSnapshotLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readDividendView(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readDividendViewLiveCashStock(handleId, requestJson);
  }

  @Override
  public String companyLifecycleCommand(long handleId, String requestJson) {
    return SectorBourseNativeBridge.companyLifecycleCommandLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readCompanyLifecycleSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readCompanyLifecycleSnapshotLiveCashStock(
        handleId, requestJson);
  }

  @Override
  public String previewCommodityOrder(long handleId, String requestJson) {
    return SectorBourseNativeBridge.previewCommodityOrderLiveCashStock(handleId, requestJson);
  }

  @Override
  public String openCommodityPosition(long handleId, String requestJson) {
    return SectorBourseNativeBridge.openCommodityPositionLiveCashStock(handleId, requestJson);
  }

  @Override
  public String closeCommodityPosition(long handleId, String requestJson) {
    return SectorBourseNativeBridge.closeCommodityPositionLiveCashStock(handleId, requestJson);
  }

  @Override
  public String markCommodityContracts(long handleId, String requestJson) {
    return SectorBourseNativeBridge.markCommodityContractsLiveCashStock(handleId, requestJson);
  }

  @Override
  public String settleCommodityExpiry(long handleId, String requestJson) {
    return SectorBourseNativeBridge.settleCommodityExpiryLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readCommodityBook(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readCommodityBookLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readOfficialCloseHistory(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readOfficialCloseHistoryLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readDayConsumed(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readDayConsumedLiveCashStock(handleId, requestJson);
  }

  @Override
  public String hasCommittedTransaction(long handleId, String requestJson) {
    return SectorBourseNativeBridge.hasCommittedTransactionLiveCashStock(handleId, requestJson);
  }

  @Override
  public String cancel(long handleId, String requestJson) {
    return SectorBourseNativeBridge.cancelLiveCashStock(handleId, requestJson);
  }

  @Override
  public String commitLedger(long handleId, String requestJson) {
    return SectorBourseNativeBridge.commitLedgerLiveCashStock(handleId, requestJson);
  }

  @Override
  public String settleTermination(long handleId, String requestJson) {
    return SectorBourseNativeBridge.settleTerminationLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readTerminationReceipt(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readTerminationReceiptLiveCashStock(handleId, requestJson);
  }

  @Override
  public String terminationCommand(long handleId, String requestJson) {
    return SectorBourseNativeBridge.terminationCommandLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readTerminationState(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readTerminationStateLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readHostRuntimeSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readHostRuntimeSnapshotLiveCashStock(handleId, requestJson);
  }

  @Override
  public String executeNpcTermination(long handleId, String requestJson) {
    return SectorBourseNativeBridge.executeNpcTerminationLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readHostRuntimePriceHistory(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readHostRuntimePriceHistoryLiveCashStock(handleId, requestJson);
  }

  @Override
  public String recordPublicEvent(long handleId, String requestJson) {
    return SectorBourseNativeBridge.recordPublicEventLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readPendingPublicEvents(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readPendingPublicEventsLiveCashStock(handleId, requestJson);
  }

  @Override
  public String exportCommittedSnapshot(long handleId) {
    return SectorBourseNativeBridge.exportCommittedSnapshotLiveCashStock(handleId);
  }

  @Override
  public String restoreCommittedSnapshot(long handleId, String singleKeySnapshot) {
    if (handleId != 0L) {
      throw new IllegalArgumentException("ABI121 restore requires handleId 0");
    }
    return SectorBourseNativeBridge.restoreCommittedSnapshotLiveCashStock(singleKeySnapshot);
  }

  @Override
  public String reserveMarginCapacity(long handleId, String requestJson) {
    return SectorBourseNativeBridge.reserveMarginCapacityLiveCashStock(handleId, requestJson);
  }

  @Override
  public String settleMarginCapacity(long handleId, String requestJson) {
    return SectorBourseNativeBridge.settleMarginCapacityLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readView(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readViewLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readRisk(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readRiskLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readCompanyValuation(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readCompanyValuationLiveCashStock(handleId, requestJson);
  }

  @Override
  public String readBorrowPools(long handleId, String requestJson) {
    return SectorBourseNativeBridge.readBorrowPoolsLiveCashStock(handleId, requestJson);
  }

  @Override
  public String accountSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.accountSnapshotLiveCashStock(handleId, requestJson);
  }

  @Override
  public String orderSnapshot(long handleId, String requestJson) {
    return SectorBourseNativeBridge.orderSnapshotLiveCashStock(handleId, requestJson);
  }

  @Override
  public String snapshot(long handleId) {
    return SectorBourseNativeBridge.snapshotLiveCashStock(handleId);
  }

  @Override
  public String close(long handleId) {
    return SectorBourseNativeBridge.closeLiveCashStock(handleId);
  }
}
