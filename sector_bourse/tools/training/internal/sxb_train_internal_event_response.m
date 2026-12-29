function result = sxb_train_internal_event_response(tableData, selectedHorizon)
%TRAINING_EVENT_RESPONSE 按压力方向和未来周期比较原始/横截面异常收益。
%
% 输入：
%   tableData     带 generationId/dayId、至少一个压力字段和 future_return_ppm_* 的 table
%   selectedHorizon 当前主分析周期；仅用于日志提示，结果表始终覆盖所有可用周期
%
% 压力字段回退顺序：
%   signalEffectivePressureSum -> eventPressureBps -> flowPressureBps
%   依次支持新版录制导出、旧事件回放和更早流量回放；所有字段都缺失时返回空表。
%
% 关键统计口径：
%   - 异常收益 = 原始未来收益 - 同一 (generationId, dayId) 横截面均值；
%     因此不同战役/不同 branch generation 的同一天不会串成同一个“市场均值”；
%   - 压力缺失（NaN/Inf）保持 missing 标签，不落入 positive/zero/negative 任一分桶，
%     避免缺失压力被误当成零压力；
%   - 每个桶只统计有限未来收益，均值和中位数都从同一批有效样本计算。

if nargin < 2
    selectedHorizon = NaN;
end
columnNames = { ...
    'pressureBucket', 'horizonDays', 'count', ...
    'meanReturnPpm', 'medianReturnPpm', ...
    'meanAbnormalReturnPpm', 'medianAbnormalReturnPpm'};
available = string(tableData.Properties.VariableNames);
if ismember("signalEffectivePressureSum", available)
    pressure = sxb_train_internal_numeric_column(tableData, 'signalEffectivePressureSum');
elseif ismember("eventPressureBps", available)
    pressure = sxb_train_internal_numeric_column(tableData, 'eventPressureBps');
elseif ismember("flowPressureBps", available)
    pressure = sxb_train_internal_numeric_column(tableData, 'flowPressureBps');
else
    result = cell2table(cell(0, numel(columnNames)), ...
        'VariableNames', columnNames);
    return;
end

sxb_train_internal_require_columns(tableData, {'generationId', 'dayId'});
generation = string(tableData.generationId);
generation = generation(:);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
rows = cell(0, numel(columnNames));
for horizonIndex = 1:numel(horizons)
    horizon = horizons(horizonIndex);
    column = sprintf('future_return_ppm_%d', horizon);
    if ~ismember(column, available)
        continue;
    end
    returns = sxb_train_internal_numeric_column(tableData, column);
    % 压力缺失的行不参与该周期的事件样本，也不能进入同日横截面均值污染其他事件行。
    validReturns = isfinite(returns) & isfinite(pressure) & isfinite(dayId) ...
        & ~ismissing(generation) & strlength(generation) > 0;
    abnormalReturns = nan(size(returns));
    if any(validReturns)
        keys = generation(validReturns) + "|" + string(dayId(validReturns));
        [~, ~, groupIndex] = unique(keys, 'stable');
        groupCount = max(groupIndex);
        groupMeans = accumarray(groupIndex, returns(validReturns), ...
            [groupCount, 1], @mean, NaN);
        abnormalReturns(validReturns) = ...
            returns(validReturns) - groupMeans(groupIndex);
    end

    labels = strings(height(tableData), 1);
    labels(:) = "missing";
    labels(pressure > 0) = "positive";
    labels(pressure == 0) = "zero";
    labels(pressure < 0) = "negative";
    buckets = ["positive", "zero", "negative"];
    for bucketIndex = 1:numel(buckets)
        selected = labels == buckets(bucketIndex) & isfinite(returns);
        if ~any(selected)
            continue;
        end
        rows(end + 1, :) = { ... %#ok<AGROW>
            buckets(bucketIndex), horizon, nnz(selected), ...
            mean(returns(selected)), median(returns(selected)), ...
            mean(abnormalReturns(selected)), median(abnormalReturns(selected))};
    end
end
result = cell2table(rows, 'VariableNames', columnNames);
if isfinite(selectedHorizon)
    fprintf('已分析事件响应：当前周期 %d 日\n', selectedHorizon);
end
end
