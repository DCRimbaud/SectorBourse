/*
 * 文件职责：在 live Transport 共享边界生成并附加 operationId/attemptId，并回收请求上下文。
 * 边界与不变量：生产 native Transport 的所有读写方法统一经同一包装器；不修改业务载荷字段。
 * 重试语义：可恢复失败后的原样立即重试复用 operationId，只递增 attemptNumber/attemptId。
 * 线程与生命周期：调用限定 owner 线程；跨线程不同操作使用独立上下文，仅保留最近一次失败重试候选。
 * 诊断关联：每个 client 的 Coordinator 绑定可选会话诊断句柄，并随请求上下文一起附加，不写入业务载荷。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

/** live Transport 的统一请求上下文包装与重试协调器。 */
final class LiveOperationTransportV1 {
  private static final ThreadLocal<DispatchV1> PENDING = new ThreadLocal<DispatchV1>();
  private static final ThreadLocal<ExplicitScopeV1> EXPLICIT = new ThreadLocal<ExplicitScopeV1>();

  private static final Set<String> STABLE_KEY_WRITES =
      Collections.unmodifiableSet(
          new HashSet<String>(
              Arrays.asList(
                  "advanceMarketSession",
                  "submit",
                  "submitMarginLong",
                  "submitOpenShort",
                  "submitCloseShort",
                  "cancel",
                  "recallBorrow",
                  "executeBuyIn",
                  "accrueBorrowFee",
                  "repayDebt",
                  "installProductCatalog",
                  "observeProductCatalog",
                  "replaceProductIndices",
                  "observeProductQuotes",
                  "installProductQuotes",
                  "fundCommand",
                  "dividendCommand",
                  "companyLifecycleCommand",
                  "openCommodityPosition",
                  "closeCommodityPosition",
                  "markCommodityContracts",
                  "settleCommodityExpiry",
                  "recordPublicEvent",
                  "observeCompanyDay",
                  "terminationCommand",
                  "executeNpcTermination",
                  "walletShortTransaction",
                  "commitLedger",
                  "settleTermination",
                  "reserveMarginCapacity",
                  "settleMarginCapacity",
                  "close")));

  private static final List<String> STABLE_KEY_FIELDS =
      Collections.unmodifiableList(
          Arrays.asList(
              "idempotencyKey", "requestId", "actionId", "commandId", "eventKey", "eventId"));

  private LiveOperationTransportV1() {}

  static LiveRuntimeClientV1.Transport wrap(
      LiveRuntimeClientV1.Transport delegate, LiveOperationTransportV1.Coordinator coordinator) {
    Objects.requireNonNull(delegate, "delegate");
    Objects.requireNonNull(coordinator, "coordinator");
    return (LiveRuntimeClientV1.Transport)
        Proxy.newProxyInstance(
            LiveRuntimeClientV1.Transport.class.getClassLoader(),
            new Class<?>[] {LiveRuntimeClientV1.Transport.class},
            (proxy, method, arguments) -> {
              if (method.getDeclaringClass() == Object.class) {
                try {
                  return method.invoke(delegate, arguments);
                } catch (InvocationTargetException failure) {
                  throw failure.getCause();
                }
              }
              DispatchV1 pending = PENDING.get();
              if (pending == null) {
                throw new IllegalStateException(
                    "live operation transport called outside request dispatch");
              }
              String operation = method.getName();
              Object[] actualArguments = arguments == null ? new Object[0] : arguments.clone();
              String requestForContext = requestArgument(method, actualArguments);
              LiveRuntimeOperationContextV1 context =
                  coordinator.nextContext(operation, requestForContext, pending.explicitContext);
              pending.resolvedContext = context;
              pending.signature =
                  operation + "|" + (requestForContext == null ? "" : requestForContext);
              pending.requestForRetry = requestForContext;
              LiveOperationProtocolV1.setCurrent(context);
              try {
                return invokeWithContext(
                    delegate,
                    method,
                    actualArguments,
                    context,
                    coordinator.diagnosticSessionHandleId());
              } catch (InvocationTargetException failure) {
                throw failure.getCause();
              }
            });
  }

  /** 进入一次共享传输调用；返回对象保存解析后的上下文供响应校验。 */
  static DispatchV1 begin(
      String operation,
      LiveOperationTransportV1.Coordinator coordinator,
      LiveRuntimeOperationContextV1 explicitContext) {
    LiveRuntimeOperationContextV1 resolvedExplicit =
        explicitContext == null ? consumeExplicit() : explicitContext;
    DispatchV1 pending = new DispatchV1(operation, coordinator, resolvedExplicit);
    PENDING.set(pending);
    return pending;
  }

  static DispatchV1 finish(DispatchV1 pending) {
    PENDING.remove();
    return pending;
  }

  /** 显式上下文作用域只允许覆盖一次实际 JNI 请求。 */
  static ExplicitScopeV1 pushExplicit(LiveRuntimeOperationContextV1 context) {
    if (EXPLICIT.get() != null) {
      throw new IllegalStateException("nested explicit operation context scope is unsupported");
    }
    ExplicitScopeV1 scope = new ExplicitScopeV1(Objects.requireNonNull(context, "context"));
    EXPLICIT.set(scope);
    return scope;
  }

  static void popExplicit(ExplicitScopeV1 scope) {
    if (EXPLICIT.get() == scope) {
      EXPLICIT.remove();
    }
  }

  private static LiveRuntimeOperationContextV1 consumeExplicit() {
    ExplicitScopeV1 scope = EXPLICIT.get();
    if (scope == null) {
      return null;
    }
    if (scope.consumed) {
      throw new IllegalStateException(
          "explicit operation context may cover exactly one live request");
    }
    scope.consumed = true;
    return scope.context;
  }

  private static String requestArgument(Method method, Object[] arguments) {
    String name = method.getName();
    if ("restoreCommittedSnapshot".equals(name)) {
      return arguments.length >= 2 && arguments[1] instanceof String ? (String) arguments[1] : "";
    }
    Class<?>[] types = method.getParameterTypes();
    if (types.length > 0
        && types[types.length - 1] == String.class
        && arguments.length == types.length
        && arguments[arguments.length - 1] instanceof String) {
      return (String) arguments[arguments.length - 1];
    }
    return "";
  }

  private static Object invokeWithContext(
      LiveRuntimeClientV1.Transport delegate,
      Method method,
      Object[] arguments,
      LiveRuntimeOperationContextV1 context,
      long diagnosticSessionHandleId)
      throws ReflectiveOperationException {
    String name = method.getName();
    if ("snapshot".equals(name) || "close".equals(name) || "exportCommittedSnapshot".equals(name)) {
      String request =
          LiveOperationProtocolV1.attachContext("{}", context, diagnosticSessionHandleId);
      Method contextual =
          LiveRuntimeClientV1.Transport.class.getMethod(
              name + "WithRequest", long.class, String.class);
      return contextual.invoke(delegate, arguments[0], request);
    }
    if ("restoreCommittedSnapshot".equals(name)) {
      String request =
          LiveOperationProtocolV1.restoreCommittedSnapshotRequest(
              (String) arguments[1], context, diagnosticSessionHandleId);
      Method contextual =
          LiveRuntimeClientV1.Transport.class.getMethod(
              "restoreCommittedSnapshotWithRequest", long.class, String.class);
      return contextual.invoke(delegate, arguments[0], request);
    }
    Class<?>[] types = method.getParameterTypes();
    if (types.length > 0 && types[types.length - 1] == String.class) {
      Object[] wrapped = arguments.clone();
      wrapped[wrapped.length - 1] =
          LiveOperationProtocolV1.attachContext(
              (String) wrapped[wrapped.length - 1], context, diagnosticSessionHandleId);
      return method.invoke(delegate, wrapped);
    }
    return method.invoke(delegate, arguments);
  }

  static final class DispatchV1 {
    final String operation;
    final LiveOperationTransportV1.Coordinator coordinator;
    final LiveRuntimeOperationContextV1 explicitContext;
    LiveRuntimeOperationContextV1 resolvedContext;
    String signature;
    String requestForRetry;

    DispatchV1(
        String operation,
        LiveOperationTransportV1.Coordinator coordinator,
        LiveRuntimeOperationContextV1 explicitContext) {
      this.operation = operation;
      this.coordinator = coordinator;
      this.explicitContext = explicitContext;
    }

    void failed(boolean retryable) {
      coordinator.recordOutcome(this, retryable);
    }
  }

  static final class ExplicitScopeV1 {
    final LiveRuntimeOperationContextV1 context;
    boolean consumed;

    ExplicitScopeV1(LiveRuntimeOperationContextV1 context) {
      this.context = context;
    }
  }

  /** 共享上下文协调器；每个客户端实例独立，旧 Transport 测试替身不启用。 */
  static final class Coordinator {
    private final long diagnosticSessionHandleId;
    private RetryCandidateV1 retryCandidate;

    Coordinator() {
      this(0L);
    }

    Coordinator(long diagnosticSessionHandleId) {
      if (diagnosticSessionHandleId < 0L) {
        throw new IllegalArgumentException("diagnosticSessionHandleId must be non-negative");
      }
      this.diagnosticSessionHandleId = diagnosticSessionHandleId;
    }

    long diagnosticSessionHandleId() {
      return diagnosticSessionHandleId;
    }

    synchronized LiveRuntimeOperationContextV1 nextContext(
        String operation, String requestJson, LiveRuntimeOperationContextV1 explicitContext) {
      String signature = operation + "|" + (requestJson == null ? "" : requestJson);
      if (explicitContext != null) {
        if (retryCandidate != null && retryCandidate.signature.equals(signature)) {
          retryCandidate = null;
        }
        return explicitContext;
      }
      if (retryCandidate != null && retryCandidate.signature.equals(signature)) {
        LiveRuntimeOperationContextV1 retry = retryCandidate.context.retry();
        retryCandidate = null;
        return retry;
      }
      LiveRuntimeOperationContextV1.Origin origin = originFor(operation);
      String stableKey = STABLE_KEY_WRITES.contains(operation) ? stableKey(requestJson) : null;
      String logicalKey =
          stableKey == null
              ? "auto:" + operation + ":" + UUID.randomUUID()
              : "stable:" + operation + ":" + stableKey;
      return LiveRuntimeOperationContextV1.derive(origin, logicalKey);
    }

    synchronized void recordOutcome(DispatchV1 pending, boolean retryable) {
      String signature =
          pending.signature != null
              ? pending.signature
              : pending.operation
                  + "|"
                  + (pending.requestForRetry == null ? "" : pending.requestForRetry);
      if (retryable && pending.resolvedContext != null) {
        retryCandidate = new RetryCandidateV1(signature, pending.resolvedContext);
      } else if (retryCandidate != null && retryCandidate.signature.equals(signature)) {
        retryCandidate = null;
      }
    }

    private static LiveRuntimeOperationContextV1.Origin originFor(String operation) {
      if ("initialize".equals(operation)
          || "restore".equals(operation)
          || "restoreCommitted".equals(operation)
          || "restoreCommittedSnapshot".equals(operation)
          || "bootstrapHostRuntime".equals(operation)) {
        return LiveRuntimeOperationContextV1.Origin.LOAD;
      }
      if ("exportCommittedSnapshot".equals(operation)) {
        return LiveRuntimeOperationContextV1.Origin.SAVE;
      }
      if ("advanceMarketSession".equals(operation)) {
        return LiveRuntimeOperationContextV1.Origin.TICK;
      }
      if ("walletShortTransaction".equals(operation) || "repayDebt".equals(operation)) {
        return LiveRuntimeOperationContextV1.Origin.WALLET;
      }
      if ("accrueBorrowFee".equals(operation)) {
        return LiveRuntimeOperationContextV1.Origin.FEE;
      }
      if (operation.toLowerCase(java.util.Locale.ROOT).contains("dividend")
          || operation.toLowerCase(java.util.Locale.ROOT).contains("monthlyreport")) {
        return LiveRuntimeOperationContextV1.Origin.DIVIDEND;
      }
      if (operation.startsWith("settle")
          || operation.startsWith("mark")
          || operation.startsWith("executeBuyIn")
          || operation.startsWith("termination")) {
        return LiveRuntimeOperationContextV1.Origin.SETTLEMENT;
      }
      if (operation.startsWith("read")
          || "snapshot".equals(operation)
          || operation.startsWith("observe")
          || operation.endsWith("Snapshot")
          || operation.contains("Book")
          || operation.contains("History")
          || operation.contains("Contracts")
          || operation.contains("Quote")
          || operation.contains("Catalog")
          || operation.contains("Index")
          || operation.contains("Pools")
          || operation.contains("Valuation")
          || operation.contains("Transaction")
          || operation.contains("dayConsumed")) {
        return LiveRuntimeOperationContextV1.Origin.OBSERVER;
      }
      return LiveRuntimeOperationContextV1.Origin.UI_CLICK;
    }

    private static String stableKey(String requestJson) {
      if (requestJson == null || requestJson.isEmpty() || requestJson.charAt(0) != '{') {
        return null;
      }
      try {
        Map<String, Object> root = StrictJson.parseObject(requestJson);
        return findStableKey(root, 0);
      } catch (RuntimeException ignored) {
        return null;
      }
    }

    private static String findStableKey(Object value, int depth) {
      if (depth > 8) {
        return null;
      }
      if (value instanceof Map) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        for (String field : STABLE_KEY_FIELDS) {
          Object candidate = map.get(field);
          if (candidate instanceof String) {
            String text = (String) candidate;
            try {
              LiveRuntimeOperationContextV1.requireVisible(text, 200, "stable logical key");
              return field + "=" + text;
            } catch (IllegalArgumentException ignored) {
              return null;
            }
          }
        }
        for (Object nested : map.values()) {
          String found = findStableKey(nested, depth + 1);
          if (found != null) {
            return found;
          }
        }
      } else if (value instanceof List) {
        for (Object nested : (List<?>) value) {
          String found = findStableKey(nested, depth + 1);
          if (found != null) {
            return found;
          }
        }
      }
      return null;
    }

    private static final class RetryCandidateV1 {
      final String signature;
      final LiveRuntimeOperationContextV1 context;

      RetryCandidateV1(String signature, LiveRuntimeOperationContextV1 context) {
        this.signature = signature;
        this.context = context;
      }
    }
  }
}
