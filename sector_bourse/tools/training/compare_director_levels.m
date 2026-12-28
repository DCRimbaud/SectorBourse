function resultTable = compare_director_levels(csvPath, outputDir, ridgeLambda, varargin)
%COMPARE_DIRECTOR_LEVELS 比较不同信息档位的预测效果及模型上限。
%
% 信息档位：
%   LEVEL_1  仅资金流压力与散户/机构流
%   LEVEL_2  增加关注度、流动性压力与事件
%   LEVEL_3  增加阵营流与成交/剩余流动性
%   LEVEL_4  增加开收盘标记价与最终买卖报价
%   LEVEL_5  使用当前导出数据中的全部通用特征
%   MODEL_CEILING 使用全部特征并叠加少量非线性交互
%
% 所有档位共享同一份 CSV、同一 generation/dayId 和同一组 walk-forward 折，
% 因此可直接比较增加信息量后的 RMSE、方向和相关性变化。
% 本函数只做离线比较，不修改游戏、存档或生产参数。

%% 1. 参数与数据读取
if nargin < 2
    outputDir = fullfile(fileparts(csvPath), 'director-levels');
end
if nargin < 3
    ridgeLambda = 100;
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda <= 0
    error('ridgeLambda 必须是有限正数');
end

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
levelFeatures = director_level_features(training_feature_columns());
maxHorizonByLevel = [60; 120; 180; 240; 365];

%% 2. 逐档位比较
rows = {};
for level = 1:5
    requested = levelFeatures{level};
    features = select_existing_columns(tableData, requested);
    for horizon = horizons
        if horizon > maxHorizonByLevel(level)
            continue;
        end
        row = fit_one_level( ...
            tableData, sprintf('LEVEL_%d', level), level, ...
            horizon, features, ridgeLambda, false, varargin);
        if ~isempty(row)
            rows(end + 1, :) = row; %#ok<AGROW>
        end
    end
end

%% 3. 模型上限比较
ceilingFeatures = select_existing_columns( ...
    tableData, training_feature_columns().all);
for horizon = horizons
    row = fit_one_level( ...
        tableData, 'MODEL_CEILING', 0, horizon, ...
        ceilingFeatures, ridgeLambda, true, varargin);
    if ~isempty(row)
        rows(end + 1, :) = row; %#ok<AGROW>
    end
end

if isempty(rows)
    error('没有任何档位产生比较结果');
end

%% 4. 写出比较表
resultTable = cell2table(rows, 'VariableNames', comparison_columns());
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
outputFile = fullfile(outputDir, 'director-level-comparison.csv');
writetable(resultTable, outputFile);
fprintf('DIRECTOR_LEVEL_COMPARISON=PASS rows=%d output=%s\n', ...
    height(resultTable), outputFile);
end

function featureSets = director_level_features(columns)
%DIRECTOR_LEVEL_FEATURES 构造逐级增加信息的特征集合。
flow = ["flowPressureBps", "retailFlowPpm", "institutionFlowPpm"];
attention = ["attentionPpm", "liquidityStressPpm", ...
    "eventCount", "eventPressureBps"];
factionLiquidity = ["factionFlowPpm", ...
    "dailyActivityVolumeUnits", "remainingSyntheticLiquidityUnits"];
prices = ["openingCleanMarkRaw", "closingCleanMarkRaw", ...
    "finalBidRaw", "finalAskRaw"];

featureSets = { ...
    flow, ...
    [flow, attention], ...
    [flow, attention, factionLiquidity], ...
    [flow, attention, factionLiquidity, prices], ...
    columns.all};
end

function row = fit_one_level(tableData, modelName, level, horizon, ...
        requestedFeatures, ridgeLambda, includeNonlinear, splitOptions)
%FIT_ONE_LEVEL 对指定档位和预测周期执行完整 walk-forward 拟合。
targetColumn = sprintf('future_return_ppm_%d', horizon);
if ~ismember(targetColumn, string(tableData.Properties.VariableNames))
    row = {};
    return;
end

featureNames = select_existing_columns(tableData, requestedFeatures);
target = training_numeric_column(tableData, targetColumn);
dayId = training_numeric_column(tableData, 'dayId');
generation = string(tableData.generationId);
features = zeros(height(tableData), numel(featureNames));
for index = 1:numel(featureNames)
    features(:, index) = ...
        training_numeric_column(tableData, featureNames(index));
end

valid = isfinite(target) & isfinite(dayId) ...
    & all(isfinite(features), 2) & strlength(generation) > 0;
if nnz(valid) < 20
    row = {};
    return;
end
target = target(valid);
dayId = dayId(valid);
generation = generation(valid);
features = features(valid, :);
if includeNonlinear
    features = [features, feature_interactions(features, featureNames)]; %#ok<AGROW>
end

try
    folds = walk_forward_folds(generation, dayId, horizon, splitOptions{:});
catch failure
    if strcmp(failure.identifier, 'SectorBourse:Training:NoFolds')
        row = {};
        return;
    end
    rethrow(failure);
end

trainRows = 0;
validationRows = 0;
testRows = 0;
testActual = [];
testPrediction = [];
meanPrediction = [];
for foldIndex = 1:numel(folds)
    fold = folds(foldIndex);
    [trainMask, validationMask, testMask] = ...
        fold_masks(generation, dayId, fold);
    if nnz(trainMask) < 10 || nnz(validationMask) < 1 || nnz(testMask) < 1
        row = {};
        return;
    end

    [scaled, ~, ~] = training_standardize(features, trainMask);
    [coefficients, intercept] = training_ridge_fit( ...
        scaled(trainMask, :), target(trainMask), ridgeLambda);
    foldPrediction = intercept + scaled(testMask, :) * coefficients;
    trainMean = mean(target(trainMask));
    testActual = [testActual; target(testMask)]; %#ok<AGROW>
    testPrediction = [testPrediction; foldPrediction]; %#ok<AGROW>
    meanPrediction = [meanPrediction; ...
        repmat(trainMean, nnz(testMask), 1)]; %#ok<AGROW>
    trainRows = trainRows + nnz(trainMask);
    validationRows = validationRows + nnz(validationMask);
    testRows = testRows + nnz(testMask);
end

if isempty(testActual)
    row = {};
    return;
end
metrics = training_regression_metrics(testActual, testPrediction);
meanBaseline = training_regression_metrics(testActual, meanPrediction);
row = { ...
    modelName, level, horizon, size(features, 2), numel(folds), ...
    folds(1).purgeDays, folds(1).embargoDays, ...
    trainRows, validationRows, testRows, ...
    metrics.maePpm, metrics.rmsePpm, metrics.correlation, ...
    metrics.directionalAccuracy, metrics.balancedDirectionalAccuracy, ...
    meanBaseline.rmsePpm, meanBaseline.rmsePpm - metrics.rmsePpm};
end

function [trainMask, validationMask, testMask] = ...
        fold_masks(generation, dayId, fold)
%FOLD_MASKS 返回当前折三个互不重叠时间段的行掩码。
generationMask = generation == fold.generation;
trainMask = generationMask ...
    & dayId >= fold.trainStart & dayId <= fold.trainEnd;
validationMask = generationMask ...
    & dayId >= fold.validationStart & dayId <= fold.validationEnd;
testMask = generationMask ...
    & dayId >= fold.testStart & dayId <= fold.testEnd;
end

function nonlinear = feature_interactions(features, names)
%FEATURE_INTERACTIONS 为模型上限增加少量有金融含义的非线性项。
pressureIndex = find(names == "flowPressureBps", 1);
attentionIndex = find(names == "attentionPpm", 1);
stressIndex = find(names == "liquidityStressPpm", 1);
if isempty(pressureIndex) && isempty(attentionIndex)
    nonlinear = zeros(size(features, 1), 0);
    return;
end
columns = {};
if ~isempty(pressureIndex)
    % 压力开平方保留方向但压缩极端冲击幅度，避免少数大值主导拟合。
    columns{end + 1} = sign(features(:, pressureIndex)) ...
        .* sqrt(abs(features(:, pressureIndex)));
end
if ~isempty(attentionIndex) && ~isempty(stressIndex)
    % 关注度高且流动性压力大时，允许模型学习额外放大效应。
    columns{end + 1} = ...
        (features(:, attentionIndex) / 1000000) ...
        .* (features(:, stressIndex) / 1000000);
end
nonlinear = zeros(size(features, 1), numel(columns));
for index = 1:numel(columns)
    nonlinear(:, index) = columns{index};
end
end

function selected = select_existing_columns(tableData, requested)
%SELECT_EXISTING_COLUMNS 只保留 CSV 实际存在的列，忽略旧数据缺少的字段。
available = string(tableData.Properties.VariableNames);
selected = strings(1, 0);
for index = 1:numel(requested)
    name = string(requested(index));
    if ismember(name, available)
        selected(end + 1) = name; %#ok<AGROW>
    end
end
if isempty(selected)
    error('请求的特征列在 CSV 中均不存在');
end
end

function columns = comparison_columns()
%COMPARISON_COLUMNS 定义 director-level-comparison.csv 的固定列顺序。
columns = { ...
    'model', 'level', 'horizonDays', 'featureCount', 'foldCount', ...
    'purgeDays', 'embargoDays', 'trainRows', 'validationRows', 'testRows', ...
    'testMaePpm', 'testRmsePpm', 'testCorrelation', ...
    'testDirectionalAccuracy', 'testBalancedDirectionalAccuracy', ...
    'trainMeanBaselineRmsePpm', 'rmseImprovementPpm'};
end
