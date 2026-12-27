"""Synthetic captures with known outcomes. Run: python3 test_decode_btsnoop.py"""
import struct
import unittest

import decode_btsnoop as d

START = bytes.fromhex("58233185" "44444444" + "00" * 16 + "77777777" "a6c99b6a")
AFTER_E4 = bytes.fromhex("58233185" "44444444" + "00" * 9 + "70" + "00" * 6 + "77077777" "a6c99b6a")
START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
E4_FEN = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR"


def without(raw, square):
    i = "hgfedcba".index(square[0]) + 8 * (8 - int(square[1]))
    out = bytearray(raw)
    out[i // 2] &= 0x0F if i % 2 else 0xF0
    return bytes(out)


class Capture:
    def __init__(self):
        self.data = b"btsnoop\0" + struct.pack(">II", 1, 1002)

    def add(self, t, received, packet, orig=None):
        stamp = d.BTSNOOP_EPOCH_US + int(t * 1e6)
        self.data += struct.pack(">IIIIq", orig or len(packet), len(packet), int(received), 0, stamp) + packet
        return self

    def att(self, t, received, msg, split=None):
        l2cap = struct.pack("<HH", len(msg), 4) + msg
        parts = [l2cap] if not split else [l2cap[:split], l2cap[split:]]
        for n, part in enumerate(parts):
            flags = 1 if n else (2 if received else 0)
            self.add(t, received, b"\x02" + struct.pack("<HH", 0x40 | flags << 12, len(part)) + part)
        return self

    def connect(self, t):
        return self.add(t, True, bytes([4, 0x3E, 19, 1, 0, 0x40, 0]) + bytes(15))

    def drop(self, t):
        return self.add(t, True, bytes([4, 5, 4, 0, 0x40, 0, 8]))

    def target(self, t, raw):
        return self.att(t, False, b"\x12\x10\x00\x42\x21" + raw + b"\x00").att(t + .02, True, b"\x13")

    def report(self, t, raw, split=None):
        return self.att(t, True, b"\x1b\x20\x00\x01\x24" + raw + bytes(4), split)

    def run(self):
        return d.decode([("test", self.data)])


class DecodeTest(unittest.TestCase):
    def test_board_encoding(self):
        self.assertEqual(d.to_fen(d.decode_board(START)), START_FEN)
        self.assertEqual(d.to_fen(d.decode_board(AFTER_E4)), E4_FEN)

    def verdict(self, capture):
        decoder, _ = capture.run()
        return decoder.targets[0].verdict(), decoder

    def test_reached(self):
        v, dec = self.verdict(Capture().connect(0).report(1, START).target(2, AFTER_E4).report(3.5, AFTER_E4))
        self.assertEqual(v, "REACHED in 1.5 s")
        self.assertTrue(dec.targets[0].acked)

    def test_nothing_moved(self):
        c = Capture().connect(0).report(1, START).target(2, AFTER_E4)
        for i in range(20):
            c.report(3 + i, START)
        self.assertTrue(self.verdict(c)[0].startswith("NOTHING MOVED"))

    def test_stopped_part_way(self):
        c = Capture().connect(0).report(1, START).target(2, AFTER_E4).report(4, without(START, "e2"))
        self.assertEqual(self.verdict(c)[0], "STOPPED PART WAY")

    def test_board_silent(self):
        self.assertTrue(self.verdict(Capture().report(1, START).target(2, AFTER_E4))[0].startswith("BOARD SILENT"))

    def test_already_there(self):
        self.assertEqual(self.verdict(Capture().report(1, START).target(2, START))[0], "ALREADY THERE")

    def test_link_lost_and_retry(self):
        c = Capture().connect(0).report(1, START).target(2, AFTER_E4).report(3, START).drop(4)
        c.connect(9).report(10, START).target(11, AFTER_E4).report(12, AFTER_E4)
        dec, _ = c.run()
        self.assertEqual(dec.targets[0].end_reason, "Bluetooth lost")
        self.assertTrue(dec.targets[1].retry)
        self.assertEqual(dec.targets[1].verdict(), "REACHED in 1.0 s")

    def test_fragmented_packet_and_cut_packet(self):
        c = Capture().report(1, START, split=20)
        c.add(2, True, b"\x02" + struct.pack("<HH", 0x2040, 40) + bytes(6), orig=45)
        dec, truncated = c.run()
        self.assertEqual(d.to_fen(dec.position), START_FEN)
        self.assertEqual(truncated, 1)

    def test_other_devices_are_ignored(self):
        dec, _ = Capture().att(1, False, b"\x52\x10\x00\xaa\xbb\xcc").drop(2).run()
        self.assertEqual(dec.lines, [])


if __name__ == "__main__":
    unittest.main()
