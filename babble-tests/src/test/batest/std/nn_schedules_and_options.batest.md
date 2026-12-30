# Learning-rate schedules and optimizer options

The learning rate of each schedule of `std/nn` at its first, middle and last steps, and optimizers
made with all of their options and with none.

```babble
# babble preamble
def nn = import("std/nn")
def math = import("std/math")
def show = fn io (s: fn (int): double, steps: list of int): void -> (
    for i in steps do (println(math.floor(s(i) * 1000.0 + 0.5)))
)
def one = (tensor of (float, 1)).of(1f)
def rate = fn (step: int): double -> (0.5)
```

```skip
babblebabble: has no tensor runtime
lean: unsupported: tensor
```

## Linear schedule

```babble
show(nn.linearSchedule(1.0, 0.5, 4), list(0, 2, 4))
show(nn.linearSchedule(1.0, 0.5, 1), list(0, 1))
```

```stdout
1000.0
750.0
500.0
1000.0
500.0
```

## Linear warmup

```babble
show(nn.linearWarmupSchedule(1.0, 4, 0.2), list(0, 2, 5))
show(nn.linearWarmupSchedule(1.0, 4), list(0, 2))
show(nn.linearWarmupSchedule(0.1, 0), list(0, 3))
```

```stdout
200.0
600.0
1000.0
0.0
500.0
100.0
100.0
```

## Cosine decay

```babble
show(nn.cosineDecaySchedule(1.0, 4, 0.2), list(0, 2, 9))
show(nn.cosineDecaySchedule(1.0, 1), list(0, 1))
```

```stdout
1000.0
600.0
200.0
1000.0
0.0
```

## Warmup and cosine decay

```babble
show(nn.warmupCosineDecaySchedule(1.0, 2, 6, 0.5, 0.1), list(-1, 1, 4, 6))
show(nn.warmupCosineDecaySchedule(1.0, 0, 1), list(0, 1))
```

```stdout
500.0
750.0
550.0
100.0
1000.0
0.0
```

## Exponential decay

```babble
show(nn.exponentialDecaySchedule(1.0, 0.5, 2), list(0, 4))
show(nn.exponentialDecaySchedule(1.0, 0.5, 1), list(3))
```

```stdout
1000.0
250.0
125.0
```

## Decay in steps

```babble
show(nn.stepDecaySchedule(1.0, 0.5, 2), list(0, 3))
show(nn.stepDecaySchedule(1.0, 0.5, 1), list(3))
```

```stdout
1000.0
500.0
125.0
```

## Options of stochastic gradient descent

```babble
def none = nn.sgd()
def all = nn.sgd(0.1, 0.9, 0.1, 0.01, true, rate)
println(tuple(none.lr, none.momentum, none.dampening, none.weightDecay, none.nesterov))
println(tuple(all.lr, all.momentum, all.dampening, all.weightDecay, all.nesterov))
println(nn.sgdStep(nn.sgd(schedule: rate), one, one, nn.initSgd(none, one)).get(0).get(0))
```

```stdout
tuple(0.01, 0.0, 0.0, 0.0, false)
tuple(0.1, 0.9, 0.1, 0.01, true)
0.5
```

## Options of Adam

```babble
def none = nn.adam()
def all = nn.adam(0.1, 0.8, 0.9, 1.0e-6, 0.01, true, rate)
println(tuple(none.lr, none.beta1, none.beta2, none.eps < 1.0e-7, none.weightDecay, none.amsgrad))
println(tuple(all.lr, all.beta1, all.beta2, all.eps < 1.0e-7, all.weightDecay, all.amsgrad))
```

```stdout
tuple(0.001, 0.9, 0.999, true, 0.0, false)
tuple(0.1, 0.8, 0.9, false, 0.01, true)
```

## Options of AdamW

```babble
def none = nn.adamW()
def all = nn.adamW(0.1, 0.8, 0.9, 1.0e-6, 0.02, true, rate)
println(tuple(none.lr, none.beta1, none.beta2, none.eps < 1.0e-7, none.weightDecay, none.amsgrad))
println(tuple(all.lr, all.beta1, all.beta2, all.eps < 1.0e-7, all.weightDecay, all.amsgrad))
```

```stdout
tuple(0.001, 0.9, 0.999, true, 0.01, false)
tuple(0.1, 0.8, 0.9, false, 0.02, true)
```

## Options of RMSProp

```babble
def none = nn.rmsprop()
def all = nn.rmsprop(0.1, 0.8, 1.0e-6, 0.01, 0.5, true, rate)
println(tuple(none.lr, none.alpha, none.eps < 1.0e-7, none.weightDecay, none.momentum, none.centered))
println(tuple(all.lr, all.alpha, all.eps < 1.0e-7, all.weightDecay, all.momentum, all.centered))
```

```stdout
tuple(0.01, 0.99, true, 0.0, 0.0, false)
tuple(0.1, 0.8, false, 0.01, 0.5, true)
```

## Options without a value for them

```babble
println(nn.Sgd().lr)
println(nn.Adam().lr)
println(nn.AdamW().lr)
println(nn.Rmsprop().lr)
```

```stdout
0.01
0.001
0.001
0.01
```

## Options passed one by one

```babble
def fs = list(
    fn (x: double) -> (nn.sgd(momentum: x).momentum),
    fn (x: double) -> (nn.sgd(dampening: x).dampening),
    fn (x: double) -> (nn.adam(eps: x).eps),
    fn (x: double) -> (nn.adamW(beta2: x).beta2),
    fn (x: double) -> (nn.rmsprop(eps: x).eps),
)
for f in fs do (println(f(0.5)))
```

```stdout
0.5
0.5
0.5
0.5
0.5
```
