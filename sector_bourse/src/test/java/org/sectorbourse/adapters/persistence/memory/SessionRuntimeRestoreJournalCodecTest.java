/*
 * 测试职责：验证语义 restore journal 的 canonical 编解码和命令证据恢复。
 * 边界：解码不执行命令；非 canonical、超限或哈希篡改必须拒绝。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.order.CashTradingTickCommandV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalEntryV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalV1;

/** 语义 session-runtime restore journal 的严格 canonical codec 测试。 */
class SessionRuntimeRestoreJournalCodecTest {
  private static final GenerationId GENERATION = GenerationId.of(1L);

  @Test
  void roundTripsEveryCommandKindAndTerminalIdentity() {
    SessionRuntimeRestoreJournalV1 source = journal();

    String encoded = SessionRuntimeRestoreJournalCodec.encode(source);
    SessionRuntimeRestoreJournalV1 decoded = SessionRuntimeRestoreJournalCodec.decode(encoded);

    assertEquals(source, decoded);
    assertEquals(encoded, SessionRuntimeRestoreJournalCodec.encode(decoded));
    assertEquals(4, decoded.entries().size());
    assertEquals(repeat('a'), decoded.accountIdentityHashes().get("acct-codec"));
  }

  @Test
  void customMarginLeverageSurvivesJournalRoundTrip() {
    OrderSubmissionCommandV1 submission =
        new OrderSubmissionCommandV1(
            "acct-codec",
            "equity:codec",
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            null,
            null,
            null,
            TimeInForce.GTC,
            GENERATION,
            "codec-leverage",
            0L,
            1L,
            null,
            MarginLeverageV1.ofHalfUnits(10));
    SessionRuntimeRestoreJournalV1 source =
        new SessionRuntimeRestoreJournalV1(
            "runtime-leverage",
            GENERATION,
            repeat('d'),
            Collections.singletonList(SessionRuntimeRestoreJournalEntryV1.submission(submission)),
            Collections.singletonMap("acct-codec", repeat('a')));

    String encoded = SessionRuntimeRestoreJournalCodec.encode(source);
    SessionRuntimeRestoreJournalV1 decoded = SessionRuntimeRestoreJournalCodec.decode(encoded);

    assertEquals(source, decoded);
    assertTrue(encoded.contains("\"margin_leverage_half_units\":10"));
  }

  @Test
  void remainingActiveFillPolicySurvivesJournalRoundTrip() {
    OrderSubmissionCommandV1 submission =
        new OrderSubmissionCommandV1(
                "acct-codec",
                "equity:codec",
                OrderType.MARKET,
                OrderSide.BUY,
                Quantity.ofUnits(10L),
                null,
                null,
                null,
                TimeInForce.GTC,
                GENERATION,
                "codec-auto-batch",
                0L,
                1L)
            .withFillPolicy(OrderFillPolicy.REMAINING_ACTIVE);
    SessionRuntimeRestoreJournalV1 source =
        new SessionRuntimeRestoreJournalV1(
            "runtime-auto-batch",
            GENERATION,
            repeat('d'),
            Collections.singletonList(SessionRuntimeRestoreJournalEntryV1.submission(submission)),
            Collections.singletonMap("acct-codec", repeat('a')));

    String encoded = SessionRuntimeRestoreJournalCodec.encode(source);

    assertEquals(source, SessionRuntimeRestoreJournalCodec.decode(encoded));
    assertTrue(encoded.contains("\"fill_policy\":\"REMAINING_ACTIVE\""));
  }

  @Test
  void roundTripsInstrumentAndAllMarketAdvanceScopes() {
    SessionRuntimeRestoreJournalV1 source =
        new SessionRuntimeRestoreJournalV1(
            "runtime-scope",
            GENERATION,
            repeat('d'),
            Arrays.asList(
                SessionRuntimeRestoreJournalEntryV1.marketAdvance("equity:a", 2L),
                SessionRuntimeRestoreJournalEntryV1.allMarketsAdvance(3L)),
            Collections.<String, String>emptyMap());

    String encoded = SessionRuntimeRestoreJournalCodec.encode(source);
    SessionRuntimeRestoreJournalV1 decoded = SessionRuntimeRestoreJournalCodec.decode(encoded);

    assertEquals(source, decoded);
    assertTrue(encoded.contains("\"scope\":\"INSTRUMENT\""));
    assertTrue(encoded.contains("\"scope\":\"ALL\""));
  }

  @Test
  void roundTripsNextDayOpeningAndKeepsLegacyAdvanceEncodingStable() {
    SessionRuntimeRestoreJournalV1 source =
        new SessionRuntimeRestoreJournalV1(
            "runtime-day-open",
            GENERATION,
            repeat('d'),
            Arrays.asList(
                SessionRuntimeRestoreJournalEntryV1.marketDayClose(1L),
                SessionRuntimeRestoreJournalEntryV1.marketDayOpen(2L, repeat('e')),
                SessionRuntimeRestoreJournalEntryV1.marketAdvance(1L)),
            Collections.<String, String>emptyMap());

    String encoded = SessionRuntimeRestoreJournalCodec.encode(source);
    SessionRuntimeRestoreJournalV1 decoded = SessionRuntimeRestoreJournalCodec.decode(encoded);

    assertEquals(source, decoded);
    assertTrue(
        encoded.contains(
            "{\"kind\":\"OPEN_MARKET_DAY\",\"target_day\":2,\"bundle_hash\":\""
                + repeat('e')
                + "\"}"));
    assertTrue(encoded.contains("{\"kind\":\"CLOSE_MARKET_DAY\",\"target_day\":1}"));
    assertTrue(encoded.contains("{\"kind\":\"ADVANCE_MARKET_TICK\",\"target_tick\":1}"));
  }

  @Test
  void rejectsTamperedCommandEvenWhenStructuralJsonRemainsValid() {
    String encoded = SessionRuntimeRestoreJournalCodec.encode(journal());
    String tampered = encoded.replace("\"quantity_units\":10", "\"quantity_units\":11");

    assertThrows(
        IllegalArgumentException.class, () -> SessionRuntimeRestoreJournalCodec.decode(tampered));
  }

  @Test
  void rejectsUnknownKeysAndNonCanonicalWhitespace() {
    String encoded = SessionRuntimeRestoreJournalCodec.encode(journal());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            SessionRuntimeRestoreJournalCodec.decode(
                encoded.replaceFirst("\\{", "{\"unknown\":0,")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SessionRuntimeRestoreJournalCodec.decode(
                encoded.replace(",\"entries\"", ", \"entries\"")));
  }

  @Test
  void rejectsDuplicateIdentityAndInvalidEnumValue() {
    String encoded = SessionRuntimeRestoreJournalCodec.encode(journal());
    String firstIdentity =
        "{\"account_id\":\"acct-codec\",\"identity_hash\":\"" + repeat('a') + "\"}";
    String duplicateIdentity =
        encoded.replace(
            firstIdentity,
            firstIdentity
                + ",{\"account_id\":\"acct-codec\",\"identity_hash\":\""
                + repeat('b')
                + "\"}");
    assertThrows(
        IllegalArgumentException.class,
        () -> SessionRuntimeRestoreJournalCodec.decode(duplicateIdentity));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            SessionRuntimeRestoreJournalCodec.decode(
                encoded.replace("\"order_type\":\"MARKET\"", "\"order_type\":\"UNKNOWN\"")));
  }

  @Test
  void rejectsBomAndExcessiveNesting() {
    String encoded = SessionRuntimeRestoreJournalCodec.encode(journal());
    String nested = repeat('[', 65) + "0" + repeat(']', 65);

    assertThrows(
        IllegalArgumentException.class,
        () -> SessionRuntimeRestoreJournalCodec.decode('\ufeff' + encoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SessionRuntimeRestoreJournalCodec.decode(
                encoded.replace("\"created_moment\":0", "\"created_moment\":" + nested)));
  }

  @Test
  void constructorRejectsAccountIdentityOverflow() {
    Map<String, String> identities = new LinkedHashMap<String, String>();
    for (int index = 0; index <= SessionRuntimeRestoreJournalV1.MAX_ACCOUNT_IDENTITIES; index++) {
      identities.put("acct-" + index, repeat('a'));
    }

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SessionRuntimeRestoreJournalV1(
                "runtime-codec",
                GENERATION,
                repeat('d'),
                Collections.<SessionRuntimeRestoreJournalEntryV1>emptyList(),
                identities));
  }

  private static SessionRuntimeRestoreJournalV1 journal() {
    OrderSubmissionCommandV1 submission =
        new OrderSubmissionCommandV1(
            "acct-codec",
            "equity:codec",
            OrderType.MARKET,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            null,
            null,
            null,
            TimeInForce.GTC,
            GENERATION,
            "codec-submit",
            0L,
            1L);
    OrderCancelCommandV1 cancellation =
        new OrderCancelCommandV1(
            "acct-codec",
            "order-codec",
            2L,
            OrderStatus.CANCELLED,
            OrderReasonCode.USER_CANCELLED,
            3L,
            GENERATION,
            "codec-cancel",
            2L);
    CashTradingTickCommandV1 processing =
        new CashTradingTickCommandV1(
            "acct-codec",
            "order-codec",
            2L,
            GENERATION,
            1L,
            1L,
            0L,
            ExecutionDayTickFenceV1.WITHIN_DAY,
            Quantity.ofUnits(100L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1L),
            repeat('b'),
            repeat('c'),
            "tx-codec",
            "tx-idem-codec",
            "fill-codec",
            3L);
    Map<String, String> identities = new LinkedHashMap<String, String>();
    identities.put("acct-codec", repeat('a'));
    return new SessionRuntimeRestoreJournalV1(
        "runtime-codec",
        GENERATION,
        repeat('d'),
        Arrays.asList(
            SessionRuntimeRestoreJournalEntryV1.submission(submission),
            SessionRuntimeRestoreJournalEntryV1.cancellation(cancellation),
            SessionRuntimeRestoreJournalEntryV1.processing(processing),
            SessionRuntimeRestoreJournalEntryV1.marketAdvance(1L)),
        identities);
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static String repeat(char value, int count) {
    char[] characters = new char[count];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
