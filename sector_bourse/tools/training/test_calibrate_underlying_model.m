% Deterministic smoke test for underlying model calibration.
root = tempname;
mkdir(root);
cleanup = onCleanup(@() rmdir(root, 's'));

generationValues = ["0000000001"; "0000000002"];
allRows = [];
for generationIndex = 1:numel(generationValues)
    rows = 160;
    day = (0:rows - 1)';
    instrument = repmat("stock-001", rows, 1);
    generation = repmat(generationValues(generationIndex), rows, 1);
    pressure = zeros(rows, 1);
    eventCount = zeros(rows, 1);
    eventPressure = zeros(rows, 1);
    for eventDay = 10:20:rows - 1
        signValue = (-1) ^ mod(eventDay + generationIndex, 2);
        pressure(eventDay + 1) = signValue * 500000;
        eventPressure(eventDay + 1) = pressure(eventDay + 1);
        eventCount(eventDay + 1) = 1;
    end
    retail = 100000 + 10000 * sin(day / 7);
    institution = 500000 + 5000 * cos(day / 11);
    stress = 100000 + 10000 * sin(day / 9);
    mark = 1000000 + cumsum(pressure / 500 + retail / 50 - institution / 100);
    future1 = 0.05 * pressure + 0.2 * retail - 0.1 * institution;
    future5 = 0.10 * pressure + 0.3 * retail - 0.2 * institution;
    future20 = 0.20 * pressure + 0.4 * retail - 0.3 * institution;
    data = table(generation, instrument, day, mark, eventPressure, eventCount, ...
        retail, institution, pressure, stress, future1, future5, future20, ...
        'VariableNames', { ...
            'generationId', 'instrumentId', 'dayId', 'closingCleanMarkRaw', ...
            'eventPressureBps', 'eventCount', 'retailFlowPpm', ...
            'institutionFlowPpm', 'flowPressureBps', 'liquidityStressPpm', ...
            'future_return_ppm_1', 'future_return_ppm_5', 'future_return_ppm_20'});
    if isempty(allRows)
        allRows = data;
    else
        allRows = [allRows; data]; %#ok<AGROW>
    end
end
csvPath = fullfile(root, 'fixture.csv');
writetable(allRows, csvPath);

result = calibrate_underlying_model(csvPath, fullfile(root, 'output'), 10, ...
    'InitialTrainDays', 20, 'ValidationDays', 5, 'TestDays', 5, ...
    'StepDays', 5, 'EmbargoDays', 2);
assert(height(result.coefficients) == 3);
assert(all(result.coefficients.foldCount >= 1));
assert(all(result.coefficients.purgeDays >= result.coefficients.horizonDays));
assert(all(result.coefficients.embargoDays == 2));
assert(exist(fullfile(root, 'output', 'coefficient-summary.csv'), 'file') == 2);
assert(exist(fullfile(root, 'output', 'impulse-response.csv'), 'file') == 2);
assert(exist(fullfile(root, 'output', 'calibration.json'), 'file') == 2);
disp('MATLAB_UNDERLYING_CALIBRATION_TEST=PASS');
