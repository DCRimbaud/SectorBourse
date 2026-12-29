function value = sxb_train_internal_validate_horizon(value)
%TRAINING_VALIDATE_HORIZON 校验预测周期并统一返回 double 标量。
%
% 训练、校准、档位比较和叠加图共用同一口径：预测周期必须是 1..365 之间的有限整数。
% 这样可以阻止 char、逻辑值、空数组、NaN、Inf 或小数被隐式转换后进入折划分，
% 避免不同入口对同一输入产生不同解释。

if ~isnumeric(value) || ~isscalar(value) || ~isfinite(value) ...
        || value ~= floor(value) || value < 1 || value > 365
    error('SectorBourse:Training:InvalidHorizon', ...
        'horizonDays 必须是 1..365 之间的有限整数');
end
value = double(value);
end
