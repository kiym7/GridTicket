package com.gridticket.service;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import java.util.Optional;

/** Rectangular halls, one-based labels, Redis MSB-first bitmap offsets. */
public final class AdjacentSeats {
    public enum Zone { FRONT, MIDDLE, REAR }

    public record Block(int row, int firstCol, int lastCol, int singleSeatsLeft) {
        int offset(int cols) { return (row - 1) * cols + firstCol - 1; }
    }

    private AdjacentSeats() {}

    public static Optional<Block> best(byte[] bitmap, int rows, int cols, int count, Zone zone) {
        if (count < 1 || count > 6 || zone == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择 1 至 6 人和有效的观影区域");
        }
        // Preferred row at 1/4, 1/2 or 3/4 of the way from the screen.
        int target = 4 + (rows - 1) * (zone.ordinal() + 1);
        Block best = null;
        long bestScore = Long.MAX_VALUE;
        for (int row = 1; row <= rows; row++) {
            int start = 1;
            for (int end = 1; end <= cols + 1; end++) {
                int offset = (row - 1) * cols + end - 1;
                if (end <= cols && !occupied(bitmap, offset)) continue;
                // [start, end) is one uninterrupted free run on this row.
                for (int first = start; first + count <= end; first++) {
                    int last = first + count - 1;
                    int singles = (first - start == 1 ? 1 : 0) + (end - last == 2 ? 1 : 0);
                    int centerDistance = Math.abs(first + last - cols - 1);
                    long score = ((long) Math.abs(4 * row - target) * 3 + singles) * (2L * cols + 1) + centerDistance;
                    if (score < bestScore) {
                        bestScore = score;
                        best = new Block(row, first, last, singles);
                    }
                }
                start = end + 1;
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean occupied(byte[] bitmap, int offset) {
        int index = offset >>> 3;
        return index < bitmap.length && (bitmap[index] & (0x80 >>> (offset & 7))) != 0;
    }
}
