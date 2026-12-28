function result = analyze_long_horizon(csvPath, horizonDays, outputDir, ridgeLambda, varargin)
%ANALYZE_LONG_HORIZON 使用导出的训练 CSV 做离线岭回归与事件响应分析。
%
% 流程：
%   1. 读取 CSV 并筛选当前可用的数值特征；
%   2. 丢弃特征或目标缺失的行，不能把缺失值当成 0；
%   3. 用 walk_forward_folds 按时间切成互不泄漏的训练/验证/测试折；
%   4. 每折只用训练集标准化并拟合岭回归；
%   5. 汇总样本外指标并写出 CSV/JSON 证据。
%
% 可选参数通过 varargin 传给 walk_forward_folds，例如：
%   'InitialTrainDays', 180, 'ValidationDays', 30, 'TestDays', 30,
%   'StepDays', 30, 'PurgeDays', horizonDays, 'EmbargoDays', 2,
%   'MaxTrainDays', 366
%
% 边界：只做离线分析，不修改游戏存档、Rust 状态或 Mod 设置；
%       不依赖 Statistics and Machine Learning Toolbox。

%% 1. 输入参数校验
if nargin < 2
    error('csvPath 和 horizonDays 为必填参数');
end
if nargin < 3 || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), sprintf('analysis-%d', horizonDays));
end
if nargin < 4
    ridgeLambda = 10;
end
if ~isscalar(horizonDays) || horizonDays <= 0 || horizonDays > 365
    error('horizonDays 必须在 1..365 之间');
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('ridgeLambda 必须是有限非负数');
end

%% 2. 读取数据并准备特征
tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
targetColumn = sprintf('future_return_ppm_%d', horizonDays);
require_columns(tableData, {targetColumn, 'dayId', 'generationId'});
featureNames = select_existing_columns(tableData, training_feature_columns().all);
dataset = prepare_dataset(tableData, targetColumn, featureNames);

%% 3. 生成时间切分并逐折训练
% 所有标准化参数、回归系数都只在当前折 trainMask 内拟合。
folds = walk_forward_folds( ...
    dataset.generation, dataset.dayId, horizonDays, varargin{:});
evaluation = evaluate_folds(dataset, folds, horizonDays, ridgeLambda);

%% 4. 汇总结果与事件响应
eventTable = event_response_table(tableData, horizonDays);
result = build_result( ...
    csvPath, horizonDays, ridgeLambda, dataset, folds, evaluation, eventTable);

write_outputs(outputDir, horizonDays, result);
print_summary(horizonDays, result, outputDir);
end

function dataset = prepare_dataset(tableData, targetColumn, featureNames)
%PREPARE_DATASET 提取特征矩阵并过滤缺失样本。
dayId = training_numeric_column(tableData, 'dayId');
target = training_numeric_column(tableData, targetColumn);
generation = string(tableData.generationId);
featureMatrix = zeros(height(tableData), numel(featureNames));
for index = 1:numel(featureNames)
    featureMatrix(:, index) = ...
        training_numeric_column(tableData, featureNames(index));
end

% 标签为空表示未来不足 horizonDays 天；特征缺失表示当前样本不可用。
valid = isfinite(dayId) & isfinite(target) ...
    & all(isfinite(featureMatrix), 2) & strlength(generation) > 0;
dayId = dayId(valid);
target = target(valid);
generation = generation(valid);
featureMatrix = featureMatrix(valid, :);
if height(featureMatrix) < 20
    error('过滤缺失后至少需要 20 个完整观测样本');
end

dataset = struct( ...
    'dayId', dayId, ...
    'target', target, ...
    'generation', generation, ...
    'featureMatrix', featureMatrix, ...
    'featureNames', featureNames);
end

function evaluation = evaluate_folds(dataset, folds, horizonDays, ridgeLambda)
%EVALUATE_FOLDS 对每个时间折执行标准化、岭回归和样本外预测。
validationActual = [];
validationPrediction = [];
testActual = [];
testPrediction = [];
testMeanPrediction = [];
testZeroPrediction = [];
coefficientRows = {};
foldMetricRows = {};
trainRows = 0;
validationRows = 0;
testRows = 0;

for foldIndex = 1:numel(folds)
    fold = folds(foldIndex);
    [trainMask, validationMask, testMask] = fold_masks(dataset, fold);
    if nnz(trainMask) < 10 || nnz(validationMask) < 1 || nnz(testMask) < 1
        error('折 %d 的训练/验证/测试样本不足', fold.foldIndex);
    end

    % 标准化参数只来自训练集，然后原样应用到验证和测试样本。
    [scaledFeatures, ~, ~] = ...
        training_standardize(dataset.featureMatrix, trainMask);
    [coefficients, intercept] = training_ridge_fit( ...
        scaledFeatures(trainMask, :), dataset.target(trainMask), ridgeLambda);

    validationPredictionFold = ...
        intercept + scaledFeatures(validationMask, :) * coefficients;
    testPredictionFold = ...
        intercept + scaledFeatures(testMask, :) * coefficients;
    trainMean = mean(dataset.target(trainMask));
    testMeanFold = repmat(trainMean, nnz(testMask), 1);

    validationActual = [validationActual; dataset.target(validationMask)]; %#ok<AGROW>
    validationPrediction = [validationPrediction; validationPredictionFold]; %#ok<AGROW>
    testActual = [testActual; dataset.target(testMask)]; %#ok<AGROW>
    testPrediction = [testPrediction; testPredictionFold]; %#ok<AGROW>
    testMeanPrediction = [testMeanPrediction; testMeanFold]; %#ok<AGROW>
    testZeroPrediction = [testZeroPrediction; zeros(nnz(testMask), 1)]; %#ok<AGROW>
    trainRows = trainRows + nnz(trainMask);
    validationRows = validationRows + nnz(validationMask);
    testRows = testRows + nnz(testMask);

    for featureIndex = 1:numel(dataset.featureNames)
        coefficientRows(end + 1, :) = { ... %#ok<AGROW>
            fold.foldIndex, dataset.featureNames(featureIndex), ...
            coefficients(featureIndex)};
    end
    validationMetrics = training_regression_metrics( ...
        dataset.target(validationMask), validationPredictionFold);
    testMetrics = training_regression_metrics( ...
        dataset.target(testMask), testPredictionFold);
    foldMetricRows(end + 1, :) = { ... %#ok<AGROW>
        fold.foldIndex, string(fold.generation), ...
        nnz(trainMask), nnz(validationMask), nnz(testMask), ...
        fold.trainStart, fold.trainEnd, ...
        fold.validationStart, fold.validationEnd, ...
        fold.testStart, fold.testEnd, ...
        validationMetrics.rmsePpm, testMetrics.rmsePpm, ...
        testMetrics.balancedDirectionalAccuracy};
end

evaluation = struct();
evaluation.trainRows = trainRows;
evaluation.validationRows = validationRows;
evaluation.testRows = testRows;
evaluation.validation = training_regression_metrics( ...
    validationActual, validationPrediction);
evaluation.test = training_regression_metrics( ...
    testActual, testPrediction);
evaluation.testTrainMeanBaseline = training_regression_metrics( ...
    testActual, testMeanPrediction);
evaluation.testZeroBaseline = training_regression_metrics( ...
    testActual, testZeroPrediction);
evaluation.coefficients = cell2table(coefficientRows, 'VariableNames', ...
    {'foldIndex', 'feature', 'standardizedCoefficient'});
evaluation.foldMetrics = cell2table(foldMetricRows, 'VariableNames', ...
    {'foldIndex', 'generation', 'trainRows', 'validationRows', 'testRows', ...
     'trainStart', 'trainEnd', 'validationStart', 'validationEnd', ...
     'testStart', 'testEnd', 'validationRmsePpm', 'testRmsePpm', ...
     'testBalancedDirectionalAccuracy'});
end

function [trainMask, validationMask, testMask] = fold_masks(dataset, fold)
%FOLD_MASKS 按序列 ID 和 dayId 唯一定位当前折的三个时间段。
generationMask = dataset.generation == fold.generation;
trainMask = generationMask ...
    & dataset.dayId >= fold.trainStart & dataset.dayId <= fold.trainEnd;
validationMask = generationMask ...
    & dataset.dayId >= fold.validationStart & dataset.dayId <= fold.validationEnd;
testMask = generationMask ...
    & dataset.dayId >= fold.testStart & dataset.dayId <= fold.testEnd;
end

function result = build_result( ...
        csvPath, horizonDays, ridgeLambda, dataset, folds, evaluation, eventTable)
%BUILD_RESULT 整理对外返回的稳定结果结构。
result = struct();
result.csvPath = char(csvPath);
result.horizonDays = horizonDays;
result.ridgeLambda = ridgeLambda;
result.rowCount = height(dataset.featureMatrix);
result.foldCount = numel(folds);
result.purgeDays = folds(1).purgeDays;
result.embargoDays = folds(1).embargoDays;
result.trainRows = evaluation.trainRows;
result.validationRows = evaluation.validationRows;
result.testRows = evaluation.testRows;
result.folds = folds;
result.config = struct( ...
    'horizonDays', folds(1).horizonDays, ...
    'purgeDays', folds(1).purgeDays, ...
    'embargoDays', folds(1).embargoDays, ...
    'maxTrainDays', folds(1).maxTrainDays);
result.features = dataset.featureNames;
result.validation = evaluation.validation;
result.test = evaluation.test;
result.testTrainMeanBaseline = evaluation.testTrainMeanBaseline;
result.testZeroBaseline = evaluation.testZeroBaseline;
result.testImprovement = improvement_summary( ...
    evaluation.testTrainMeanBaseline, evaluation.test);
result.coefficients = evaluation.coefficients;
result.foldMetrics = evaluation.foldMetrics;
result.eventResponse = eventTable;
end

function improvement = improvement_summary(baseline, candidate)
%IMPROVEMENT_SUMMARY 计算候选模型相对训练均值基线的正向改进量。
improvement = struct();
improvement.rmsePpm = baseline.rmsePpm - candidate.rmsePpm;
improvement.maePpm = baseline.maePpm - candidate.maePpm;
improvement.directionalAccuracy = ...
    candidate.directionalAccuracy - baseline.directionalAccuracy;
improvement.balancedDirectionalAccuracy = ...
    candidate.balancedDirectionalAccuracy - baseline.balancedDirectionalAccuracy;
improvement.correlation = candidate.correlation;
end

function write_outputs(outputDir, horizonDays, result)
%WRITE_OUTPUTS 写出系数、折指标、事件响应和 JSON 摘要。
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
writetable(result.coefficients, ...
    fullfile(outputDir, sprintf('coefficients-%d.csv', horizonDays)));
writetable(result.foldMetrics, ...
    fullfile(outputDir, sprintf('fold-metrics-%d.csv', horizonDays)));
writetable(struct2table(result.folds), ...
    fullfile(outputDir, sprintf('fold-boundaries-%d.csv', horizonDays)));
writetable(result.eventResponse, ...
    fullfile(outputDir, sprintf('event-response-%d.csv', horizonDays)));

metricsFile = fullfile(outputDir, sprintf('metrics-%d.json', horizonDays));
fid = fopen(metricsFile, 'w');
if fid < 0
    error('无法写入 %s', metricsFile);
end
cleanup = onCleanup(@() fclose(fid)); %#ok<NASGU>
payload = rmfield(result, {'coefficients', 'foldMetrics', 'eventResponse'});
fprintf(fid, '%s\n', jsonencode(payload));
end

function print_summary(horizonDays, result, outputDir)
%PRINT_SUMMARY 在 MATLAB 命令行输出一行关键结果，便于批量实验查看。
fprintf('horizon=%d rows=%d folds=%d train=%d validation=%d test=%d\n', ...
    horizonDays, result.rowCount, result.foldCount, ...
    result.trainRows, result.validationRows, result.testRows);
fprintf('test RMSE=%.4f ppm direction=%.4f\n', ...
    result.test.rmsePpm, result.test.directionalAccuracy);
fprintf('output=%s\n', outputDir);
end

function names = select_existing_columns(tableData, candidates)
%SELECT_EXISTING_COLUMNS 返回 CSV 中实际存在且顺序稳定的特征列。
available = string(tableData.Properties.VariableNames);
names = strings(1, 0);
for index = 1:numel(candidates)
    candidate = string(candidates(index));
    if ismember(candidate, available)
        names(end + 1) = candidate; %#ok<AGROW>
    end
end
if isempty(names)
    error('CSV 中没有任何受支持的特征列');
end
end

function require_columns(tableData, required)
%REQUIRE_COLUMNS 检查主流程必须存在的列。
available = string(tableData.Properties.VariableNames);
for index = 1:numel(required)
    if ~ismember(string(required{index}), available)
        error('CSV 缺少必需列 %s', required{index});
    end
end
end

function result = event_response_table(tableData, selectedHorizon)
%EVENT_RESPONSE_TABLE 按当日压力方向分组，比较未来收益与同期市场异常收益。
available = string(tableData.Properties.VariableNames);
if ismember("signalEffectivePressureSum", available)
    pressure = training_numeric_column(tableData, 'signalEffectivePressureSum');
elseif ismember("eventPressureBps", available)
    pressure = training_numeric_column(tableData, 'eventPressureBps');
elseif ismember("flowPressureBps", available)
    pressure = training_numeric_column(tableData, 'flowPressureBps');
else
    result = table();
    return;
end

dayId = training_numeric_column(tableData, 'dayId');
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
rows = {};
for horizonIndex = 1:numel(horizons)
    horizon = horizons(horizonIndex);
    column = sprintf('future_return_ppm_%d', horizon);
    if ~ismember(column, available)
        continue;
    end
    returns = training_numeric_column(tableData, column);
    validReturns = isfinite(returns) & isfinite(dayId);
    abnormalReturns = returns;
    if any(validReturns)
        % 减去同一交易日的横截面均值，去掉大盘共同涨跌，保留相对异常收益。
        [uniqueDays, ~, dayIndex] = unique(dayId(validReturns));
        dayMeans = accumarray(dayIndex, returns(validReturns), ...
            [numel(uniqueDays), 1], @mean, NaN);
        abnormalReturns(validReturns) = ...
            returns(validReturns) - dayMeans(dayIndex);
    end
    labels = repmat("zero", height(tableData), 1);
    labels(pressure > 0) = "positive";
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

if isempty(rows)
    result = table();
else
    result = cell2table(rows, 'VariableNames', ...
        {'pressureBucket', 'horizonDays', 'count', ...
         'meanReturnPpm', 'medianReturnPpm', ...
         'meanAbnormalReturnPpm', 'medianAbnormalReturnPpm'});
end
fprintf('analyzed event response for selected horizon %d\n', selectedHorizon);
end
