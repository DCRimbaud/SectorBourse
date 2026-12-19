/*
 * 职责：为玩家分红页提供不依赖 nativebridge 类型的公告、claim、回执和支付项视图。
 * 输入输出：账户、当前报价标的和活动场景输出不可变分红 UI 视图。
 * 边界：只读；支付通过独立 DividendPaymentUiCommandPort，且命令只接收 claimId。
 */
package org.sectorbourse.adapters.starsector.ui;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** 玩家分红页只读窄端口。 */
@FunctionalInterface
public interface DividendUiProvider {
  /**
   * 读取指定玩家账户的分红视图。
   *
   * @param accountId 玩家账户
   * @param quotedInstrumentIds 当前可展示报价的标的；空集合表示无报价
   * @param activeScenario 可选的 UI 场景名称
   * @return runtime 存在时的不可变视图
   */
  Optional<DividendUiViewV1> read(
      String accountId, Set<String> quotedInstrumentIds, String activeScenario);

  /** 公告生命周期。 */
  enum DividendActionStatusUiV1 {
    ANNOUNCED,
    RECORDED,
    PAYABLE,
    PAID,
    CANCELLED
  }

  /** 应收或应付方向。 */
  enum DividendDirectionUiV1 {
    RECEIVABLE,
    PAYABLE
  }

  /** 支付回执状态。 */
  enum DividendPaymentStatusUiV1 {
    FAILED,
    PARTIALLY_PAID,
    PAID
  }

  /** 一条分红公告。 */
  final class DividendActionUiV1 {
    private final String actionId;
    private final String companyId;
    private final String instrumentId;
    private final long announceDay;
    private final long recordDay;
    private final long exDay;
    private final long payDay;
    private final long amountPerShareMinorUnits;
    private final DividendActionStatusUiV1 status;
    private final boolean quoteAvailable;

    /** 创建不可变公告。 */
    public DividendActionUiV1(
        String actionId,
        String companyId,
        String instrumentId,
        long announceDay,
        long recordDay,
        long exDay,
        long payDay,
        long amountPerShareMinorUnits,
        DividendActionStatusUiV1 status,
        boolean quoteAvailable) {
      this.actionId = requireText(actionId, "actionId");
      this.companyId = requireText(companyId, "companyId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.announceDay = nonNegative(announceDay, "announceDay");
      this.recordDay = nonNegative(recordDay, "recordDay");
      this.exDay = nonNegative(exDay, "exDay");
      this.payDay = nonNegative(payDay, "payDay");
      if (announceDay > recordDay || recordDay >= exDay || exDay > payDay) {
        throw new IllegalArgumentException("dividend action day ordering is invalid");
      }
      this.amountPerShareMinorUnits = positive(amountPerShareMinorUnits, "amountPerShare");
      this.status = Objects.requireNonNull(status, "status");
      this.quoteAvailable = quoteAvailable;
    }

    public String actionId() {
      return actionId;
    }

    public String companyId() {
      return companyId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long announceDay() {
      return announceDay;
    }

    public long recordDay() {
      return recordDay;
    }

    public long exDay() {
      return exDay;
    }

    public long payDay() {
      return payDay;
    }

    public long amountPerShareMinorUnits() {
      return amountPerShareMinorUnits;
    }

    public DividendActionStatusUiV1 status() {
      return status;
    }

    public boolean quoteAvailable() {
      return quoteAvailable;
    }
  }

  /** 玩家账户的 record-day claim。 */
  final class DividendClaimUiV1 {
    private final String claimId;
    private final String actionId;
    private final String instrumentId;
    private final long quantityUnits;
    private final DividendDirectionUiV1 direction;
    private final long amountMinorUnits;
    private final long recordDay;

    public DividendClaimUiV1(
        String claimId,
        String actionId,
        String instrumentId,
        long quantityUnits,
        DividendDirectionUiV1 direction,
        long amountMinorUnits,
        long recordDay) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.quantityUnits = positive(quantityUnits, "quantityUnits");
      this.direction = Objects.requireNonNull(direction, "direction");
      this.amountMinorUnits = positive(amountMinorUnits, "amountMinorUnits");
      this.recordDay = nonNegative(recordDay, "recordDay");
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public long quantityUnits() {
      return quantityUnits;
    }

    public DividendDirectionUiV1 direction() {
      return direction;
    }

    public long amountMinorUnits() {
      return amountMinorUnits;
    }

    public long recordDay() {
      return recordDay;
    }
  }

  /** claim 最新支付回执。 */
  final class DividendReceiptUiV1 {
    private final String claimId;
    private final String actionId;
    private final DividendPaymentStatusUiV1 status;
    private final long previousCumulativePaidMinorUnits;
    private final long paymentAmountMinorUnits;
    private final long cumulativePaidMinorUnits;
    private final long remainingAmountMinorUnits;
    private final long observedDay;

    public DividendReceiptUiV1(
        String claimId,
        String actionId,
        DividendPaymentStatusUiV1 status,
        long previousCumulativePaidMinorUnits,
        long paymentAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits,
        long observedDay) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.status = Objects.requireNonNull(status, "status");
      this.previousCumulativePaidMinorUnits =
          nonNegative(previousCumulativePaidMinorUnits, "previousCumulativePaid");
      this.paymentAmountMinorUnits = nonNegative(paymentAmountMinorUnits, "paymentAmount");
      this.cumulativePaidMinorUnits = nonNegative(cumulativePaidMinorUnits, "cumulativePaid");
      this.remainingAmountMinorUnits = nonNegative(remainingAmountMinorUnits, "remainingAmount");
      this.observedDay = nonNegative(observedDay, "observedDay");
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public DividendPaymentStatusUiV1 status() {
      return status;
    }

    public long previousCumulativePaidMinorUnits() {
      return previousCumulativePaidMinorUnits;
    }

    public long paymentAmountMinorUnits() {
      return paymentAmountMinorUnits;
    }

    public long cumulativePaidMinorUnits() {
      return cumulativePaidMinorUnits;
    }

    public long remainingAmountMinorUnits() {
      return remainingAmountMinorUnits;
    }

    public long observedDay() {
      return observedDay;
    }
  }

  /** 当前可支付的 receivable/payable item。 */
  final class DividendPaymentItemUiV1 {
    private final String claimId;
    private final String actionId;
    private final String instrumentId;
    private final DividendDirectionUiV1 direction;
    private final long claimAmountMinorUnits;
    private final long cumulativePaidMinorUnits;
    private final long remainingAmountMinorUnits;

    public DividendPaymentItemUiV1(
        String claimId,
        String actionId,
        String instrumentId,
        DividendDirectionUiV1 direction,
        long claimAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits) {
      this.claimId = requireText(claimId, "claimId");
      this.actionId = requireText(actionId, "actionId");
      this.instrumentId = requireText(instrumentId, "instrumentId");
      this.direction = Objects.requireNonNull(direction, "direction");
      this.claimAmountMinorUnits = positive(claimAmountMinorUnits, "claimAmount");
      this.cumulativePaidMinorUnits = nonNegative(cumulativePaidMinorUnits, "cumulativePaid");
      this.remainingAmountMinorUnits = positive(remainingAmountMinorUnits, "remainingAmount");
    }

    public String claimId() {
      return claimId;
    }

    public String actionId() {
      return actionId;
    }

    public String instrumentId() {
      return instrumentId;
    }

    public DividendDirectionUiV1 direction() {
      return direction;
    }

    public long claimAmountMinorUnits() {
      return claimAmountMinorUnits;
    }

    public long cumulativePaidMinorUnits() {
      return cumulativePaidMinorUnits;
    }

    public long remainingAmountMinorUnits() {
      return remainingAmountMinorUnits;
    }
  }

  /** 玩家分红视图。 */
  final class DividendUiViewV1 {
    private final long authoritySequence;
    private final long serviceDay;
    private final String activeScenario;
    private final List<DividendActionUiV1> actions;
    private final List<DividendClaimUiV1> claims;
    private final List<DividendReceiptUiV1> receipts;
    private final List<DividendPaymentItemUiV1> paymentItems;

    public DividendUiViewV1(
        long authoritySequence,
        long serviceDay,
        String activeScenario,
        List<DividendActionUiV1> actions,
        List<DividendClaimUiV1> claims,
        List<DividendReceiptUiV1> receipts,
        List<DividendPaymentItemUiV1> paymentItems) {
      this.authoritySequence = nonNegative(authoritySequence, "authoritySequence");
      this.serviceDay = nonNegative(serviceDay, "serviceDay");
      this.activeScenario = activeScenario;
      this.actions = immutableSorted(actions, value -> value.actionId(), "actions");
      this.claims = immutableSorted(claims, value -> value.claimId(), "claims");
      this.receipts = immutableSorted(receipts, value -> value.claimId(), "receipts");
      this.paymentItems =
          immutableSorted(
              paymentItems, value -> value.actionId() + "\u0000" + value.claimId(), "paymentItems");
    }

    public long authoritySequence() {
      return authoritySequence;
    }

    public long serviceDay() {
      return serviceDay;
    }

    public Optional<String> activeScenario() {
      return Optional.ofNullable(activeScenario);
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendActionUiV1> actions() {
      return actions;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendClaimUiV1> claims() {
      return claims;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendReceiptUiV1> receipts() {
      return receipts;
    }

    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification = "The list is copied and wrapped with Collections.unmodifiableList.")
    public List<DividendPaymentItemUiV1> paymentItems() {
      return paymentItems;
    }
  }

  /** 内部文本校验。 */
  static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    String checked = value.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return checked;
  }

  /** 内部非负校验。 */
  static long nonNegative(long value, String name) {
    if (value < 0L) {
      throw new IllegalArgumentException(name + " must be non-negative");
    }
    return value;
  }

  /** 内部正数校验。 */
  static long positive(long value, String name) {
    if (value <= 0L) {
      throw new IllegalArgumentException(name + " must be positive");
    }
    return value;
  }

  /** 内部稳定排序复制。 */
  static <T> List<T> immutableSorted(List<T> values, Identity<T> identity, String name) {
    Objects.requireNonNull(values, name);
    List<T> copied = new ArrayList<T>(values.size());
    Set<String> identities = new TreeSet<String>();
    for (T value : values) {
      T checked = Objects.requireNonNull(value, name);
      if (!identities.add(identity.of(checked))) {
        throw new IllegalArgumentException(name + " contains duplicate identities");
      }
      copied.add(checked);
    }
    Collections.sort(copied, (left, right) -> identity.of(left).compareTo(identity.of(right)));
    return Collections.unmodifiableList(copied);
  }

  /**
   * 排序身份投影。
   *
   * @param <T> 被投影值类型
   */
  @FunctionalInterface
  interface Identity<T> {
    String of(T value);
  }
}
