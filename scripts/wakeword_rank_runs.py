#!/usr/bin/env python3
import argparse
import csv
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Tuple


TRUE_VALUES = {"true", "1", "yes", "y"}
FALSE_VALUES = {"false", "0", "no", "n"}


@dataclass
class RankResult:
    run_id: str
    phase: str
    far_per_hour: Optional[float]
    frr_percent: Optional[float]
    avg_latency_ms: Optional[float]
    p95_latency_ms: Optional[float]
    overall_pass: Optional[bool]


def parse_float(value: str) -> Optional[float]:
    text = (value or "").strip()
    if not text:
        return None
    try:
        return float(text)
    except ValueError:
        return None


def parse_bool(value: str) -> Optional[bool]:
    text = (value or "").strip().lower()
    if not text:
        return None
    if text in TRUE_VALUES:
        return True
    if text in FALSE_VALUES:
        return False
    return None


def format_optional_float(value: Optional[float], precision: int = 4) -> str:
    if value is None:
        return ""
    return f"{value:.{precision}f}"


def format_optional_bool(value: Optional[bool]) -> str:
    if value is None:
        return ""
    return "true" if value else "false"


def compute_metrics(
    row: Dict[str, str],
    far_target_hours: float,
    frr_target_percent: float,
    avg_latency_target_ms: float,
    p95_latency_target_ms: float,
) -> Dict[str, Optional[float]]:
    false_accepts = parse_float(row.get("false_accepts", ""))
    total_bg_hours = parse_float(row.get("total_bg_hours", ""))
    misses = parse_float(row.get("misses", ""))
    total_positive = parse_float(row.get("total_positive", ""))
    avg_latency_ms = parse_float(row.get("avg_wake_latency_ms", ""))
    p95_latency_ms = parse_float(row.get("p95_wake_latency_ms", ""))

    far_per_hour: Optional[float] = None
    if false_accepts is not None and total_bg_hours is not None and total_bg_hours > 0:
        far_per_hour = false_accepts / total_bg_hours

    frr_percent: Optional[float] = None
    if misses is not None and total_positive is not None and total_positive > 0:
        frr_percent = (misses / total_positive) * 100.0

    far_threshold = 1.0 / far_target_hours

    pass_far: Optional[bool] = None
    if far_per_hour is not None:
        pass_far = far_per_hour <= far_threshold

    pass_frr: Optional[bool] = None
    if frr_percent is not None:
        pass_frr = frr_percent <= frr_target_percent

    pass_latency: Optional[bool] = None
    if avg_latency_ms is not None and p95_latency_ms is not None:
        pass_latency = (
            avg_latency_ms <= avg_latency_target_ms
            and p95_latency_ms <= p95_latency_target_ms
        )

    pass_power = parse_bool(row.get("pass_power", ""))

    overall_pass: Optional[bool]
    pass_values = [pass_far, pass_frr, pass_latency, pass_power]
    if any(value is False for value in pass_values):
        overall_pass = False
    elif all(value is True for value in pass_values):
        overall_pass = True
    else:
        overall_pass = None

    return {
        "far_per_hour": far_per_hour,
        "frr_percent": frr_percent,
        "avg_latency_ms": avg_latency_ms,
        "p95_latency_ms": p95_latency_ms,
        "pass_far": pass_far,
        "pass_frr": pass_frr,
        "pass_latency": pass_latency,
        "overall_pass": overall_pass,
    }


def ranking_key(result: RankResult) -> Tuple[int, float, float, float, float, str]:
    overall_rank = 0 if result.overall_pass is True else 1 if result.overall_pass is None else 2
    far_rank = result.far_per_hour if result.far_per_hour is not None else float("inf")
    frr_rank = result.frr_percent if result.frr_percent is not None else float("inf")
    p95_rank = result.p95_latency_ms if result.p95_latency_ms is not None else float("inf")
    avg_rank = result.avg_latency_ms if result.avg_latency_ms is not None else float("inf")
    return (overall_rank, far_rank, frr_rank, p95_rank, avg_rank, result.run_id)


def print_rank_table(results: List[RankResult]) -> None:
    headers = [
        "rank",
        "run_id",
        "phase",
        "far/h",
        "frr%",
        "avg_ms",
        "p95_ms",
        "overall_pass",
    ]
    rows: List[List[str]] = []
    for index, item in enumerate(results, start=1):
        rows.append(
            [
                str(index),
                item.run_id,
                item.phase,
                format_optional_float(item.far_per_hour, 4),
                format_optional_float(item.frr_percent, 2),
                format_optional_float(item.avg_latency_ms, 1),
                format_optional_float(item.p95_latency_ms, 1),
                format_optional_bool(item.overall_pass),
            ]
        )

    widths = [len(header) for header in headers]
    for row in rows:
        for index, cell in enumerate(row):
            widths[index] = max(widths[index], len(cell))

    def format_row(cells: List[str]) -> str:
        padded = [cell.ljust(widths[index]) for index, cell in enumerate(cells)]
        return " | ".join(padded)

    print(format_row(headers))
    print("-+-".join("-" * width for width in widths))
    for row in rows:
        print(format_row(row))


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Rank wake-word experiments FAR-first and compute pass/fail fields.",
    )
    parser.add_argument(
        "input_csv",
        help="Path to wakeword_experiment_matrix_template.csv",
    )
    parser.add_argument(
        "--output",
        default="",
        help="Optional path to write enriched CSV (adds computed fields and rank_far_first).",
    )
    parser.add_argument(
        "--inplace",
        action="store_true",
        help="Overwrite the input CSV with computed fields and rank_far_first.",
    )
    parser.add_argument(
        "--far-target-hours",
        type=float,
        default=8.0,
        help="FAR target window in hours (default: 8 => <= 1 false accept per 8h).",
    )
    parser.add_argument(
        "--frr-target-percent",
        type=float,
        default=10.0,
        help="FRR pass threshold in percent (default: 10).",
    )
    parser.add_argument(
        "--avg-latency-target-ms",
        type=float,
        default=200.0,
        help="Average wake latency pass threshold (default: 200ms).",
    )
    parser.add_argument(
        "--p95-latency-target-ms",
        type=float,
        default=300.0,
        help="P95 wake latency pass threshold (default: 300ms).",
    )

    args = parser.parse_args()
    input_path = Path(args.input_csv)
    if not input_path.exists():
        raise FileNotFoundError(f"Input CSV not found: {input_path}")

    with input_path.open("r", encoding="utf-8", newline="") as file_handle:
        reader = csv.DictReader(file_handle)
        rows = list(reader)
        fieldnames = list(reader.fieldnames or [])

    computed_fields = [
        "far_per_hour",
        "frr_percent",
        "pass_far",
        "pass_frr",
        "pass_latency",
        "overall_pass",
        "rank_far_first",
    ]
    for field in computed_fields:
        if field not in fieldnames:
            fieldnames.append(field)

    rank_items: List[RankResult] = []
    row_by_run_id: Dict[str, Dict[str, str]] = {}

    for row in rows:
        metrics = compute_metrics(
            row=row,
            far_target_hours=args.far_target_hours,
            frr_target_percent=args.frr_target_percent,
            avg_latency_target_ms=args.avg_latency_target_ms,
            p95_latency_target_ms=args.p95_latency_target_ms,
        )

        row["far_per_hour"] = format_optional_float(metrics["far_per_hour"], 4)
        row["frr_percent"] = format_optional_float(metrics["frr_percent"], 2)
        row["pass_far"] = format_optional_bool(metrics["pass_far"])
        row["pass_frr"] = format_optional_bool(metrics["pass_frr"])
        row["pass_latency"] = format_optional_bool(metrics["pass_latency"])
        row["overall_pass"] = format_optional_bool(metrics["overall_pass"])

        run_id = (row.get("run_id", "") or "").strip()
        phase = (row.get("phase", "") or "").strip()
        rank_items.append(
            RankResult(
                run_id=run_id,
                phase=phase,
                far_per_hour=metrics["far_per_hour"],
                frr_percent=metrics["frr_percent"],
                avg_latency_ms=metrics["avg_latency_ms"],
                p95_latency_ms=metrics["p95_latency_ms"],
                overall_pass=metrics["overall_pass"],
            )
        )
        row_by_run_id[run_id] = row

    ranked = sorted(rank_items, key=ranking_key)
    for index, ranked_item in enumerate(ranked, start=1):
        row = row_by_run_id.get(ranked_item.run_id)
        if row is not None:
            row["rank_far_first"] = str(index)

    print_rank_table(ranked)

    output_path: Optional[Path] = None
    if args.inplace:
        output_path = input_path
    elif args.output:
        output_path = Path(args.output)

    if output_path is not None:
        output_path.parent.mkdir(parents=True, exist_ok=True)
        with output_path.open("w", encoding="utf-8", newline="") as file_handle:
            writer = csv.DictWriter(file_handle, fieldnames=fieldnames)
            writer.writeheader()
            writer.writerows(rows)
        print(f"\nWrote enriched CSV: {output_path}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
