function result = analyze_long_horizon(csvPath, horizonDays, outputDir, ridgeLambda, varargin)
%ANALYZE_LONG_HORIZON Offline ridge and event-response analysis for exported CSV.
% This function uses base MATLAB matrix algebra and does not require the
% Statistics and Machine Learning Toolbox. It never writes to the Mod or save.

if nargin < 2
    error('csvPath and horizonDays are required');
end
if nargin < 3 || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), sprintf('analysis-%d', horizonDays));
end
if nargin < 4
    ridgeLambda = 10;
end
if ~isscalar(horizonDays) || horizonDays <= 0 || horizonDays > 365
    error('horizonDays must be within 1..365');
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('ridgeLambda must be finite and non-negative');
end

targetColumn = sprintf('future_return_ppm_%d', horizonDays);
tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
if ~ismember(targetColumn, tableData.Properties.VariableNames)
    error('Missing target column %s', targetColumn);
end

featureNames = {};
candidateFeatures = [ ...
    "spreadBps", "effectiveSpreadBps", "lotSizeUnits", ...
    "baseVolumeAtOpenUnits", "tickBudgetUnits", "dailyPlayerBudgetUnits", ...
    "dailyPlayerConsumedUnits", "permanentImpactBps", "inventoryPressureBps", ...
    "inventoryPressureCapBps", "retailAttentionPpm", "retailSentimentPpm", ...
    "institutionValuationGapPpm", "institutionTargetExposurePpm", ...
    "institutionRebalanceRatePpm", "factionBudgetUnits", ...
    "factionStrategicTargetPpm", "factionStrategicPressureBps", ...
    "externalSavingsRatePpm", "externalWithdrawalRatePpm", ...
    "retailActivityDeltaPpm", "institutionActivityDeltaPpm", ...
    "factionActivityDeltaPpm", "retailParticipationPpm", ...
    "institutionParticipationPpm", "factionParticipationPpm", ...
    "externalFlowPressureBps", "attentionPpm", "liquidityStressPpm", ...
    "borrowSupplyHintUnits", "signalCount", "signalEffectivePressureSum", ...
    "signalPositiveCount", "signalNegativeCount", "signalAttentionSum", ...
    "signalLiquiditySum", "retailFlowPpm", "institutionFlowPpm", ...
    "factionFlowPpm", "flowPressureBps", "eventCount", "eventPressureBps"];
for index = 1:numel(candidateFeatures)
    name = char(candidateFeatures(index));
    if ismember(name, tableData.Properties.VariableNames)
        featureNames{end + 1} = name; %#ok<AGROW>
    end
end
if isempty(featureNames)
    error('No supported feature columns found');
end

dayId = numeric_column(tableData, 'dayId');
target = numeric_column(tableData, targetColumn);
generation = string(tableData.generationId);
featureMatrix = zeros(height(tableData), numel(featureNames));
for index = 1:numel(featureNames)
    featureMatrix(:, index) = numeric_column(tableData, featureNames{index});
end
valid = isfinite(dayId) & isfinite(target) & all(isfinite(featureMatrix), 2) ...
    & strlength(generation) > 0;
dayId = dayId(valid);
target = target(valid);
generation = generation(valid);
featureMatrix = featureMatrix(valid, :);
if height(featureMatrix) < 20
    error('At least 20 complete observations are required');
end

folds = walk_forward_folds(generation, dayId, horizonDays, varargin{:});
foldCount = numel(folds);
trainRows = 0;
validationRows = 0;
testRows = 0;
validationActual = [];
validationPrediction = [];
testActual = [];
testPrediction = [];
testMeanPrediction = [];
testZeroPrediction = [];
coefficientRows = {};
foldMetricRows = {};
for foldIndex = 1:foldCount
    fold = folds(foldIndex);
    generationMask = generation == fold.generation;
    trainMask = generationMask & dayId >= fold.trainStart & dayId <= fold.trainEnd;
    validationMask = generationMask ...
        & dayId >= fold.validationStart & dayId <= fold.validationEnd;
    testMask = generationMask & dayId >= fold.testStart & dayId <= fold.testEnd;
    if nnz(trainMask) < 10 || nnz(validationMask) < 1 || nnz(testMask) < 1
        error('Fold %d did not produce enough train/validation/test rows', ...
            fold.foldIndex);
    end
    [scaledFeatures, ~, ~] = standardize(featureMatrix, trainMask);
    [foldCoefficients, foldIntercept] = ridge_fit( ...
        scaledFeatures(trainMask, :), target(trainMask), ridgeLambda);
    foldValidationPrediction = ...
        foldIntercept + scaledFeatures(validationMask, :) * foldCoefficients;
    foldTestPrediction = ...
        foldIntercept + scaledFeatures(testMask, :) * foldCoefficients;
    foldTrainMean = mean(target(trainMask));
    foldMeanPrediction = repmat(foldTrainMean, nnz(testMask), 1);

    validationActual = [validationActual; target(validationMask)]; %#ok<AGROW>
    validationPrediction = [validationPrediction; foldValidationPrediction]; %#ok<AGROW>
    testActual = [testActual; target(testMask)]; %#ok<AGROW>
    testPrediction = [testPrediction; foldTestPrediction]; %#ok<AGROW>
    testMeanPrediction = [testMeanPrediction; foldMeanPrediction]; %#ok<AGROW>
    testZeroPrediction = [testZeroPrediction; zeros(nnz(testMask), 1)]; %#ok<AGROW>
    trainRows = trainRows + nnz(trainMask);
    validationRows = validationRows + nnz(validationMask);
    testRows = testRows + nnz(testMask);

    for featureIndex = 1:numel(featureNames)
        coefficientRows(end + 1, :) = { ... %#ok<AGROW>
            fold.foldIndex, string(featureNames{featureIndex}), ...
            foldCoefficients(featureIndex)};
    end
    foldValidationMetrics = regression_metrics( ...
        target(validationMask), foldValidationPrediction);
    foldTestMetrics = regression_metrics(target(testMask), foldTestPrediction);
    foldMetricRows(end + 1, :) = { ... %#ok<AGROW>
        fold.foldIndex, string(fold.generation), ...
        nnz(trainMask), nnz(validationMask), nnz(testMask), ...
        fold.trainStart, fold.trainEnd, ...
        fold.validationStart, fold.validationEnd, ...
        fold.testStart, fold.testEnd, ...
        foldValidationMetrics.rmsePpm, foldTestMetrics.rmsePpm, ...
        foldTestMetrics.balancedDirectionalAccuracy};
end

validationMetrics = regression_metrics(validationActual, validationPrediction);
testMetrics = regression_metrics(testActual, testPrediction);
testMeanMetrics = regression_metrics(testActual, testMeanPrediction);
testZeroMetrics = regression_metrics(testActual, testZeroPrediction);

coefficientTable = cell2table(coefficientRows, 'VariableNames', ...
    {'foldIndex', 'feature', 'standardizedCoefficient'});
foldMetricTable = cell2table(foldMetricRows, 'VariableNames', ...
    {'foldIndex', 'generation', 'trainRows', 'validationRows', 'testRows', ...
     'trainStart', 'trainEnd', 'validationStart', 'validationEnd', ...
     'testStart', 'testEnd', 'validationRmsePpm', 'testRmsePpm', ...
     'testBalancedDirectionalAccuracy'});
foldBoundaryTable = struct2table(folds);
eventTable = event_response_table(tableData, horizonDays);

if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
writetable(coefficientTable, fullfile(outputDir, sprintf('coefficients-%d.csv', horizonDays)));
writetable(foldMetricTable, fullfile(outputDir, sprintf('fold-metrics-%d.csv', horizonDays)));
writetable(foldBoundaryTable, ...
    fullfile(outputDir, sprintf('fold-boundaries-%d.csv', horizonDays)));
writetable(eventTable, fullfile(outputDir, sprintf('event-response-%d.csv', horizonDays)));

result = struct();
result.csvPath = char(csvPath);
result.horizonDays = horizonDays;
result.ridgeLambda = ridgeLambda;
result.rowCount = height(featureMatrix);
result.foldCount = foldCount;
result.purgeDays = folds(1).purgeDays;
result.embargoDays = folds(1).embargoDays;
result.trainRows = trainRows;
result.validationRows = validationRows;
result.testRows = testRows;
result.folds = folds;
result.config = struct( ...
    'horizonDays', folds(1).horizonDays, ...
    'purgeDays', folds(1).purgeDays, ...
    'embargoDays', folds(1).embargoDays);
result.features = featureNames;
result.validation = validationMetrics;
result.test = testMetrics;
result.testTrainMeanBaseline = testMeanMetrics;
result.testZeroBaseline = testZeroMetrics;
result.testImprovement = struct();
result.testImprovement.rmsePpm = testMeanMetrics.rmsePpm - testMetrics.rmsePpm;
result.testImprovement.maePpm = testMeanMetrics.maePpm - testMetrics.maePpm;
result.testImprovement.directionalAccuracy = ...
    testMetrics.directionalAccuracy - testMeanMetrics.directionalAccuracy;
result.testImprovement.balancedDirectionalAccuracy = ...
    testMetrics.balancedDirectionalAccuracy - testMeanMetrics.balancedDirectionalAccuracy;
result.testImprovement.correlation = testMetrics.correlation;
result.coefficients = coefficientTable;
result.foldMetrics = foldMetricTable;
result.eventResponse = eventTable;

metricsFile = fullfile(outputDir, sprintf('metrics-%d.json', horizonDays));
fid = fopen(metricsFile, 'w');
if fid < 0
    error('Cannot write %s', metricsFile);
end
cleanup = onCleanup(@() fclose(fid));
fprintf(fid, '%s\n', jsonencode(rmfield(result, ...
    {'coefficients', 'foldMetrics', 'eventResponse'})));
clear cleanup;

fprintf('horizon=%d rows=%d folds=%d train=%d validation=%d test=%d\n', ...
    horizonDays, result.rowCount, result.foldCount, ...
    result.trainRows, result.validationRows, result.testRows);
fprintf('test RMSE=%.4f ppm direction=%.4f\n', ...
    result.test.rmsePpm, result.test.directionalAccuracy);
fprintf('output=%s\n', outputDir);
end

function value = numeric_column(tableData, name)
column = tableData.(name);
if isnumeric(column)
    value = double(column);
else
    value = str2double(string(column));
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
metrics.count = numel(actual);
metrics.maePpm = mean(abs(errors));
metrics.rmsePpm = sqrt(mean(errors .^ 2));
metrics.positiveRate = mean(actual > 0);
metrics.negativeRate = mean(actual < 0);
metrics.zeroRate = mean(actual == 0);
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

function result = event_response_table(tableData, selectedHorizon)
if ismember('signalEffectivePressureSum', tableData.Properties.VariableNames)
    pressure = numeric_column(tableData, 'signalEffectivePressureSum');
elseif ismember('eventPressureBps', tableData.Properties.VariableNames)
    pressure = numeric_column(tableData, 'eventPressureBps');
elseif ismember('flowPressureBps', tableData.Properties.VariableNames)
    pressure = numeric_column(tableData, 'flowPressureBps');
else
    result = table();
    return;
end
dayId = numeric_column(tableData, 'dayId');
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
rows = {};
for horizonIndex = 1:numel(horizons)
    horizon = horizons(horizonIndex);
    column = sprintf('future_return_ppm_%d', horizon);
    if ~ismember(column, tableData.Properties.VariableNames)
        continue;
    end
    returns = numeric_column(tableData, column);
    validReturns = isfinite(returns) & isfinite(dayId);
    abnormalReturns = returns;
    if any(validReturns)
        [uniqueDays, ~, dayIndex] = unique(dayId(validReturns));
        dayMeans = accumarray(dayIndex, returns(validReturns), ...
            [numel(uniqueDays), 1], @mean, NaN);
        abnormalReturns = returns;
        abnormalReturns(validReturns) = returns(validReturns) - dayMeans(dayIndex);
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
        rows(end + 1, :) = { ...
            buckets(bucketIndex), horizon, nnz(selected), ...
            mean(returns(selected)), median(returns(selected)), ...
            mean(abnormalReturns(selected)), median(abnormalReturns(selected))}; %#ok<AGROW>
    end
end
if isempty(rows)
    result = table();
else
    result = cell2table(rows, 'VariableNames', ...
        {'pressureBucket', 'horizonDays', 'count', 'meanReturnPpm', 'medianReturnPpm', ...
        'meanAbnormalReturnPpm', 'medianAbnormalReturnPpm'});
end
fprintf('analyzed event response for selected horizon %d\n', selectedHorizon);
end
