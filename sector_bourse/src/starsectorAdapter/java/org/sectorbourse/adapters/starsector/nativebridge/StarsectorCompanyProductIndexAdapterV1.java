/*
 * 职责：把已提交公司生命周期与玩家指数策略编码为 ABI90 生成请求，并严格解析 Rust 返回的规范化指数替换体。
 * 边界：只复制字段、调用 Rust owner 和校验生成结构；不筛选公司、分组、排序、分配权重、命名或计算哈希。
 * 失败语义：Rust 拒绝、结构不闭合或协议异常时 fail closed，不提交部分定义。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp090PlanProductIndexDefinitionsRequestV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerCompanyRequestV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerComponentViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerIndexViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerPolicyRequestV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T;
import sxb.protocol.SxbProductIndexPolicyResultV1T;

/** 公司生命周期到 canonical 产品指数定义替换请求的只读适配器。 */
public final class StarsectorCompanyProductIndexAdapterV1 {
  private final SxbProductIndexPolicyResultV1T policy;
  private final BiFunction<
          List<CompanyLifecycleStateV1>,
          SxbProductIndexPolicyResultV1T,
          SxbProductIndexDefinitionPlannerReplacementBodyV1T>
      projection;

  /** 使用 Rust ABI129 已校验的玩家指数策略创建适配器。 */
  public StarsectorCompanyProductIndexAdapterV1(SxbProductIndexPolicyResultV1T policy) {
    this(policy, StarsectorCompanyProductIndexAdapterV1::projectReplacementBody);
  }

  StarsectorCompanyProductIndexAdapterV1(
      SxbProductIndexPolicyResultV1T policy,
      BiFunction<
              List<CompanyLifecycleStateV1>,
              SxbProductIndexPolicyResultV1T,
              SxbProductIndexDefinitionPlannerReplacementBodyV1T>
          projection) {
    this.policy = copyPolicy(Objects.requireNonNull(policy, "policy"));
    this.projection = Objects.requireNonNull(projection, "projection");
  }

  /**
   * 生成严格指数定义替换请求体。
   *
   * @param companies 当前已提交公司生命周期状态
   * @return 可直接交给 {@link LiveRuntimeDomainAdapterV1} 的 typed 指数定义替换体
   */
  public SxbProductIndexDefinitionPlannerReplacementBodyV1T replacementBody(
      List<CompanyLifecycleStateV1> companies) {
    Objects.requireNonNull(companies, "companies");
    return projection.apply(companies, policy);
  }

  private static SxbProductIndexDefinitionPlannerReplacementBodyV1T projectReplacementBody(
      List<CompanyLifecycleStateV1> companies, SxbProductIndexPolicyResultV1T policy) {
    SxbOp090PlanProductIndexDefinitionsRequestV1T request = encodeRequest(companies, policy);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PLAN_PRODUCT_INDEX_DEFINITIONS,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "product-index-definitions"),
              "product index definition response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("product index definition native call failed", failure);
    }
    return parseResponse(response);
  }

  static SxbOp090PlanProductIndexDefinitionsRequestV1T encodeRequest(
      List<CompanyLifecycleStateV1> companies, SxbProductIndexPolicyResultV1T policy) {
    Objects.requireNonNull(companies, "companies");
    Objects.requireNonNull(policy, "policy");
    SxbProductIndexDefinitionPlannerPolicyRequestV1T policyWire =
        new SxbProductIndexDefinitionPlannerPolicyRequestV1T();
    policyWire.setCompositeEnabled(policy.getCompositeEnabled());
    policyWire.setIndustryEnabled(policy.getIndustryEnabled());
    policyWire.setFactionReadOnlyEnabled(policy.getFactionReadOnlyEnabled());
    policyWire.setMinimumGroupComponents(Math.toIntExact(policy.getMinimumGroupComponents()));
    policyWire.setMaximumIndustryIndices(Math.toIntExact(policy.getMaximumIndustryIndices()));
    policyWire.setMaximumFactionIndices(Math.toIntExact(policy.getMaximumFactionIndices()));

    SxbProductIndexDefinitionPlannerCompanyRequestV1T[] encodedCompanies =
        new SxbProductIndexDefinitionPlannerCompanyRequestV1T[companies.size()];
    for (int index = 0; index < encodedCompanies.length; index++) {
      CompanyLifecycleStateV1 company = Objects.requireNonNull(companies.get(index), "company");
      SxbProductIndexDefinitionPlannerCompanyRequestV1T item =
          new SxbProductIndexDefinitionPlannerCompanyRequestV1T();
      item.setCompanyId(company.identity().companyId());
      item.setNormalizedSector(company.identity().normalizedSector());
      item.setFactionId(company.identity().factionId());
      item.setListed(company.listed());
      item.setMarketExistence(company.marketExistence().name());
      item.setInstrumentLifecycle(company.instrumentLifecycle().name());
      item.setObservationQuality(company.observationQuality().name());
      item.setHasBlockers(!company.blockers().isEmpty());
      item.setEconomicFlowProxy(company.economicFlowProxy());
      encodedCompanies[index] = item;
    }
    SxbOp090PlanProductIndexDefinitionsRequestV1T request =
        new SxbOp090PlanProductIndexDefinitionsRequestV1T();
    request.setPolicy(policyWire);
    request.setCompanies(encodedCompanies);
    return request;
  }

  static SxbProductIndexDefinitionPlannerReplacementBodyV1T parseResponse(
      ResponseEnvelopeV1T response) {
    Objects.requireNonNull(response, "product index response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("product index failure payload is not closed");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.PLANNED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("product index success payload is invalid");
    }
    SxbProductIndexDefinitionPlannerReplacementBodyV1T body =
        GeneratedLiveOperationBindingsV1.requireResultOp090(response).getBody();
    if (body == null) {
      throw new IllegalStateException("product index replacement body is missing");
    }
    validateReplacementBody(body);
    return body;
  }

  private static void validateReplacementBody(
      SxbProductIndexDefinitionPlannerReplacementBodyV1T body) {
    SxbProductIndexDefinitionPlannerIndexViewV1T[] indices = body.getIndices();
    if (indices == null) {
      throw new IllegalStateException("product index replacement indices are missing");
    }
    for (SxbProductIndexDefinitionPlannerIndexViewV1T definition : indices) {
      if (definition == null) {
        throw new IllegalStateException("product index definition entry is invalid");
      }
      requireText(definition.getIndexId(), "indexId");
      requireText(definition.getDisplayNameKey(), "displayNameKey");
      String kind = requireText(definition.getKind(), "kind");
      if (!"COMPOSITE".equals(kind)
          && !"INDUSTRY".equals(kind)
          && !"FACTION_READ_ONLY".equals(kind)) {
        throw new IllegalStateException("product index definition kind is unknown");
      }
      SxbProductIndexDefinitionPlannerComponentViewV1T[] components = definition.getComponents();
      if (components == null || components.length == 0) {
        throw new IllegalStateException("product index components are invalid");
      }
      for (SxbProductIndexDefinitionPlannerComponentViewV1T component : components) {
        if (component == null) {
          throw new IllegalStateException("product index component entry is invalid");
        }
        requireText(component.getInstrumentId(), "instrumentId");
        long weight = component.getWeightPpm();
        if (weight <= 0L || weight > 1_000_000L) {
          throw new IllegalStateException("product index component weight is invalid");
        }
      }
    }
  }

  private static SxbProductIndexPolicyResultV1T copyPolicy(SxbProductIndexPolicyResultV1T source) {
    SxbProductIndexPolicyResultV1T copy = new SxbProductIndexPolicyResultV1T();
    copy.setCompositeEnabled(source.getCompositeEnabled());
    copy.setIndustryEnabled(source.getIndustryEnabled());
    copy.setFactionReadOnlyEnabled(source.getFactionReadOnlyEnabled());
    copy.setMinimumGroupComponents(source.getMinimumGroupComponents());
    copy.setMaximumIndustryIndices(source.getMaximumIndustryIndices());
    copy.setMaximumFactionIndices(source.getMaximumFactionIndices());
    return copy;
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("product index " + label + " is invalid");
    }
    return value;
  }
}
