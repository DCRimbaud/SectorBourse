% 交易总监策略模拟的定向回归：生产冲击公式、策略分支、成本闭合、容量和图表。
root = tempname;
mkdir(root);
cleanup = onCleanup(@() rmdir(root, 's')); %#ok<NASGU>

% 1. 与 Rust liquidity-impact-v2 一致：q=L/3 后累计压力约 200 bp，
%    单笔平均执行冲击约 100 bp；q=L 后累计压力约 400 bp，平均约 200 bp。
baseVolume = 300000;
[averageOneThird, nextOneThird, beforeOneThird] = ...
    sxb_train_internal_liquidity_impact(0, baseVolume / 3, baseVolume, +1, 0, 1);
assert(abs(beforeOneThird) < 1e-12);
assert(abs(nextOneThird - 200) < 0.5);
assert(abs(averageOneThird - 100) < 0.5);
[averageFull, nextFull, ~] = ...
    sxb_train_internal_liquidity_impact(0, baseVolume, baseVolume, +1, 0, 1);
assert(abs(nextFull - 400) < 0.5);
assert(abs(averageFull - 200) < 0.5);
assertThrows(@() sxb_train_internal_liquidity_impact(800, 1, baseVolume, +1, 0.5, 1), ...
    'SectorBourse:Training:InvalidImpactInput');

% 2. 构造确定性的上涨行情与可预测标签，覆盖全部五种策略和大小资金/杠杆。
days = (0:109)';
companyCount = 4;
rowsPerCompany = numel(days);
rowCount = companyCount * rowsPerCompany;
generation = repmat("strategy-fixture", rowCount, 1);
instrument = strings(rowCount, 1);
dayId = zeros(rowCount, 1);
clean = zeros(rowCount, 1);
bid = zeros(rowCount, 1);
ask = zeros(rowCount, 1);
target = nan(rowCount, 1);
attention = zeros(rowCount, 1);
volatility = zeros(rowCount, 1);
slopes = [0.0025, 0.0035, 0.0045, 0.0055];
attentionLevels = [100, 300, 600, 900];
volatilityLevels = [1000, 1500, 2000, 2500];
priceByCompany = cell(companyCount, 1);
for company = 1:companyCount
    noise = 1 + 0.004 * sin((days + company) / 4);
    price = round(10000 * (1 + slopes(company)) .^ days .* noise);
    priceByCompany{company} = price;
end
row = 0;
for dayIndex = 1:numel(days)
    for company = 1:companyCount
        row = row + 1;
        instrument(row) = sprintf("eq.test.%02d", company);
        dayId(row) = days(dayIndex);
        clean(row) = priceByCompany{company}(dayIndex);
        bid(row) = max(1, clean(row) - 8);
        ask(row) = clean(row) + 8;
        attention(row) = attentionLevels(company) + 10 * sin(days(dayIndex) / 9);
        volatility(row) = volatilityLevels(company);
        targetIndex = dayIndex + 5;
        if targetIndex <= numel(days)
            target(row) = 1000000 ...
                * (priceByCompany{company}(targetIndex) - clean(row)) / clean(row);
        end
    end
end
spreadBps = 10000 * (ask - bid) ./ clean;
fixture = table( ...
    generation, instrument, dayId, clean, bid, ask, spreadBps, ...
    repmat(100, rowCount, 1), repmat(baseVolume, rowCount, 1), ...
    repmat(2000000, rowCount, 1), repmat(2000000, rowCount, 1), ...
    zeros(rowCount, 1), attention, volatility, target, ...
    'VariableNames', { ...
        'generationId', 'instrumentId', 'dayId', 'cleanMarkRaw', 'bidRaw', 'askRaw', ...
        'spreadBps', 'lotSizeUnits', 'baseVolumeAtOpenUnits', 'tickBudgetUnits', ...
        'dailyPlayerBudgetUnits', 'dailyPlayerConsumedUnits', ...
        'retailAttentionPpm', 'realizedVolatility20dPpm', 'future_return_ppm_5'});
csvPath = fullfile(root, 'fixture.csv');
writetable(fixture, csvPath);

result = TOP_simulate_director_profit( ...
    csvPath, 5, fullfile(root, 'output'), ...
    'CapitalScales', [100, 1e8], 'Leverages', [1, 3], ...
    'PolicyNames', ["twap_equal", "signal_weighted", "risk_parity", ...
        "liquidity_aware", "scout_ladder"], ...
    'InitialTrainDays', 30, 'ValidationDays', 10, 'TestDays', 10, ...
    'StepDays', 10, 'PurgeDays', 5, 'EmbargoDays', 2, 'MaxTrainDays', 50);
assert(result.foldCount >= 1);
assert(result.cohortCount >= 1);
assert(height(result.scenarios) == 2 * 2 * 5);
assert(all(ismember(string(result.scenarios.policyName), ...
    ["twap_equal", "signal_weighted", "risk_parity", ...
    "liquidity_aware", "scout_ladder"])));
assert(exist(result.summaryCsvPath, 'file') == 2);
assert(exist(result.curveCsvPath, 'file') == 2);
assert(exist(result.overviewPngPath, 'file') == 2);
assert(exist(result.overviewPdfPath, 'file') == 2);
assert(result.assumptions.ordinaryOrderCommissionBps == 0);

% 3. 每个策略必须满足：毛利 - 价差 - 冲击 - 融资 = 净值盈亏。
netPnl = double(result.scenarios.totalPnlCredits);
decomposed = double(result.scenarios.grossCleanPnlCredits) ...
    - double(result.scenarios.spreadCostCredits) ...
    - double(result.scenarios.impactCostCredits) ...
    - double(result.scenarios.financingCostCredits);
assert(all(isfinite(netPnl)));
assert(all(abs(netPnl - decomposed) <= max(1, abs(netPnl)) * 1e-8));
assert(all(double(result.scenarios.deploymentRatio) >= 0 ...
    & double(result.scenarios.deploymentRatio) <= 1 + 1e-9));
assert(all(double(result.scenarios.capacityUtilization) >= 0 ...
    & double(result.scenarios.capacityUtilization) <= 1 + 1e-12));
assert(any(double(result.scenarios.capacityUtilization) >= 0.999));
assert(any(double(result.scenarios.financingCostCredits) > 0));

% 4. 试探分批策略在持续上涨样本中应实际触发收益阶梯，而不是只挂名字。
staged = strcmp(string(result.scenarios.policyName), "scout_ladder");
assert(any(staged));
assert(any(double(result.scenarios.ladderReleaseDays(staged)) > 0));

% 5. 非法策略与非法权重上限必须在前级明确失败，不能静默回退到默认策略。
assertThrows(@() TOP_simulate_director_profit( ...
    csvPath, 5, fullfile(root, 'invalid-policy'), ...
    'PolicyNames', "unknown_policy", ...
    'InitialTrainDays', 30, 'ValidationDays', 10, 'TestDays', 10, ...
    'StepDays', 10, 'PurgeDays', 5, 'EmbargoDays', 2, 'MaxTrainDays', 50), ...
    'SectorBourse:Training:InvalidInput');
assertThrows(@() TOP_simulate_director_profit( ...
    csvPath, 5, fullfile(root, 'invalid-weight'), ...
    'MaxNameWeight', 0, ...
    'InitialTrainDays', 30, 'ValidationDays', 10, 'TestDays', 10, ...
    'StepDays', 10, 'PurgeDays', 5, 'EmbargoDays', 2, 'MaxTrainDays', 50), ...
    'SectorBourse:Training:InvalidInput');

disp('MATLAB_DIRECTOR_PROFIT_SIMULATION_TEST=PASS');

function assertThrows(functionHandle, expectedIdentifier)
%ASSERTTHROWS 断言调用抛出指定 identifier，避免接受无关错误。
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
