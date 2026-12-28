% Deterministic smoke test for the base-MATLAB offline analysis pipeline.
root = tempname;
mkdir(root);
cleanup = onCleanup(@() rmdir(root, 's'));

rows = 120;
day = (0:rows - 1)';
pressure = 5000 * sin(day / 7);
retail = 100000 + 20000 * cos(day / 11);
institution = 500000 + 5000 * sin(day / 17);
future5 = 2000 * pressure + 0.2 * retail - 0.1 * institution;
generation = repmat("generation-test", rows, 1);
training = table( ...
    generation, day, pressure, retail, institution, future5, ...
    'VariableNames', { ...
        'generationId', 'dayId', 'signalEffectivePressureSum', ...
        'retailAttentionPpm', 'institutionTargetExposurePpm', ...
        'future_return_ppm_5'});
csvPath = fullfile(root, 'fixture.csv');
writetable(training, csvPath);

result = analyze_long_horizon(csvPath, 5, fullfile(root, 'output'), 1, ...
    'InitialTrainDays', 20, 'ValidationDays', 5, 'TestDays', 5, ...
    'StepDays', 5, 'EmbargoDays', 2, 'MaxTrainDays', 30);
assert(result.foldCount >= 1);
assert(result.purgeDays >= 5);
assert(result.embargoDays == 2);
assert(result.trainRows > 0);
assert(result.testRows > 0);
assert(isfinite(result.test.rmsePpm));
assert(exist(fullfile(root, 'output', 'coefficients-5.csv'), 'file') == 2);
assert(exist(fullfile(root, 'output', 'fold-metrics-5.csv'), 'file') == 2);
assert(exist(fullfile(root, 'output', 'fold-boundaries-5.csv'), 'file') == 2);
assert(exist(fullfile(root, 'output', 'metrics-5.json'), 'file') == 2);

folds = walk_forward_folds(generation, day, 5, ...
    'InitialTrainDays', 20, 'ValidationDays', 5, 'TestDays', 5, ...
    'StepDays', 5, 'PurgeDays', 5, 'EmbargoDays', 2);
assert(all([folds.trainEnd] + 5 + 2 < [folds.validationStart]));
assert(all([folds.validationEnd] + 5 + 2 < [folds.testStart]));
rolling = walk_forward_folds(generation, day, 5, ...
    'InitialTrainDays', 20, 'ValidationDays', 5, 'TestDays', 5, ...
    'StepDays', 5, 'PurgeDays', 5, 'EmbargoDays', 2, ...
    'MaxTrainDays', 30);
trainLengths = [rolling.trainEnd] - [rolling.trainStart] + 1;
assert(all(trainLengths <= 30));
assert(any(trainLengths == 30));
failure = false;
try
    walk_forward_folds(generation, day, 5, 'PurgeDays', 4);
catch failureInfo
    failure = strcmp(failureInfo.identifier, ...
        'SectorBourse:Training:InvalidInput');
end
assert(failure);
disp('MATLAB_TRAINING_ANALYSIS_TEST=PASS');
