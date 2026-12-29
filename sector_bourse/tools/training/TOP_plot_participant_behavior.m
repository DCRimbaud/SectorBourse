function result = TOP_plot_participant_behavior(csvPath, outputDir)
%TOP_PLOT_PARTICIPANT_BEHAVIOR 叠绘 Rust 参与者行为模型的四个情景通道。
%
% 职责：读取 `sxb-sim::examples::participant_behavior` 导出的 CSV，把无消息基线与四个
% 公开冲击情景的价格收益、相对基线偏离、资金压力、散户情绪/关注度和机构敞口叠画对照。
% 边界：本函数只读 Rust 导出的状态与价格，不重算内核；叠线仅用于比较不同公开
% 消息序列造成的持续时间、超调幅度与回归速度，不代表实机行情或盈利回测。
%
% 必需列：scenario、day、clean_mark_raw、retail_sentiment_ppm、
% retail_attention_ppm、institution_target_exposure_ppm、flow_pressure_bps、
% event_pressure_bps、liquidity_stress_ppm。输出中文 PNG/PDF 与情景统计 CSV。

add_internal_path();
if nargin < 1 || strlength(string(csvPath)) == 0
    error('SectorBourse:Training:InvalidInput', 'csvPath 为必填参数');
end
csvPath = char(string(csvPath));
if nargin < 2 || isempty(outputDir) || strlength(string(outputDir)) == 0
    outputDir = fullfile(fileparts(csvPath), 'participant-behavior');
end
outputDir = char(string(outputDir));

tableData = readtable(csvPath, 'VariableNamingRule', 'preserve');
required = ["scenario", "day", "clean_mark_raw", "retail_sentiment_ppm", ...
    "retail_attention_ppm", "institution_target_exposure_ppm", ...
    "flow_pressure_bps", "event_pressure_bps", "liquidity_stress_ppm"];
sxb_train_internal_require_columns(tableData, required);
scenario = string(tableData.scenario);
dayId = sxb_train_internal_numeric_column(tableData, 'day');
price = sxb_train_internal_numeric_column(tableData, 'clean_mark_raw');
sentiment = sxb_train_internal_numeric_column(tableData, 'retail_sentiment_ppm');
attention = sxb_train_internal_numeric_column(tableData, 'retail_attention_ppm');
targetExposure = sxb_train_internal_numeric_column( ...
    tableData, 'institution_target_exposure_ppm');
flowPressure = sxb_train_internal_numeric_column(tableData, 'flow_pressure_bps');
eventPressure = sxb_train_internal_numeric_column(tableData, 'event_pressure_bps');
stress = sxb_train_internal_numeric_column(tableData, 'liquidity_stress_ppm');
valid = isfinite(dayId) & isfinite(price) & price > 0 ...
    & isfinite(sentiment) & isfinite(attention) & isfinite(targetExposure) ...
    & isfinite(flowPressure) & isfinite(eventPressure) & isfinite(stress) ...
    & strlength(scenario) > 0;
if ~any(valid)
    error('SectorBourse:Training:NoParticipantBehaviorRows', ...
        'CSV 中没有可用的参与者行为轨迹');
end
scenario = scenario(valid); dayId = dayId(valid); price = price(valid);
sentiment = sentiment(valid); attention = attention(valid);
targetExposure = targetExposure(valid); flowPressure = flowPressure(valid);
eventPressure = eventPressure(valid); stress = stress(valid);
scenarios = unique(scenario, 'stable');

fontName = choose_font();
figureColor = [0.06, 0.09, 0.14];
colors = [ ...
    0.45, 0.48, 0.52; ...
    0.12, 0.36, 0.70; ...
    0.86, 0.33, 0.10; ...
    0.05, 0.56, 0.48; ...
    0.49, 0.28, 0.68];
if ~exist(outputDir, 'dir')
    mkdir(outputDir);
end
fig = figure('Visible', 'off', 'Color', 'w', ...
    'Position', [40, 30, 1760, 1520], ...
    'DefaultAxesFontName', fontName, 'DefaultTextFontName', fontName);
cleanup = onCleanup(@() close(fig)); %#ok<NASGU>
layout = tiledlayout(fig, 4, 2, 'TileSpacing', 'compact', 'Padding', 'compact');
title(layout, sprintf( ...
    ['Rust 参与者行为模型 | %d个情景叠线对照 | 情绪反馈、机构再平衡与多日价格响应\n' ...
     '读图：灰虚线=无消息基线；第二图剥离共同市场波形，直接看情绪资金压力造成的累计价格偏离'], ...
    numel(scenarios)), 'Interpreter', 'none', 'FontName', fontName, ...
    'FontWeight', 'bold', 'Color', figureColor);

axPrice = nexttile(layout, 1);
axRelative = nexttile(layout, 2);
axPressure = nexttile(layout, 3);
axSentiment = nexttile(layout, 4);
axAttention = nexttile(layout, 5);
axExposure = nexttile(layout, 6);
hold(axPrice, 'on'); hold(axRelative, 'on'); hold(axPressure, 'on');
hold(axSentiment, 'on'); hold(axAttention, 'on'); hold(axExposure, 'on');
summaryRows = cell(numel(scenarios), 10);

baseSelected = scenario == "baseline";
if any(baseSelected)
    baseDays = sort(dayId(baseSelected));
    basePrices = price(baseSelected); [~, baseOrder] = sort(dayId(baseSelected));
    basePrices = basePrices(baseOrder);
    baseReturns = (basePrices / basePrices(1) - 1) * 100;
else
    baseDays = zeros(0, 1);
    baseReturns = zeros(0, 1);
end

for scenarioIndex = 1:numel(scenarios)
    selected = scenario == scenarios(scenarioIndex);
    [days, order] = sort(dayId(selected));
    scenarioPrice = price(selected); scenarioPrice = scenarioPrice(order);
    scenarioSentiment = sentiment(selected); scenarioSentiment = scenarioSentiment(order);
    scenarioAttention = attention(selected); scenarioAttention = scenarioAttention(order);
    scenarioTarget = targetExposure(selected); scenarioTarget = scenarioTarget(order);
    scenarioFlow = flowPressure(selected); scenarioFlow = scenarioFlow(order);
    scenarioEvent = eventPressure(selected); scenarioEvent = scenarioEvent(order);
    scenarioStress = stress(selected); scenarioStress = scenarioStress(order);
    color = colors(mod(scenarioIndex - 1, size(colors, 1)) + 1, :);
    label = scenario_label(scenarios(scenarioIndex));
    priceReturnPct = (scenarioPrice / scenarioPrice(1) - 1) * 100;
    if scenarios(scenarioIndex) == "baseline"
        lineStyle = '--';
        lineWidth = 1.5;
    else
        lineStyle = '-';
        lineWidth = 1.8;
    end
    plot(axPrice, days, priceReturnPct, lineStyle, 'Color', color, ...
        'LineWidth', lineWidth, 'DisplayName', label);
    baselineForDay = zeros(size(days));
    for dayIndex = 1:numel(days)
        match = find(baseDays == days(dayIndex), 1);
        if ~isempty(match)
            baselineForDay(dayIndex) = baseReturns(match);
        end
    end
    relativeReturnPct = priceReturnPct - baselineForDay;
    plot(axRelative, days, relativeReturnPct, lineStyle, 'Color', color, ...
        'LineWidth', lineWidth, 'DisplayName', label);
    eventMask = scenarioEvent ~= 0;
    if any(eventMask)
        scatter(axPrice, days(eventMask), priceReturnPct(eventMask), 24, ...
            'v', 'filled', 'MarkerFaceColor', color, 'HandleVisibility', 'off');
    end
    plot(axPressure, days, scenarioFlow / 10000, lineStyle, 'Color', color, ...
        'LineWidth', 1.7, 'DisplayName', label);
    plot(axSentiment, days, scenarioSentiment / 10000, lineStyle, 'Color', color, ...
        'LineWidth', 1.7, 'DisplayName', label);
    plot(axAttention, days, scenarioAttention / 10000, lineStyle, 'Color', color, ...
        'LineWidth', 1.7, 'DisplayName', label);
    plot(axExposure, days, (scenarioTarget - 500000) / 10000, lineStyle, ...
        'Color', color, 'LineWidth', 1.7, 'DisplayName', label);
    summaryRows(scenarioIndex, :) = { ...
        scenarios(scenarioIndex), numel(days), min(priceReturnPct), max(priceReturnPct), ...
        max(abs(relativeReturnPct)), ...
        max(scenarioSentiment) / 10000, min(scenarioSentiment) / 10000, ...
        max(scenarioAttention) / 10000, max(scenarioStress) / 10000, ...
        nnz(eventMask)};
end

finish_axes(axPrice, '价格相对首日变化（%）', '游戏日', ...
    '收盘价格响应（灰虚线=无消息基线；彩色三角=消息冲击日）', figureColor, fontName);
finish_axes(axRelative, '相对无消息基线的价格偏离（%）', '游戏日', ...
    '剥离共同市场波形后的情绪影响（>0=额外推高，<0=额外压低）', figureColor, fontName);
finish_axes(axPressure, '资金压力（基点）', '游戏日', ...
    '每日期望资金压力：正=买盘，负=卖盘，受策略上限约束', figureColor, fontName);
finish_axes(axSentiment, '散户情绪（%）', '游戏日', ...
    '散户情绪：高关注时更持久，消息停止后逐步衰减', figureColor, fontName);
finish_axes(axAttention, '散户关注度（%）', '游戏日', ...
    '散户关注度：消息带来的注意力衰减快于情绪', figureColor, fontName);
finish_axes(axExposure, '机构目标敞口偏离中性（%）', '游戏日', ...
    '机构目标敞口：相对50%中性多日分批再平衡', figureColor, fontName);
legend(axPrice, 'Location', 'best');
legend(axRelative, 'Location', 'best');
legend(axPressure, 'Location', 'best');
legend(axSentiment, 'Location', 'best');
legend(axAttention, 'Location', 'best');
legend(axExposure, 'Location', 'best');

leftGuideAxis = nexttile(layout, 7);
rightGuideAxis = nexttile(layout, 8);
axis(leftGuideAxis, 'off'); axis(rightGuideAxis, 'off');
leftGuide = sprintf([ ...
    '【叠线怎么判断模型是否合理】\n' ...
    '1. 灰虚线是无消息基线；第二张图才直接显示情绪与资金压力额外造成的价格偏离。\n' ...
    '2. 单日利好脉冲：短线跳升，情绪和压力随后回落，相对基线回归零附近。\n' ...
    '3. 连续亢奋：多日正超调，情绪积累更久，消息停止后逐步回到基线。\n' ...
    '4. 连续恐慌：多日负超调，负情绪和压力持续，消息停止后修复。\n' ...
    '5. 交替冲击：相对基线反复偏离与回归，不应永久停在单侧。' ...
    ]);
rightGuide = sprintf([ ...
    '【生产口径、风险与限制】\n' ...
    '1. 价格 = Rust 波形偏移 + 基本面锚收敛 + 参与者资金压力；MATLAB 未重算内核。\n' ...
    '2. 情绪/敞口是慢变量，资金压力是快变量；消息日后的持续与回归应与价格相互印证。\n' ...
    '3. 本图是公开消息序列的隔离实验，不含玩家订单、保证金强平、做空借券费和真实新闻流。\n' ...
    '4. 小资金中短线风险仍须由逐日盯市与强平回测单独证明，不能由本图推断收益。\n' ...
    '5. 精确数值见同目录 participant-behavior-summary.csv 和原始 CSV。' ...
    ]);
text(leftGuideAxis, 0.00, 0.98, leftGuide, 'Units', 'normalized', ...
    'VerticalAlignment', 'top', 'Interpreter', 'none', ...
    'FontName', fontName, 'FontSize', 8.8, 'Color', figureColor);
text(rightGuideAxis, 0.00, 0.98, rightGuide, 'Units', 'normalized', ...
    'VerticalAlignment', 'top', 'Interpreter', 'none', ...
    'FontName', fontName, 'FontSize', 8.8, 'Color', figureColor);

summaryTable = cell2table(summaryRows, 'VariableNames', { ...
    'scenario', 'dayCount', 'minPriceReturnPct', 'maxPriceReturnPct', ...
    'maxAbsDeviationFromBaselinePct', ...
    'maxSentimentPct', 'minSentimentPct', 'maxAttentionPct', ...
    'maxStressPct', 'eventDayCount'});
summaryCsv = fullfile(outputDir, 'participant-behavior-summary.csv');
writetable(summaryTable, summaryCsv);
pngPath = fullfile(outputDir, 'participant-behavior-v3.png');
pdfPath = fullfile(outputDir, 'participant-behavior-v3.pdf');
if exist('exportgraphics', 'file') == 2
    exportgraphics(fig, pngPath, 'Resolution', 180, 'BackgroundColor', 'white');
    exportgraphics(fig, pdfPath, 'ContentType', 'vector', 'BackgroundColor', 'white');
else
    print(fig, '-dpng', '-r180', pngPath);
    print(fig, '-dpdf', '-bestfit', pdfPath);
end
result = struct('pngPath', pngPath, 'pdfPath', pdfPath, ...
    'summaryCsvPath', summaryCsv, 'scenarioCount', numel(scenarios));
fprintf('PARTICIPANT_BEHAVIOR_PLOT=PASS scenarios=%d output=%s\n', ...
    numel(scenarios), outputDir);
end

function finish_axes(ax, yLabelText, xLabelText, titleText, figureColor, fontName)
grid(ax, 'on');
xlabel(ax, xLabelText);
ylabel(ax, yLabelText);
title(ax, titleText, 'Interpreter', 'none');
set(ax, 'Box', 'off', 'XColor', figureColor, 'YColor', figureColor, ...
    'GridColor', [0.72, 0.75, 0.80], 'GridAlpha', 0.18, ...
    'LineWidth', 0.8, 'FontSize', 9, 'FontName', fontName);
end

function label = scenario_label(scenario)
switch char(scenario)
    case 'baseline'
        label = '无消息基线';
    case 'pulse'
        label = '单日利好脉冲';
    case 'euphoria'
        label = '连续亢奋';
    case 'panic'
        label = '连续恐慌';
    case 'oscillation'
        label = '正负交替冲击';
    otherwise
        label = char(scenario);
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

function add_internal_path()
% 顶层入口补充共享校验与数值读取路径。
root = fileparts(mfilename('fullpath'));
internalDir = fullfile(root, 'internal');
if exist(internalDir, 'dir')
    addpath(internalDir);
end
end
