/*
 * 职责：用生成 Java 类型验证协议指纹、固定握手和只读行情模型的二进制编解码及错误拒绝。
 * 边界：只读取 worktree 内 schema 与 golden fixture；不加载 JNI、不接入生产协议主路径。
 * 风险：运行证据只覆盖当前 JVM 与固定 FlatBuffers runtime，未覆盖 JRE 8 实机或 GC 分配。
 * 最近修改：2026-12-20 03:02:00 +08:00
 */
package sxb.protocol;

import com.google.flatbuffers.FlatBufferBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

public final class ProtocolSliceSelfTest {
  private static final int ABI_VERSION = 40;
  private static final int CORE_VERSION = 1;
  private static final String BUILD_ID = "sector-bourse-core-0.1.0-protocol-v1";
  private static final int SCHEMA_VERSION = 1;
  private static final int MIN_SUPPORTED_SCHEMA_VERSION = 1;
  private static final int MAX_SUPPORTED_SCHEMA_VERSION = 1;
  private static final int FRAME_HEADER_BYTES = 16;
  private static final byte[] FRAME_MAGIC = new byte[] {'S', 'X', 'B', 'P'};
  private static final String PROTOCOL_FINGERPRINT_DOMAIN = "SXB-PROTOCOL-FINGERPRINT-V1\0";
  private static final String INSTRUMENT_ID = "equity:alpha";
  private static final long GAME_DAY = 12L;
  private static final long STATE_GENERATION = 42L;
  private static final long BEST_BID_MINOR_UNITS = 1250L;
  private static final long BEST_ASK_MINOR_UNITS = 1260L;
  private static final long LAST_PRICE_MINOR_UNITS = 1255L;

  private ProtocolSliceSelfTest() {}

  public static void main(String[] args) throws Exception {
    if (args.length != 2) {
      throw new IllegalArgumentException("usage: ProtocolSliceSelfTest <schema.fbs> <golden-dir>");
    }

    byte[] schemaBytes = Files.readAllBytes(Paths.get(args[0]));
    byte[] fingerprint = protocolFingerprint(schemaBytes);
    Path goldenDirectory = Paths.get(args[1]);
    byte[] handshakeGolden = readHex(goldenDirectory.resolve("handshake_v1.hex"));
    byte[] quoteGolden = readHex(goldenDirectory.resolve("read_only_market_quote_v1.hex"));
    byte[] quoteHash = sampleQuoteHash();

    verifyHandshake(handshakeGolden, fingerprint);
    byte[] handshakeEncoded = encodeHandshake(fingerprint);
    assertBytesEqual(handshakeGolden, handshakeEncoded, "handshake golden");
    verifyHandshake(handshakeEncoded, fingerprint);

    verifyReadOnlyMarketQuote(quoteGolden, quoteHash);
    byte[] quoteEncoded = encodeReadOnlyMarketQuote(quoteHash);
    assertBytesEqual(quoteGolden, quoteEncoded, "read-only market quote golden");
    verifyReadOnlyMarketQuote(quoteEncoded, quoteHash);

    verifyHandshakeRejections(handshakeGolden, fingerprint);
    verifyFrameRejection(quoteGolden);

    System.out.println(
        "Java protocol self-test passed: fingerprint="
            + toHex(fingerprint)
            + ", handshake + read-only market quote golden vectors match");
  }

  private static byte[] encodeHandshake(byte[] fingerprint) {
    FlatBufferBuilder builder = new FlatBufferBuilder(256);
    int buildIdOffset = builder.createString(BUILD_ID);
    int fingerprintOffset =
        HandshakeV1.createProtocolFingerprintVector(builder, fingerprint);
    int bodyOffset =
        HandshakeV1.createHandshakeV1(
            builder,
            ABI_VERSION,
            CORE_VERSION,
            buildIdOffset,
            SCHEMA_VERSION,
            MIN_SUPPORTED_SCHEMA_VERSION,
            MAX_SUPPORTED_SCHEMA_VERSION,
            fingerprintOffset);
    int envelopeOffset =
        ProtocolEnvelope.createProtocolEnvelope(
            builder, MessageBody.HandshakeV1, bodyOffset);
    ProtocolEnvelope.finishProtocolEnvelopeBuffer(builder, envelopeOffset);
    return wrapFrame(MessageKind.Handshake, builder.sizedByteArray());
  }

  private static byte[] encodeReadOnlyMarketQuote(byte[] quoteHash) {
    FlatBufferBuilder builder = new FlatBufferBuilder(256);
    int instrumentIdOffset = builder.createString(INSTRUMENT_ID);
    int quoteHashOffset =
        ReadOnlyMarketQuoteV1.createQuoteHashVector(builder, quoteHash);
    int bodyOffset =
        ReadOnlyMarketQuoteV1.createReadOnlyMarketQuoteV1(
            builder,
            instrumentIdOffset,
            GAME_DAY,
            STATE_GENERATION,
            BEST_BID_MINOR_UNITS,
            BEST_ASK_MINOR_UNITS,
            LAST_PRICE_MINOR_UNITS,
            quoteHashOffset);
    int envelopeOffset =
        ProtocolEnvelope.createProtocolEnvelope(
            builder, MessageBody.ReadOnlyMarketQuoteV1, bodyOffset);
    ProtocolEnvelope.finishProtocolEnvelopeBuffer(builder, envelopeOffset);
    return wrapFrame(MessageKind.ReadOnlyMarketQuote, builder.sizedByteArray());
  }

  private static void verifyHandshake(byte[] wire, byte[] expectedFingerprint) {
    byte[] payload = parseWireFrame(wire, MessageKind.Handshake);
    if (!ProtocolEnvelope.ProtocolEnvelopeBufferHasIdentifier(
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN))) {
      throw new IllegalArgumentException("handshake file identifier mismatch");
    }
    ProtocolEnvelope envelope =
        ProtocolEnvelope.getRootAsProtocolEnvelope(
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN));
    require(
        envelope.bodyType() == MessageBody.HandshakeV1,
        "handshake union type mismatch");

    HandshakeV1 handshake = new HandshakeV1();
    require(envelope.body(handshake) != null, "handshake body is missing");
    require(handshake.abiVersion() == ABI_VERSION, "handshake ABI mismatch");
    require(handshake.coreVersion() == CORE_VERSION, "handshake core version mismatch");
    require(BUILD_ID.equals(handshake.buildId()), "handshake build ID mismatch");
    require(
        handshake.schemaVersion() == SCHEMA_VERSION,
        "handshake schema version mismatch");
    require(
        handshake.minSupportedSchemaVersion() == MIN_SUPPORTED_SCHEMA_VERSION,
        "handshake minimum schema version mismatch");
    require(
        handshake.maxSupportedSchemaVersion() == MAX_SUPPORTED_SCHEMA_VERSION,
        "handshake maximum schema version mismatch");
    require(
        handshake.protocolFingerprintLength() == 32,
        "handshake fingerprint length mismatch");
    for (int index = 0; index < 32; index++) {
      require(
          handshake.protocolFingerprint(index) == (expectedFingerprint[index] & 0xff),
          "handshake protocol fingerprint mismatch");
    }
  }

  private static void verifyReadOnlyMarketQuote(byte[] wire, byte[] expectedQuoteHash) {
    byte[] payload = parseWireFrame(wire, MessageKind.ReadOnlyMarketQuote);
    if (!ProtocolEnvelope.ProtocolEnvelopeBufferHasIdentifier(
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN))) {
      throw new IllegalArgumentException("quote file identifier mismatch");
    }
    ProtocolEnvelope envelope =
        ProtocolEnvelope.getRootAsProtocolEnvelope(
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN));
    require(
        envelope.bodyType() == MessageBody.ReadOnlyMarketQuoteV1,
        "quote union type mismatch");

    ReadOnlyMarketQuoteV1 quote = new ReadOnlyMarketQuoteV1();
    require(envelope.body(quote) != null, "quote body is missing");
    require(INSTRUMENT_ID.equals(quote.instrumentId()), "quote instrument ID mismatch");
    require(quote.gameDay() == GAME_DAY, "quote game day mismatch");
    require(
        quote.stateGeneration() == STATE_GENERATION,
        "quote state generation mismatch");
    require(
        quote.bestBidMinorUnits() == BEST_BID_MINOR_UNITS,
        "quote best bid mismatch");
    require(
        quote.bestAskMinorUnits() == BEST_ASK_MINOR_UNITS,
        "quote best ask mismatch");
    require(
        quote.lastPriceMinorUnits() == LAST_PRICE_MINOR_UNITS,
        "quote last price mismatch");
    require(quote.quoteHashLength() == 32, "quote hash length mismatch");
    for (int index = 0; index < 32; index++) {
      require(
          quote.quoteHash(index) == (expectedQuoteHash[index] & 0xff),
          "quote hash mismatch");
    }
  }

  private static void verifyHandshakeRejections(byte[] golden, byte[] fingerprint) {
    byte[] badAbi = golden.clone();
    badAbi[4] = 2;
    expectHandshakeRejected(badAbi, fingerprint, "bad ABI");

    byte[] badSchema = golden.clone();
    badSchema[6] = 2;
    expectHandshakeRejected(badSchema, fingerprint, "bad schema version");

    byte[] badKind = golden.clone();
    badKind[8] = (byte) MessageKind.SmallFrame;
    expectHandshakeRejected(badKind, fingerprint, "bad frame kind");

    byte[] badBuildId = golden.clone();
    int buildIdOffset =
        findSubarray(badBuildId, BUILD_ID.getBytes(StandardCharsets.US_ASCII));
    require(buildIdOffset >= FRAME_HEADER_BYTES, "build ID bytes not found");
    badBuildId[buildIdOffset] ^= 0x01;
    expectHandshakeRejected(badBuildId, fingerprint, "bad build ID");

    byte[] badFingerprint = golden.clone();
    int fingerprintOffset = findSubarray(badFingerprint, fingerprint);
    require(fingerprintOffset >= FRAME_HEADER_BYTES, "fingerprint bytes not found");
    badFingerprint[fingerprintOffset + 31] ^= 0x01;
    expectHandshakeRejected(badFingerprint, fingerprint, "bad protocol fingerprint");
  }

  private static void verifyFrameRejection(byte[] golden) {
    byte[] truncated = Arrays.copyOf(golden, golden.length - 1);
    boolean rejected = false;
    try {
      parseWireFrame(truncated, MessageKind.ReadOnlyMarketQuote);
    } catch (IllegalArgumentException expected) {
      rejected = true;
    }
    require(rejected, "truncated quote frame must be rejected");
  }

  private static void expectHandshakeRejected(
      byte[] wire, byte[] fingerprint, String description) {
    boolean rejected = false;
    try {
      verifyHandshake(wire, fingerprint);
    } catch (IllegalArgumentException expected) {
      rejected = true;
    }
    require(rejected, description + " must be rejected");
  }

  private static byte[] wrapFrame(int messageKind, byte[] payload) {
    ByteBuffer buffer =
        ByteBuffer.allocate(FRAME_HEADER_BYTES + payload.length)
            .order(ByteOrder.LITTLE_ENDIAN);
    buffer.put(FRAME_MAGIC);
    buffer.putShort((short) ABI_VERSION);
    buffer.putShort((short) SCHEMA_VERSION);
    buffer.putShort((short) messageKind);
    buffer.putShort((short) 0);
    buffer.putInt(payload.length);
    buffer.put(payload);
    return buffer.array();
  }

  private static byte[] parseWireFrame(byte[] wire, int expectedMessageKind) {
    require(wire.length >= FRAME_HEADER_BYTES, "frame is shorter than header");
    ByteBuffer buffer = ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN);
    byte[] magic = new byte[4];
    buffer.get(magic);
    require(Arrays.equals(FRAME_MAGIC, magic), "frame magic mismatch");
    require((buffer.getShort() & 0xffff) == ABI_VERSION, "frame ABI mismatch");
    require((buffer.getShort() & 0xffff) == SCHEMA_VERSION, "frame schema mismatch");
    require((buffer.getShort() & 0xffff) == expectedMessageKind, "frame kind mismatch");
    require(buffer.getShort() == 0, "frame flags must be zero");
    int declaredPayloadLength = buffer.getInt();
    require(
        declaredPayloadLength == wire.length - FRAME_HEADER_BYTES,
        "frame payload length mismatch");
    byte[] payload = new byte[declaredPayloadLength];
    buffer.get(payload);
    return payload;
  }

  private static byte[] protocolFingerprint(byte[] schemaBytes)
      throws NoSuchAlgorithmException {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    digest.update(PROTOCOL_FINGERPRINT_DOMAIN.getBytes(StandardCharsets.US_ASCII));
    for (int index = 0; index < schemaBytes.length; index++) {
      int value = schemaBytes[index] & 0xff;
      if (value == '\r') {
        digest.update((byte) '\n');
        if (index + 1 < schemaBytes.length && (schemaBytes[index + 1] & 0xff) == '\n') {
          index++;
        }
      } else {
        digest.update((byte) value);
      }
    }
    return digest.digest();
  }

  private static byte[] sampleQuoteHash() {
    byte[] quoteHash = new byte[32];
    for (int index = 0; index < quoteHash.length; index++) {
      quoteHash[index] = (byte) (0x10 + index);
    }
    return quoteHash;
  }

  private static byte[] readHex(Path path) throws IOException {
    String text = new String(Files.readAllBytes(path), StandardCharsets.US_ASCII);
    StringBuilder compact = new StringBuilder();
    for (int index = 0; index < text.length(); index++) {
      char current = text.charAt(index);
      if (!Character.isWhitespace(current)) {
        compact.append(current);
      }
    }
    require(compact.length() % 2 == 0, "hex fixture has odd length: " + path);
    byte[] output = new byte[compact.length() / 2];
    for (int index = 0; index < output.length; index++) {
      int high = Character.digit(compact.charAt(index * 2), 16);
      int low = Character.digit(compact.charAt(index * 2 + 1), 16);
      require(high >= 0 && low >= 0, "hex fixture contains non-hex character: " + path);
      output[index] = (byte) ((high << 4) | low);
    }
    return output;
  }

  private static int findSubarray(byte[] haystack, byte[] needle) {
    for (int start = 0; start <= haystack.length - needle.length; start++) {
      boolean matches = true;
      for (int offset = 0; offset < needle.length; offset++) {
        if (haystack[start + offset] != needle[offset]) {
          matches = false;
          break;
        }
      }
      if (matches) {
        return start;
      }
    }
    return -1;
  }

  private static void assertBytesEqual(byte[] expected, byte[] actual, String label) {
    if (expected.length != actual.length) {
      throw new IllegalArgumentException(
          label + " length mismatch: expected " + expected.length + ", actual " + actual.length);
    }
    for (int index = 0; index < expected.length; index++) {
      if (expected[index] != actual[index]) {
        throw new IllegalArgumentException(
            label
                + " differs at byte "
                + index
                + ": expected "
                + (expected[index] & 0xff)
                + ", actual "
                + (actual[index] & 0xff));
      }
    }
  }

  private static String toHex(byte[] bytes) {
    char[] digits = "0123456789abcdef".toCharArray();
    char[] output = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      output[index * 2] = digits[value >>> 4];
      output[index * 2 + 1] = digits[value & 0x0f];
    }
    return new String(output);
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }
}
