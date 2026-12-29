function metrics = sxb_train_internal_regression_metrics(actual, predicted)
%TRAINING_REGRESSION_METRICS 计算回归预测与方向预测共用的样本外指标。
%
% actual     真实未来收益（PPM）
% predicted  模型预测未来收益（PPM）
%
% 返回 struct：
%   count, maePpm, rmsePpm
%   positiveRate, negativeRate, zeroRate
%   directionalAccuracy
%   balancedDirectionalAccuracy
%   correlation
%
% balancedDirectionalAccuracy 分别计算上涨样本预测正确的比例和下跌样本预测正确
% 的比例，再取平均，避免样本大多上涨时普通方向准确率虚高。
if ~isnumeric(actual) || ~isnumeric(predicted)
    error('SectorBourse:Training:InvalidInput', ...
        'actual 与 predicted 必须是数值向量');
end
actual = double(actual(:));
predicted = double(predicted(:));
if isempty(actual) || numel(actual) ~= numel(predicted)
    error('SectorBourse:Training:MetricLengthMismatch', ...
        'actual 与 predicted 必须是非空且长度一致');
end
if ~isreal(actual) || ~isreal(predicted) ...
        || any(~isfinite(actual)) || any(~isfinite(predicted))
    error('SectorBourse:Training:InvalidInput', ...
        'actual 与 predicted 不能包含复数、NaN 或 Inf');
end
errors = predicted - actual;
metrics = struct();
metrics.count = numel(actual);
metrics.maePpm = mean(abs(errors));
metrics.rmsePpm = sqrt(mean(errors .^ 2));
metrics.positiveRate = mean(actual > 0);
metrics.negativeRate = mean(actual < 0);
metrics.zeroRate = mean(actual == 0);

nonzero = actual ~= 0;
if any(nonzero)
    metrics.directionalAccuracy = ...
        mean(sign(predicted(nonzero)) == sign(actual(nonzero)));
else
    metrics.directionalAccuracy = NaN;
end

positive = actual > 0;
negative = actual < 0;
sensitivity = NaN;
specificity = NaN;
if any(positive)
    sensitivity = mean(predicted(positive) > 0);
end
if any(negative)
    specificity = mean(predicted(negative) < 0);
end
if isfinite(sensitivity) && isfinite(specificity)
    metrics.balancedDirectionalAccuracy = (sensitivity + specificity) / 2;
else
    metrics.balancedDirectionalAccuracy = NaN;
end

if numel(actual) > 1 && std(actual) > 0 && std(predicted) > 0
    correlation = corrcoef(actual, predicted);
    metrics.correlation = correlation(1, 2);
else
    metrics.correlation = NaN;
end
end
