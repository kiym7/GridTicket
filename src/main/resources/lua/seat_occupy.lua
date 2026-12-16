-- KEYS: seat bitmap, expiry queue, offset -> owning order hash
-- ARGV[1]=expireAtMillis  ARGV[2]=orderNo  ARGV[3]=seatCount  ARGV[4..]=bitOffsets
-- return 0=ok, 1=already occupied, 2=duplicate orderNo already in zset
local n = tonumber(ARGV[3])
if n == nil or n <= 0 then
  return -1
end
local offsets = {}
for i = 1, n do
  offsets[i] = tonumber(ARGV[3 + i])
  if offsets[i] == nil or offsets[i] < 0 then
    return -1
  end
end
if redis.call("ZSCORE", KEYS[2], ARGV[2]) then
  return 2
end
for i = 1, n do
  if redis.call("GETBIT", KEYS[1], offsets[i]) == 1 or redis.call("HEXISTS", KEYS[3], offsets[i]) == 1 then
    return 1
  end
end
for i = 1, n do
  redis.call("BITFIELD", KEYS[1], "SET", "u1", offsets[i], 1)
  redis.call("HSET", KEYS[3], offsets[i], ARGV[2])
end
redis.call("ZADD", KEYS[2], ARGV[1], ARGV[2])
return 0
