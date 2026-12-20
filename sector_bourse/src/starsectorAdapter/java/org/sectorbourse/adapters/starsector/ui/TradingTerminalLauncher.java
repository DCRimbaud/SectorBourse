/*
 * 职责：在战役入口装配终端 provider、命令端口和本地化，并打开唯一交互对话框。
 * 输入/输出：游戏 CampaignUI 输出是否接受终端对话框；不向 UI 暴露 MarketAPI、账本或存档句柄。
 * 生命周期：只允许战役主线程调用；已有对话或其他终端占用槽位时拒绝打开。
 * 失败语义：经济读取失败转换为空事实快照；打开异常转换为 false，避免留下半初始化 UI。
 * 最近修改：2026-12-09 05:33:48 +08:00。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.StarsectorTerminalTradingSettings;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyObserver;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/** 使用已提交读取和窄 UI 交易命令桥打开终端。 */
public final class TradingTerminalLauncher {
  private static final Logger LOG = Global.getLogger(TradingTerminalLauncher.class);

  /** 只在战役主线程复用的无状态观察器。 */
  private static final StarsectorEconomyObserver OBSERVER = new StarsectorEconomyObserver();

  private TradingTerminalLauncher() {}

  /** 尝试打开交易终端；返回游戏是否接受交互对话框。 */
  public static boolean open() {
    SectorAPI sector = Global.getSector();
    if (sector == null || sector.getCampaignUI() == null) {
      return false;
    }
    CampaignUIAPI ui = sector.getCampaignUI();
    if (ui.isShowingDialog()) {
      // Starsector 只有一个交互对话框槽位；拒绝第二个对话框，避免能力绕过现有对话或终端所有者直接替换界面。
      LOG.debug("Sector Bourse terminal ignored because another dialog is open.");
      return false;
    }

    // SXB-DESIGN: 经济读取、已提交运行时读取和交易命令分别装配为独立适配器。对话框不会获得
    // MarketAPI、账本、订单仓库或存档句柄。
    TerminalSnapshotProvider provider =
        () -> {
          try {
            return Optional.of(OBSERVER.observe(sector));
          } catch (RuntimeException | LinkageError failure) {
            SectorBourseDiagnosticLog.warn(
                LOG, "SXB-UI-LAUNCH-ECONOMY", "campaign economy read", failure);
            return Optional.empty();
          }
        };
    Optional<GameEconomySnapshot> initialSnapshot = provider.read();

    // 每次刷新都会重新调用观察器；lambda 复用上方已校验的战役 API，并把失败转换为空的事实快照。
    LunaSettingsBridge.invalidate();
    CompanyCatalogSettings.invalidate();
    TerminalDisplaySettingsV1 displaySettings = StarsectorCreditAmountDisplaySettings.load();
    CreditAmountFormatterPortV1 creditAmountFormatter =
        new StarsectorCreditAmountFormatterPortV1(displaySettings.abbreviateLargeCreditAmounts());
    TerminalTradingSettingsV1 tradingSettings = StarsectorTerminalTradingSettings.load();
    TerminalLocalization localization = TerminalLocalization.load();
    TradingSessionProvider sessionProvider =
        new TradingSessionProvider() {
          @Override
          public Optional<org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1> read() {
            return SectorBourseModPlugin.tradingRuntimeSession();
          }

          @Override
          public void advanceMarketClock(long timestamp) {
            SectorBourseModPlugin.advanceMarketClockForUi(timestamp);
          }

          @Override
          public boolean alignMarketClockForCommand(long timestamp) {
            return SectorBourseModPlugin.ensureMarketClockAlignedForUi(timestamp);
          }
        };
    ProductQuoteUiProvider productQuoteProvider =
        new StarsectorProductQuoteUiProvider(sessionProvider);
    IndexLevelUiProvider indexLevelProvider = new StarsectorIndexLevelUiProvider(sessionProvider);
    FundUiProvider fundUiProvider = new StarsectorFundUiProvider();
    StarsectorDividendUiProvider dividendUiProvider =
        new StarsectorDividendUiProvider(sessionProvider);
    StarsectorFundCommandAdapter fundCommandAdapter = new StarsectorFundCommandAdapter();
    TradingCommandProvider commandProvider =
        new TradingCommandProvider() {
          @Override
          public Optional<OrderPreviewV1> preview(OrderSubmissionCommandV1 command) {
            return SectorBourseModPlugin.previewOrder(command);
          }

          @Override
          public Optional<OrderPreviewV1> previewMarginLong(OrderSubmissionCommandV1 command) {
            return SectorBourseModPlugin.previewMarginLongOrder(command);
          }

          @Override
          public Optional<StockShortPreviewV1> previewOpenShort(OrderSubmissionCommandV1 command) {
            return SectorBourseModPlugin.previewOpenShortOrder(command);
          }

          @Override
          public Optional<OrderPreviewV1> previewCloseShort(OrderSubmissionCommandV1 command) {
            return SectorBourseModPlugin.previewCloseShortOrder(command);
          }

          @Override
          public Optional<OrderResultV1> submitAndExecute(
              OrderSubmissionCommandV1 command, String executionId) {
            return SectorBourseModPlugin.submitAndExecuteOrder(command, executionId);
          }

          @Override
          public Optional<OrderResultV1> submitMarginLong(
              OrderSubmissionCommandV1 command, String executionId) {
            return SectorBourseModPlugin.submitMarginLongOrder(command, executionId);
          }

          @Override
          public Optional<OrderResultV1> submitOpenShort(
              OrderSubmissionCommandV1 command, String executionId) {
            return SectorBourseModPlugin.submitOpenShortOrder(command, executionId);
          }

          @Override
          public Optional<OrderResultV1> submitCloseShort(
              OrderSubmissionCommandV1 command, String executionId) {
            return SectorBourseModPlugin.submitCloseShortOrder(command, executionId);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> previewCommodityOpen(
              String sourceModId, String commodityId, long quantityUnits) {
            return SectorBourseModPlugin.previewCommodityOpen(
                sourceModId, commodityId, quantityUnits);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> previewCommodityClose(
              String contractInstrumentId, long quantityUnits) {
            return SectorBourseModPlugin.previewCommodityClose(contractInstrumentId, quantityUnits);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityTradeResultV1> openCommodityPosition(
              String requestId, String sourceModId, String commodityId, long quantityUnits) {
            return SectorBourseModPlugin.openCommodityPosition(
                requestId, sourceModId, commodityId, quantityUnits);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityTradeResultV1> closeCommodityPosition(
              String requestId, String contractInstrumentId, long quantityUnits) {
            return SectorBourseModPlugin.closeCommodityPosition(
                requestId, contractInstrumentId, quantityUnits);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityMarkResultV1> markCommodityContracts(
              java.util.List<String> contractInstrumentIds) {
            return SectorBourseModPlugin.markCommodityContracts(contractInstrumentIds);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityExpiryResultV1> settleCommodityExpiry(
              String requestId, String contractInstrumentId) {
            return SectorBourseModPlugin.settleCommodityExpiry(requestId, contractInstrumentId);
          }

          @Override
          public Optional<LiveRuntimeClientV1.CommodityBookViewV1> readCommodityBook(
              String accountId, String contractInstrumentId) {
            return SectorBourseModPlugin.readCommodityBook(accountId, contractInstrumentId);
          }

          @Override
          public Optional<FundCommandResultUiV1> submitFundSubscription(
              String fundId, long amountMinorUnits, long authoritySequence) {
            return fundCommandAdapter.subscribe(fundId, amountMinorUnits, authoritySequence);
          }

          @Override
          public Optional<FundCommandResultUiV1> submitFundRedemption(
              String fundId, long units, long authoritySequence) {
            return fundCommandAdapter.redeem(fundId, units, authoritySequence);
          }

          @Override
          public Optional<FundCommandResultUiV1> cancelFundOrder(
              String orderId, long authoritySequence) {
            return fundCommandAdapter.cancel(orderId, authoritySequence);
          }

          @Override
          public Optional<FundCommandResultUiV1> prepareFundSettlement(
              String orderId, long authoritySequence) {
            return fundCommandAdapter.prepareSettlement(orderId, authoritySequence);
          }

          @Override
          public Optional<OrderResultV1> cancel(OrderCancelCommandV1 command) {
            return SectorBourseModPlugin.cancelOrder(command);
          }

          @Override
          public Optional<WalletShortTransactionResultV1> executeWalletTransaction(
              WalletShortTransactionModeV1 mode, Money amount, String requestId) {
            return SectorBourseModPlugin.executeWalletTransaction(mode, amount, requestId);
          }

          @Override
          public WalletRecoverySnapshotV1 walletRecoverySnapshot() {
            return SectorBourseModPlugin.walletRecoverySnapshot();
          }

          @Override
          public Optional<TerminationSettlementResultV1> settleNpcTermination(
              String accountId, String instrumentId, String idempotencyKey) {
            return SectorBourseModPlugin.settleNpcTermination(
                accountId, instrumentId, idempotencyKey);
          }
        };
    TradingTerminalDialogPlugin plugin =
        new TradingTerminalDialogPlugin(
            provider,
            initialSnapshot,
            sessionProvider,
            // 适配桥让对话框只依赖 UI 端口，而不依赖游戏插件的可变静态字段。
            commandProvider,
            SectorBourseModPlugin::persistenceStatus,
            new CompanyCatalogMigrationUiPort() {
              @Override
              public PreviewV1 preview(String locale) {
                return SectorBourseModPlugin.previewCompanyCatalogMigrationForUi(locale);
              }

              @Override
              public ResultV1 confirm(String confirmationToken) {
                return SectorBourseModPlugin.confirmCompanyCatalogMigrationForUi(confirmationToken);
              }
            },
            localization,
            creditAmountFormatter,
            displaySettings,
            tradingSettings,
            productQuoteProvider,
            fundUiProvider,
            dividendUiProvider,
            dividendUiProvider,
            indexLevelProvider,
            StarsectorTerminalTestTools.load(
                provider,
                sessionProvider,
                commandProvider,
                SectorBourseModPlugin::persistenceStatus,
                localization));
    try {
      // 调用后对话框插件归游戏所有；异常转换为打开失败，使战役能力可自行禁用而不留下半初始化 UI。
      boolean shown = ui.showInteractionDialog(plugin, sector.getPlayerFleet());
      if (!shown) {
        SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-LAUNCH-DIALOG", "dialog not shown");
      }
      return shown;
    } catch (RuntimeException | LinkageError failure) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-LAUNCH-FAILED", "interaction dialog", failure);
      return false;
    }
  }
}
