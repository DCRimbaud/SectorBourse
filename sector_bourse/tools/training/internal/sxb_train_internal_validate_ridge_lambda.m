function value = sxb_train_internal_validate_ridge_lambda(value)
%TRAINING_VALIDATE_RIDGE_LAMBDA 校验岭回归正则系数。
%
% 允许 0 表示无正则最小二乘；拒绝负数、NaN、Inf 和非数值类型，避免把无效配置
% 悄悄传入正规方程或最小二乘求解器。

if ~isnumeric(value) || ~isscalar(value) || ~isfinite(value) || value < 0
    error('SectorBourse:Training:InvalidLambda', ...
        'ridgeLambda 必须是有限非负数');
end
value = double(value);
end
