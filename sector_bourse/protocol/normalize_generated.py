"""Apply deterministic compatibility fixes to flatc 26.12.11 Java object API output."""

from __future__ import annotations

from pathlib import Path
import re
import sys


def normalize_pack_locals(text: str) -> str:
    pattern = re.compile(
        r"(?P<method>public static int pack\([^\n]*\n(?:.*?\n)*?  \}\n)",
        flags=re.MULTILINE,
    )

    def fix_method(match: re.Match[str]) -> str:
        method = match.group("method")
        count = method.count("int _j = 0;")
        if count <= 1:
            return method
        lines = method.splitlines(keepends=True)
        suffix = 1
        index = 0
        while index < len(lines):
            line = lines[index]
            next_line = lines[index + 1] if index + 1 < len(lines) else ""
            if line.strip() == "int _j = 0;" and next_line.lstrip().startswith("for ("):
                name = f"_j_loop{suffix}"
                suffix += 1
                lines[index] = line.replace("int _j = 0;", f"int {name} = 0;")
                lines[index + 1] = re.sub(r"\b_j\b", name, next_line)
            index += 1
        return "".join(lines)

    return pattern.sub(fix_method, text)


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: normalize_generated.py <java-generated-dir>", file=sys.stderr)
        return 2
    root = Path(sys.argv[1])
    for path in sorted(root.rglob("*.java")):
        text = path.read_text(encoding="utf-8")
        normalized = normalize_pack_locals(text)
        path.write_text(normalized, encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
