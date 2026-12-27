"""Removes the Softmax -> IsNaN -> Where(isnan, 0, softmax) guard of the exported attention.

The guard only changes a row whose every key is masked; the app runs batch 1 with no padding,
so every key is valid and the guard is the identity. MNN has no IsNaN op."""
import sys

import onnx

src, dst = sys.argv[1], sys.argv[2]
m = onnx.load(src)
g = m.graph
nodes = list(g.node)
drop, rename = set(), {}
for i, n in enumerate(nodes):
    if n.op_type != "IsNaN":
        continue
    for j, w in enumerate(nodes):
        if w.op_type == "Where" and w.input[0] == n.output[0] and w.input[2] == n.input[0]:
            rename[w.output[0]] = n.input[0]
            drop.update({i, j})
if any(o.name in rename for o in g.output):
    raise SystemExit("a guard output is a graph output")
keep = []
for i, n in enumerate(nodes):
    if i in drop:
        continue
    c = onnx.NodeProto()
    c.CopyFrom(n)
    for k, name in enumerate(c.input):
        if name in rename:
            c.input[k] = rename[name]
    keep.append(c)
del g.node[:]
g.node.extend(keep)
onnx.checker.check_model(m)
onnx.save(m, dst)
print(f"{src}: removed {len(drop) // 2} IsNaN guards")
