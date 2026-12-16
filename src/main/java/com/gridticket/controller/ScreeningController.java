package com.gridticket.controller;

import com.gridticket.common.Result;
import com.gridticket.domain.Movie;
import com.gridticket.dto.ScreeningMeta;
import com.gridticket.dto.SeatMapVO;
import com.gridticket.service.ScreeningService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class ScreeningController {

    private final ScreeningService screeningService;

    public ScreeningController(ScreeningService screeningService) {
        this.screeningService = screeningService;
    }

    @GetMapping("/movies")
    public Result<List<Movie>> movies() {
        return Result.ok(screeningService.listMovies());
    }

    @GetMapping("/cinema/{cinemaId}/screenings")
    public Result<List<ScreeningMeta>> cinemaScreenings(@PathVariable long cinemaId) {
        return Result.ok(screeningService.listByCinema(cinemaId));
    }

    @GetMapping("/movies/{movieId}/screenings")
    public Result<List<ScreeningMeta>> screenings(@PathVariable long movieId) {
        return Result.ok(screeningService.listByMovie(movieId));
    }

    @GetMapping("/screenings/{id}/seats")
    public Result<SeatMapVO> seats(@PathVariable long id) {
        return Result.ok(screeningService.seatMap(id));
    }
}
