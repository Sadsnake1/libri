"""Writes the start model as the app reads it (core/sync/beads/Hearing.kt): "LHEA", the layers' sizes, the means, the spreads, then each layer's weights by input and what it adds.

  python3 beads_model.py start-made.npz hearing.bin
The model was taught by made voices alone (SELF-TAUGHT.md); nothing licensed is in it."""
import sys
import numpy as np
d = np.load(sys.argv[1]); w = [d['w%d' % i] for i in range(3)]; f = lambda x: np.ascontiguousarray(x, '<f4').tobytes()
with open(sys.argv[2], 'wb') as o: o.write(b'LHEA' + np.array([w[0].shape[0]] + [x.shape[1] for x in w], '<i4').tobytes() + f(d['mean']) + f(d['sd']) + b''.join(f(w[i]) + f(d['b%d' % i]) for i in range(3)))
