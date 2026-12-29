% 预测诊断图离线生成、中文标注、全公司总览与多公司抽查回归。
root = tempname;
mkdir(root);
cleanup = onCleanup(@() rmdir(root, 's'));

instrumentIds = ["stock-a"; "stock-b"];
rowsPerInstrument = 140;
generation = strings(rowsPerInstrument * 2, 1);
instrument = strings(rowsPerInstrument * 2, 1);
day = zeros(rowsPerInstrument * 2, 1);
mark = zeros(rowsPerInstrument * 2, 1);
pressure = zeros(rowsPerInstrument * 2, 1);
attention = zeros(rowsPerInstrument * 2, 1);
future5 = nan(rowsPerInstrument * 2, 1);

rowIndex = 0;
for instrumentIndex = 1:numel(instrumentIds)
    for localDay = 0:rowsPerInstrument - 1
        rowIndex = rowIndex + 1;
        generation(rowIndex) = "generation-overlay";
        instrument(rowIndex) = instrumentIds(instrumentIndex);
        day(rowIndex) = localDay;
        mark(rowIndex) = 1000 + 2 * localDay ...
            + 8 * sin((localDay + instrumentIndex * 7) / 12);
        pressure(rowIndex) = 1000 * sin(localDay / 9);
        attention(rowIndex) = 100000 + 5000 * cos(localDay / 8);
    end
end
for index = 1:numel(day) - 5
    if day(index + 5) == day(index) + 5
        future5(index) = round( ...
            1000000 * (mark(index + 5) - mark(index)) / mark(index));
    end
end

training = table( ...
    generation, instrument, day, mark, pressure, attention, future5, ...
    'VariableNames', { ...
        'generationId', 'instrumentId', 'dayId', 'cleanMarkRaw', ...
        'signalEffectivePressureSum', 'attentionPpm', 'future_return_ppm_5'});
csvPath = fullfile(root, 'overlay.csv');
writetable(training, csvPath);

result = TOP_plot_prediction_overlays( ...
    csvPath, 5, fullfile(root, 'charts'), ...
    'MaxCompanies', 2, 'RidgeLambda', 1, ...
    'InitialTrainDays', 30, 'ValidationDays', 10, ...
    'TestDays', 10, 'StepDays', 10, ...
    'PurgeDays', 5, 'EmbargoDays', 2, 'MaxTrainDays', 60);
assert(strcmp(result.trainingScope, 'ALL_COMPANIES_POOLED_PER_FOLD'));
assert(numel(result.companies) == 2);
for index = 1:numel(result.companies)
    assert(result.companies(index).testPointCount > 0);
    assert(exist(result.companies(index).pngPath, 'file') == 2);
    assert(exist(result.companies(index).pdfPath, 'file') == 2);
    assert(exist(result.companies(index).pointsCsvPath, 'file') == 2);
    assert(isfinite(result.companies(index).metrics.rmsePpm));
    points = readtable(result.companies(index).pointsCsvPath);
    assert(height(points) == result.companies(index).testPointCount);
    assert(all(ismember( ...
        {'targetDay', 'forecastErrorPpm', 'foldIndex'}, ...
        points.Properties.VariableNames)));
end
assert(exist(result.summaryCsvPath, 'file') == 2);
assert(exist(result.summaryJsonPath, 'file') == 2);
companyOutputDir = fileparts(result.companies(1).pngPath);
assert(exist(fullfile(companyOutputDir, ...
    'overlay-cohort-overview.png'), 'file') == 2);
assert(exist(fullfile(companyOutputDir, ...
    'overlay-cohort-overview.pdf'), 'file') == 2);
assert(exist(fullfile(companyOutputDir, ...
    'overlay-cohort-company-metrics.csv'), 'file') == 2);
assert(exist(fullfile(companyOutputDir, ...
    'overlay-fold-summary.csv'), 'file') == 2);
assert(exist(fullfile(companyOutputDir, ...
    'overlay-cohort-predictions.csv'), 'file') == 2);
cohortSummary = jsondecode(fileread(fullfile( ...
    companyOutputDir, 'overlay-cohort-metrics.json')));
assert(cohortSummary.totalCompanies == 2);
assert(cohortSummary.observedDayCount == rowsPerInstrument);
assert(cohortSummary.foldCount == result.foldCount);
cohortPoints = readtable(fullfile(companyOutputDir, ...
    'overlay-cohort-predictions.csv'));
assert(height(cohortPoints) == cohortSummary.predictionPointCount);
assert(all(ismember({'instrumentId', 'targetDay', 'predictedReturnPpm', ...
    'actualReturnPpm', 'forecastErrorPpm', 'foldIndex'}, ...
    cohortPoints.Properties.VariableNames)));
summary = readtable(result.summaryCsvPath);
assert(height(summary) == 2);
assert(all(isfinite(summary.rmsePpm)));

single = TOP_plot_prediction_overlays( ...
    csvPath, 5, fullfile(root, 'single'), ...
    'InstrumentIds', "stock-b", 'RidgeLambda', 1, ...
    'InitialTrainDays', 30, 'ValidationDays', 10, ...
    'TestDays', 10, 'StepDays', 10, ...
    'PurgeDays', 5, 'EmbargoDays', 2);
assert(numel(single.companies) == 1);
assert(strcmp(single.companies(1).instrumentId, 'stock-b'));
disp('MATLAB_PREDICTION_OVERLAY_TEST=PASS');
