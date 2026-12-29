% MATLAB 训练公共模块的定向回归：共享数值口径、防泄漏和不变量。
%
% 这些测试覆盖 analyze/calibrate/compare/overlay 共同依赖的基础函数，避免仅靠四个
% 端到端冒烟测试才能发现标准化、掩码、有限值或 JSON 写入回归。

% 1. 标准化中心/尺度只由 trainingMask 决定，测试行的极端值不得污染训练参数。
matrix = [1, 10; 3, 20; 100000, -500000];
trainingMask = [true; true; false];
[scaled, center, scale] = sxb_train_internal_standardize(matrix, trainingMask);
assert(max(abs(center - [2, 15])) < 1e-12);
assert(max(abs(scale - [sqrt(2), sqrt(50)])) < 1e-12);
assert(all(isfinite(scaled), 'all'));
assert(abs(scaled(3, 1)) > 1000);

% 2. 岭回归增广最小二乘：无正则时精确恢复线性关系，正则有收缩且截距不被惩罚。
feature = [-2; -1; 0; 1; 2];
target = 1 + 4 * feature;
[beta, intercept] = sxb_train_internal_ridge_fit(feature, target, 0);
assert(abs(beta - 4) < 1e-12);
assert(abs(intercept - 1) < 1e-12);
[shrunkBeta, shrunkIntercept] = sxb_train_internal_ridge_fit(feature, target, 10);
assert(abs(shrunkBeta) < abs(beta));
assert(isfinite(shrunkBeta) && isfinite(shrunkIntercept));

% 3. 指标函数拒绝空/NaN/长度不一致，避免把无定义误差当成 0 或静默传播。
constantMetrics = sxb_train_internal_regression_metrics([1; 2; 3], [1; 2; 4]);
assert(constantMetrics.count == 3);
assert(isfinite(constantMetrics.rmsePpm));
assertThrows(@() sxb_train_internal_regression_metrics([], []), ...
    'SectorBourse:Training:MetricLengthMismatch');
assertThrows(@() sxb_train_internal_regression_metrics([1; 2], [1; 2; 3]), ...
    'SectorBourse:Training:MetricLengthMismatch');
assertThrows(@() sxb_train_internal_regression_metrics([1; NaN], [1; 2]), ...
    'SectorBourse:Training:InvalidInput');
assertThrows(@() sxb_train_internal_regression_metrics([1; 2], [1; Inf]), ...
    'SectorBourse:Training:InvalidInput');

% 4. 特征矩阵把无法解析/缺失单元格保留为 NaN，并逐行报告完整性。
featureTable = table( ...
    [1; 2; NaN], [3; NaN; 6], ...
    'VariableNames', {'featureA', 'featureB'});
[featureMatrix, finiteRows] = sxb_train_internal_feature_matrix( ...
    featureTable, ["featureA", "featureB"]);
assert(isequal(finiteRows, [true; false; false]));
assert(isnan(featureMatrix(3, 1)) && isnan(featureMatrix(2, 2)));

% 5. 折掩码同时匹配 generation 与真实 dayId；不同战役同一天绝不串组。
generation = ["g1"; "g1"; "g2"; "g2"];
dayId = [10; 11; 10; 11];
fold = struct( ...
    'generation', "g1", ...
    'trainStart', 10, 'trainEnd', 10, ...
    'validationStart', 11, 'validationEnd', 11, ...
    'testStart', 12, 'testEnd', 13);
[trainMask, validationMask, testMask] = ...
    sxb_train_internal_fold_masks(generation, dayId, fold);
assert(isequal(trainMask, [true; false; false; false]));
assert(isequal(validationMask, [false; true; false; false]));
assert(~any(testMask));

% 6. 共享 walk-forward 引擎：目标标签在测试期的变化绝不改变预测值。
n = 70;
day = (0:n - 1)';
featureA = sin(day / 5);
featureB = day / 100;
target = 2 * featureA - 0.5 * featureB + 0.1 * sin(day);
generation = repmat("leakage-test", n, 1);
splitOptions = { ...
    'InitialTrainDays', 20, 'ValidationDays', 5, 'TestDays', 5, ...
    'StepDays', 5, 'PurgeDays', 1, 'EmbargoDays', 1};
engineOptions = struct( ...
    'allowNoFolds', false, 'includeRawCoefficients', true);
fit = sxb_train_internal_walk_forward_ridge( ...
    [featureA, featureB], target, generation, day, 1, 0.5, ...
    splitOptions, engineOptions);
assert(fit.foldCount >= 1);
assert(isequal(size(fit.rawCoefficients), [1, 2]));
assert(all(isfinite(fit.testPrediction)));
assert(all(fit.validationFoldIndex >= 0));
assert(all(fit.testFoldIndex >= 0));

changedTarget = target;
changedTarget(end - 4:end) = changedTarget(end - 4:end) + 100000;
fitChanged = sxb_train_internal_walk_forward_ridge( ...
    [featureA, featureB], changedTarget, generation, day, 1, 0.5, ...
    splitOptions, engineOptions);
% 末尾 5 天按时间顺序不可能进入任何训练折；只改这些标签时，所有折的测试预测必须逐位相同。
assert(max(abs(fit.testPrediction - fitChanged.testPrediction)) < 1e-12);

% 7. 公共校验器必须拒绝隐式非法值，而不是依赖后续索引报出含糊错误。
assert(sxb_train_internal_validate_horizon(5) == 5);
assertThrows(@() sxb_train_internal_validate_horizon(0), ...
    'SectorBourse:Training:InvalidHorizon');
assertThrows(@() sxb_train_internal_validate_horizon(1.5), ...
    'SectorBourse:Training:InvalidHorizon');
assertThrows(@() sxb_train_internal_validate_ridge_lambda(-1), ...
    'SectorBourse:Training:InvalidLambda');
assertThrows(@() TOP_walk_forward_folds( ...
    ["g"; ""], [1; 2], 1), 'SectorBourse:Training:InvalidInput');

% 8. 事件响应横截面按 generation+dayId 分组；缺失压力不得被误归到零压力桶。
eventTable = table( ...
    ["g1"; "g1"; "g2"; "g2"; "g1"], ...
    [0; 0; 0; 0; 0], ...
    [1; 1; 1; 1; NaN], ...
    [100; 300; 1000; 1000; 999999], ...
    'VariableNames', { ...
        'generationId', 'dayId', 'signalEffectivePressureSum', ...
        'future_return_ppm_1'});
eventResponse = sxb_train_internal_event_response(eventTable, 1);
assert(height(eventResponse) == 1);
assert(eventResponse.pressureBucket == "positive");
assert(eventResponse.count == 4);
assert(abs(eventResponse.meanAbnormalReturnPpm) < 1e-12);
assert(abs(eventResponse.medianAbnormalReturnPpm) < 1e-12);

disp('MATLAB_TRAINING_CORE_HELPERS_TEST=PASS');

function assertThrows(functionHandle, expectedIdentifier)
%ASSERTTHROWS 断言调用抛出指定 identifier，避免只检查“有错误”而接受错误原因。
threw = false;
try
    functionHandle();
catch failure
    threw = strcmp(failure.identifier, expectedIdentifier);
    if ~threw
        rethrow(failure);
    end
end
assert(threw, '预期错误 %s 未触发', expectedIdentifier);
end
