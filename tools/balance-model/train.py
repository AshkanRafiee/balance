"""Fit a small decision tree selecting a weekly withdrawal forecaster by absolute loss."""
from random import Random
from statistics import median, mean
from math import exp


def examples(seed, size):
    r = Random(seed)
    for _ in range(size):
        noise = r.uniform(.04, .65)
        slope = r.uniform(-.09, .09) if r.random() < .4 else 0
        step = r.randrange(2, 12)
        multiplier = r.uniform(.35, 2.8) if r.random() < .4 else 1
        period = r.choice([2, 4, 4, 5, 9, 15, 15])
        phase = r.randrange(period)
        bill = r.uniform(.5, 4)
        weeks = []
        for i in range(11):
            value = exp(slope*i + r.gauss(0, noise)) * (multiplier if i >= step else 1)
            if i % period == phase:
                value += bill
            if r.random() < .055:
                value *= r.uniform(2, 9)
            weeks.append(0 if r.random() < .035 else value)
        w, y = weeks[:10], weeks[10]
        if w.count(0) > 2 or not w[-1]:
            continue
        base = median(w)
        recent = median(w[-3:])
        x = [sum(abs(a-b) for a,b in zip(w[k:],w))/(10-k)/base for k in (1,2,4)]
        x += [recent/base, w[-4]/base, w[-2]/base]
        estimates = [base, recent, (w[-4]+w[-8])/2, median(w[::2]),
                     (base+recent)/2, median(w[-5:])]
        yield x, [abs(p-y) / base for p in estimates]


def fit(rows, depth):
    totals = list(map(sum, zip(*(loss for _,loss in rows))))
    best = min(totals)
    leaf = totals.index(best)
    if not depth:
        return leaf
    split = None
    for j in range(len(rows[0][0])):
        ordered = sorted(rows, key=lambda row: row[0][j])
        left = [0.] * len(totals)
        for i, (x, loss) in enumerate(ordered, 1):
            for k, v in enumerate(loss):
                left[k] += v
            if i < 160 or i > len(rows)-160 or x[j] == ordered[i][0][j]:
                continue
            score = min(left) + min(a-b for a,b in zip(totals,left))
            if score < best:
                best = score
                split = j, (x[j]+ordered[i][0][j])/2, ordered, i
    if split is None:
        return leaf
    j, threshold, ordered, i = split
    return j, threshold, fit(ordered[:i], depth-1), fit(ordered[i:], depth-1)


def select(tree, x):
    while isinstance(tree, tuple):
        j, t, l, r = tree
        tree = l if x[j] <= t else r
    return tree


def java(tree, indent='        '):
    if isinstance(tree, int):
        print(f'{indent}return {tree};')
        return
    j, t, l, r = tree
    print(f'{indent}if (x[{j}] <= {t}) {{')
    java(l, indent+'    ')
    print(indent+'}')
    java(r, indent)


if __name__ == '__main__':
    train = list(examples(71, 24000))
    valid = list(examples(72, 8000))
    test = list(examples(73, 16000))
    def score(tree, data):
        return mean(loss[select(tree, x)] for x, loss in data)
    models = [fit(train, depth) for depth in range(5)]
    scores = [score(m, valid) for m in models]
    depth = next(i for i,s in enumerate(scores) if s <= min(scores)*1.002)
    model = models[depth]
    print('validation', scores, 'depth', depth)
    print('test normalized MAE', score(model, test), 'fixed predictors', [score(i,test) for i in range(6)])
    assert score(model,test) < min(score(i,test) for i in range(6))
    java(model)
