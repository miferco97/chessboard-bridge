#!/usr/bin/env python3
"""Show what the app asked the Chessnut Move to do, and what the board did.

Input: an Android bug report (.zip) or a btsnoop_hci.log file.
Usage: python3 -I decode_btsnoop.py bugreport.zip [--all]

Everything stays on this computer. Only Chessnut traffic is printed.
"""
import argparse
import struct
import sys
import zipfile
from dataclasses import dataclass, field
from datetime import datetime

BTSNOOP_EPOCH_US = 0x00DCDDB30F2F8000  # 1970-01-01 in btsnoop time
DATALINK_H4 = 1002
PIECES = ".qkbpnRPrBNQK"  # vendor codes 0..12
ATT_ERROR, ATT_WRITE_REQ, ATT_WRITE_RSP = 0x01, 0x12, 0x13
ATT_WRITE_CMD, ATT_NOTIFY = 0x52, 0x1B
KNOWN_WRITES = {
    "210100": "enable position reports",
    "41010c": "ask board battery",
    "41010b": "ask piece status",
    "410109": "ask firmware version",
    "270100": "ask Bluetooth version",
}


# ---------- file and Bluetooth layers ----------

def read_logs(path):
    """Return [(name, bytes)] for every btsnoop log in the input, oldest first."""
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            names = [n for n in z.namelist() if "btsnoop" in n.lower() and not n.endswith("/")]
            names.sort(key=lambda n: (not n.endswith(".last"), n))
            return [(n, z.read(n)) for n in names]
    with open(path, "rb") as f:
        return [(path, f.read())]


def records(data):
    """Yield (time_s, received, packet, truncated) from one btsnoop file."""
    if data[:8] != b"btsnoop\0":
        raise ValueError("not a btsnoop file")
    datalink = struct.unpack(">I", data[12:16])[0]
    if datalink != DATALINK_H4:
        raise ValueError(f"unsupported datalink {datalink}")
    pos = 16
    while pos + 24 <= len(data):
        orig, incl, flags, _drops, stamp = struct.unpack(">IIIIq", data[pos:pos + 24])
        packet = data[pos + 24:pos + 24 + incl]
        pos += 24 + incl
        if len(packet) == incl and packet:
            yield (stamp - BTSNOOP_EPOCH_US) / 1e6, bool(flags & 1), packet, incl < orig


class Link:
    """Rebuild attribute-protocol messages from HCI packets."""

    def __init__(self):
        self.partial = {}
        self.truncated = 0

    def feed(self, received, packet, truncated):
        """Return (kind, handle, body): kind is 'up', 'down', 'att' or None."""
        if packet[0] == 0x04 and len(packet) >= 3:
            code, body = packet[1], packet[3:]
            if code == 0x3E and len(body) >= 4 and body[0] in (0x01, 0x0A, 0x29) and body[1] == 0:
                return "up", struct.unpack("<H", body[2:4])[0] & 0xFFF, b""
            if code == 0x05 and len(body) >= 4:
                return "down", struct.unpack("<H", body[1:3])[0] & 0xFFF, body[3:4]
            return None, None, None
        if packet[0] != 0x02 or len(packet) < 5:
            return None, None, None
        head = struct.unpack("<H", packet[1:3])[0]
        handle, continuation = head & 0xFFF, (head >> 12) & 3 == 1
        key = (handle, received)
        if truncated:
            self.truncated += 1
        buf = self.partial.pop(key, b"") + packet[5:] if continuation else packet[5:]
        if len(buf) < 4:
            return None, None, None
        length, channel = struct.unpack("<HH", buf[:4])
        if len(buf) < 4 + length and not truncated:
            self.partial[key] = buf
            return None, None, None
        if channel != 4:
            return None, None, None
        return "att", handle, buf[4:4 + length]


# ---------- Chessnut layer ----------

def decode_board(raw):
    """32 bytes -> {square: piece}. Order h8, g8 .. a1, low nibble first."""
    board = {}
    for i in range(64):
        nibble = raw[i // 2] >> 4 if i % 2 else raw[i // 2] & 0x0F
        if nibble:
            board["hgfedcba"[i % 8] + str(8 - i // 8)] = PIECES[nibble] if nibble < 13 else "?"
    return board


def to_fen(board):
    rows = []
    for rank in "87654321":
        row = "".join(board.get(f + rank, ".") for f in "abcdefgh")
        for n in range(8, 0, -1):
            row = row.replace("." * n, str(n))
        rows.append(row)
    return "/".join(rows)


def diff(have, want):
    """Squares that differ, as 'e2:P>.'."""
    return " ".join(f"{s}:{have.get(s, '.')}>{want.get(s, '.')}"
                    for s in sorted(set(have) | set(want)) if have.get(s) != want.get(s))


@dataclass
class Target:
    time: float
    board: dict
    before: dict | None
    since_previous: float | None
    retry: bool
    acked: bool = False
    reports: int = 0
    changed: bool = False
    last: dict | None = None
    reached: float | None = None
    ended: float | None = None
    end_reason: str = "end of record"

    def verdict(self):
        if self.before == self.board:
            return "ALREADY THERE"
        if self.reached is not None:
            return f"REACHED in {self.reached:.1f} s"
        if self.reports == 0:
            return "BOARD SILENT: no position report after the command"
        if not self.changed:
            return "NOTHING MOVED: the board kept reporting the old position"
        return "STOPPED PART WAY"

    @property
    def failed(self):
        return self.before != self.board and self.reached is None


@dataclass
class Decoder:
    show_all: bool = False
    lines: list = field(default_factory=list)
    targets: list = field(default_factory=list)
    position: dict | None = None
    current: Target | None = None
    waiting_ack: Target | None = None
    up_at: dict = field(default_factory=dict)
    boards: set = field(default_factory=set)
    pending: bytes = b""
    last_time: float = 0.0

    def say(self, t, text):
        self.lines.append(f"{datetime.fromtimestamp(t):%H:%M:%S.%f}"[:-3] + "  " + text)

    def close(self, t, reason):
        if self.current:
            self.current.ended, self.current.end_reason = t, reason
            self.current = None

    def link_event(self, t, kind, handle, body):
        if kind == "up":
            self.up_at[handle] = t
        elif handle in self.boards:
            self.boards.discard(handle)
            self.close(t, "Bluetooth lost")
            self.position, self.pending, self.waiting_ack = None, b"", None
            self.say(t, f"BLUETOOTH LOST (reason 0x{body[0]:02x})")

    def mark_board(self, handle):
        if handle not in self.boards:
            self.boards.add(handle)
            if handle in self.up_at:
                self.say(self.up_at[handle], "Bluetooth connected")

    def att(self, t, handle, received, msg):
        if not msg:
            return
        op, self.last_time = msg[0], t
        if op in (ATT_WRITE_REQ, ATT_WRITE_CMD) and not received and len(msg) > 3:
            self.write(t, handle, msg[3:], op == ATT_WRITE_REQ)
        elif handle in self.boards and op == ATT_WRITE_RSP and self.waiting_ack:
            self.waiting_ack.acked, self.waiting_ack = True, None
        elif handle in self.boards and op == ATT_ERROR and received:
            self.say(t, f"BOARD REFUSED a request (error 0x{msg[-1]:02x})")
        elif op == ATT_NOTIFY and received and len(msg) > 3:
            self.notify(t, handle, msg[3:])

    def write(self, t, handle, v, with_ack):
        if len(v) == 35 and v[:2] == b"\x42\x21":
            self.mark_board(handle)
            if not any(v[2:]):
                self.close(t, "stop command")
                self.say(t, "APP: STOP motors")
                return
            board, previous = decode_board(v[2:34]), self.targets[-1] if self.targets else None
            target = Target(t, board, self.position, t - previous.time if previous else None,
                            bool(previous and previous.failed and previous.board == board))
            self.close(t, "replaced by the next target")
            self.targets.append(target)
            self.current, self.waiting_ack = target, target if with_ack else None
            change = diff(self.position, board) if self.position else "position unknown"
            self.say(t, f"APP: TARGET {'(retry) ' if target.retry else ''}{change or 'same as board'}"
                        f"  flag={v[34]}")
        elif len(v) == 34 and v[:2] == b"\x43\x20":
            self.mark_board(handle)
            if self.show_all:
                self.say(t, "APP: lights " + (" ".join(decode_board(v[2:])) or "off"))
        elif v.hex() in KNOWN_WRITES:
            self.mark_board(handle)
            if self.show_all or v.hex() == "210100":
                self.say(t, "APP: " + KNOWN_WRITES[v.hex()])
        elif handle in self.boards and len(v) > 2:
            self.say(t, "APP: other command " + v.hex(" "))

    def notify(self, t, handle, v):
        if v[:2] == b"\x01\x24":
            self.pending = b""
        elif not self.pending:
            if v[0] == 0x41 and len(v) > 3:
                self.mark_board(handle)
                self.response(t, v)
            return
        self.mark_board(handle)
        self.pending += v
        if len(self.pending) < 38:
            return  # small packet size: the report comes in pieces
        board, self.pending = decode_board(self.pending[2:34]), b""
        if board != self.position:
            text = to_fen(board) if self.position is None else diff(self.position, board)
            self.say(t, "BOARD: " + text)
        target = self.current
        if target:
            target.reports += 1
            reference = target.last if target.last is not None else target.before
            target.changed |= reference is not None and board != reference
            target.last = board
            if target.reached is None and board == target.board:
                target.reached = t - target.time
        self.position = board

    def response(self, t, v):
        if v[2] == 0x0C and len(v) >= 5:
            self.say(t, f"BOARD: battery {v[4]} %")
        elif v[2] == 0x0B and len(v) >= 139:
            pieces = [v[3 + 4 * i:7 + 4 * i] for i in range(34)]
            names = "PPPPPPPPRRNNBBQQKpppppppprrnnbbqqk"
            low = [f"{n}={p[3]}" for n, p in zip(names, pieces) if p[3] < 20 or p[3] > 100]
            off = "".join(n for n, p in zip(names, pieces) if p[1] == p[2] == 0)
            self.say(t, f"BOARD: pieces low/unknown battery: {' '.join(low) or 'none'}; "
                        f"not seen: {off or 'none'}")
        elif self.show_all:
            self.say(t, "BOARD: reply " + v.hex(" "))

    def summary(self):
        moves = [x for x in self.targets if x.before != x.board]
        failed = [x for x in moves if x.failed]
        times = sorted(x.reached for x in moves if x.reached is not None)
        out = [f"Targets that needed movement: {len(moves)}; reached: {len(times)}; failed: {len(failed)}"]
        if times:
            out.append(f"Time to reach: median {times[len(times) // 2]:.1f} s, longest {times[-1]:.1f} s")
        for x in failed:
            missing = diff(x.last or x.before or {}, x.board)
            gap = "first target" if x.since_previous is None else f"{x.since_previous:.1f} s after the previous target"
            out += ["", f"{datetime.fromtimestamp(x.time):%H:%M:%S}  {x.verdict()}",
                    f"    still wrong: {missing}",
                    f"    sent {gap}; confirmed by the board: {'yes' if x.acked else 'no'}; "
                    f"position reports: {x.reports}",
                    f"    followed for {(x.ended or self.last_time) - x.time:.1f} s, until: {x.end_reason}"]
        return out


def decode(logs, show_all=False):
    decoder, truncated = Decoder(show_all), 0
    for _name, data in logs:
        link = Link()
        for t, received, packet, cut in records(data):
            kind, handle, body = link.feed(received, packet, cut)
            if kind == "att":
                decoder.att(t, handle, received, body)
            elif kind:
                decoder.link_event(t, kind, handle, body)
        truncated += link.truncated
    decoder.close(decoder.last_time, "end of record")
    return decoder, truncated


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("file")
    parser.add_argument("--all", action="store_true", help="also show lights and small replies")
    args = parser.parse_args()
    logs = read_logs(args.file)
    if not logs:
        sys.exit("No Bluetooth log in this bug report. Was the HCI snoop log set to Enabled?")
    decoder, truncated = decode(logs, args.all)
    if not decoder.targets and decoder.position is None:
        sys.exit("The log has no Chessnut traffic. Restart Bluetooth after you enable the log, then record again.")
    print("\n".join(sorted(decoder.lines)))
    print("\n=== SUMMARY ===\n" + "\n".join(decoder.summary()))
    if truncated:
        print(f"\nWARNING: {truncated} packets were cut by Android. Use Enabled, not Enabled Filtered.")


if __name__ == "__main__":
    main()
