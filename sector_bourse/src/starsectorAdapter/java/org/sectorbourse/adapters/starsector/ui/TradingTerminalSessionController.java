/*
 * 职责：作为交易终端会话的薄组合根，构造并校验依赖后委托状态、presenter 与 input 父类职责。
 * 边界：入口不保存第二份业务或视图状态；只处理当前战役会话的依赖装配。
 * 线程/生命周期：只由战役主线程上的 TradingTerminalSessionController 持有与释放。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.CompanyDisplayNameSettings;
import org.sectorbourse.adapters.starsector.settings.StockOnlyProductScopeV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.NavigationState;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/** 交易终端会话的薄组合根；构造并校验会话依赖，状态、presenter 与 input 由父类分域持有。 */
final class TradingTerminalSessionController extends TradingTerminalSessionInputV1 {
  TradingTerminalSessionController(
      Supplier<Optional<GameEconomySnapshot>> snapshotProvider,
      Optional<GameEconomySnapshot> initialSnapshot,
      TradingSessionProvider runtimeProvider,
      TradingCommandProvider commandProvider,
      Supplier<PersistenceStatusSummaryV1> persistenceStatusProvider,
      CompanyCatalogMigrationUiPort companyCatalogMigrationPort,
      TerminalLocalization localization,
      CreditAmountFormatterPortV1 creditAmountFormatter,
      TerminalDisplaySettingsV1 displaySettings,
      TerminalTradingSettingsV1 tradingSettings,
      ProductQuoteUiProvider productQuoteProvider,
      DividendUiProvider dividendUiProvider,
      DividendPaymentUiCommandPort dividendCommandPort,
      TerminalTestToolHost testTools) {
    this.snapshotProvider = snapshotProvider;
    this.snapshot = initialSnapshot;
    this.runtimeProvider = runtimeProvider;
    this.commandProvider = commandProvider;
    this.persistenceStatusProvider = persistenceStatusProvider;
    this.companyCatalogMigrationPort =
        Objects.requireNonNull(companyCatalogMigrationPort, "companyCatalogMigrationPort");
    this.localization = localization;
    this.companyDisplayNames = CompanyDisplayNameSettings.load();
    this.companyCatalog = CompanyCatalogSettings.load();
    this.companyCatalogEligibility =
        new StarsectorCompanyCatalogInstrumentEligibilityV1(companyCatalog);
    this.creditAmountFormatter =
        Objects.requireNonNull(creditAmountFormatter, "creditAmountFormatter");
    this.displaySettings = Objects.requireNonNull(displaySettings, "displaySettings");
    applyDirectionColorConvention(this.displaySettings, this.localization);
    this.campaignDiagnostics = SectorBourseModPlugin.currentCampaignDiagnostics();
    this.uiRuntimeLog = new TerminalUiRuntimeLog(this.displaySettings, this.campaignDiagnostics);
    TradingWorkstationDataChainHealthV1.verifyManifest(this.campaignDiagnostics, this.uiRuntimeLog);
    this.tradingSettings = Objects.requireNonNull(tradingSettings, "tradingSettings");
    this.stockOnlyProductScope = StockOnlyProductScopeV1.enabled();
    this.ticketMarginLeverage =
        MarginLeverageV1.clampToMaximum(
            MarginLeverageV1.DEFAULT_HALF_UNITS, tradingSettings.maximumMarginLeverageHalfUnits());
    this.productQuoteProvider =
        stockOnlyProductScope ? Optional.empty() : Optional.ofNullable(productQuoteProvider);
    this.dividendUiProvider = Optional.ofNullable(dividendUiProvider);
    this.dividendCommandPort = Optional.ofNullable(dividendCommandPort);
    this.testTools = Objects.requireNonNull(testTools, "testTools");
    this.orderTimeInForce = tradingSettings.defaultTimeInForce();
    this.ticketAutoBatch = true;
    this.orderQuantityDraft = Long.toString(tradingSettings.primaryOrderQuantity());
    this.walletDepositDraft = Long.toString(tradingSettings.walletDepositCredits());
    this.walletWithdrawalDraft = Long.toString(tradingSettings.walletWithdrawalCredits());
    this.navigation =
        NavigationState.initial(
            WorkspaceId.canonicalForNavigation(displaySettings.initialWorkspace()));
  }
}
