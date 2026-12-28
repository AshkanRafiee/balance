# Balance models (historical research)

Standalone simulations of the former weekly forecast and balance pressure classifier. These tools are outside the Android build. The original research project had no deposit rhythm experiment.

Source: `balance-model` at `6d223c2`, with `WeeklyModel` and `BalancePressure` from Balance at `8ac5184`. A three-field record replaces the app's transaction class. All inputs are synthetic.

Run from `tools/balance-model` with Python 3, JDK 17 and a POSIX shell:

```sh
(
    set -e
    out=$(mktemp -d)
    trap 'rm -rf "$out"' EXIT
    python3 train.py
    javac -d "$out" *.java
    java -cp "$out" com.ashkanrafiee.balance.PressureEvaluation
    java -cp "$out" com.ashkanrafiee.balance.Evaluate
)
```

## Personal withdrawal threshold

`BalancePressure` fits a one-split classifier in memory from signed amounts, event times and reported balances. The label is whether a withdrawal used more than half the inferred starting balance. A withdrawal and its own reported remainder form one observation; no balance is carried across accounts.

At least 60 observations are required. The older two thirds select a cutoff maximizing sensitivity minus false-positive rate. Equal times stay together. The newest third screens the result for group size, at least three positive examples, at least a 20 percentage point difference and a one-sided Fisher exact test at 0.05. Repeated observations may be dependent. The screen does not establish a future probability, and repeated daily fitting is not a prospective trial.

`PressureEvaluation` runs 1,000 histories per scenario with 150 training and screening events, then 50 unseen events for accepted cutoffs. Stable relationships produced 948 cutoffs; independent data produced 13. When the signal disappeared during screening only 21 survived. When it vanished after screening, 961 survived and had no meaningful separation on unseen data.

## Weekly withdrawal model

`train.py` uses the standard library (originally CPython 3.14.11). Compare the printed Java body with `select` in the adjacent `WeeklyModel.java`.

Each independent simulated history contains ten weekly gross withdrawals and one future target. Simulations mix noise, trends, level changes, periodic payments, spikes and missing activity. These are assumptions, not measured population frequencies. Inputs: mean absolute differences at lags 1, 2 and 4, last-three median, lag 4 and lag 2, each divided by ten-week median. Candidates in order: ten-week median, three-week median, average of lags 4 and 8, median of even lags, average of ten- and three-week medians, five-week median.

Greedy splits minimize absolute error divided by historical median, giving equal weight to similar relative misses at different scales. Minimum 160 rows per leaf. Independent seeds for training, validation and test. Choose shallowest depth within 0.2% of best validation loss. Depth 4 test loss 0.905 vs 0.990 for best fixed candidate. Large errors remain possible. No claim of real-world accuracy.

`WeeklyModel` checks six past predictions against actual withdrawals and a rolling ten-week median. It issues estimates only for sufficiently active histories with low recent error. Missing records, irregular transfers and changes in behavior can invalidate estimates. Never treat a prediction as available funds or a spending limit.

## End-to-end evaluation

`Evaluate` generates 3,000 independent histories per scenario. The model receives weeks 1–16 and can decline to predict week 17. WAPE is total absolute error divided by total actual withdrawals for issued estimates only. The baseline uses the same accepted histories. Severe misses exceed half the actual amount. Safety checks were developed with a separate random seed.

| Scenario | Issued | WAPE | Median baseline WAPE |
| --- | ---: | ---: | ---: |
| Routine | 1102 | 9.0% | 8.5% |
| Alternating | 2989 | 9.1% | 33.2% |
| Four-week bill | 2940 | 7.2% | 34.9% |
| Rising | 2989 | 15.9% | 25.8% |
| Irregular | 0 | — | — |
| Missing weeks | 18 | 47.9% | 46.7% |
| Recent threefold change | 0 | — | — |
| Unexpected fivefold transfer | 1062 | 80.0% | 80.0% |

The model helps most with regular cycles. A median can outperform it on routine activity. No history-based guard can detect a surprise in week 17, including a newly missing week. These simulations do not measure performance across real bank customers.
