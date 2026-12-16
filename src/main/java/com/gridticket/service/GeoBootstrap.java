package com.gridticket.service;

import com.gridticket.domain.Cinema;
import com.gridticket.mapper.CinemaMapper;
import com.gridticket.redis.RedisKeys;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** Loads cinema coordinates into the Redis GEO index on startup (idempotent). */
@Slf4j
@Component
public class GeoBootstrap implements ApplicationRunner {

    private final CinemaMapper cinemaMapper;
    private final StringRedisTemplate redis;

    public GeoBootstrap(CinemaMapper cinemaMapper, StringRedisTemplate redis) {
        this.cinemaMapper = cinemaMapper;
        this.redis = redis;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Cinema> cinemas = cinemaMapper.selectList(null);
            for (Cinema c : cinemas) {
                redis.opsForGeo()
                        .add(
                                RedisKeys.CINEMA_GEO,
                                new Point(
                                        c.getLongitude().doubleValue(),
                                        c.getLatitude().doubleValue()),
                                String.valueOf(c.getId()));
            }
            log.info("geo bootstrap done, {} cinemas indexed", cinemas.size());
        } catch (Exception e) {
            log.warn("geo bootstrap skipped: {}", e.getMessage());
        }
    }
}
