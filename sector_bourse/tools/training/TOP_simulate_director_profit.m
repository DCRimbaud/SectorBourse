function result = TOP_simulate_director_profit( ...
        csvPath, horizonDays, outputDir, varargin)
%TOP_SIMULATE_DIRECTOR_PROFIT 离线比较交易总监策略在不同资金和杠杆下的净收益。
%
% 目的：
%   把样本外预测转换为可执行交易后的净收益，同时比较信号分配、风险配额和
%   分批执行方式，避免只用方向准确率或单一满仓回测代表盈利能力。
%
% 已实现策略：
%   twap_equal       预测为正的前一档公司等权，建仓/退出按窗口均匀切片；
%   signal_weighted  仍取前一档，但按预测收益强度分配，并限制单公司权重；
%   risk_parity      按过去20日实现波动率的倒数分配，做近似等风险配额；
%   liquidity_aware  综合信号强度与低波动先验，再按实际可成交容量水填分配；
%   scout_ladder     先用小仓试探，价格相对锚点走强且未超过预测目标时逐步加仓，
%                    到达预测收益阶梯后限速减仓，最后按时间窗口出清余仓。
%
% 统一模拟口径：
%   - 只使用 walk-forward testMask 的样本外预测；测试标签仅用于形成已实现结算；
%   - 信号在 anchorDay 收盘后可见，最早从下一交易日起成交，不读取未来高低点；
%   - 每个 generation 的连续测试段按目标周期取不重叠 cohort；
%   - 单日成交受基础活动量比例、tick 预算、日预算和整手约束；
%   - 每笔成交应用生产 liquidity-impact-v2 和当时真实 bid/ask 价差；
%   - 杠杆借款按日对 cohort 的负现金余额收取 1 bp 单利；除收盘权益外，还按真实
%     日线逐日盯市重建持仓现金、市值和强平线，记录持仓期最大回撤和强平触线次数；
%     当前只覆盖多头策略，不把尚未接线的做空/借券费/空头分红说成已覆盖；
%   - 自身冲击只作为执行成本扣除，不把“自己推高价格”的浮盈再次算成收益；
%   - 不另收佣金或手续费，因为当前生产普通订单费用率为 0；现行成本只有
%     价差、冲击与融资费。
%
% 主要输出：
%   director-profit-scenarios.csv       每个资金/杠杆/策略一行；
%   director-profit-equity-curves.csv   每个 cohort 后的净值与成本；
%   director-profit-overview.png/pdf    资金、杠杆、部署率和回撤中文总览；
%   director-profit-summary.json        参数、样本外折数和假设边界。
%
% 边界：
%   这是离线容量与收益近似，不是逐订单簿成交回放，也没有声称能预测长期趋势。
%   在更多独立存档、未来折、真实保证金强平和实机影子验证通过前，不得据此
%   宣称交易总监可以稳定盈利。

add_internal_path();
if nargin < 2
    error('SectorBourse:Training:InvalidInput', ...
        'csvPath 与 horizonDays 为必填参数');
end
horizonDays = sxb_train_internal_validate_horizon(horizonDays);
if nargin < 3 || isempty(outputDir) || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), sprintf('director-profit-h%d', horizonDays));
end
outputDir = char(string(outputDir));
opts = parse_options(varargin);

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
targetColumn = sprintf('future_return_ppm_%d', horizonDays);
required = [ ...
    "generationId", "instrumentId", "dayId", "cleanMarkRaw", "bidRaw", "askRaw", ...
    "spreadBps", "lotSizeUnits", "baseVolumeAtOpenUnits", "tickBudgetUnits", ...
    "dailyPlayerBudgetUnits", targetColumn];
sxb_train_internal_require_columns(tableData, required);
featureNames = sxb_train_internal_existing_columns( ...
    tableData, TOP_training_feature_columns().all);

generation = string(tableData.generationId);
generation = generation(:);
instrument = string(tableData.instrumentId);
instrument = instrument(:);
dayId = sxb_train_internal_numeric_column(tableData, 'dayId');
target = sxb_train_internal_numeric_column(tableData, targetColumn);
[features, finiteFeatures] = ...
    sxb_train_internal_feature_matrix(tableData, featureNames);
identityValid = isfinite(dayId) & isfinite(target) & finiteFeatures ...
    & ~ismissing(generation) & strlength(generation) > 0 ...
    & ~ismissing(instrument) & strlength(instrument) > 0;
filteredTable = tableData(identityValid, :);
filteredGeneration = generation(identityValid);
filteredInstrument = instrument(identityValid);
filteredDay = dayId(identityValid);
filteredTarget = target(identityValid);
filteredFeatures = features(identityValid, :);

fitOptions = struct('allowNoFolds', false, 'includeRawCoefficients', false);
fit = sxb_train_internal_walk_forward_ridge( ...
    filteredFeatures, filteredTarget, filteredGeneration, filteredDay, ...
    horizonDays, opts.ridgeLambda, opts.splitOptions, fitOptions);

testTable = filteredTable(fit.testIndices, :);
testGeneration = filteredGeneration(fit.testIndices);
testInstrument = filteredInstrument(fit.testIndices);
testAnchorDay = filteredDay(fit.testIndices);
testTargetDay = testAnchorDay + horizonDays;
testPrediction = fit.testPrediction;
testActual = filteredTarget(fit.testIndices);
testVolatility = extract_volatility(testTable);

% 为真实分批成交建立 generation+instrument -> day -> bar 映射。
barMap = build_bar_map(tableData, generation, instrument, dayId);
cohorts = build_cohorts( ...
    testGeneration, testInstrument, testAnchorDay, testTargetDay, ...
    testPrediction, testActual, testVolatility, horizonDays, ...
    opts.minPredictionPpm);
if isempty(cohorts)
    error('SectorBourse:Training:NoTradingCohorts', ...
        '没有形成可执行的非重叠交易 cohort');
end

if opts.entryDays == 0
    baseEntryDays = min(10, max(1, floor(horizonDays / 4)));
else
    baseEntryDays = opts.entryDays;
end
baseEntryDays = min(baseEntryDays, horizonDays);
stagedWindow = staged_windows(horizonDays, opts.maxLegDays);

scenarioRows = cell(0, 32);
curveRows = cell(0, 17);
scenarioIndex = 0;
for capital = opts.capitalScales(:)'
    for leverage = opts.leverages(:)'
        for policyIndex = 1:numel(opts.policyNames)
            policyName = opts.policyNames(policyIndex);
            executionPlan = struct( ...
                'entryDays', baseEntryDays, ...
                'exitDays', baseEntryDays, ...
                'accumulationDays', stagedWindow.accumulationDays, ...
                'stagedExitDays', stagedWindow.exitDays, ...
                'participationFraction', opts.participationFraction);
            scenarioIndex = scenarioIndex + 1;
            scenario = simulate_scenario( ...
                cohorts, barMap, capital, leverage, horizonDays, ...
                policyName, executionPlan, opts, fit.foldCount);
            metrics = scenario.summary;
            scenarioRows(end + 1, :) = { ... %#ok<AGROW>
                scenarioIndex, char(policyName), capital, leverage, ...
                metrics.finalEquity, metrics.totalReturnPpm, metrics.totalPnlCredits, ...
                metrics.cohortCount, metrics.tradeCount, ...
                metrics.grossCleanPnlCredits, metrics.spreadCostCredits, ...
                metrics.impactCostCredits, metrics.financingCostCredits, ...
                metrics.avgEntryImpactBps, metrics.avgExitImpactBps, ...
                metrics.maxPricePushBps, metrics.deploymentRatio, ...
                metrics.capacityUtilization, metrics.winRate, ...
                metrics.avgNetPerCohortPpm, metrics.maxDrawdownPpm, ...
                metrics.annualizedProxyPpm, metrics.foldCount, ...
                metrics.ladderReleaseDays, metrics.processedCohortCount, ...
                executionPlan.entryDays, executionPlan.exitDays, ...
                executionPlan.accumulationDays, executionPlan.stagedExitDays, ...
                metrics.intraperiodMaxDrawdownPpm, metrics.marginBreachCount, ...
                metrics.minMarginRatioPpm};
            for curveIndex = 1:height(scenario.curve)
                row = scenario.curve(curveIndex, :);
                curveRows(end + 1, :) = { ... %#ok<AGROW>
                    scenarioIndex, char(policyName), capital, leverage, ...
                    row.cohortIndex, row.anchorDay, row.targetDay, ...
                    row.equity, row.netPnl, row.grossCleanPnl, ...
                    row.spreadCost, row.impactCost, row.financingCost, ...
                    row.activePositions, row.deployedCleanCredits, ...
                    row.intraperiodMaxDrawdownPpm, row.marginBreach};
            end
        end
    end
end

summaryTable = cell2table(scenarioRows, 'VariableNames', { ...
    'scenarioId', 'policyName', 'initialCapitalCredits', 'leverage', ...
    'finalEquityCredits', 'totalReturnPpm', 'totalPnlCredits', ...
    'cohortCount', 'tradeCount', 'grossCleanPnlCredits', ...
    'spreadCostCredits', 'impactCostCredits', 'financingCostCredits', ...
    'avgEntryImpactBps', 'avgExitImpactBps', 'maxPricePushBps', ...
    'deploymentRatio', 'capacityUtilization', 'winRate', ...
    'avgNetPerCohortPpm', 'maxDrawdownPpm', 'annualizedProxyPpm', ...
    'foldCount', 'ladderReleaseDays', 'processedCohortCount', ...
    'baselineEntryDays', 'baselineExitDays', ...
    'stagedAccumulationDays', 'stagedExitDays', ...
    'intraperiodMaxDrawdownPpm', 'marginBreachCount', 'minMarginRatioPpm'});
curveTable = cell2table(curveRows, 'VariableNames', { ...
    'scenarioId', 'policyName', 'initialCapitalCredits', 'leverage', ...
    'cohortIndex', 'anchorDay', 'targetDay', 'equityAfterCloseCredits', ...
    'netPnlCredits', 'grossCleanPnlCredits', 'spreadCostCredits', ...
    'impactCostCredits', 'financingCostCredits', 'activePositions', ...
    'deployedCleanCredits', 'intraperiodMaxDrawdownPpm', 'marginBreach'});

if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
summaryCsv = fullfile(outputDir, 'director-profit-scenarios.csv');
curveCsv = fullfile(outputDir, 'director-profit-equity-curves.csv');
writetable(summaryTable, summaryCsv);
writetable(curveTable, curveCsv);
[overviewPng, overviewPdf] = plot_profit_overview( ...
    summaryTable, outputDir, horizonDays, opts);

result = struct();
result.csvPath = char(csvPath);
result.horizonDays = horizonDays;
result.baselineEntryDays = baseEntryDays;
result.baselineExitDays = baseEntryDays;
result.stagedAccumulationDays = stagedWindow.accumulationDays;
result.stagedExitDays = stagedWindow.exitDays;
result.policyNames = cellstr(opts.policyNames);
result.topFraction = opts.topFraction;
result.participationFraction = opts.participationFraction;
result.ridgeLambda = opts.ridgeLambda;
result.foldCount = fit.foldCount;
result.cohortCount = numel(cohorts);
result.scenarios = summaryTable;
result.equityCurves = curveTable;
result.summaryCsvPath = summaryCsv;
result.curveCsvPath = curveCsv;
result.overviewPngPath = overviewPng;
result.overviewPdfPath = overviewPdf;
result.assumptions = struct( ...
    'impactModel', 'liquidity-impact-v2', ...
    'marginFinancingDailyBps', 1, ...
    'ordinaryOrderCommissionBps', 0, ...
    'participationFraction', opts.participationFraction, ...
    'maxNameWeight', opts.maxNameWeight, ...
    'scoutFraction', opts.scoutFraction, ...
    'confirmationTolerancePpm', opts.confirmationTolerancePpm, ...
    'profitLadderLevels', opts.profitLadderLevels, ...
    'profitLadderReleases', opts.profitLadderReleases, ...
    'maxProfitReleasePerDay', opts.maxProfitReleasePerDay, ...
    'coverage', 'LONG_ONLY_LEVERED_WITH_INTRAPERIOD_MARGIN_OBSERVATION', ...
    'marginRiskModel', ['daily mark-to-market with production margin thresholds; ' ...
        'records breaches but does not execute a full forced-liquidation replay'], ...
    'execution', ['capacity-limited staged entry/exit using observed daily prices; ' ...
        'scout_ladder requires trend confirmation before adding'], ...
    'selfImpactTreatment', ['charged as execution cost; not double-counted ' ...
        'as mark-to-market gain'], ...
    'scope', 'OFFLINE_CAPACITY_SIMULATION_NOT_LIVE_TRADING_AUTHORITY');
sxb_train_internal_write_json( ...
    fullfile(outputDir, 'director-profit-summary.json'), ...
    rmfield(result, {'policyNames', 'scenarios', 'equityCurves'}));

fprintf( ...
    'DIRECTOR_PROFIT_SIMULATION=PASS cohorts=%d scenarios=%d policies=%d output=%s\n', ...
    numel(cohorts), height(summaryTable), numel(opts.policyNames), outputDir);
end

function volatility = extract_volatility(tableData)
%EXTRACT_VOLATILITY 读取过去20日波动率；缺列或非有限值保持 NaN 而不是伪装成零。
volatility = nan(height(tableData), 1);
if any(strcmp(tableData.Properties.VariableNames, 'realizedVolatility20dPpm'))
    column = tableData.realizedVolatility20dPpm;
    if isnumeric(column)
        volatility = double(column(:));
    else
        volatility = str2double(string(column(:)));
    end
end
volatility(~isfinite(volatility) | volatility <= 0) = NaN;
end

function barMap = build_bar_map(tableData, generation, instrument, dayId)
%BUILD_BAR_MAP 建立逐序列逐日执行行情，供分批成交按真实后续日价格结算。
barMap = containers.Map('KeyType', 'char', 'ValueType', 'any');
for index = 1:height(tableData)
    if ismissing(generation(index)) || ismissing(instrument(index)) ...
            || ~isfinite(dayId(index))
        continue;
    end
    clean = sxb_train_internal_numeric_column_at(tableData, index, 'cleanMarkRaw');
    bid = sxb_train_internal_numeric_column_at(tableData, index, 'bidRaw');
    ask = sxb_train_internal_numeric_column_at(tableData, index, 'askRaw');
    lot = sxb_train_internal_numeric_column_at(tableData, index, 'lotSizeUnits');
    baseVolume = sxb_train_internal_numeric_column_at( ...
        tableData, index, 'baseVolumeAtOpenUnits');
    tickBudget = sxb_train_internal_numeric_column_at( ...
        tableData, index, 'tickBudgetUnits');
    dailyBudget = sxb_train_internal_numeric_column_at( ...
        tableData, index, 'dailyPlayerBudgetUnits');
    if any(~isfinite([clean, bid, ask, lot, baseVolume, tickBudget, dailyBudget])) ...
            || clean <= 0 || bid <= 0 || ask <= 0 || lot <= 0
        continue;
    end
    key = char(generation(index) + "|" + instrument(index));
    if ~isKey(barMap, key)
        barMap(key) = containers.Map('KeyType', 'double', 'ValueType', 'any');
    end
    series = barMap(key);
    series(dayId(index)) = struct( ...
        'cleanRaw', clean, 'bidRaw', bid, 'askRaw', ask, ...
        'lot', lot, 'baseVolume', baseVolume, ...
        'tickBudget', tickBudget, 'dailyBudget', dailyBudget);
    barMap(key) = series;
end
end

function cohorts = build_cohorts( ...
        generation, instrument, anchorDay, targetDay, ...
        prediction, actual, volatility, horizonDays, minPredictionPpm)
%BUILD_COHORTS 每个 generation 的连续测试段内按目标周期取不重叠调仓日。
cohorts = struct( ...
    'generation', {}, 'anchorDay', {}, 'targetDay', {}, ...
    'instrument', {}, 'prediction', {}, 'actual', {}, 'volatility', {});
for current = unique(generation(:))'
    generationDays = unique(anchorDay(generation == current));
    if isempty(generationDays)
        continue;
    end
    breaks = [0; find(diff(generationDays) > 1); numel(generationDays)];
    for segmentIndex = 1:numel(breaks) - 1
        segment = generationDays(breaks(segmentIndex) + 1:breaks(segmentIndex + 1));
        for localIndex = 1:horizonDays:numel(segment)
            day = segment(localIndex);
            selected = generation == current & anchorDay == day ...
                & isfinite(prediction) & prediction > minPredictionPpm ...
                & isfinite(actual);
            if ~any(selected)
                continue;
            end
            selectedIndices = find(selected);
            selectedInstruments = instrument(selectedIndices);
            if numel(unique(selectedInstruments, 'stable')) ~= numel(selectedIndices)
                error('SectorBourse:Training:OverlappingTestPredictions', ...
                    ['同一 generation/instrument/anchorDay 存在多个测试折预测；' ...
                    '请使用不重叠的 TestDays 与 StepDays，不能重复下注同一预测']);
            end
            cohort = struct();
            cohort.generation = current;
            cohort.anchorDay = day;
            cohort.targetDay = targetDay(find(selected, 1));
            cohort.instrument = instrument(selectedIndices);
            cohort.prediction = prediction(selectedIndices);
            cohort.actual = actual(selectedIndices);
            cohort.volatility = volatility(selectedIndices);
            cohorts(end + 1) = cohort; %#ok<AGROW>
        end
    end
end
end

function scenario = simulate_scenario( ...
        cohorts, barMap, initialCapital, leverage, horizonDays, ...
        policyName, plan, opts, foldCount)
%SIMULATE_SCENARIO 在一个固定策略、资金和杠杆场景中逐 cohort 建仓并结算。
equity = initialCapital;
peakEquity = equity;
maxDrawdownPpm = 0;
curve = table();
totalGross = 0;
totalSpread = 0;
totalImpact = 0;
totalFinancing = 0;
totalDesiredGross = 0;
totalEntryClean = 0;
totalDeployedCapacity = 0;
tradeCount = 0;
winningCohorts = 0;
entryImpactSamples = [];
exitImpactSamples = [];
maxPressure = 0;
activeCohorts = 0;
ladderReleaseDays = 0;
intraperiodMaxDrawdownPpm = 0;
marginBreachCount = 0;
minMarginRatioPpm = Inf;
annualizationPeriods = 365 / horizonDays;
isStaged = strcmp(policyName, 'scout_ladder');
processedCohorts = 0;

for cohortIndex = 1:numel(cohorts)
    cohort = cohorts(cohortIndex);
    if equity <= 0
        break;
    end
    processedCohorts = processedCohorts + 1;
    [cohortPrediction, order] = sort(cohort.prediction, 'descend');
    selectedCount = max(1, ceil(numel(cohortPrediction) * opts.topFraction));
    selectedCount = min(selectedCount, numel(cohortPrediction));
    selectedIndices = order(1:selectedCount);
    desiredGross = equity * leverage;
    totalDesiredGross = totalDesiredGross + desiredGross;

    candidates = collect_candidates( ...
        cohort, selectedIndices, barMap, horizonDays, plan, isStaged);
    cohortEntryValue = 0;
    cohortEntryClean = 0;
    cohortExitValue = 0;
    cohortExitClean = 0;
    cohortSpread = 0;
    cohortImpact = 0;
    cohortMaxPressure = 0;
    cohortCapacity = 0;
    activePositions = 0;
    cohortLadderReleaseDays = 0;
    allFillDays = zeros(0, 1);
    allCashFlows = zeros(0, 1);
    positionEvidence = struct( ...
        'series', {}, 'anchorCleanRaw', {}, 'fillDays', {}, ...
        'fillUnits', {}, 'cashFlow', {});

    if ~isempty(candidates)
        priorWeights = policy_prior_weights(policyName, candidates, opts);
        if strcmp(policyName, 'liquidity_aware')
            targetValues = waterfill_allocate( ...
                priorWeights, [candidates.capacityValue], ...
                desiredGross, opts.maxNameWeight);
        else
            targetValues = desiredGross * priorWeights;
        end
        for candidateIndex = 1:numel(candidates)
            candidate = candidates(candidateIndex);
            targetValue = targetValues(candidateIndex);
            desiredUnits = floor( ...
                targetValue * 10000 / candidate.anchorBar.askRaw / candidate.lot) ...
                * candidate.lot;
            targetUnits = min(desiredUnits, candidate.capacityUnits);
            if targetUnits <= 0
                continue;
            end
            trade = execute_with_budget( ...
                candidate, targetUnits, targetValue, horizonDays, ...
                plan, opts, isStaged);
            if trade.filledUnits <= 0
                continue;
            end
            cohortEntryValue = cohortEntryValue + trade.entry.value;
            cohortEntryClean = cohortEntryClean + trade.entry.cleanValue;
            cohortExitValue = cohortExitValue + trade.exit.value;
            cohortExitClean = cohortExitClean + trade.exit.cleanValue;
            cohortSpread = cohortSpread + trade.entry.spreadCost + trade.exit.spreadCost;
            cohortImpact = cohortImpact + trade.entry.impactCost + trade.exit.impactCost;
            cohortMaxPressure = max([cohortMaxPressure, ...
                trade.entry.maxPressureAbs, trade.exit.maxPressureAbs]);
            cohortCapacity = cohortCapacity + candidate.capacityValue;
            entryImpactSamples(end + 1, 1) = trade.entry.weightedImpact; %#ok<AGROW>
            exitImpactSamples(end + 1, 1) = trade.exit.weightedImpact; %#ok<AGROW>
            allFillDays = [allFillDays; trade.entry.fillDays; trade.exit.fillDays]; %#ok<AGROW>
            allCashFlows = [allCashFlows; trade.entry.cashFlow; trade.exit.cashFlow]; %#ok<AGROW>
            positionEvidence(end + 1) = struct( ...
                'series', candidate.series, ...
                'anchorCleanRaw', candidate.anchorBar.cleanRaw, ...
                'fillDays', [trade.entry.fillDays; trade.exit.fillDays], ...
                'fillUnits', [trade.entry.fillUnits; trade.exit.fillUnits], ...
                'cashFlow', [trade.entry.cashFlow; trade.exit.cashFlow]); %#ok<AGROW>
            activePositions = activePositions + 1;
            tradeCount = tradeCount + 1;
            cohortLadderReleaseDays = cohortLadderReleaseDays + trade.ladderReleaseDays;
        end
    end

    financing = financing_cost(equity, allFillDays, allCashFlows);
    cohortRisk = intraperiod_margin_risk(equity, positionEvidence, leverage);
    netPnl = cohortExitValue - cohortEntryValue - financing;
    grossPnl = cohortExitClean - cohortEntryClean;
    tradingNet = cohortExitValue - cohortEntryValue;
    costClosureError = abs((grossPnl - cohortSpread - cohortImpact) - tradingNet);
    if costClosureError > max(1e-6, abs(tradingNet) * 1e-9)
        error('SectorBourse:Training:CostClosureFailure', ...
            '策略 %s 第 %d 个 cohort 的毛利、价差、冲击与净成交未闭合：%g', ...
            policyName, cohortIndex, costClosureError);
    end
    if activePositions == 0
        netPnl = 0;
        grossPnl = 0;
        financing = 0;
    end

    totalGross = totalGross + grossPnl;
    totalSpread = totalSpread + cohortSpread;
    totalImpact = totalImpact + cohortImpact;
    totalFinancing = totalFinancing + financing;
    totalEntryClean = totalEntryClean + cohortEntryClean;
    totalDeployedCapacity = totalDeployedCapacity + cohortCapacity;
    maxPressure = max(maxPressure, cohortMaxPressure);
    if activePositions > 0
        activeCohorts = activeCohorts + 1;
        ladderReleaseDays = ladderReleaseDays + cohortLadderReleaseDays;
        if netPnl > 0
            winningCohorts = winningCohorts + 1;
        end
    end
    equity = equity + netPnl;
    intraperiodMaxDrawdownPpm = max( ...
        intraperiodMaxDrawdownPpm, cohortRisk.maxDrawdownPpm);
    maxDrawdownPpm = max(maxDrawdownPpm, cohortRisk.maxDrawdownPpm);
    marginBreachCount = marginBreachCount + double(cohortRisk.marginBreach);
    minMarginRatioPpm = min(minMarginRatioPpm, cohortRisk.minMarginRatioPpm);
    peakEquity = max(peakEquity, equity);
    if peakEquity > 0
        drawdown = max(0, (peakEquity - equity) / peakEquity * 1000000);
        maxDrawdownPpm = max(maxDrawdownPpm, drawdown);
    end
    row = table( ...
        cohortIndex, cohort.anchorDay, cohort.targetDay, equity, netPnl, ...
        grossPnl, cohortSpread, cohortImpact, financing, ...
        activePositions, cohortEntryClean, cohortRisk.maxDrawdownPpm, ...
        double(cohortRisk.marginBreach), ...
        'VariableNames', {'cohortIndex', 'anchorDay', 'targetDay', ...
        'equity', 'netPnl', 'grossCleanPnl', 'spreadCost', 'impactCost', ...
        'financingCost', 'activePositions', 'deployedCleanCredits', ...
        'intraperiodMaxDrawdownPpm', 'marginBreach'});
    if isempty(curve)
        curve = row;
    else
        curve = [curve; row]; %#ok<AGROW>
    end
end

summary = struct();
summary.finalEquity = equity;
summary.totalReturnPpm = (equity / initialCapital - 1) * 1000000;
summary.totalPnlCredits = equity - initialCapital;
summary.cohortCount = activeCohorts;
summary.processedCohortCount = processedCohorts;
summary.tradeCount = tradeCount;
summary.grossCleanPnlCredits = totalGross;
summary.spreadCostCredits = totalSpread;
summary.impactCostCredits = totalImpact;
summary.financingCostCredits = totalFinancing;
summary.avgEntryImpactBps = mean_or_nan(entryImpactSamples);
summary.avgExitImpactBps = mean_or_nan(exitImpactSamples);
summary.maxPricePushBps = maxPressure;
if totalDesiredGross > 0
    summary.deploymentRatio = totalEntryClean / totalDesiredGross;
else
    summary.deploymentRatio = 0;
end
if summary.deploymentRatio > 1 + 1e-9
    error('SectorBourse:Training:LeverageBudgetExceeded', ...
        '策略 %s 实际部署比例超过 100%%：%g', ...
        char(policyName), summary.deploymentRatio);
end
if totalDeployedCapacity > 0
    summary.capacityUtilization = min(1, totalEntryClean / totalDeployedCapacity);
else
    summary.capacityUtilization = 0;
end
if activeCohorts > 0
    summary.winRate = winningCohorts / activeCohorts;
    summary.avgNetPerCohortPpm = summary.totalReturnPpm / activeCohorts;
else
    summary.winRate = NaN;
    summary.avgNetPerCohortPpm = NaN;
end
summary.maxDrawdownPpm = maxDrawdownPpm;
growth = 1 + summary.totalReturnPpm / 1000000;
if activeCohorts > 0 && growth > 0
    exponent = annualizationPeriods / activeCohorts;
    summary.annualizedProxyPpm = (growth ^ exponent - 1) * 1000000;
else
    summary.annualizedProxyPpm = NaN;
end
summary.foldCount = foldCount;
summary.ladderReleaseDays = ladderReleaseDays;
summary.intraperiodMaxDrawdownPpm = intraperiodMaxDrawdownPpm;
summary.marginBreachCount = marginBreachCount;
if isfinite(minMarginRatioPpm)
    summary.minMarginRatioPpm = minMarginRatioPpm;
else
    summary.minMarginRatioPpm = NaN;
end
scenario = struct('summary', summary, 'curve', curve);
end

function candidates = collect_candidates( ...
        cohort, selectedIndices, barMap, horizonDays, plan, isStaged)
%COLLECT_CANDIDATES 为选中公司解析锚点、执行窗口和最多可完成的整手容量。
candidates = struct( ...
    'instrument', {}, 'series', {}, 'anchorBar', {}, 'prediction', {}, ...
    'volatility', {}, 'lot', {}, 'anchorBarDay', {}, 'targetDay', {}, ...
    'anchorBarPrevious', {}, ...
    'entryWindow', {}, 'exitWindow', {}, ...
    'entryCapacityUnits', {}, 'exitCapacityUnits', {}, ...
    'capacityUnits', {}, 'capacityValue', {});
for selectedIndex = selectedIndices(:)'
    instrumentName = cohort.instrument(selectedIndex);
    key = char(cohort.generation + "|" + instrumentName);
    if ~isKey(barMap, key)
        continue;
    end
    series = barMap(key);
    anchorBar = lookup_bar(series, cohort.anchorDay);
    if isempty(anchorBar)
        continue;
    end
    if isStaged
        entryDays = plan.accumulationDays;
        exitDays = plan.stagedExitDays;
        exitWindow = cohort.targetDay - exitDays + 1:cohort.targetDay;
        if horizonDays == 1
            exitWindow = cohort.targetDay;
        end
    else
        entryDays = plan.entryDays;
        exitDays = plan.exitDays;
        exitWindow = cohort.targetDay - exitDays + 1:cohort.targetDay;
    end
    entryWindow = cohort.anchorDay + 1:cohort.anchorDay + entryDays;
    [entryCapUnits, entryCapValue] = window_capacity( ...
        series, entryWindow, anchorBar.lot, plan.participationFraction);
    [exitCapUnits, exitCapValue] = window_capacity( ...
        series, exitWindow, anchorBar.lot, plan.participationFraction);
    capacityUnits = min(entryCapUnits, exitCapUnits);
    capacityValue = min(entryCapValue, exitCapValue);
    if capacityUnits <= 0 || capacityValue <= 0
        continue;
    end
    candidate = struct();
    candidate.instrument = instrumentName;
    candidate.series = series;
    candidate.anchorBar = anchorBar;
    candidate.prediction = cohort.prediction(selectedIndex);
    candidate.volatility = cohort.volatility(selectedIndex);
    candidate.lot = anchorBar.lot;
    candidate.anchorBarDay = cohort.anchorDay;
    candidate.targetDay = cohort.targetDay;
    candidate.anchorBarPrevious = anchorBar;
    candidate.entryWindow = entryWindow;
    candidate.exitWindow = exitWindow;
    candidate.entryCapacityUnits = entryCapUnits;
    candidate.exitCapacityUnits = exitCapUnits;
    candidate.capacityUnits = capacityUnits;
    candidate.capacityValue = capacityValue;
    if isempty(candidates)
        candidates = candidate;
    else
        candidates(end + 1) = candidate; %#ok<AGROW>
    end
end
end

function weights = policy_prior_weights(policyName, candidates, opts)
%POLICY_PRIOR_WEIGHTS 根据策略形成归一化先验权重，未知策略立即失败关闭。
predictions = [candidates.prediction]';
volatilities = [candidates.volatility]';
count = numel(candidates);
switch policyName
    case {'twap_equal', 'scout_ladder'}
        weights = ones(count, 1) / count;
    case 'signal_weighted'
        scores = max(predictions, 0);
        if sum(scores) <= 0
            scores = ones(count, 1);
        end
        weights = capped_weights(scores, opts.maxNameWeight);
    case 'risk_parity'
        scores = inverse_volatility_scores(volatilities);
        weights = capped_weights(scores, opts.maxNameWeight);
    case 'liquidity_aware'
        signalScores = max(predictions, 0);
        if sum(signalScores) <= 0
            signalScores = ones(count, 1);
        end
        signalScores = signalScores / sum(signalScores);
        riskScores = inverse_volatility_scores(volatilities);
        combined = signalScores .* riskScores;
        if sum(combined) <= 0
            combined = ones(count, 1);
        end
        weights = combined / sum(combined);
    otherwise
        error('SectorBourse:Training:InvalidPolicy', ...
            '未知交易总监策略：%s', char(policyName));
end
if any(~isfinite(weights)) || abs(sum(weights) - 1) > 1e-9
    error('SectorBourse:Training:InvalidPolicyWeights', ...
        '策略 %s 的权重未归一化或包含非有限值', char(policyName));
end
end

function weights = inverse_volatility_scores(volatilities)
%INVERSE_VOLATILITY_SCORES 用过去20日实现波动率倒数近似等风险贡献。
positive = isfinite(volatilities) & volatilities > 0;
if ~any(positive)
    scores = ones(size(volatilities));
else
    replacement = median(volatilities(positive));
    adjusted = volatilities;
    adjusted(~positive) = replacement;
    scores = 1 ./ adjusted;
end
weights = scores / sum(scores);
end

function weights = capped_weights(scores, configuredCap)
%CAPPED_WEIGHTS 按正分数归一化并迭代限制单公司最大权重，余量再分配。
scores = double(scores(:));
if any(~isfinite(scores)) || any(scores < 0) || sum(scores) <= 0
    error('SectorBourse:Training:InvalidPolicyWeights', ...
        '权重分数必须有限、非负且总和为正');
end
count = numel(scores);
capWeight = max(configuredCap, 1 / count);
weights = zeros(count, 1);
active = scores > 0;
remaining = 1;
while remaining > 1e-12 && any(active)
    activeIndices = find(active);
    activeScores = scores(active);
    proposed = remaining * activeScores / sum(activeScores);
    room = capWeight - weights(active);
    over = proposed >= room - 1e-12;
    if any(over)
        cappedIndices = activeIndices(over);
        weights(cappedIndices) = capWeight;
        active(cappedIndices) = false;
        remaining = 1 - sum(weights);
    else
        weights(activeIndices) = weights(activeIndices) + proposed;
        remaining = 0;
    end
end
weights = weights / sum(weights);
end

function allocation = waterfill_allocate(prior, capacities, desiredGross, maxNameWeight)
%WATERFILL_ALLOCATE 在单公司权重上限和实际成交容量内按先验权重水填资金。
prior = double(prior(:));
capacities = double(capacities(:));
count = numel(prior);
if numel(capacities) ~= count || any(~isfinite(prior)) || any(prior < 0) ...
        || sum(prior) <= 0 || any(~isfinite(capacities)) || any(capacities < 0)
    error('SectorBourse:Training:InvalidPolicyWeights', ...
        '水填分配的先验权重与容量必须有限且非负');
end
prior = prior / sum(prior);
weightLimit = max(maxNameWeight, 1 / count) * desiredGross;
limits = min(capacities, weightLimit);
allocation = zeros(count, 1);
active = prior > 0 & limits > 0;
remaining = desiredGross;
while remaining > 1e-6 && any(active)
    activeIndices = find(active);
    activePrior = prior(active);
    proposed = remaining * activePrior / sum(activePrior);
    room = limits(active) - allocation(active);
    saturated = proposed >= room - 1e-6;
    if any(saturated)
        saturatedIndices = activeIndices(saturated);
        allocation(saturatedIndices) = limits(saturatedIndices);
        active(saturatedIndices) = false;
        remaining = desiredGross - sum(allocation);
    else
        allocation(activeIndices) = allocation(activeIndices) + proposed;
        remaining = 0;
    end
end
end

function trade = execute_twap_position(candidate, units, plan)
%EXECUTE_TWAP_POSITION 对同一目标数量分别在建仓和退出窗口均匀切片。
entry = execute_window( ...
    candidate.series, candidate.entryWindow, units, +1, candidate.lot, ...
    plan.participationFraction, 0, NaN);
if entry.filledUnits ~= units
    error('SectorBourse:Training:IncompleteExecution', ...
        'TWAP 建仓未完成：计划 %d，成交 %d', units, entry.filledUnits);
end
exit = execute_window( ...
    candidate.series, candidate.exitWindow, units, -1, candidate.lot, ...
    plan.participationFraction, entry.pressure, entry.lastFillDay);
if exit.filledUnits ~= units
    error('SectorBourse:Training:IncompleteExecution', ...
        'TWAP 退出未完成：计划 %d，成交 %d', units, exit.filledUnits);
end
trade = struct('entry', entry, 'exit', exit, ...
    'filledUnits', units, 'ladderReleaseDays', 0);
end

function trade = execute_with_budget( ...
        candidate, targetUnits, targetValue, horizonDays, plan, opts, isStaged)
%EXECUTE_WITH_BUDGET 按实际成交现金缩减目标股数，严格守住分配预算。
%
% 锚点价格只用于估算初始股数；若建仓窗口内价格上涨，同样股数会花掉更多现金。
% 因此每次完整模拟后若现金成本超出该标的预算，就按实测成本比例减少整手并重跑，
% 直到实际成本不超过预算。这样总投入不会因为价格上涨突破权益和杠杆上限。
units = targetUnits;
lot = candidate.lot;
for attempt = 1:24
    if units < lot
        trade = struct('entry', empty_execution(0, NaN), ...
            'exit', empty_execution(0, NaN), ...
            'filledUnits', 0, 'ladderReleaseDays', 0);
        return;
    end
    if isStaged
        trade = execute_scout_ladder( ...
            candidate, units, horizonDays, plan, opts);
    else
        trade = execute_twap_position(candidate, units, plan);
    end
    if trade.filledUnits <= 0 || trade.entry.value <= targetValue * (1 + 1e-12)
        return;
    end
    scale = min(1 - 1e-9, targetValue / trade.entry.value);
    nextUnits = floor(units * scale / lot) * lot;
    if nextUnits >= units
        nextUnits = units - lot;
    end
    units = max(0, nextUnits);
end
error('SectorBourse:Training:BudgetConvergenceFailure', ...
    '策略目标股数在 24 次预算缩减后仍未收敛');
end

function trade = execute_scout_ladder(candidate, targetUnits, horizonDays, plan, opts)
%EXECUTE_SCOUT_LADDER 小仓试探、趋势确认加仓、预测收益阶梯限速减仓。
%
% 该策略只增加已经过价格确认的仓位，不以下跌摊平代替趋势确认。收益阶梯按
% anchorCleanMark * (1 + predictedReturnPpm * level) 计算，达到某一档只授权
% 卖出对应比例，并且每日最多释放固定比例，避免跳空时一次清仓。
entryStart = candidate.anchorBarDay + 1;
accumulationDays = plan.accumulationDays;
entryWindow = entryStart:entryStart + accumulationDays - 1;
entry = empty_execution(0, NaN);
anchor = candidate.anchorBarPrevious;
targetPrice = anchor.cleanRaw * (1 + candidate.prediction / 1000000);
confirmationPrice = anchor.cleanRaw * ...
    (1 + opts.confirmationTolerancePpm / 1000000);
lot = candidate.lot;

scoutPlanned = floor(targetUnits * opts.scoutFraction / lot) * lot;
if scoutPlanned < lot && targetUnits >= lot
    scoutPlanned = lot;
end
scoutPlanned = min(targetUnits, scoutPlanned);
scoutRemaining = scoutPlanned;
addRemaining = targetUnits - scoutPlanned;
scoutDays = min(accumulationDays, max(1, ceil(accumulationDays / 3)));

for dayIndex = 1:numel(entryWindow)
    day = entryWindow(dayIndex);
    bar = lookup_bar(candidate.series, day);
    if isempty(bar)
        continue;
    end
    dayCap = daily_capacity_units(bar, opts.participationFraction, lot);
    if dayCap <= 0
        continue;
    end
    if dayIndex <= scoutDays && scoutRemaining > 0
        daysLeft = scoutDays - dayIndex + 1;
        desired = ceil(scoutRemaining / daysLeft / lot) * lot;
        allowed = bar.cleanRaw <= targetPrice;
        if allowed && desired > 0
            quantity = min([scoutRemaining, dayCap, desired]);
            quantity = floor(quantity / lot) * lot;
            if quantity > 0
                entry = append_fill(entry, bar, day, quantity, +1, lot);
                scoutRemaining = scoutRemaining - quantity;
            end
        end
    elseif addRemaining > 0
        daysLeft = accumulationDays - dayIndex + 1;
        desired = ceil(addRemaining / daysLeft / lot) * lot;
        confirmed = bar.cleanRaw >= confirmationPrice && bar.cleanRaw <= targetPrice;
        if confirmed && desired > 0
            quantity = min([addRemaining, dayCap, desired]);
            quantity = floor(quantity / lot) * lot;
            if quantity > 0
                entry = append_fill(entry, bar, day, quantity, +1, lot);
                addRemaining = addRemaining - quantity;
            end
        end
    end
end

if entry.filledUnits <= 0
    trade = struct('entry', entry, 'exit', empty_execution(entry.pressure, entry.lastFillDay), ...
        'filledUnits', 0, 'ladderReleaseDays', 0);
    return;
end

exitWindow = candidate.exitWindow;
validExitDays = zeros(1, 0);
for day = exitWindow
    if ~isempty(lookup_bar(candidate.series, day))
        validExitDays(end + 1) = day; %#ok<AGROW>
    end
end
exit = empty_execution(entry.pressure, entry.lastFillDay);
heldAtExitStart = entry.filledUnits;
soldUnits = 0;
ladderReleaseDays = 0;
ladderPrices = anchor.cleanRaw * ...
    (1 + candidate.prediction / 1000000 * opts.profitLadderLevels(:));
lastExitStart = candidate.targetDay - plan.stagedExitDays + 1;
if horizonDays == 1
    lastExitStart = candidate.targetDay;
end
dailyLadderCap = floor( ...
    heldAtExitStart * opts.maxProfitReleasePerDay / lot) * lot;
if dailyLadderCap < lot
    dailyLadderCap = lot;
end

for dayIndex = 1:numel(validExitDays)
    day = validExitDays(dayIndex);
    bar = lookup_bar(candidate.series, day);
    dayCap = daily_capacity_units(bar, opts.participationFraction, lot);
    if dayCap <= 0
        continue;
    end
    currentHeld = heldAtExitStart - soldUnits;
    if currentHeld <= 0
        break;
    end
    stage = sum(bar.cleanRaw >= ladderPrices);
    if stage > 0
        cumulativeFraction = sum(opts.profitLadderReleases(1:stage));
        authorizedTarget = floor(heldAtExitStart * cumulativeFraction / lot) * lot;
        ladderWant = max(0, authorizedTarget - soldUnits);
        ladderWant = min(ladderWant, dailyLadderCap);
    else
        ladderWant = 0;
    end
    timeWant = 0;
    if day >= lastExitStart
        daysLeft = numel(validExitDays) - dayIndex + 1;
        futureCapacity = 0;
        for futureIndex = dayIndex + 1:numel(validExitDays)
            futureBar = lookup_bar(candidate.series, validExitDays(futureIndex));
            futureCapacity = futureCapacity ...
                + daily_capacity_units(futureBar, opts.participationFraction, lot);
        end
        requiredNow = max(0, currentHeld - futureCapacity);
        timeWant = max( ...
            ceil(currentHeld / daysLeft / lot) * lot, requiredNow);
    end
    desiredSell = min(currentHeld, max(ladderWant, timeWant));
    quantity = min([desiredSell, dayCap, currentHeld]);
    quantity = floor(quantity / lot) * lot;
    if quantity <= 0
        continue;
    end
    before = exit.filledUnits;
    exit = append_fill(exit, bar, day, quantity, -1, lot);
    filledThisDay = exit.filledUnits - before;
    soldUnits = soldUnits + filledThisDay;
    if ladderWant > 0 && filledThisDay > 0
        ladderReleaseDays = ladderReleaseDays + 1;
    end
end
if soldUnits ~= entry.filledUnits
    error('SectorBourse:Training:IncompleteExecution', ...
        'scout_ladder 未在目标日前清仓：持仓 %d，卖出 %d', ...
        entry.filledUnits, soldUnits);
end
trade = struct('entry', entry, 'exit', exit, ...
    'filledUnits', entry.filledUnits, 'ladderReleaseDays', ladderReleaseDays);
end

function execution = execute_window( ...
        series, windowDays, units, sideSign, lot, participationFraction, ...
        initialPressure, initialLastFillDay)
%EXECUTE_WINDOW 在指定窗口内均匀切片成交，并返回现金流与成本证据。
execution = empty_execution(initialPressure, initialLastFillDay);
remaining = units;
validDays = zeros(1, 0);
for candidateDay = windowDays
    if ~isempty(lookup_bar(series, candidateDay))
        validDays(end + 1) = candidateDay; %#ok<AGROW>
    end
end
for dayIndex = 1:numel(validDays)
    if remaining <= 0
        break;
    end
    day = validDays(dayIndex);
    bar = lookup_bar(series, day);
    dayCap = daily_capacity_units(bar, participationFraction, lot);
    if dayCap <= 0
        continue;
    end
    daysLeft = numel(validDays) - dayIndex + 1;
    futureCapacity = 0;
    for futureIndex = dayIndex + 1:numel(validDays)
        futureBar = lookup_bar(series, validDays(futureIndex));
        futureCapacity = futureCapacity ...
            + daily_capacity_units(futureBar, participationFraction, lot);
    end
    evenDesired = ceil(remaining / daysLeft / lot) * lot;
    requiredNow = max(0, remaining - futureCapacity);
    desired = max(evenDesired, requiredNow);
    quantity = min([remaining, dayCap, max(lot, desired)]);
    quantity = floor(quantity / lot) * lot;
    if quantity <= 0
        continue;
    end
    execution = append_fill(execution, bar, day, quantity, sideSign, lot);
    remaining = remaining - quantity;
end
if isempty(validDays)
    execution.filledUnits = 0;
end
end

function execution = append_fill(execution, bar, day, quantity, sideSign, lot)
%APPEND_FILL 应用生产冲击公式，记录成交现金流、价差和冲击成本。
if quantity <= 0
    return;
end
gapDays = 0;
if ~isnan(execution.lastFillDay)
    gapDays = max(0, day - execution.lastFillDay);
end
retentionPerDay = 0.88 ^ 12;
[averageImpactBps, nextPressureBps, ~] = ...
    sxb_train_internal_liquidity_impact( ...
    execution.pressure, quantity, bar.baseVolume, sideSign, retentionPerDay, gapDays);
if sideSign > 0
    basePrice = bar.askRaw;
    fillPrice = basePrice * (1 + averageImpactBps / 10000);
    cashMagnitude = fillPrice * quantity / 10000;
    spreadCost = (bar.askRaw - bar.cleanRaw) * quantity / 10000;
    impactCost = abs(fillPrice - basePrice) * quantity / 10000;
    cleanValue = bar.cleanRaw * quantity / 10000;
    execution.cashFlow(end + 1, 1) = -cashMagnitude;
else
    basePrice = bar.bidRaw;
    fillPrice = basePrice * (1 - averageImpactBps / 10000);
    cashMagnitude = fillPrice * quantity / 10000;
    spreadCost = (bar.cleanRaw - bar.bidRaw) * quantity / 10000;
    impactCost = abs(fillPrice - basePrice) * quantity / 10000;
    cleanValue = bar.cleanRaw * quantity / 10000;
    execution.cashFlow(end + 1, 1) = cashMagnitude;
end
execution.fillDays(end + 1, 1) = day;
execution.fillUnits(end + 1, 1) = sideSign * quantity;
execution.value = execution.value + cashMagnitude;
execution.cleanValue = execution.cleanValue + cleanValue;
execution.spreadCost = execution.spreadCost + spreadCost;
execution.impactCost = execution.impactCost + impactCost;
execution.weightedNumerator = execution.weightedNumerator ...
    + averageImpactBps * quantity * bar.cleanRaw;
execution.weightedDenominator = execution.weightedDenominator ...
    + quantity * bar.cleanRaw;
execution.filledUnits = execution.filledUnits + quantity;
execution.pressure = nextPressureBps;
execution.lastFillDay = day;
execution.maxPressureAbs = max(execution.maxPressureAbs, abs(nextPressureBps));
if execution.weightedDenominator > 0
    execution.weightedImpact = execution.weightedNumerator ...
        / execution.weightedDenominator;
end
end

function execution = empty_execution(initialPressure, initialLastFillDay)
%EMPTY_EXECUTION 初始化成交汇总，保留跨建仓/退出传播的冲击压力。
execution = struct( ...
    'value', 0, 'cleanValue', 0, 'spreadCost', 0, 'impactCost', 0, ...
    'filledUnits', 0, 'pressure', initialPressure, 'lastFillDay', initialLastFillDay, ...
    'maxPressureAbs', abs(initialPressure), 'weightedNumerator', 0, ...
    'weightedDenominator', 0, 'weightedImpact', NaN, ...
    'fillDays', zeros(0, 1), 'fillUnits', zeros(0, 1), ...
    'cashFlow', zeros(0, 1));
end

function [capacityUnits, capacityValue] = window_capacity( ...
        series, windowDays, lot, participationFraction)
%WINDOW_CAPACITY 汇总窗口内每日可成交整手容量及按干净价估计的名义容量。
capacityUnits = 0;
capacityValue = 0;
for day = windowDays
    bar = lookup_bar(series, day);
    if isempty(bar)
        continue;
    end
    cap = daily_capacity_units(bar, participationFraction, lot);
    capacityUnits = capacityUnits + cap;
    capacityValue = capacityValue + cap * bar.cleanRaw / 10000;
end
end

function units = daily_capacity_units(bar, participationFraction, lot)
%DAILY_CAPACITY_UNITS 按活动量比例、tick/日预算和整手计算单日最大成交。
rawCap = min([bar.baseVolume * participationFraction, ...
    bar.tickBudget, bar.dailyBudget]);
units = max(0, floor(rawCap / lot) * lot);
end

function financing = financing_cost(initialEquity, fillDays, cashFlows)
%FINANCING_COST 按 cohort 负现金余额逐日计 1 bp 单利，不把未借入资金计息。
if isempty(fillDays) || isempty(cashFlows)
    financing = 0;
    return;
end
firstDay = min(fillDays);
lastDay = max(fillDays);
span = round(lastDay - firstDay) + 1;
if span <= 0
    financing = 0;
    return;
end
offsets = round(fillDays - firstDay) + 1;
if any(offsets < 1 | offsets > span)
    error('SectorBourse:Training:InvalidFinanceLedger', ...
        '融资现金流日不属于 cohort 时间范围');
end
dailyFlow = accumarray(offsets, cashFlows(:), [span, 1], @sum, 0);
cash = initialEquity;
financing = 0;
for dayIndex = 1:span
    cash = cash + dailyFlow(dayIndex);
    borrowed = max(0, -cash);
    financing = financing + borrowed * (1 / 10000);
end
end

function risk = intraperiod_margin_risk(initialEquity, positions, leverage)
%INTRAPERIOD_MARGIN_RISK 按真实日线路径逐日盯市并检测保证金强平线。
%
% 旧实现只在 cohort 收盘看权益，会漏掉持仓期间先暴跌后反弹和杠杆触线。
% 本函数用每笔成交日和 signed units 重建逐日现金、持仓市值与总敞口，按生产
% MarginLeverageV1 的 60% 维持/46% 强平比例判断是否触线，并计入逐日 1 bp
% 融资计提。它只报告风险证据，不假装已经执行完整逐笔强平引擎。
risk = struct('maxDrawdownPpm', 0, 'marginBreach', false, ...
    'minMarginRatioPpm', Inf);
if isempty(positions)
    return;
end
allDays = vertcat(positions.fillDays);
if isempty(allDays)
    return;
end
firstDay = min(allDays);
lastDay = max(allDays);
positionCount = numel(positions);
units = zeros(positionCount, 1);
marks = zeros(positionCount, 1);
for positionIndex = 1:positionCount
    marks(positionIndex) = positions(positionIndex).anchorCleanRaw;
end
cash = initialEquity;
peakEquity = initialEquity;
maxDrawdownPpm = 0;
marginBreach = false;
minRatio = Inf;
halfUnits = max(2, round(2 * leverage));
initialMarginPpm = ceil(2000000 / halfUnits);
% 生产规则对“初始保证金”直接取 46% 作为强硬平线，不是在 60% 维持线上再乘 46%。
% 例如 5 倍杠杆：初始 20%、维持 12%、强平 9.2%，不能用 5.52% 提前报触线。
liquidationMarginPpm = floor(initialMarginPpm * 46 / 100);
for day = firstDay:lastDay
    for positionIndex = 1:positionCount
        evidence = positions(positionIndex);
        fillMask = evidence.fillDays == day;
        if any(fillMask)
            cash = cash + sum(evidence.cashFlow(fillMask));
            units(positionIndex) = units(positionIndex) ...
                + sum(evidence.fillUnits(fillMask));
        end
        if units(positionIndex) ~= 0
            bar = lookup_bar(evidence.series, day);
            if ~isempty(bar)
                marks(positionIndex) = bar.cleanRaw;
            elseif marks(positionIndex) <= 0
                error('SectorBourse:Training:MissingRiskMark', ...
                    '持仓在第 %d 日缺少可用的盯市价格', day);
            end
        end
    end
    borrowed = max(0, -cash);
    cash = cash - borrowed * (1 / 10000);
    marketValue = sum(units .* marks) / 10000;
    markedEquity = cash + marketValue;
    grossExposure = sum(abs(units) .* marks) / 10000;
    peakEquity = max(peakEquity, markedEquity);
    if peakEquity > 0
        drawdown = max(0, (peakEquity - markedEquity) / peakEquity * 1000000);
        maxDrawdownPpm = max(maxDrawdownPpm, drawdown);
    end
    if grossExposure > 0
        marginRatioPpm = markedEquity / grossExposure * 1000000;
        minRatio = min(minRatio, marginRatioPpm);
        if markedEquity <= 0 || marginRatioPpm <= liquidationMarginPpm
            marginBreach = true;
        end
    end
end
risk.maxDrawdownPpm = maxDrawdownPpm;
risk.marginBreach = marginBreach;
risk.minMarginRatioPpm = minRatio;
end

function windows = staged_windows(horizonDays, maxLegDays)
%STAGED_WINDOWS 为试探加仓和分批退出分配互不重叠的执行窗口。
accumulationDays = min(maxLegDays, max(1, floor(max(1, horizonDays - 1) / 2)));
holdingBuffer = min(1, max(0, horizonDays - accumulationDays - 1));
exitDays = min(maxLegDays, max(1, horizonDays - accumulationDays - holdingBuffer));
if horizonDays == 1
    exitDays = 1;
end
windows = struct('accumulationDays', accumulationDays, 'exitDays', exitDays);
end

function bar = lookup_bar(series, day)
%LOOKUP_BAR 查询某序列某交易日 bar；缺失返回空，不补造价格。
if isKey(series, day)
    bar = series(day);
else
    bar = [];
end
end

function value = mean_or_nan(values)
if isempty(values)
    value = NaN;
else
    value = mean(values, 'omitnan');
end
end

function opts = parse_options(arguments)
%PARSE_OPTIONS 解析离线模拟选项并统一校验范围，未知或非法值立即失败。
opts = struct( ...
    'capitalScales', [1e6, 1e7, 1e8, 1e9, 1e10], ...
    'leverages', [1, 2, 5], ...
    'topFraction', 0.2, ...
    'ridgeLambda', 1000, ...
    'participationFraction', 0.1, ...
    'entryDays', 0, ...
    'minPredictionPpm', 0, ...
    'policyNames', ["twap_equal", "signal_weighted", "risk_parity", ...
        "liquidity_aware", "scout_ladder"], ...
    'maxNameWeight', 0.35, ...
    'maxLegDays', 20, ...
    'scoutFraction', 0.25, ...
    'confirmationTolerancePpm', 0, ...
    'profitLadderLevels', [0.5, 0.75, 1.0, 1.25], ...
    'profitLadderReleases', [0.15, 0.15, 0.20, 0.20], ...
    'maxProfitReleasePerDay', 0.20, ...
    'splitOptions', {{ ...
        'InitialTrainDays', 60, 'ValidationDays', 15, 'TestDays', 15, ...
        'StepDays', 30, 'EmbargoDays', 2, 'MaxTrainDays', 366}});
if mod(numel(arguments), 2) ~= 0
    error('SectorBourse:Training:InvalidInput', '可选参数必须为名称/值对');
end
for index = 1:2:numel(arguments)
    name = lower(char(string(arguments{index})));
    value = arguments{index + 1};
    switch name
        case 'capitalscales'
            opts.capitalScales = double(value(:));
        case 'leverages'
            opts.leverages = double(value(:));
        case 'topfraction'
            opts.topFraction = double(value);
        case 'ridgelambda'
            opts.ridgeLambda = sxb_train_internal_validate_ridge_lambda(value);
        case 'participationfraction'
            opts.participationFraction = double(value);
        case 'entrydays'
            opts.entryDays = double(value);
        case 'minpredictionppm'
            opts.minPredictionPpm = double(value);
        case 'policynames'
            names = string(value);
            names = unique(names(:)', 'stable');
            opts.policyNames = lower(names);
        case 'maxnameweight'
            opts.maxNameWeight = double(value);
        case 'maxlegdays'
            opts.maxLegDays = double(value);
        case 'scoutfraction'
            opts.scoutFraction = double(value);
        case 'confirmationtoleranceppm'
            opts.confirmationTolerancePpm = double(value);
        case 'profitladderlevels'
            opts.profitLadderLevels = double(value(:))';
        case 'profitladderreleases'
            opts.profitLadderReleases = double(value(:))';
        case 'maxprofitreleaseperday'
            opts.maxProfitReleasePerDay = double(value);
        case {'initialtraindays', 'validationdays', 'testdays', ...
                'stepdays', 'purgedays', 'embargodays', 'maxtraindays'}
            opts.splitOptions(end + 1:end + 2) = ...
                {arguments{index}, arguments{index + 1}}; %#ok<AGROW>
        otherwise
            error('SectorBourse:Training:InvalidInput', ...
                '未知模拟选项：%s', arguments{index});
    end
end
validate_options(opts);
end

function validate_options(opts)
%VALIDATE_OPTIONS 统一校验资金、策略权重、阶梯和窗口参数。
if isempty(opts.capitalScales) || any(~isfinite(opts.capitalScales)) ...
        || any(opts.capitalScales <= 0)
    error('SectorBourse:Training:InvalidInput', 'CapitalScales 必须为正数');
end
if isempty(opts.leverages) || any(~isfinite(opts.leverages)) ...
        || any(opts.leverages < 1 | opts.leverages > 5) ...
        || any(abs(2 * opts.leverages - round(2 * opts.leverages)) > 1e-9)
    error('SectorBourse:Training:InvalidInput', ...
        'Leverages 必须是生产支持的 1.0–5.0 倍半档杠杆');
end
if ~isscalar(opts.topFraction) || ~isfinite(opts.topFraction) ...
        || opts.topFraction <= 0 || opts.topFraction > 1
    error('SectorBourse:Training:InvalidInput', 'TopFraction 必须在 (0,1]');
end
if ~isscalar(opts.participationFraction) || ~isfinite(opts.participationFraction) ...
        || opts.participationFraction <= 0 || opts.participationFraction > 1
    error('SectorBourse:Training:InvalidInput', 'ParticipationFraction 必须在 (0,1]');
end
if ~isscalar(opts.entryDays) || ~isfinite(opts.entryDays) ...
        || opts.entryDays < 0 || opts.entryDays ~= floor(opts.entryDays)
    error('SectorBourse:Training:InvalidInput', ...
        'EntryDays 必须为非负整数，0 表示按周期自动选择');
end
if ~isscalar(opts.minPredictionPpm) || ~isfinite(opts.minPredictionPpm)
    error('SectorBourse:Training:InvalidInput', 'MinPredictionPpm 必须有限');
end
allowedPolicies = ["twap_equal", "signal_weighted", "risk_parity", ...
    "liquidity_aware", "scout_ladder"];
if isempty(opts.policyNames) || any(opts.policyNames == "") ...
        || any(~ismember(opts.policyNames, allowedPolicies))
    error('SectorBourse:Training:InvalidInput', ...
        'PolicyNames 仅支持：%s', strjoin(cellstr(allowedPolicies), ', '));
end
if ~isscalar(opts.maxNameWeight) || ~isfinite(opts.maxNameWeight) ...
        || opts.maxNameWeight <= 0 || opts.maxNameWeight > 1
    error('SectorBourse:Training:InvalidInput', 'MaxNameWeight 必须在 (0,1]');
end
if ~isscalar(opts.maxLegDays) || ~isfinite(opts.maxLegDays) ...
        || opts.maxLegDays < 1 || opts.maxLegDays ~= floor(opts.maxLegDays)
    error('SectorBourse:Training:InvalidInput', 'MaxLegDays 必须为正整数');
end
if ~isscalar(opts.scoutFraction) || ~isfinite(opts.scoutFraction) ...
        || opts.scoutFraction <= 0 || opts.scoutFraction > 1
    error('SectorBourse:Training:InvalidInput', 'ScoutFraction 必须在 (0,1]');
end
if ~isscalar(opts.confirmationTolerancePpm) ...
        || ~isfinite(opts.confirmationTolerancePpm) ...
        || opts.confirmationTolerancePpm < 0
    error('SectorBourse:Training:InvalidInput', ...
        'ConfirmationTolerancePpm 必须为非负数');
end
levels = opts.profitLadderLevels;
releases = opts.profitLadderReleases;
if isempty(levels) || any(~isfinite(levels)) || any(levels <= 0) ...
        || any(diff(levels) <= 0)
    error('SectorBourse:Training:InvalidInput', ...
        'ProfitLadderLevels 必须为严格递增正数');
end
if numel(releases) ~= numel(levels) || any(~isfinite(releases)) ...
        || any(releases < 0) || any(releases > 1) || sum(releases) > 1 + 1e-12
    error('SectorBourse:Training:InvalidInput', ...
        'ProfitLadderReleases 必须与档位等长，各项位于 [0,1] 且总和不超过 1');
end
if ~isscalar(opts.maxProfitReleasePerDay) ...
        || ~isfinite(opts.maxProfitReleasePerDay) ...
        || opts.maxProfitReleasePerDay <= 0 || opts.maxProfitReleasePerDay > 1
    error('SectorBourse:Training:InvalidInput', ...
        'MaxProfitReleasePerDay 必须在 (0,1]');
end
end

function [pngPath, pdfPath] = plot_profit_overview( ...
        summaryTable, outputDir, horizonDays, opts)
%PLOT_PROFIT_OVERVIEW 生成资金规模、杠杆、部署率和回撤四联中文总览。
fontName = choose_font();
figureColor = [0.06, 0.09, 0.14];
policyNames = opts.policyNames;
policyLabels = arrayfun(@policy_display_name, policyNames, 'UniformOutput', false);
colors = [ ...
    0.12, 0.36, 0.70; ...
    0.86, 0.33, 0.10; ...
    0.05, 0.56, 0.48; ...
    0.49, 0.28, 0.68; ...
    0.68, 0.47, 0.05];
if size(colors, 1) < numel(policyNames)
    colors = lines(numel(policyNames));
end
fig = figure('Visible', 'off', 'Color', 'w', ...
    'Position', [40, 30, 1760, 1480], ...
    'DefaultAxesFontName', fontName, 'DefaultTextFontName', fontName);
cleanup = onCleanup(@() close(fig)); %#ok<NASGU>
layout = tiledlayout(fig, 3, 2, 'TileSpacing', 'compact', 'Padding', 'compact');
title(layout, sprintf( ...
    ['交易总监策略与容量近似 | 样本外未来%d日 | %d种策略\n' ...
     '同一批样本外预测、同一成本口径；下方读图区说明每种策略与四个面板的口径'], ...
    horizonDays, numel(policyNames)), ...
    'Interpreter', 'none', 'FontName', fontName, ...
    'FontWeight', 'bold', 'Color', figureColor);

leverages = sort(unique(double(summaryTable.leverage)));
ax1 = nexttile(layout, 1);
plot_return_curves(ax1, summaryTable, policyNames, policyLabels, leverages(1), colors, ...
    sprintf('%d倍杠杆：样本外累计净收益率（0%%=不赚不亏；越靠右资金越大）', ...
    leverages(1)), fontName);
ax2 = nexttile(layout, 2);
plot_return_curves(ax2, summaryTable, policyNames, policyLabels, leverages(end), colors, ...
    sprintf('%d倍杠杆：样本外累计净收益率（右端下降=容量或冲击约束增强）', ...
    leverages(end)), fontName);

ax3 = nexttile(layout, 3);
hold(ax3, 'on');
capitalScale = unique(double(summaryTable.initialCapitalCredits));
maxLeverage = leverages(end);
for policyIndex = 1:numel(policyNames)
    selected = strcmp(string(summaryTable.policyName), policyNames(policyIndex)) ...
        & double(summaryTable.leverage) == maxLeverage;
    plot(ax3, double(summaryTable.initialCapitalCredits(selected)), ...
        double(summaryTable.deploymentRatio(selected)), '-o', ...
        'Color', colors(policyIndex, :), 'LineWidth', 1.6, ...
        'MarkerSize', 4, 'MarkerFaceColor', colors(policyIndex, :), ...
        'DisplayName', policyLabels{policyIndex});
end
set(ax3, 'XScale', 'log');
set_capital_ticks(ax3, capitalScale);
grid(ax3, 'on');
ylim(ax3, [0, max(1, max(double(summaryTable.deploymentRatio)) * 1.1)]);
xlabel(ax3, '初始资金（信用点，对数轴）');
ylabel(ax3, '实际部署资金 / 目标资金');
title(ax3, sprintf( ...
    '%d倍杠杆：目标仓位实际部署率（100%%=按计划完整投入，越低=容量或确认条件限制）', ...
    maxLeverage));
legend(ax3, 'Location', 'best');
style_axis(ax3, figureColor, fontName);

ax4 = nexttile(layout, 4);
focusCapital = 1e8;
nearestIndex = find(abs(capitalScale - focusCapital) == ...
    min(abs(capitalScale - focusCapital)), 1);
focusCapital = capitalScale(nearestIndex);
drawdownMatrix = nan(numel(policyNames), numel(leverages));
for policyIndex = 1:numel(policyNames)
    for leverageIndex = 1:numel(leverages)
        selected = strcmp(string(summaryTable.policyName), policyNames(policyIndex)) ...
            & double(summaryTable.initialCapitalCredits) == focusCapital ...
            & double(summaryTable.leverage) == leverages(leverageIndex);
        if any(selected)
            drawdownMatrix(policyIndex, leverageIndex) = ...
                max(0, double(summaryTable.maxDrawdownPpm(find(selected, 1)))) / 10000;
        end
    end
end
bar(ax4, 1:numel(policyNames), drawdownMatrix, 'grouped');
grid(ax4, 'on');
xticks(ax4, 1:numel(policyNames));
xticklabels(ax4, policyLabels);
xtickangle(ax4, 20);
xlabel(ax4, '交易总监策略');
ylabel(ax4, '最大回撤（占初始权益 %）');
title(ax4, sprintf( ...
    '%s资金：含逐日盯市的最大回撤（柱越矮越稳；需与收益和部署率合看）', ...
    format_capital(focusCapital)));
legend(ax4, arrayfun(@(value) sprintf('%d倍', value), leverages, ...
    'UniformOutput', false), 'Location', 'north', 'Orientation', 'horizontal');
finiteDrawdown = drawdownMatrix(isfinite(drawdownMatrix));
if isempty(finiteDrawdown)
    ylim(ax4, [0, 1]);
else
    ylim(ax4, [0, max(1, max(finiteDrawdown) * 1.35)]);
end
style_axis(ax4, figureColor, fontName);

leftGuideAxes = nexttile(layout, 5);
rightGuideAxes = nexttile(layout, 6);
axis(leftGuideAxes, 'off');
axis(rightGuideAxes, 'off');
leftGuide = sprintf([ ...
    '【五种策略做什么】\n' ...
    '等权分时：预测为正的前一档公司等权，建仓与退出在窗口内均匀切片。\n' ...
    '信号加权：仍取前一档，按正预测强度分配，并限制单公司最大权重。\n' ...
    '波动率配额：按过去20日实现波动率倒数分配，降低高波动公司占比。\n' ...
    '容量水填：综合信号与低波动先验，按实际可成交容量和权重上限分配。\n' ...
    '试探加仓：先投25%%小仓；价格走强且未超预测目标才加仓；到预测收益\n' ...
    '        50%%/75%%/100%%/125%%阶梯后每日最多减仓20%%，余仓末期出清。']);
rightGuide = sprintf([ ...
    '【读图顺序、成本与边界】\n' ...
    '1. 上排先横向比较同一资金处哪条策略收益高，再往右看资金变大后曲线是否骤降。\n' ...
    '2. 左下看实际部署率；试探加仓偏低通常不是容量不足，而是趋势确认未满足。\n' ...
    '3. 右下只比较同资金、同杠杆的逐日盯市回撤；低回撤可能只是仓位低，必须结合上排收益。\n' ...
    '4. 成本闭合：净盈亏=干净价毛利-价差-冲击-融资；融资按每日负现金余额收取万分之一单利。\n' ...
    '5. 当前仅做多并记录保证金触线；尚未接做空、借券费和完整强平回放。\n' ...
    '6. 结果来自单份594天离线归档，只是容量证据，不代表未来或稳定实盘收益。']);
text(leftGuideAxes, 0.00, 0.98, leftGuide, ...
    'Units', 'normalized', 'VerticalAlignment', 'top', ...
    'HorizontalAlignment', 'left', 'Interpreter', 'none', ...
    'FontName', fontName, 'FontSize', 8.8, 'Color', figureColor);
text(rightGuideAxes, 0.00, 0.98, rightGuide, ...
    'Units', 'normalized', 'VerticalAlignment', 'top', ...
    'HorizontalAlignment', 'left', 'Interpreter', 'none', ...
    'FontName', fontName, 'FontSize', 8.8, 'Color', figureColor);

pngPath = fullfile(outputDir, 'director-profit-overview.png');
pdfPath = fullfile(outputDir, 'director-profit-overview.pdf');
if exist('exportgraphics', 'file') == 2
    exportgraphics(fig, pngPath, 'Resolution', 180, 'BackgroundColor', 'white');
    exportgraphics(fig, pdfPath, 'ContentType', 'vector', ...
        'BackgroundColor', 'white');
else
    print(fig, '-dpng', '-r180', pngPath);
    print(fig, '-dpdf', '-bestfit', pdfPath);
end
end

function plot_return_curves( ...
        ax, summaryTable, policyNames, policyLabels, leverage, colors, titleText, fontName)
%PLOT_RETURN_CURVES 绘制指定杠杆下各策略净收益率随资金规模的曲线。
hold(ax, 'on');
capitals = unique(double(summaryTable.initialCapitalCredits));
for policyIndex = 1:numel(policyNames)
    selected = strcmp(string(summaryTable.policyName), policyNames(policyIndex)) ...
        & double(summaryTable.leverage) == leverage;
    [capitalValues, order] = sort(double(summaryTable.initialCapitalCredits(selected)));
    returns = double(summaryTable.totalReturnPpm(selected));
    returns = returns(order) / 10000;
    if isempty(capitalValues)
        continue;
    end
    plot(ax, capitalValues, returns, '-o', ...
        'Color', colors(policyIndex, :), 'LineWidth', 1.6, ...
        'MarkerSize', 4, 'MarkerFaceColor', colors(policyIndex, :), ...
        'DisplayName', policyLabels{policyIndex});
end

set(ax, 'XScale', 'log');
set_capital_ticks(ax, capitals);
grid(ax, 'on');
xlabel(ax, '初始资金（信用点，对数轴）');
ylabel(ax, '累计净收益率（%）');
title(ax, titleText);
legend(ax, 'Location', 'best');
style_axis(ax, [0.06, 0.09, 0.14], fontName);
end

function label = policy_display_name(policyName)
%POLICY_DISPLAY_NAME 将稳定策略标识转换为图中不触发下标的简短中文名称。
switch char(policyName)
    case 'twap_equal'
        label = '等权分时';
    case 'signal_weighted'
        label = '信号加权';
    case 'risk_parity'
        label = '波动率配额';
    case 'liquidity_aware'
        label = '容量水填';
    case 'scout_ladder'
        label = '试探加仓';
    otherwise
        label = char(policyName);
end
end

function set_capital_ticks(ax, capitals)
set(ax, 'XTick', capitals);
labels = cell(1, numel(capitals));
for index = 1:numel(capitals)
    labels{index} = format_capital(capitals(index));
end
set(ax, 'XTickLabel', labels);
end

function label = format_capital(value)
if value >= 1e8
    label = sprintf('%g亿', value / 1e8);
elseif value >= 1e4
    label = sprintf('%g万', value / 1e4);
else
    label = sprintf('%.0f', value);
end
end

function fontName = choose_font()
available = listfonts;
if any(strcmpi(available, 'Microsoft YaHei'))
    fontName = 'Microsoft YaHei';
elseif any(strcmpi(available, 'SimHei'))
    fontName = 'SimHei';
else
    fontName = get(groot, 'DefaultAxesFontName');
end
end

function style_axis(ax, figureColor, fontName)
set(ax, 'FontName', fontName, 'FontSize', 9, ...
    'XColor', figureColor, 'YColor', figureColor, ...
    'LineWidth', 0.8, 'Box', 'off');
end

function value = sxb_train_internal_numeric_column_at(tableData, index, name)
%SXB_TRAIN_INTERNAL_NUMERIC_COLUMN_AT 读取表格单行数值并转 double，不静默补零。
column = tableData.(char(string(name)));
if isnumeric(column)
    raw = double(column(index));
else
    raw = str2double(string(column(index)));
end
if ~isreal(raw)
    value = NaN;
else
    value = raw;
end
end

function add_internal_path()
%ADD_INTERNAL_PATH 顶层入口自动暴露 internal/ 共享实现。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end
