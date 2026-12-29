function summary = sxb_train_internal_cohort_dashboard( ...
        prediction, generation, instrument, dayId, mark, ...
        observedDays, labeledRowCount, horizonDays, featureCount, outputDir)
%SXB_TRAIN_INTERNAL_COHORT_DASHBOARD 生成覆盖全部公司的样本外总览图与汇总表。
%
% 目的：
%   单公司四联图最多展示抽查公司；本函数使用所有公司的 testMask 预测点生成总体诊断，
%   让读者明确知道“用了多少公司、多少天、多少折、多少预测点”，并检查模型是否只对少数
%   公司有效、是否随折恶化、预测分桶是否校准。
%
% 输入：
%   prediction     全量 testMask 预测 struct（company/instrument/day/anchor/return/fold）
%   generation/instrument/dayId/mark  与原始 CSV 对齐的观察向量，用于查目标日真实价格
%   observedDays   全部有效观察日（去重）
%   labeledRowCount 参与特征/标签拟合过滤后的总行数
%   horizonDays    预测周期
%   featureCount   实际使用特征数
%   outputDir      输出目录
%
% 输出文件：
%   overlay-cohort-overview.png/pdf  全样本四联总览
%   overlay-cohort-company-metrics.csv  每家公司样本外 RMSE/方向
%   overlay-fold-summary.csv            每折 RMSE/MAE/方向
%   overlay-cohort-metrics.json          公司数、日期范围、覆盖与总体指标

series = containers.Map('KeyType', 'char', 'ValueType', 'any');
for index = 1:numel(dayId)
    if isfinite(dayId(index)) && isfinite(mark(index)) && mark(index) > 0 ...
            && ~ismissing(generation(index)) && ~ismissing(instrument(index)) ...
            && strlength(generation(index)) > 0 && strlength(instrument(index)) > 0
        key = char(generation(index) + "|" + instrument(index));
        if ~isKey(series, key)
            series(key) = containers.Map( ...
                'KeyType', 'double', 'ValueType', 'double');
        end
        current = series(key);
        current(dayId(index)) = mark(index);
        series(key) = current;
    end
end

matched = false(size(prediction.day));
actualTargetPrice = nan(size(prediction.day));
for index = 1:numel(prediction.day)
    key = char(prediction.generation(index) + "|" + prediction.instrument(index));
    if isKey(series, key)
        current = series(key);
        if isKey(current, prediction.day(index))
            matched(index) = true;
            actualTargetPrice(index) = current(prediction.day(index));
        end
    end
end
if ~any(matched)
    error('SectorBourse:Training:NoCohortPoints', ...
        '没有任何样本外预测能匹配到真实目标日价格');
end

predictedReturns = prediction.predictedReturnPpm(matched);
anchorPrices = prediction.anchorPrice(matched);
actualReturns = 1000000 * ...
    (actualTargetPrice(matched) - anchorPrices) ./ anchorPrices;
errorsPpm = predictedReturns - actualReturns;
predictedDays = prediction.day(matched);
matchedInstrument = prediction.instrument(matched);
matchedGeneration = prediction.generation(matched);
matchedFold = prediction.foldIndex(matched);
matchedAnchorDay = prediction.anchorDay(matched);
predictedPrices = anchorPrices .* (1 + predictedReturns / 1000000);
overallMetrics = sxb_train_internal_regression_metrics( ...
    actualReturns, predictedReturns);

% 全公司逐预测点明细：用户/研究者可直接按公司或目标日查看每个数值，不依赖读取图片。
cohortPoints = table( ...
    matchedGeneration, matchedInstrument, matchedAnchorDay, predictedDays, ...
    anchorPrices, actualTargetPrice(matched), predictedPrices, ...
    predictedReturns, actualReturns, errorsPpm, matchedFold, ...
    'VariableNames', { ...
        'generationId', 'instrumentId', 'anchorDay', 'targetDay', ...
        'anchorCleanMarkRaw', 'actualTargetCleanMarkRaw', ...
        'predictedTargetCleanMarkRaw', 'predictedReturnPpm', ...
        'actualReturnPpm', 'forecastErrorPpm', 'foldIndex'});
cohortPredictionsCsv = 'overlay-cohort-predictions.csv';
writetable(cohortPoints, fullfile(outputDir, cohortPredictionsCsv));

% 每家公司单独统计，保留样本量，便于发现总体指标掩盖的个别失效公司。
companyNames = unique(matchedInstrument);
companyRows = cell(numel(companyNames), 7);
companyRmse = nan(numel(companyNames), 1);
for index = 1:numel(companyNames)
    selected = matchedInstrument == companyNames(index);
    metrics = sxb_train_internal_regression_metrics( ...
        actualReturns(selected), predictedReturns(selected));
    companyRmse(index) = metrics.rmsePpm;
    companyRows(index, :) = { ...
        companyNames(index), metrics.count, metrics.rmsePpm, metrics.maePpm, ...
        metrics.correlation, metrics.directionalAccuracy, ...
        metrics.balancedDirectionalAccuracy};
end
companyTable = cell2table(companyRows, 'VariableNames', { ...
    'instrumentId', 'testPointCount', 'rmsePpm', 'maePpm', ...
    'correlation', 'directionalAccuracy', 'balancedDirectionalAccuracy'});
companyTable = sortrows(companyTable, 'rmsePpm', 'ascend');

% 逐折统计保留时间稳定性证据；没有有效点的折明确留空，不补造。
foldRows = cell(0, 8);
for foldIndex = unique(matchedFold(:))'
    selected = matchedFold == foldIndex;
    if ~any(selected)
        continue;
    end
    metrics = sxb_train_internal_regression_metrics( ...
        actualReturns(selected), predictedReturns(selected));
    foldRows(end + 1, :) = { ... %#ok<AGROW>
        foldIndex, min(predictedDays(selected)), max(predictedDays(selected)), ...
        metrics.count, metrics.maePpm, metrics.rmsePpm, ...
        metrics.correlation, metrics.balancedDirectionalAccuracy};
end
foldTable = cell2table(foldRows, 'VariableNames', { ...
    'foldIndex', 'targetDayStart', 'targetDayEnd', ...
    'testPointCount', 'maePpm', 'rmsePpm', ...
    'correlation', 'balancedDirectionalAccuracy'});
writetable(companyTable, ...
    fullfile(outputDir, 'overlay-cohort-company-metrics.csv'));
writetable(foldTable, fullfile(outputDir, 'overlay-fold-summary.csv'));

% 等频校准桶：按预测收益排序后切 10 桶，比较每桶平均预测/实际收益。
[sortedPrediction, order] = sort(predictedReturns);
sortedActual = actualReturns(order);
binCount = min(10, max(1, floor(numel(sortedPrediction) / 20)));
edges = round(linspace(0, numel(sortedPrediction), binCount + 1));
edges = unique(edges);
binPrediction = nan(numel(edges) - 1, 1);
binActual = nan(numel(edges) - 1, 1);
binCounts = zeros(numel(edges) - 1, 1);
for index = 1:numel(edges) - 1
    if edges(index) + 1 > edges(index + 1)
        continue;
    end
    indices = edges(index) + 1:edges(index + 1);
    binPrediction(index) = mean(sortedPrediction(indices));
    binActual(index) = mean(sortedActual(indices));
    binCounts(index) = numel(indices);
end

% 覆盖图：每个目标日有多少家公司同时有样本外预测。
[coverageDays, ~, dayGroup] = unique(predictedDays);
coverageCounts = accumarray(dayGroup, 1);

availableFonts = listfonts;
if any(strcmpi(availableFonts, 'Microsoft YaHei'))
    dashboardFont = 'Microsoft YaHei';
elseif any(strcmpi(availableFonts, 'SimHei'))
    dashboardFont = 'SimHei';
else
    dashboardFont = get(groot, 'DefaultAxesFontName');
end
figureColor = [0.06, 0.09, 0.14];
actualColor = [0.12, 0.36, 0.70];
forecastColor = [0.92, 0.38, 0.08];
accentColor = [0.05, 0.56, 0.48];
neutralColor = [0.42, 0.46, 0.52];

fig = figure('Visible', 'off', 'Color', 'w', ...
    'Position', [40, 30, 1760, 1440], ...
    'Name', '全公司样本外预测总览', ...
    'DefaultAxesFontName', dashboardFont, ...
    'DefaultTextFontName', dashboardFont);
cleanup = onCleanup(@() close(fig)); %#ok<NASGU>
layout = tiledlayout(fig, 3, 2, 'TileSpacing', 'compact', 'Padding', 'compact');
dayStart = min(observedDays);
dayEnd = max(observedDays);
title(layout, sprintf( ...
    ['全公司样本外总览 | %d家公司 | %d个预测点 | 观察日 %d–%d（%d天） | %d折 | 未来%d日\n' ...
     '口径：只统计测试折样本外预测；下方说明覆盖、误差分布、校准和逐折稳定性的读法'], ...
    numel(companyNames), numel(predictedReturns), dayStart, dayEnd, ...
    numel(observedDays), numel(unique(matchedFold)), horizonDays), ...
    'Interpreter', 'none', 'FontName', dashboardFont, ...
    'FontWeight', 'bold', 'Color', figureColor);

% 面板 1：样本外预测覆盖的时间与公司数量。
ax1 = nexttile(layout, 1);
area(ax1, coverageDays, coverageCounts, ...
    'FaceColor', actualColor, 'FaceAlpha', 0.22, ...
    'EdgeColor', actualColor, 'LineWidth', 1.4);
grid(ax1, 'on');
xlabel(ax1, '预测目标日');
ylabel(ax1, '有预测点的公司数');
title(ax1, '样本外预测覆盖（高度=该目标日有预测的公司数）');
ylim(ax1, [0, max(coverageCounts) + 1]);
style_axis(ax1, figureColor, dashboardFont);

% 面板 2：全部公司的 RMSE 分布，竖线显示总体与中位数。
ax2 = nexttile(layout, 2);
hold(ax2, 'on');
finiteCompanyRmse = companyRmse(isfinite(companyRmse));
if numel(finiteCompanyRmse) > 1
    histogram(ax2, finiteCompanyRmse, ...
        min(12, max(5, round(sqrt(numel(finiteCompanyRmse))))), ...
        'FaceColor', actualColor, 'FaceAlpha', 0.72, ...
        'EdgeColor', 'w');
else
    bar(ax2, 1, finiteCompanyRmse, 0.45, ...
        'FaceColor', actualColor, 'EdgeColor', 'none');
end
xline(ax2, overallMetrics.rmsePpm, '--', ...
    sprintf('总体 %.0f', overallMetrics.rmsePpm), ...
    'Color', forecastColor, 'LabelHorizontalAlignment', 'left');
xline(ax2, median(finiteCompanyRmse), ':', ...
    sprintf('中位数 %.0f', median(finiteCompanyRmse)), ...
    'Color', accentColor, 'LabelHorizontalAlignment', 'right');
grid(ax2, 'on');
xlabel(ax2, '公司测试均方根误差（ppm）');
ylabel(ax2, '公司数');
title(ax2, sprintf( ...
    '各公司均方根误差分布（%d家；越靠左越好，竖线为总体/中位数）', ...
    numel(finiteCompanyRmse)));
style_axis(ax2, figureColor, dashboardFont);

% 面板 3：等频预测分桶校准；每点是一组预测收益相近公司的实际均值。
ax3 = nexttile(layout, 3);
hold(ax3, 'on');
plot(ax3, binPrediction, binActual, '-o', ...
    'Color', forecastColor, 'LineWidth', 1.7, ...
    'MarkerSize', 5, 'MarkerFaceColor', forecastColor);
finiteCalibration = [binPrediction(:); binActual(:)];
finiteCalibration = finiteCalibration(isfinite(finiteCalibration));
if isempty(finiteCalibration)
    calibrationLimits = [-1, 1];
else
    calibrationLimits = [min(finiteCalibration), max(finiteCalibration)];
    if calibrationLimits(1) == calibrationLimits(2)
        calibrationLimits = calibrationLimits + [-1, 1];
    end
end
plot(ax3, calibrationLimits, calibrationLimits, '--', ...
    'Color', neutralColor, 'LineWidth', 1.2);
grid(ax3, 'on');
xlim(ax3, calibrationLimits);
ylim(ax3, calibrationLimits);
xlabel(ax3, '分桶平均预测收益（ppm）');
ylabel(ax3, '分桶平均实际收益（ppm）');
title(ax3, '预测分桶校准（越贴虚线越好；点高于虚线=低估，低于虚线=高估）');
legend(ax3, {'模型分桶', '完美校准'}, 'Location', 'best');
style_axis(ax3, figureColor, dashboardFont);

% 面板 4：逐折 RMSE 与平衡方向准确率，检查时间稳定性。
ax4 = nexttile(layout, 4);
yyaxis(ax4, 'left');
plot(ax4, foldTable.foldIndex, foldTable.rmsePpm, '-o', ...
    'Color', actualColor, 'LineWidth', 1.5, 'MarkerSize', 4, ...
    'MarkerFaceColor', actualColor);
ylabel(ax4, '逐折均方根误差（ppm）');
ax4.YColor = actualColor;
yyaxis(ax4, 'right');
plot(ax4, foldTable.foldIndex, foldTable.balancedDirectionalAccuracy, '-s', ...
    'Color', forecastColor, 'LineWidth', 1.5, 'MarkerSize', 4, ...
    'MarkerFaceColor', forecastColor);
ylabel(ax4, '平衡方向准确率');
ylim(ax4, [0, 1]);
ax4.YColor = forecastColor;
xlabel(ax4, '折编号（0起）');
title(ax4, sprintf('逐折稳定性（蓝=均方根误差越低越好；橙=方向越高越好） | 总体 %.0f | %.3f', ...
    overallMetrics.rmsePpm, overallMetrics.balancedDirectionalAccuracy));
grid(ax4, 'on');
style_axis(ax4, figureColor, dashboardFont);

leftGuideAxes = nexttile(layout, 5);
rightGuideAxes = nexttile(layout, 6);
axis(leftGuideAxes, 'off');
axis(rightGuideAxes, 'off');
leftGuide = sprintf([ ...
    '【四张总览怎么读】\n' ...
    '左上：每个预测目标日有多少家公司拥有样本外预测。面积低=覆盖少，该时段统计代表性较弱。\n' ...
    '右上：每家公司测试均方根误差的直方图。横轴越靠左误差越小；长尾说明少数公司明显更差。\n' ...
    '左下：按预测收益等频分档，横轴平均预测、纵轴平均实际。贴对角线=校准好；点高于\n' ...
    '      对角线表示实际高于预测（低估），低于对角线表示实际低于预测（高估）。\n' ...
    '右下：左轴蓝线=逐折均方根误差，越低越好；右轴橙线=平衡方向准确率，越高越好。\n' ...
    '      两条线同时稳定比某一折特别高更重要。']);
rightGuide = sprintf([ ...
    '【全局口径与限制】\n' ...
    '1. 只统计滚动前推测试折预测，每个点必须匹配真实目标日价格；未来标签不参与预测。\n' ...
    '2. 收益率单位ppm为百万分比，10000 ppm=1%%；价格轴保留原始整数单位。\n' ...
    '3. 平衡方向准确率=上涨准确率与下跌准确率各算后平均，避免单边市场虚高。\n' ...
    '4. 总体均方根误差会掩盖差公司，必须同时看公司分布、校准、逐折稳定和预测覆盖。\n' ...
    '5. 精确数值见同名逐点预测、公司指标和逐折汇总CSV，不靠读图反推小数。\n' ...
    '6. 这是离线预测诊断，不是盈利证明；盈利还受价差、冲击、容量和杠杆影响。']);
text(leftGuideAxes, 0.00, 0.98, leftGuide, ...
    'Units', 'normalized', 'VerticalAlignment', 'top', ...
    'HorizontalAlignment', 'left', 'Interpreter', 'none', ...
    'FontName', dashboardFont, 'FontSize', 8.8, 'Color', figureColor);
text(rightGuideAxes, 0.00, 0.98, rightGuide, ...
    'Units', 'normalized', 'VerticalAlignment', 'top', ...
    'HorizontalAlignment', 'left', 'Interpreter', 'none', ...
    'FontName', dashboardFont, 'FontSize', 8.8, 'Color', figureColor);

pngPath = fullfile(outputDir, 'overlay-cohort-overview.png');
pdfPath = fullfile(outputDir, 'overlay-cohort-overview.pdf');
if exist('exportgraphics', 'file') == 2
    exportgraphics(fig, pngPath, 'Resolution', 180, 'BackgroundColor', 'white');
    exportgraphics(fig, pdfPath, 'ContentType', 'vector', ...
        'BackgroundColor', 'white');
else
    print(fig, '-dpng', '-r180', pngPath);
    print(fig, '-dpdf', '-bestfit', pdfPath);
end

summary = struct();
validInstrument = instrument(~ismissing(instrument) & strlength(instrument) > 0);
summary.totalCompanies = numel(unique(validInstrument));
summary.labeledCompanies = numel(companyNames);
summary.observedDayCount = numel(observedDays);
summary.observedStartDay = dayStart;
summary.observedEndDay = dayEnd;
summary.labeledRowCount = labeledRowCount;
summary.predictionPointCount = numel(predictedReturns);
summary.predictionTargetDayCount = numel(unique(predictedDays));
summary.foldCount = numel(unique(matchedFold));
summary.featureCount = featureCount;
summary.horizonDays = horizonDays;
summary.overallMetrics = overallMetrics;
summary.cohortPredictionsCsv = cohortPredictionsCsv;
summary.companyMetricsCsv = 'overlay-cohort-company-metrics.csv';
summary.foldSummaryCsv = 'overlay-fold-summary.csv';
summary.pngPath = pngPath;
summary.pdfPath = pdfPath;
sxb_train_internal_write_json( ...
    fullfile(outputDir, 'overlay-cohort-metrics.json'), summary);
end

function style_axis(axisHandle, textColor, fontName)
%STYLE_AXIS 统一全样本总览坐标轴风格。
set(axisHandle, ...
    'Box', 'off', ...
    'XColor', textColor, ...
    'YColor', textColor, ...
    'GridColor', [0.72, 0.75, 0.80], ...
    'GridAlpha', 0.20, ...
    'LineWidth', 0.8, ...
    'FontSize', 10, ...
    'FontName', fontName);
end
