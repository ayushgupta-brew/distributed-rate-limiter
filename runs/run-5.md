| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,767 | 3.74 | 30.14 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 20,199 | 2.72 | 5.35 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 119 | 2881 | 25,472 | 1.93 | 6.05 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 24,661 | 2.15 | 6.90 |
