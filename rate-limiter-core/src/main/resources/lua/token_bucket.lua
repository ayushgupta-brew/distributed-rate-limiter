-- Token bucket.
-- KEYS[1] = hash key holding the bucket: fields "tokens" and "ts" (last refill, ms)
-- ARGV[1] = capacity (max tokens)
-- ARGV[2] = refill rate (tokens per second, may be a decimal)
-- ARGV[3] = tokens this request needs (normally 1)
-- Returns: { allowed (1/0), remaining tokens, retryAfterSeconds }

local capacity  = tonumber(ARGV[1])
local refill    = tonumber(ARGV[2])
local requested = tonumber(ARGV[3])

-- Use Redis's clock, not the app server's clock, so all servers agree.
local t   = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)  -- milliseconds

local data   = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])

if tokens == nil then
  -- First time we see this client: start with a full bucket.
  tokens = capacity
  ts     = now
end

-- Add the tokens earned since the last request, but never beyond the capacity.
local elapsed = math.max(0, now - ts)
tokens = math.min(capacity, tokens + (elapsed / 1000) * refill)

local allowed = 0
local retry   = 0
if tokens >= requested then
  tokens  = tokens - requested
  allowed = 1
else
  -- Not enough tokens: how long until enough are refilled?
  retry = math.ceil((requested - tokens) / refill)
end

redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', now)

-- Delete idle buckets: twice the time a full refill takes (at least 1 second).
local ttlMs = math.max(1000, math.ceil(capacity / refill * 1000) * 2)
redis.call('PEXPIRE', KEYS[1], ttlMs)

return { allowed, math.floor(tokens), retry }