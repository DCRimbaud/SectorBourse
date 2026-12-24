/*
 * 职责：把公司生命周期与指数策略映射为生成 ABI90 typed 请求，并校验 Rust 返回的替换体 DTO。
 * 边界：只复制字段、校验生成结构；不筛选公司、分组、排序、分配权重或命名。
 * 失败语义：Rust 拒绝或结构不闭合时 fail closed。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;
import org.sectorbourse.modules.index.ProductIndexDefinitionProjectionPortV1;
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

/** 产品指数定义规划的 Starsector Rust ABI90 端口。 */
public final class StarsectorProductIndexDefinitionProjectionV1
    implements ProductIndexDefinitionProjectionPortV1 {
  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp090PlanProductIndexDefinitionsRequestV1T request);
  }

  /** 生产单例。 */
  public static final StarsectorProductIndexDefinitionProjectionV1 INSTANCE =
      new StarsectorProductIndexDefinitionProjectionV1(
          request ->
              LiveRuntimeTypedInvocationV1.invoke(
                  LiveOperation.PLAN_PRODUCT_INDEX_DEFINITIONS,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "product-index-definitions"));

  private final Delivery delivery;

  StarsectorProductIndexDefinitionProjectionV1(Delivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
  }

  /** {@inheritDoc} */
  @Override
  public SxbProductIndexDefinitionPlannerReplacementBodyV1T replacementBody(
      List<CompanyLifecycleStateV1> companies, ProductIndexDefinitionPolicyV1 policy) {
    SxbOp090PlanProductIndexDefinitionsRequestV1T request = encodeRequest(companies, policy);
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(delivery.invoke(request), "product index definition response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("product index definition native call failed", failure);
    }
    return parseResponse(response);
  }

  static SxbOp090PlanProductIndexDefinitionsRequestV1T encodeRequest(
      List<CompanyLifecycleStateV1> companies, ProductIndexDefinitionPolicyV1 policy) {
    Objects.requireNonNull(companies, "companies");
    Objects.requireNonNull(policy, "policy");
    SxbProductIndexDefinitionPlannerPolicyRequestV1T policyWire =
        new SxbProductIndexDefinitionPlannerPolicyRequestV1T();
    policyWire.setCompositeEnabled(policy.compositeEnabled());
    policyWire.setIndustryEnabled(policy.industryEnabled());
    policyWire.setFactionReadOnlyEnabled(policy.factionReadOnlyEnabled());
    policyWire.setMinimumGroupComponents(policy.minimumGroupComponents());
    policyWire.setMaximumIndustryIndices(policy.maximumIndustryIndices());
    policyWire.setMaximumFactionIndices(policy.maximumFactionIndices());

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

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("product index " + label + " is invalid");
    }
    return value;
  }
}
