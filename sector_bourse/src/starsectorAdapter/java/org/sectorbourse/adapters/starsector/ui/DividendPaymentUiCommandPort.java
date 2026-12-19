/*
 * 职责：把玩家支付动作限制为 claimId，不接收可由 UI 篡改的金额或剩余额。
 * 边界：只调用活动 Rust authority；成功必须来自 COMMITTED/REPLAYED 账本回执。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Objects;

/** 玩家分红支付命令端口。 */
public interface DividendPaymentUiCommandPort {
  /**
   * 支付一个当前 receivable/payable item。
   *
   * @param claimId claim 身份，仅作为内部 optionData 传递
   * @return 账本结算结果或明确拒绝
   */
  DividendPaymentUiResultV1 settle(String claimId);

  /** 支付结果状态。 */
  enum StatusV1 {
    COMMITTED,
    REPLAYED,
    REJECTED
  }

  /** 不含 UI 可伪造金额的分红支付结果。 */
  final class DividendPaymentUiResultV1 {
    private final StatusV1 status;
    private final String claimId;
    private final long authoritySequence;
    private final long paymentAmountMinorUnits;
    private final String reasonCode;

    private DividendPaymentUiResultV1(
        StatusV1 status,
        String claimId,
        long authoritySequence,
        long paymentAmountMinorUnits,
        String reasonCode) {
      this.status = Objects.requireNonNull(status, "status");
      this.claimId = DividendUiProvider.requireText(claimId, "claimId");
      this.authoritySequence =
          DividendUiProvider.nonNegative(authoritySequence, "authoritySequence");
      this.paymentAmountMinorUnits =
          DividendUiProvider.nonNegative(paymentAmountMinorUnits, "paymentAmountMinorUnits");
      this.reasonCode = reasonCode == null ? "" : reasonCode;
    }

    /** 创建已由账本确认的结果。 */
    public static DividendPaymentUiResultV1 settled(
        boolean replayed, String claimId, long authoritySequence, long paymentAmountMinorUnits) {
      return new DividendPaymentUiResultV1(
          replayed ? StatusV1.REPLAYED : StatusV1.COMMITTED,
          claimId,
          authoritySequence,
          paymentAmountMinorUnits,
          "");
    }

    /** 创建失败关闭结果。 */
    public static DividendPaymentUiResultV1 rejected(String claimId, String reasonCode) {
      return new DividendPaymentUiResultV1(StatusV1.REJECTED, claimId, 0L, 0L, reasonCode);
    }

    public StatusV1 status() {
      return status;
    }

    public String claimId() {
      return claimId;
    }

    public long authoritySequence() {
      return authoritySequence;
    }

    public long paymentAmountMinorUnits() {
      return paymentAmountMinorUnits;
    }

    public String reasonCode() {
      return reasonCode;
    }

    public boolean ledgerConfirmed() {
      return status == StatusV1.COMMITTED || status == StatusV1.REPLAYED;
    }
  }
}
