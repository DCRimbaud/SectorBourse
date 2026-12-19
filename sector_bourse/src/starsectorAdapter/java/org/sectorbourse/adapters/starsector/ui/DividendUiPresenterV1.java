/*
 * 职责：承载 Rust ABI80 已判定状态、排序和支付原因码的分红页只读投影 DTO。
 * 边界：静态入口只委托 Rust 适配器，不判断空状态、可支付性、排序或原因码。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendClaimUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentItemUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendReceiptUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;

/** 玩家分红页纯呈现投影入口与只读 DTO。 */
final class DividendUiPresenterV1 {
  private DividendUiPresenterV1() {}

  /** 页面状态。 */
  enum StateV1 {
    NO_RUNTIME,
    NO_ANNOUNCEMENTS,
    NO_QUOTES,
    NO_CLAIMS,
    NOT_PAY_DAY,
    NO_PAYABLE_ITEMS,
    READY
  }

  /** 当前支付项的可读投影。 */
  static final class PaymentViewV1 {
    private final DividendPaymentItemUiV1 item;
    private final DividendReceiptUiV1 receipt;
    private final boolean canPay;
    private final String reasonCode;

    PaymentViewV1(
        DividendPaymentItemUiV1 item,
        DividendReceiptUiV1 receipt,
        boolean canPay,
        String reasonCode) {
      this.item = Objects.requireNonNull(item, "item");
      this.receipt = receipt;
      this.canPay = canPay;
      this.reasonCode = reasonCode == null ? "" : reasonCode;
    }

    public DividendPaymentItemUiV1 item() {
      return item;
    }

    public Optional<DividendReceiptUiV1> receipt() {
      return Optional.ofNullable(receipt);
    }

    public boolean canPay() {
      return canPay;
    }

    public String reasonCode() {
      return reasonCode;
    }
  }

  /** 完整页面投影。 */
  static final class ProjectionV1 {
    private final StateV1 state;
    private final List<DividendActionUiV1> actions;
    private final List<DividendClaimUiV1> claims;
    private final List<DividendReceiptUiV1> receipts;
    private final List<PaymentViewV1> paymentItems;

    ProjectionV1(
        StateV1 state,
        List<DividendActionUiV1> actions,
        List<DividendClaimUiV1> claims,
        List<DividendReceiptUiV1> receipts,
        List<PaymentViewV1> paymentItems) {
      this.state = Objects.requireNonNull(state, "state");
      this.actions =
          Collections.unmodifiableList(
              new ArrayList<DividendActionUiV1>(Objects.requireNonNull(actions, "actions")));
      this.claims =
          Collections.unmodifiableList(
              new ArrayList<DividendClaimUiV1>(Objects.requireNonNull(claims, "claims")));
      this.receipts =
          Collections.unmodifiableList(
              new ArrayList<DividendReceiptUiV1>(Objects.requireNonNull(receipts, "receipts")));
      this.paymentItems =
          Collections.unmodifiableList(
              new ArrayList<PaymentViewV1>(Objects.requireNonNull(paymentItems, "paymentItems")));
    }

    public StateV1 state() {
      return state;
    }

    public List<DividendActionUiV1> actions() {
      return actions;
    }

    public List<DividendClaimUiV1> claims() {
      return claims;
    }

    public List<DividendReceiptUiV1> receipts() {
      return receipts;
    }

    public List<PaymentViewV1> paymentItems() {
      return paymentItems;
    }

    public boolean hasPayableItem() {
      for (PaymentViewV1 item : paymentItems) {
        if (item.canPay()) {
          return true;
        }
      }
      return false;
    }
  }

  /** 委托 Rust ABI80 生成页面状态和支付项投影。 */
  static ProjectionV1 project(Optional<DividendUiViewV1> view, String selectedActionId) {
    return StarsectorDividendUiProjectionV1.INSTANCE.project(
        Objects.requireNonNull(view, "view"), selectedActionId);
  }
}
