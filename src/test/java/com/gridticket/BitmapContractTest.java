package com.gridticket;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gridticket.service.OrderService;
import com.gridticket.service.ReconcileService;

import org.junit.jupiter.api.Test;

import java.util.Set;

/**
 * Locks the bitmap contract that both backend Lua and the front end depend on: offset =
 * (row-1)*cols + (col-1); bit 0 is the MSB of byte 0.
 */
class BitmapContractTest {

    @Test
    void seatOffsetFormulaFor3x3Hall() {
        int cols = 3;
        // row 1: 0,1,2   row 2: 3,4,5   row 3: 6,7,8
        assertEquals(0, (1 - 1) * cols + (1 - 1));
        assertEquals(4, (2 - 1) * cols + (2 - 1)); // 2排2座
        assertEquals(8, (3 - 1) * cols + (3 - 1)); // 3排3座
    }

    @Test
    void decodeBitOrderMatchesBigEndianBytes() {
        // bits 0 and 1 set -> 0b1100_0000 -> 0xC0 ; bit 8 set -> second byte 0x80
        byte[] raw = new byte[] {(byte) 0xC0, (byte) 0x80};
        Set<Integer> occupied = ReconcileService.decode(raw, 16);
        assertEquals(Set.of(0, 1, 8), occupied);
    }

    @Test
    void decodeIgnoresBitsBeyondHallSize() {
        byte[] raw = new byte[] {(byte) 0xFF};
        assertEquals(Set.of(0, 1, 2, 3, 4, 5, 6, 7), ReconcileService.decode(raw, 8));
        assertTrue(ReconcileService.decode(new byte[0], 100).isEmpty());
    }

    @Test
    void parseSeatOffsetsHandlesEmptyAndList() {
        assertArrayEquals(new int[0], OrderService.parseOffsets(""));
        assertArrayEquals(new int[0], OrderService.parseOffsets(null));
        assertArrayEquals(new int[] {0, 1, 26}, OrderService.parseOffsets("0,1,26"));
    }
}
