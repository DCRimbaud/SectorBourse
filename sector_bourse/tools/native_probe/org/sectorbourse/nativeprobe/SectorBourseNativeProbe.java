/*
 * 职责：独立 Java 17 探针，验证真实 Rust DLL 的桥握手、shadow settlement、
 * generation assembly 与有状态 handle 生命周期。
 * 边界：不启动游戏，不在探针内保留业务状态；真实 Campaign 与 WP8 验收仍由批量实机探针负责。
 * 失败语义：DLL 缺失、ABI/协议不匹配、错误码不符或 handle 未关闭均以非零退出。
 */
package org.sectorbourse.nativeprobe;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

/** 独立的 Java 17 本机库与 shadow 协议探针。 */
public final class SectorBourseNativeProbe {
  private static final Logger LOG = Logger.getLogger(SectorBourseNativeProbe.class);
  private static final String EXPECTED_ATTEMPT_ID = "sxb-save-session-a-00000000000000000001";
  private static final String EXPECTED_RECORD_HASH =
      "b870ffa2ce75a8aae5267c7f63a4ae0805b61133a6637d5daa977c39d7f6ee9b";
  private static final String EXPECTED_ROOT_COMMIT_ID =
      "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

  private SectorBourseNativeProbe() {}

  /**
   * 运行一次本机桥握手与 shadow 协议探针。
   *
   * @param arguments DLL 路径、规范根固定装置、规范下一条记录固定装置和可选装配请求/预期特性固定装置
   */
  public static void main(String[] arguments) {
    if (arguments.length != 3 && arguments.length != 5) {
      LOG.error(
          "usage: SectorBourseNativeProbe <sector_bourse_core.dll> <root-json> <next-record-json>"
              + " [assembly-request-json assembly-expected-properties]");
      System.exit(2);
      return;
    }
    SectorBourseNativeBridge.ProbeResult result =
        SectorBourseNativeBridge.probe(Paths.get(arguments[0]).toString());
    if (!result.available()) {
      LOG.error("FAIL " + result.diagnosticCode());
      System.exit(1);
      return;
    }
    String request;
    try {
      String rootJson = readUtf8(Paths.get(arguments[1]));
      String nextRecordJson = readUtf8(Paths.get(arguments[2]));
      request =
          "{"
              + "\"current_sidecar\":null,"
              + "\"root_json\":"
              + jsonString(rootJson)
              + ","
              + "\"expected_attempt_id\":\""
              + EXPECTED_ATTEMPT_ID
              + "\","
              + "\"expected_record_version\":1,"
              + "\"expected_record_hash\":\""
              + EXPECTED_RECORD_HASH
              + "\","
              + "\"expected_root_commit_id\":\""
              + EXPECTED_ROOT_COMMIT_ID
              + "\","
              + "\"next_record_json\":"
              + jsonString(nextRecordJson)
              + "}";
    } catch (IOException failure) {
      LOG.error("FAIL fixture read", failure);
      System.exit(1);
      return;
    }
    String shadow = SectorBourseNativeBridge.shadowSettlement(request);
    if (!shadow.contains("\"status\":\"NO_RECORD\"")) {
      LOG.error("FAIL shadow settlement: " + shadow);
      System.exit(1);
      return;
    }
    try {
      Path assemblyRequest =
          arguments.length == 5
              ? Paths.get(arguments[3])
              : Paths.get("rust", "fixtures", "abi", "generation-assembly-shadow-request-v1.json");
      Path assemblyExpected =
          arguments.length == 5
              ? Paths.get(arguments[4])
              : Paths.get(
                  "rust", "fixtures", "abi", "generation-assembly-shadow-expected-v1.properties");
      String assemblyRequestJson = readUtf8(assemblyRequest);
      Properties expected = readProperties(assemblyExpected);
      requireUtf8BudgetRejected();
      String assembled = SectorBourseNativeBridge.shadowGenerationAssembly(assemblyRequestJson);
      validateGenerationAssembly(assembled, expected);

      String invalidGeneration =
          assemblyRequestJson.replaceFirst(
              "\"generation\"\\s*:\\s*\"0000000001\"", "\"generation\":\"00000000X\"");
      if (invalidGeneration.equals(assemblyRequestJson)) {
        throw new IllegalStateException("generation token was not found in assembly fixture");
      }
      String rejected = SectorBourseNativeBridge.shadowGenerationAssembly(invalidGeneration);
      requireContains(rejected, "\"diagnostic_code\":\"SXB-ABI-GENERATION\"");
      validateStatefulHandleLifecycle();

      LOG.info(
          "PASS abiVersion="
              + result.abiVersion()
              + " settlement=NO_RECORD assembly=ASSEMBLED writes="
              + expected.getProperty("write_count")
              + " bufferHandleLifecycle=PASS"
              + " library="
              + result.library().get());
    } catch (IOException | InterruptedException | RuntimeException failure) {
      LOG.error("FAIL value-only shadows", failure);
      System.exit(1);
    }
  }

  private static void validateStatefulHandleLifecycle() throws InterruptedException {
    SectorBourseNativeBridge.StatefulShadowHandle handle =
        SectorBourseNativeBridge.createStatefulShadowHandleBuffered(
            "{\"generation\":\"0000000009\",\"initial_value\":10}");
    try {
      requireContains(handle.openShadow(), "\"status\":\"OPENED\"");
      String applied =
          handle.commandShadow(
              "{\"expected_generation\":\"0000000009\","
                  + "\"expected_sequence\":0,\"operation\":\"add\",\"amount\":5}");
      requireContains(applied, "\"status\":\"COMMAND_APPLIED\"");
      requireContains(applied, "\"sequence\":1");
      requireContains(applied, "\"value\":15");
      String saved =
          handle.saveShadow("{\"expected_generation\":\"0000000009\",\"expected_sequence\":1}");
      requireContains(saved, "\"status\":\"SAVED\"");
      requireContains(saved, "\"save_sequence\":1");
      requireContains(handle.snapshotShadow(), "\"status\":\"SNAPSHOT\"");

      requireContains(
          handle.commandShadow(
              "{\"expected_generation\":\"0000000010\","
                  + "\"expected_sequence\":1,\"operation\":\"set\",\"amount\":1}"),
          "\"diagnostic_code\":\"SXB-HANDLE-GENERATION\"");
      requireContains(
          handle.commandShadow(
              "{\"expected_generation\":\"0000000009\","
                  + "\"expected_sequence\":0,\"operation\":\"set\",\"amount\":1}"),
          "\"diagnostic_code\":\"SXB-HANDLE-SEQUENCE\"");
      requireContains(
          SectorBourseNativeBridge.snapshotStatefulShadow(Long.MAX_VALUE),
          "\"diagnostic_code\":\"SXB-HANDLE-NOT-FOUND\"");

      AtomicReference<String> otherThreadResult = new AtomicReference<>();
      Thread otherThread =
          new Thread(
              () ->
                  otherThreadResult.set(
                      SectorBourseNativeBridge.snapshotStatefulShadow(handle.handleId())),
              "abi4-non-owner");
      otherThread.start();
      otherThread.join(5000L);
      if (otherThread.isAlive()) {
        throw new IllegalStateException("ABI10 non-owner probe did not terminate");
      }
      requireContains(otherThreadResult.get(), "\"diagnostic_code\":\"SXB-HANDLE-THREAD\"");
    } finally {
      handle.close();
      if (!handle.isClosed()) {
        throw new IllegalStateException("Java stateful handle did not latch closed");
      }
      String repeated = SectorBourseNativeBridge.closeStatefulShadow(handle.handleId());
      requireContains(repeated, "\"diagnostic_code\":\"SXB-HANDLE-CLOSED\"");
      String closedSnapshot = SectorBourseNativeBridge.snapshotStatefulShadow(handle.handleId());
      requireContains(closedSnapshot, "\"diagnostic_code\":\"SXB-HANDLE-CLOSED\"");
    }
  }

  private static void requireUtf8BudgetRejected() {
    int maximumBytes = SectorBourseNativeBridge.MAX_SHADOW_JSON_UTF8_BYTES;
    String multibyteBelowCharacterLimit = repeat("界", maximumBytes / 3 + 1);
    if (multibyteBelowCharacterLimit.length() >= maximumBytes) {
      throw new IllegalArgumentException("UTF-8 budget fixture unexpectedly exceeded chars");
    }
    try {
      SectorBourseNativeBridge.shadowGenerationAssembly(multibyteBelowCharacterLimit);
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new IllegalArgumentException("UTF-8 byte budget did not reject before JNI");
  }

  private static String repeat(String value, int count) {
    StringBuilder output = new StringBuilder(value.length() * count);
    for (int index = 0; index < count; index++) {
      output.append(value);
    }
    return output.toString();
  }

  private static void validateGenerationAssembly(String result, Properties expected) {
    requireContains(result, "\"status\":\"" + required(expected, "status") + "\"");
    requireContains(result, "\"generation_id\":\"" + required(expected, "generation_id") + "\"");
    requireContains(
        result, "\"save_attempt_id\":\"" + required(expected, "save_attempt_id") + "\"");
    requireContains(
        result, "\"manifest_sha256\":\"" + required(expected, "manifest_sha256") + "\"");
    requireContains(result, "\"root_commit_id\":\"" + required(expected, "root_commit_id") + "\"");
    requireContains(
        result, "\"write_count\":" + required(expected, "write_count") + ",\"write_keys\":[");
    String lastWriteKey = required(expected, "last_write_key");
    if (!result.endsWith("\"" + lastWriteKey + "\"]}")) {
      throw new IllegalArgumentException(
          "assembly result does not end with expected root-last key "
              + lastWriteKey
              + ": "
              + result);
    }
  }

  private static Properties readProperties(Path path) throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(path)) {
      properties.load(input);
    }
    return properties;
  }

  private static String readUtf8(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
  }

  private static String required(Properties properties, String key) {
    String value = properties.getProperty(key);
    if (value == null || value.isEmpty()) {
      throw new IllegalArgumentException("missing expected fixture property: " + key);
    }
    return value;
  }

  private static void requireContains(String source, String token) {
    if (!source.contains(token)) {
      throw new IllegalArgumentException(
          "assembly result does not contain expected token " + token + ": " + source);
    }
  }

  private static String jsonString(String value) {
    return "\""
        + value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
        + "\"";
  }
}
