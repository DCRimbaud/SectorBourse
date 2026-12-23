/*
 * 职责：把原始分红 runtime 视图映射为无状态 ABI81 typed 请求，并还原玩家 UI 视图 DTO。
 * 边界：只复制生成字段并映射枚举/DTO，不按账户过滤、不发报价布尔、不排序。
 * 失败语义：Rust 拒绝或未知枚举 fail-closed，禁止回退到 Java 视图过滤。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendClaimUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendDirectionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentItemUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendReceiptUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDividendUiViewProjectionActionRequestV1T;
import sxb.protocol.SxbDividendUiViewProjectionActionResultV1T;
import sxb.protocol.SxbDividendUiViewProjectionClaimRequestV1T;
import sxb.protocol.SxbDividendUiViewProjectionClaimResultV1T;
import sxb.protocol.SxbDividendUiViewProjectionPaymentItemRequestV1T;
import sxb.protocol.SxbDividendUiViewProjectionPaymentItemResultV1T;
import sxb.protocol.SxbDividendUiViewProjectionReceiptRequestV1T;
import sxb.protocol.SxbDividendUiViewProjectionReceiptResultV1T;
import sxb.protocol.SxbDividendUiViewProjectionSourceRequestV1T;
import sxb.protocol.SxbOp081ProjectDividendUiViewRequestV1T;
import sxb.protocol.SxbOp081ProjectDividendUiViewResultV1T;

/** 原始分红视图到玩家 UI 视图的 Starsector Rust 端口。 */
final class StarsectorDividendUiViewProjectionV1 {
  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp081ProjectDividendUiViewRequestV1T request);
  }

  static final StarsectorDividendUiViewProjectionV1 INSTANCE =
      new StarsectorDividendUiViewProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PROJECT_DIVIDEND_UI_VIEW,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "dividend-ui-view:" + request.getAccountId()));

  private final Delivery delivery;

  StarsectorDividendUiViewProjectionV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  DividendUiViewV1 project(
      LiveRuntimeDomainAdapterV1.DividendViewV1 source,
      String accountId,
      Set<String> quotedInstrumentIds) {
    return project(SourceViewV1.from(source), accountId, quotedInstrumentIds);
  }

  DividendUiViewV1 project(SourceViewV1 source, String accountId, Set<String> quotedInstrumentIds) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(quotedInstrumentIds, "quotedInstrumentIds");
    SxbOp081ProjectDividendUiViewRequestV1T request =
        encodeRequest(source, accountId, quotedInstrumentIds);
    final ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(delivery.invoke(request), "dividend UI view response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("dividend UI view native call failed", failure);
    }
    return parseResponse(response);
  }

  static SxbOp081ProjectDividendUiViewRequestV1T encodeRequest(
      SourceViewV1 source, String accountId, Set<String> quotedInstrumentIds) {
    SxbDividendUiViewProjectionSourceRequestV1T sourceWire =
        new SxbDividendUiViewProjectionSourceRequestV1T();
    sourceWire.setAuthoritySequence(source.authoritySequence);
    sourceWire.setServiceDay(source.serviceDay);
    sourceWire.setActiveScenario(source.activeScenario);
    SxbDividendUiViewProjectionActionRequestV1T[] actions =
        new SxbDividendUiViewProjectionActionRequestV1T[source.actions.size()];
    for (int index = 0; index < actions.length; index++) {
      SourceActionV1 action = Objects.requireNonNull(source.actions.get(index), "action");
      SxbDividendUiViewProjectionActionRequestV1T item =
          new SxbDividendUiViewProjectionActionRequestV1T();
      item.setActionId(action.actionId);
      item.setCompanyId(action.companyId);
      item.setInstrumentId(action.instrumentId);
      item.setAnnounceDay(action.announceDay);
      item.setRecordDay(action.recordDay);
      item.setExDay(action.exDay);
      item.setPayDay(action.payDay);
      item.setAmountPerShareMinorUnits(action.amountPerShareMinorUnits);
      item.setStatus(action.status);
      actions[index] = item;
    }
    sourceWire.setActions(actions);
    SxbDividendUiViewProjectionClaimRequestV1T[] claims =
        new SxbDividendUiViewProjectionClaimRequestV1T[source.claims.size()];
    for (int index = 0; index < claims.length; index++) {
      SourceClaimV1 claim = Objects.requireNonNull(source.claims.get(index), "claim");
      SxbDividendUiViewProjectionClaimRequestV1T item =
          new SxbDividendUiViewProjectionClaimRequestV1T();
      item.setClaimId(claim.claimId);
      item.setActionId(claim.actionId);
      item.setAccountId(claim.accountId);
      item.setInstrumentId(claim.instrumentId);
      item.setQuantityUnits(claim.quantityUnits);
      item.setDirection(claim.direction);
      item.setAmountMinorUnits(claim.amountMinorUnits);
      item.setRecordDay(claim.recordDay);
      claims[index] = item;
    }
    sourceWire.setClaims(claims);
    SxbDividendUiViewProjectionReceiptRequestV1T[] receipts =
        new SxbDividendUiViewProjectionReceiptRequestV1T[source.receipts.size()];
    for (int index = 0; index < receipts.length; index++) {
      SourceReceiptV1 receipt = Objects.requireNonNull(source.receipts.get(index), "receipt");
      SxbDividendUiViewProjectionReceiptRequestV1T item =
          new SxbDividendUiViewProjectionReceiptRequestV1T();
      item.setClaimId(receipt.claimId);
      item.setActionId(receipt.actionId);
      item.setStatus(receipt.status);
      item.setPreviousCumulativePaidMinorUnits(receipt.previousCumulativePaidMinorUnits);
      item.setPaymentAmountMinorUnits(receipt.paymentAmountMinorUnits);
      item.setCumulativePaidMinorUnits(receipt.cumulativePaidMinorUnits);
      item.setRemainingAmountMinorUnits(receipt.remainingAmountMinorUnits);
      item.setObservedDay(receipt.observedDay);
      receipts[index] = item;
    }
    sourceWire.setReceipts(receipts);
    SxbDividendUiViewProjectionPaymentItemRequestV1T[] items =
        new SxbDividendUiViewProjectionPaymentItemRequestV1T[source.paymentItems.size()];
    for (int index = 0; index < items.length; index++) {
      SourcePaymentItemV1 payment =
          Objects.requireNonNull(source.paymentItems.get(index), "paymentItem");
      SxbDividendUiViewProjectionPaymentItemRequestV1T item =
          new SxbDividendUiViewProjectionPaymentItemRequestV1T();
      item.setClaimId(payment.claimId);
      item.setActionId(payment.actionId);
      item.setAccountId(payment.accountId);
      item.setInstrumentId(payment.instrumentId);
      item.setDirection(payment.direction);
      item.setClaimAmountMinorUnits(payment.claimAmountMinorUnits);
      item.setCumulativePaidMinorUnits(payment.cumulativePaidMinorUnits);
      item.setRemainingAmountMinorUnits(payment.remainingAmountMinorUnits);
      items[index] = item;
    }
    sourceWire.setPaymentItems(items);
    SxbOp081ProjectDividendUiViewRequestV1T request = new SxbOp081ProjectDividendUiViewRequestV1T();
    request.setAccountId(accountId);
    request.setQuotedInstrumentIds(quotedInstrumentIds.toArray(new String[0]));
    request.setSource(sourceWire);
    return request;
  }

  static DividendUiViewV1 parseResponse(ResponseEnvelopeV1T response) {
    Objects.requireNonNull(response, "dividend UI view response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.isEmpty()) {
        throw new IllegalStateException("dividend UI view failure payload is inconsistent");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.PROJECTED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("dividend UI view success payload is inconsistent");
    }
    SxbOp081ProjectDividendUiViewResultV1T result =
        GeneratedLiveOperationBindingsV1.requireResultOp081(response);
    if (!result.getHasAuthoritySequence() || !result.getHasServiceDay()) {
      throw new IllegalStateException("dividend UI view required fields are missing");
    }
    List<DividendActionUiV1> actions = mapActions(result.getActions());
    List<DividendClaimUiV1> claims = mapClaims(result.getClaims());
    List<DividendReceiptUiV1> receipts = mapReceipts(result.getReceipts());
    List<DividendPaymentItemUiV1> items = mapPaymentItems(result.getPaymentItems());
    return new DividendUiViewV1(
        result.getAuthoritySequence(),
        result.getServiceDay(),
        result.getActiveScenario(),
        actions,
        claims,
        receipts,
        items);
  }

  private static List<DividendActionUiV1> mapActions(
      SxbDividendUiViewProjectionActionResultV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("dividend UI action list is invalid");
    }
    List<DividendActionUiV1> output = new ArrayList<DividendActionUiV1>(values.length);
    for (SxbDividendUiViewProjectionActionResultV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("dividend UI action is missing");
      }
      DividendActionStatusUiV1 status;
      try {
        status = DividendActionStatusUiV1.valueOf(requiredString(value.getStatus(), "status"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI action status is invalid", failure);
      }
      output.add(
          new DividendActionUiV1(
              requiredString(value.getActionId(), "actionId"),
              requiredString(value.getCompanyId(), "companyId"),
              requiredString(value.getInstrumentId(), "instrumentId"),
              value.getAnnounceDay(),
              value.getRecordDay(),
              value.getExDay(),
              value.getPayDay(),
              value.getAmountPerShareMinorUnits(),
              status,
              value.getQuoteAvailable()));
    }
    return output;
  }

  private static List<DividendClaimUiV1> mapClaims(
      SxbDividendUiViewProjectionClaimResultV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("dividend UI claim list is invalid");
    }
    List<DividendClaimUiV1> output = new ArrayList<DividendClaimUiV1>(values.length);
    for (SxbDividendUiViewProjectionClaimResultV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("dividend UI claim is missing");
      }
      DividendDirectionUiV1 direction;
      try {
        direction =
            DividendDirectionUiV1.valueOf(requiredString(value.getDirection(), "direction"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI claim direction is invalid", failure);
      }
      output.add(
          new DividendClaimUiV1(
              requiredString(value.getClaimId(), "claimId"),
              requiredString(value.getActionId(), "actionId"),
              requiredString(value.getInstrumentId(), "instrumentId"),
              value.getQuantityUnits(),
              direction,
              value.getAmountMinorUnits(),
              value.getRecordDay()));
    }
    return output;
  }

  private static List<DividendReceiptUiV1> mapReceipts(
      SxbDividendUiViewProjectionReceiptResultV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("dividend UI receipt list is invalid");
    }
    List<DividendReceiptUiV1> output = new ArrayList<DividendReceiptUiV1>(values.length);
    for (SxbDividendUiViewProjectionReceiptResultV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("dividend UI receipt is missing");
      }
      DividendPaymentStatusUiV1 status;
      try {
        status = DividendPaymentStatusUiV1.valueOf(requiredString(value.getStatus(), "status"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI receipt status is invalid", failure);
      }
      output.add(
          new DividendReceiptUiV1(
              requiredString(value.getClaimId(), "claimId"),
              requiredString(value.getActionId(), "actionId"),
              status,
              value.getPreviousCumulativePaidMinorUnits(),
              value.getPaymentAmountMinorUnits(),
              value.getCumulativePaidMinorUnits(),
              value.getRemainingAmountMinorUnits(),
              value.getObservedDay()));
    }
    return output;
  }

  private static List<DividendPaymentItemUiV1> mapPaymentItems(
      SxbDividendUiViewProjectionPaymentItemResultV1T[] values) {
    if (values == null) {
      throw new IllegalStateException("dividend UI payment item list is invalid");
    }
    List<DividendPaymentItemUiV1> output = new ArrayList<DividendPaymentItemUiV1>(values.length);
    for (SxbDividendUiViewProjectionPaymentItemResultV1T value : values) {
      if (value == null) {
        throw new IllegalStateException("dividend UI payment item is missing");
      }
      DividendDirectionUiV1 direction;
      try {
        direction =
            DividendDirectionUiV1.valueOf(requiredString(value.getDirection(), "direction"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI payment direction is invalid", failure);
      }
      output.add(
          new DividendPaymentItemUiV1(
              requiredString(value.getClaimId(), "claimId"),
              requiredString(value.getActionId(), "actionId"),
              requiredString(value.getInstrumentId(), "instrumentId"),
              direction,
              value.getClaimAmountMinorUnits(),
              value.getCumulativePaidMinorUnits(),
              value.getRemainingAmountMinorUnits()));
    }
    return output;
  }

  private static String requiredString(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("dividend UI " + label + " is invalid");
    }
    return value;
  }

  /** 测试与 Provider 共用的原始分红视图传输 DTO。 */
  static final class SourceViewV1 {
    final long authoritySequence;
    final long serviceDay;
    final String activeScenario;
    final List<SourceActionV1> actions;
    final List<SourceClaimV1> claims;
    final List<SourceReceiptV1> receipts;
    final List<SourcePaymentItemV1> paymentItems;

    SourceViewV1(
        long authoritySequence,
        long serviceDay,
        String activeScenario,
        List<SourceActionV1> actions,
        List<SourceClaimV1> claims,
        List<SourceReceiptV1> receipts,
        List<SourcePaymentItemV1> paymentItems) {
      this.authoritySequence = authoritySequence;
      this.serviceDay = serviceDay;
      this.activeScenario = activeScenario;
      this.actions = new ArrayList<SourceActionV1>(actions);
      this.claims = new ArrayList<SourceClaimV1>(claims);
      this.receipts = new ArrayList<SourceReceiptV1>(receipts);
      this.paymentItems = new ArrayList<SourcePaymentItemV1>(paymentItems);
    }

    static SourceViewV1 from(LiveRuntimeDomainAdapterV1.DividendViewV1 source) {
      Objects.requireNonNull(source, "source");
      List<SourceActionV1> actions = new ArrayList<SourceActionV1>();
      for (LiveRuntimeDomainAdapterV1.DividendActionViewV1 action : source.actions()) {
        actions.add(
            new SourceActionV1(
                action.actionId(),
                action.companyId(),
                action.instrumentId(),
                action.announceDay(),
                action.recordDay(),
                action.exDay(),
                action.payDay(),
                action.amountPerShareMinorUnits(),
                action.status().name()));
      }
      List<SourceClaimV1> claims = new ArrayList<SourceClaimV1>();
      for (LiveRuntimeDomainAdapterV1.DividendClaimViewV1 claim : source.claims()) {
        claims.add(
            new SourceClaimV1(
                claim.claimId(),
                claim.actionId(),
                claim.accountId(),
                claim.instrumentId(),
                claim.quantityUnits(),
                claim.direction().name(),
                claim.amountMinorUnits(),
                claim.recordDay()));
      }
      List<SourceReceiptV1> receipts = new ArrayList<SourceReceiptV1>();
      for (LiveRuntimeDomainAdapterV1.DividendPaymentReceiptViewV1 receipt :
          source.paymentReceipts()) {
        receipts.add(
            new SourceReceiptV1(
                receipt.claimId(),
                receipt.actionId(),
                receipt.status().name(),
                receipt.previousCumulativePaidMinorUnits(),
                receipt.paymentAmountMinorUnits(),
                receipt.cumulativePaidMinorUnits(),
                receipt.remainingAmountMinorUnits(),
                receipt.observedDay()));
      }
      List<SourcePaymentItemV1> items = new ArrayList<SourcePaymentItemV1>();
      for (LiveRuntimeDomainAdapterV1.DividendPaymentItemViewV1 item : source.paymentItems()) {
        items.add(
            new SourcePaymentItemV1(
                item.claimId(),
                item.actionId(),
                item.accountId(),
                item.instrumentId(),
                item.direction().name(),
                item.claimAmountMinorUnits(),
                item.cumulativePaidMinorUnits(),
                item.remainingAmountMinorUnits()));
      }
      return new SourceViewV1(
          source.observation().sequence(),
          source.serviceDay(),
          source.activeScenario().orElse(null),
          actions,
          claims,
          receipts,
          items);
    }
  }

  static final class SourceActionV1 {
    final String actionId;
    final String companyId;
    final String instrumentId;
    final long announceDay;
    final long recordDay;
    final long exDay;
    final long payDay;
    final long amountPerShareMinorUnits;
    final String status;

    SourceActionV1(
        String actionId,
        String companyId,
        String instrumentId,
        long announceDay,
        long recordDay,
        long exDay,
        long payDay,
        long amountPerShareMinorUnits,
        String status) {
      this.actionId = actionId;
      this.companyId = companyId;
      this.instrumentId = instrumentId;
      this.announceDay = announceDay;
      this.recordDay = recordDay;
      this.exDay = exDay;
      this.payDay = payDay;
      this.amountPerShareMinorUnits = amountPerShareMinorUnits;
      this.status = status;
    }
  }

  static final class SourceClaimV1 {
    final String claimId;
    final String actionId;
    final String accountId;
    final String instrumentId;
    final long quantityUnits;
    final String direction;
    final long amountMinorUnits;
    final long recordDay;

    SourceClaimV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        long quantityUnits,
        String direction,
        long amountMinorUnits,
        long recordDay) {
      this.claimId = claimId;
      this.actionId = actionId;
      this.accountId = accountId;
      this.instrumentId = instrumentId;
      this.quantityUnits = quantityUnits;
      this.direction = direction;
      this.amountMinorUnits = amountMinorUnits;
      this.recordDay = recordDay;
    }
  }

  static final class SourceReceiptV1 {
    final String claimId;
    final String actionId;
    final String status;
    final long previousCumulativePaidMinorUnits;
    final long paymentAmountMinorUnits;
    final long cumulativePaidMinorUnits;
    final long remainingAmountMinorUnits;
    final long observedDay;

    SourceReceiptV1(
        String claimId,
        String actionId,
        String status,
        long previousCumulativePaidMinorUnits,
        long paymentAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits,
        long observedDay) {
      this.claimId = claimId;
      this.actionId = actionId;
      this.status = status;
      this.previousCumulativePaidMinorUnits = previousCumulativePaidMinorUnits;
      this.paymentAmountMinorUnits = paymentAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
      this.observedDay = observedDay;
    }
  }

  static final class SourcePaymentItemV1 {
    final String claimId;
    final String actionId;
    final String accountId;
    final String instrumentId;
    final String direction;
    final long claimAmountMinorUnits;
    final long cumulativePaidMinorUnits;
    final long remainingAmountMinorUnits;

    SourcePaymentItemV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        String direction,
        long claimAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits) {
      this.claimId = claimId;
      this.actionId = actionId;
      this.accountId = accountId;
      this.instrumentId = instrumentId;
      this.direction = direction;
      this.claimAmountMinorUnits = claimAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
    }
  }
}
