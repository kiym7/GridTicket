package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridticket.domain.ChannelApp;
import com.gridticket.mapper.ChannelAppMapper;
import com.gridticket.redis.RedisKeys;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class ChannelAppService {

    private final ChannelAppMapper mapper;
    private final StringRedisTemplate redis;
    private final ObjectMapper om;

    public ChannelAppService(ChannelAppMapper mapper, StringRedisTemplate redis, ObjectMapper om) {
        this.mapper = mapper;
        this.redis = redis;
        this.om = om;
    }

    public ChannelApp getByAppKey(String appKey) {
        String cacheKey = RedisKeys.channelApp(appKey);
        String cached = redis.opsForValue().get(cacheKey);
        if (cached != null) {
            try {
                return om.readValue(cached, ChannelApp.class);
            } catch (Exception ignored) {
                // fall through to DB
            }
        }
        ChannelApp app =
                mapper.selectOne(
                        Wrappers.<ChannelApp>lambdaQuery().eq(ChannelApp::getAppKey, appKey));
        if (app != null) {
            try {
                redis.opsForValue()
                        .set(cacheKey, om.writeValueAsString(app), Duration.ofMinutes(5));
            } catch (Exception ignored) {
                // cache write failure must not break the request
            }
        }
        return app;
    }
}
