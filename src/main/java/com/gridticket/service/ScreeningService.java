package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.gridticket.domain.Hall;
import com.gridticket.domain.Movie;
import com.gridticket.domain.Screening;
import com.gridticket.dto.ScreeningMeta;
import com.gridticket.dto.SeatMapVO;
import com.gridticket.mapper.HallMapper;
import com.gridticket.mapper.MovieMapper;
import com.gridticket.mapper.ScreeningMapper;
import com.gridticket.redis.SeatOps;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

@Service
public class ScreeningService {

    private final ScreeningMapper screeningMapper;
    private final HallMapper hallMapper;
    private final MovieMapper movieMapper;
    private final ScreeningCacheService cache;
    private final SeatOps seatOps;

    public ScreeningService(
            ScreeningMapper screeningMapper,
            HallMapper hallMapper,
            MovieMapper movieMapper,
            ScreeningCacheService cache,
            SeatOps seatOps) {
        this.screeningMapper = screeningMapper;
        this.hallMapper = hallMapper;
        this.movieMapper = movieMapper;
        this.cache = cache;
        this.seatOps = seatOps;
    }

    public SeatMapVO seatMap(long screeningId) {
        ScreeningMeta meta = cache.getMeta(screeningId);
        byte[] raw = seatOps.seatBitmap(screeningId);
        SeatMapVO vo = new SeatMapVO();
        vo.setScreeningId(screeningId);
        vo.setMovieTitle(meta.getMovieTitle());
        vo.setHallName(meta.getHallName());
        vo.setRows(meta.getRows());
        vo.setCols(meta.getCols());
        vo.setOccupiedHex(raw.length == 0 ? "" : HexFormat.of().formatHex(raw));
        vo.setPrice(meta.getPrice());
        vo.setStartTime(meta.getStartTime());
        vo.setStatus(meta.getStatus());
        return vo;
    }

    public List<Movie> listMovies() {
        return movieMapper.selectList(Wrappers.<Movie>lambdaQuery().orderByAsc(Movie::getId));
    }

    public List<ScreeningMeta> listByMovie(long movieId) {
        List<Screening> list =
                screeningMapper.selectList(
                        Wrappers.<Screening>lambdaQuery()
                                .eq(Screening::getMovieId, movieId)
                                .orderByAsc(Screening::getStartTime));
        return toMetas(list);
    }

    public List<ScreeningMeta> listByCinema(long cinemaId) {
        List<Hall> halls =
                hallMapper.selectList(Wrappers.<Hall>lambdaQuery().eq(Hall::getCinemaId, cinemaId));
        if (halls.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> hallIds = halls.stream().map(Hall::getId).toList();
        List<Screening> list =
                screeningMapper.selectList(
                        Wrappers.<Screening>lambdaQuery()
                                .in(Screening::getHallId, hallIds)
                                .orderByAsc(Screening::getStartTime));
        return toMetas(list);
    }

    private List<ScreeningMeta> toMetas(List<Screening> list) {
        List<ScreeningMeta> result = new ArrayList<>();
        for (Screening s : list) {
            result.add(cache.getMeta(s.getId()));
        }
        return result;
    }
}
