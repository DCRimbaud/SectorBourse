/*
 * 职责：交易终端的 Starsector 组合根，只持有唯一会话控制器并接入 UI 刷新钩子。
 * 边界：入口不保留布局、presenter、input 或 GL 实现；具体职责由父类分域承担。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Optional;
import java.util.function.Supplier;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.NumericInputTarget;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/** 交易终端对话框薄入口；保留既有公开构造器和单一会话控制器组合。 */
public final class TradingTerminalDialogPlugin extends TradingTerminalWorkstationInputV1 {
  private final TradingTerminalSessionController session;

  public TradingTerminalDialogPlugin(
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
      TerminalTestToolHost testTools) {
    this.session =
        new TradingTerminalSessionController(
            snapshotProvider,
            initialSnapshot,
            runtimeProvider,
            commandProvider,
            persistenceStatusProvider,
            companyCatalogMigrationPort,
            localization,
            creditAmountFormatter,
            displaySettings,
            tradingSettings,
            testTools);
    this.session.attachUiHooks(
        new TradingTerminalSessionController.UiHooks() {

          @Override
          public void render() {
            TradingTerminalDialogPlugin.this.render();
          }

          @Override
          public void renderLocal() {
            TradingTerminalDialogPlugin.this.renderLocal();
          }

          @Override
          public void rebuildChartRegion() {
            TradingTerminalDialogPlugin.this.rebuildWorkstationRegion(WorkstationRegionId.CHART);
          }

          @Override
          public void shiftMarketPage(int delta) {
            TradingTerminalDialogPlugin.this.shiftMarketPage(delta);
          }

          @Override
          public void shiftMarketScreenerPage(int delta) {
            TradingTerminalDialogPlugin.this.shiftMarketScreenerPage(delta);
          }

          @Override
          public boolean refreshCompanyRailContentInPlace() {
            return TradingTerminalDialogPlugin.this.refreshCompanyRailContentInPlace();
          }

          @Override
          public void setCompanyRailSearchText(String text) {
            if (TradingTerminalDialogPlugin.this.companyRailView != null) {
              TradingTerminalDialogPlugin.this.companyRailView.setSearchText(text);
            }
          }

          @Override
          public void openCompanyFilterPopover(boolean factionFilter) {
            TradingTerminalDialogPlugin.this.openCompanyFilterPopover(factionFilter);
          }

          @Override
          public void closeCompanyFilterPopover() {
            TradingTerminalDialogPlugin.this.closeCompanyFilterPopover();
          }

          @Override
          public void openMarketIndustryFilterPopover() {
            TradingTerminalDialogPlugin.this.openMarketIndustryFilterPopover();
          }

          @Override
          public void closeMarketIndustryFilterPopover() {
            TradingTerminalDialogPlugin.this.closeMarketIndustryFilterPopover();
          }

          @Override
          public void openMarketRankingOverlay() {
            TradingTerminalDialogPlugin.this.openMarketRankingOverlay();
          }

          @Override
          public void closeMarketRankingOverlay() {
            TradingTerminalDialogPlugin.this.closeMarketRankingOverlay();
          }

          @Override
          public void refreshNumericInputOverlay() {
            TradingTerminalDialogPlugin.this.refreshNumericInputOverlay();
          }

          @Override
          public void clearNumericInputView() {
            TradingTerminalDialogPlugin.this.numericInputUiRoot = null;
            TradingTerminalDialogPlugin.this.numericInputView = null;
          }

          @Override
          public void clearCompanyRailFocus() {
            if (TradingTerminalDialogPlugin.this.companyRailUiRoot != null) {
              TradingTerminalDialogPlugin.this.companyRailUiRoot.requestFocus(null);
            }
          }

          @Override
          public String currentNumericInputText(String fallback) {
            return TradingTerminalDialogPlugin.this.numericInputView == null
                ? fallback
                : TradingTerminalDialogPlugin.this.numericInputView.text().trim();
          }

          @Override
          public void openNumericInput(NumericInputTarget target) {
            TradingTerminalDialogPlugin.this.openNumericInput(target);
          }

          @Override
          public void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
            TradingTerminalDialogPlugin.this.openCustomQuantityDialog(ticketType);
          }

          @Override
          public void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
            TradingTerminalDialogPlugin.this.openCustomPriceDialog(ticketType);
          }

          @Override
          public void openCustomCreditsDialog(boolean deposit) {
            TradingTerminalDialogPlugin.this.openCustomCreditsDialog(deposit);
          }

          @Override
          public void closeWorkstation() {
            TradingTerminalDialogPlugin.this.closeWorkstation();
          }

          @Override
          public void refreshChartReadoutLabel() {
            TradingTerminalDialogPlugin.this.refreshChartReadoutLabel();
          }
        });
  }

  @Override
  TradingTerminalSessionController session() {
    return session;
  }
}
