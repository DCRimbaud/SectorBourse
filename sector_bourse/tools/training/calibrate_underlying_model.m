function result = calibrate_underlying_model(csvPath, outputDir, ridgeLambda, varargin)
%CALIBRATE_UNDERLYING_MODEL Offline calibration of price-response mechanisms.
% It estimates cross-horizon pressure/participant/liquidity coefficients and an
% event impulse response. Outputs are suggestions; this function never edits
% Java, Rust, Mod settings or save data.

if nargin < 2
    outputDir = fullfile(fileparts(csvPath), 'underlying-calibration');
end
if nargin < 3
    ridgeLambda = 100;
end
if ~isscalar(ridgeLambda) || ~isfinite(ridgeLambda) || ridgeLambda < 0
    error('ridgeLambda must be finite and non-negative');
end

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
required = ["generationId", "instrumentId", "dayId", "closingCleanMarkRaw", ...
    "eventPressureBps", "eventCount", "retailFlowPpm", "institutionFlowPpm", ...
    "flowPressureBps", "liquidityStressPpm"];
for index = 1:numel(required)
    if ~ismember(required(index), string(tableData.Properties.VariableNames))
        error('Missing required column %s', required(index));
    end
end

features = normalized_features(tableData);
horizons = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];
rows = {};
for horizon = horizons
    column = sprintf('future_return_ppm_%d', horizon);
    if ~ismember(column, tableData.Properties.VariableNames)
        continue;
    end
    target = numeric_column(tableData, column);
    [row, coefficients] = fit_horizon( ...
        tableData, horizon, target, features, ridgeLambda, varargin);
    if ~isempty(row)
        rows(end + 1, :) = row; %#ok<AGROW>
        fprintf('horizon=%d pressureBeta=%.4f rmse=%.2f\n', ...
            horizon, coefficients(1), row{13});
    end
end
if isempty(rows)
    error('No calibration horizons were produced');
end
summary = cell2table(rows, 'VariableNames', coefficient_columns());

[impulse, halfLifeDays, halfLifeCensored, peakDay, peakResponse] = ...
    impulse_response(tableData);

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
fid = fopen(fullfile(outputDir, 'calibration.json'), 'w');
if fid < 0
    error('Cannot write calibration.json');
end
cleanup = onCleanup(@() fclose(fid));
fprintf(fid, '%s\n', jsonencode(rmfield(result, 'coefficients')));
clear cleanup;

fprintf('UNDERLYING_CALIBRATION=PASS rows=%d halfLife=%.2f censored=%d output=%s\n', ...
    height(summary), halfLifeDays, halfLifeCensored, outputDir);
end

function values = normalized_features(tableData)
values = struct();
values.pressureBps = numeric_column(tableData, 'flowPressureBps') / 10000;
values.retailFraction = numeric_column(tableData, 'retailFlowPpm') / 1000000;
values.institutionFraction = numeric_column(tableData, 'institutionFlowPpm') / 1000000;
values.liquidityFraction = numeric_column(tableData, 'liquidityStressPpm') / 1000000;
values.pressureLiquidity = values.pressureBps .* values.liquidityFraction;
values.matrix = [ ...
    values.pressureBps, values.retailFraction, values.institutionFraction, ...
    values.liquidityFraction, values.pressureLiquidity];
values.names = ["pressurePpmPerBp", "retailPpmPerFlowFraction", ...
    "institutionPpmPerFlowFraction", "liquidityPpmPerFraction", ...
    "pressureLiquidityInteraction"];
end

function [row, rawCoefficients] = fit_horizon( ...
        tableData, horizon, target, features, lambda, splitOptions)
dayId = numeric_column(tableData, 'dayId');
generation = string(tableData.generationId);
valid = isfinite(target) & isfinite(dayId) & all(isfinite(features.matrix), 2) ...
    & strlength(generation) > 0;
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
    generationMask = generation == fold.generation;
    trainMask = generationMask & dayId >= fold.trainStart & dayId <= fold.trainEnd;
    validationMask = generationMask ...
        & dayId >= fold.validationStart & dayId <= fold.validationEnd;
    testMask = generationMask & dayId >= fold.testStart & dayId <= fold.testEnd;
    if nnz(trainMask) < 10 || nnz(validationMask) < 1 || nnz(testMask) < 1
        row = {};
        rawCoefficients = [];
        return;
    end
    [scaled, ~, scale] = standardize(matrix, trainMask);
    [beta, intercept] = ridge_fit(scaled(trainMask, :), target(trainMask), lambda);
    foldCoefficients(foldIndex, :) = beta(:)' ./ scale;
    foldPrediction = intercept + scaled(testMask, :) * beta;
    testActual = [testActual; target(testMask)]; %#ok<AGROW>
    testPrediction = [testPrediction; foldPrediction]; %#ok<AGROW>
    trainRows = trainRows + nnz(trainMask);
    validationRows = validationRows + nnz(validationMask);
    testRows = testRows + nnz(testMask);
end
rawCoefficients = mean(foldCoefficients, 1);
metrics = regression_metrics(testActual, testPrediction);
row = {horizon, numel(folds), folds(1).purgeDays, folds(1).embargoDays, ...
    trainRows, validationRows, testRows, ...
    rawCoefficients(1), rawCoefficients(2), rawCoefficients(3), ...
    rawCoefficients(4), rawCoefficients(5), ...
    metrics.rmsePpm, metrics.correlation, metrics.balancedDirectionalAccuracy};
end

function [impulse, halfLifeDays, halfLifeCensored, peakDay, peakResponse] = ...
        impulse_response(tableData)
generation = string(tableData.generationId);
instrument = string(tableData.instrumentId);
dayId = numeric_column(tableData, 'dayId');
mark = numeric_column(tableData, 'closingCleanMarkRaw');
eventPressure = numeric_column(tableData, 'eventPressureBps');
eventCount = numeric_column(tableData, 'eventCount');

series = containers.Map('KeyType', 'char', 'ValueType', 'any');
for index = 1:height(tableData)
    key = char(generation(index) + "|" + instrument(index));
    if ~isKey(series, key)
        series(key) = containers.Map('KeyType', 'double', 'ValueType', 'double');
    end
    map = series(key);
    map(dayId(index)) = mark(index);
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
    key = char(generation(index) + "|" + instrument(index));
    map = series(key);
    direction = sign(eventPressure(index));
    anchorDay = dayId(index);
    baselineDay = anchorDay - 1;
    if ~isKey(map, baselineDay)
        continue;
    end
    anchorMark = map(baselineDay);
    for offset = 0:maxOffset
        targetDay = anchorDay + offset;
        if ~isKey(map, targetDay)
            break;
        end
        cumulative = 1000000 * (map(targetDay) - anchorMark) / anchorMark;
        byOffset{offset + 1}(end + 1, 1) = direction * cumulative; %#ok<AGROW>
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
    rows(end + 1, :) = {offset, numel(sample), mean(sample), median(sample), ...
        mean(sample > 0)}; %#ok<AGROW>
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
    if isfinite(meanResponse(offset + 1)) && meanResponse(offset + 1) <= peakResponse / 2
        halfLifeDays = offset - peakDay;
        halfLifeCensored = false;
        break;
    end
end
end

function [scaled, center, scale] = standardize(matrix, trainingMask)
center = mean(matrix(trainingMask, :), 1);
scale = std(matrix(trainingMask, :), 0, 1);
scale(~isfinite(scale) | scale == 0) = 1;
scaled = (matrix - center) ./ scale;
end

function [coefficients, intercept] = ridge_fit(matrix, target, lambda)
design = [ones(size(matrix, 1), 1), matrix];
penalty = lambda * eye(size(design, 2));
penalty(1, 1) = 0;
beta = (design' * design + penalty) \ (design' * target);
intercept = beta(1);
coefficients = beta(2:end);
end

function metrics = regression_metrics(actual, predicted)
errors = predicted - actual;
metrics = struct();
metrics.rmsePpm = sqrt(mean(errors .^ 2));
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

function columns = coefficient_columns()
columns = { ...
    'horizonDays', 'foldCount', 'purgeDays', 'embargoDays', ...
    'trainRows', 'validationRows', 'testRows', ...
    'pressurePpmPerBp', 'retailPpmPerFlowFraction', ...
    'institutionPpmPerFlowFraction', 'liquidityPpmPerFraction', ...
    'pressureLiquidityInteraction', 'testRmsePpm', 'testCorrelation', ...
    'testBalancedDirectionalAccuracy'};
end
