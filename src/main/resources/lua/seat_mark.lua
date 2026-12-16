-- KEYS: bitmap, owners. ARGV: paid order number, offsets.
for i = 2, #ARGV do
  local owner = redis.call("HGET", KEYS[2], ARGV[i])
  if owner and owner ~= ARGV[1] then
    return -1
  end
end
for i = 2, #ARGV do
  redis.call("HSET", KEYS[2], ARGV[i], ARGV[1])
  redis.call("SETBIT", KEYS[1], ARGV[i], 1)
end
return 0
