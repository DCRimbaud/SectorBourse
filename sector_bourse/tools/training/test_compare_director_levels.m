% Deterministic smoke test for director level and model-ceiling comparison.
root = tempname;
mkdir(root);
cleanup = onCleanup(@() rmdir(root, 's'));

seeds = [1; 2; 3];
rows = [];
for seed = seeds'
    day = (0:119)';
    generation = repmat("training-" + seed, numel(day), 1);
    pressure = 5000 * sin((day + seed) / 7);
    retail = 100000 + 20000 * cos(day / 11);
    institution = 500000 + 5000 * sin(day / 17);
    attention = 200000 + 10000 * cos(day / 5);
    stress = 50000 + 5000 * sin(day / 9);
    event = pressure .* (mod(day, 30) == 0);
    future5 = 0.4 * pressure + 0.1 * retail - 0.05 * institution + 1000 * sin(day / 4);
    data = table(generation, day, pressure, retail, institution, attention, stress, event, ...
        future5, 'VariableNames', { ...
            'generationId', 'dayId', 'flowPressureBps', 'retailFlowPpm', ...
            'institutionFlowPpm', 'attentionPpm', 'liquidityStressPpm', ...
            'eventPressureBps', 'future_return_ppm_5'});
    if isempty(rows)
        rows = data;
    else
        rows = [rows; data]; %#ok<AGROW>
    end
end
csvPath = fullfile(root, 'fixture.csv');
writetable(rows, csvPath);

result = compare_director_levels(csvPath, fullfile(root, 'output'), 10, ...
    'InitialTrainDays', 20, 'ValidationDays', 5, 'TestDays', 5, ...
    'StepDays', 5, 'EmbargoDays', 2);
assert(height(result) >= 5);
assert(any(result.model == "LEVEL_1"));
assert(any(result.model == "MODEL_CEILING"));
assert(all(result.foldCount >= 1));
assert(all(result.purgeDays >= result.horizonDays));
assert(all(result.embargoDays == 2));
assert(exist(fullfile(root, 'output', 'director-level-comparison.csv'), 'file') == 2);
disp('MATLAB_DIRECTOR_LEVEL_COMPARISON_TEST=PASS');
