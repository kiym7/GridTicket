package com.gridticket.controller;

import com.gridticket.auth.AuthAttributes;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.service.AdjacentSeats.Zone;
import com.gridticket.service.WaitlistService;
import com.gridticket.service.WaitlistService.Entry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api")
public class WaitlistController {
    private final WaitlistService waitlist;
    public WaitlistController(WaitlistService waitlist) { this.waitlist = waitlist; }

    public record Join(@Positive long screeningId, @Min(1) @Max(6) int partySize,
                       @NotBlank String zone, @NotBlank @Size(max=64) String requestId) {}

    private Zone zone(String value) {
        try { return Zone.valueOf(value); }
        catch (IllegalArgumentException e) { throw new BizException(ErrorCode.BAD_REQUEST, "无效的观影区域"); }
    }

    @GetMapping("/screenings/{id}/recommendation")
    public Result<WaitlistService.Recommendation> recommend(@PathVariable long id,
            @RequestParam int partySize, @RequestParam(defaultValue="MIDDLE") String zone) {
        return Result.ok(waitlist.recommend(id, partySize, zone(zone)));
    }

    @PostMapping("/waitlist")
    public Result<Entry> join(@RequestAttribute(AuthAttributes.USER_ID) long user, @Valid @RequestBody Join body) {
        return Result.ok(waitlist.join(user, body.screeningId, body.partySize, zone(body.zone), body.requestId));
    }

    @GetMapping("/waitlist")
    public Result<List<Entry>> mine(@RequestAttribute(AuthAttributes.USER_ID) long user) {
        return Result.ok(waitlist.mine(user));
    }

    @PostMapping("/waitlist/{id}/cancel")
    public Result<Entry> cancel(@RequestAttribute(AuthAttributes.USER_ID) long user, @PathVariable long id) {
        return Result.ok(waitlist.cancel(user, id));
    }
}
