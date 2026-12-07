local owner = redis.call('HGET', KEYS[1], 'owner')
if owner then
    if owner == ARGV[1] then
        return 0
    end
    if redis.call('HEXISTS', KEYS[1], 'token') == 1 then
        return -2
    end
    return -1
end
redis.call('HSET', KEYS[1], 'owner', ARGV[1], 'token', ARGV[2])
redis.call('PEXPIRE', KEYS[1], 2000)
return 1
