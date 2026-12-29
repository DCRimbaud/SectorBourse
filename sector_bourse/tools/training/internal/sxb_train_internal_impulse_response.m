function [impulse, halfLifeDays, halfLifeCensored, peakDay, peakResponse] = ...
        sxb_train_internal_impulse_response(tableData)
%TRAINING_IMPULSE_RESPONSE 统计事件发生后 0..60 天的方向化累计价格响应。
%
% 输入 tableData 所需列：
%   generationId、instrumentId、dayId、closingCleanMarkRaw、
%   eventPressureBps、eventCount
%
% 输出：
%   impulse            每个 offsetDays 的 count、均值/中位数、正响应比例
%   halfLifeDays       峰值后首次回落到峰值 50% 的 offset 距离；未回落为 NaN
%   halfLifeCensored   60 天观察窗内未观察到半衰期时为 true
%   peakDay/peakResponse 方向化平均响应的峰值日与峰值
%
% 算法与失败语义：
%   1. 每个 generation+instrument 建独立 dayId -> closingCleanMarkRaw 映射；
%      同一序列同日出现不同价格说明同一 CSV 混入了冲突分支，立即失败；相同值去重。
%   2. 事件日锚定 anchorDay，基线固定为 anchorDay-1；方向取 eventPressureBps 符号，
%      因而正压力事件与负压力事件都转换为“方向一致的响应”。
%   3. offset=0..60 逐日查表；遇到第一个缺口立即停止该事件，绝不跨缺口连接价格。
%   4. 所有统计只使用非有限噪声过滤后的有效事件；无事件时返回空表和 NaN 峰值，
%      上层可据此明确报告没有可校准脉冲样本。

required = ["generationId", "instrumentId", "dayId", ...
    "closingCleanMarkRaw", "eventPressureBps", "eventCount"];
sxb_train_internal_require_columns(tableData, required);
generation = string(tableData.generationId);
instrument = string(tableData.instrumentId);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
mark = sxb_train_internal_numeric_column(tableData, 'closingCleanMarkRaw');
eventPressure = sxb_train_internal_numeric_column(tableData, 'eventPressureBps');
eventCount = sxb_train_internal_numeric_column(tableData, 'eventCount');

series = containers.Map('KeyType', 'char', 'ValueType', 'any');
for index = 1:height(tableData)
    if ismissing(generation(index)) || strlength(generation(index)) == 0 ...
            || ismissing(instrument(index)) || strlength(instrument(index)) == 0 ...
            || ~isfinite(dayId(index)) || dayId(index) < 0 ...
            || dayId(index) ~= floor(dayId(index))
        continue;
    end
    if ~isfinite(mark(index)) || mark(index) <= 0
        error('SectorBourse:Training:InvalidInput', ...
            'closingCleanMarkRaw 必须为有限正数（行 %d）', index);
    end
    seriesKey = char(generation(index) + "|" + instrument(index));
    if ~isKey(series, seriesKey)
        series(seriesKey) = containers.Map( ...
            'KeyType', 'double', 'ValueType', 'double');
    end
    seriesMap = series(seriesKey);
    if isKey(seriesMap, dayId(index)) ...
            && seriesMap(dayId(index)) ~= mark(index)
        error('SectorBourse:Training:ConflictingSeries', ...
            '序列 %s 在 dayId=%d 存在冲突收盘价', seriesKey, dayId(index));
    end
    seriesMap(dayId(index)) = mark(index);
end

maxOffset = 60;
byOffset = cell(maxOffset + 1, 1);
for offset = 0:maxOffset
    byOffset{offset + 1} = zeros(0, 1);
end
for index = 1:height(tableData)
    if ~isfinite(eventCount(index)) || eventCount(index) <= 0 ...
            || ~isfinite(eventPressure(index)) ...
            || eventPressure(index) == 0
        continue;
    end
    seriesKey = char(generation(index) + "|" + instrument(index));
    if ~isKey(series, seriesKey)
        continue;
    end
    seriesMap = series(seriesKey);
    direction = sign(eventPressure(index));
    anchorDay = dayId(index);
    baselineDay = anchorDay - 1;
    if ~isKey(seriesMap, baselineDay)
        continue;
    end
    baselineMark = seriesMap(baselineDay);
    for offset = 0:maxOffset
        targetDay = anchorDay + offset;
        if ~isKey(seriesMap, targetDay)
            break;
        end
        cumulativePpm = ...
            1000000 * (seriesMap(targetDay) - baselineMark) / baselineMark;
        byOffset{offset + 1}(end + 1, 1) = ...
            direction * cumulativePpm; %#ok<AGROW>
    end
end

rows = cell(0, 5);
meanResponse = nan(maxOffset + 1, 1);
for offset = 0:maxOffset
    sample = byOffset{offset + 1};
    if isempty(sample)
        continue;
    end
    meanResponse(offset + 1) = mean(sample);
    rows(end + 1, :) = { ... %#ok<AGROW>
        offset, numel(sample), mean(sample), median(sample), mean(sample > 0)};
end
if isempty(rows)
    impulse = cell2table(cell(0, 5), 'VariableNames', ...
        {'offsetDays', 'count', 'meanDirectionalReturnPpm', ...
         'medianDirectionalReturnPpm', 'positiveRate'});
    halfLifeDays = NaN;
    halfLifeCensored = true;
    peakDay = NaN;
    peakResponse = NaN;
    return;
end

impulse = cell2table(rows, 'VariableNames', ...
    {'offsetDays', 'count', 'meanDirectionalReturnPpm', ...
     'medianDirectionalReturnPpm', 'positiveRate'});
[peakResponse, peakIndex] = max(meanResponse, [], 'omitnan');
if ~isfinite(peakResponse)
    halfLifeDays = NaN;
    halfLifeCensored = true;
    peakDay = NaN;
    peakResponse = NaN;
    return;
end
peakDay = peakIndex - 1;
halfLifeDays = NaN;
halfLifeCensored = true;
for offset = peakDay + 1:maxOffset
    if isfinite(meanResponse(offset + 1)) ...
            && meanResponse(offset + 1) <= peakResponse / 2
        halfLifeDays = offset - peakDay;
        halfLifeCensored = false;
        break;
    end
end
end
