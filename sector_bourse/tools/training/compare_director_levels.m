function resultTable = compare_director_levels(csvPath, outputDir, ridgeLambda, varargin)
%COMPARE_DIRECTOR_LEVELS Compare frozen director levels and the model ceiling.
% All levels use the same generation/date split and target columns.

if nargin < 2
    outputDir = fullfile(fileparts(csvPath), 'director-levels');
end
if nargin < 3
    ridgeLambda = 100;
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('ridgeLambda must be finite and non-negative');
end

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
levelFeatures = director_level_features();
maxHorizons = [60; 120; 180; 240; 365];

rows = {};
for level = 1:5
    features = available_features(tableData, levelFeatures{level});
    for horizonIndex = 1:numel(horizons)
        horizon = horizons(horizonIndex);
        if horizon > maxHorizons(level)
            continue;
        end
        row = fit_one_level(tableData, sprintf('LEVEL_%d', level), level, ...
            horizon, features, ridgeLambda, false, varargin);
        if ~isempty(row)
            rows(end + 1, :) = row; %#ok<AGROW>
        end
    end
end

ceilingFeatures = all_feature_columns(tableData);
for horizon = horizons
    row = fit_one_level(tableData, 'MODEL_CEILING', 0, ...
        horizon, ceilingFeatures, ridgeLambda, true, varargin);
    if ~isempty(row)
        rows(end + 1, :) = row; %#ok<AGROW>
    end
end

if isempty(rows)
    error('No director-level comparison rows were produced');
end
resultTable = cell2table(rows, 'VariableNames', comparison_columns());
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
outputFile = fullfile(outputDir, 'director-level-comparison.csv');
writetable(resultTable, outputFile);
fprintf('DIRECTOR_LEVEL_COMPARISON=PASS rows=%d output=%s\n', ...
    height(resultTable), outputFile);
end

function features = director_level_features()
features = { ...
    [ ...
        "flowPressureBps", "retailFlowPpm", "institutionFlowPpm"], ...
    [ ...
        "flowPressureBps", "retailFlowPpm", "institutionFlowPpm", ...
        "attentionPpm", "liquidityStressPpm", ...
        "eventCount", "eventPressureBps"], ...
    [ ...
        "flowPressureBps", "retailFlowPpm", "institutionFlowPpm", ...
        "attentionPpm", "liquidityStressPpm", ...
        "eventCount", "eventPressureBps", "factionFlowPpm", ...
        "dailyActivityVolumeUnits", "remainingSyntheticLiquidityUnits"], ...
    [ ...
        "flowPressureBps", "retailFlowPpm", "institutionFlowPpm", ...
        "attentionPpm", "liquidityStressPpm", ...
        "eventCount", "eventPressureBps", "factionFlowPpm", ...
        "dailyActivityVolumeUnits", "remainingSyntheticLiquidityUnits", ...
        "openingCleanMarkRaw", "closingCleanMarkRaw", ...
        "finalBidRaw", "finalAskRaw"], ...
    all_feature_columns_placeholder()};
end

function result = all_feature_columns_placeholder()
result = [ ...
    "spreadBps", "effectiveSpreadBps", "lotSizeUnits", ...
    "baseVolumeAtOpenUnits", "tickBudgetUnits", "dailyPlayerBudgetUnits", ...
    "dailyPlayerConsumedUnits", "permanentImpactBps", ...
    "inventoryPressureBps", "inventoryPressureCapBps", ...
    "openingCleanMarkRaw", "closingCleanMarkRaw", "finalBidRaw", "finalAskRaw", ...
    "dailyActivityVolumeUnits", "remainingSyntheticLiquidityUnits", ...
    "retailFlowPpm", "institutionFlowPpm", "factionFlowPpm", ...
    "flowPressureBps", "attentionPpm", "liquidityStressPpm", ...
    "eventCount", "eventPressureBps", ...
    "retailAttentionPpm", "retailSentimentPpm", ...
    "institutionValuationGapPpm", "institutionTargetExposurePpm", ...
    "institutionRebalanceRatePpm", "factionBudgetUnits", ...
    "factionStrategicTargetPpm", "factionStrategicPressureBps", ...
    "externalSavingsRatePpm", "externalWithdrawalRatePpm", ...
    "retailActivityDeltaPpm", "institutionActivityDeltaPpm", ...
    "factionActivityDeltaPpm", "retailParticipationPpm", ...
    "institutionParticipationPpm", "factionParticipationPpm", ...
    "externalFlowPressureBps", "signalCount", "signalEffectivePressureSum", ...
    "signalPositiveCount", "signalNegativeCount", "signalAttentionSum", ...
    "signalLiquiditySum"];
end

function selected = available_features(tableData, requested)
selected = strings(1, 0);
for index = 1:numel(requested)
    name = char(requested(index));
    if ismember(name, tableData.Properties.VariableNames)
        selected(end + 1) = requested(index); %#ok<AGROW>
    end
end
if isempty(selected)
    error('No requested features exist in the CSV');
end
end

function selected = all_feature_columns(tableData)
selected = available_features(tableData, all_feature_columns_placeholder());
end

function row = fit_one_level(tableData, modelName, level, horizon, featureNames, ...
        ridgeLambda, includeNonlinear, splitOptions)
column = sprintf('future_return_ppm_%d', horizon);
if ~ismember(column, tableData.Properties.VariableNames)
    row = {};
    return;
end
target = numeric_column(tableData, column);
dayId = numeric_column(tableData, 'dayId');
generation = string(tableData.generationId);
features = zeros(height(tableData), numel(featureNames));
for index = 1:numel(featureNames)
    features(:, index) = numeric_column(tableData, char(featureNames(index)));
end
valid = isfinite(target) & isfinite(dayId) & all(isfinite(features), 2) ...
    & strlength(generation) > 0;
if nnz(valid) < 20
    row = {};
    return;
end
target = target(valid);
dayId = dayId(valid);
generation = generation(valid);
features = features(valid, :);
if includeNonlinear
    nonlinear = feature_interactions(features, featureNames);
    features = [features, nonlinear]; %#ok<AGROW>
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
    generationMask = generation == fold.generation;
    trainMask = generationMask & dayId >= fold.trainStart & dayId <= fold.trainEnd;
    validationMask = generationMask ...
        & dayId >= fold.validationStart & dayId <= fold.validationEnd;
    testMask = generationMask & dayId >= fold.testStart & dayId <= fold.testEnd;
    if nnz(trainMask) < 10 || nnz(validationMask) < 1 || nnz(testMask) < 1
        row = {};
        return;
    end
    [scaled, ~, ~] = standardize(features, trainMask);
    [coefficients, intercept] = ridge_fit( ...
        scaled(trainMask, :), target(trainMask), ridgeLambda);
    foldPrediction = intercept + scaled(testMask, :) * coefficients;
    testActual = [testActual; target(testMask)]; %#ok<AGROW>
    testPrediction = [testPrediction; foldPrediction]; %#ok<AGROW>
    meanPrediction = [meanPrediction; ...
        repmat(mean(target(trainMask)), nnz(testMask), 1)]; %#ok<AGROW>
    trainRows = trainRows + nnz(trainMask);
    validationRows = validationRows + nnz(validationMask);
    testRows = testRows + nnz(testMask);
end
if isempty(testActual)
    row = {};
    return;
end
metrics = regression_metrics(testActual, testPrediction);
meanBaseline = regression_metrics(testActual, meanPrediction);
row = {modelName, level, horizon, size(features, 2), ...
    numel(folds), folds(1).purgeDays, folds(1).embargoDays, ...
    trainRows, validationRows, testRows, ...
    metrics.maePpm, metrics.rmsePpm, metrics.correlation, ...
    metrics.directionalAccuracy, metrics.balancedDirectionalAccuracy, ...
    meanBaseline.rmsePpm, meanBaseline.rmsePpm - metrics.rmsePpm};
end

function nonlinear = feature_interactions(features, names)
pressureIndex = find(names == "flowPressureBps", 1);
attentionIndex = find(names == "attentionPpm", 1);
stressIndex = find(names == "liquidityStressPpm", 1);
if isempty(pressureIndex) && isempty(attentionIndex)
    nonlinear = zeros(size(features, 1), 0);
    return;
end
columns = {};
if ~isempty(pressureIndex)
    columns{end + 1} = sign(features(:, pressureIndex)) .* ...
        sqrt(abs(features(:, pressureIndex)));
end
if ~isempty(attentionIndex) && ~isempty(stressIndex)
    columns{end + 1} = (features(:, attentionIndex) / 1000000) .* ...
        (features(:, stressIndex) / 1000000);
end
nonlinear = zeros(size(features, 1), numel(columns));
for index = 1:numel(columns)
    nonlinear(:, index) = columns{index};
end
end

function [scaled, center, scale] = standardize(matrix, trainingMask)
center = mean(matrix(trainingMask, :), 1);
scale = std(matrix(trainingMask, :), 0, 1);
scale(~isfinite(scale) | scale == 0) = 1;
scaled = (matrix - center) ./ scale;
end

function [coefficients, intercept] = ridge_fit(matrix, target, ridgeLambda)
design = [ones(size(matrix, 1), 1), matrix];
penalty = ridgeLambda * eye(size(design, 2));
penalty(1, 1) = 0;
beta = (design' * design + penalty) \ (design' * target);
intercept = beta(1);
coefficients = beta(2:end);
end

function metrics = regression_metrics(actual, predicted)
errors = predicted - actual;
metrics = struct();
metrics.maePpm = mean(abs(errors));
metrics.rmsePpm = sqrt(mean(errors .^ 2));
nonzero = actual ~= 0;
if any(nonzero)
    metrics.directionalAccuracy = mean(sign(predicted(nonzero)) == sign(actual(nonzero)));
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

function value = numeric_column(tableData, name)
column = tableData.(name);
if isnumeric(column)
    value = double(column);
else
    value = str2double(string(column));
end
end

function columns = comparison_columns()
columns = { ...
    'model', 'level', 'horizonDays', 'featureCount', 'foldCount', ...
    'purgeDays', 'embargoDays', ...
    'trainRows', 'validationRows', 'testRows', ...
    'testMaePpm', 'testRmsePpm', 'testCorrelation', ...
    'testDirectionalAccuracy', 'testBalancedDirectionalAccuracy', ...
    'trainMeanBaselineRmsePpm', 'rmseImprovementPpm'};
end
