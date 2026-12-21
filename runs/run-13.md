| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,315 | 4.13 | 23.87 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 18,319 | 3.01 | 6.41 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 119 | 2881 | 25,705 | 1.88 | 8.53 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 26,696 | 2.16 | 3.17 |
