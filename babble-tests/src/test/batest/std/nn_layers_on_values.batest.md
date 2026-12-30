# Neural network layers on plain values

The functions of `std/nn` called without a derivative around them, for each number of axes that
they accept.

```babble
# babble preamble
def nn = import("std/nn")
def A = (tensor of (float, 2)).of(1f, 2f)
def B = (tensor of (float, 2, 2)).of(1f, 2f, 0f, 3f)
def C = (tensor of (float, 2, 1, 2)).of(1f, 2f, 0f, 3f)
def D = (tensor of (float, 2, 1, 1, 2)).of(1f, 2f, 0f, 3f)
def W = (tensor of (float, 2)).of(1f, 2f)
def K = (tensor of (float, 1, 2)).of(1f, -1f)
def H = (tensor of (float, 1)).of(0.5f)
def milli = fn (x: float): int -> (int(double(x) * 1000.0 + (if x < 0.0f then (-0.5) else (0.5))))
```

```skip
babblebabble: has no tensor runtime
lean: unsupported: tensor
```

## Softmax of one axis

```babble
println(milli(nn.softmax(A).get(1)))
for a in -1..0 do (println(milli(nn.softmax(A, a).get(1))))
```

```stdout
731
731
731
```

## Softmax of one axis along another axis

```babble
nn.softmax(A, 1)
```

```error
softmax axis out of bounds for rank 1: 1
```

## Softmax of two axes

```babble
println(milli(nn.softmax(B).get(1, 1)))
for a in -2..1 do (println(milli(nn.softmax(B, a).get(1, 1))))
```

```stdout
953
731
953
731
953
```

## Softmax of two axes along another axis

```babble
nn.softmax(B, 2)
```

```error
softmax axis out of bounds for rank 2: 2
```

## Softmax of three axes

```babble
println(milli(nn.softmax(C).get(1, 0, 1)))
for a in -3..2 do (println(milli(nn.softmax(C, a).get(1, 0, 1))))
```

```stdout
953
731
1000
953
731
1000
953
```

## Softmax of three axes along another axis

```babble
nn.softmax(C, 3)
```

```error
softmax axis out of bounds for rank 3: 3
```

## Softmax of four axes

```babble
println(milli(nn.softmax(D).get(1, 0, 0, 1)))
for a in -4..3 do (println(milli(nn.softmax(D, a).get(1, 0, 0, 1))))
```

```stdout
953
731
1000
1000
953
731
1000
1000
953
```

## Softmax of four axes along another axis

```babble
nn.softmax(D, 4)
```

```error
softmax axis out of bounds for rank 4: 4
```

## Logarithm of softmax of one axis

```babble
println(milli(nn.logSoftmax(A).get(1)))
for a in -1..0 do (println(milli(nn.logSoftmax(A, a).get(1))))
```

```stdout
-313
-313
-313
```

## Logarithm of softmax of one axis along another axis

```babble
nn.logSoftmax(A, 1)
```

```error
logSoftmax axis out of bounds for rank 1: 1
```

## Logarithm of softmax of two axes

```babble
println(milli(nn.logSoftmax(B).get(1, 1)))
for a in -2..1 do (println(milli(nn.logSoftmax(B, a).get(1, 1))))
```

```stdout
-49
-313
-49
-313
-49
```

## Logarithm of softmax of two axes along another axis

```babble
nn.logSoftmax(B, 2)
```

```error
logSoftmax axis out of bounds for rank 2: 2
```

## Logarithm of softmax of three axes

```babble
println(milli(nn.logSoftmax(C).get(1, 0, 1)))
for a in -3..2 do (println(milli(nn.logSoftmax(C, a).get(1, 0, 1))))
```

```stdout
-49
-313
0
-49
-313
0
-49
```

## Logarithm of softmax of three axes along another axis

```babble
nn.logSoftmax(C, 3)
```

```error
logSoftmax axis out of bounds for rank 3: 3
```

## Logarithm of softmax of four axes

```babble
println(milli(nn.logSoftmax(D).get(1, 0, 0, 1)))
for a in -4..3 do (println(milli(nn.logSoftmax(D, a).get(1, 0, 0, 1))))
```

```stdout
-49
-313
0
0
-49
-313
0
0
-49
```

## Logarithm of softmax of four axes along another axis

```babble
nn.logSoftmax(D, 4)
```

```error
logSoftmax axis out of bounds for rank 4: 4
```

## Root mean square normalization

```babble
println(milli(nn.rmsNorm(A, W, 0f).get(1)))
println(milli(nn.rmsNorm(B, W, 0f).get(0, 1)))
println(milli(nn.rmsNorm(C, W).get(0, 0, 1)))
```

```stdout
2530
2530
2530
```

## Layer normalization

```babble
println(milli(nn.layerNorm(A, W).get(1)))
println(milli(nn.layerNorm(B, W).get(1, 1)))
println(milli(nn.layerNorm(C, W).get(1, 0, 1)))
```

```stdout
2000
2000
2000
```

## Layer normalization with a bias

```babble
println(milli(nn.layerNorm(A, W, W, 0f).get(1)))
println(milli(nn.layerNorm(B, W, W, 0f).get(1, 1)))
println(milli(nn.layerNorm(C, W, W, 0f).get(1, 0, 1)))
```

```stdout
4000
4000
4000
```

## Linear layer

```babble
println(nn.linear(A, K).flatten().toArray())
println(nn.linear(B, K).flatten().toArray())
println(nn.linear(C, K).flatten().toArray())
```

```stdout
[-1.0]
[-1.0, -3.0]
[-1.0, -3.0]
```

## Linear layer with a bias

```babble
println(nn.linear(A, K, H).flatten().toArray())
println(nn.linear(B, K, H).flatten().toArray())
println(nn.linear(C, K, H).flatten().toArray())
```

```stdout
[-0.5]
[-0.5, -2.5]
[-0.5, -2.5]
```

## Embedding

```babble
println(nn.embedding(B, (tensor of (int, 3)).of(1, 0, 1)).flatten().toArray())
println(nn.embedding(B, (tensor of (int, 2, 1)).of(1, 0)).flatten().toArray())
```

```stdout
[0.0, 3.0, 1.0, 2.0, 0.0, 3.0]
[0.0, 3.0, 1.0, 2.0]
```

## Activation functions

```babble
def x = (tensor of (float, 2)).of(-1f, 2f)
println(nn.relu(x).flatten().toArray())
println(nn.leakyRelu(x).flatten().toArray())
println(milli(nn.elu(x).get(0)))
println(milli(nn.softplus(x).get(0)))
```

```stdout
[0.0, 2.0]
[-0.01, 2.0]
-632
313
```

## Losses

```babble
def t = (tensor of (float, 2)).of(1f, 0f)
println(nn.mseLoss(A, t))
println(nn.l1Loss(A, t))
println(nn.huberLoss(A, t))
println(milli(nn.binaryCrossEntropyWithLogits(A, t)))
```

```stdout
2.0
1.0
0.75
1220
```

## Cross-entropy

```babble
def y = (tensor of (int, 2)).of(0, 1)
println(milli(nn.crossEntropyLoss(B, y)))
```

```stdout
681
```

## Cross-entropy ignores classes that do not exist

```babble
def y = (tensor of (int, 2)).of(-1, 2)
println(nn.crossEntropyLoss(B, y))
println(milli(nn.crossEntropyLoss(B, (tensor of (int, 2)).of(7, 1))))
```

```stdout
0.0
49
```

## Cross-entropy with an ignored class

```babble
def y = (tensor of (int, 2)).of(0, 1)
println(milli(nn.crossEntropyLoss(B, y, 0)))
```

```stdout
49
```

## Cross-entropy with weights

```babble
def y = (tensor of (int, 2)).of(0, 1)
println(milli(nn.crossEntropyLoss(B, y, (tensor of (float, 2)).of(3f, 0f), 7)))
```

```stdout
1313
```

## Cross-entropy of nothing

```babble
def none = (tensor of (float, 0, 2)).zeros()
println(nn.crossEntropyLoss(none, (tensor of (int, 0)).zeros()))
```

```stdout
0.0
```

## Cross-entropy without classes

```babble
def none = (tensor of (float, 2, 0)).zeros()
println(nn.crossEntropyLoss(none, (tensor of (int, 2)).zeros()))
```

```stdout
0.0
```
