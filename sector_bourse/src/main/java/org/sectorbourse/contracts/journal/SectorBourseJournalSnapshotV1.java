// 综合日志快照：组合期初余额日志、公司目录绑定、新闻档案、停产基线和开局配置。
// 钱包短事务不再持久 journal；解码必须重建子日志、验证哈希闭包并保持规范序列。
// 最近修改：2026-12-20。
package org.sectorbourse.contracts.journal;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;

/**
 * 针对根覆盖期初余额日记账分录的不可变持久化快照。
 *
 * <p>钱包 intent/journal 不属于该组合；钱包短事务只由 Rust owner 线程内存状态机持有， 不写入任何持久化检查点。
 */
public final class SectorBourseJournalSnapshotV1 {
  private final OpeningBalanceIntentJournalSnapshotV1 openingBalance;
  private final CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings;
  private final CompanyNewsArchiveSnapshotV1 companyNewsArchive;
  private final IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger;
  private final Optional<CampaignStartConfigurationV1> campaignStartConfiguration;
  private final String snapshotHash;

  /** 创建一个经过校验的期初日记账快照。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "OpeningBalanceIntentJournalSnapshotV1 is deeply immutable.")
  public SectorBourseJournalSnapshotV1(OpeningBalanceIntentJournalSnapshotV1 openingBalance) {
    this(openingBalance, new CompanyCatalogBindingJournalSnapshotV1());
  }

  /** 创建带公司目录兼容绑定的日记账快照。 */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings) {
    this(openingBalance, companyCatalogBindings, new CompanyNewsArchiveSnapshotV1());
  }

  /** 创建带公司历史新闻档案的日记账快照。 */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings,
      CompanyNewsArchiveSnapshotV1 companyNewsArchive) {
    this(
        openingBalance,
        companyCatalogBindings,
        companyNewsArchive,
        IndustryDisruptionLedgerSnapshotV1.empty());
  }

  /** 创建带停产恢复差分基线的日记账快照。 */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings,
      CompanyNewsArchiveSnapshotV1 companyNewsArchive,
      IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger) {
    this(
        openingBalance, companyCatalogBindings, companyNewsArchive, industryDisruptionLedger, null);
  }

  /** 创建带可选开局配置载荷的 journal 快照。 */
  public SectorBourseJournalSnapshotV1(
      OpeningBalanceIntentJournalSnapshotV1 openingBalance,
      CompanyCatalogBindingJournalSnapshotV1 companyCatalogBindings,
      CompanyNewsArchiveSnapshotV1 companyNewsArchive,
      IndustryDisruptionLedgerSnapshotV1 industryDisruptionLedger,
      CampaignStartConfigurationV1 campaignStartConfiguration) {
    this.openingBalance = Objects.requireNonNull(openingBalance, "openingBalance");
    this.companyCatalogBindings =
        Objects.requireNonNull(companyCatalogBindings, "companyCatalogBindings");
    this.companyNewsArchive = Objects.requireNonNull(companyNewsArchive, "companyNewsArchive");
    this.industryDisruptionLedger =
        Objects.requireNonNull(industryDisruptionLedger, "industryDisruptionLedger");
    this.campaignStartConfiguration = Optional.ofNullable(campaignStartConfiguration);
    this.snapshotHash = SectorBourseJournalCanonicalHash.snapshot(this);
  }

  /** 返回期初余额快照。 */
  public OpeningBalanceIntentJournalSnapshotV1 openingBalance() {
    return openingBalance;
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

  /** 返回规范日记账快照哈希。 */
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
