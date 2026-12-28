function result = calibrate_underlying_model(csvPath, outputDir, ridgeLambda, varargin)
%CALIBRATE_UNDERLYING_MODEL 离线校准价格响应机制参数。
%
% 输入：
%   csvPath      导出的训练 CSV，包含流量压力、散户/机构流、流动性压力、
%                closingCleanMarkRaw、事件字段及 future_return_ppm_* 标签列
%   outputDir    校准结果目录
%   ridgeLambda  岭回归正则系数；越大系数越保守
%   varargin     传给 walk_forward_folds 的时间切分选项（如 MaxTrainDays）
%
% 输出：
%   coefficient-summary.csv  各周期的压力/参与者/流动性系数和样本外指标
%   impulse-response.csv     事件发生后第 0..60 天的平均累计价格响应
%   calibration.json         JSON 摘要
%
% 边界：结果只是离线建议参数，不会写回 Rust、Java、Mod 设置或存档。

%% 1. 参数与输入校验
if nargin < 2
    outputDir = fullfile(fileparts(csvPath), 'underlying-calibration');
end
if nargin < 3
    ridgeLambda = 100;
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('ridgeLambda 必须是有限非负数');
end

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
required = [ ...
    "generationId", "instrumentId", "dayId", "closingCleanMarkRaw", ...
    "eventPressureBps", "eventCount", "retailFlowPpm", ...
    "institutionFlowPpm", "flowPressureBps", "liquidityStressPpm"];
require_columns(tableData, required);

%% 2. 逐预测周期拟合价格响应系数
features = normalized_features(tableData);
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
rows = {};
for horizon = horizons
    targetColumn = sprintf('future_return_ppm_%d', horizon);
    if ~ismember(targetColumn, string(tableData.Properties.VariableNames))
        continue;
    end
    target = training_numeric_column(tableData, targetColumn);
    % 每个预测周期单独切折并拟合，短周期与长周期系数不能混在一起解释。
    [row, coefficients] = fit_horizon( ...
        tableData, horizon, target, features, ridgeLambda, varargin);
    if ~isempty(row)
        rows(end + 1, :) = row; %#ok<AGROW>
        fprintf('horizon=%d pressureBeta=%.4f rmse=%.2f\n', ...
            horizon, coefficients(1), row{13});
    end
end
if isempty(rows)
    error('没有任何预测周期产生有效校准结果');
end
summary = cell2table(rows, 'VariableNames', coefficient_columns());

%% 3. 统计事件脉冲响应
[impulse, halfLifeDays, halfLifeCensored, peakDay, peakResponse] = ...
    impulse_response(tableData);

%% 4. 写出结果文件
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
writetable(summary, fullfile(outputDir, 'coefficient-summary.csv'));
writetable(impulse, fullfile(outputDir, 'impulse-response.csv'));

result = struct();
result.csvPath = char(csvPath);
result.ridgeLambda = ridgeLambda;
result.halfLifeDays = halfLifeDays;
result.halfLifeCensored = halfLifeCensored;
result.peakDay = peakDay;
result.peakDirectionalResponsePpm = peakResponse;
result.coefficients = summary;
write_calibration_json(outputDir, result);

fprintf('UNDERLYING_CALIBRATION=PASS rows=%d halfLife=%.2f censored=%d output=%s\n', ...
    height(summary), halfLifeDays, halfLifeCensored, outputDir);
end

function values = normalized_features(tableData)
%NORMALIZED_FEATURES 将原始单位转换成无量纲比例，便于比较系数。
values = struct();
values.pressureBps = ...
    training_numeric_column(tableData, 'flowPressureBps') / 10000;
values.retailFraction = ...
    training_numeric_column(tableData, 'retailFlowPpm') / 1000000;
values.institutionFraction = ...
    training_numeric_column(tableData, 'institutionFlowPpm') / 1000000;
values.liquidityFraction = ...
    training_numeric_column(tableData, 'liquidityStressPpm') / 1000000;
values.pressureLiquidity = values.pressureBps .* values.liquidityFraction;
values.matrix = [ ...
    values.pressureBps, values.retailFraction, ...
    values.institutionFraction, values.liquidityFraction, ...
    values.pressureLiquidity];
values.names = [ ...
    "pressurePpmPerBp", "retailPpmPerFlowFraction", ...
    "institutionPpmPerFlowFraction", "liquidityPpmPerFraction", ...
    "pressureLiquidityInteraction"];
end

function [row, rawCoefficients] = fit_horizon( ...
        tableData, horizon, target, features, lambda, splitOptions)
%FIT_HORIZON 对单个预测周期生成滚动时间折并拟合岭回归。
dayId = training_numeric_column(tableData, 'dayId');
generation = string(tableData.generationId);
valid = isfinite(target) & isfinite(dayId) ...
    & all(isfinite(features.matrix), 2) & strlength(generation) > 0;
if nnz(valid) < 20
    row = {};
    rawCoefficients = [];
    return;
end
target = target(valid);
dayId = dayId(valid);
generation = generation(valid);
matrix = features.matrix(valid, :);

try
    folds = walk_forward_folds(generation, dayId, horizon, splitOptions{:});
catch failure
    if strcmp(failure.identifier, 'SectorBourse:Training:NoFolds')
        row = {};
        rawCoefficients = [];
        return;
    end
    rethrow(failure);
end

trainRows = 0;
validationRows = 0;
testRows = 0;
testActual = [];
testPrediction = [];
foldCoefficients = zeros(numel(folds), size(matrix, 2));
for foldIndex = 1:numel(folds)
    fold = folds(foldIndex);
    [trainMask, validationMask, testMask] = ...
        fold_masks(generation, dayId, fold);
    if nnz(trainMask) < 10 || nnz(validationMask) < 1 || nnz(testMask) < 1
        row = {};
        rawCoefficients = [];
        return;
    end

    % 标准化参数只来自训练集，防止验证/测试分布泄漏进拟合。
    [scaled, ~, scale] = training_standardize(matrix, trainMask);
    [beta, intercept] = training_ridge_fit( ...
        scaled(trainMask, :), target(trainMask), lambda);
    % beta 作用在标准化输入上；乘回尺度前除以 scale 才能得到原始单位系数。
    foldCoefficients(foldIndex, :) = beta(:)' ./ scale;
    foldPrediction = intercept + scaled(testMask, :) * beta;
    testActual = [testActual; target(testMask)]; %#ok<AGROW>
    testPrediction = [testPrediction; foldPrediction]; %#ok<AGROW>
    trainRows = trainRows + nnz(trainMask);
    validationRows = validationRows + nnz(validationMask);
    testRows = testRows + nnz(testMask);
end

rawCoefficients = mean(foldCoefficients, 1);
metrics = training_regression_metrics(testActual, testPrediction);
row = { ...
    horizon, numel(folds), folds(1).purgeDays, folds(1).embargoDays, ...
    trainRows, validationRows, testRows, ...
    rawCoefficients(1), rawCoefficients(2), rawCoefficients(3), ...
    rawCoefficients(4), rawCoefficients(5), ...
    metrics.rmsePpm, metrics.correlation, metrics.balancedDirectionalAccuracy};
end

function [trainMask, validationMask, testMask] = ...
        fold_masks(generation, dayId, fold)
%FOLD_MASKS 按序列 ID 和 dayId 定位当前折三个互不重叠的时间段。
generationMask = generation == fold.generation;
trainMask = generationMask ...
    & dayId >= fold.trainStart & dayId <= fold.trainEnd;
validationMask = generationMask ...
    & dayId >= fold.validationStart & dayId <= fold.validationEnd;
testMask = generationMask ...
    & dayId >= fold.testStart & dayId <= fold.testEnd;
end

function [impulse, halfLifeDays, halfLifeCensored, peakDay, peakResponse] = ...
        impulse_response(tableData)
%IMPULSE_RESPONSE 统计事件发生后 0..60 天的方向化累计价格响应。
generation = string(tableData.generationId);
instrument = string(tableData.instrumentId);
dayId = training_numeric_column(tableData, 'dayId');
mark = training_numeric_column(tableData, 'closingCleanMarkRaw');
eventPressure = training_numeric_column(tableData, 'eventPressureBps');
eventCount = training_numeric_column(tableData, 'eventCount');

% 先按“序列 + 股票”建立 dayId -> 收盘标记价 的映射，按日跳转查询。
series = containers.Map('KeyType', 'char', 'ValueType', 'any');
for index = 1:height(tableData)
    key = char(generation(index) + "|" + instrument(index));
    if ~isKey(series, key)
        series(key) = containers.Map( ...
            'KeyType', 'double', 'ValueType', 'double');
    end
    seriesMap = series(key);
    seriesMap(dayId(index)) = mark(index);
end

maxOffset = 60;
byOffset = cell(maxOffset + 1, 1);
for offset = 0:maxOffset
    byOffset{offset + 1} = [];
end
for index = 1:height(tableData)
    if eventCount(index) <= 0 || eventPressure(index) == 0 || mark(index) <= 0
        continue;
    end
    seriesMap = series(char(generation(index) + "|" + instrument(index)));
    % 事件方向决定响应正负号：正向压力看涨，负向压力看跌。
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

rows = {};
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
    impulse = table();
    halfLifeDays = NaN;
    halfLifeCensored = true;
    peakDay = NaN;
    peakResponse = NaN;
    return;
end

impulse = cell2table(rows, 'VariableNames', ...
    {'offsetDays', 'count', 'meanDirectionalReturnPpm', ...
     'medianDirectionalReturnPpm', 'positiveRate'});
[peakResponse, peakIndex] = max(meanResponse);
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

function write_calibration_json(outputDir, result)
%WRITE_CALIBRATION_JSON 写出不包含大表的紧凑 JSON 摘要。
fid = fopen(fullfile(outputDir, 'calibration.json'), 'w');
if fid < 0
    error('无法写入 calibration.json');
end
cleanup = onCleanup(@() fclose(fid)); %#ok<NASGU>
fprintf(fid, '%s\n', jsonencode(rmfield(result, 'coefficients')));
end

function require_columns(tableData, required)
%REQUIRE_COLUMNS 检查校准所需字段是否齐全。
available = string(tableData.Properties.VariableNames);
for index = 1:numel(required)
    if ~ismember(required(index), available)
        error('缺少必需列 %s', required(index));
    end
end
end

function columns = coefficient_columns()
%COEFFICIENT_COLUMNS 定义 coefficient-summary.csv 的固定列顺序。
columns = { ...
    'horizonDays', 'foldCount', 'purgeDays', 'embargoDays', ...
    'trainRows', 'validationRows', 'testRows', ...
    'pressurePpmPerBp', 'retailPpmPerFlowFraction', ...
    'institutionPpmPerFlowFraction', 'liquidityPpmPerFraction', ...
    'pressureLiquidityInteraction', 'testRmsePpm', 'testCorrelation', ...
    'testBalancedDirectionalAccuracy'};
end
