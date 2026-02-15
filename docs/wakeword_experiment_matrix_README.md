# Wake-Word Experiment Matrix (Template)

Use this with `wakeword_experiment_matrix_template.csv`.

## Recommended pass criteria
- FAR target: <= 1 false trigger per 8-24 background hours.
- FRR target: <= 5% clean, <= 10% noisy.
- Latency target: avg <= 200 ms and p95 <= 300 ms.
- Power/CPU: no noticeable regression vs baseline.

## Column formulas
- `far_per_hour = false_accepts / total_bg_hours`
- `frr_percent = (misses / total_positive) * 100`
- `pass_far = far_per_hour <= 0.125` for the strict 1/8h target, or `<= 0.0417` for 1/24h.
- `pass_frr = frr_percent <= target`
- `pass_latency = avg_wake_latency_ms <= 200 and p95_wake_latency_ms <= 300`
- `overall_pass = pass_far && pass_frr && pass_latency && pass_power`

## Data hygiene rules
- Split by speaker/session (avoid leakage): 70/15/15 train/val/test.
- Keep route-specific evaluation separate: bluetooth vs speaker.
- Include hard negatives: confusables, podcasts, music, TV, crowd noise.

## Suggested workflow
1. Complete R1-R6 and pick top-2 by FAR first.
2. Complete R7-R10 for route-specific tuning.
3. Train/evaluate R11-R14 and pick winner.
4. Run R15 final validation and only ship if all pass criteria are true.

## Auto-rank script
- Script path: `scripts/wakeword_rank_runs.py`
- Prints FAR-first ranking and computes derived fields.

### Example (print ranking only)
- `python scripts/wakeword_rank_runs.py docs/wakeword_experiment_matrix_template.csv`

### Example (write enriched CSV)
- `python scripts/wakeword_rank_runs.py docs/wakeword_experiment_matrix_template.csv --output docs/wakeword_experiment_matrix_ranked.csv`

### Example (overwrite in place)
- `python scripts/wakeword_rank_runs.py docs/wakeword_experiment_matrix_template.csv --inplace`
