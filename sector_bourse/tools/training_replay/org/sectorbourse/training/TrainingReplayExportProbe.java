/*
 * 职责：用无人市场回放器生成多 seed 长期训练 CSV，并附加远期收益和回撤标签。
 * 边界：只运行离线确定性模型，不启动游戏、不读取正式存档、不训练模型。
 * 失败语义：夹具、trace、标签或文件写入不一致时立即失败，不发布半成品 manifest。
 */
package org.sectorbourse.training;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.sectorbourse.contracts.director.DirectorTrainingLabelV1;
import org.sectorbourse.contracts.director.DirectorTrainingPricePointV1;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketInstrumentDefinitionV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayFixtureV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayResultV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayTraceRowV1;
import org.sectorbourse.contracts.market.replay.NoPlayerMarketReplayTraceSinkV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.modules.director.DirectorTrainingLabelProjectorV1;
import org.sectorbourse.modules.market.replay.NoPlayerMarketReplayExecutionPolicy;
import org.sectorbourse.modules.market.replay.NoPlayerMarketReplayRunner;
import org.sectorbourse.modules.participant.ParticipantDayAccumulator;
import org.sectorbourse.modules.participant.ParticipantFlowEngine;

/** 多 seed 无人市场长期训练数据离线探针。 */
public final class TrainingReplayExportProbe {
  private static final String VERSION = "training-replay-export-v2";
  private static final int[] HORIZONS = DirectorTrainingLabelProjectorV1.standardHorizons();
  private static final String[] FEATURE_COLUMNS = {
    "generationId",
    "seed",
    "scenario",
    "instrumentId",
    "dayId",
    "openingCleanMarkRaw",
    "closingCleanMarkRaw",
    "finalBidRaw",
    "finalAskRaw",
    "dailyActivityVolumeUnits",
    "remainingSyntheticLiquidityUnits",
    "retailFlowPpm",
    "institutionFlowPpm",
    "factionFlowPpm",
    "flowPressureBps",
    "attentionPpm",
    "liquidityStressPpm",
    "eventCount",
    "eventPressureBps"
  };

  private TrainingReplayExportProbe() {}

  /** CLI 入口。 */
  public static void main(String[] args) {
    Arguments arguments;
    try {
      arguments = Arguments.parse(args);
      run(arguments);
    } catch (RuntimeException | IOException failure) {
      System.err.println("training replay export failed: " + failure.getMessage());
      failure.printStackTrace(System.err);
      System.exit(2);
    }
  }

  private static void run(Arguments arguments) throws IOException {
    Files.createDirectories(arguments.output.getParent());
    Path manifest =
        arguments.output.resolveSibling(arguments.output.getFileName() + ".manifest.txt");
    Files.deleteIfExists(manifest);
    List<String> runHashes = new ArrayList<String>();
    Map<String, Long> regimeRows = new TreeMap<String, Long>();
    LabelBalance labelBalance = new LabelBalance(HORIZONS.length);
    long rowCount = 0L;
    long seriesCount = 0L;
    try (BufferedWriter writer =
        Files.newBufferedWriter(arguments.output, StandardCharsets.UTF_8)) {
      writeHeader(writer);
      for (long seed : arguments.seeds) {
        SeedRun seedRun =
            runSeed(seed, arguments.stocks, arguments.days, arguments.scenario);
        runHashes.add(seed + ":" + seedRun.runHash);
        for (Map.Entry<String, List<NoPlayerMarketReplayTraceRowV1>> entry :
            seedRun.rowsByInstrument.entrySet()) {
          List<NoPlayerMarketReplayTraceRowV1> rows = entry.getValue();
          Map<String, DirectorTrainingLabelV1> labels = labels(entry.getKey(), rows);
          for (NoPlayerMarketReplayTraceRowV1 row : rows) {
            String rowRegime = rowScenario(seedRun.scenario, row.instrumentId());
            Long prior = regimeRows.get(rowRegime);
            regimeRows.put(rowRegime, Long.valueOf(prior == null ? 1L : prior.longValue() + 1L));
            writeRow(writer, row, labels, rowRegime, labelBalance);
            rowCount++;
          }
          seriesCount++;
        }
      }
    }
    validateMixedBalance(arguments.scenario, regimeRows, labelBalance);
    String outputHash = sha256(arguments.output);
    List<String> lines = new ArrayList<String>();
    lines.add("version=" + VERSION);
    lines.add("output=" + arguments.output.getFileName());
    lines.add("sha256=" + outputHash);
    lines.add("stocks=" + arguments.stocks);
    lines.add("days=" + arguments.days);
    lines.add("seeds=" + join(arguments.seeds));
    lines.add("scenario=" + arguments.scenario);
    lines.add("horizons=" + join(HORIZONS));
    lines.add("rowCount=" + rowCount);
    lines.add("seriesCount=" + seriesCount);
    lines.add(
        "directionGate="
            + ("mixed".equals(arguments.scenario) ? "MIXED_BALANCED" : "DIAGNOSTIC_ONLY"));
    lines.add("regimeRows=" + joinCounts(regimeRows));
    for (int index = 0; index < HORIZONS.length; index++) {
      lines.add("direction.horizon." + HORIZONS[index] + "=" + labelBalance.describe(index));
    }
    for (String runHash : runHashes) {
      lines.add("runHash=" + runHash);
    }
    writeManifest(manifest, lines);
    System.out.println(
        "TRAINING_REPLAY_EXPORT=PASS rows="
            + rowCount
            + " series="
            + seriesCount
            + " directionGate="
            + ("mixed".equals(arguments.scenario) ? "MIXED_BALANCED" : "DIAGNOSTIC_ONLY")
            + " output="
            + arguments.output);
  }

  private static void validateMixedBalance(
      String scenario, Map<String, Long> regimeRows, LabelBalance labelBalance) {
    if (!"mixed".equals(scenario)) {
      return;
    }
    String[] requiredRegimes = {"bear", "bull", "sideways"};
    for (String regime : requiredRegimes) {
      Long count = regimeRows.get(regime);
      if (count == null || count.longValue() <= 0L) {
        throw new IllegalArgumentException(
            "mixed scenario requires non-empty bear, bull, and sideways regimes; missing "
                + regime);
      }
    }
    for (int index = 0; index < HORIZONS.length; index++) {
      if (labelBalance.observed(index) <= 0L) {
        continue;
      }
      if (labelBalance.positive(index) <= 0L || labelBalance.negative(index) <= 0L) {
        throw new IllegalArgumentException(
            "mixed scenario lacks both return directions for "
                + HORIZONS[index]
                + "d labels: "
                + labelBalance.describe(index));
      }
    }
  }

  private static void writeManifest(Path manifest, List<String> lines) throws IOException {
    Path pending = manifest.resolveSibling(manifest.getFileName() + ".tmp");
    Files.deleteIfExists(pending);
    try {
      Files.write(pending, lines, StandardCharsets.UTF_8);
      try {
        Files.move(
            pending,
            manifest,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException failure) {
        Files.move(pending, manifest, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(pending);
    }
  }

  private static SeedRun runSeed(long seed, int stocks, int days, String scenario) {
    List<NoPlayerMarketReplayTraceRowV1> trace =
        new ArrayList<NoPlayerMarketReplayTraceRowV1>(stocks * days);
    NoPlayerMarketReplayTraceSinkV1 sink =
        new NoPlayerMarketReplayTraceSinkV1() {
          @Override
          public void accept(NoPlayerMarketReplayTraceRowV1 row) {
            trace.add(row);
          }
        };
    NoPlayerMarketReplayFixtureV1 fixture = fixture(seed, stocks, days, scenario);
    NoPlayerMarketReplayResultV1 result =
        new NoPlayerMarketReplayRunner(
                new ParticipantFlowEngine(),
                new ParticipantDayAccumulator(),
                NoPlayerMarketReplayExecutionPolicy.SEQUENTIAL,
                sink)
            .run(fixture);
    Map<String, List<NoPlayerMarketReplayTraceRowV1>> byInstrument =
        new TreeMap<String, List<NoPlayerMarketReplayTraceRowV1>>();
    for (NoPlayerMarketReplayTraceRowV1 row : trace) {
      List<NoPlayerMarketReplayTraceRowV1> rows = byInstrument.get(row.instrumentId());
      if (rows == null) {
        rows = new ArrayList<NoPlayerMarketReplayTraceRowV1>(days);
        byInstrument.put(row.instrumentId(), rows);
      }
      rows.add(row);
    }
    for (List<NoPlayerMarketReplayTraceRowV1> rows : byInstrument.values()) {
      Collections.sort(
          rows,
          new Comparator<NoPlayerMarketReplayTraceRowV1>() {
            @Override
            public int compare(
                NoPlayerMarketReplayTraceRowV1 left,
                NoPlayerMarketReplayTraceRowV1 right) {
              return Long.compare(left.dayId(), right.dayId());
            }
          });
    }
    return new SeedRun(result.runHash(), byInstrument, scenario);
  }

  private static Map<String, DirectorTrainingLabelV1> labels(
      String instrumentId, List<NoPlayerMarketReplayTraceRowV1> rows) {
    List<DirectorTrainingPricePointV1> points =
        new ArrayList<DirectorTrainingPricePointV1>(rows.size());
    for (NoPlayerMarketReplayTraceRowV1 row : rows) {
      points.add(
          DirectorTrainingPricePointV1.create(
              row.dayId(), row.closingCleanMark()));
    }
    List<DirectorTrainingLabelV1> projected =
        new DirectorTrainingLabelProjectorV1().project(instrumentId, points, HORIZONS);
    Map<String, DirectorTrainingLabelV1> result =
        new LinkedHashMap<String, DirectorTrainingLabelV1>();
    for (DirectorTrainingLabelV1 label : projected) {
      result.put(label.anchorDay() + ":" + label.horizonDays(), label);
    }
    return result;
  }

  private static NoPlayerMarketReplayFixtureV1 fixture(
      long seed, int stocks, int days, String scenario) {
    List<NoPlayerMarketInstrumentDefinitionV1> definitions =
        new ArrayList<NoPlayerMarketInstrumentDefinitionV1>(stocks);
    for (int index = 1; index <= stocks; index++) {
      definitions.add(
          NoPlayerMarketInstrumentDefinitionV1.create(
              "stock-" + threeDigits(index),
              InstrumentKind.STOCK,
              "S" + index,
              Price.ofRaw(200000L + index * 500L),
              Quantity.ofUnits(10L),
              Price.ofRaw(1L),
              Quantity.ofUnits(1000000L),
              RatePpm.ofUnitInterval(200000L),
              RateBps.ofMinorUnits(5000L)));
    }
    return NoPlayerMarketReplayFixtureV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "training-replay-v1",
        seed,
        generation(seed),
        1,
        days,
        repeat('7'),
        definitions,
        participantPolicy(),
        RatePpm.ofUnitInterval(500000L),
        events(seed, stocks, days, scenario));
  }

  private static List<ParticipantEventInputV1> events(
      long seed, int stocks, int days, String scenario) {
    List<ParticipantEventInputV1> result = new ArrayList<ParticipantEventInputV1>();
    for (int stock = 1; stock <= stocks; stock++) {
      String stockScenario = stockScenario(scenario, stock);
      int eventIndex = 0;
      int firstEventDay =
          "pulse".equals(stockScenario)
              ? 10 + (int) ((stock + seed) % 10L) * 5
              : 10;
      for (int day = firstEventDay; day < days; day += eventIntervalDays(stockScenario)) {
        long sign = eventSign(stockScenario, eventIndex, stock, seed);
        long pressure =
            "pulse".equals(stockScenario)
                ? sign * 1_000_000L
                : sign * (100_000L + 25_000L * (eventIndex % 5));
        result.add(
            ParticipantEventInputV1.create(
                MarketSchemaVersions.SCHEMA_VERSION,
                MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
                "training-event-" + seed + "-" + stock + "-" + day,
                "stock-" + threeDigits(stock),
                day,
                0L,
                RatePpm.ofPpm(100_000L + (eventIndex % 4) * 20_000L),
                RateBps.ofMinorUnits(pressure),
                RatePpm.ofUnitInterval(200_000L),
                RatePpm.ofUnitInterval(50_000L + (eventIndex % 4) * 10_000L)));
        eventIndex++;
        if ("pulse".equals(stockScenario)) {
          break;
        }
      }
    }
    return Collections.unmodifiableList(result);
  }

  private static ParticipantFlowPolicyV1 participantPolicy() {
    return ParticipantFlowPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        1L,
        "participant-flow-v1",
        RatePpm.ofPpm(500000L),
        RatePpm.ofUnitInterval(800000L),
        RatePpm.ofUnitInterval(700000L),
        RateBps.ofMinorUnits(5000L),
        RateBps.ofMinorUnits(4000L),
        RateBps.ofMinorUnits(3000L),
        RateBps.ofMinorUnits(100000L),
        RatePpm.ofUnitInterval(50000L),
        RatePpm.ofUnitInterval(200000L),
        RatePpm.ofUnitInterval(250000L),
        RatePpm.ofUnitInterval(150000L),
        RatePpm.ofUnitInterval(900000L),
        RatePpm.ofUnitInterval(100000L),
        Quantity.ofUnits(10000L),
        RatePpm.ofUnitInterval(100000L));
  }

  private static void writeHeader(BufferedWriter writer) throws IOException {
    for (int index = 0; index < FEATURE_COLUMNS.length; index++) {
      if (index > 0) {
        writer.write(',');
      }
      writer.write(FEATURE_COLUMNS[index]);
    }
    for (int horizon : HORIZONS) {
      writer.write(",future_return_ppm_");
      writer.write(Integer.toString(horizon));
      writer.write(",max_drawdown_ppm_");
      writer.write(Integer.toString(horizon));
      writer.write(",target_day_");
      writer.write(Integer.toString(horizon));
    }
    writer.newLine();
  }

  private static void writeRow(
      BufferedWriter writer,
      NoPlayerMarketReplayTraceRowV1 row,
      Map<String, DirectorTrainingLabelV1> labels,
      String scenario,
      LabelBalance labelBalance)
      throws IOException {
    writer.write(row.generationId());
    writer.write(',');
    writer.write(Long.toString(row.seed()));
    writer.write(',');
    writer.write(scenario);
    writer.write(',');
    writer.write(row.instrumentId());
    writer.write(',');
    writer.write(Long.toString(row.dayId()));
    writer.write(',');
    writer.write(Long.toString(row.openingCleanMark().raw()));
    writer.write(',');
    writer.write(Long.toString(row.closingCleanMark().raw()));
    writer.write(',');
    writer.write(Long.toString(row.finalBid().raw()));
    writer.write(',');
    writer.write(Long.toString(row.finalAsk().raw()));
    writer.write(',');
    writer.write(Long.toString(row.dailyActivityVolume().units()));
    writer.write(',');
    writer.write(Long.toString(row.remainingSyntheticLiquidity().units()));
    writer.write(',');
    writer.write(Long.toString(row.retailFlowPpm()));
    writer.write(',');
    writer.write(Long.toString(row.institutionFlowPpm()));
    writer.write(',');
    writer.write(Long.toString(row.factionFlowPpm()));
    writer.write(',');
    writer.write(Long.toString(row.flowPressureBps()));
    writer.write(',');
    writer.write(Long.toString(row.attentionPpm()));
    writer.write(',');
    writer.write(Long.toString(row.liquidityStressPpm()));
    writer.write(',');
    writer.write(Integer.toString(row.eventCount()));
    writer.write(',');
    writer.write(Long.toString(row.eventPressureBps()));
    for (int horizonIndex = 0; horizonIndex < HORIZONS.length; horizonIndex++) {
      int horizon = HORIZONS[horizonIndex];
      DirectorTrainingLabelV1 label = labels.get(row.dayId() + ":" + horizon);
      labelBalance.record(horizonIndex, label);
      if (label == null) {
        writer.write(",,,");
      } else {
        writer.write(',');
        writer.write(Long.toString(label.forwardReturnPpm().ppm()));
        writer.write(',');
        writer.write(Long.toString(label.maximumDrawdownPpm().ppm()));
        writer.write(',');
        writer.write(Long.toString(label.targetDay()));
      }
    }
    writer.newLine();
  }

  private static String generation(long seed) {
    return String.format(Locale.ROOT, "%010d", seed);
  }

  private static String stockScenario(String scenario, int stock) {
    if (!"mixed".equals(scenario)) {
      return scenario;
    }
    int index = (stock - 1) % 3;
    if (index == 0) {
      return "bull";
    }
    if (index == 1) {
      return "bear";
    }
    return "sideways";
  }

  private static String rowScenario(String scenario, String instrumentId) {
    if (!"mixed".equals(scenario)) {
      return scenario;
    }
    int separator = instrumentId.lastIndexOf('-');
    if (separator < 0 || separator + 1 >= instrumentId.length()) {
      throw new IllegalArgumentException("cannot derive mixed scenario for " + instrumentId);
    }
    return stockScenario(scenario, Integer.parseInt(instrumentId.substring(separator + 1)));
  }

  private static long eventSign(
      String scenario, int eventIndex, int stock, long seed) {
    if ("bull".equals(scenario)) {
      return 1L;
    }
    if ("bear".equals(scenario)) {
      return -1L;
    }
    if ("sideways".equals(scenario)) {
      return ((eventIndex + stock + seed) & 1L) == 0L ? 1L : -1L;
    }
    if ("pulse".equals(scenario)) {
      return ((stock + seed) & 1L) == 0L ? 1L : -1L;
    }
    throw new IllegalArgumentException("unknown scenario: " + scenario);
  }

  private static int eventIntervalDays(String scenario) {
    if ("bear".equals(scenario)) {
      return 5;
    }
    if ("sideways".equals(scenario)) {
      return 10;
    }
    return 15;
  }

  private static String threeDigits(int value) {
    if (value < 10) {
      return "00" + value;
    }
    if (value < 100) {
      return "0" + value;
    }
    return Integer.toString(value);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static String join(long[] values) {
    StringBuilder result = new StringBuilder();
    for (int index = 0; index < values.length; index++) {
      if (index > 0) {
        result.append(',');
      }
      result.append(values[index]);
    }
    return result.toString();
  }

  private static String join(int[] values) {
    StringBuilder result = new StringBuilder();
    for (int index = 0; index < values.length; index++) {
      if (index > 0) {
        result.append(',');
      }
      result.append(values[index]);
    }
    return result.toString();
  }

  private static String joinCounts(Map<String, Long> values) {
    StringBuilder result = new StringBuilder();
    for (Map.Entry<String, Long> entry : values.entrySet()) {
      if (result.length() > 0) {
        result.append(',');
      }
      result.append(entry.getKey()).append(':').append(entry.getValue());
    }
    return result.toString();
  }

  private static String sha256(Path path) throws IOException {
    MessageDigest digest = sha256();
    byte[] buffer = new byte[1024 * 1024];
    try (java.io.InputStream input = Files.newInputStream(path)) {
      int read;
      while ((read = input.read(buffer)) >= 0) {
        if (read > 0) {
          digest.update(buffer, 0, read);
        }
      }
    }
    StringBuilder result = new StringBuilder(64);
    for (byte value : digest.digest()) {
      result.append(String.format(Locale.ROOT, "%02x", value & 0xFF));
    }
    return result.toString();
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  private static final class SeedRun {
    private final String runHash;
    private final Map<String, List<NoPlayerMarketReplayTraceRowV1>> rowsByInstrument;
    private final String scenario;

    private SeedRun(
        String runHash,
        Map<String, List<NoPlayerMarketReplayTraceRowV1>> rowsByInstrument,
        String scenario) {
      this.runHash = runHash;
      this.rowsByInstrument = rowsByInstrument;
      this.scenario = scenario;
    }
  }

  private static final class LabelBalance {
    private final long[] positive;
    private final long[] negative;
    private final long[] zero;
    private final long[] missing;

    private LabelBalance(int horizonCount) {
      positive = new long[horizonCount];
      negative = new long[horizonCount];
      zero = new long[horizonCount];
      missing = new long[horizonCount];
    }

    private void record(int horizonIndex, DirectorTrainingLabelV1 label) {
      if (label == null) {
        missing[horizonIndex]++;
        return;
      }
      long ppm = label.forwardReturnPpm().ppm();
      if (ppm > 0L) {
        positive[horizonIndex]++;
      } else if (ppm < 0L) {
        negative[horizonIndex]++;
      } else {
        zero[horizonIndex]++;
      }
    }

    private long positive(int horizonIndex) {
      return positive[horizonIndex];
    }

    private long negative(int horizonIndex) {
      return negative[horizonIndex];
    }

    private long observed(int horizonIndex) {
      return positive[horizonIndex] + negative[horizonIndex] + zero[horizonIndex];
    }

    private String describe(int horizonIndex) {
      return "positive:"
          + positive[horizonIndex]
          + ",negative:"
          + negative[horizonIndex]
          + ",zero:"
          + zero[horizonIndex]
          + ",missing:"
          + missing[horizonIndex];
    }
  }

  private static final class Arguments {
    private final Path output;
    private final int stocks;
    private final int days;
    private final long[] seeds;
    private final String scenario;

    private Arguments(Path output, int stocks, int days, long[] seeds, String scenario) {
      this.output = output;
      this.stocks = stocks;
      this.days = days;
      this.seeds = seeds;
      this.scenario = scenario;
    }

    private static Arguments parse(String[] args) {
      Path output = Paths.get(".sxb-test", "training-replay", "market-training.csv");
      int stocks = 20;
      int days = 366;
      long[] seeds = {1L, 2L, 3L};
      String scenario = "mixed";
      for (int index = 0; index < args.length; index++) {
        String argument = args[index];
        if ("--output".equals(argument)) {
          output = Paths.get(requireValue(args, ++index, argument));
        } else if ("--stocks".equals(argument)) {
          stocks = Integer.parseInt(requireValue(args, ++index, argument));
        } else if ("--days".equals(argument)) {
          days = Integer.parseInt(requireValue(args, ++index, argument));
        } else if ("--seeds".equals(argument)) {
          seeds = parseSeeds(requireValue(args, ++index, argument));
        } else if ("--scenario".equals(argument)) {
          scenario = requireValue(args, ++index, argument);
        } else {
          throw new IllegalArgumentException("unknown argument: " + argument);
        }
      }
      if (stocks <= 0 || stocks > 100) {
        throw new IllegalArgumentException("stocks must be in 1..100");
      }
      if (days <= 0 || days > NoPlayerMarketReplayFixtureV1.MAX_DAYS) {
        throw new IllegalArgumentException(
            "days must be in 1.." + NoPlayerMarketReplayFixtureV1.MAX_DAYS);
      }
      if (output.getParent() == null) {
        throw new IllegalArgumentException("output must include a directory");
      }
      if (!"mixed".equals(scenario)
          && !"bull".equals(scenario)
          && !"bear".equals(scenario)
          && !"sideways".equals(scenario)
          && !"pulse".equals(scenario)) {
        throw new IllegalArgumentException(
            "scenario must be mixed, bull, bear, sideways or pulse");
      }
      return new Arguments(output, stocks, days, seeds, scenario);
    }

    private static String requireValue(String[] args, int index, String argument) {
      if (index >= args.length || args[index].startsWith("--")) {
        throw new IllegalArgumentException("missing value for " + argument);
      }
      return args[index];
    }

    private static long[] parseSeeds(String value) {
      String[] parts = value.split(",");
      long[] result = new long[parts.length];
      for (int index = 0; index < parts.length; index++) {
        result[index] = Long.parseLong(parts[index].trim());
        if (result[index] < 0L || result[index] > 9_999_999_999L) {
          throw new IllegalArgumentException("seeds must be in 0..9999999999");
        }
      }
      if (result.length == 0) {
        throw new IllegalArgumentException("at least one seed is required");
      }
      return result;
    }
  }
}
