-- KEYS[1]=bucket key  ARGV[1]=capacity  ARGV[2]=refillPerSecond
-- return {allowed(0/1), tokensLeft}
local cap = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local t = redis.call("TIME")
local now = t[1] * 1000 + math.floor(t[2] / 1000)
local d = redis.call("HMGET", KEYS[1], "tokens", "last")
local tokens = tonumber(d[1])
local last = tonumber(d[2])
if tokens == nil or last == nil then
  tokens = cap
  last = now
end
local delta = now - last
if delta < 0 then
  delta = 0
end
tokens = math.min(cap, tokens + delta / 1000 * rate)
local allowed = 0
if tokens >= 1 then
  tokens = tokens - 1
  allowed = 1
end
redis.call("HSET", KEYS[1], "tokens", tokens, "last", now)
local ttl = math.ceil(cap / rate * 1000) + 2000
redis.call("PEXPIRE", KEYS[1], ttl)
return { allowed, math.floor(tokens) }
