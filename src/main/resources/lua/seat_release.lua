-- KEYS: seat bitmap, expiry queue, offset -> owning order hash
-- ARGV[1]=orderNo  ARGV[2]=seatCount  ARGV[3..]=bitOffsets
local n = tonumber(ARGV[2])
local owned = {}
for i = 1, n do
  local offset = ARGV[2 + i]
  local owner = redis.call("HGET", KEYS[3], offset)
  if owner == ARGV[1] then
    table.insert(owned, offset)
  elseif not owner and redis.call("GETBIT", KEYS[1], offset) == 1 then
    return -1 -- Unknown legacy/damaged ownership. Keep the whole batch for review/retry.
  end
end
for _, offset in ipairs(owned) do
  redis.call("SETBIT", KEYS[1], offset, 0)
  redis.call("HDEL", KEYS[3], offset)
end
redis.call("ZREM", KEYS[2], ARGV[1])
return 0
