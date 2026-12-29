function [averageImpactBps, nextPressureBps, pressureBeforeFillBps] = ...
        sxb_train_internal_liquidity_impact( ...
        currentPressureBps, quantityUnits, baseVolumeUnits, sideSign, ...
        retentionPerDay, elapsedDays)
%SXB_TRAIN_INTERNAL_LIQUIDITY_IMPACT 复现生产 liquidity-impact-v2 成交冲击。
%
% 生产公式（见 sxb-market/src/liquidity_impact_cost.rs）：
%   pressure(x) = 800 bps * |x| / (1 + |x|)
%   x = 累计净成交数量 / 当日基础活动量
% 当前压力先映射回等效累计换手 x0 = p / (800 - |p|)，再叠加本笔带方向换手。
% 单笔平均执行冲击为成交前/成交后压力绝对值的平均，买入抬价、卖出压价。
%
% 输入：
%   currentPressureBps  上一笔成交后的累计库存压力（bps，带方向）
%   quantityUnits       本笔成交数量（正数）
%   baseVolumeUnits     当日开日基础活动量（正数）
%   sideSign            +1 买入，-1 卖出
%   retentionPerDay     压力每日保留率，0..1；0.88^12 约 0.2155 来自 12 个内部步
%   elapsedDays         距上一笔成交经过的自然日数，至少 1 时执行跨日衰减
%
% 输出：
%   averageImpactBps    本笔成交平均冲击（非负 bps）
%   nextPressureBps     本笔成交后的累计库存压力（带符号 bps）
%   pressureBeforeFillBps 跨日衰减后、本笔成交前的压力（用于诊断）
%
% 边界：这是离线容量近似，不把自身冲击额外叠加到已观测历史价格；收益使用真实成交价差
%       + 本函数冲击成本计算，避免把“自己推高价格”的浮盈误当成可实现利润。

if ~isfinite(currentPressureBps) || abs(currentPressureBps) >= 800
    error('SectorBourse:Training:InvalidImpactInput', ...
        'currentPressureBps 必须有限且位于 (-800, 800)');
end
if ~isfinite(quantityUnits) || quantityUnits <= 0 ...
        || ~isfinite(baseVolumeUnits) || baseVolumeUnits <= 0
    error('SectorBourse:Training:InvalidImpactInput', ...
        'quantityUnits 与 baseVolumeUnits 必须为正数');
end
if sideSign ~= 1 && sideSign ~= -1
    error('SectorBourse:Training:InvalidImpactInput', ...
        'sideSign 必须为 +1（买）或 -1（卖）');
end
if ~isfinite(retentionPerDay) || retentionPerDay < 0 || retentionPerDay > 1
    error('SectorBourse:Training:InvalidImpactInput', ...
        'retentionPerDay 必须在 [0, 1]');
end
if ~isfinite(elapsedDays) || elapsedDays < 0
    error('SectorBourse:Training:InvalidImpactInput', ...
        'elapsedDays 必须为非负数');
end

pressureBeforeFillBps = currentPressureBps * retentionPerDay ^ elapsedDays;
denominator = 800 - abs(pressureBeforeFillBps);
currentRatio = pressureBeforeFillBps / denominator;
fillRatio = sideSign * quantityUnits / baseVolumeUnits;
nextRatio = currentRatio + fillRatio;
nextPressureBps = 800 * abs(nextRatio) / (1 + abs(nextRatio));
if nextRatio < 0
    nextPressureBps = -nextPressureBps;
end
averageImpactBps = (abs(pressureBeforeFillBps) + abs(nextPressureBps)) / 2;
end
