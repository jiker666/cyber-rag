"""引用核验: 校验答案中的 [n] 标注是否指向真实存在的检索证据。

规则(诚实口径):
  - [n] 有效  ⟺ 1 ≤ n ≤ len(sources)(编号指向真实来源);
  - 无效编号(越界/乱码) → 从答案中剔除该标注并记录 warning(不静默保留);
  - 未使用任何引用 → 记录 warning(答案可能缺乏证据支撑, 由前端提示)。
核验不判断"内容是否忠实于来源"(事实一致性), 仅保证引用锚点真实存在。
"""
import re
from dataclasses import dataclass, field

CITATION_RE = re.compile(r"\[(\d{1,3})\]")


@dataclass
class CitationReport:
    total_marks: int = 0
    valid: list[int] = field(default_factory=list)
    invalid: list[int] = field(default_factory=list)
    unused_sources: list[int] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    cleaned_answer: str = ""

    def to_dict(self) -> dict:
        return {
            "totalMarks": self.total_marks,
            "validCitations": sorted(set(self.valid)),
            "invalidCitations": sorted(set(self.invalid)),
            "unusedSources": self.unused_sources,
            "warnings": self.warnings,
            "citationRate": round(len(set(self.valid)) / max(len(self.unused_sources) + len(set(self.valid)), 1), 4),
        }


def verify_citations(answer: str, source_count: int) -> CitationReport:
    """核验并清洗答案中的引用标注。"""
    report = CitationReport()
    if not answer:
        report.cleaned_answer = answer
        return report
    matches = list(CITATION_RE.finditer(answer))
    report.total_marks = len(matches)
    if source_count == 0 and matches:
        report.warnings.append("答案包含引用标注但没有任何检索来源")
    valid_spans: list[tuple[int, int]] = []
    for m in matches:
        n = int(m.group(1))
        if 1 <= n <= source_count:
            report.valid.append(n)
            valid_spans.append(m.span())
        else:
            report.invalid.append(n)
    # 清洗: 移除无效标注(保留原文其余部分)
    if report.invalid:
        cleaned = []
        cursor = 0
        for m in matches:
            n = int(m.group(1))
            if not (1 <= n <= source_count):
                cleaned.append(answer[cursor:m.start()])
                cursor = m.end()
        cleaned.append(answer[cursor:])
        report.cleaned_answer = "".join(cleaned)
    else:
        report.cleaned_answer = answer
    used = set(report.valid)
    report.unused_sources = [i for i in range(1, source_count + 1) if i not in used]
    if source_count and not used:
        report.warnings.append("答案未使用任何引用标注")
    if report.invalid:
        report.warnings.append(
            f"剔除 {len(report.invalid)} 个无效引用编号(越界): {sorted(set(report.invalid))[:6]}"
        )
    return report
