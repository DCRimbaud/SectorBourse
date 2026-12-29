function sxb_train_internal_write_json(path, value)
%TRAINING_WRITE_JSON 以临时文件+替换方式写出可读 JSON。
%
% 目的：
%   训练报告 JSON 供脚本和人工共同审计。直接覆盖目标文件时若中途失败可能留下截断
%   JSON；这里先写同目录 `.tmp` 文件，关闭成功后再替换正式文件。
%   失败时清理临时文件并抛出可定位路径的错误，不发布半成品。

path = char(string(path));
[parent, ~, ~] = fileparts(path);
if ~isempty(parent) && ~exist(parent, 'dir')
    mkdir(parent);
end
temporary = [path, '.tmp'];
cleanup = onCleanup(@() delete_if_exists(temporary)); %#ok<NASGU>
fid = fopen(temporary, 'w');
if fid < 0
    error('SectorBourse:Training:WriteFailed', ...
        '无法写入临时 JSON 文件 %s', temporary);
end
try
    fprintf(fid, '%s\n', jsonencode(value, 'PrettyPrint', true));
catch failure
    fclose(fid);
    rethrow(failure);
end
closeStatus = fclose(fid);
if closeStatus ~= 0
    error('SectorBourse:Training:WriteFailed', ...
        '关闭临时 JSON 文件失败：%s', temporary);
end
[moved, message] = movefile(temporary, path, 'f');
if ~moved
    error('SectorBourse:Training:WriteFailed', ...
        '替换 JSON 文件失败：%s', message);
end
end

function delete_if_exists(path)
if exist(path, 'file') == 2
    delete(path);
end
end
