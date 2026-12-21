| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,491 | 3.80 | 24.07 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 18,877 | 2.93 | 5.51 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 132 | 2868 | 24,249 | 2.04 | 6.52 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 26,316 | 2.14 | 3.61 |
