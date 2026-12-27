-- KEYS: seat bitmap, offset -> owning order hash
-- ARGV[1]=orderNo  ARGV[2]=seatCount  ARGV[3..]=bitOffsets
-- return 0=ok, 1=already occupied, -1=bad args
local n = tonumber(ARGV[2])
if n == nil or n <= 0 then
  return -1
end
local offsets = {}
for i = 1, n do
  offsets[i] = tonumber(ARGV[2 + i])
  if offsets[i] == nil or offsets[i] < 0 then
    return -1
  end
end
for i = 1, n do
  local owner = redis.call("HGET", KEYS[2], offsets[i])
  -- A persisted waitlist assignment can replay this exact order and seat block.
  if owner ~= ARGV[1] and (owner or redis.call("GETBIT", KEYS[1], offsets[i]) == 1) then
    return 1
  end
end
for i = 1, n do
  redis.call("BITFIELD", KEYS[1], "SET", "u1", offsets[i], 1)
  redis.call("HSET", KEYS[2], offsets[i], ARGV[1])
end
return 0
