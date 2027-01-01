/*
 * 文件职责：加载唯一 Rust DLL，在业务调用前完成 ABI 41 握手，并提供有界值型 live/shadow 与受控 worker 租约入口。
 * 关键输入输出：DLL 绝对路径、生产 typed FlatBuffers 帧/direct-buffer，以及仅探针使用的有界 UTF-8 shadow 输入；
 * 稳定 ProbeResult、响应长度和错误码。
 * 边界与线程：Java 对象不跨越原生边界，不长期持有 Rust 指针；live handle 仅接受 owner 线程调用，
 * 市场日切只能在 Java pending 栅栏冻结后凭一次性令牌临时移交给单 worker。
 * ABI 边界：仅暴露仍由当前客户端使用的缓冲操作；ABI126 承载无状态 NPC equity bootstrap 计划与策略读取，
 * ABI127/128 承载钱包信用额度策略，ABI129 承载玩家运行时设置归一，ABI130 承载开局配置冻结与规范编解码，
 * ABI131 承载公开市场信号来源的无状态批次投影，ABI132/133 承载公开事件事实持久写入与窗口读取，
 * ABI134 承载现金订单票据到完整订单命令的无状态构造，ABI135 承载图表基础算法，
 * ABI136 承载图表周期、视口、覆盖层与渲染序列投影，ABI137 承载参与者市场日初 bootstrap 编排，
 * ABI138 承载经济分类流水线与公司日观察装配，ABI139 承载生产公开信号来源组合，
 * ABI140 承载玩家只读诊断命令解析、用法、报告与紧凑失败摘要渲染，ABI141 承载参与者派生 tick 投影，
 * ABI142 承载行情周期参数投影，ABI143 承载订单数量规则，ABI144-147 承载会话诊断句柄打开、故障捕获、
 * 显式恢复刷盘与关闭，ABI148-152 承载会话、运行时日终与钱包观察聚合无状态投影，
 * ABI153 承载公司历史新闻档案排序、分页与规范哈希无状态投影，ABI154 承载市场、订单与风险
 * 规范对象校验、哈希、策略与派生金额无状态投影，ABI155 承载公司、经济、股权与持久化域
 * 契约单源规范化、校验、排序与哈希收口，ABI156 承载 runtime、settlement 与 ledger 契约单源
 * 规范化、校验、排序与哈希收口，ABI157 承载宿主合并设置 JSON 严格规范化。
 * 失败语义：加载、符号或 ABI 不匹配时显式失败；缓冲不足只允许一次受控扩容重试。
 * 已知风险：真实 DLL/游戏进程行为仍由 native probe 和目标环境验证，Java 单测不能替代。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveTransportV1;
import org.sectorbourse.contracts.ledger.ContractClosureTransportV1;
import org.sectorbourse.contracts.market.MarketOrderRiskTransportV1;
import org.sectorbourse.contracts.wallet.WalletObservationTransportV1;
import org.sectorbourse.diagnostics.DiagnosticCommandV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapTransportV1;
import org.sectorbourse.ui.PriceChartCalculationTransportV1;
import org.sectorbourse.ui.PriceChartProjectionTransportV1;

/** 单 Sector Bourse Rust DLL 的进程内加载器与 ABI 握手入口。 */
public final class SectorBourseNativeBridge {
  /** Java 适配器期望的原生 ABI 版本。 */
  public static final int EXPECTED_ABI_VERSION = 41;

  /** 两个 value-only shadow 入口接受的最大 UTF-8 字节数。 */
  public static final int MAX_SHADOW_JSON_UTF8_BYTES = 8 * 1024 * 1024;

  /** 单个 stateful shadow 请求接受的最大 UTF-8 字节数。 */
  public static final int MAX_STATEFUL_JSON_UTF8_BYTES = 1024 * 1024;

  /** 单个 direct-buffer stateful 响应接受的最大 UTF-8 字节数。 */
  public static final int MAX_STATEFUL_RESPONSE_UTF8_BYTES = 16 * 1024 * 1024;

  /** DirectByteBuffer 只保留小请求/响应；超大快照不长期占用线程本地内存。 */
  private static final int MAX_REUSABLE_DIRECT_BUFFER_BYTES = 1024 * 1024;

  /** typed 协议每帧只承载一个小帧或分片；线程本地缓冲高于协议安全边界。 */
  private static final int DIRECT_PROTOCOL_FRAME_BUFFER_BYTES = 128 * 1024;

  private static final int PROTOCOL_STATUS_RESPONSE_TOO_SMALL = -3;

  private static final int BUFFER_STATUS_INVALID_BUFFER = -1;
  private static final int BUFFER_STATUS_INVALID_REQUEST = -2;
  private static final int BUFFER_STATUS_RESPONSE_TOO_SMALL = -3;
  private static final int BUFFER_STATUS_INVALID_OPERATION = -4;
  private static final int BUFFER_STATUS_RESPONSE_TOO_LARGE = -5;
  private static final int BUFFER_OPERATION_CREATE = 0;
  private static final int BUFFER_OPERATION_OPEN = 1;
  private static final int BUFFER_OPERATION_COMMAND = 2;
  private static final int BUFFER_OPERATION_SAVE = 3;
  private static final int BUFFER_OPERATION_SNAPSHOT = 4;
  private static final int BUFFER_OPERATION_CLOSE = 5;

  private static final ThreadLocal<ByteBuffer> PROTOCOL_REQUEST_BUFFER =
      new ThreadLocal<ByteBuffer>() {
        @Override
        protected ByteBuffer initialValue() {
          return ByteBuffer.allocateDirect(DIRECT_PROTOCOL_FRAME_BUFFER_BYTES);
        }
      };

  private static final ThreadLocal<ByteBuffer> PROTOCOL_RESPONSE_BUFFER =
      new ThreadLocal<ByteBuffer>() {
        @Override
        protected ByteBuffer initialValue() {
          return ByteBuffer.allocateDirect(DIRECT_PROTOCOL_FRAME_BUFFER_BYTES);
        }
      };
  private static final Logger LOG = Logger.getLogger(SectorBourseNativeBridge.class);
  private static final ThreadLocal<DirectBufferScratch> DIRECT_BUFFER_SCRATCH =
      ThreadLocal.withInitial(DirectBufferScratch::new);

  private static String loadedLibrary;

  static {
    PriceChartCalculationTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.CALCULATE_PRICE_CHART,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "price-chart-calculation"));
    PriceChartProjectionTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.CALCULATE_PRICE_CHART_PROJECTION,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "price-chart-projection"));
    ParticipantMarketBootstrapTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.BOOTSTRAP_PARTICIPANT_MARKET_DAY,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "participant-market-bootstrap"));
    DiagnosticCommandV1.bindNativeTransport(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.RESOLVE_DIAGNOSTICS,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "diagnostics"));
    WalletObservationTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.PROJECT_WALLET_OBSERVATION,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "wallet-observation"));
    CompanyNewsArchiveTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.PROJECT_COMPANY_NEWS_ARCHIVE,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "company-news-archive"));
    ContractClosureTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.PROJECT_CONTRACT_CLOSURE,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "contract-closure"));
    CompanyEconomyEquityContractProtocolV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.PROJECT_COMPANY_ECONOMY_EQUITY_CONTRACTS,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "company-economy-equity-contracts"));
    MarketOrderRiskTransportV1.bind(
        request ->
            LiveRuntimeTypedInvocationV1.invoke(
                sxb.protocol.LiveOperation.PROJECT_MARKET_ORDER_RISK,
                request,
                LiveRuntimeOperationContextV1.Origin.OBSERVER,
                "market-order-risk"));
  }

  private SectorBourseNativeBridge() {}

  /**
   * 加载并探测原生 DLL。
   *
   * @param library sector_bourse_core.dll 绝对路径
   * @return 成功的 ABI 握手，或稳定不可用结果
   * @throws NullPointerException library 为 {@code null} 时抛出
   */
  public static synchronized ProbeResult probe(String library) {
    String requested = Objects.requireNonNull(library, "library").trim();
    if (!isAbsoluteWindowsPath(requested)) {
      return ProbeResult.unavailable("SXB-NATIVE-PATH-NOT-ABSOLUTE");
    }
    try {
      if (loadedLibrary == null) {
        System.load(requested);
        loadedLibrary = requested;
      } else if (!loadedLibrary.equals(requested)) {
        return ProbeResult.unavailable("SXB-NATIVE-DLL-ALREADY-LOADED");
      }
      int actual = abiVersion();
      if (actual != EXPECTED_ABI_VERSION) {
        return ProbeResult.unavailable("SXB-NATIVE-ABI-MISMATCH");
      }
      LOG.info("[SXB][NATIVE] ABI handshake passed: version=" + actual);
      return ProbeResult.available(actual, loadedLibrary);
    } catch (RuntimeException | LinkageError failure) {
      loadedLibrary = null;
      LOG.warn("[SXB][NATIVE] DLL load or ABI handshake failed.", failure);
      return ProbeResult.unavailable("SXB-NATIVE-LOAD-FAILED");
    }
  }

  private static boolean isAbsoluteWindowsPath(String value) {
    return value.length() >= 3
        && Character.isLetter(value.charAt(0))
        && value.charAt(1) == ':'
        && (value.charAt(2) == '/' || value.charAt(2) == '\\');
  }

  private static native int abiVersion();

  /** 返回当前仍活动的 live handle 数量，供 JNI 生命周期探针核验关闭不泄漏。 */
  private static native long activeLiveHandleCountNative();

  /** 返回当前仍活动的 live handle 数量。 */
  public static long activeLiveHandleCount() {
    return activeLiveHandleCountNative();
  }

  /**
   * 执行一次仅测试使用的 Rust CAS shadow 操作。
   *
   * <p>请求和响应都是有界 JSON。该方法不得用于真实 Save 路径，不得释放生产写屏障，也不得在 Java 仍持有 StateStore 时充当第二权威。
   *
   * @param requestJson value-only shadow 请求
   * @return value-only shadow 结果 JSON
   */
  static native String settleSaveAttemptShadow(String requestJson);

  /**
   * 执行一次仅测试使用的 Rust generation assembly 与 root-last 计划 shadow。
   *
   * @param requestJson 有界 value-only generation 请求
   * @return 有界 value-only 结果 JSON
   */
  static native String assembleGenerationShadow(String requestJson);

  /** 通过旧 String 边界创建一个 stateful shadow handle。 */
  private static native String createStatefulShadowNative(String requestJson);

  /** 通过旧 String 边界打开一个 stateful shadow handle。 */
  private static native String openStatefulShadowNative(long handleId);

  /** 通过旧 String 边界应用一个命令。 */
  private static native String commandStatefulShadowNative(long handleId, String requestJson);

  /** 通过旧 String 边界保存一个 stateful shadow handle。 */
  private static native String saveStatefulShadowNative(long handleId, String requestJson);

  /** 通过旧 String 边界快照一个 stateful shadow handle。 */
  private static native String snapshotStatefulShadowNative(long handleId);

  /** 通过旧 String 边界关闭一个 stateful shadow handle。 */
  private static native String closeStatefulShadowNative(long handleId);

  /**
   * 通过有界 direct buffer 执行一个 stateful 操作。
   *
   * @return UTF-8 响应长度，或稳定负 buffer 状态
   */
  private static native int invokeStatefulShadowBufferNative(
      long handleId,
      int operation,
      int requestLength,
      ByteBuffer requestBuffer,
      ByteBuffer responseBuffer);

  /** 通过直接缓冲执行一帧 typed FlatBuffers 请求。 */
  private static native int invokeLiveProtocolFrameNative(
      long handleId, int requestLength, ByteBuffer requestBuffer, ByteBuffer responseBuffer);

  /** 拉取当前线程排队的下一帧 typed 响应；没有待取帧时返回 0。 */
  private static native int pullLiveProtocolFrameNative(long handleId, ByteBuffer responseBuffer);

  /** 清空当前线程上指定 handle 尚未消费的 typed 响应帧。 */
  private static native void clearLiveProtocolPendingNative(long handleId);

  /** 由 live handle owner 线程签发一次性 worker 租约；成功返回正整数令牌，失败返回负状态码。 */
  private static native long beginLiveHandleLeaseNative(long handleId);

  /** 由指定 worker 线程认领租约；零成功，负值为稳定失败状态。 */
  private static native int claimLiveHandleLeaseNative(long handleId, long leaseToken);

  /** 由认领租约的 worker 归还原 owner；零成功，负值为稳定失败状态。 */
  private static native int releaseLiveHandleLeaseNative(long handleId, long leaseToken);

  /**
   * 在主线程签发一次只供市场日切 worker 使用的 live handle 租约。
   *
   * <p>调用方必须先通过 Java pending 栅栏冻结同一 adapter 的全部 handle 入口；本方法只改变 Rust Registry 的授权状态，不代替栅栏。返回值
   * {@code <= 0} 属于 fail-closed 生命周期错误。
   */
  static long beginLiveHandleLease(long handleId) {
    long token = beginLiveHandleLeaseNative(handleId);
    if (token <= 0L) {
      throw new IllegalStateException("typed live handle lease begin failed: status=" + token);
    }
    return token;
  }

  /** worker 认领租约；必须与 {@link #releaseLiveHandleLease(long, long)} 成对。 */
  static void claimLiveHandleLease(long handleId, long leaseToken) {
    int status = claimLiveHandleLeaseNative(handleId, leaseToken);
    if (status != 0) {
      throw new IllegalStateException("typed live handle lease claim failed: status=" + status);
    }
  }

  /** worker 归还租约；失败表示跨线程边界已失配，必须使整次推进失败关闭。 */
  static void releaseLiveHandleLease(long handleId, long leaseToken) {
    int status = releaseLiveHandleLeaseNative(handleId, leaseToken);
    if (status != 0) {
      throw new IllegalStateException("typed live handle lease release failed: status=" + status);
    }
  }

  /** 通过可复用直接缓冲发送一个协议帧；分片中间帧返回 {@code null}。 */
  @SuppressFBWarnings(
      value = "PZLA_PREFER_ZERO_LENGTH_ARRAYS",
      justification = "null 表示当前请求分片没有即时响应，空数组会与合法零长度帧混淆。")
  static byte[] invokeLiveProtocolFrame(long handleId, byte[] requestFrame) {
    Objects.requireNonNull(requestFrame, "requestFrame");
    if (requestFrame.length <= 0
        || requestFrame.length
            > org.sectorbourse.protocol.ProtocolWireFrameCodecV1.MAX_ENCODED_FRAME_BYTES) {
      throw new IllegalArgumentException("typed protocol request frame length is out of range");
    }
    ByteBuffer requestBuffer = PROTOCOL_REQUEST_BUFFER.get();
    // Starsector 运行在 Java 8 API；显式按 Buffer 调用，避免编译期解析到 Java 9 的协变返回重载。
    ((Buffer) requestBuffer).clear();
    requestBuffer.put(requestFrame);
    ((Buffer) requestBuffer).flip();
    ByteBuffer responseBuffer = PROTOCOL_RESPONSE_BUFFER.get();
    ((Buffer) responseBuffer).clear();
    int written =
        invokeLiveProtocolFrameNative(handleId, requestFrame.length, requestBuffer, responseBuffer);
    if (written == 0) {
      return null;
    }
    if (written < 0) {
      if (written == PROTOCOL_STATUS_RESPONSE_TOO_SMALL) {
        ((Buffer) responseBuffer).position(0);
        ((Buffer) responseBuffer).limit(4);
        byte[] prefix = new byte[4];
        responseBuffer.get(prefix);
        int required =
            org.sectorbourse.protocol.ProtocolWireFrameCodecV1.requiredResponseLength(prefix);
        throw new IllegalStateException(
            "typed protocol response buffer was smaller than the negotiated frame: " + required);
      }
      throw new IllegalStateException("typed protocol frame invocation failed: status=" + written);
    }
    if (written > responseBuffer.capacity()
        || written > org.sectorbourse.protocol.ProtocolWireFrameCodecV1.MAX_ENCODED_FRAME_BYTES) {
      throw new IllegalStateException("typed protocol response length is out of range");
    }
    return copyDirectBuffer(responseBuffer, written);
  }

  /** 拉取当前线程排队的下一帧；返回 {@code null} 表示已经清空。 */
  @SuppressFBWarnings(
      value = "PZLA_PREFER_ZERO_LENGTH_ARRAYS",
      justification = "null 表示原生响应队列已空，不能替换成会继续解码的空帧。")
  static byte[] pullLiveProtocolFrame(long handleId) {
    ByteBuffer responseBuffer = PROTOCOL_RESPONSE_BUFFER.get();
    ((Buffer) responseBuffer).clear();
    int written = pullLiveProtocolFrameNative(handleId, responseBuffer);
    if (written == 0) {
      return null;
    }
    if (written == PROTOCOL_STATUS_RESPONSE_TOO_SMALL) {
      ((Buffer) responseBuffer).position(0);
      ((Buffer) responseBuffer).limit(4);
      byte[] prefix = new byte[4];
      responseBuffer.get(prefix);
      int required =
          org.sectorbourse.protocol.ProtocolWireFrameCodecV1.requiredResponseLength(prefix);
      ByteBuffer expanded = ByteBuffer.allocateDirect(required);
      int retried = pullLiveProtocolFrameNative(handleId, expanded);
      if (retried < 0) {
        throw new IllegalStateException("typed protocol frame pull failed: status=" + retried);
      }
      return retried == 0 ? null : copyDirectBuffer(expanded, retried);
    }
    if (written < 0) {
      throw new IllegalStateException("typed protocol frame pull failed: status=" + written);
    }
    if (written > responseBuffer.capacity()
        || written > org.sectorbourse.protocol.ProtocolWireFrameCodecV1.MAX_ENCODED_FRAME_BYTES) {
      throw new IllegalStateException("typed protocol pulled frame length is out of range");
    }
    return copyDirectBuffer(responseBuffer, written);
  }

  /** 丢弃当前线程指定 handle 的未消费 typed 响应帧。 */
  static void clearLiveProtocolPending(long handleId) {
    clearLiveProtocolPendingNative(handleId);
  }

  private static byte[] copyDirectBuffer(ByteBuffer source, int length) {
    ByteBuffer view = source.duplicate();
    ((Buffer) view).position(0);
    ((Buffer) view).limit(length);
    byte[] output = new byte[length];
    view.get(output);
    return output;
  }

  /**
   * 为迁移 probe 运行 value-only Rust CAS shadow。
   *
   * @param requestJson 有界 JSON 请求
   * @return 有界 JSON 结果
   */
  public static String shadowSettlement(String requestJson) {
    return settleSaveAttemptShadow(requireBoundedJson(requestJson));
  }

  /**
   * 运行 value-only Rust generation assembly 与 root-last 计划 shadow。
   *
   * @param requestJson 有界 JSON 请求
   * @return 有界 JSON 结果
   */
  public static String shadowGenerationAssembly(String requestJson) {
    return assembleGenerationShadow(requireBoundedJson(requestJson));
  }

  /**
   * 通过 String 创建一个进程内 stateful shadow handle。
   *
   * @param requestJson 有界 create 请求
   * @return 包含 {@code handle_id} 的稳定 JSON 结果
   */
  public static String createStatefulShadow(String requestJson) {
    return createStatefulShadowNative(requireBoundedStatefulJson(requestJson));
  }

  /**
   * 通过 DirectByteBuffer 协议创建一个 stateful shadow。
   *
   * @param requestJson 有界 create 请求
   * @return 包含 {@code handle_id} 的稳定 JSON 结果
   */
  public static String createStatefulShadowBuffered(String requestJson) {
    return invokeStatefulShadowBuffered(0L, BUFFER_OPERATION_CREATE, requestJson);
  }

  /**
   * 原生创建成功后返回 Java handle 包装器。
   *
   * @param requestJson 有界 create 请求
   * @return owner 线程 handle 包装器
   */
  public static StatefulShadowHandle createStatefulShadowHandle(String requestJson) {
    String result = createStatefulShadow(requestJson);
    requireStatus(result, "OPENED");
    return new StatefulShadowHandle(parseHandleId(result), Thread.currentThread());
  }

  /**
   * 通过 DirectByteBuffer 协议返回 Java handle 包装器。
   *
   * @param requestJson 有界 create 请求
   * @return owner 线程 handle 包装器
   */
  public static StatefulShadowHandle createStatefulShadowHandleBuffered(String requestJson) {
    String result = createStatefulShadowBuffered(requestJson);
    requireStatus(result, "OPENED");
    return new StatefulShadowHandle(parseHandleId(result), Thread.currentThread());
  }

  /**
   * 在当前线程打开一个既有原生 handle。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String openStatefulShadow(long handleId) {
    return openStatefulShadowNative(handleId);
  }

  /**
   * 通过 DirectByteBuffer 协议打开 stateful shadow。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String openStatefulShadowBuffered(long handleId) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_OPEN, "");
  }

  /**
   * 打开并包装一个既有原生 handle。
   *
   * @param handleId 原生 handle 身份
   * @return owner 线程 handle 包装器
   */
  public static StatefulShadowHandle openStatefulShadowHandle(long handleId) {
    String result = openStatefulShadow(handleId);
    requireStatus(result, "OPENED");
    return new StatefulShadowHandle(handleId, Thread.currentThread());
  }

  /**
   * 应用一个 generation/sequence fenced 命令。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界命令请求
   * @return 稳定 JSON 结果
   */
  public static String commandStatefulShadow(long handleId, String requestJson) {
    return commandStatefulShadowNative(handleId, requireBoundedStatefulJson(requestJson));
  }

  /**
   * 通过 DirectByteBuffer 协议应用命令。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界命令请求
   * @return 稳定 JSON 结果
   */
  public static String commandStatefulShadowBuffered(long handleId, String requestJson) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_COMMAND, requestJson);
  }

  /**
   * 保存 handle 的 value-only shadow 进度。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界保存请求
   * @return 稳定 JSON 结果
   */
  public static String saveStatefulShadow(long handleId, String requestJson) {
    return saveStatefulShadowNative(handleId, requireBoundedStatefulJson(requestJson));
  }

  /**
   * 通过 DirectByteBuffer 协议保存 handle。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界保存请求
   * @return 稳定 JSON 结果
   */
  public static String saveStatefulShadowBuffered(long handleId, String requestJson) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_SAVE, requestJson);
  }

  /**
   * 返回 handle 快照。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String snapshotStatefulShadow(long handleId) {
    return snapshotStatefulShadowNative(handleId);
  }

  /**
   * 通过 DirectByteBuffer 协议返回快照。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String snapshotStatefulShadowBuffered(long handleId) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_SNAPSHOT, "");
  }

  /**
   * 关闭 handle；重复关闭返回稳定 closed-handle 错误。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String closeStatefulShadow(long handleId) {
    return closeStatefulShadowNative(handleId);
  }

  /**
   * 通过 DirectByteBuffer 协议关闭 handle。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String closeStatefulShadowBuffered(long handleId) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_CLOSE, "");
  }

  private static String requireBoundedJson(String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_SHADOW_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "shadow request exceeds " + MAX_SHADOW_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    return requestJson;
  }

  private static String requireBoundedStatefulJson(String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_STATEFUL_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "stateful shadow request exceeds " + MAX_STATEFUL_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    return requestJson;
  }

  private static String invokeStatefulShadowBuffered(
      long handleId, int operation, String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_STATEFUL_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "stateful shadow request exceeds " + MAX_STATEFUL_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    byte[] requestBytes = requestJson.getBytes(StandardCharsets.UTF_8);
    DirectBufferScratch scratch = DIRECT_BUFFER_SCRATCH.get();
    ByteBuffer request = scratch.request(requestBytes.length);
    request.put(requestBytes);
    ((Buffer) request).flip();

    int initialCapacity = Math.max(256, Math.min(MAX_STATEFUL_RESPONSE_UTF8_BYTES, 4096));
    ByteBuffer response = scratch.response(initialCapacity);
    int written =
        invokeStatefulShadowBufferNative(
            handleId, operation, requestBytes.length, request, response);
    if (written == BUFFER_STATUS_RESPONSE_TOO_SMALL) {
      int required = requiredResponseBytes(response);
      if (required <= initialCapacity || required > MAX_STATEFUL_RESPONSE_UTF8_BYTES) {
        throw new IllegalStateException("native response capacity is invalid: " + required);
      }
      response = scratch.response(required);
      written =
          invokeStatefulShadowBufferNative(
              handleId, operation, requestBytes.length, request, response);
    }
    if (written < 0) {
      throw new IllegalStateException(
          "native direct-buffer operation failed: status="
              + written
              + " ("
              + bufferStatusName(written)
              + ") operation="
              + operation);
    }
    if (written > MAX_STATEFUL_RESPONSE_UTF8_BYTES || written > response.capacity()) {
      throw new IllegalStateException("native response length is out of range: " + written);
    }
    ByteBuffer responseView = response.duplicate();
    ((Buffer) responseView).limit(written);
    return StandardCharsets.UTF_8.decode(responseView).toString();
  }

  private static int requiredResponseBytes(ByteBuffer response) {
    if (response.capacity() < Integer.BYTES) {
      throw new IllegalStateException("native response did not expose a required length");
    }
    int required = response.getInt(0);
    if (required < 0) {
      throw new IllegalStateException("native response required length is negative: " + required);
    }
    return required;
  }

  /** 每个 owner 线程复用小容量 direct buffer；超出保留阈值时按调用临时分配。 */
  private static final class DirectBufferScratch {
    private ByteBuffer request;
    private ByteBuffer response;

    private ByteBuffer request(int capacity) {
      if (capacity > MAX_REUSABLE_DIRECT_BUFFER_BYTES) {
        return ByteBuffer.allocateDirect(capacity);
      }
      request = reusable(request, capacity);
      ((Buffer) request).clear();
      return request;
    }

    private ByteBuffer response(int capacity) {
      if (capacity > MAX_REUSABLE_DIRECT_BUFFER_BYTES) {
        return ByteBuffer.allocateDirect(capacity);
      }
      response = reusable(response, capacity);
      ((Buffer) response).clear();
      return response;
    }

    private static ByteBuffer reusable(ByteBuffer current, int capacity) {
      if (current != null && current.capacity() >= capacity) {
        return current;
      }
      return ByteBuffer.allocateDirect(Math.max(capacity, 256));
    }
  }

  private static String bufferStatusName(int status) {
    if (status == BUFFER_STATUS_INVALID_BUFFER) {
      return "SXB-BUFFER-INVALID";
    }
    if (status == BUFFER_STATUS_INVALID_REQUEST) {
      return "SXB-BUFFER-REQUEST";
    }
    if (status == BUFFER_STATUS_RESPONSE_TOO_SMALL) {
      return "SXB-BUFFER-CAPACITY";
    }
    if (status == BUFFER_STATUS_INVALID_OPERATION) {
      return "SXB-BUFFER-OPERATION";
    }
    if (status == BUFFER_STATUS_RESPONSE_TOO_LARGE) {
      return "SXB-BUFFER-RANGE";
    }
    return "SXB-BUFFER-UNKNOWN";
  }

  private static void requireStatus(String result, String status) {
    String token = "\"status\":\"" + status + "\"";
    if (!result.contains(token)) {
      throw new IllegalStateException("native handle result was not " + status + ": " + result);
    }
  }

  private static long parseHandleId(String result) {
    String token = "\"handle_id\":";
    int offset = result.indexOf(token);
    if (offset < 0) {
      token = "\"handleId\":";
      offset = result.indexOf(token);
    }
    if (offset < 0) {
      throw new IllegalStateException("native handle result has no handle_id: " + result);
    }
    int start = offset + token.length();
    int end = start;
    while (end < result.length() && Character.isDigit(result.charAt(end))) {
      end++;
    }
    if (end == start) {
      throw new IllegalStateException("native handle result has an invalid handle_id: " + result);
    }
    try {
      return Long.parseLong(result.substring(start, end));
    } catch (NumberFormatException failure) {
      throw new IllegalStateException("native handle id is out of range: " + result, failure);
    }
  }

  private static boolean exceedsUtf8ByteLimit(String value, int maximumBytes) {
    long bytes = 0L;
    for (int index = 0; index < value.length(); ) {
      int codePoint = value.codePointAt(index);
      if (codePoint <= 0x7f) {
        bytes += 1L;
      } else if (codePoint <= 0x7ff) {
        bytes += 2L;
      } else if (codePoint <= 0xffff) {
        bytes += 3L;
      } else {
        bytes += 4L;
      }
      if (bytes > maximumBytes) {
        return true;
      }
      index += Character.charCount(codePoint);
    }
    return false;
  }

  /** 原生 stateful shadow handle 的 owner 线程包装器。 */
  public static final class StatefulShadowHandle implements AutoCloseable {
    private final long handleId;
    private final Thread ownerThread;
    private volatile boolean closed;

    private StatefulShadowHandle(long handleId, Thread ownerThread) {
      if (handleId <= 0L) {
        throw new IllegalArgumentException("handleId must be positive");
      }
      this.handleId = handleId;
      this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    /**
     * 返回原生 handle 身份。
     *
     * @return 正 handle id
     */
    public long handleId() {
      return handleId;
    }

    /**
     * 在 owner 线程打开 handle。
     *
     * @return 稳定 JSON 结果
     */
    public String openShadow() {
      requireOwnerThread();
      return openStatefulShadowBuffered(handleId);
    }

    /**
     * 在 owner 线程应用一个 bounded 命令。
     *
     * @param requestJson 命令请求
     * @return 稳定 JSON 结果
     */
    public String commandShadow(String requestJson) {
      requireOwnerThread();
      return commandStatefulShadowBuffered(handleId, requestJson);
    }

    /**
     * 在 owner 线程保存 value-only shadow 进度。
     *
     * @param requestJson 保存请求
     * @return 稳定 JSON 结果
     */
    public String saveShadow(String requestJson) {
      requireOwnerThread();
      return saveStatefulShadowBuffered(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回快照。
     *
     * @return 稳定 JSON 结果
     */
    public String snapshotShadow() {
      requireOwnerThread();
      return snapshotStatefulShadowBuffered(handleId);
    }

    /**
     * 关闭原生 handle；再次调用会命中原生 tombstone。
     *
     * @return 稳定 JSON 结果
     */
    public String closeShadow() {
      requireOwnerThread();
      String result = closeStatefulShadowBuffered(handleId);
      if (result.contains("\"status\":\"CLOSED\"")) {
        closed = true;
      }
      return result;
    }

    /**
     * 判断最近一次 close 调用是否成功完成。
     *
     * @return 成功 close 响应后为 {@code true}
     */
    public boolean isClosed() {
      return closed;
    }

    /** {@inheritDoc} */
    @Override
    public void close() {
      String result = closeShadow();
      if (!result.contains("\"status\":\"CLOSED\"")
          && !result.contains("\"diagnostic_code\":\"SXB-HANDLE-CLOSED\"")) {
        throw new IllegalStateException("stateful shadow close failed: " + result);
      }
    }

    private void requireOwnerThread() {
      if (Thread.currentThread() != ownerThread) {
        throw new IllegalStateException("stateful shadow handle must be used by its owner thread");
      }
    }
  }

  /** 不可变的进程内 native bridge probe 结果。 */
  public static final class ProbeResult {
    private final boolean available;
    private final int abiVersion;
    private final String library;
    private final String diagnosticCode;

    private ProbeResult(boolean available, int abiVersion, String library, String diagnosticCode) {
      this.available = available;
      this.abiVersion = abiVersion;
      this.library = library;
      this.diagnosticCode = diagnosticCode;
    }

    private static ProbeResult available(int abiVersion, String library) {
      return new ProbeResult(true, abiVersion, library, "");
    }

    /**
     * 创建一个明确的原生不可用结果。
     *
     * @param diagnosticCode 稳定诊断码
     * @return 带诊断码的不可用结果
     */
    public static ProbeResult unavailable(String diagnosticCode) {
      return new ProbeResult(false, -1, null, diagnosticCode);
    }

    /**
     * 返回加载与 ABI 校验是否成功。
     *
     * @return 仅在原生 ABI 握手成功后为 {@code true}
     */
    public boolean available() {
      return available;
    }

    /**
     * 返回协商后的 ABI 版本。
     *
     * @return 协商 ABI 版本；不可用时为 {@code -1}
     */
    public int abiVersion() {
      return abiVersion;
    }

    /**
     * 返回已加载 DLL 路径。
     *
     * @return 已加载路径；不可用时为空
     */
    public Optional<String> library() {
      return Optional.ofNullable(library);
    }

    /**
     * 返回稳定诊断码。
     *
     * @return 诊断码；成功时为空字符串
     */
    public String diagnosticCode() {
      return diagnosticCode;
    }
  }
}
