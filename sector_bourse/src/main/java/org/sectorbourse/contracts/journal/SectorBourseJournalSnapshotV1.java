// 综合日志快照：组合开盘余额日志与钱包 Saga 日志，并绑定保存代际和日志哈希。
// 解码必须重建子日志、验证哈希闭包并保持规范序列；缺失或跨代子日志不得发布。
// 最近修改：2026-12-12。
package org.sectorbourse.contracts.journal;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;

/**
 * 针对根覆盖期初余额日记账分录的不可变持久化快照。
 *
 * <p>这是放入单个世代的 {@code journal} 部分的领域组合。它不 包含市场、账户、公司或 UI 状态；这些领域仍保持独立所有权。
 *
 * <p>保存尝试的运行时状态被有意排除。其候选根标识将依赖 于此日记账，而此日记账哈希又已依赖候选根，从而形成 一个无法满足的持久化循环。
 */
public final class SectorBourseJournalSnapshotV1 {
  private final OpeningBalanceIntentJournalSnapshotV1 openingBalance;
  private final WalletSagaJournalSnapshotV1 walletJournal;
  private final CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings;
  private final CompanyNewsArchiveSnapshotV1 companyNewsArchive;
  private final IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger;
  private final Optional<CampaignStartConfigurationV1> campaignStartConfiguration;
  private final String snapshotHash;

  /**
   * 创建一个经过校验的日记账快照。
   *
   * @param openingBalance 完整的期初意图快照
   * @throws NullPointerException 如果期初快照为 {@code null}
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "OpeningBalanceIntentJournalSnapshotV1 is deeply immutable.")
  public SectorBourseJournalSnapshotV1(OpeningBalanceIntentJournalSnapshotV1 openingBalance) {
    this(openingBalance, new WalletSagaJournalSnapshotV1(Collections.<WalletIntent>emptyList()));
  }

  /**
   * 创建一个带可选钱包 saga 意图的日记账快照。
   *
   * @param openingBalance 完整的期初意图快照
   * @param walletJournal 钱包 saga 日记账快照
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      WalletSagaJournalSnapshotV1 walletJournal) {
    this(openingBalance, walletJournal, new CompanyCatalogBindingJournalSnapshotV1());
  }

  /**
   * 创建带公司目录兼容绑定的日记账快照。
   *
   * @param openingBalance 完整的期初意图快照
   * @param walletJournal 钱包 saga 日记账快照
   * @param companyCatalogBindings 旧公司键到 portable 目录编号的绑定
   */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      WalletSagaJournalSnapshotV1 walletJournal,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings) {
    this(openingBalance, walletJournal, companyCatalogBindings, new CompanyNewsArchiveSnapshotV1());
  }

  /**
   * 创建带公司历史新闻档案的日记账快照。
   *
   * @param openingBalance 完整的期初意图快照
   * @param walletJournal 钱包 saga 日记账快照
   * @param companyCatalogBindings 旧公司键到 portable 目录编号的绑定
   * @param companyNewsArchive 完整历史新闻档案
   */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      WalletSagaJournalSnapshotV1 walletJournal,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings,
      CompanyNewsArchiveSnapshotV1 companyNewsArchive) {
    this(
        openingBalance,
        walletJournal,
        companyCatalogBindings,
        companyNewsArchive,
        IndustryDisruptionLedgerSnapshotV1.empty());
  }

  /**
   * 创建带停产恢复差分基线的日记账快照。
   *
   * @param openingBalance 完整期初余额快照
   * @param walletJournal 钱包 saga 日记账快照
   * @param companyCatalogBindings 旧公司键到 portable 目录编号的兼容绑定
   * @param companyNewsArchive 完整历史新闻档案
   * @param industryDisruptionLedger 最近一次完整产业停产观察基线
   */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      WalletSagaJournalSnapshotV1 walletJournal,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings,
      CompanyNewsArchiveSnapshotV1 companyNewsArchive,
      IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger) {
    this(
        openingBalance,
        walletJournal,
        companyCatalogBindings,
        companyNewsArchive,
        industryDisruptionLedger,
        null);
  }

  /**
   * 创建带可选开局配置载荷的 journal 快照。
   *
   * @param openingBalance 完整期初余额快照
   * @param walletJournal 钱包 saga 日记账快照
   * @param companyCatalogBindings 旧公司键到 portable 目录编号的兼容绑定
   * @param companyNewsArchive 完整历史新闻档案
   * @param industryDisruptionLedger 最近一次完整产业停产观察基线
   * @param campaignStartConfiguration 可选开局冻结配置；旧 v1-v4 快照为 {@code null}
   */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      WalletSagaJournalSnapshotV1 walletJournal,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings,
      CompanyNewsArchiveSnapshotV1 companyNewsArchive,
      IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger,
      CampaignStartConfigurationV1 campaignStartConfiguration) {
    this.openingBalance = Objects.requireNonNull(openingBalance, "openingBalance");
    this.walletJournal = Objects.requireNonNull(walletJournal, "walletJournal");
    this.companyCatalogBindings =
        Objects.requireNonNull(companyCatalogBindings, "companyCatalogBindings");
    this.companyNewsArchive = Objects.requireNonNull(companyNewsArchive, "companyNewsArchive");
    this.industryDisruptionLedger =
        Objects.requireNonNull(industryDisruptionLedger, "industryDisruptionLedger");
    this.campaignStartConfiguration = Optional.ofNullable(campaignStartConfiguration);
    this.snapshotHash = SectorBourseJournalCanonicalHash.snapshot(this);
  }

  /**
   * 返回期初余额快照。
   *
   * @return 期初日记账快照
   */
  public OpeningBalanceIntentJournalSnapshotV1 openingBalance() {
    return openingBalance;
  }

  /**
   * 返回钱包 saga 日记账快照。
   *
   * @return 不可变钱包日记账快照
   */
  public WalletSagaJournalSnapshotV1 walletJournal() {
    return walletJournal;
  }

  /** 返回旧公司键到 portable 目录编号的兼容绑定。 */
  public CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings() {
    return companyCatalogBindings;
  }

  /** 返回完整公司历史新闻档案。 */
  public CompanyNewsArchiveSnapshotV1 companyNewsArchive() {
    return companyNewsArchive;
  }

  /** 返回停产恢复差分使用的已提交设施基线。 */
  public IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger() {
    return industryDisruptionLedger;
  }

  /** 返回新版本写入的开局冻结配置；旧 v1-v4 快照为空。 */
  public Optional<CampaignStartConfigurationV1> campaignStartConfiguration() {
    return campaignStartConfiguration;
  }

  /**
   * 返回规范日记账快照哈希。
   *
   * @return 小写 SHA-256 快照哈希
   */
  public String snapshotHash() {
    return snapshotHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SectorBourseJournalSnapshotV1)) {
      return false;
    }
    return snapshotHash.equals(((SectorBourseJournalSnapshotV1) other).snapshotHash);
  }

  @Override
  public int hashCode() {
    return snapshotHash.hashCode();
  }
}
